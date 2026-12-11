package com.example.doubaodownloader.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 交给前台服务的下载任务描述。
 *
 * 图片列表可能很大（几十到上百张，URL 也很长），直接放进 Intent extras 会超过
 * Binder 的 1MB 事务上限。因此先把任务序列化到 cacheDir 下的 JSON 文件，
 * Intent 里只传一个路径。
 */
data class DownloadPayload(
    val conversationName: String,
    val images: List<GeneratedImage>,
) {
    fun writeToCache(context: Context): File {
        val dir = File(context.cacheDir, "download_jobs").apply { mkdirs() }
        // 每次任务用独立文件名，避免旧任务文件被覆盖后服务读错
        val file = File(dir, "job_${System.currentTimeMillis()}_${hashCode()}.json")
        val arr = JSONArray()
        images.forEach { img ->
            arr.put(
                JSONObject().apply {
                    put("id", img.id)
                    put("rawUrl", img.rawUrl)
                    put("watermarkedUrl", img.watermarkedUrl)
                    put("width", img.width)
                    put("height", img.height)
                    put("prompt", img.prompt)
                    put("sourceIndex", img.sourceIndex)
                },
            )
        }
        val root = JSONObject().apply {
            put("conversationName", conversationName)
            put("images", arr)
        }
        file.writeText(root.toString())
        return file
    }

    companion object {
        fun fromFile(file: File): DownloadPayload {
            val root = JSONObject(file.readText())
            val arr = root.optJSONArray("images") ?: JSONArray()
            val images = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                GeneratedImage(
                    id = o.optString("id"),
                    rawUrl = o.optString("rawUrl"),
                    watermarkedUrl = o.optString("watermarkedUrl").takeIf { it.isNotBlank() },
                    width = o.optInt("width"),
                    height = o.optInt("height"),
                    prompt = o.optString("prompt"),
                    sourceIndex = o.optLong("sourceIndex"),
                )
            }
            return DownloadPayload(root.optString("conversationName"), images)
        }
    }
}
