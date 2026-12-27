package com.pawnai.assistant.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import coil3.ImageLoader
import coil3.asDrawable
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.pawnai.assistant.ui.hud.CoverArt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Artwork by library item: links change every day, the picture does not, so it is kept under the item's
 * id. Without a picture (or a connection) the drawn cover takes its place.
 */
class Covers(private val context: Context) {
    val loader: ImageLoader by lazy {
        ImageLoader.Builder(context)
            .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("covers")).maxSizeBytes(120L * 1024 * 1024).build() }
            .build()
    }
    private val drawn = LruCache<String, Bitmap>(12)

    /** A request for [url], found again under [id] whatever the link was. */
    fun request(id: String, url: String, sizePx: Int): ImageRequest = ImageRequest.Builder(context)
        .data(url)
        .size(sizePx)
        .apply { if (id.isNotEmpty()) { diskCacheKey("cover:$id"); memoryCacheKey("cover:$id@$sizePx") } }
        .networkCachePolicy(if (url.startsWith("http")) CachePolicy.ENABLED else CachePolicy.DISABLED)
        .build()

    /** The picture, or the drawn one for [seed]. */
    suspend fun bitmap(id: String, url: String, seed: String, sizePx: Int = SIZE): Bitmap {
        if (url.isNotEmpty()) {
            val found = loader.execute(request(id, url, sizePx).newBuilder().allowHardware(false).build())
            if (found is SuccessResult) return found.image.asDrawable(context.resources).let { d ->
                Bitmap.createBitmap(d.intrinsicWidth.coerceIn(1, sizePx), d.intrinsicHeight.coerceIn(1, sizePx), Bitmap.Config.ARGB_8888).also {
                    d.setBounds(0, 0, it.width, it.height); d.draw(Canvas(it))
                }
            }
        }
        return drawn(seed, sizePx)
    }

    fun drawn(seed: String, sizePx: Int = SIZE): Bitmap = drawn.get("$seed@$sizePx") ?: Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).also {
        CoverArt.of(seed).draw(Canvas(it), sizePx.toFloat())
        drawn.put("$seed@$sizePx", it)
    }

    companion object {
        const val SIZE = 512
        /** An address for the media session: which picture, and what to draw without one. */
        fun uri(id: String, url: String, seed: String): Uri = Uri.Builder().scheme(MediaLinks.SCHEME).authority("cover")
            .appendQueryParameter("id", id).appendQueryParameter("url", url).appendQueryParameter("seed", seed).build()
    }
}

/** Pictures for the notification and the lock screen. */
@OptIn(UnstableApi::class)
class CoverBitmaps(private val covers: Covers, private val scope: CoroutineScope) : BitmapLoader {
    override fun supportsMimeType(mimeType: String) = false
    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        SettableFuture.create<Bitmap>().apply { setException(UnsupportedOperationException("artwork comes by address")) }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val out = SettableFuture.create<Bitmap>()
        scope.launch(Dispatchers.Default) {
            runCatching {
                covers.bitmap(uri.getQueryParameter("id").orEmpty(), uri.getQueryParameter("url").orEmpty(), uri.getQueryParameter("seed").orEmpty())
            }.onSuccess { out.set(it) }.onFailure { out.setException(it) }
        }
        return out
    }
}
