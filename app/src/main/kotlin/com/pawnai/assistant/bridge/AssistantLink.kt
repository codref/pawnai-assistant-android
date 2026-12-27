package com.pawnai.assistant.bridge

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pawnai.assistant.pawn
import com.pawnai.assistant.phonebridge.PhoneBridgeClient
import com.pawnai.assistant.phonebridge.PhoneBridgeException
import com.pawnai.assistant.phonebridge.Presence
import com.pawnai.assistant.phonebridge.WakeClip
import com.pawnai.assistant.phonebridge.WakeRing
import com.pawnai.assistant.phonebridge.Wav
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * This phone as one of the user's voice assistants on pawn-server (pawnai docs/ASSISTANTS.md):
 *
 * - **Presence**: active while a session runs or a call is on, idle otherwise, so pawn-agent speaks
 *   where the user is (`assistant_speak --device auto`).
 * - **Wake clips** (opt-in, Wi-Fi only): the ~2 s that triggered each "hey pawn", labelled
 *   `confirmed` (a request followed) or `false_wake` (nothing was said), for the shared training on
 *   the laptop.
 * - **Wake model** (opt-in): the model the laptop published replaces the bundled one when its
 *   checksum changes; [WakeModels.current] is what the detector loads.
 *
 * Identity is the phone-bridge registration. Everything here is best effort: an older server (404)
 * just turns the feature off until the next app start.
 */
class AssistantLink(context: Context, private val settings: BridgeSettings, private val client: PhoneBridgeClient, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("assistant_link", Context.MODE_PRIVATE)
    @Volatile private var presenceUnsupported = false
    @Volatile private var lastPresence: Presence? = null

    /** Filled by the wake thread; snapshotted when a wake fires. */
    val ring = WakeRing()
    @Volatile private var pending: Pair<ShortArray, Float>? = null
    @Volatile var lastWakeAtMs: Long? = null; private set

    var shareWakeClips: Boolean
        get() = prefs.getBoolean(KEY_SHARE_CLIPS, false)
        set(v) { prefs.edit().putBoolean(KEY_SHARE_CLIPS, v).apply(); if (v) WakeLinkWork.now(app) }

    var useServerModel: Boolean
        get() = prefs.getBoolean(KEY_SERVER_MODEL, false)
        set(v) { prefs.edit().putBoolean(KEY_SERVER_MODEL, v).apply(); if (v) WakeLinkWork.now(app) else WakeModels.clear(app) }

    private val registered get() = settings.current.registered && client.configured

    // ── Presence ──────────────────────────────────────────────────────────────

    fun reportPresence(inSession: Boolean, onCall: Boolean = false, headset: Boolean = false) {
        if (!registered || presenceUnsupported) return
        val p = Presence.of(inSession, onCall, headset, lastWakeAtMs)
        if (p == lastPresence) return
        lastPresence = p
        val id = settings.current.deviceId
        scope.launch(Dispatchers.IO) {
            try {
                client.presence(id, settings.deviceToken, p)
            } catch (e: PhoneBridgeException) {
                if (e.code == 404 || e.code == 405) presenceUnsupported = true
                Log.i(TAG, "presence not sent: ${e.message}")
                lastPresence = null
            }
        }
    }

    // ── Wake clips ────────────────────────────────────────────────────────────

    /** Wake thread: keep the audio that just triggered (labelled later by the session). */
    fun armClip(score: Float) {
        lastWakeAtMs = System.currentTimeMillis()
        if (!shareWakeClips) return
        pending = ring.snapshot() to score
        ring.clear()
    }

    /** Session: what followed the wake. The first call wins; later ones are no-ops. */
    fun resolveClip(label: String) {
        val (pcm, score) = pending ?: return
        pending = null
        if (!shareWakeClips || pcm.size < 8_000) return
        val dir = File(app.filesDir, INBOX).apply { mkdirs() }
        val files = dir.listFiles().orEmpty().sortedBy { it.name }
        files.take((files.size - MAX_QUEUED + 1).coerceAtLeast(0)).forEach { it.delete() } // bounded queue
        File(dir, "${System.currentTimeMillis()}_${label}_${"%.2f".format(java.util.Locale.ROOT, score)}.wav").writeBytes(Wav.pcm16(pcm))
        WakeLinkWork.now(app)
    }

    /** Upload queued clips (unmetered worker). Returns how many left the phone. */
    fun uploadClips(): Int {
        if (!registered) return 0
        val dir = File(app.filesDir, INBOX)
        var sent = 0
        for (f in dir.listFiles().orEmpty().sortedBy { it.name }) {
            val parts = f.nameWithoutExtension.split('_')
            val ts = parts.getOrNull(0)?.toLongOrNull()
            val label = parts.drop(1).dropLast(1).joinToString("_")
            val score = parts.lastOrNull()?.toFloatOrNull()
            if (ts == null || score == null || label !in WakeClip.LABELS) { f.delete(); continue }
            try {
                client.uploadWakeClip(settings.current.deviceId, settings.deviceToken, WakeClip(label, score, ts, f.readBytes()))
                f.delete(); sent++
            } catch (e: PhoneBridgeException) {
                if (e.code == 404) { Log.i(TAG, "server has no wake clip store"); return sent }
                if (e.code == 413 || e.code == 422) { f.delete(); continue } // the server will never take it
                throw e
            }
        }
        return sent
    }

    /** Download the server's active model when it changed. True when a new one was installed. */
    fun refreshModel(): Boolean {
        if (!registered || !useServerModel) return false
        val id = settings.current.deviceId
        val info = (try { client.currentWakeModel(id, settings.deviceToken) } catch (e: PhoneBridgeException) {
            if (e.code == 404) return false else throw e
        }) ?: return false
        if (prefs.getString(KEY_MODEL_SHA, null) == info.sha256 && WakeModels.current(app) != null) return false
        val bytes = client.downloadWakeModel(id, settings.deviceToken, info.version)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (sha != info.sha256) { Log.w(TAG, "wake model ${info.version}: checksum mismatch, ignored"); return false }
        WakeModels.install(app, bytes)
        prefs.edit().putString(KEY_MODEL_SHA, sha).putString(KEY_MODEL_VERSION, info.version).apply()
        Log.i(TAG, "wake model ${info.version} installed (takes effect when hands-free restarts)")
        return true
    }

    val modelVersion: String? get() = if (WakeModels.current(app) != null) prefs.getString(KEY_MODEL_VERSION, null) else null
    val queuedClips: Int get() = File(app.filesDir, INBOX).listFiles()?.size ?: 0

    companion object {
        private const val TAG = "PawnLink"
        private const val INBOX = "wake_inbox"
        private const val MAX_QUEUED = 200
        private const val KEY_SHARE_CLIPS = "share_wake_clips"
        private const val KEY_SERVER_MODEL = "use_server_model"
        private const val KEY_MODEL_SHA = "model_sha"
        private const val KEY_MODEL_VERSION = "model_version"
    }
}

/** Where a downloaded wake model lives; [WakeWordDetector] prefers it over the bundled asset. */
object WakeModels {
    private fun file(context: Context) = File(context.filesDir, "models/wake/hey_pawn.server.onnx")

    fun current(context: Context): File? = file(context).takeIf { it.isFile && it.length() > 0 }

    fun install(context: Context, bytes: ByteArray) {
        val f = file(context).apply { parentFile?.mkdirs() }
        val tmp = File(f.parentFile, f.name + ".part")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    fun clear(context: Context) { file(context).delete() }
}

/** Uploads queued wake clips and refreshes the wake model, on unmetered networks only. */
class WakeLinkWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val link = applicationContext.pawn.link
        return try {
            withContext(Dispatchers.IO) {
                link.uploadClips()
                link.refreshModel()
            }
            Result.success()
        } catch (e: PhoneBridgeException) {
            if (e.transient && runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }
}

object WakeLinkWork {
    private const val NAME = "assistant-wake-link"
    private val wifi = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()

    fun now(context: Context) {
        val req = OneTimeWorkRequestBuilder<WakeLinkWorker>()
            .setConstraints(wifi)
            .setInitialDelay(30, TimeUnit.SECONDS) // batch a few wakes together
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, req)
    }
}
