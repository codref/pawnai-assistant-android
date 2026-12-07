package com.pawnai.assistant.recorder

/**
 * Where the recorder module logs (a plain JVM module: the app points this at `android.util.Log`).
 * Silent by default, so tests and other hosts need nothing.
 */
object RecorderLog {
    fun interface Sink {
        fun log(level: Level, message: String, error: Throwable?)
    }

    enum class Level { INFO, WARN, ERROR }

    @Volatile var sink: Sink = Sink { _, _, _ -> }

    fun i(message: String) = sink.log(Level.INFO, message, null)
    fun w(message: String, error: Throwable? = null) = sink.log(Level.WARN, message, error)
    fun e(message: String, error: Throwable? = null) = sink.log(Level.ERROR, message, error)

    /** An exception as one line, class included: SDK errors often have a null message. */
    fun describe(e: Throwable): String {
        val name = e::class.simpleName ?: e.javaClass.name
        val msg = e.message?.takeIf { it.isNotBlank() }
        val cause = e.cause?.takeIf { it !== e }?.let { c -> " (caused by ${c::class.simpleName}: ${c.message})" }.orEmpty()
        return (if (msg != null) "$name: $msg" else name) + cause
    }
}
