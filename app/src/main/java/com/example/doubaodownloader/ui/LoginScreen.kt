package com.example.doubaodownloader.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.doubaodownloader.data.SessionStore
import kotlinx.coroutines.delay

private const val LOGIN_URL = "https://www.doubao.com/"

/**
 * 修复豆包 PC 版在手机 WebView 里的两个问题：
 * 1. body 高度为 0（内容在子元素上但 body 撑不开），导致 WebView 不绘制任何内容 → 白屏。
 *    这里给 html/body 强制最小高度并让内容可见。
 * 2. 页面 viewport 带 user-scalable=no / maximum-scale=1，禁止缩放 → 解除限制。
 */
private val FIX_LAYOUT_JS = """
(function(){
  var m=document.querySelector('meta[name="viewport"]');
  if(!m){ m=document.createElement('meta'); m.name='viewport'; document.head.appendChild(m); }
  m.setAttribute('content','width=device-width, initial-scale=1, minimum-scale=0.3, maximum-scale=5, user-scalable=yes');
  var st=document.createElement('style');
  st.id='__db_layout_fix';
  st.textContent=
    'html,body{min-height:100%!important;height:auto!important;overflow:visible!important;}'+
    'body>*{min-height:1px;}';
  if(!document.getElementById('__db_layout_fix')) document.head.appendChild(st);
})()
""".trimIndent()

/**
 * 内嵌 WebView 登录页：桌面 UA 打开豆包，整体适配屏幕并支持双指缩放，
 * 用户可自行关闭弹窗、点原生登录按钮；轮询多域名 Cookie。
 *
 * 登录流程较长（含短信验证码），因此**不自动关闭**：
 * 检测到登录态 cookie 后显示「确认登录完成」按钮，由用户确认后才退出。
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(
    sessionStore: SessionStore,
    onLoggedIn: () -> Unit,
    onBack: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var detectedCookies by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val cookieManager = remember { CookieManager.getInstance() }

    // 轮询 Cookie：只提示「已检测到」，不自动退出
    LaunchedEffect(Unit) {
        cookieManager.setAcceptCookie(true)
        while (true) {
            delay(1000)
            val merged = SessionStore.mergeCookies(
                cookieManager.getCookie("https://www.doubao.com"),
                cookieManager.getCookie("https://doubao.com"),
                cookieManager.getCookie("https://accounts.doubao.com"),
                cookieManager.getCookie("https://www.doubao.com/chat/"),
            )
            if (merged["sessionid"] != null) {
                detectedCookies = merged
            }
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("登录豆包") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(onClick = { webView?.zoomOut() }) { Text("－") }
                    TextButton(onClick = { webView?.zoomIn() }) { Text("＋") }
                    TextButton(onClick = {
                        webView?.let { it.clearCache(true); it.loadUrl(LOGIN_URL) }
                    }) { Text("刷新") }
                },
            )
        },
        bottomBar = {
            // 登录态就绪后出现的确认条：用户点「确认登录完成」才关闭 WebView
            if (detectedCookies["sessionid"] != null) {
                Surface(
                    tonalElevation = 3.dp,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "已检测到登录状态",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                "完成短信验证后，点右侧按钮返回",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Button(
                            onClick = {
                                sessionStore.save(detectedCookies)
                                onLoggedIn()
                            },
                        ) { Text("确认登录完成") }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        webView = this
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.userAgentString =
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        // 开启缩放：双指手势 + 顶部 ＋/－ 按钮
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                // 尽早注入，等 DOM 建好立即修正
                                view?.evaluateJavascript(FIX_LAYOUT_JS, null)
                            }
                            override fun onPageFinished(view: WebView?, url: String?) {
                                loading = false
                                // 豆包是 SPA，渲染完成后还会重排，多次重应用修正
                                view?.evaluateJavascript(FIX_LAYOUT_JS, null)
                                view?.postDelayed({
                                    view.evaluateJavascript(FIX_LAYOUT_JS, null)
                                }, 1500)
                            }
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean = false
                        }
                        loadUrl(LOGIN_URL)
                    }
                },
            )
            if (loading) {
                LinearProgressIndicator(
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                )
            }
        }
    }
}
