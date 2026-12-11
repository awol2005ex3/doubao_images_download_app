package com.example.doubaodownloader.data

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ImageDownloader(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun downloadAndZip(
        conversationName: String,
        images: List<GeneratedImage>,
        onProgress: (DownloadProgress) -> Unit,
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            require(images.isNotEmpty()) { "该会话没有可下载的图片" }
            val workDir = File(context.cacheDir, "download_${System.currentTimeMillis()}").apply { mkdirs() }
            var done = 0
            val total = images.size

            for (image in images) {
                ensureActive()
                onProgress(DownloadProgress(done, total, image.fileName))
                val bytes = fetchBytes(image.rawUrl)
                File(workDir, image.fileName).writeBytes(bytes)
                done++
                onProgress(DownloadProgress(done, total, image.fileName))
            }

            val safeName = conversationName.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60).ifBlank { "doubao_images" }
            val zipFile = File(workDir, "$safeName.zip")
            ZipOutputStream(FileOutputStream(zipFile)).use { zip ->
                workDir.listFiles()?.filter { it.extension == "png" || it.extension == "jpg" || it.extension == "jpeg" || it.extension == "webp" }
                    ?.sortedBy { it.name }
                    ?.forEach { file ->
                        zip.putNextEntry(ZipEntry(file.name))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
            }

            val values = android.content.ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "$safeName.zip")
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/DoubaoDownloader")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建下载文件")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                zipFile.inputStream().use { it.copyTo(out) }
            } ?: error("无法写入下载文件")
            workDir.deleteRecursively()
            uri
        }
    }

    private fun fetchBytes(url: String): ByteArray {
        val request = Request.Builder().url(url).header("Referer", "https://www.doubao.com/").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("下载失败 HTTP ${response.code}: ${url.take(80)}")
            val body = response.body ?: error("图片内容为空")
            val out = ByteArrayOutputStream()
            BufferedInputStream(body.byteStream()).use { it.copyTo(out) }
            return out.toByteArray()
        }
    }
}
