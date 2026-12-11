package com.example.doubaodownloader.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.doubaodownloader.DownloadService
import com.example.doubaodownloader.data.Conversation
import com.example.doubaodownloader.data.DoubaoApi
import com.example.doubaodownloader.data.DownloadBus
import com.example.doubaodownloader.data.DownloadPayload
import com.example.doubaodownloader.data.DownloadProgress
import com.example.doubaodownloader.data.GeneratedImage
import com.example.doubaodownloader.data.LoadState
import com.example.doubaodownloader.data.SessionStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainViewModel(
    private val context: Context,
    private val sessionStore: SessionStore,
    private val api: DoubaoApi,
) : ViewModel() {

    private val _loggedIn = MutableStateFlow(sessionStore.getSessionId() != null)
    val loggedIn: StateFlow<Boolean> = _loggedIn.asStateFlow()

    private val _conversations = MutableStateFlow<LoadState<List<Conversation>>>(LoadState.Idle)
    val conversations: StateFlow<LoadState<List<Conversation>>> = _conversations.asStateFlow()

    private val _selected = MutableStateFlow<Conversation?>(null)
    val selected: StateFlow<Conversation?> = _selected.asStateFlow()

    private val _images = MutableStateFlow<LoadState<List<GeneratedImage>>>(LoadState.Idle)
    val images: StateFlow<LoadState<List<GeneratedImage>>> = _images.asStateFlow()

    private val _download = MutableStateFlow<LoadState<Uri>>(LoadState.Idle)
    val download: StateFlow<LoadState<Uri>> = _download.asStateFlow()

    private val _progress = MutableStateFlow(DownloadProgress(0, 0, ""))
    val progress: StateFlow<DownloadProgress> = _progress.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        // 前台服务与 UI 通过 DownloadBus 共享进度/结果；UI 重建或切回前台时自动恢复显示。
        // 放在所有属性声明之后：StateFlow.collect 会同步发射当前值，避免访问未初始化属性。
        viewModelScope.launch {
            DownloadBus.state.collect { snap ->
                _progress.value = snap.progress
                _download.value = when {
                    snap.running -> LoadState.Loading
                    snap.resultUri != null -> LoadState.Success(snap.resultUri!!)
                    snap.error != null -> LoadState.Error(snap.error!!)
                    else -> LoadState.Idle
                }
            }
        }
    }

    fun onLoggedIn(sessionId: String) {
        sessionStore.saveSessionId(sessionId)
        _loggedIn.value = true
        loadConversations()
    }

    /** LoginScreen 已把 Cookie 写入 sessionStore，这里重新读取并加载数据。 */
    fun reloadSession() {
        _loggedIn.value = sessionStore.isLoggedIn
        if (_loggedIn.value) loadConversations()
    }

    fun logout() {
        sessionStore.clear()
        _loggedIn.value = false
        _conversations.value = LoadState.Idle
        _selected.value = null
        _images.value = LoadState.Idle
    }

    fun loadConversations() {
        _conversations.value = LoadState.Loading
        viewModelScope.launch {
            runCatching { api.fetchConversations() }
                .onSuccess { _conversations.value = LoadState.Success(it) }
                .onFailure { _conversations.value = LoadState.Error(it.message ?: "加载会话失败") }
        }
    }

    fun selectConversation(conversation: Conversation) {
        _selected.value = conversation
        _images.value = LoadState.Loading
        _download.value = LoadState.Idle
        viewModelScope.launch {
            runCatching { api.fetchImages(conversation.id) }
                .onSuccess { _images.value = LoadState.Success(it) }
                .onFailure { _images.value = LoadState.Error(it.message ?: "加载图片失败") }
        }
    }

    fun downloadAll() {
        val conversation = _selected.value ?: return
        val list = (_images.value as? LoadState.Success)?.data ?: return
        if (list.isEmpty()) return

        // 先把任务序列化到缓存文件（避免大 URL 列表撑爆 Intent），再交给前台服务执行。
        // 服务在独立生命周期运行，切后台/锁屏都不会中断下载。
        val payloadFile = DownloadPayload(conversation.displayName, list).writeToCache(context)
        DownloadBus.start(list.size)
        _download.value = LoadState.Loading
        _progress.value = DownloadProgress(0, list.size, "")
        DownloadService.start(context, payloadFile.absolutePath)
    }

    fun deselectConversation() {
        _selected.value = null
        _images.value = LoadState.Idle
        _download.value = LoadState.Idle
    }

    fun cancelDownload() {
        DownloadService.instance?.cancelDownload()
    }

    fun consumeMessage() {
        _message.value = null
    }

    @Suppress("UNCHECKED_CAST")
    class Factory(private val context: Context) : ViewModelProvider.Factory {
        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
            val store = SessionStore(context)
            // 发完整 Cookie（不只是 sessionid）：服务端可能有额外风控校验
            val api = DoubaoApi { store.cookieHeader().takeIf { it.isNotBlank() } }
            return MainViewModel(context, store, api) as T
        }
    }
}
