package com.lagradost.quicknovel.reader.chapters

import com.lagradost.quicknovel.downloader.BookReader
import com.lagradost.quicknovel.downloader.StoredChapter
import java.io.File
import java.util.BitSet
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadedOpenPathTest {
    private val tempDirs = mutableListOf<File>()

    private fun tempDir(): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "quicknovel-open-path-" + UUID.randomUUID())
        assertTrue("could not create $dir", dir.mkdirs())
        tempDirs.add(dir)
        return dir
    }

    private fun chapterFile(dir: File, name: String, title: String) {
        File(dir, "$name.txt").writeText(title + "\nbody of " + title + "\n")
    }

    private fun rowsFor(stored: List<StoredChapter>, offset: Int): List<ChapterRow> = buildChapterRows(
        titles = stored.map { chapter -> chapter.title },
        chapterCount = stored.size,
        offset = offset,
        isAvailable = { index -> stored.any { chapter -> chapter.index == index && chapter.stored } },
        read = BitSet(),
        bookmarked = BitSet(),
        query = ChapterQuery(),
    )

    @After
    fun deleteTempDirs() {
        tempDirs.forEach { dir ->
            dir.deleteRecursively()
            assertFalse("temp dir left behind: $dir", dir.exists())
        }
    }

    @Test
    fun storedFilesAboveChapterZeroKeepTheirOwnIndices() {
        val dir = tempDir()
        chapterFile(dir, "12", "Chapter 12")
        chapterFile(dir, "13", "Chapter 13")

        val stored = BookReader.storedChapters(dir, 12)

        assertEquals(listOf(12, 13), stored.map { it.index })
        assertEquals(listOf("Chapter 12", "Chapter 13"), stored.map { it.title })
        assertTrue(stored.all { it.stored })
    }

    @Test
    fun aHoleKeepsItsPlaceWithoutAnInventedTitle() {
        val dir = tempDir()
        chapterFile(dir, "10", "Chapter 10")
        chapterFile(dir, "12", "Chapter 12")

        val stored = BookReader.storedChapters(dir, 10)

        assertEquals(listOf(10, 11, 12), stored.map { it.index })
        assertEquals(StoredChapter(index = 11, title = "", stored = false), stored[1])
        assertEquals(listOf(true, false, true), stored.map { it.stored })
    }

    @Test
    fun filesThatAreNotChaptersAreIgnored() {
        val dir = tempDir()
        chapterFile(dir, "5", "Chapter 5")
        File(dir, "poster.jpg").writeText("cover art")
        chapterFile(dir, "007", "Zero padded duplicate")
        File(dir, "chapter-notes.txt").writeText("not a chapter number")

        val stored = BookReader.storedChapters(dir, 5)

        assertEquals(listOf(StoredChapter(index = 5, title = "Chapter 5", stored = true)), stored)
    }

    @Test
    fun filesBelowTheDownloadOffsetAreLeftOut() {
        val dir = tempDir()
        chapterFile(dir, "3", "Chapter 3")
        chapterFile(dir, "5", "Chapter 5")

        val stored = BookReader.storedChapters(dir, 5)

        assertEquals(listOf(5), stored.map { it.index })
    }

    @Test
    fun aMissingDirectoryYieldsNoChapters() {
        val dir = File(System.getProperty("java.io.tmpdir"), "quicknovel-open-path-absent-" + UUID.randomUUID())

        assertEquals(emptyList<StoredChapter>(), BookReader.storedChapters(dir, 0))
    }

    @Test
    fun anEmptyDirectoryYieldsNoChapters() {
        val dir = tempDir()

        assertEquals(emptyList<StoredChapter>(), BookReader.storedChapters(dir, 0))
    }

    @Test
    fun rowsBuiltFromStoredFilesStayInProviderSpace() {
        val dir = tempDir()
        chapterFile(dir, "20", "Chapter 20")
        chapterFile(dir, "22", "Chapter 22")

        val stored = BookReader.storedChapters(dir, 20)
        val rows = rowsFor(stored, 20)

        assertEquals(listOf(20, 21, 22), rows.map { it.index })
        assertEquals(listOf("Chapter 20", "", "Chapter 22"), rows.map { it.title })
        assertEquals(listOf(true, false, true), rows.map { it.available })
        assertEquals(listOf(true, false, true), rows.map { it.openable })
    }
}
