package com.example.doubaodownloader.data

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 前台下载服务与 UI 之间的进度/结果通道。
 *
 * 服务和 Activity 运行在同一个进程，用单例 StateFlow 即可共享状态；
 * ViewModel 订阅 [state] 并映射到现有的 LoadState / DownloadProgress，
 * 这样 UI 层无需感知下载是跑在协程里还是服务里。
 */
object DownloadBus {
    data class Snapshot(
        val running: Boolean = false,
        val progress: DownloadProgress = DownloadProgress(0, 0, ""),
        val resultUri: Uri? = null,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = _state.asStateFlow()

    fun start(total: Int) {
        _state.value = Snapshot(running = true, progress = DownloadProgress(0, total, ""))
    }

    fun progress(value: DownloadProgress) {
        _state.value = _state.value.copy(
            running = true,
            progress = value,
            resultUri = null,
            error = null,
        )
    }

    fun success(uri: Uri) {
        _state.value = _state.value.copy(running = false, resultUri = uri, error = null)
    }

    fun fail(message: String) {
        _state.value = _state.value.copy(running = false, error = message, resultUri = null)
    }

    fun reset() {
        _state.value = Snapshot()
    }
}
