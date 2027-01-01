package com.pawnai.reader

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.reader.core.ArticleText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The library with invented articles, in a vault of the bench app's own: `adb shell am start -n …/com.pawnai.reader.VaultBench`. */
class VaultBench : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val model = (application as ReaderApp).model
        when (model.gate) {
            Gate.SETUP -> model.create(PASSPHRASE, "271828")
            Gate.OPEN -> Unit
            else -> { model.usePassphrase(true); model.unlock(PASSPHRASE) }
        }
        model.scope.launch {
            while (model.gate != Gate.OPEN) delay(200)
            model.write { o ->
                if (o.store.revs().isEmpty()) TITLES.forEachIndexed { i, title ->
                    val id = "bench-$i"
                    val more = (if (i % 3 == 1) ",\"has_audio\":true" else "") + (if (i % 2 == 0) ",\"collection\":\"Invented\"" else "")
                    o.store.putItem(
                        PawnHttp.parse(
                            """{"id":"$id","rev":"1","text_rev":"1","title":"$title","url":"https://e.example/$i","site":"e.example","author":"A. Nobody","published":"2026-12-01",
                            "status":"${if (i == 3) "read" else "unread"}","summary":"An invented summary, long enough that it has to end somewhere before the edge of the list, wherever that edge may be on this device today.",
                            "reading_minutes":${4 + i * 7},"saved_at":"2026-12-${28 - i}","read_pos":{"offset":${i * 9 % 40},"total":40}$more}""",
                        ),
                    )
                    if (i != 2) o.store.putArticle(id, ArticleText("## Invented\n\nNothing to see on this page.", "", ""), "1")
                }
            }
            startActivity(Intent(this@VaultBench, MainActivity::class.java))
            finish()
        }
    }

    private companion object {
        /** Of invented articles only. */
        const val PASSPHRASE = "bench bench bench"
        val TITLES = listOf(
            "A short title", "A title that is long enough to need a second line on a ten inch panel, because titles on the web often are, and then some more of it",
            "Only in Pawn", "Finished, and with a title that goes on for a while: how a list of articles copes with names nobody shortened before saving them", "Jumping quietly", "The last of them",
        )
    }
}
