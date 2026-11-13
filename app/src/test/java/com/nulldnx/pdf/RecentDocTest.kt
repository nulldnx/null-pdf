package com.nulldnx.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class RecentDocTest {

    @Test
    fun testProgressPercent() {
        val doc1 = RecentDoc(
            uriString = "content://test/doc1.pdf",
            fileName = "book.pdf",
            fileSize = 1024 * 1024,
            totalPages = 200,
            lastPageRead = 50,
            lastOpenedTimestamp = System.currentTimeMillis()
        )
        assertEquals(25, doc1.progressPercent)

        val docZero = doc1.copy(totalPages = 0, lastPageRead = 0)
        assertEquals(0, docZero.progressPercent)

        val docComplete = doc1.copy(totalPages = 100, lastPageRead = 100)
        assertEquals(100, docComplete.progressPercent)
    }

    @Test
    fun testFormattedSize() {
        val docKb = RecentDoc(
            uriString = "content://test/doc.pdf",
            fileName = "doc.pdf",
            fileSize = 450 * 1024,
            totalPages = 10,
            lastPageRead = 1,
            lastOpenedTimestamp = System.currentTimeMillis()
        )
        assertEquals("450 KB", docKb.formattedSize)

        val docMb = docKb.copy(fileSize = (3.5 * 1024 * 1024).toLong())
        assertEquals("3.5 MB", docMb.formattedSize)

        val docEmpty = docKb.copy(fileSize = 0)
        assertEquals("", docEmpty.formattedSize)
    }

    @Test
    fun testReadingThemeCycling() {
        val initial = ReadingTheme.ORIGINAL
        val second = initial.next()
        val third = second.next()
        val backToFirst = third.next()

        assertEquals(ReadingTheme.INVERT_NIGHT, second)
        assertEquals(ReadingTheme.SEPIA, third)
        assertEquals(ReadingTheme.ORIGINAL, backToFirst)

        assertNull(ReadingTheme.ORIGINAL.getColorFilter())
        assertNotNull(ReadingTheme.INVERT_NIGHT.getColorFilter())
        assertNotNull(ReadingTheme.SEPIA.getColorFilter())
    }
}
