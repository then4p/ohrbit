package com.ohrbit.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Keeping every version of a book kept in several formats in step on BookOrbit. */
class BookVersionsTest {
    private fun asset(id: String, format: String, ms: Long, size: Long, fileId: Int) =
        ManifestAsset(assetId = id, fileId = fileId, sequence = 0, format = format, durationMs = ms, sizeBytes = size, etag = id)

    private fun manifest(vararg assets: ManifestAsset) =
        AudiobookManifest("r1", ManifestBook(1, "Drei Fassungen"), assets.mapIndexed { i, a -> a.copy(sequence = i) }, totalDurationMs = assets.sumOf { it.durationMs!! })

    @Test fun droppingAFormatIsMarked() {
        val m = AlternativeFormats.pickSmallest(manifest(asset("a", "m4b", 180_000, 1_400_000, 21), asset("b", "opus", 180_000, 770_000, 22)))
        assertTrue(m.alternativesDropped)
        assertEquals(180_000L, m.totalDurationMs)
        assertFalse("a book in one format is left as it is",
            AlternativeFormats.pickSmallest(manifest(asset("a", "m4b", 180_000, 1_400_000, 21))).alternativesDropped)
    }

    @Test fun narrationIsTheSentenceBeingRead() {
        // Three chapters of six 10-second sentences, as in the test book.
        val overlay = OverlayPlaylist(
            items = (0 until 3).flatMap { c ->
                (0 until 6).map { n -> OverlayItem(c + 1, "c$c.xhtml", "s$c-$n", "audio/a$c.mp3", n * 10.0, (n + 1) * 10.0) }
            },
            sections = (0 until 3).map { OverlaySection(it + 1, "c$it.xhtml") },
        )
        val chapters = (0 until 3).map { ManifestChapter("ch$it", "Kapitel", "b", it, it * 60_000L, (it + 1) * 60_000L, it * 60_000L) }
        val t = ReadAlongTimeline.build(ReadAlongData.from(overlay), 180_000, chapters)
        val at = t.narrationAt(95_000, 180_000)!!
        assertEquals("c1.xhtml#s1-3", at.fragment)
        assertEquals(2, at.sectionIndex)
        assertEquals(95.0, at.seconds, 1e-9)
        assertEquals(52.78, at.percent, 0.01)
        assertNull(ReadAlongTimeline.build(ReadAlongData.from(OverlayPlaylist(overlay.items.drop(1), overlay.sections)), 180_000, chapters).narrationAt(5_000, 180_000))
    }

    @Test fun requestBodies() {
        val audio = Json.parseToJsonElement(BookOrbitVersions.audioProgressBody(50.0, 22, 90_500)).jsonObject
        assertEquals(50.0, audio["percentage"]!!.jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals("22", audio["currentFileId"]!!.jsonPrimitive.content)
        assertEquals(90.5, audio["positionSeconds"]!!.jsonPrimitive.content.toDouble(), 1e-9)

        val n = Json.parseToJsonElement(BookOrbitVersions.narrationBody(NarrationPosition("c1.xhtml#s1-3", 2, 95.0, 52.8))).jsonObject
        assertEquals("narration", n["source"]!!.jsonPrimitive.content)
        assertEquals("c1.xhtml#s1-3", n["mediaOverlayFragment"]!!.jsonPrimitive.content)
        assertEquals("2", n["mediaOverlaySectionIndex"]!!.jsonPrimitive.content)
        assertEquals(95.0, n["positionSeconds"]!!.jsonPrimitive.content.toDouble(), 1e-9)
    }

    @Test fun theCorrectionIsNotPartOfThePlaybackStateRequest() {
        val body = AppJson.encodeToString(PutPlaybackState.serializer(), PutPlaybackState("a", 1, "2026-01-01T00:00:00Z", "op", 0, "r1", bookPercent = 50.0, fileId = 22))
        assertFalse(body, body.contains("bookPercent") || body.contains("fileId"))
    }
}
