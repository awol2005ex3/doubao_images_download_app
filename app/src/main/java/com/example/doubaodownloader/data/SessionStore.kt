package com.example.doubaodownloader.data

import android.content.Context
import android.content.SharedPreferences
import android.webkit.CookieManager
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class SessionStore(context: Context) {
    private val prefs: SharedPreferences = try {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "doubao_session_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (t: Throwable) {
        context.getSharedPreferences("doubao_session_fallback", Context.MODE_PRIVATE)
    }

    fun getSessionId(): String? = cookieMap()[KEY_SESSION]?.takeIf { it.isNotBlank() }

    val isLoggedIn: Boolean get() = getSessionId() != null

    fun cookieMap(): Map<String, String> = parseCookies(prefs.getString(KEY_COOKIE, ""))

    fun cookieHeader(): String = cookieMap().entries.joinToString("; ") { "${it.key}=${it.value}" }

    fun save(cookieMap: Map<String, String>) {
        prefs.edit().putString(KEY_COOKIE, cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }).apply()
    }

    fun saveSessionId(value: String) = save(mapOf(KEY_SESSION to value))

    fun clear() {
        prefs.edit().clear().apply()
        runCatching { CookieManager.getInstance().removeAllCookies(null) }
    }

    companion object {
        private const val KEY_COOKIE = "cookie"
        private const val KEY_SESSION = "sessionid"

        fun parseCookies(raw: String?): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            if (raw.isNullOrBlank()) return map
            for (pair in raw.split(';')) {
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                val name = pair.substring(0, idx).trim()
                val value = pair.substring(idx + 1).trim()
                if (name.isNotEmpty()) map[name] = value
            }
            return map
        }

        /** 合并多个域名的 cookie 字符串为 name -> value（后者覆盖前者）。 */
        fun mergeCookies(vararg cookieStrings: String?): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            cookieStrings.forEach { map.putAll(parseCookies(it)) }
            return map
        }

        fun extractSessionId(cookieHeader: String?): String? = parseCookies(cookieHeader)[KEY_SESSION]
    }
}
