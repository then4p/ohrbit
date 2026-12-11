package com.ohrbit.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Audiobookshelf JSON (recorded from ABS 2.38 on the test server) mapped onto Ohrbit's models. */
class AbsMappingTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fixture(name: String) = javaClass.getResource("/abs/$name")!!.readText()
    private val single = AppJson.decodeFromString(AbsItem.serializer(), fixture("item_single.json"))
    private val multi = AppJson.decodeFromString(AbsItem.serializer(), fixture("item_multi.json"))
    private val progress = AppJson.decodeFromString(AbsProgress.serializer(), fixture("progress.json"))
    private val all = AppJson.decodeFromString(AbsItemsPage.serializer(), fixture("library_items.json")).results

    @Test fun status() {
        val s = AppJson.decodeFromString(AbsStatus.serializer(), fixture("status.json"))
        assertEquals("audiobookshelf", s.app)
        assertTrue(s.isInit)
        assertTrue("local" in s.authMethods)
    }

    @Test fun loginReturnsBothTokenStyles() {
        val u = AppJson.decodeFromString(AbsLoginResponse.serializer(), fixture("login.json")).user
        assertEquals("fake-accessToken", u.accessToken)
        assertEquals("fake-refreshToken", u.refreshToken)
        assertEquals("fake-token", u.token)
    }

    @Test fun librariesAndCatalogueSkipItemsWithoutAudio() {
        val libs = AppJson.decodeFromString(AbsLibraries.serializer(), fixture("libs.json")).libraries
        assertTrue(libs.any { it.mediaType == "book" })
        assertEquals(6, all.size)
        val audio = all.filter(AbsMapping::hasAudio)
        assertEquals(5, audio.size)
        assertFalse(audio.any { it.id.startsWith("4cc0fedb") }) // the EPUB-only Carl
    }

    @Test fun card() {
        val c = AbsMapping.card(7, single, progress)
        assertEquals(7, c.id)
        assertEquals("The Orbit of Echoes", c.title)
        assertTrue(c.authors.isNotEmpty())
        assertEquals(4.17, c.readingProgress!!, 0.01)
        assertNull(c.readStatus)
        assertTrue(c.addedAt.startsWith("20")) // ISO instant
        assertEquals(single.updatedAt.toString(), c.coverVersion)
        assertEquals(single.media.coverPath != null, c.hasCover)
        assertTrue(AbsMapping.card(7, single, progress.copy(isFinished = true)).isFinished)
    }

    @Test fun seriesNameWithIndex() {
        assertEquals("Dungeon Crawler Carl" to "1", AbsMapping.series(AbsMetadata(seriesName = "Dungeon Crawler Carl #1")))
        assertEquals("Solo" to null, AbsMapping.series(AbsMetadata(seriesName = "Solo")))
        assertNull(AbsMapping.series(AbsMetadata(seriesName = "")))

        val detail = AbsMapping.detail(7, single.copy(media = single.media.copy(metadata = AbsMetadata(title = "Carl", seriesName = "Dungeon Crawler Carl #3"))))
        assertEquals("Dungeon Crawler Carl", detail.seriesName)
        assertEquals(3.0, seriesPosition(detail.seriesIndex)!!, 0.0)
        assertEquals("Dungeon Crawler Carl: 3", formatSeriesLink(detail.seriesName!!, detail.seriesIndex))
    }

    @Test fun multiFileManifest() {
        val m = AbsMapping.manifest(3, multi)
        assertEquals(3, m.assets.size)
        assertEquals(540_000L, m.totalDurationMs)
        assertEquals(listOf(0, 1, 2), m.assets.map { it.sequence })
        assertEquals("7474702", m.assets[0].assetId) // the file's inode, as in /api/items/<id>/file/<ino>
        assertEquals("mp3", m.assets[0].format)
        assertEquals(1440624L, m.assets[0].sizeBytes)
        assertTrue(m.assets.all { it.durationMs == 180_000L })
        // Chapters sit in the file that holds their start, at an offset within it.
        assertEquals(3, m.chapters.size)
        assertEquals(m.assets[1].assetId, m.chapters[1].assetId)
        assertEquals(180_000L, m.chapters[1].startMs)
        assertEquals(0L, m.chapters[1].assetOffsetMs)
        assertEquals(m.revision, AbsMapping.manifest(3, multi.copy(updatedAt = multi.updatedAt + 1)).revision) // metadata edits keep it
    }

    @Test fun singleFileManifest() {
        val m = AbsMapping.manifest(1, single)
        assertEquals(1, m.assets.size)
        assertEquals(720_000L, m.totalDurationMs)
        assertEquals(m.assets[0].durationMs, 720_000L)
    }

    @Test fun manifestWithoutChaptersHasOnePerFile() {
        val m = AbsMapping.manifest(3, multi.copy(media = multi.media.copy(chapters = emptyList())))
        assertEquals(3, m.chapters.size)
        assertEquals(listOf(0L, 180_000L, 360_000L), m.chapters.map { it.startMs })
    }

    @Test fun playbackStateMapsBookTimeToAFile() {
        val m = AbsMapping.manifest(3, multi)
        val s = AbsMapping.playbackState(progress.copy(currentTime = 200.5, lastUpdate = 1_796_200_721_139), m)!!
        assertEquals(m.assets[1].assetId, s.assetId)
        assertEquals(20_500L, s.positionMs)
        assertEquals(m.revision, s.manifestRevision)
        assertEquals(1_796_200_721, s.revision)
        assertEquals(1_796_200_721_139L, ProgressMerge.parseInstant(s.capturedAt))
    }

    @Test fun queryFiltersSortsAndPages() {
        val items = all.filter(AbsMapping::hasAudio)
        val prog = mapOf(single.id to progress, multi.id to progress.copy(libraryItemId = multi.id, isFinished = true, progress = 1.0, currentTime = 540.0, lastUpdate = 5))
        val entries = items.mapIndexed { i, it -> AbsQuery.entry(AbsMapping.card(i + 1, it, prog[it.id]), prog[it.id]) }
        fun run(f: QueryFilter?, sort: SortSpec = SortSpec("title", "asc"), q: String? = null, size: Int = 50) =
            AbsQuery.run(entries, BookQuery(f, listOf(sort), Pagination(0, size), q))

        val inProgress = RuleGroup(rules = listOf(Rule("readProgress", "isInProgress"), Rule("readStatus", "excludesAll", listOf("read"))))
        assertEquals(listOf("The Orbit of Echoes"), run(inProgress).items.map { it.title })
        val finished = RuleGroup(join = "OR", rules = listOf(Rule("readStatus", "includesAny", listOf("read")), Rule("readProgress", "isFinished")))
        assertEquals(listOf("Signals in the Fog"), run(finished).items.map { it.title })
        assertEquals(3, run(Rule("readProgress", "isUnread")).total)
        assertEquals(5, run(null).total)
        assertEquals(2, run(null, q = "carl").total)
        val byAdded = run(null, SortSpec("addedAt", "desc"), size = 2)
        assertEquals(5, byAdded.total)
        assertEquals(listOf("The Orbit of Echoes", "Signals in the Fog"), byAdded.items.map { it.title })
        assertEquals("The Orbit of Echoes", run(null, SortSpec("lastReadAt", "desc")).items.first().title)
    }

    @Test fun idMapIsStableAndPersistent() {
        val file = File(tmp.root, "ids.json")
        val a = IdMap(file)
        val ids = a.idsOf(listOf("x", "y"))
        assertNotEquals(ids["x"], ids["y"])
        assertEquals(ids["x"], a.idOf("x"))
        val b = IdMap(file)
        assertEquals(ids["y"], b.idOf("y"))
        assertEquals("x", b.keyOf(ids.getValue("x")))
        assertEquals(3, b.idOf("z"))
    }
}
