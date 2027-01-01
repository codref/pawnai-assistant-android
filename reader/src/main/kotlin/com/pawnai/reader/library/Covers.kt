package com.pawnai.reader.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.pawnai.reader.core.Epub
import com.pawnai.reader.core.Format
import com.pawnai.reader.core.Volume
import java.io.File

/** Small covers for the lists, kept in memory only. */
object Covers {
    fun of(c: Context, v: Volume, width: Int): Bitmap? {
        val own = v.cover.takeIf { it.startsWith("/") }?.let(::File)?.takeIf { it.canRead() }?.readBytes()?.let { small(it, width) }
        return own ?: when (v.format) {
            Format.EPUB -> Epub.cover(File(v.path))?.let { small(it, width) }
            Format.PDF -> PdfiumSource(c, File(v.path)).use { s ->
                val (w, h) = s.size(0)
                Bitmap.createBitmap(width, (width * h / w).toInt().coerceIn(1, width * 2), Bitmap.Config.ARGB_8888).also { s.draw(0, it, 0f, 0f, width / w) }
            }
        }
    }

    private fun small(raw: ByteArray, width: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
        if (o.outWidth <= 0) return null
        o.inJustDecodeBounds = false
        o.inSampleSize = Integer.highestOneBit((o.outWidth / width).coerceAtLeast(1))
        o.inPreferredConfig = Bitmap.Config.RGB_565
        return BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
    }
}
