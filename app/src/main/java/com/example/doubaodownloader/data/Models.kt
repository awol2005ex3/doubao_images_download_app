package com.example.doubaodownloader.data

data class Conversation(
    val id: String,
    val name: String,
    val updateTime: Long,
) {
    val displayName: String get() = name.ifBlank { "未命名对话" }
}

data class GeneratedImage(
    val id: String,
    val rawUrl: String,
    val watermarkedUrl: String?,
    val width: Int,
    val height: Int,
    val prompt: String,
    val sourceIndex: Long,
) {
    val fileName: String
        get() = "img_${sourceIndex.toString().padStart(4, '0')}_${id.take(12)}.${extensionFromUrl(rawUrl)}"
}

private fun extensionFromUrl(url: String): String {
    val path = url.substringBefore("?").substringBefore("~")
    return path.substringAfterLast('.', "png").lowercase().ifBlank { "png" }
}

data class DownloadProgress(
    val done: Int,
    val total: Int,
    val currentName: String,
) {
    val percent: Int get() = if (total == 0) 0 else done * 100 / total
}

sealed class LoadState<out T> {
    data object Idle : LoadState<Nothing>()
    data object Loading : LoadState<Nothing>()
    data class Success<T>(val data: T) : LoadState<T>()
    data class Error(val message: String) : LoadState<Nothing>()
}
