package com.qingyu.aichat.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.qingyu.aichat.R
import com.qingyu.aichat.data.Conversation
import com.qingyu.aichat.data.TimeBucket
import com.qingyu.aichat.data.TimeGrouping
import com.qingyu.aichat.databinding.ItemHistoryConversationBinding
import com.qingyu.aichat.databinding.ItemHistoryHeaderBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 历史会话列表：置顶区 + 今天 / 昨天 / 最近 7 天 / 更早 分组，带头部与条目两种视图。 */
class HistoryAdapter(
    context: Context,
    private val callbacks: Callbacks
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    interface Callbacks {
        fun onOpen(conversation: Conversation)
        fun onMenu(anchor: View, conversation: Conversation)
    }

    sealed class Row {
        data class Header(val title: String) : Row()
        data class Item(val conversation: Conversation) : Row()
    }

    private val appContext = context.applicationContext
    private var rows: List<Row> = emptyList()
    private var selectedId: String? = null
    private var now: Long = System.currentTimeMillis()
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateTimeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    fun submit(conversations: List<Conversation>, selectedId: String?, now: Long = System.currentTimeMillis()) {
        val oldRows = rows
        val oldSelected = this.selectedId
        val newRows = buildRows(conversations, now)
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldRows.size
            override fun getNewListSize(): Int = newRows.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val old = oldRows[oldItemPosition]
                val new = newRows[newItemPosition]
                return when {
                    old is Row.Item && new is Row.Item -> old.conversation.id == new.conversation.id
                    old is Row.Header && new is Row.Header -> old.title == new.title
                    else -> false
                }
            }
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val old = oldRows[oldItemPosition]
                val new = newRows[newItemPosition]
                if (old != new) return false
                return when (new) {
                    is Row.Item -> ((old as Row.Item).conversation.id == oldSelected) == (new.conversation.id == selectedId)
                    else -> true
                }
            }
        }, false)
        rows = newRows
        this.selectedId = selectedId
        this.now = now
        diff.dispatchUpdatesTo(this)
    }

    private fun buildRows(conversations: List<Conversation>, now: Long): List<Row> {
        val result = ArrayList<Row>()
        val pinned = conversations.filter { it.pinned }
            .sortedWith(compareByDescending<Conversation> { it.pinnedAt ?: 0L }.thenByDescending { it.lastUsedAt })
        if (pinned.isNotEmpty()) {
            result.add(Row.Header(appContext.getString(R.string.group_pinned)))
            pinned.forEach { result.add(Row.Item(it)) }
        }
        val nonPinned = conversations.filter { !it.pinned }
        for ((bucket, list) in TimeGrouping.group(nonPinned, now)) {
            result.add(Row.Header(titleFor(bucket)))
            list.forEach { result.add(Row.Item(it)) }
        }
        return result
    }

    private fun titleFor(bucket: TimeBucket): String = when (bucket) {
        TimeBucket.TODAY -> appContext.getString(R.string.group_today)
        TimeBucket.YESTERDAY -> appContext.getString(R.string.group_yesterday)
        TimeBucket.WEEK -> appContext.getString(R.string.group_week)
        TimeBucket.EARLIER -> appContext.getString(R.string.group_earlier)
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = if (rows[position] is Row.Header) TYPE_HEADER else TYPE_ITEM

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(ItemHistoryHeaderBinding.inflate(inflater, parent, false))
        } else {
            ItemHolder(ItemHistoryConversationBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.Header -> (holder as HeaderHolder).bind(row.title)
            is Row.Item -> (holder as ItemHolder).bind(row.conversation)
        }
    }

    private inner class HeaderHolder(private val binding: ItemHistoryHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(title: String) {
            binding.historyHeaderText.text = title
        }
    }

    private inner class ItemHolder(private val binding: ItemHistoryConversationBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(conversation: Conversation) {
            binding.root.isSelected = conversation.id == selectedId
            binding.historyPin.isVisible = conversation.pinned
            val title = conversation.title.trim()
            binding.historyTitle.text = title.ifEmpty { appContext.getString(R.string.history_today_fallback) }
            val time = if (TimeGrouping.bucket(conversation.lastUsedAt, now) == TimeBucket.TODAY) {
                timeFormat.format(Date(conversation.lastUsedAt))
            } else {
                dateTimeFormat.format(Date(conversation.lastUsedAt))
            }
            binding.historySubtitle.text = if (conversation.pinned) "置顶 · $time" else time
            binding.root.setOnClickListener { callbacks.onOpen(conversation) }
            binding.root.setOnLongClickListener {
                callbacks.onMenu(binding.historyMore, conversation)
                true
            }
            binding.historyMore.setOnClickListener { callbacks.onMenu(it, conversation) }
        }
    }

    private fun View.setVisible(visible: Boolean) {
        visibility = if (visible) View.VISIBLE else View.GONE
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_ITEM = 1
    }
}
