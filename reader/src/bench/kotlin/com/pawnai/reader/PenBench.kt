package com.pawnai.reader

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.pawnai.reader.core.Annotation
import com.pawnai.reader.core.Article
import com.pawnai.reader.core.Edit
import com.pawnai.reader.core.Marker
import com.pawnai.reader.page.EpdDriver
import com.pawnai.reader.page.Fonts
import com.pawnai.reader.page.Geometry
import com.pawnai.reader.page.PageStyle
import com.pawnai.reader.page.PageView
import com.pawnai.reader.page.Typesetter
import com.pawnai.reader.ui.SlipLayer
import java.util.UUID

/** One invented page and the pen, without vault or server: `adb shell am start -n …/com.pawnai.reader.PenBench`. */
class PenBench : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val fonts = Fonts(this)
        val epd = EpdDriver.find()
        val text = "The paper page has one advantage nobody planned for: it does not ask for anything. It waits, it keeps its place, and it takes a mark without turning the mark into an event. "
        val article = Article.parse((1..12).joinToString("\n\n") { "## Part $it\n\n" + text.repeat(2) })
        val view = PageView(this, epd, fonts)
        view.marker = Marker(article, "bench", System::currentTimeMillis) { UUID.randomUUID().toString() }
        setContent {
            var marks by remember { mutableStateOf(listOf<Annotation>()) }
            var page by remember { mutableIntStateOf(0) }
            var slip by remember { mutableStateOf<Annotation?>(null) }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val laid = remember(constraints) {
                    val style = PageStyle()
                    Typesetter(fonts).lay(article, Geometry(constraints.maxWidth, constraints.maxHeight, resources.displayMetrics.density, style), style, "en") { null }
                }
                view.host = object : PageView.Host {
                    override fun turn(by: Int) { page = (page + by).coerceIn(0, laid.pages.size - 1); Log.i("PenBench", "page $page") }
                    override fun edit(e: Edit) {
                        marks = if (e is Edit.Put) marks.filter { it.id != e.annotation.id } + e.annotation else marks.filter { it.id != (e as Edit.Drop).id }
                        Log.i("PenBench", if (e is Edit.Put) "mark ${e.annotation.id.take(4)} slip=${e.annotation.ink?.slip} ink=${e.annotation.ink?.strokes?.size} '${e.annotation.anchor?.exact?.let { t -> t.take(12) + "…" + t.takeLast(12) }}'" else "drop")
                    }
                    override fun open(annotation: String) { Log.i("PenBench", "open ${annotation.take(4)}") }
                    override fun slip(note: Annotation) { slip = note }
                    override fun link(href: String) = Unit
                    override fun middle() = Unit
                    override fun touched() = Unit
                }
                AndroidView({ view }, Modifier.fillMaxSize()) { it.show(laid, page, marks) }
                slip?.let { s -> SlipLayer(view, epd, marks.firstOrNull { it.id == s.id } ?: s, { slip = it }, {}, null) { slip = null } }
            }
        }
        view.post { Log.i("PenBench", "ready on ${epd.name}") }
    }
}
