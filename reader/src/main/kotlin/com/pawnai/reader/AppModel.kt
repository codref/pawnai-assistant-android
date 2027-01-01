package com.pawnai.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pawnai.assistant.sdk.HttpFailure
import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.reader.audio.Narrator
import com.pawnai.reader.core.Annotation
import com.pawnai.reader.core.Book
import com.pawnai.reader.core.Books
import com.pawnai.reader.core.Edit
import com.pawnai.reader.core.Found
import com.pawnai.reader.core.Item
import com.pawnai.reader.core.NotPaired
import com.pawnai.reader.core.Paired
import com.pawnai.reader.core.Policy
import com.pawnai.reader.core.Progress
import com.pawnai.reader.core.ReaderApi
import com.pawnai.reader.core.Report
import com.pawnai.reader.core.Sort
import com.pawnai.reader.core.Store
import com.pawnai.reader.core.Sync
import com.pawnai.reader.core.Tls
import com.pawnai.reader.core.UnreadableBook
import com.pawnai.reader.core.VaultBroken
import com.pawnai.reader.core.Volume
import com.pawnai.reader.core.WrongSecret
import com.pawnai.reader.core.PinLock
import com.pawnai.reader.library.Covers
import com.pawnai.reader.library.OpenBook
import com.pawnai.reader.library.Shelves
import com.pawnai.reader.page.Fonts
import com.pawnai.reader.page.EpdDriver
import com.pawnai.reader.page.PageStyle
import com.pawnai.reader.vault.FingerSensor
import com.pawnai.reader.vault.Opened
import com.pawnai.reader.vault.Vault
import java.io.File
import java.time.Instant
import javax.crypto.Cipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Gate { SETUP, PASSPHRASE, PIN, OPEN }

sealed interface Screen {
    data object Vault : Screen
    /** [annotation]: open at this mark. */
    data class Reader(val id: String, val annotation: String = "") : Screen
    /** A book of the device: by its id, or by its file while it was never opened. */
    data class Book(val key: String, val annotation: String = "") : Screen
    data object Marks : Screen
    data object Settings : Screen
}

/** The main screen's three sides: what happened last, Pawn's library, this device's own files. */
enum class Tab { HOME, PAWN, DEVICE }

data class Prefs(
    val style: PageStyle = PageStyle(), val autoDownload: Boolean = true, val capGb: Int = 4, val idleMinutes: Int = 5, val cleanEvery: Int = 6,
    val lang: String = "", val voice: String = "", val speed: Float = 1f,
    /** A margin note belongs to the lines beside it, not only to its first. */
    val wideNotes: Boolean = true,
    /** Wrong PINs before only the passphrase helps. */
    val pinTries: Int = PinLock.TRIES,
    /** The order of the shelves. */
    val sort: Sort = Sort.NEWEST,
)

/** The app's state and everything it does. Lives as long as the process: that is what keeps the PIN enough. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppModel(private val app: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** One at a time, in order: edits reach the store as they were made. */
    private val disk = Dispatchers.IO.limitedParallelism(1)

    val vault = Vault(app)
    val sensor = FingerSensor(app)
    val fonts by lazy { Fonts(app) }
    val epd: EpdDriver by lazy { EpdDriver.find() }
    val narrator = Narrator(app, this)

    var gate by mutableStateOf(if (vault.exists) Gate.PASSPHRASE else Gate.SETUP)
        private set
    /** The page is hidden: the panel keeps its last picture, so that picture must not be the article. */
    var covered by mutableStateOf(false)
    /** The app is in front, so it may use the sensor. */
    var front by mutableStateOf(false)
    /** The lock screen waits for a finger. */
    var fingerOn by mutableStateOf(false)
        private set
    /** What the sensor last had to say. */
    var fingerNote by mutableStateOf("")
        private set
    /** The vault is set to open with a finger. */
    var fingerSet by mutableStateOf(false)
        private set
    var screen by mutableStateOf<Screen>(Screen.Vault)
        private set
    /** Stays while something is open: Back returns to it. */
    var tab by mutableStateOf(Tab.HOME)
    /** The app may look at the device's files. */
    var filesAllowed by mutableStateOf(false)
        private set
    var scanning by mutableStateOf(false)
        private set
    private var scannedAt = 0L
    /** The server's Pawn is a version without books. */
    var pawnTooOld by mutableStateOf(false)
        private set
    /** Grows when the vault's content changed. */
    var revision by mutableIntStateOf(0)
        private set
    var prefs by mutableStateOf(Prefs())
        private set
    var busy by mutableStateOf(false)
        private set
    var gateError by mutableStateOf("")
    var toast by mutableStateOf("")

    var paired by mutableStateOf(false)
        private set
    var server by mutableStateOf("")
        private set
    var online by mutableStateOf(false)
        private set
    var progress by mutableStateOf<Progress?>(null)
        private set
    var syncError by mutableStateOf("")
        private set
    var lastSync by mutableStateOf("")
        private set
    var lastReport by mutableStateOf<Report?>(null)
        private set

    /** Keys and buttons that turn pages, for whichever screen is up. */
    var onTurn: ((Int) -> Unit)? = null

    private var syncing: Job? = null
    private var soon: Job? = null
    private var ticker: Job? = null
    private var again = false
    private var usedAt = SystemClock.elapsedRealtime()

    init {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { scope.launch { online = true; sync() } }
            override fun onLost(network: Network) { scope.launch { online = false } }
        })
        scope.launch {
            while (isActive) {
                delay(10_000)
                if (gate == Gate.OPEN && SystemClock.elapsedRealtime() - usedAt > prefs.idleMinutes * 60_000L) lock()
            }
        }
    }

    fun touched() { usedAt = SystemClock.elapsedRealtime() }

    fun go(to: Screen) { onTurn = null; screen = to; touched() }

    // ── the gate ─────────────────────────────────────────────────────────────

    fun create(passphrase: String, pin: String) = secret({}) { vault.create(passphrase.toCharArray(), pin.toCharArray()) }
    fun unlock(passphrase: String) = secret({ gateError = "Wrong passphrase." }) { vault.unlock(passphrase.toCharArray()) }
    fun unlockPin(pin: String) = secret({
        if (vault.pinWorks) gateError = "Wrong PIN. Tries left: ${vault.pinTries}."
        else { gate = Gate.PASSPHRASE; gateError = "Too many wrong PINs. The passphrase opens the vault." }
    }) { vault.unlockWithPin(pin.toCharArray()) }

    /** Between the PIN and the passphrase, while both open the vault. */
    fun usePassphrase(yes: Boolean) {
        if (busy) return
        gateError = ""
        gate = if (!yes && vault.pinWorks) Gate.PIN else Gate.PASSPHRASE
    }

    // The finger. It never stands in the way: the PIN pad is there all the time, and after a few misses the sensor
    // is left alone until the next lock.

    private var hearing: Job? = null
    private var ear: CancellationSignal? = null
    private var misses = 0
    private var restarts = 0

    fun listen() {
        deaf()
        hearing = scope.launch {
            val cipher = withContext(disk) { vault.fingerCipher() }
            if (cipher == null) return@launch giveUp("The fingerprints on this device changed. Use the PIN.")
            ear = sensor.listen(cipher, object : FingerSensor.On {
                override fun match(cipher: Cipher) { ear = null; secret({ giveUp("The finger did not open the vault. Use the PIN.") }) { vault.unlockWithFinger(cipher) } }
                override fun miss(hint: String) {
                    if (++misses >= FINGER_MISSES) giveUp("Fingerprint not recognised. Use the PIN or the passphrase.")
                    else fingerNote = hint.ifEmpty { "Not recognised" } + ". Try again, or use the PIN."
                }
                override fun stopped(blocked: Boolean, canceled: Boolean) {
                    ear = null
                    if (canceled && restarts++ < 3) hearing = scope.launch { delay(700); listen() }
                    else giveUp(if (blocked) "Too many tries at the sensor: it rests for a while. Use the PIN." else "The sensor does not answer. Use the PIN or the passphrase.")
                }
            }) ?: return@launch giveUp("The sensor does not answer. Use the PIN or the passphrase.")
        }
    }

    fun deaf() { hearing?.cancel(); hearing = null; ear?.cancel(); ear = null }

    private fun giveUp(why: String) { deaf(); fingerOn = false; fingerNote = why }

    /** Only the device's settings can register a finger; here it is only allowed to open the vault. */
    fun useFinger(on: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            fingerSet = withContext(disk) { vault.useFinger(on) }
            busy = false
            toast = if (fingerSet) "Your finger opens the vault now" else if (on) "The device's key store refused. Use the PIN." else "Fingerprint turned off"
        }
    }

    private fun secret(wrong: () -> Unit, open: () -> Unit) {
        if (busy) return
        busy = true
        gateError = ""
        scope.launch {
            // Behind a lock that is still being carried out, never beside it.
            val problem = withContext(disk) {
                try { open(); null } catch (e: Exception) { e }
            }
            busy = false
            when (problem) {
                null -> entered()
                is WrongSecret -> wrong()
                is VaultBroken -> gateError = "This device's key store no longer holds the vault's key, so the vault cannot be opened. Erase it below and sync again."
                else -> gateError = "The vault did not open (${problem.javaClass.simpleName})."
            }
        }
    }

    private suspend fun entered() {
        val o = vault.opened ?: return
        withContext(disk) {
            val s = o.store
            val p = readPrefs(s)
            val srv = s.meta("server"); val dev = s.meta("device"); val last = s.meta("last_sync")
            vault.tries = p.pinTries
            val set = vault.fingerWorks
            withContext(Dispatchers.Main) { fingerSet = set; prefs = p; server = srv; paired = dev.isNotEmpty(); lastSync = last }
        }
        touched()
        covered = false
        gate = Gate.OPEN
        fingerOn = false
        if (vault.fingerLost) { vault.fingerLost = false; toast = "The fingerprints on this device changed. Turn the finger on again in Settings." }
        revision++
        narrator.vaultOpened()
        lookForBooks()
        ticker = scope.launch { while (isActive) { sync(); delay(15 * 60_000L) } }
    }

    fun lock() {
        if (gate != Gate.OPEN) return
        narrator.vaultLocking()
        covered = true
        gate = if (vault.pinWorks) Gate.PIN else Gate.PASSPHRASE
        gateError = ""
        misses = 0; restarts = 0; fingerNote = ""
        fingerOn = gate == Gate.PIN && vault.fingerWorks && sensor.present
        ticker?.cancel(); soon?.cancel(); syncing?.cancel()
        progress = null
        pictures.clear()
        covers.clear()
        scannedAt = 0
        toast = ""
        // After the edits already on their way to the store.
        scope.launch(disk) { vault.lock() }
    }

    fun erase() {
        narrator.stop()
        scope.launch {
            ticker?.cancel(); syncing?.cancel()
            val a = api()
            withContext(Dispatchers.IO) { runCatching { a?.unpair() } }
            withContext(disk) { vault.wipe() }
            screen = Screen.Vault
            paired = false; server = ""; lastSync = ""; gateError = ""
            gate = Gate.SETUP
            fingerSet = false
        }
    }

    // ── store ────────────────────────────────────────────────────────────────

    /** Runs [block] on the open vault; null when it was locked meanwhile. */
    suspend fun <T> read(block: (Opened) -> T): T? = withContext(Dispatchers.IO) {
        val o = vault.opened ?: return@withContext null
        try { block(o) } catch (e: IllegalStateException) { if (vault.opened === o) throw e else null }
    }

    fun write(refresh: Boolean = true, block: (Opened) -> Unit) {
        val o = vault.opened ?: return
        scope.launch {
            withContext(disk) { block(o) }
            if (refresh) revision++
        }
    }

    fun edit(e: Edit) {
        write(refresh = false) { if (e is Edit.Put) it.store.edit(e.annotation) else it.store.delete((e as Edit.Drop).id) }
        // Not at once: a note is many strokes, and Pawn should read the finished one.
        syncSoon(20_000)
    }

    /** Off this reader, not out of Pawn. */
    fun remove(item: Item) {
        if (narrator.item == item.id) narrator.stop()
        write { o -> o.store.remove(item.id).forEach(o.files::delete) }
        toast = "Removed from this reader"
    }

    /** The row's checkbox: the article's text on this device, or only its line on the list. */
    fun keepHere(item: Item, yes: Boolean) {
        if (!yes) {
            if (narrator.item == item.id) narrator.stop()
            write { o -> o.store.unload(item.id).forEach(o.files::delete) }
            toast = "Off this device. Tick it to fetch it again"
            return
        }
        toast = "Fetching it"
        scope.launch { toast = fetch(item) ?: "On this device" }
    }

    fun restore(item: Item) {
        write { it.store.restore(item.id) }
        toast = "Back on its shelf"
        syncSoon(1_000)
    }

    fun change(p: Prefs) {
        prefs = p
        vault.tries = p.pinTries
        write(refresh = false) { writePrefs(it.store, p) }
    }

    suspend fun reduced(id: String): Boolean = read { it.store.reduced(id) } == true
    fun reduce(id: String, on: Boolean) = write(refresh = false) { it.store.setReduced(id, on) }

    suspend fun annotations(item: String): List<Annotation> = read { it.store.annotations(item) }.orEmpty()

    private val pictures = object : LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Bitmap>) = size > 8
    }

    /** A picture of an article, decrypted into memory. */
    fun picture(item: String, name: String): Bitmap? = synchronized(pictures) { pictures[name] } ?: runCatching {
        val o = vault.opened ?: return null
        val raw = o.files.read(item, name)
        BitmapFactory.decodeByteArray(raw, 0, raw.size)
    }.getOrNull()?.also { synchronized(pictures) { pictures[name] = it } }

    // ── the device's own books ───────────────────────────────────────────────

    /** Looks for files that came, moved or went. Not again within a few minutes, unless [now]. */
    fun lookForBooks(now: Boolean = false) {
        filesAllowed = Shelves.allowed(app)
        if (gate != Gate.OPEN || !filesAllowed || scanning) return
        if (!now && scannedAt > 0 && SystemClock.elapsedRealtime() - scannedAt < 10 * 60_000L) return
        val o = vault.opened ?: return
        scanning = true
        scope.launch {
            try {
                val (found, facts) = withContext(Dispatchers.IO) { Shelves.scan(app) to Shelves.facts(app) }
                if (found != null && vault.opened === o) withContext(disk) { if (vault.opened === o) { o.store.books.scanned(found); o.store.books.facts(facts) } }
                scannedAt = SystemClock.elapsedRealtime()
            } finally {
                scanning = false
            }
            revision++
        }
    }

    /** Opens a book of this device. The first time its file is read once, to know it again and to divide it. */
    suspend fun openBook(key: String): OpenBook {
        val o = vault.opened ?: throw UnreadableBook("The vault is locked.")
        return withContext(Dispatchers.IO) {
            val books = o.store.books
            val path = if (Books.isBook(key)) books.get(key)?.path.orEmpty() else key
            val f = File(path)
            if (path.isEmpty() || !f.isFile) throw UnreadableBook("The file of this book is no longer on this device. Your marks are still here.")
            val id = books.idAt(Found(path, f.length(), f.lastModified())).ifEmpty { Books.idOf(f) }
            // The device's own reader may have gone on in this book since the last look at its library.
            val fact = Shelves.facts(app).filter { it.path == path }
            if (fact.isNotEmpty()) withContext(disk) { books.facts(fact) }
            val file = OpenBook.file(app, path, books.get(id)?.card)
            try {
                OpenBook(withContext(disk) { books.opened(path, id, file.card) }, file)
            } catch (e: Throwable) {
                file.close()
                throw e
            }
        }
    }

    suspend fun book(id: String): Book? = read { it.store.books.get(id) }

    fun keepOut(id: String, on: Boolean) {
        write { it.store.books.keepOut(id, on) }
        if (!on) syncSoon(1_000)
    }

    /** A chat in the portal about an article, a book, a chapter or a mark. */
    fun discuss(id: String, annotation: String = "", part: Int? = null) {
        val o = vault.opened ?: return
        scope.launch {
            val may = withContext(disk) { o.store.discuss(id, annotation, part) }
            toast = when {
                !may -> "You keep this book out of Pawn"
                paired && online -> "The chat opens in Pawn's portal"
                else -> "The chat opens in Pawn's portal after the next sync"
            }
            revision++
            if (may) syncSoon(500)
        }
    }

    private val covers = object : LinkedHashMap<String, Bitmap?>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Bitmap?>) = size > 80
    }

    /** The covers of [list], small; a book without one is left out. All at once: the panel should not follow each. */
    suspend fun covers(list: List<Volume>, width: Int): Map<String, Bitmap> = withContext(Dispatchers.IO) {
        buildMap {
            for (v in list) if (v.here) {
                val seen = synchronized(covers) { if (v.path in covers) covers[v.path] to true else null to false }
                val b = if (seen.second) seen.first else runCatching { Covers.of(app, v, width) }.getOrNull().also { synchronized(covers) { covers[v.path] = it } }
                if (b != null) put(v.key, b)
            }
        }
    }

    // ── server ───────────────────────────────────────────────────────────────

    private fun http(url: String, pin: String) = PawnHttp(url, connectMs = 6_000, readMs = 20_000).apply { prepare = Tls.pin(pin) }

    fun api(): ReaderApi? = runCatching {
        val s = vault.opened?.store ?: return null
        val device = s.meta("device").ifEmpty { return null }
        ReaderApi(http(s.meta("server"), s.meta("pin_cert")), Paired(device, s.meta("token")))
    }.getOrNull()

    data class Look(val url: String, val fingerprint: String = "", val trusted: Boolean = false, val plain: Boolean = false, val error: String = "")

    /** First contact: whose certificate is it? */
    suspend fun look(address: String): Look = withContext(Dispatchers.IO) {
        val url = address.trim().trimEnd('/').let { if ("://" in it) it else "https://$it" }
        when {
            url.startsWith("http://") -> Look(url, plain = true)
            !url.startsWith("https://") -> Look(url, error = "The address must start with https:// or http://")
            else -> try {
                val seen = Tls.look(url)
                Look(url, seen.fingerprint, seen.trusted)
            } catch (e: Exception) {
                Look(url, error = "No secure answer from this address. Check it, and that this device is on the same network.")
            }
        }
    }

    /** Null when paired, else what went wrong. */
    suspend fun pair(look: Look, code: String): String? {
        val o = vault.opened ?: return "The vault is locked."
        val cert = if (look.trusted || look.plain) "" else look.fingerprint
        val problem = withContext(Dispatchers.IO) {
            try {
                val p = ReaderApi.pair(http(look.url, cert), code, "${Build.MANUFACTURER} ${Build.MODEL}".trim(), "android-${Build.VERSION.SDK_INT}")
                o.store.setMeta("server", look.url)
                o.store.setMeta("pin_cert", cert)
                o.store.setMeta("token", p.token)
                o.store.setMeta("device", p.deviceId)
                null
            } catch (e: Exception) {
                explain(e, pairing = true)
            }
        }
        if (problem == null) { server = look.url; paired = true; syncError = ""; sync() }
        return problem
    }

    fun unpair() {
        val a = api()
        scope.launch {
            syncing?.cancel()
            withContext(Dispatchers.IO) { runCatching { a?.unpair() } }
            withContext(disk) { vault.opened?.store?.run { listOf("device", "token", "pin_cert").forEach { setMeta(it, "") } } }
            paired = false
        }
    }

    fun syncSoon(ms: Long) {
        soon?.cancel()
        soon = scope.launch { delay(ms); sync() }
    }

    fun sync() {
        if (gate != Gate.OPEN || !paired) return
        if (syncing?.isActive == true) { again = true; return }
        val o = vault.opened ?: return
        val a = api() ?: return
        val p = prefs
        syncing = scope.launch {
            val me = coroutineContext
            progress = Progress(Progress.Step.LISTING)
            var shown = 0L
            val problem = withContext(Dispatchers.IO) {
                try {
                    val metrics = app.resources.displayMetrics
                    val report = Sync(o.store, o.files, a, Policy(p.autoDownload, p.capGb.toLong() shl 30, minOf(metrics.widthPixels, 1400)), openBook = { b -> runCatching { OpenBook.file(app, b.path, b.card) }.getOrNull() }).run({ !me.isActive }) { step ->
                        // The panel cannot follow every article: once in two seconds is plenty.
                        val t = SystemClock.elapsedRealtime()
                        if (t - shown > 2_000) { shown = t; scope.launch { if (me.isActive) { progress = step; revision++ } } }
                    }
                    if (me.isActive) o.store.setMeta("last_sync", Instant.now().toString())
                    scope.launch { lastReport = report }
                    null
                } catch (e: Exception) {
                    if (vault.opened !== o) return@withContext null // locked under our feet
                    e
                }
            }
            progress = null
            if (gate != Gate.OPEN) return@launch
            syncError = problem?.let { explain(it) }.orEmpty()
            if (problem is NotPaired) paired = false
            if (problem == null) { lastSync = Instant.now().toString(); pawnTooOld = read { it.store.books.tooOld } ?: false }
            revision++
            if (again) { again = false; syncSoon(500) }
        }
    }

    fun explain(e: Exception, pairing: Boolean = false): String = when {
        e is NotPaired -> "Pawn no longer knows this reader. Pair it again: your articles and notes are still here."
        e !is HttpFailure -> "It did not work (${e.javaClass.simpleName})."
        e.code == 401 && pairing -> "Wrong or expired code. Make a new one in the portal."
        e.code == 404 && pairing -> "This server does not know Pawn Reader yet. Update Pawn on the server."
        e.kind == HttpFailure.Kind.UNREACHABLE -> "Pawn is not reachable."
        e.kind == HttpFailure.Kind.TIMEOUT || e.kind == HttpFailure.Kind.LOST -> "The connection broke off."
        else -> e.detail ?: "Pawn answered with an error (${e.code})."
    }

    /** Fetches an article that is not on the device yet. Null when it is there now. */
    suspend fun fetch(item: Item): String? {
        val o = vault.opened ?: return "The vault is locked."
        val a = api() ?: return "Pair with Pawn to get this article."
        return withContext(Dispatchers.IO) {
            try { o.store.wanted(item.id); Sync(o.store, o.files, a).download(item.id); null } catch (e: Exception) { explain(e) }
        }.also { revision++ }
    }

    /** One call to the server from a screen; the answer, or null after saying what went wrong. */
    fun ask(done: String = "", call: (ReaderApi) -> Unit) {
        val a = api()
        if (a == null) { toast = "Pair with Pawn first."; return }
        scope.launch {
            toast = withContext(Dispatchers.IO) { try { call(a); done } catch (e: Exception) { explain(e) } }
        }
    }

    // ── settings in the vault ────────────────────────────────────────────────

    private fun readPrefs(s: Store): Prefs {
        val d = Prefs()
        fun m(k: String) = s.meta("pref.$k")
        return Prefs(
            PageStyle(m("size").toFloatOrNull() ?: d.style.size, m("mono") == "true", m("margin_right") != "false", m("margin").toFloatOrNull() ?: d.style.margin),
            m("auto") != "false", m("cap").toIntOrNull() ?: d.capGb, m("idle").toIntOrNull() ?: d.idleMinutes, m("clean").toIntOrNull() ?: d.cleanEvery,
            m("lang"), m("voice"), m("speed").toFloatOrNull() ?: 1f, m("wide_notes") != "false",
            m("pin_tries").toIntOrNull()?.takeIf { it in PinLock.CHOICES } ?: d.pinTries,
            Sort.entries.firstOrNull { it.name == m("sort") } ?: d.sort,
        )
    }

    private fun writePrefs(s: Store, p: Prefs) = mapOf(
        "size" to p.style.size, "mono" to p.style.mono, "margin_right" to p.style.marginRight, "margin" to p.style.margin, "auto" to p.autoDownload,
        "cap" to p.capGb, "idle" to p.idleMinutes, "clean" to p.cleanEvery, "lang" to p.lang, "voice" to p.voice, "speed" to p.speed, "wide_notes" to p.wideNotes, "pin_tries" to p.pinTries, "sort" to p.sort.name,
    ).forEach { (k, v) -> s.setMeta("pref.$k", v.toString()) }

    private companion object {
        /** Fewer than the five after which Android itself blocks the sensor. */
        const val FINGER_MISSES = 3
    }
}
