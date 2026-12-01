package com.example.audiobookorbit.data

import org.junit.Assert.assertEquals
import org.junit.Test

class QuerySerializationTest {
    @Test
    fun `filter tree uses BookOrbit's type discriminator at every level`() {
        val q = BookQuery(
            filter = RuleGroup(rules = listOf(Rule("format", "includesAny", listOf("m4b")), RuleGroup("OR", listOf(Rule("readProgress", "isFinished"))))),
            sort = listOf(SortSpec("title", "asc")),
            pagination = Pagination(0, 1),
        )
        assertEquals(
            """{"filter":{"type":"group","join":"AND","rules":[{"type":"rule","field":"format","operator":"includesAny","value":["m4b"]},""" +
                """{"type":"group","join":"OR","rules":[{"type":"rule","field":"readProgress","operator":"isFinished"}]}]},""" +
                """"sort":[{"field":"title","dir":"asc"}],"pagination":{"page":0,"size":1}}""",
            AppJson.encodeToString(BookQuery.serializer(), q),
        )
    }
}
