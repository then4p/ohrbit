package com.ohrbit.app.data

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeriesFormattingTest {

    @Test
    fun `formatSeriesNumber strips trailing zero for whole numbers and keeps fractions`() {
        assertEquals("3", formatSeriesNumber(3.0))
        assertEquals("1", formatSeriesNumber(1.0))
        assertEquals("0", formatSeriesNumber(0.0))
        assertEquals("1.5", formatSeriesNumber(1.5))
        assertEquals("2.25", formatSeriesNumber(2.25))
    }

    @Test
    fun `formatSeriesLink formats double numbers and omits missing numbers`() {
        assertEquals("Dune: 3", formatSeriesLink("Dune", 3.0))
        assertEquals("Foundation: 1.5", formatSeriesLink("Foundation", 1.5))
        assertEquals("Dune", formatSeriesLink("Dune", null as Double?))
        assertEquals("Dune", formatSeriesLink("  Dune  ", Double.NaN))
    }

    @Test
    fun `formatSeriesLink handles JsonElement numbers, numeric strings, text indices, and nulls`() {
        assertEquals("Dune: 3", formatSeriesLink("Dune", JsonPrimitive(3)))
        assertEquals("Dune: 3", formatSeriesLink("Dune", JsonPrimitive(3.0)))
        assertEquals("Dune: 3", formatSeriesLink("Dune", JsonPrimitive("3.0")))
        assertEquals("Dune: 1.5", formatSeriesLink("Dune", JsonPrimitive("1.5")))
        assertEquals("Dune: 1-3", formatSeriesLink("Dune", JsonPrimitive("1-3")))
        assertEquals("Dune", formatSeriesLink("Dune", null as kotlinx.serialization.json.JsonElement?))
        assertEquals("Dune", formatSeriesLink("Dune", JsonNull))
        assertEquals("Dune", formatSeriesLink("Dune", JsonPrimitive("")))
        assertEquals("Dune", formatSeriesLink("Dune", JsonPrimitive("   ")))
    }

    @Test
    fun `seriesPosition parses numeric JsonPrimitives and ignores invalid values`() {
        assertEquals(3.0, seriesPosition(JsonPrimitive(3))!!, 0.0)
        assertEquals(1.5, seriesPosition(JsonPrimitive("1.5"))!!, 0.0)
        assertNull(seriesPosition(JsonNull))
        assertNull(seriesPosition(JsonPrimitive("Prologue")))
        assertNull(seriesPosition(null as kotlinx.serialization.json.JsonElement?))
    }

    @Test
    fun `BookDetail decodes optional seriesIndex from BookOrbit JSON`() {
        val withIndex = AppJson.decodeFromString(
            BookDetail.serializer(),
            """{"id":1,"title":"Dune Messiah","seriesName":"Dune","seriesIndex":2}""",
        )
        assertEquals("Dune", withIndex.seriesName)
        assertEquals("Dune: 2", formatSeriesLink(withIndex.seriesName!!, withIndex.seriesIndex))

        val withoutIndex = AppJson.decodeFromString(
            BookDetail.serializer(),
            """{"id":2,"title":"Standalone"}""",
        )
        assertNull(withoutIndex.seriesName)
        assertNull(withoutIndex.seriesIndex)
    }
}
