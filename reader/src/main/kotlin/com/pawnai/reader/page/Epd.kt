package com.pawnai.reader.page

import android.os.Build
import android.util.Log
import android.view.View
import java.lang.reflect.Method

/** The panel, as far as the app steers it. */
interface EpdDriver {
    val name: String
    /** Redraws everything the slow, clean way: no ghosts of earlier pages. */
    fun clean(view: View) {}
    /** While the pen writes: black and white only, as fast as the panel goes. */
    fun writing(on: Boolean) {}
    /** The panel can draw the pen's line by itself, long before a frame of the app would get there. */
    val inks: Boolean get() = false
    /** From now on, or no more: the panel draws what the pen writes on [view], [width] pixels wide. */
    fun ink(view: View, on: Boolean, width: Float) {}

    object None : EpdDriver { override val name = "standard" }

    companion object {
        fun find(): EpdDriver = if (!Build.MANUFACTURER.equals("onyx", true)) None else Onyx.create() ?: None
    }
}

/**
 * BOOX panels through the firmware's own `android.onyx.ViewUpdateHelper`. Onyx's SDK wraps the same calls, but it
 * is closed and brings a tail of libraries, so it has no place in an app that holds the vault key.
 */
private class Onyx(private val refresh: Method, private val fast: Method, private val normal: Method, private val pen: Pen?) : EpdDriver {
    /** What Onyx's own pen SDK calls underneath (its `EpdPenManager` and `SDMDevice`). */
    class Pen(val state: Method, val region: Method, val width: Method, val style: Method, val color: Method)

    override val name = if (pen != null) "BOOX, fast ink" else "BOOX"
    override val inks = pen != null
    private var writing = false
    /** Where the panel draws the pen's line now. */
    private var inking: View? = null

    override fun ink(view: View, on: Boolean, width: Float) {
        // Another view's ink is not this one's to stop; its own it takes over.
        if (pen == null || if (on) inking === view else inking !== view) return
        inking = if (on) view else null
        attempt {
            if (on) {
                pen.width.invoke(null, width)
                pen.style.invoke(null, PENCIL)
                pen.color.invoke(null, 0xFF000000.toInt())
                pen.region.invoke(null, view, intArrayOf(0, 0, view.width, view.height))
                pen.state.invoke(null, START)
                pen.state.invoke(null, DRAW)
            } else {
                pen.state.invoke(null, PAUSE)
                pen.state.invoke(null, STOP)
            }
        }
    }

    override fun clean(view: View) { attempt { refresh.invoke(null, view, GC) } }

    override fun writing(on: Boolean) {
        if (on == writing) return
        writing = on
        attempt { if (on) fast.invoke(null, DU) else normal.invoke(null, true) }
    }

    private inline fun attempt(call: () -> Unit) {
        runCatching(call).onFailure { Log.w("Epd", "panel call failed: ${it.cause ?: it}") }
    }

    companion object {
        private const val GC = 98 // UI_GC_MODE: every grey, full flash
        private const val DU = 1 // UI_DU_MODE: black and white, no flash

        // Pen states of the firmware.
        private const val STOP = 0
        private const val START = 1
        private const val DRAW = 2
        private const val PAUSE = 3
        private const val PENCIL = 0

        fun create(): Onyx? = runCatching {
            val c = Class.forName("android.onyx.ViewUpdateHelper")
            // Onyx did not put its class on Android's list of what apps may call, so a plain lookup is refused.
            // Asked for by the runtime itself it is found, on Android 10; where it is not, the panel stays standard.
            val lookup = Class::class.java.getMethod("getMethod", String::class.java, arrayOf<Class<*>>()::class.java)
            fun find(name: String, vararg of: Class<*>?) = lookup.invoke(c, name, of) as Method
            Onyx(
                find("refreshScreen", View::class.java, Int::class.javaPrimitiveType),
                find("applyTransientUpdate", Int::class.javaPrimitiveType),
                find("clearTransientUpdate", Boolean::class.javaPrimitiveType),
                runCatching {
                    Pen(
                        find("setScreenHandWritingPenState", Int::class.javaPrimitiveType),
                        find("setScreenHandWritingRegionLimit", View::class.java, IntArray::class.java),
                        find("setStrokeWidth", Float::class.javaPrimitiveType),
                        find("setStrokeStyle", Int::class.javaPrimitiveType),
                        find("setStrokeColor", Int::class.javaPrimitiveType),
                    )
                }.getOrNull(),
            )
        }.onFailure { Log.w("Epd", "no panel control: ${it.cause ?: it}") }.getOrNull()
    }
}
