package com.pawnai.reader.core

import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.SeekableByteChannel

/**
 * Pictures and audio on disk: AES-GCM in 64 KB segments (Tink), so a player can seek without the file ever being
 * written in the clear. Names are random; the item a file belongs to is part of what is authenticated, so
 * files cannot be swapped around.
 */
class VaultFiles(private val dir: File, key: ByteArray) {
    private val stream = AesGcmHkdfStreaming(key, "HmacSha256", 32, 1 shl 16, 0)

    init {
        dir.mkdirs()
    }

    fun file(name: String): File {
        require(NAME.matches(name)) { "not a vault file name" }
        return File(dir, name)
    }

    /** Encrypts [source] into a new file and returns its name. Nothing is left behind when it fails. */
    fun write(owner: String, source: InputStream, onBytes: (Long) -> Unit = {}): String {
        val name = Crypto.bytes(16).joinToString("") { "%02x".format(it) }
        val part = File(dir, "$name.part")
        try {
            stream.newEncryptingStream(part.outputStream(), owner.toByteArray()).use { out ->
                val buf = ByteArray(1 shl 16)
                var total = 0L
                while (true) {
                    val n = source.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    total += n
                    onBytes(total)
                }
            }
            if (!part.renameTo(file(name))) throw IOException("could not store the file")
            return name
        } finally {
            part.delete()
        }
    }

    fun read(owner: String, name: String): ByteArray = stream.newDecryptingStream(file(name).inputStream(), owner.toByteArray()).use { it.readBytes() }

    /** For a player: random access, decrypted segment by segment in memory. */
    fun channel(owner: String, name: String): SeekableByteChannel =
        stream.newSeekableDecryptingChannel(RandomAccessFile(file(name), "r").channel, owner.toByteArray())

    fun delete(name: String) {
        file(name).delete()
    }

    fun used(): Long = dir.listFiles().orEmpty().sumOf { it.length() }

    /** Removes files the database does not know: a download cut by a crash. */
    fun sweep(known: Set<String>) {
        dir.listFiles().orEmpty().filter { it.name !in known }.forEach { it.delete() }
    }

    private companion object {
        val NAME = Regex("[0-9a-f]{32}")
    }
}
