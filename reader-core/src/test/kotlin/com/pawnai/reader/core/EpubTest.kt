package com.pawnai.reader.core

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Books made here, page by page. */
object TestBook {
    const val CHAPTER_ONE = """<h1 id="top">One &amp; only</h1>
        <p>The <em>first</em>line of*stars* and _lines_, 1 &lt; 2&nbsp;metres.<br/>- not a list</p>
        <p>1. Not a list either<sup><a epub:type="noteref" href="notes.xhtml#n1">1</a></sup>. See [[brackets]] at https://e.example/a_b?c=%C3%A9.</p>
        <div><img src="../img/a%20map.png" alt="The [old] map"/></div>
        <ul><li>alpha</li><li><p>beta</p><p>more beta</p><ol start="3"><li>nested</li></ol></li></ul>
        <table><tr><th>Name</th><th>Size</th></tr><tr><td>Tide | low</td><td>2 m</td><td>odd</td></tr></table>
        <pre>if (a &lt; b) {
  go();
}</pre>
        <blockquote><p>Quoted.</p><p>Twice.</p></blockquote>
        <a id="empty"/><p>After an empty anchor. Soft&#173;ly.</p>"""

    fun doc(body: String) = """<?xml version="1.0" encoding="utf-8"?><!DOCTYPE html><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title/><style>p{}</style></head><body>$body</body></html>"""

    fun write(file: File, extra: Map<String, String> = emptyMap(), long: Boolean = false): File {
        val chapterTwo = if (!long) "<h2>Two</h2><p>Second chapter, short.</p><p id=\"mid\">In the middle.</p>"
        else (1..40).joinToString("") { s -> "<h2 id=\"s$s\">Section $s</h2>" + (1..10).joinToString("") { "<p>Paragraph $it of section $s. ${"Words of the tide roll in and out. ".repeat(12)}</p>" } }
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""",
            "OEBPS/book.opf" to """<package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata>
                <dc:title>The Tide Tables</dc:title><dc:creator>Mara Quill</dc:creator><dc:creator>Ines Vale</dc:creator><dc:language>en</dc:language><meta name="cover" content="map"/></metadata>
                <manifest><item id="c1" href="text/one.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="text/two.xhtml" media-type="application/xhtml+xml"/>
                <item id="blank" href="text/blank.xhtml" media-type="application/xhtml+xml"/><item id="n" href="text/notes.xhtml" media-type="application/xhtml+xml"/>
                <item id="map" href="img/a%20map.png" media-type="image/png"/><item id="toc" href="toc.ncx" media-type="application/x-dtbncx+xml"/></manifest>
                <spine toc="toc"><itemref idref="c1"/><itemref idref="blank"/><itemref idref="c2"/><itemref idref="n" linear="no"/></spine></package>""",
            "OEBPS/toc.ncx" to """<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap><navPoint><navLabel><text>One</text></navLabel><content src="text/one.xhtml"/></navPoint>
                <navPoint><navLabel><text>Two</text></navLabel><content src="text/two.xhtml"/><navPoint><navLabel><text>Middle</text></navLabel><content src="text/two.xhtml#${if (long) "s30" else "mid"}"/></navPoint></navPoint></navMap></ncx>""",
            "OEBPS/text/one.xhtml" to doc(CHAPTER_ONE),
            "OEBPS/text/blank.xhtml" to doc("<div><p> </p></div>"),
            "OEBPS/text/two.xhtml" to doc(chapterTwo),
            "OEBPS/text/notes.xhtml" to doc("""<h2>Notes</h2><p id="n1">1. Said by the harbour master.</p>"""),
            "OEBPS/img/a map.png" to "PNG",
        ) + extra
        ZipOutputStream(file.outputStream()).use { z -> entries.forEach { (n, s) -> z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() } }
        return file
    }
}

class EpubTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun book(long: Boolean = false, extra: Map<String, String> = emptyMap()) = Epub(TestBook.write(tmp.newFile(), extra, long))

    @Test fun `the card has the facts, the parts and the contents`() {
        book().use { b ->
            assertThat(b.card.title).isEqualTo("The Tide Tables")
            assertThat(b.card.author).isEqualTo("Mara Quill, Ines Vale")
            assertThat(b.card.parts.map { it.title }).containsExactly("One", "Two", "Notes") // the blank page is not a part
            assertThat(b.card.toc.map { Triple(it.part, it.level, it.title) }).containsExactly(Triple(0, 1, "One"), Triple(1, 1, "Two"), Triple(1, 2, "Middle"))
            assertThat(BookCard.of(b.card.toJson())).isEqualTo(b.card)
            assertThat(String(b.coverImage()!!)).isEqualTo("PNG")
        }
    }

    @Test fun `what the book says stays text`() {
        book().use { b ->
            val a = Article.parse(b.markdown(0))
            assertThat(a.text).isEqualTo(
                "One & only The firstline of*stars* and _lines_, 1 < 2 metres. - not a list 1. Not a list either1. See [\u2060[brackets]] at https://e.example/a_b?c=%C3%A9. " +
                    "alpha beta more beta nested Name Size Tide | low 2 m odd if (a < b) { go(); } Quoted. Twice. After an empty anchor. Softly.",
            )
            assertThat(a.blocks.filter { it.marker.isNotEmpty() }.map { it.marker + it.text }).containsExactly("•alpha", "•beta", "3.nested")
            assertThat(a.blocks.count { it.kind == Kind.ROW }).isEqualTo(2)
            val picture = a.blocks.single { it.kind == Kind.IMAGE }
            assertThat(picture.alt).isEqualTo("The [old] map")
            assertThat(String(b.image(picture.src)!!)).isEqualTo("PNG")
            assertThat(a.blocks[1].spans.map { it.style }).contains(Style.ITALIC)
        }
    }

    @Test fun `links lead to their place and notes show their text`() {
        book().use { b ->
            val link = Article.parse(b.markdown(0)).blocks.flatMap { it.spans }.first { it.href.startsWith("epub:") }
            assertThat(b.note(link.href)).isEqualTo("1. Said by the harbour master.")
            val place = b.follow(link.href)!!
            assertThat(place.part).isEqualTo(2)
            assertThat(Article.parse(b.markdown(2)).text.substring(place.offset)).startsWith("1. Said")
            val middle = b.follow(b.card.toc[2].anchor)!!
            assertThat(Article.parse(b.markdown(1)).text.substring(middle.offset)).startsWith("In the middle")
            assertThat(b.follow("epub:nowhere.xhtml")).isNull()
        }
    }

    @Test fun `a long chapter is cut at its headings and opens the same with a known card`() {
        val file = TestBook.write(tmp.newFile(), long = true)
        val card = Epub(file).use { b ->
            val parts = b.card.parts.filter { it.ref.endsWith("two.xhtml") }
            assertThat(parts.size).isBetween(3, 9)
            b.card.parts.indices.forEach { assertThat(b.markdown(it).length).isLessThanOrEqualTo(Epub.PART_CHARS + 2000) }
            val at = b.follow(b.card.toc[2].anchor)!!
            assertThat(at.part).isEqualTo(b.card.toc[2].part)
            assertThat(Article.parse(b.markdown(at.part)).text.substring(at.offset)).startsWith("Section 30")
            b.card
        }
        Epub(file, BookCard.of(card.toJson())).use { b -> assertThat(Article.parse(b.markdown(2)).text).contains("Paragraph 1 of section") }
    }

    @Test fun `protected and broken files say so, scrambled fonts do not matter`() {
        fun enc(how: String) = mapOf("META-INF/encryption.xml" to """<encryption xmlns:enc="http://www.w3.org/2001/04/xmlenc#"><enc:EncryptedData><enc:EncryptionMethod Algorithm="$how"/></enc:EncryptedData></encryption>""")
        assertThatThrownBy { book(extra = enc("http://www.w3.org/2001/04/xmlenc#aes128-cbc")) }.isInstanceOf(UnreadableBook::class.java).hasMessageContaining("protected")
        book(extra = enc("http://www.idpf.org/2008/embedding")).close()
        assertThatThrownBy { Epub(tmp.newFile().apply { writeText("not a zip") }) }.isInstanceOf(UnreadableBook::class.java)
    }

    @Test fun `a path cannot leave the book`() {
        assertThat(Epub.resolve("OEBPS/text/one.xhtml", "../../../../etc/passwd#x")).isEqualTo("etc/passwd#x")
        assertThat(Epub.resolve("OEBPS/text/one.xhtml", "#here")).isEqualTo("OEBPS/text/one.xhtml#here")
    }

    @Test fun `pages are counted as BOOX counts them`() {
        book(long = true).use { b ->
            // The bytes of the documents before the word, and 85 for each of them, by 828.
            val docs = listOf(TestBook.doc(TestBook.CHAPTER_ONE), TestBook.doc("<div><p> </p></div>")).map { it.toByteArray().size + 85 }
            val two = b.card.parts.indexOfFirst { it.ref.endsWith("two.xhtml") }
            assertThat(b.startPage(0)).isEqualTo(1)
            assertThat(b.startPage(two)).isEqualTo(docs.sum() / Epub.PAGE + 1)
            assertThat(b.card.parts.size).isGreaterThan(two + 2) // one document in several parts
            assertThat(b.scale(two).page(0)).isEqualTo(b.startPage(two))
            // Every page can be reached, and says its number.
            var last = Place(0, -1)
            for (n in b.startPage(two)..b.pages - 2) {
                val at = b.seek(n)
                assertThat(b.scale(at.part).page(at.offset)).isEqualTo(n)
                assertThat(compareValuesBy(last, at, { it.part }, { it.offset })).isNegative
                last = at
            }
            // Exact in the text: this section starts at a byte that can be counted.
            val raw = TestBook.doc((1..40).joinToString("") { s -> "<h2 id=\"s$s\">Section $s</h2>" + (1..10).joinToString("") { "<p>Paragraph $it of section $s. ${"Words of the tide roll in and out. ".repeat(12)}</p>" } })
            val byte = docs.sum() + raw.indexOf("Section 30<")
            val section = b.follow("epub:OEBPS/text/two.xhtml#s30")!!
            assertThat(b.scale(section.part).position(section.offset)).isBetween(byte - 60, byte + 60)
        }
    }

    @Test fun `a page of another count is found by its share`() {
        book(long = true).use { b ->
            assertThat(b.seek(1, 1000)).isEqualTo(b.seek(1))
            assertThat(b.seek(501, 1000)).isEqualTo(b.seek(1 + b.pages / 2))
            assertThat(b.seek(9999).part).isBetween(b.card.parts.size - 2, b.card.parts.size - 1)
        }
    }

    @Test fun `chapters for the ruler are in order, one for each place`() {
        book().use { b -> assertThat(b.stops().map { it.toc.title }).containsExactly("One", "Two") }
    }
}
