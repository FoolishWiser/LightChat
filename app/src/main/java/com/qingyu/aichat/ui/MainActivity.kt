package com.qingyu.aichat.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.GravityCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.qingyu.aichat.AppGraph
import com.qingyu.aichat.QingyuApp
import com.qingyu.aichat.R
import com.qingyu.aichat.core.ChatListener
import com.qingyu.aichat.core.ChatState
import com.qingyu.aichat.data.Conversation
import com.qingyu.aichat.data.Message
import com.qingyu.aichat.data.MessageUi
import com.qingyu.aichat.data.SearchSource
import com.qingyu.aichat.data.StoredImage
import com.qingyu.aichat.databinding.ActivityMainBinding
import com.qingyu.aichat.databinding.DialogEditTextBinding
import com.qingyu.aichat.databinding.DialogModelPickerBinding
import com.qingyu.aichat.databinding.ItemPendingImageBinding
import java.io.File

/** 主界面：左侧历史会话抽屉，右侧聊天、输入栏、模型选择与图片附件。 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var graph: AppGraph
    private lateinit var historyAdapter: HistoryAdapter
    private lateinit var chatAdapter: ChatAdapter

    private var currentState: ChatState? = null
    private var draftText: String = ""
    private val pendingImages = ArrayList<StoredImage>()
    private var pendingCameraPath: String? = null
    private var importing = 0

    private var renderedConversationId: String? = null
    private var renderedLastMessageId: Long = -1L
    private var renderedMessages: List<MessageUi>? = null
    private var renderedConversations: List<Conversation>? = null
    private var renderedHistorySelectedId: String? = null
    private var scrollPending = true
    private var scrollingToBottom = false

    private var olderRequested = false
    private var olderBaselineCount = 0

    private var modelDialog: AlertDialog? = null

    private val chatListener = object : ChatListener {
        override fun onStateChanged() {
            render()
        }

        override fun onToast(message: String) {
            toast(message)
        }

        override fun onError(message: String) {
            toast(message)
        }

        override fun onComposeRestore(text: String, images: List<StoredImage>) {
            if (draftText.isNotBlank() || pendingImages.isNotEmpty()) return
            if (text.isNotEmpty()) {
                draftText = text
                binding.inputEdit.setText(text)
                binding.inputEdit.setSelection(text.length)
            }
            if (images.isNotEmpty()) {
                val room = (MAX_IMAGES - pendingImages.size).coerceAtLeast(0)
                pendingImages.addAll(images.take(room))
                refreshPendingImages()
            }
            updateSendButton()
        }
    }

    private val pickImagesLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        onImagesPicked(uris)
    }

    private val takePictureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        onCameraResult(result.resultCode == Activity.RESULT_OK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        graph = (application as QingyuApp).graph
        restoreComposer(savedInstanceState)
        setupLists()
        setupInput()
        setupClicks()
        setupBackNavigation()
        refreshPendingImages()
        if (draftText.isNotEmpty()) {
            binding.inputEdit.setText(draftText)
            binding.inputEdit.setSelection(draftText.length)
        }
        graph.chat.addListener(chatListener)
        graph.chat.start(protectedImagePaths = pendingImages.map { it.path }.toSet())
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) render()
    }

    override fun onDestroy() {
        if (::graph.isInitialized) graph.chat.removeListener(chatListener)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_DRAFT, draftText)
        outState.putString(KEY_CAMERA_PATH, pendingCameraPath)
        val paths = ArrayList<String>()
        val mimes = ArrayList<String>()
        val widths = IntArray(pendingImages.size)
        val heights = IntArray(pendingImages.size)
        val sizes = LongArray(pendingImages.size)
        pendingImages.forEachIndexed { index, image ->
            paths.add(image.path)
            mimes.add(image.mime)
            widths[index] = image.width
            heights[index] = image.height
            sizes[index] = image.size
        }
        outState.putStringArrayList(KEY_PENDING_PATHS, paths)
        outState.putStringArrayList(KEY_PENDING_MIMES, mimes)
        outState.putIntArray(KEY_PENDING_WIDTHS, widths)
        outState.putIntArray(KEY_PENDING_HEIGHTS, heights)
        outState.putLongArray(KEY_PENDING_SIZES, sizes)
    }

    private fun restoreComposer(state: Bundle?) {
        if (state == null) return
        draftText = state.getString(KEY_DRAFT).orEmpty()
        pendingCameraPath = state.getString(KEY_CAMERA_PATH)
        val paths = state.getStringArrayList(KEY_PENDING_PATHS) ?: return
        val mimes = state.getStringArrayList(KEY_PENDING_MIMES) ?: return
        val widths = state.getIntArray(KEY_PENDING_WIDTHS) ?: IntArray(0)
        val heights = state.getIntArray(KEY_PENDING_HEIGHTS) ?: IntArray(0)
        val sizes = state.getLongArray(KEY_PENDING_SIZES) ?: LongArray(0)
        pendingImages.clear()
        for (index in paths.indices) {
            if (index >= mimes.size || index >= widths.size || index >= heights.size || index >= sizes.size) break
            val path = paths[index]
            if (File(path).exists()) {
                pendingImages.add(StoredImage(path, mimes[index] ?: "", widths[index], heights[index], sizes[index]))
            }
        }
    }

    // ---------------------------------------------------------------- setup

    private fun setupLists() {
        historyAdapter = HistoryAdapter(this, object : HistoryAdapter.Callbacks {
            override fun onOpen(conversation: Conversation) {
                hideKeyboard()
                binding.drawerLayout.closeDrawer(GravityCompat.START)
                graph.chat.openConversation(conversation.id)
            }

            override fun onMenu(anchor: View, conversation: Conversation) {
                showConversationMenu(anchor, conversation)
            }
        })
        binding.historyList.layoutManager = LinearLayoutManager(this)
        binding.historyList.adapter = historyAdapter
        binding.historyList.itemAnimator = null

        chatAdapter = ChatAdapter(object : ChatAdapter.Callbacks {
            override fun onCopy(message: Message) {
                val content = message.content
                if (content.isBlank()) {
                    toast(R.string.chat_nothing_to_copy)
                    return
                }
                val manager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (manager == null) {
                    toast(R.string.toast_failed)
                    return
                }
                manager.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), content))
                toast(R.string.chat_copied)
            }

            override fun onRetry(message: Message) {
                scrollPending = true
                graph.chat.retryLast()
            }

            override fun onRegenerate(message: Message) {
                scrollPending = true
                graph.chat.regenerateLast()
            }

            override fun onOpenSource(source: SearchSource) {
                MarkdownRenderer.openUrl(this@MainActivity, source.url)
            }

            override fun onOpenImage(path: String) {
                openViewer(path)
            }

            override fun onImageLoadFailed() {
                toast(R.string.chat_image_load_failed)
            }
        })
        val layoutManager = LinearLayoutManager(this)
        layoutManager.stackFromEnd = true
        binding.messageList.layoutManager = layoutManager
        binding.messageList.adapter = chatAdapter
        binding.messageList.itemAnimator = null
        binding.messageList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                updateScrollButton()
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING || newState == RecyclerView.SCROLL_STATE_IDLE) {
                    scrollingToBottom = false
                    updateScrollButton()
                }
            }
        })
    }

    private fun setupInput() {
        binding.inputEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                draftText = s?.toString().orEmpty()
                updateSendButton()
            }
        })
        binding.btnSend.setOnClickListener {
            val state = graph.chat.state()
            if (state.activeStream != null || state.sending) {
                graph.chat.stopStreaming()
            } else {
                sendCurrentMessage()
            }
        }
    }

    private fun setupClicks() {
        binding.btnHistory.setOnClickListener {
            if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            } else {
                binding.drawerLayout.openDrawer(GravityCompat.START)
            }
        }
        binding.btnHistoryClose.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
        }
        binding.btnNewChat.setOnClickListener {
            hideKeyboard()
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            clearComposer()
            graph.chat.newConversation()
        }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.chatTitleBlock.setOnClickListener { showModelPicker() }
        binding.btnScrollBottom.setOnClickListener { scrollToBottom() }
        binding.btnLoadOlder.setOnClickListener { loadOlder() }
        binding.btnWebSearch.setOnClickListener {
            val state = graph.chat.state()
            graph.chat.setWebSearchEnabled(!state.webSearchEnabled)
        }
        binding.btnAttach.setOnClickListener { pickImages() }
        binding.btnCamera.setOnClickListener { launchCamera() }
    }

    /** 返回键在抽屉打开时先关闭抽屉，否则交回系统默认行为。 */
    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    // ---------------------------------------------------------------- render

    private fun render() {
        if (!::binding.isInitialized || !::graph.isInitialized) return
        val state = graph.chat.state()
        currentState = state
        renderTopBar(state)
        renderHistory(state)
        renderMessages(state)
        renderComposer(state)
    }

    private fun renderTopBar(state: ChatState) {
        val title = state.currentConversation?.title?.trim().orEmpty()
        binding.chatTitle.text = title.ifEmpty { getString(R.string.app_name) }
        val model = graph.chat.models().firstOrNull { it.id == state.selectedModelId }
        val modelName = when {
            model == null -> getString(R.string.chat_model_unknown)
            model.name.isNotBlank() -> model.name.trim()
            model.id.isNotBlank() -> model.id
            else -> getString(R.string.chat_model_unknown)
        }
        binding.chatModelSubtitle.text = getString(R.string.chat_model_picker_prefix, modelName)
        binding.chatTitleBlock.contentDescription = getString(R.string.chat_desc_model)
        binding.btnWebSearch.isSelected = state.webSearchEnabled
        binding.btnWebSearch.text = getString(R.string.web_search_label)
        binding.btnWebSearch.contentDescription = getString(
            if (state.webSearchEnabled) R.string.chat_web_search_on else R.string.chat_web_search_off
        )
    }

    private fun renderHistory(state: ChatState) {
        val selectedId = state.currentConversation?.id
        if (state.conversations === renderedConversations && selectedId == renderedHistorySelectedId) return
        renderedConversations = state.conversations
        renderedHistorySelectedId = selectedId
        historyAdapter.submit(state.conversations, selectedId)
        val empty = state.conversations.isEmpty()
        binding.historyEmpty.isVisible = empty
        binding.historyList.isVisible = !empty
    }

    private fun renderMessages(state: ChatState) {
        val messages = state.messages
        val conversationId = state.currentConversation?.id
        val conversationChanged = conversationId != renderedConversationId
        if (conversationChanged) {
            renderedConversationId = conversationId
            renderedLastMessageId = -1L
            scrollPending = true
            scrollingToBottom = false
            olderRequested = false
            chatAdapter.clearExpanded()
        }
        // 后台流只更新 activeStream、不改当前会话消息列表时，整个列表可直接跳过。
        if (!conversationChanged && messages === renderedMessages) return
        renderedMessages = messages
        val oldLastId = renderedLastMessageId
        val newLast = messages.lastOrNull()
        val newLastId = newLast?.message?.id ?: -1L
        val lastChanged = newLastId != oldLastId
        renderedLastMessageId = newLastId
        var stick = scrollPending || !binding.messageList.canScrollVertically(1)
        if (lastChanged && newLast?.message?.isUser == true) stick = true

        // 流式刷新时列表长度与最后一条消息 ID 都没变：只重绑最后一行，
        // 避免每次增量都重建全部 Row 并跑 DiffUtil。
        if (!conversationChanged && newLast != null && messages.isNotEmpty() &&
            messages.size == chatAdapter.itemCount && newLastId == oldLastId
        ) {
            chatAdapter.updateLast(newLast)
            binding.emptyView.isVisible = false
            if (stick) {
                scrollToEnd(animate = false)
                binding.btnScrollBottom.isVisible = false
                scrollPending = false
            } else {
                binding.messageList.post { updateScrollButton() }
            }
            return
        }

        val rows = messages.mapIndexed { index, ui -> ChatAdapter.Row(ui, index == messages.lastIndex) }
        chatAdapter.submit(rows)
        binding.emptyView.isVisible = messages.isEmpty()
        if (rows.isNotEmpty() && stick) {
            scrollToEnd(animate = false)
            binding.btnScrollBottom.isVisible = false
            scrollPending = false
        } else {
            binding.messageList.post { updateScrollButton() }
        }
    }

    private fun renderComposer(state: ChatState) {
        val room = MAX_IMAGES - pendingImages.size - importing
        val alpha = if (room > 0) 1f else 0.4f
        binding.btnAttach.alpha = alpha
        binding.btnCamera.alpha = alpha
        updateSendButton()
        if (olderRequested && (state.messages.size != olderBaselineCount || !state.hasOlderMessages)) {
            olderRequested = false
        }
        binding.btnLoadOlder.isVisible = state.hasOlderMessages
        if (state.hasOlderMessages) {
            if (olderRequested) {
                binding.btnLoadOlder.text = getString(R.string.chat_loading_older)
                binding.btnLoadOlder.isEnabled = false
                binding.btnLoadOlder.alpha = 0.6f
            } else {
                binding.btnLoadOlder.text = getString(R.string.chat_load_older)
                binding.btnLoadOlder.isEnabled = true
                binding.btnLoadOlder.alpha = 1f
            }
        }
    }

    private fun updateSendButton() {
        if (!::binding.isInitialized || !::graph.isInitialized) return
        val state = currentState ?: graph.chat.state()
        // 同一时间只允许一个活动流：无论流属于当前会话还是后台会话，
        // 输入栏都显示全局停止按钮，避免切到别的会话后无法停止后台生成。
        val streaming = state.activeStream != null || state.sending
        val canSend = streaming || draftText.isNotBlank() || pendingImages.isNotEmpty()
        binding.btnSend.isEnabled = canSend
        binding.btnSend.setBackgroundResource(if (canSend) R.drawable.bg_send_button else R.drawable.bg_send_button_disabled)
        if (streaming) {
            binding.btnSend.setImageResource(R.drawable.ic_stop)
            binding.btnSend.contentDescription = getString(R.string.chat_desc_stop)
        } else {
            binding.btnSend.setImageResource(R.drawable.ic_send)
            binding.btnSend.contentDescription = getString(R.string.chat_desc_send)
        }
    }

    private fun updateScrollButton() {
        if (!::binding.isInitialized) return
        val show = !scrollingToBottom && chatAdapter.itemCount > 0 && binding.messageList.canScrollVertically(1)
        binding.btnScrollBottom.isVisible = show
    }

    private fun scrollToBottom() {
        if (chatAdapter.itemCount <= 0 || !binding.messageList.canScrollVertically(1)) {
            scrollingToBottom = false
            binding.btnScrollBottom.isVisible = false
            return
        }
        // 平滑滚到末尾期间保持按钮隐藏，避免 onScrolled 因中途仍可继续下滑而把它重新显示出来。
        scrollingToBottom = true
        scrollToEnd(animate = true)
        binding.btnScrollBottom.isVisible = false
    }

    /**
     * 滚动到最后一条消息的底部。长回答高度超过一屏时，RecyclerView 默认的
     * scrollToPosition 会把最后一条的顶部对齐到视口顶部，看起来像回到了回答开头；
     * 这里统一改为末尾对齐：按钮用平滑滚动，自动跟随/打开会话用布局后校正。
     */
    private fun scrollToEnd(animate: Boolean) {
        val count = chatAdapter.itemCount
        if (count <= 0) return
        val recycler = binding.messageList
        val layoutManager = recycler.layoutManager as? LinearLayoutManager
        if (layoutManager == null) {
            if (animate) scrollingToBottom = false
            recycler.scrollToPosition(count - 1)
            return
        }
        if (animate) {
            val scroller = object : LinearSmoothScroller(recycler.context) {
                override fun getVerticalSnapPreference(): Int = SNAP_TO_END

                override fun onStop() {
                    // onStop 发生在最终平滑减速动画开始前；只有确实无法继续下滚（零距离）时才提前复位。
                    // 正常动画期间保持标志，等 onScrollStateChanged(IDLE) 收尾，避免按钮在动画中途重新出现。
                    if (!binding.messageList.canScrollVertically(1)) {
                        scrollingToBottom = false
                        updateScrollButton()
                    }
                }
            }
            scroller.targetPosition = count - 1
            layoutManager.startSmoothScroll(scroller)
        } else {
            recycler.scrollToPosition(count - 1)
            recycler.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    view: View,
                    left: Int,
                    top: Int,
                    right: Int,
                    bottom: Int,
                    oldLeft: Int,
                    oldTop: Int,
                    oldRight: Int,
                    oldBottom: Int
                ) {
                    recycler.removeOnLayoutChangeListener(this)
                    alignLastItemToBottom(recycler, layoutManager)
                }
            })
        }
    }

    private fun alignLastItemToBottom(recycler: RecyclerView, layoutManager: LinearLayoutManager) {
        val last = chatAdapter.itemCount - 1
        if (last < 0) return
        val child = layoutManager.findViewByPosition(last) ?: return
        val targetBottom = recycler.height - recycler.paddingBottom
        val bottomMargin = (child.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
        val delta = child.bottom + bottomMargin - targetBottom
        if (delta != 0) recycler.scrollBy(0, delta)
    }

    private fun loadOlder() {
        if (olderRequested) return
        val state = graph.chat.state()
        if (!state.hasOlderMessages) return
        olderRequested = true
        olderBaselineCount = state.messages.size
        binding.btnLoadOlder.text = getString(R.string.chat_loading_older)
        binding.btnLoadOlder.isEnabled = false
        binding.btnLoadOlder.alpha = 0.6f
        graph.chat.loadOlderMessages()
    }

    // ---------------------------------------------------------------- composer

    private fun sendCurrentMessage() {
        val state = graph.chat.state()
        if (importing > 0) {
            toast(R.string.chat_image_importing)
            return
        }
        val text = draftText
        if (text.isBlank() && pendingImages.isEmpty()) return
        val images = pendingImages.toList()
        if (!graph.chat.sendMessage(text, images, state.webSearchEnabled)) return
        draftText = ""
        binding.inputEdit.setText("")
        pendingImages.clear()
        refreshPendingImages()
        scrollPending = true
        render()
    }

    private fun clearComposer() {
        draftText = ""
        binding.inputEdit.setText("")
        val removed = pendingImages.map { it.path }
        pendingImages.clear()
        refreshPendingImages()
        updateSendButton()
        if (removed.isNotEmpty()) {
            Thread({ removed.forEach { graph.imageStore.deleteFile(it) } }, "qingyu-delete-images").start()
        }
    }

    private fun refreshPendingImages() {
        if (!::binding.isInitialized) return
        binding.pendingImagesScroll.isVisible = pendingImages.isNotEmpty()
        binding.pendingImagesContainer.removeAllViews()
        if (pendingImages.isEmpty()) {
            updateSendButton()
            return
        }
        val thumb = resources.getDimensionPixelSize(R.dimen.pending_thumb_size)
        pendingImages.forEachIndexed { index, image ->
            val item = ItemPendingImageBinding.inflate(layoutInflater, binding.pendingImagesContainer, false)
            ImageLoader.load(item.pendingImage, image.path, thumb, thumb)
            item.pendingImage.setOnClickListener { openViewer(image.path) }
            item.pendingRemove.setOnClickListener { removePendingImage(index) }
            binding.pendingImagesContainer.addView(item.root)
        }
        updateSendButton()
    }

    private fun removePendingImage(index: Int) {
        if (index !in pendingImages.indices) return
        val removed = pendingImages.removeAt(index)
        refreshPendingImages()
        Thread({ graph.imageStore.deleteFile(removed.path) }, "qingyu-delete-image").start()
    }

    private fun openViewer(path: String) {
        try {
            startActivity(ImageViewerActivity.intent(this, path))
        } catch (_: ActivityNotFoundException) {
        }
    }

    private fun remainingSlots(): Int = MAX_IMAGES - pendingImages.size - importing

    private fun pickImages() {
        if (remainingSlots() <= 0) {
            toast(R.string.chat_image_limit)
            return
        }
        try {
            pickImagesLauncher.launch(arrayOf("image/*"))
        } catch (_: ActivityNotFoundException) {
            toast(R.string.chat_no_image_picker)
        } catch (_: Exception) {
            toast(R.string.chat_no_image_picker)
        }
    }

    private fun onImagesPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val room = remainingSlots()
        if (room <= 0) {
            toast(R.string.chat_image_limit)
            return
        }
        val accepted = uris.take(room)
        if (accepted.size < uris.size) toast(R.string.chat_image_limit)
        importing += accepted.size
        toast(R.string.chat_image_importing)
        Thread({
            val stored = ArrayList<StoredImage>()
            for (uri in accepted) {
                val image = try {
                    graph.imageStore.importUri(uri)
                } catch (_: Throwable) {
                    null
                }
                if (image != null) stored.add(image)
            }
            deliverImported(accepted.size, stored)
        }, "qingyu-import-images").start()
    }

    private fun deliverImported(count: Int, stored: List<StoredImage>) {
        runOnUiThread {
            importing = (importing - count).coerceAtLeast(0)
            if (isFinishing || isDestroyed) {
                stored.forEach { image -> Thread { graph.imageStore.deleteFile(image.path) }.start() }
                return@runOnUiThread
            }
            if (stored.isEmpty()) {
                toast(R.string.chat_image_failed)
                refreshPendingImages()
                return@runOnUiThread
            }
            val room = MAX_IMAGES - pendingImages.size
            if (room <= 0) {
                toast(R.string.chat_image_limit)
                stored.forEach { image -> Thread { graph.imageStore.deleteFile(image.path) }.start() }
            } else {
                if (stored.size > room) {
                    toast(R.string.chat_image_limit)
                    stored.drop(room).forEach { image -> Thread { graph.imageStore.deleteFile(image.path) }.start() }
                }
                pendingImages.addAll(stored.take(room))
            }
            refreshPendingImages()
            updateSendButton()
        }
    }

    private fun launchCamera() {
        if (remainingSlots() <= 0) {
            toast(R.string.chat_image_limit)
            return
        }
        val file: File? = try {
            graph.imageStore.createCameraFile()
        } catch (_: Throwable) {
            null
        }
        if (file == null) {
            toast(R.string.chat_camera_failed)
            return
        }
        val uri: Uri = try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        } catch (_: Throwable) {
            file.delete()
            toast(R.string.chat_camera_failed)
            return
        }
        pendingCameraPath = file.absolutePath
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri(getString(R.string.app_name), uri)
        }
        try {
            takePictureLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            pendingCameraPath = null
            file.delete()
            toast(R.string.chat_no_camera)
        } catch (_: Exception) {
            pendingCameraPath = null
            file.delete()
            toast(R.string.chat_camera_failed)
        }
    }

    private fun onCameraResult(success: Boolean) {
        val path = pendingCameraPath
        pendingCameraPath = null
        if (path == null) return
        if (!success) {
            Thread { graph.imageStore.deleteFile(path) }.start()
            return
        }
        if (remainingSlots() <= 0) {
            toast(R.string.chat_image_limit)
            Thread { graph.imageStore.deleteFile(path) }.start()
            return
        }
        importing += 1
        Thread({
            val stored = try {
                graph.imageStore.importFile(File(path))
            } catch (_: Throwable) {
                null
            }
            graph.imageStore.deleteFile(path)
            deliverImported(1, if (stored != null) listOf(stored) else emptyList())
        }, "qingyu-import-camera").start()
    }

    // ---------------------------------------------------------------- history menu

    private fun showConversationMenu(anchor: View, conversation: Conversation) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(Menu.NONE, MENU_RENAME, 0, R.string.history_menu_rename)
        popup.menu.add(
            Menu.NONE,
            MENU_PIN,
            1,
            if (conversation.pinned) R.string.history_menu_unpin else R.string.history_menu_pin
        )
        popup.menu.add(Menu.NONE, MENU_DELETE, 2, R.string.history_menu_delete)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_RENAME -> {
                    showRenameDialog(conversation)
                    true
                }
                MENU_PIN -> {
                    graph.chat.setPinned(conversation.id, !conversation.pinned)
                    true
                }
                MENU_DELETE -> {
                    confirmDelete(conversation)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun showRenameDialog(conversation: Conversation) {
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater)
        dialogBinding.editTextInput.hint = getString(R.string.rename_hint)
        dialogBinding.editTextInput.setText(conversation.title)
        dialogBinding.editTextInput.setSelection(dialogBinding.editTextInput.text?.length ?: 0)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_title_rename)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val title = dialogBinding.editTextInput.text?.toString().orEmpty()
                graph.chat.renameConversation(conversation.id, title)
            }
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        dialogBinding.editTextInput.requestFocus()
    }

    private fun confirmDelete(conversation: Conversation) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_title)
            .setMessage(getString(R.string.delete_message, conversation.title))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_delete) { _, _ ->
                graph.chat.deleteConversation(conversation.id)
                toast(R.string.toast_conversation_deleted)
            }
            .show()
    }

    // ---------------------------------------------------------------- model picker

    private fun showModelPicker() {
        if (modelDialog?.isShowing == true) return
        val dialogBinding = DialogModelPickerBinding.inflate(layoutInflater)
        val adapter = ModelAdapter { model ->
            graph.chat.selectModel(model.id)
            modelDialog?.dismiss()
        }
        dialogBinding.modelList.layoutManager = LinearLayoutManager(this)
        dialogBinding.modelList.adapter = adapter
        val models = graph.chat.models()
        val selectedId = graph.chat.state().selectedModelId
        adapter.submit(models, selectedId)
        dialogBinding.modelListEmpty.isVisible = models.isEmpty()
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .create()
        modelDialog = dialog
        dialogBinding.btnModelRefresh.setOnClickListener {
            refreshModelsInPicker(dialogBinding, adapter)
        }
        dialog.setOnDismissListener { modelDialog = null }
        dialog.show()
    }

    private fun refreshModelsInPicker(dialogBinding: DialogModelPickerBinding, adapter: ModelAdapter) {
        val button = dialogBinding.btnModelRefresh
        if (!button.isEnabled) return
        val previousText = button.text
        button.isEnabled = false
        button.text = getString(R.string.settings_model_refreshing)
        graph.chat.refreshModels { result ->
            if (isFinishing || isDestroyed) return@refreshModels
            button.isEnabled = true
            button.text = previousText
            result.onSuccess { list ->
                adapter.submit(list, graph.chat.state().selectedModelId)
                dialogBinding.modelListEmpty.isVisible = list.isEmpty()
            }.onFailure { error ->
                val message = error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.chat_error_unknown)
                toast(getString(R.string.settings_model_refresh_failed, message))
                if (adapter.itemCount == 0) dialogBinding.modelListEmpty.isVisible = true
            }
        }
    }

    private fun hideKeyboard() {
        val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        manager?.hideSoftInputFromWindow(binding.inputEdit.windowToken, 0)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun toast(resId: Int) {
        toast(getString(resId))
    }

    companion object {
        private const val MAX_IMAGES = 4
        private const val MENU_RENAME = 1
        private const val MENU_PIN = 2
        private const val MENU_DELETE = 3
        private const val KEY_DRAFT = "draft"
        private const val KEY_CAMERA_PATH = "camera_path"
        private const val KEY_PENDING_PATHS = "pending_paths"
        private const val KEY_PENDING_MIMES = "pending_mimes"
        private const val KEY_PENDING_WIDTHS = "pending_widths"
        private const val KEY_PENDING_HEIGHTS = "pending_heights"
        private const val KEY_PENDING_SIZES = "pending_sizes"
    }
}
