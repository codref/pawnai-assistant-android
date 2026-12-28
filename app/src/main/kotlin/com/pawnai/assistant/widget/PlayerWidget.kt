package com.pawnai.assistant.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.R
import com.pawnai.assistant.pawn
import com.pawnai.assistant.playback.Deck
import com.pawnai.assistant.sdk.name
import com.pawnai.assistant.session.SessionLauncherActivity
import com.pawnai.assistant.ui.hud.Pawn
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What the widget shows. Two equal ones look the same, so nothing is drawn again for a second gone by. */
data class WidgetFace(
    val title: String, val sub: String, val playing: Boolean, val skips: Boolean,
    val coverId: String = "", val coverUrl: String = "", val coverSeed: String = "pawn|",
) {
    companion object {
        fun of(deck: Deck, absolute: (String) -> String): WidgetFace {
            deck.radio?.let { r -> return WidgetFace(r.name, r.nowPlaying.ifEmpty { "radio" }, deck.playing, false, "radio:${r.id}", r.logo, "${r.name}|radio") }
            val e = deck.current ?: return WidgetFace("Pawn", "nothing playing", playing = false, skips = false)
            val t = e.track()
            val sub = if (deck.remote.isNotEmpty()) "on ${deck.remote}" else listOf(t.podcast, t.artist, t.collection).firstOrNull { it.isNotEmpty() }.orEmpty()
            return WidgetFace(t.name, sub, deck.playing, true, e.itemId, if (e.coverUrl.isEmpty()) "" else absolute(e.coverUrl), e.coverSeed)
        }
    }
}

/** The home-screen player: cover, title, controls, and a button to talk to Pawn. */
class PlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = later(context) { draw(it, WidgetFace.of(it.playback.deck.value, it.device::absolute)) }

    override fun onReceive(context: Context, intent: Intent) {
        val hub = context.pawn.playback
        when (intent.action) {
            ACTION_TOGGLE -> later(context) { hub.toggle() }
            ACTION_NEXT -> later(context) { hub.next() }
            ACTION_PREV -> later(context) { hub.prev() }
            else -> super.onReceive(context, intent)
        }
    }

    /** A receiver is gone when it returns: hold it until [work] is done. */
    private fun later(context: Context, work: suspend (AppContainer) -> Unit) {
        val pending = goAsync()
        context.pawn.scope.launch {
            try { work(context.pawn) } catch (e: Exception) { Log.w(TAG, "widget: ${e.message}") } finally { pending.finish() }
        }
    }

    companion object {
        private const val TAG = "PawnWidget"
        private const val ACTION_TOGGLE = "com.pawnai.assistant.widget.TOGGLE"
        private const val ACTION_NEXT = "com.pawnai.assistant.widget.NEXT"
        private const val ACTION_PREV = "com.pawnai.assistant.widget.PREV"

        /** Follow the player for as long as the process lives. */
        @OptIn(FlowPreview::class)
        fun follow(app: AppContainer) {
            app.scope.launch {
                app.playback.deck.map { WidgetFace.of(it, app.device::absolute) }.distinctUntilChanged().debounce(150).collect { face ->
                    runCatching { draw(app, face) }.onFailure { Log.w(TAG, "widget: ${it.message}") }
                }
            }
        }

        /** The launcher can place one when asked. */
        fun canAdd(context: Context): Boolean = AppWidgetManager.getInstance(context).isRequestPinAppWidgetSupported && ids(context).isEmpty()

        fun add(context: Context) { AppWidgetManager.getInstance(context).requestPinAppWidget(ComponentName(context, PlayerWidget::class.java), null, null) }

        /** The three sizes as they look now (diagnostics). */
        internal suspend fun previews(app: AppContainer): List<Triple<Int, Int, RemoteViews>> {
            val face = WidgetFace.of(app.playback.deck.value, app.device::absolute)
            val cover = framed(app.covers.bitmap(face.coverId, face.coverUrl, face.coverSeed, COVER_PX))
            return listOf(Triple(170, 64, R.layout.widget_small), Triple(330, 68, R.layout.widget_row), Triple(330, 130, R.layout.widget_tall)).map { (w, h, l) -> Triple(w, h, views(app, l, face, cover, w, h)) }
        }

        private fun ids(context: Context) = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, PlayerWidget::class.java))

        private suspend fun draw(app: AppContainer, face: WidgetFace) {
            val ids = ids(app)
            if (ids.isEmpty()) return
            val cover = framed(app.covers.bitmap(face.coverId, face.coverUrl, face.coverSeed, COVER_PX))
            AppWidgetManager.getInstance(app).updateAppWidget(ids, RemoteViews(mapOf(
                SizeF(150f, 48f) to views(app, R.layout.widget_small, face, cover, 150, 60),
                SizeF(250f, 48f) to views(app, R.layout.widget_row, face, cover, 320, 68),
                SizeF(250f, 118f) to views(app, R.layout.widget_tall, face, cover, 320, 130),
            )))
        }

        private fun views(context: Context, layout: Int, face: WidgetFace, cover: Bitmap, w: Int, h: Int) = RemoteViews(context.packageName, layout).apply {
            setImageViewBitmap(R.id.widget_frame, frame(w, h))
            setImageViewBitmap(R.id.widget_cover, cover)
            setImageViewResource(R.id.widget_play, if (face.playing) R.drawable.widget_pause else R.drawable.widget_play)
            setContentDescription(R.id.widget_play, if (face.playing) "Pause" else "Play")
            if (layout != R.layout.widget_small) {
                setTextViewText(R.id.widget_title, face.title)
                setTextViewText(R.id.widget_sub, face.sub)
                for (id in intArrayOf(R.id.widget_prev, R.id.widget_next)) setViewVisibility(id, if (face.skips) View.VISIBLE else View.GONE)
                setOnClickPendingIntent(R.id.widget_prev, order(context, ACTION_PREV))
                setOnClickPendingIntent(R.id.widget_next, order(context, ACTION_NEXT))
            }
            setOnClickPendingIntent(R.id.widget_play, order(context, ACTION_TOGGLE))
            val open = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            setOnClickPendingIntent(android.R.id.background, PendingIntent.getActivity(context, 71, open, FLAGS))
            val talk = Intent(context, SessionLauncherActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setOnClickPendingIntent(R.id.widget_talk, PendingIntent.getActivity(context, 72, talk, FLAGS))
        }

        private fun order(context: Context, action: String) =
            PendingIntent.getBroadcast(context, action.hashCode(), Intent(context, PlayerWidget::class.java).setAction(action), FLAGS)

        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        private const val COVER_PX = 256

        private fun cut(w: Float, h: Float, c: Float, inset: Float) = Path().apply {
            moveTo(inset, inset); lineTo(w - c, inset); lineTo(w - inset, c); lineTo(w - inset, h - inset); lineTo(c, h - inset); lineTo(inset, h - c); close()
        }

        /** The panel behind it all: a cut-corner pane of dark glass with a neon edge. */
        private fun frame(wDp: Int, hDp: Int): Bitmap = Bitmap.createBitmap(wDp * 2, hDp * 2, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            val w = b.width.toFloat()
            val h = b.height.toFloat()
            val pane = cut(w, h, 24f, 4f)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = Pawn.Deck.copy(alpha = 0.92f).toArgb()
            c.drawPath(pane, p)
            c.save(); c.clipPath(pane)
            p.color = Pawn.Hot.copy(alpha = 0.03f).toArgb()
            var y = 0f
            while (y < h) { c.drawRect(0f, y, w, y + 1, p); y += 6 }
            c.restore()
            p.style = Paint.Style.STROKE
            for ((width, alpha) in listOf(8f to 0.12f, 4f to 0.2f, 1.6f to 0.85f)) {
                p.strokeWidth = width; p.color = Pawn.Cyan.copy(alpha = alpha).toArgb()
                c.drawPath(pane, p)
            }
        }

        /** The cover with its corners cut, as everywhere in the app. */
        private fun framed(cover: Bitmap): Bitmap = Bitmap.createBitmap(COVER_PX, COVER_PX, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            val s = COVER_PX.toFloat()
            val shape = cut(s, s, 28f, 2f)
            c.save(); c.clipPath(shape)
            // Fill the square, whatever the picture's shape.
            val k = maxOf(s / cover.width, s / cover.height)
            c.translate((s - cover.width * k) / 2, (s - cover.height * k) / 2)
            c.scale(k, k)
            c.drawBitmap(cover, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
            c.restore()
            c.drawPath(shape, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = Pawn.CyanDim.toArgb() })
        }
    }
}
