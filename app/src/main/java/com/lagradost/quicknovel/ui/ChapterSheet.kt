package com.lagradost.quicknovel.ui

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ReadActivityViewModel
import com.lagradost.quicknovel.databinding.ChapterRowBinding
import com.lagradost.quicknovel.databinding.ChapterSheetBinding
import com.lagradost.quicknovel.downloader.BookReader
import com.lagradost.quicknovel.reader.chapters.ChapterFilter
import com.lagradost.quicknovel.reader.chapters.ChapterQuery
import com.lagradost.quicknovel.reader.chapters.ChapterRow
import com.lagradost.quicknovel.util.UIHelper.colorFromAttribute
import kotlinx.coroutines.launch

class ChapterSheet : BaseBottomSheetDialogFragment<ChapterSheetBinding>(
    BaseFragment.BindingCreator.Inflate(ChapterSheetBinding::inflate)
) {
    companion object {
        const val TAG = "chapter_sheet"
    }

    private val viewModel: ReadActivityViewModel by activityViewModels()

    private var filter = ChapterFilter.All
    private var scrolledToCurrent = false

    override fun fixLayout(view: View) = Unit

    override fun onBindingCreated(binding: ChapterSheetBinding) {
        // Rows carry provider indices; the state seam expects indices inside the opened book.
        val adapter = ChapterSheetAdapter(
            currentIndex = { viewModel.chapterOffset + viewModel.currentChapterIndex },
            onOpen = { row ->
                viewModel.seekToChapter(row.index - viewModel.chapterOffset)
                dismiss()
            },
            onBookmark = { row ->
                viewModel.toggleChapterBookmark(row.index - viewModel.chapterOffset)
            },
            onRead = { row ->
                viewModel.setChapterRead(row.index - viewModel.chapterOffset, !row.read)
            }
        )
        binding.chapterList.adapter = adapter

        binding.chapterChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            filter = filterOf(checkedIds.firstOrNull() ?: R.id.chapter_chip_all)
            applyQuery()
        }
        binding.chapterSearchField.doAfterTextChanged { applyQuery() }

        binding.chapterOpenExternal.setOnClickListener {
            val bookId = viewModel.book.id
            requireActivity().lifecycleScope.launch { BookReader.exportEpub(bookId) }
            dismiss()
        }

        viewModel.chapterRows.observe(viewLifecycleOwner) { rows ->
            adapter.submitList(rows)
            binding.chapterList.isVisible = rows.isNotEmpty()
            binding.chapterEmpty.isVisible = rows.isEmpty()
            if (rows.isEmpty()) {
                binding.chapterEmpty.text = emptyMessage(binding)
            }
            scrollToCurrent(binding, rows)
        }

        applyQuery()
    }

    private fun applyQuery() {
        val binding = binding ?: return
        viewModel.setChapterFilter(
            ChapterQuery(
                filters = setOf(filter),
                text = binding.chapterSearchField.text?.toString().orEmpty()
            )
        )
    }

    private fun scrollToCurrent(binding: ChapterSheetBinding, rows: List<ChapterRow>) {
        if (scrolledToCurrent) return
        val position = rows.indexOfFirst {
            it.index == viewModel.chapterOffset + viewModel.currentChapterIndex
        }
        if (position < 0) return
        binding.chapterList.scrollToPosition(position)
        scrolledToCurrent = true
    }

    private fun emptyMessage(binding: ChapterSheetBinding): String {
        val text = binding.chapterSearchField.text?.toString()?.trim().orEmpty()
        return if (text.isEmpty()) {
            getString(R.string.chapter_empty_filter, getString(labelRes(filter)))
        } else {
            getString(R.string.chapter_empty_search, text)
        }
    }

    private fun filterOf(chipId: Int): ChapterFilter = when (chipId) {
        R.id.chapter_chip_unread -> ChapterFilter.Unread
        R.id.chapter_chip_bookmarked -> ChapterFilter.Bookmarked
        R.id.chapter_chip_downloaded -> ChapterFilter.Downloaded
        else -> ChapterFilter.All
    }

    private fun labelRes(filter: ChapterFilter): Int = when (filter) {
        ChapterFilter.All -> R.string.chapter_filter_all
        ChapterFilter.Unread -> R.string.chapter_filter_unread
        ChapterFilter.Read -> R.string.chapter_state_read
        ChapterFilter.Bookmarked -> R.string.chapter_filter_bookmarked
        ChapterFilter.Downloaded -> R.string.chapter_filter_downloaded
    }
}

private class ChapterSheetAdapter(
    private val currentIndex: () -> Int,
    private val onOpen: (ChapterRow) -> Unit,
    private val onBookmark: (ChapterRow) -> Unit,
    private val onRead: (ChapterRow) -> Unit
) : NoStateAdapter<ChapterRow>(DiffCallback()) {

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        return ViewHolderState(
            ChapterRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )
    }

    override fun onBindContent(holder: ViewHolderState<Any>, item: ChapterRow, position: Int) {
        val binding = holder.view as? ChapterRowBinding ?: return
        val context = binding.root.context
        val current = item.index == currentIndex()
        val title = if (item.title.isBlank()) {
            context.getString(R.string.chapter_untitled, item.index + 1)
        } else {
            item.title
        }

        binding.chapterRowCurrent.isInvisible = !current
        binding.chapterRowTitle.text = title
        binding.chapterRowTitle.typeface =
            if (current) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        binding.chapterRowTitle.setTextColor(
            context.colorFromAttribute(if (item.read) R.attr.grayTextColor else R.attr.textColor)
        )
        binding.chapterRowMissing.isVisible = !item.available

        binding.chapterRowBookmark.apply {
            setImageResource(
                if (item.bookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark_outline
            )
            imageTintList = ColorStateList.valueOf(
                context.colorFromAttribute(
                    if (item.bookmarked) R.attr.colorPrimary else R.attr.grayTextColor
                )
            )
            contentDescription = context.getString(
                if (item.bookmarked) R.string.chapter_bookmark_remove
                else R.string.chapter_bookmark_add
            )
            setOnClickListener { onBookmark(item) }
        }

        binding.chapterRowRead.apply {
            imageTintList = ColorStateList.valueOf(
                context.colorFromAttribute(
                    if (item.read) R.attr.colorPrimary else R.attr.grayTextColor
                )
            )
            contentDescription = context.getString(
                if (item.read) R.string.chapter_mark_unread else R.string.chapter_mark_read
            )
            setOnClickListener { onRead(item) }
        }

        binding.root.apply {
            contentDescription = listOfNotNull(
                title,
                context.getString(
                    if (item.read) R.string.chapter_state_read else R.string.chapter_state_unread
                ),
                if (item.bookmarked) context.getString(R.string.chapter_state_bookmarked) else null,
                if (!item.available) context.getString(R.string.chapter_not_downloaded) else null
            ).joinToString(", ")
            setOnClickListener(if (item.openable) View.OnClickListener { onOpen(item) } else null)
        }
    }

    class DiffCallback : DiffUtil.ItemCallback<ChapterRow>() {
        override fun areItemsTheSame(oldItem: ChapterRow, newItem: ChapterRow): Boolean =
            oldItem.index == newItem.index

        override fun areContentsTheSame(oldItem: ChapterRow, newItem: ChapterRow): Boolean =
            oldItem == newItem
    }
}
