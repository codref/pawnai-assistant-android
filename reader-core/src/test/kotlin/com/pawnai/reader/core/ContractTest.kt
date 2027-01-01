package com.pawnai.reader.core

import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.int
import com.pawnai.assistant.sdk.list
import com.pawnai.assistant.sdk.obj
import com.pawnai.assistant.sdk.str
import com.pawnai.assistant.testkit.Fixtures
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/** The portal wrote these cases (portal/src/lib/readerContract.test.ts): the same text, the same places. */
class ContractTest {
    private val golden = PawnHttp.parse(Fixtures.text("contracts/reader/anchors.json"))

    @Test fun `an article has the text the portal measures anchors on`() {
        val texts = golden.obj("texts")!!
        assertThat(texts.keys.associateWith { Article.parse(texts.obj(it)!!.str("markdown")!!).text })
            .isEqualTo(texts.keys.associateWith { texts.obj(it)!!.str("text") })
    }

    @Test fun `anchors from the portal are found in the article`() {
        for (c in golden.list("anchors")) {
            val article = Article.parse(golden.obj("texts")!!.obj(c.str("case")!!)!!.str("markdown")!!)
            val a = TextAnchor.of(c.obj("anchor"))!!
            val hit = Anchoring.locate(article.text, a)!!
            assertThat(article.text.substring(hit.start, hit.end)).isEqualTo(a.exact)
            assertThat(TextAnchor.at(article.text, hit.start, hit.end)).isEqualTo(a)
        }
    }

    @Test fun `changed texts resolve as in the portal`() {
        for (c in golden.list("locate")) {
            val hit = Anchoring.locate(c.str("text")!!, TextAnchor.of(c.obj("anchor"))!!)
            val want = c.obj("found")?.let { Located(it.int("start")!!, it.int("end")!!, How.valueOf(it.str("how")!!.uppercase())) }
            assertThat(hit).describedAs(c.str("name")).isEqualTo(want)
        }
    }

    @Test fun `every shown char knows its place in the text`() {
        val texts = golden.obj("texts")!!
        for (name in texts.keys) {
            val article = Article.parse(texts.obj(name)!!.str("markdown")!!)
            for (b in article.blocks) {
                assertThat(b.root.size).isEqualTo(b.text.length)
                assertThat(b.root.toList()).describedAs(name).isSorted
                b.text.forEachIndexed { i, ch -> if (!isSpace(ch) && ch != '│') assertThat(article.text[b.root[i]]).describedAs("$name: ${b.text} @$i").isEqualTo(ch) }
            }
        }
    }
}
