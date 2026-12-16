package com.ohrbit.app.data

import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Grimmory JSON (recorded from Grimmory 3.5.1 on the test server) mapped onto Ohrbit's models. */
class GrimmoryMappingTest {
    private fun fixture(name: String) = javaClass.getResource("/grimmory/$name")!!.readText()
    private val all = AppJson.decodeFromString(ListSerializer(GrimmoryBook.serializer()), fixture("books.json"))
    private val single = all.first { it.id == 1L }
    private val folder = all.first { it.id == 2L }
    private val singleInfo = AppJson.decodeFromString(GrimmoryAudioInfo.serializer(), fixture("info_1.json"))
    private val folderInfo = AppJson.decodeFromString(GrimmoryAudioInfo.serializer(), fixture("info_2.json"))

    @Test fun notBeforeIsReadFromTheToken() {
        fun b64(s: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        assertEquals(1764877000L, GrimmoryMapping.notBefore("${b64("{\"alg\":\"HS256\"}")}.${b64("{\"sub\":\"1\",\"nbf\":1764877000}")}.sig"))
        assertNull(GrimmoryMapping.notBefore("${b64("{}")}.${b64("{\"sub\":\"1\"}")}.sig"))
        assertNull(GrimmoryMapping.notBefore("not a token"))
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
