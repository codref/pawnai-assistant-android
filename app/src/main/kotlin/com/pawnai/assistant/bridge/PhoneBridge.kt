package com.pawnai.assistant.bridge

import android.content.Context
import android.os.Build
import android.util.Log
import com.pawnai.assistant.alerts.AlertDesk
import com.pawnai.assistant.pawn
import com.pawnai.assistant.phonebridge.CommandRunner
import com.pawnai.assistant.phonebridge.EventKind
import com.pawnai.assistant.phonebridge.PhoneBridgeClient
import com.pawnai.assistant.phonebridge.PhoneBridgeException
import com.pawnai.assistant.phonebridge.PhoneEvent
import com.pawnai.assistant.settings.ServerSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.unifiedpush.android.connector.UnifiedPush

/**
 * The push half of the phone bridge: collectors [record] into the [outbox]; [upload] drains it to
 * pawn-server. Every event is gated here on the master switch and its category, so a collector that
 * is late to stop still cannot leak anything.
 */
class PhoneBridge(
    context: Context,
    val settings: BridgeSettings,
    private val client: PhoneBridgeClient,
    private val server: ServerSettings,
) {
    private val app = context.applicationContext
    val outbox by lazy { Outbox(app) }
    private val uploadLock = Mutex()
    private val commandLock = Mutex()
    val tools by lazy { DeviceToolRunner(app, settings) }
    private val runner by lazy { CommandRunner(tools) }

    val serverConfigured get() = server.configured
    val canRegister get() = server.configured && server.hasToken

    /** Queues [event] if its category is on. Returns true when it was new. */
    fun record(event: PhoneEvent): Boolean {
        if (!settings.current.isOn(event.kind)) return false
        return outbox.add(event)
    }

    fun setEnabled(on: Boolean) {
        settings.setEnabled(on)
        if (!on) outbox.clear() // nothing leaves the phone once the master switch is off
        apply()
        if (on && settings.current.registered) BridgeWork.now(app)
    }

    fun setCategory(kind: EventKind, on: Boolean) {
        settings.setCategory(kind, on)
        if (!on) outbox.dropKind(kind)
        apply()
        if (settings.current.enabled && settings.current.registered) BridgeWork.now(app) // tell the server
    }

    fun setLiveTool(tool: String, on: Boolean) {
        settings.setLiveTool(tool, on)
        if (on) connectPush() else if (settings.current.liveTools.isEmpty()) disconnectPush()
        if (settings.current.enabled && settings.current.registered) BridgeWork.now(app) // new capabilities
    }

    /** Start/stop the collectors and the periodic upload to match the switches. */
    fun apply() {
        val s = settings.current
        if (s.enabled && s.registered) {
            FlavorBridge.start(app, this)
            BridgeWork.schedule(app)
        } else {
            FlavorBridge.stop(app)
            BridgeWork.cancel(app)
            if (s.pushEndpoint.isNotEmpty() && !s.registered) disconnectPush()
        }
    }

    /** App start: reconnect push if live tools are on and drain anything still queued on the server. */
    fun onAppStart() {
        apply()
        val s = settings.current
        if (s.enabled && s.registered && s.liveTools.isNotEmpty()) {
            connectPush()
            BridgeWork.commands(app)
        }
    }

    /**
     * Registers with the UnifiedPush distributor (the ntfy app). The endpoint arrives later in
     * [BridgePushService.onNewEndpoint]. Returns false when no distributor is installed.
     */
    fun connectPush(): Boolean {
        if (UnifiedPush.getDistributors(app).isEmpty()) {
            settings.setPushError("no UnifiedPush distributor: install the ntfy app")
            return false
        }
        var ok = true
        UnifiedPush.tryUseCurrentOrDefaultDistributor(app) { found ->
            ok = found
            if (found) UnifiedPush.register(app) else settings.setPushError("pick a distributor (several are installed)")
        }
        return ok
    }

    fun disconnectPush() {
        runCatching { UnifiedPush.unregister(app) }
        settings.setPushEndpoint("")
    }

    val distributor: String? get() = runCatching { UnifiedPush.getAckDistributor(app) }.getOrNull()
    val distributorsInstalled: Boolean get() = runCatching { UnifiedPush.getDistributors(app).isNotEmpty() }.getOrDefault(false)

    /** Live tools the server may ask for (switched on, permitted, and the bridge is on), and whether this phone rings by itself. */
    fun capabilities(): List<String> =
        (tools.available() + listOfNotNull(AlertDesk.CAPABILITY.takeIf { settings.current.enabled && app.pawn.alerts.capable })).sorted()

    /** Fetch pending commands and answer each one (the server marks them delivered on fetch). */
    suspend fun drainCommands(): Int = commandLock.withLock {
        val s = settings.current
        if (!s.enabled || !s.registered || !client.configured) return@withLock 0
        val token = settings.deviceToken
        val pending = withContext(Dispatchers.IO) { client.pendingCommands(s.deviceId, token) }
        Log.i("PawnLink", "commands: ${pending.size} pending")
        var answered = 0
        for (cmd in pending) {
            Log.i("PawnLink", "command ${cmd.id} ${cmd.tool} ${cmd.args.keys.sorted()}")
            val result = runner.run(cmd)
            Log.i("PawnLink", "command ${cmd.id} ${cmd.tool} → ${result?.status ?: "expired"} ${result?.message.orEmpty()}")
            result ?: continue // expired: the server already told the agent
            if (withContext(Dispatchers.IO) { client.postResult(s.deviceId, token, cmd.id, result) }) answered++
        }
        answered
    }

    suspend fun register(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!canRegister) error("set the pawn-server URL and token first")
            val r = client.register(server.token, Build.MODEL ?: "phone")
            settings.saveRegistration(r.deviceId, r.deviceToken)
            apply()
        }
    }

    /** "Forget server data": the server deletes the device and everything it stored; locally we start over. */
    suspend fun forget(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val s = settings.current
            if (s.registered) {
                try {
                    client.delete(s.deviceId, settings.deviceToken)
                } catch (e: PhoneBridgeException) {
                    if (!e.deviceGone) throw e // already gone on the server: fine
                }
            }
            outbox.clear()
            disconnectPush()
            settings.clearRegistration()
            apply()
        }
    }

    /**
     * One upload pass: refresh the samplers, push the category list if it changed, then drain the
     * outbox in batches. Throws [PhoneBridgeException] on failure (the worker decides retry/fail).
     */
    suspend fun upload(): Int = uploadLock.withLock {
        withContext(Dispatchers.IO) {
            val s = settings.current
            if (!s.enabled || !s.registered || !client.configured) return@withContext 0
            FlavorBridge.scan(app, this@PhoneBridge)
            Samplers.sample(app, this@PhoneBridge)
            val token = settings.deviceToken
            try {
                val caps = capabilities()
                val signature = (s.categories.map { it.wire }.sorted() + "|" + s.pushEndpoint + "|" + caps).joinToString(",")
                if (settings.categoriesDirty || signature != settings.syncedSignature) {
                    client.update(s.deviceId, token, s.categories, unifiedPushEndpoint = s.pushEndpoint, capabilities = caps)
                    settings.categoriesDirty = false
                    settings.syncedSignature = signature
                }
                var sent = 0
                while (true) {
                    val rows = outbox.peek(BATCH)
                    if (rows.isEmpty()) break
                    client.sendEvents(s.deviceId, token, rows.map { it.event })
                    outbox.deleteIds(rows.map { it.id }) // accepted, duplicate or rejected: none is worth resending
                    sent += rows.size
                    if (rows.size < BATCH) break
                }
                settings.recordSync(ok = true)
                sent
            } catch (e: PhoneBridgeException) {
                settings.recordSync(ok = false, error = e.message.orEmpty())
                if (e.deviceGone) { settings.clearRegistration(); apply() } // revoked on the server: register again
                throw e
            }
        }
    }

    companion object {
        const val BATCH = 200
    }
}
