package com.example.audiobookorbit.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAlongTest {
    private val chapter = """<?xml version='1.0' encoding='utf-8'?>
<!DOCTYPE html><html xmlns="http://www.w3.org/1999/xhtml"><head><title>part0008</title><style>p{}</style></head>
<body class="class5">
<div class="h"><h1 class="heading"><span id="c-s0" epub:type="storyteller:sentence-span">[ <span id="page_25" class="calibre"></span>3 ]</span></h1><div><img src="a.jpg" alt=""/></div></div>
<p class="x"><span id="c-s1"><span class="sc">The moment the door closed,</span> a notification appeared.</span></p>
<p><span id="c-s2">“I shouldn’t have let you in,” Mordecai said. </span><span id="c-s3">He wore a&nbsp;black vest &amp; pants.</span> Unnarrated tail.</p>
<p>Line one<br/>line two</p>
<!-- a comment with <p>markup</p> -->
</body></html>"""

    private val ids = mapOf("c-s0" to 0, "c-s1" to 1, "c-s2" to 2, "c-s3" to 3)

    @Test
    fun `parses paragraphs, headings and sentence spans`() {
        val paras = XhtmlText.parse(chapter, ids::get)
        assertEquals(4, paras.size)
        assertEquals("[ 3 ]", paras[0].text)
        assertTrue(paras[0].heading)
        assertEquals(listOf(SentenceSpan(0, 0, 5)), paras[0].spans)

        assertEquals("The moment the door closed, a notification appeared.", paras[1].text)
        assertEquals(listOf(SentenceSpan(1, 0, paras[1].text.length)), paras[1].spans)

        val p = paras[2]
        assertEquals("“I shouldn’t have let you in,” Mordecai said. He wore a black vest & pants. Unnarrated tail.", p.text)
        assertEquals(2, p.spans.size)
        assertEquals("“I shouldn’t have let you in,” Mordecai said. ", p.text.substring(p.spans[0].start, p.spans[0].end))
        assertEquals("He wore a black vest & pants.", p.text.substring(p.spans[1].start, p.spans[1].end))

        assertEquals("Line one\nline two", paras[3].text)
        assertTrue(paras[3].spans.isEmpty())
    }

    @Test
    fun `tolerates broken markup`() {
        val paras = XhtmlText.parse("<p>Open <b>bold <i>never closed</p><p>Next &unknown; &#x2014; &#8212;</p>", { null })
        assertEquals(listOf("Open bold never closed", "Next &unknown; — —"), paras.map { it.text })
    }

    private fun data(clips: List<Triple<Int, Double, Double>>, files: Int) = ReadAlongData(
        sections = listOf(OverlaySection(0, "a.xhtml")),
        audio = (0 until files).map { "f$it.mp4" },
        section = IntArray(clips.size),
        fragment = clips.indices.map { "s$it" },
        audioFile = clips.map { it.first }.toIntArray(),
        begin = clips.map { it.second }.toDoubleArray(),
        end = clips.map { it.third }.toDoubleArray(),
    )

    @Test
    fun `lays audio files end to end`() {
        val d = data(listOf(Triple(0, 0.0, 5.0), Triple(0, 5.0, 10.0), Triple(1, 0.0, 4.0)), files = 2)
        val t = ReadAlongTimeline.build(d, audiobookMs = 14_000, chapters = emptyList())
        assertEquals(listOf(0L, 5_000L, 10_000L), (0 until t.size).map(t::start))
        assertEquals(-1, t.sentenceAt(-1))
        assertEquals(1, t.sentenceAt(9_999))
        assertEquals(2, t.sentenceAt(10_000))
    }

    @Test
    fun `stretches a slightly different total to the audiobook`() {
        val d = data(listOf(Triple(0, 0.0, 50.0), Triple(1, 0.0, 50.0)), files = 2)
        val t = ReadAlongTimeline.build(d, audiobookMs = 101_000, chapters = emptyList())
        assertEquals(50_500L, t.start(1))
    }

    @Test
    fun `pins each file to its matching chapter`() {
        val d = data(listOf(Triple(0, 0.0, 60.0), Triple(1, 1.0, 60.0)), files = 2)
        val chapters = listOf(
            ManifestChapter("a", "One", "x", 0, 0, 60_500, 0),
            ManifestChapter("b", "Two", "x", 1, 60_500, 121_000, 60_500),
        )
        val t = ReadAlongTimeline.build(d, audiobookMs = 121_000, chapters = chapters)
        assertEquals(61_500L, t.start(1))
    }

    private fun detail(json: String) = AppJson.decodeFromString(BookDetail.serializer(), json)

    @Test
    fun `picks the read-along over a plain epub and the audio`() {
        val d = detail("""{"id":4,"files":[
            {"id":10,"format":"epub","mediaOverlay":{"available":false,"durationSeconds":null}},
            {"id":8,"format":"epub","mediaOverlay":{"available":true,"durationSeconds":48694.4}},
            {"id":9,"format":"m4b","mediaOverlay":null}],
            "readAloudSync":{"mode":"auto","overlayFileId":8,"state":"enabled"}}""")
        assertEquals(listOf(8), ReadAlongRepository.candidatesIn(d).map { it.id })
    }

    @Test
    fun `asks about epubs the server says nothing about, and reads other flag shapes`() {
        val d = detail("""{"id":1,"files":[
            {"id":1,"format":"epub"},
            {"id":2,"format":"EPUB","mediaOverlay":true},
            {"id":3,"format":"epub","mediaOverlay":false}]}""")
        assertEquals(listOf(2, 1), ReadAlongRepository.candidatesIn(d).map { it.id })
    }

    @Test
    fun `reads linked books`() {
        val d = detail("""{"id":5,"files":[{"id":11,"format":"m4b"}],"linkedBooks":[{"bookId":6,"libraryId":1,"formats":["epub"],"mediaKind":"ebook"}]}""")
        assertTrue(ReadAlongRepository.candidatesIn(d).isEmpty())
        assertEquals(6, d.linkedBooks.single().bookId)
    }
}
