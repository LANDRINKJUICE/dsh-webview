package io.github.landrinkjuice.dshwebview

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * 单页 WebView 壳：只做一件事——把 dsh 的网页面板原样显示出来。
 *
 * 启停由 Eta 负责，这里既不启动也不停止任何进程，只连一个固定地址。
 * 因此壳子不需要知道 token：Eta 装进 dsh 的 `dsh-eta-panel` 插件会把
 * 回环来源的请求认作 owner，页面直接进。
 *
 * 连不上时给出可操作的提示，而不是白屏——白屏是这类壳子最糟糕的失败形态。
 */
class MainActivity : ComponentActivity() {

    private var webView: WebView? = null

    /** 加载状态：决定盖在 WebView 上是进度条还是错误页。 */
    private var loadState by mutableStateOf<LoadState>(LoadState.Loading)
    private var progress by mutableStateOf(0f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                Scaffold { padding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                    ) {
                        DshWebView(
                            onCreated = { created ->
                                webView = created
                                created.loadUrl(PANEL_URL)
                            },
                            onProgress = { progress = it },
                            onStateChange = { loadState = it },
                        )
                        when (val state = loadState) {
                            LoadState.Loading -> LoadingOverlay(progress)
                            is LoadState.Failed -> ErrorOverlay(
                                reason = state.reason,
                                onRetry = {
                                    loadState = LoadState.Loading
                                    progress = 0f
                                    webView?.loadUrl(PANEL_URL)
                                },
                            )
                            LoadState.Ready -> Unit
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        // WebView 必须显式销毁，否则它会一直持有 Activity 并漏掉整个页面树。
        webView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
        webView = null
        super.onDestroy()
    }

    @Composable
    private fun DshWebView(
        onCreated: (WebView) -> Unit,
        onProgress: (Float) -> Unit,
        onStateChange: (LoadState) -> Unit,
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                createWebView(context, onProgress, onStateChange).also(onCreated)
            },
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(
        context: Context,
        onProgress: (Float) -> Unit,
        onStateChange: (LoadState) -> Unit,
    ): WebView = WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true // dsh 的登录态与会话偏好存在 localStorage，必须开
            databaseEnabled = true
            // 固定 origin 才能让 localStorage 长期有效：这里不启用 file:// 访问，
            // 也不改写 UA 里的 origin，避免把「同一站点」拆成两个。
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = false
            builtInZoomControls = false
            displayZoomControls = false
            // 面板是桌面优先的布局，用桌面 UA 拿到的信息密度更合适。
            userAgentString = "$userAgentString DshWebView/1.0"
        }
        // cookie 必须持久化：dsh 的会话 cookie 是 SameSite=Strict，重启 App 后还要用。
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                val url = request.url
                // 回环地址留在壳内；其它链接（文档、GitHub 等）交给系统浏览器，
                // 免得把壳子变成一个没有地址栏、退不回去的浏览器。
                return if (isPanelUrl(url)) {
                    false
                } else {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url)) }
                    true
                }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                onStateChange(LoadState.Loading)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                onProgress(1f)
                onStateChange(LoadState.Ready)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: android.webkit.WebResourceError,
            ) {
                // 只处理主文档的失败；子资源失败不该把整页判成打不开。
                if (!request.isForMainFrame) return
                onStateChange(
                    LoadState.Failed(
                        reason = error.description?.toString()?.takeIf { it.isNotBlank() }
                            ?: "无法连接 ${PANEL_URL}",
                    ),
                )
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                if (!request.isForMainFrame) return
                onStateChange(
                    LoadState.Failed(
                        reason = "面板返回 HTTP ${errorResponse.statusCode}",
                    ),
                )
            }
        }
        webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                onProgress(newProgress / 100f)
            }
        }
        onStateChange(LoadState.Loading)
    }

    private fun isPanelUrl(uri: Uri): Boolean {
        val host = uri.host ?: return false
        return host == "127.0.0.1" || host == "localhost" || host == "[::1]" || host == "::1"
    }

    /** 加载中：细进度条 + 一行说明，盖在 WebView 上面。 */
    @Composable
    private fun BoxScope.LoadingOverlay(progress: Float) {
        // 直接吃外层 Box 的作用域：再套一层 Box，下面的 align 会指到内层，进度条就跑到中间去了。
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(36.dp))
            Text(
                text = stringResource(R.string.connecting),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
        AnimatedVisibility(visible = progress in 0.01f..0.99f, modifier = Modifier.align(Alignment.TopCenter)) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    /** 打不开：说清连的是哪个地址、下一步该做什么。 */
    @Composable
    private fun ErrorOverlay(reason: String, onRetry: () -> Unit) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.error_title),
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp),
                )
                Text(
                    text = stringResource(R.string.error_hint, PANEL_URL),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 20.dp),
                )
                Button(onClick = onRetry, modifier = Modifier.padding(top = 24.dp)) {
                    Icon(imageVector = Icons.Default.Refresh, contentDescription = null)
                    Text(
                        text = stringResource(R.string.retry),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }

    companion object {
        /**
         * dsh 面板地址。端口由 Eta 固定为 4097；启停全在 Eta 侧，壳子只连不管。
         * 换端口时这里和 Eta 的 `DshRuntimeManager.PANEL_PORT` 要一起改。
         */
        private const val PANEL_URL = "http://127.0.0.1:4097/"
    }
}

/** WebView 的加载状态。 */
private sealed interface LoadState {
    data object Loading : LoadState
    data object Ready : LoadState
    data class Failed(val reason: String) : LoadState
}
