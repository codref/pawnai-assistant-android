package com.pawnai.reader.core

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class ArticleTest {
    @Test fun `blocks keep their role`() {
        val a = Article.parse("# Title\n\nText *it* and [a link](https://e.example)\n\n- one\n  1. deep\n\n> quoted\n\n```\nx  =  1\n  y\n```\n\n![fig](https://e.example/i.png)\n\n---")
        assertThat(a.blocks.map { it.kind }).containsExactly(Kind.HEADING, Kind.TEXT, Kind.TEXT, Kind.TEXT, Kind.TEXT, Kind.CODE, Kind.IMAGE, Kind.RULE)
        assertThat(a.blocks[1].spans).containsExactly(Span(5, 7, Style.ITALIC), Span(12, 18, Style.LINK, "https://e.example"))
        assertThat(a.blocks[2].marker to a.blocks[2].indent).isEqualTo("•" to 1)
        assertThat(a.blocks[3].marker to a.blocks[3].indent).isEqualTo("1." to 2)
        assertThat(a.blocks[4].quote).isEqualTo(1)
        assertThat(a.blocks[5].text).isEqualTo("x  =  1\n  y")
        assertThat(a.blocks[6].src to a.blocks[6].alt).isEqualTo("https://e.example/i.png" to "fig")
        assertThat(a.toc).containsExactly(TocEntry(0, 1, "Title"))
    }

    @Test fun `a range goes to the article and back`() {
        val a = Article.parse("Intro here.\n\nif `a  b` then\n\n```\nq   =   1\n```")
        val code = a.blocks[2]
        val r = code.toRoot(0, code.text.length)!!
        assertThat(a.text.substring(r.first, r.last + 1)).isEqualTo("q = 1")
        assertThat(code.toDisplay(r.first, r.last + 1)).isEqualTo(0..code.text.length - 1)
        assertThat(a.blocks[0].toDisplay(r.first, r.last + 1).isEmpty()).isTrue()
    }

    @Test fun `hidden html never shows`() {
        val a = Article.parse("Safe<script>alert(1)</script> text<style>p{}</style>.\n\n<div onclick=\"x\">A<br>B &amp; C</div>")
        assertThat(a.blocks.map { it.text }).containsExactly("Safe text.", "A\nB & C")
    }

    @Test fun `odd input does not break the parser`() {
        for (s in listOf("", "   ", "[[", "![](", "|a|\n|-|", "<", "<script>", "* \n*", "\u0000", "&#0; &#xFFFFFFF;", "[[ ]]", "1) x\n\n\n\n")) Article.parse(s)
    }
}
