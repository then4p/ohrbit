package com.ohrbit.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class BookWebUrlTest {

    @Test
    fun `BookOrbit book detail URL formats with and without trailing slash or subpath`() {
        assertEquals("https://books.example.com/book/42", bookOrbitWebUrl("https://books.example.com", 42))
        assertEquals("https://books.example.com/book/42", bookOrbitWebUrl("https://books.example.com/", 42))
        assertEquals("https://example.com/bookorbit/book/42", bookOrbitWebUrl("https://example.com/bookorbit/", 42))
    }

    @Test
    fun `Audiobookshelf item detail URL formats with and without trailing slash or subpath`() {
        assertEquals(
            "https://abs.example.com/item/li_8b2f1c",
            AbsMapping.bookWebUrl("https://abs.example.com", "li_8b2f1c"),
        )
        assertEquals(
            "https://abs.example.com/item/li_8b2f1c",
            AbsMapping.bookWebUrl("https://abs.example.com/", "li_8b2f1c"),
        )
        assertEquals(
            "https://example.com/abs/item/li_8b2f1c",
            AbsMapping.bookWebUrl("https://example.com/abs/", "li_8b2f1c"),
        )
    }

    @Test
    fun `Grimmory book detail URL formats with and without trailing slash or subpath`() {
        assertEquals("https://grimmory.example.com/book/7", GrimmoryMapping.bookWebUrl("https://grimmory.example.com", 7))
        assertEquals("https://grimmory.example.com/book/7", GrimmoryMapping.bookWebUrl("https://grimmory.example.com/", 7))
        assertEquals("https://example.com/grimmory/book/7", GrimmoryMapping.bookWebUrl("https://example.com/grimmory/", 7))
    }
}
