package com.lagradost.quicknovel.reader.chapters

import com.lagradost.quicknovel.EPUB_BITSET_POSITION
import com.lagradost.quicknovel.EPUB_BOOKMARK_BITSET
import java.util.BitSet

/** Per-book chapter read and bookmark state, both addressed in provider index space. */
interface ChapterStateStore {
    fun read(bookId: Int): BitSet
    fun bookmarked(bookId: Int): BitSet
    fun setRead(bookId: Int, bits: BitSet)
    fun setBookmarked(bookId: Int, bits: BitSet)
}

/** Byte-array persistence behind the store; the app wires this to the preference keys. */
interface ChapterStateBytes {
    fun load(key: String, bookId: String): ByteArray?
    fun save(key: String, bookId: String, value: ByteArray)
}

/**
 * The store the reader uses: the read bitset keeps the key it has always had and the bookmark
 * bitset sits beside it, so both survive a restart and move with a re-keyed download.
 */
class StoredChapterStateStore(private val bytes: ChapterStateBytes) : ChapterStateStore {
    override fun read(bookId: Int): BitSet =
        bytes.load(EPUB_BITSET_POSITION, bookId.toString()).toBits()

    override fun bookmarked(bookId: Int): BitSet =
        bytes.load(EPUB_BOOKMARK_BITSET, bookId.toString()).toBits()

    override fun setRead(bookId: Int, bits: BitSet) {
        bytes.save(EPUB_BITSET_POSITION, bookId.toString(), bits.toByteArray())
    }

    override fun setBookmarked(bookId: Int, bits: BitSet) {
        bytes.save(EPUB_BOOKMARK_BITSET, bookId.toString(), bits.toByteArray())
    }
}

class InMemoryChapterStateStore : ChapterStateStore {
    private val readBits = HashMap<Int, BitSet>()
    private val bookmarkBits = HashMap<Int, BitSet>()

    override fun read(bookId: Int): BitSet = readBits[bookId].copy()
    override fun bookmarked(bookId: Int): BitSet = bookmarkBits[bookId].copy()

    override fun setRead(bookId: Int, bits: BitSet) {
        readBits[bookId] = bits.copy()
    }

    override fun setBookmarked(bookId: Int, bits: BitSet) {
        bookmarkBits[bookId] = bits.copy()
    }
}

private fun BitSet?.copy(): BitSet = BitSet().apply {
    if (this@copy != null) or(this@copy)
}

private fun ByteArray?.toBits(): BitSet = if (this == null) BitSet() else BitSet.valueOf(this)
