package com.pawnai.reader.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/** An invented paper as the PDF engine reads it: two columns, the same stored line by line, a table and a scan. */
class PdfTest {
    private val pages = Json.parseToJsonElement(javaClass.getResource("/pdf-paper.json")!!.readText()).jsonArray.map { p ->
        val o = p.jsonObject
        fun nums(k: String) = o[k]!!.jsonArray.map { it.jsonPrimitive.int }
        PdfPage(o["w"]!!.jsonPrimitive.float, o["h"]!!.jsonPrimitive.float, nums("chars").toIntArray(), nums("boxes").map { it / 10f }.toFloatArray())
    }
    private val pdf = PdfText.of(pages)
    private val blocks = pdf.article.blocks.map { it.text }

    private class Source(override val pages: Int, override val outline: List<PdfEntry> = emptyList(), override val title: String = "", private val at: (Int) -> PdfPage = { PdfPage(100f, 100f, IntArray(0), FloatArray(0)) }) : PdfSource {
        override val author = ""
        override fun page(i: Int) = at(i)
        override fun close() = Unit
    }

    @Test fun `columns are read one after the other, words are whole, paragraphs stay together`() {
        assertThat(blocks.take(6)).containsExactly(
            "Tides of a small harbour", "1. What was measured",
            "The water in the harbour rises twice a day, and nobody has ever asked it why. We measured the remarkable difference between the two high tides over a year and found that it is not constant.",
            "A second question is what the boats make of it. They were not asked either, but their ropes tell enough: a rope that is too short is a well-known sign of a careless evening.",
            "This is the top of the right column, which goes on with the next thought. All ropes were measured at low water by the same person (see Table 1), who wrote the numbers down at once.",
            "In the last week the instrument was wet, and we have left those days out.",
        )
        assertThat(pdf.article.blocks.map { it.kind }.take(3)).containsExactly(Kind.HEADING, Kind.HEADING, Kind.TEXT)
    }

    @Test fun `columns stored line by line across the page read the same`() {
        assertThat(blocks.drop(6).take(4)).containsExactly(blocks[2], blocks[3], blocks[4], blocks[5])
        assertThat(blocks[10]).startsWith("Nothing else was done with the ropes")
    }

    @Test fun `page numbers and running heads are no part of the text`() {
        assertThat(pdf.article.text).doesNotContain("100").doesNotContain("Harbour Studies")
        assertThat(blocks.count { it == "Tides of a small harbour" }).isEqualTo(1)
    }

    @Test fun `what looks like markup stays text`() {
        assertThat(blocks.dropWhile { it != "2. Results" }).containsExactly(
            "2. Results", "Day High Low Monday 4.1 0.6 Tuesday 4.3 0.5 Wednesday 4.0 0.7",
            "- A list begins with a dash.", "- And goes on with another [\u2060[link]] *that is none*. # Not a heading, only a number sign.",
            "Once the measuring was over the harbour went back to being a harbour, which it does very well.",
        )
    }

    @Test fun `every printed line knows its words`() {
        val seen = pdf.lines.flatten()
        for (l in seen) assertThat(l.end - l.start).isGreaterThan(0)
        val first = pdf.lines[1].first { pdf.article.blocks[it.block].text.substring(it.start, it.end).startsWith("nobody has") }
        val text = pdf.article.blocks[first.block].text
        assertThat(text.substring(first.start, first.end)).isEqualTo("nobody has ever asked it why. We measured the re")
        // Under the "h" of "has", and right of everything.
        val at = first.span(first.start + 7, first.start + 10)
        assertThat(text.substring(first.charAt(at.first + 1), first.charAt(at.second + 0.1f))).isEqualTo("has")
        assertThat(first.charAt(9_000f)).isEqualTo(first.end)
        assertThat(first.box.left).isBetween(71f, 74f)
    }

    @Test fun `each page starts somewhere in the text, a scan where the next one would`() {
        assertThat(pdf.starts).hasSize(4).isSorted
        assertThat(pdf.starts[0]).isZero()
        assertThat(pdf.article.text.substring(pdf.starts[2])).startsWith("2. Results")
        assertThat(pdf.starts[3]).isEqualTo(pdf.article.text.length)
        assertThat(pdf.lines[3]).isEmpty()
        assertThat(PdfText.of(pages.takeLast(1)).markdown).isEmpty()
    }

    @Test fun `the contents divide the file, long chapters at their sections`() {
        val s = Source(120, listOf(PdfEntry("One", 1, 4), PdfEntry("One.a", 2, 6), PdfEntry("Two", 1, 20), PdfEntry("Two.a", 2, 50), PdfEntry("Three", 1, 95)), "report.docx")
        val card = PdfBook(s, "/x/My_report.pdf").card
        assertThat(card.title).isEqualTo("My report")
        assertThat(card.parts.map { Triple(it.title, it.pageFrom, it.pageTo) }).containsExactly(
            Triple("Opening pages", 1, 4), Triple("One", 5, 20), Triple("Two", 21, 50), Triple("Two.a", 51, 70), Triple("Two (p. 71)", 71, 95), Triple("Three", 96, 120),
        )
        assertThat(card.toc.map { it.part to it.anchor }).containsExactly(1 to "pdf:4", 1 to "pdf:6", 2 to "pdf:20", 3 to "pdf:50", 5 to "pdf:95")
        assertThat(BookCard.of(card.toJson())).isEqualTo(card)
    }

    @Test fun `without contents, every twenty pages`() {
        assertThat(PdfBook(Source(45), "a.pdf").card.parts.map { it.title }).containsExactly("Pages 1–20", "Pages 21–45")
        assertThat(PdfBook(Source(90), "a.pdf").card.parts.map { it.pageFrom to it.pageTo }).containsExactly(1 to 20, 21 to 40, 41 to 60, 61 to 90)
    }

    @Test fun `a part gives its text and its page starts`() {
        val b = PdfBook(Source(4, title = "Tides") { pages[it] }, "x.pdf")
        assertThat(b.card.title).isEqualTo("Tides")
        assertThat(b.markdown(0)).isEqualTo(pdf.markdown)
        assertThat(b.pageStarts(0)).isEqualTo(pdf.starts)
    }

    @Test fun `pages of the file and places in its text lead to each other`() {
        val b = PdfBook(Source(4) { pages[it] }, "x.pdf")
        assertThat(b.seek(1)).isEqualTo(Place(0, 0))
        assertThat(b.seek(3)).isEqualTo(Place(0, pdf.starts[2]))
        assertThat(b.scale(0).page(pdf.starts[2])).isEqualTo(3)
        assertThat(b.scale(0).page(pdf.starts[2] - 1)).isEqualTo(2)
        // A scan: a place is a page.
        val scan = PdfBook(Source(50), "x.pdf")
        assertThat(scan.seek(33)).isEqualTo(Place(1, 12))
        assertThat(scan.scale(1).page(12)).isEqualTo(33)
        assertThat(scan.seek(99)).isEqualTo(Place(1, 29))
    }
}
