package com.pawnai.assistant.session

import android.content.Context
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The microphone audio of the last [SECONDS] of a session, for working out why something was misheard.
 * Off unless the user turns it on (Settings → Diagnostics); then each session overwrites
 * `session_last.wav` in the app's own files. Nothing is uploaded.
 */
class SessionDump(private val context: Context, private val enabled: () -> Boolean) {
    private var ring: ShortArray? = null
    private var at = 0
    private var filled = 0

    fun start() {
        ring = if (enabled()) ShortArray(SECONDS * RATE) else null
        at = 0
        filled = 0
    }

    fun push(frame: ShortArray) {
        val r = ring ?: return
        for (v in frame) { r[at] = v; at = (at + 1) % r.size }
        filled = minOf(filled + frame.size, r.size)
    }

    fun save() {
        val r = ring ?: return
        ring = null
        val bytes = ByteBuffer.allocate(HEADER + filled * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(HEADER - 8 + filled * 2); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(filled * 2)
            val from = Math.floorMod(at - filled, r.size)
            for (i in 0 until filled) putShort(r[(from + i) % r.size])
        }.array()
        runCatching { File(context.getExternalFilesDir(null), "session_last.wav").writeBytes(bytes) }
            .onFailure { Log.w("PawnSession", "session dump: ${it.message}") }
    }

    private companion object {
        const val SECONDS = 60
        const val RATE = 16_000
        const val HEADER = 44
    }
}
