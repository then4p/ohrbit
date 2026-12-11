package com.ohrbit.app.data

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Grimmory JSON (recorded from Grimmory 3.5.1 on the test server) mapped onto Ohrbit's models. */
class GrimmoryMappingTest {
    private fun fixture(name: String) = javaClass.getResource("/grimmory/$name")!!.readText()
    private val all = AppJson.decodeFromString(ListSerializer(GrimmoryBook.serializer()), fixture("books.json"))
    private val single = all.first { it.id == 1L }
    private val folder = all.first { it.id == 2L }
    private val singleInfo = AppJson.decodeFromString(GrimmoryAudioInfo.serializer(), fixture("info_1.json"))
    private val folderInfo = AppJson.decodeFromString(GrimmoryAudioInfo.serializer(), fixture("info_2.json"))

    @Test fun probeResponses() {
        val health = AppJson.parseToJsonElement(fixture("healthcheck.json")).jsonObject
        assertNotNull(health["data"]!!.jsonObject["status"])
        assertTrue("oidcEnabled" in AppJson.parseToJsonElement(fixture("public_settings.json")).jsonObject)
    }

    @Test fun login() {
        val t = AppJson.decodeFromString(GrimmoryTokens.serializer(), fixture("login.json"))
        assertEquals("fake-access", t.accessToken)
        assertEquals("fake-refresh", t.refreshToken)
        assertFalse(t.isDefaultPassword)
    }

    @Test fun notBeforeIsReadFromTheToken() {
        fun b64(s: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        assertEquals(1764877000L, GrimmoryMapping.notBefore("${b64("{\"alg\":\"HS256\"}")}.${b64("{\"sub\":\"1\",\"nbf\":1764877000}")}.sig"))
        assertNull(GrimmoryMapping.notBefore("${b64("{}")}.${b64("{\"sub\":\"1\"}")}.sig"))
        assertNull(GrimmoryMapping.notBefore("not a token"))
    }

    @Test fun catalogueKeepsOnlyAudiobooks() {
        val audio = all.filter(GrimmoryMapping::hasAudio)
        assertEquals(9, all.size)
        assertEquals(6, audio.size) // the EPUBs next to the audio are books of their own
        assertTrue(audio.none { it.primaryFile?.bookType == "EPUB" })
    }

    @Test fun anAudiobookKeptAsAnotherFormatCounts() {
        val ebook = all.first { it.primaryFile?.bookType == "EPUB" }
        assertFalse(GrimmoryMapping.hasAudio(ebook))
        val both = ebook.copy(alternativeFormats = listOf(GrimmoryFile(id = 99, bookType = "AUDIOBOOK", extension = "m4b")))
        assertEquals(99L, GrimmoryMapping.audioFile(both)!!.id)
    }

    @Test fun card() {
        val c = GrimmoryMapping.card(single)
        assertEquals(1, c.id)
        assertEquals("The Orbit of Echoes", c.title)
        assertEquals(listOf("Ada Lovelace"), c.authors)
        assertEquals(listOf("Narrator Nova"), c.narrators)
        assertTrue("cover uploaded by the test server's bootstrap", c.hasCover)
        assertEquals(single.metadata.audiobookCoverUpdatedOn, c.coverVersion)
        assertEquals("2026-12-04T19:28:00Z", c.addedAt)
        assertEquals(41.6, c.readingProgress!!, 0.001)
        assertEquals("reading", c.readStatus?.status)
        assertFalse(c.isFinished)
        assertFalse(GrimmoryMapping.card(folder).hasCover)
    }

    @Test fun seriesAndStatus() {
        assertEquals("1", GrimmoryMapping.seriesIndex(1.0))
        assertEquals("2.5", GrimmoryMapping.seriesIndex(2.5))
        assertNull(GrimmoryMapping.seriesIndex(null))
        val inSeries = GrimmoryMapping.card(single.copy(metadata = single.metadata.copy(seriesName = "Echoes", seriesNumber = 2.0)))
        assertEquals("Echoes", inSeries.seriesName)
        assertEquals(2.0, seriesPosition(inSeries)!!, 0.0)
        val detailInSeries = GrimmoryMapping.detail(single.copy(metadata = single.metadata.copy(seriesName = "Echoes", seriesNumber = 2.5)))
        assertEquals("Echoes", detailInSeries.seriesName)
        assertEquals(2.5, seriesPosition(detailInSeries.seriesIndex)!!, 0.0)
        assertEquals("Echoes: 2.5", formatSeriesLink(detailInSeries.seriesName!!, detailInSeries.seriesIndex))
        // A series number without a series name (as Grimmory reads from folder names) isn't a series.
        assertNull(GrimmoryMapping.card(folder).seriesIndex)
        assertNull(GrimmoryMapping.detail(folder).seriesIndex)
        assertEquals("read", GrimmoryMapping.status("READ"))
        assertEquals("reading", GrimmoryMapping.status("RE_READING"))
        assertNull(GrimmoryMapping.status("UNSET"))
        assertTrue(GrimmoryMapping.card(single.copy(readStatus = "READ")).isFinished)
        assertEquals(listOf("A", "B"), GrimmoryMapping.names("A, B"))
    }

    @Test fun inMemoryQueries() {
        val entries = all.filter(GrimmoryMapping::hasAudio).map(GrimmoryMapping::entry)
        val inProgress = AbsQuery.run(
            entries,
            BookQuery(filter = RuleGroup(rules = listOf(Rule("readProgress", "isInProgress"))), sort = listOf(SortSpec("lastReadAt", "desc")), pagination = Pagination(0, 10)),
        )
        assertEquals(setOf(1, 2), inProgress.items.map { it.id }.toSet())
        val notStarted = AbsQuery.run(entries, BookQuery(filter = Rule("readProgress", "isUnread"), sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 10)))
        assertEquals(4, notStarted.total)
        val search = AbsQuery.run(entries, BookQuery(sort = emptyList(), pagination = Pagination(0, 10), q = "hopper"))
        assertEquals(listOf(2), search.items.map { it.id })
    }

    @Test fun singleFileManifest() {
        val m = GrimmoryMapping.manifest(single, singleInfo)
        assertEquals(1, m.assets.size)
        assertEquals(GrimmoryMapping.SINGLE_FILE, m.assets[0].assetId)
        assertEquals("m4b", m.assets[0].format)
        assertEquals(720_000L, m.totalDurationMs)
        assertEquals(3, m.chapters.size)
        assertEquals("Chapter 2: The Long Coast", m.chapters[1].title)
        assertEquals(240_000L, m.chapters[1].assetOffsetMs)
        assertEquals("The Orbit of Echoes", m.book.title)
    }

    @Test fun anOpusBookTakesItsAuthorFromTheFile() {
        // Grimmory leaves the metadata authors of an Opus book empty but reads them into the audio info.
        val book = single.copy(metadata = single.metadata.copy(authors = emptyList()))
        val m = GrimmoryMapping.manifest(book, singleInfo.copy(author = "Emmy Noether"))
        assertEquals(listOf("Emmy Noether"), m.book.authors)
        assertEquals(single.metadata.authors, GrimmoryMapping.manifest(single, singleInfo.copy(author = "Someone Else")).book.authors)
    }

    @Test fun folderManifestHasOneAssetAndChapterPerTrack() {
        val m = GrimmoryMapping.manifest(folder, folderInfo)
        assertEquals(listOf("track0", "track1", "track2"), m.assets.map { it.assetId })
        assertEquals("mp3", m.assets[0].format)
        assertEquals(listOf("Part 1", "Part 2", "Part 3"), m.chapters.map { it.title })
        assertEquals(180_035L, m.chapters[1].startMs)
        assertEquals("track1", m.chapters[1].assetId)
        assertEquals(0L, m.chapters[1].assetOffsetMs)
        assertEquals(540_105L, m.totalDurationMs)
        // The revision follows the audio, not the metadata.
        assertEquals(m.revision, GrimmoryMapping.manifest(folder.copy(metadata = folder.metadata.copy(title = "Renamed")), folderInfo).revision)
    }

    @Test fun positionsReadBack() {
        val s = GrimmoryMapping.playbackState(single, GrimmoryMapping.manifest(single, singleInfo))!!
        assertEquals(GrimmoryMapping.SINGLE_FILE, s.assetId)
        assertEquals(300_000L, s.positionMs)
        assertFalse(s.completed)
        val f = GrimmoryMapping.playbackState(folder, GrimmoryMapping.manifest(folder, folderInfo))!!
        assertEquals("track1", f.assetId)
        assertEquals(20_000L, f.positionMs)
        val never = all.first { it.id == 3L }
        assertNull(GrimmoryMapping.playbackState(never, GrimmoryMapping.manifest(never, singleInfo)))
    }

    @Test fun progressBodiesMatchGrimmorysPlayer() {
        val m = GrimmoryMapping.manifest(folder, folderInfo)
        assertEquals(
            """{"bookId":2,"audiobookProgress":{"positionMs":20000,"trackIndex":1,"percentage":37.0},""" +
                """"fileProgress":{"bookFileId":2,"positionData":"20000","positionHref":"1","progressPercent":37.0}}""",
            GrimmoryMapping.progressBody(2, 2, m, 1, 20_000, 37.0),
        )
        val s = GrimmoryMapping.manifest(single, singleInfo)
        assertEquals(
            """{"bookId":1,"audiobookProgress":{"positionMs":300000,"percentage":41.6},""" +
                """"fileProgress":{"bookFileId":1,"positionData":"300000","progressPercent":41.6}}""",
            GrimmoryMapping.progressBody(1, 1, s, 0, 300_000, 41.6),
        )
    }
}
