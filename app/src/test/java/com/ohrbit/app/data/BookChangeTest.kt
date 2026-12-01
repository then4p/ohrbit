package com.ohrbit.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a status change or reset is applied to the books shown on screen and kept offline. */
class BookChangeTest {
    private val listened = BookCard(id = 7, title = "Book", readingProgress = 100.0, readStatus = UserBookStatus("read"))
    private val halfway = BookCard(id = 8, title = "Other", readingProgress = 50.0, readStatus = UserBookStatus("reading"))

    @Test
    fun `reset clears progress and the listened status`() {
        val reset = LibraryRepository.BookChange(7, "unread", reset = true).apply(listened)
        assertNull(reset.readingProgress)
        assertEquals("unread", reset.readStatus?.status)
        assertFalse(reset.isFinished)
    }

    @Test
    fun `a status change keeps progress`() {
        val marked = LibraryRepository.BookChange(8, "read").apply(halfway)
        assertEquals(50.0, marked.readingProgress!!, 0.0)
        assertTrue(marked.isFinished)
    }

    @Test
    fun `other books are left alone`() {
        assertSame(halfway, LibraryRepository.BookChange(7, "unread", reset = true).apply(halfway))
    }

    @Test
    fun `a book at the end with no status counts as listened, an explicit status wins`() {
        assertTrue(BookCard(id = 1, readingProgress = 99.6).isFinished)
        assertFalse(BookCard(id = 1, readingProgress = 99.6, readStatus = UserBookStatus("reading")).isFinished)
    }
}
