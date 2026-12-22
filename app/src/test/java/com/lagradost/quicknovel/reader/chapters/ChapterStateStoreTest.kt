package com.lagradost.quicknovel.reader.chapters

import java.util.BitSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterStateStoreTest {
    private class InMemoryBytes : ChapterStateBytes {
        private val saved = LinkedHashMap<Pair<String, String>, ByteArray>()

        override fun load(key: String, bookId: String): ByteArray? =
            saved[key to bookId]?.copyOf()

        override fun save(key: String, bookId: String, value: ByteArray) {
            saved[key to bookId] = value.copyOf()
        }
    }

    private fun bits(vararg positions: Int): BitSet = BitSet().apply {
        positions.forEach { position -> set(position) }
    }

    @Test
    fun savedReadBitsComeBackThroughTheStoredStore() {
        val store = StoredChapterStateStore(InMemoryBytes())
        val read = bits(1, 4, 9)

        store.setRead(7, read)

        assertEquals(read, store.read(7))
    }

    @Test
    fun savedBookmarkBitsComeBackThroughTheStoredStore() {
        val store = StoredChapterStateStore(InMemoryBytes())
        val bookmarked = bits(2, 8)

        store.setBookmarked(7, bookmarked)

        assertEquals(bookmarked, store.bookmarked(7))
    }

    @Test
    fun readAndBookmarkStateStayApartForTheSameBook() {
        val store = StoredChapterStateStore(InMemoryBytes())

        store.setRead(7, bits(1))
        store.setBookmarked(7, bits(2))

        assertEquals(bits(1), store.read(7))
        assertEquals(bits(2), store.bookmarked(7))
    }

    @Test
    fun savingStateUnderASecondBookIdLeavesTheFirstIdIntact() {
        val store = StoredChapterStateStore(InMemoryBytes())
        val firstId = 100
        val secondId = 200

        store.setRead(firstId, bits(3))
        store.setBookmarked(firstId, bits(5))

        store.setRead(secondId, store.read(firstId))
        store.setBookmarked(secondId, store.bookmarked(firstId))

        assertEquals(bits(3), store.read(firstId))
        assertEquals(bits(3), store.read(secondId))
        assertEquals(bits(5), store.bookmarked(firstId))
        assertEquals(bits(5), store.bookmarked(secondId))
        assertTrue(store.read(300).isEmpty)
        assertTrue(store.bookmarked(300).isEmpty)
    }

    @Test
    fun theInMemoryStoreKeepsEachBooksStateSeparate() {
        val store = InMemoryChapterStateStore()

        store.setRead(1, bits(2))
        store.setBookmarked(1, bits(3))
        store.setRead(2, bits(4))

        assertEquals(bits(2), store.read(1))
        assertEquals(bits(3), store.bookmarked(1))
        assertEquals(bits(4), store.read(2))
        assertTrue(store.bookmarked(2).isEmpty)
    }

    @Test
    fun mutatingTheSavedReadBitsetDoesNotChangeTheInMemoryStore() {
        val store = InMemoryChapterStateStore()
        val read = bits(2)

        store.setRead(1, read)
        read.set(5)

        assertEquals(bits(2), store.read(1))
    }

    @Test
    fun mutatingTheReturnedReadBitsetDoesNotChangeTheInMemoryStore() {
        val store = InMemoryChapterStateStore()
        store.setRead(1, bits(2))

        val returned = store.read(1)
        returned.set(9)

        assertEquals(bits(2), store.read(1))
    }

    @Test
    fun mutatingTheReturnedBookmarkBitsetDoesNotChangeTheInMemoryStore() {
        val store = InMemoryChapterStateStore()
        store.setBookmarked(1, bits(2))

        val returned = store.bookmarked(1)
        returned.set(9)

        assertEquals(bits(2), store.bookmarked(1))
    }
}
