package com.example.doubaodownloader.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 豆包 Web 端内部接口封装。
 *
 * 实测结论（2026-12）：
 * - 公共 query 只需 aid/device_platform/version_code；拉消息体必须加 samantha_web=1。
 * - 鉴权用完整 Cookie 头（服务端可能有额外风控校验），其中必须含 sessionid。
 * - Content-Type 必须是 `application/json; encoding=utf-8`（非标准参数名），
 *   用标准的 charset=utf-8 会返回 712012002「不支持编码类型」。
 * - 这两个接口均为未公开接口，字段可能变更，解析处全部使用 opt* 容错。
 */
class DoubaoApi(
    private val cookieProvider: () -> String?,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val req = chain.request()
            android.util.Log.d(
                "DoubaoApi",
                "REQ ${req.method} ${req.url} CT=[${req.header("Content-Type")}] " +
                    "conv=[${req.header("agw-js-conv")}] cookieLen=${req.header("Cookie")?.length}",
            )
            chain.proceed(req)
        }
        .build()

    /**
     * 豆包这个接口只认 `Content-Type: application/json; encoding=utf-8`（非标准参数名）。
     * 用标准的 `charset=utf-8` 会返回 712012002「不支持编码类型」。
     *
     * 注意：OkHttp 的 BridgeInterceptor 会用 RequestBody.contentType() 覆盖手动设置的
     * Content-Type 头，而 MediaType.parse 会丢弃非标准的 `encoding` 参数，
     * 导致实际发出去变成 application/json。这里让 body 的 contentType() 返回 null，
     * 这样手写的 header 就能原样发出去。
     */
    private fun rawJsonBody(json: String): RequestBody = object : RequestBody() {
        override fun contentType(): MediaType? = null
        override fun writeTo(sink: BufferedSink) {
            sink.writeUtf8(json)
        }
    }

    private suspend fun post(path: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val cookie = cookieProvider()
            ?: throw IllegalStateException("尚未登录，请先登录豆包账号")
        if (!cookie.contains("sessionid=")) {
            throw IllegalStateException("登录态缺失 sessionid，请重新登录")
        }
        val url = "https://www.doubao.com$path?$COMMON_QUERY"
        val request = Request.Builder()
            .url(url)
            .post(rawJsonBody(body.toString()))
            .header("Content-Type", "application/json; encoding=utf-8")
            .header("agw-js-conv", "str")
            .header("Origin", "https://www.doubao.com")
            .header("Referer", "https://www.doubao.com/chat/")
            .header("Accept", "application/json, text/plain, */*")
            .header("User-Agent", USER_AGENT)
            .header("Cookie", cookie)
            .build()

        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("接口请求失败 HTTP ${response.code}: ${text.take(200)}")
            }
            val root = JSONObject(text)
            val code = root.optInt("status_code", -1)
            if (code != 0) {
                throw IllegalStateException("接口返回错误 ${root.optString("status_desc", "未知错误")} ($code)")
            }
            root
        }
    }

    suspend fun fetchConversations(): List<Conversation> = withContext(Dispatchers.IO) {
        val uplink = JSONObject().apply {
            put("conv_version", 0)
            put("limit", 100)
            put("message_count_per_conv", 0)
            put("ext", JSONObject())
            put("option", JSONObject().apply {
                put("not_need_message", true)
                put("need_complete_conversation", true)
                put("need_coco_bot", true)
                put("need_pc_pin_chain", true)
                put("pc_pin_query_type", 0)
                put("exclude_archive", true)
                put("only_archive", false)
            })
            put("api_version", 1)
            put("direction", 3)
        }
        val body = JSONObject().apply {
            put("cmd", 3200)
            put("uplink_body", JSONObject().put("pull_recent_conv_chain_uplink_body", uplink))
            put("sequence_id", UUID.randomUUID().toString())
            put("channel", 2)
            put("version", "1")
        }

        val root = post("/im/chain/recent_conv", body)
        val down = root.optJSONObject("downlink_body")
            ?.optJSONObject("pull_recent_conv_chain_downlink_body")
            ?: return@withContext emptyList()
        val cells = down.optJSONArray("cells") ?: return@withContext emptyList()

        (0 until cells.length()).mapNotNull { i ->
            val conv = cells.optJSONObject(i)?.optJSONObject("conversation") ?: return@mapNotNull null
            val id = conv.optString("conversation_id")
            if (id.isBlank()) return@mapNotNull null
            Conversation(
                id = id,
                name = conv.optString("name"),
                updateTime = conv.optLong("update_time", 0L),
            )
        }
    }

    suspend fun fetchImages(
        conversationId: String,
        onPage: (Int) -> Unit = {},
    ): List<GeneratedImage> = withContext(Dispatchers.IO) {
        val result = LinkedHashMap<String, GeneratedImage>()
        var anchor = Long.MAX_VALUE
        var page = 0

        while (page < MAX_PAGES) {
            val uplink = JSONObject().apply {
                put("conversation_id", conversationId)
                put("anchor_index", anchor)
                put("conversation_type", 3)
                put("direction", 1)
                put("limit", 50)
                put("ext", JSONObject())
                put("filter", JSONObject().put("index_list", JSONArray()))
                put("evaluate_ab_params", "")
                put("evaluate_common_params", "")
                put("option", JSONObject().put("lazy_load_strategy", 0))
            }
            val body = JSONObject().apply {
                put("cmd", 3100)
                put("uplink_body", JSONObject().put("pull_singe_chain_uplink_body", uplink))
                put("sequence_id", UUID.randomUUID().toString())
                put("channel", 2)
                put("version", "1")
            }

            val root = post("/im/chain/single", body)
            val down = root.optJSONObject("downlink_body")
                ?.optJSONObject("pull_singe_chain_downlink_body")
                ?: break
            val messages = down.optJSONArray("messages") ?: JSONArray()
            page++
            onPage(page)

            var lastIndex = anchor
            for (i in 0 until messages.length()) {
                val msg = messages.optJSONObject(i) ?: continue
                val index = msg.optLong("index_in_conv", -1L)
                if (index in 0 until lastIndex) lastIndex = index
                val blocks = msg.optJSONArray("content_block") ?: continue
                for (j in 0 until blocks.length()) {
                    val block = blocks.optJSONObject(j) ?: continue
                    if (block.optInt("block_type") != 2074) continue
                    val creations = block.optJSONObject("content")
                        ?.optJSONObject("creation_block")
                        ?.optJSONArray("creations") ?: continue
                    for (k in 0 until creations.length()) {
                        val creation = creations.optJSONObject(k) ?: continue
                        val image = creation.optJSONObject("image") ?: continue
                        val rawUrl = image.optJSONObject("image_ori_raw")?.optString("url").orEmpty()
                        if (rawUrl.isBlank()) continue
                        val imageId = image.optString("key").substringAfterLast('/').ifBlank {
                            creation.optString("id", k.toString())
                        }
                        val prompt = image.optJSONObject("gen_params")?.optString("prompt").orEmpty()
                        result.putIfAbsent(
                            imageId,
                            GeneratedImage(
                                id = imageId,
                                rawUrl = rawUrl,
                                watermarkedUrl = image.optJSONObject("image_ori")?.optString("url"),
                                width = image.optInt("width"),
                                height = image.optInt("height"),
                                prompt = prompt,
                                sourceIndex = index,
                            )
                        )
                    }
                }
            }

            val hasMore = down.optBoolean("has_more", false)
            if (!hasMore || messages.length() == 0 || lastIndex >= anchor || lastIndex <= 0L) break
            anchor = lastIndex
        }
        result.values.sortedBy { it.sourceIndex }
    }

    companion object {
        private const val COMMON_QUERY =
            "aid=497858&device_platform=web&version_code=20800&samantha_web=1"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        private const val MAX_PAGES = 40
    }
}
