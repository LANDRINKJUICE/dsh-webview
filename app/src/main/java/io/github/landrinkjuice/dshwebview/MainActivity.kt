package io.github.landrinkjuice.dshwebview

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import java.io.File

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

    /**
     * 页面实际的背景色（ARGB）。
     *
     * 不按 prefers-color-scheme 猜：dsh 的主题是它自己的设置（system/light/dark），
     * 跟系统深浅不一定一致，猜错就在状态栏与页面之间留一条白边。
     * 这里直接读页面 body 的 computed background-color。
     */
    private var pageBackground by mutableStateOf(0xFF151517.toInt())

    /** 页面背景是深色吗——决定系统栏图标用亮还是暗。 */
    private val pageDark: Boolean
        get() {
            val r = (pageBackground shr 16) and 0xFF
            val g = (pageBackground shr 8) and 0xFF
            val b = pageBackground and 0xFF
            return (r * 299 + g * 587 + b * 114) / 1000 < 128
        }

    /** WebView 的文件选择回调：`<input type="file">` 会走到这里。 */
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    /** 这次文件选择如果走了拍照，结果不在 data 里，而是在这里。 */
    private var pendingCameraUri: Uri? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val callback = fileChooserCallback
        fileChooserCallback = null
        if (callback == null) return@registerForActivityResult
        val cameraUri = pendingCameraUri
        pendingCameraUri = null
        if (result.resultCode != RESULT_OK) {
            callback.onReceiveValue(null)
            return@registerForActivityResult
        }
        val data = result.data
        val clip = data?.clipData
        val uris: Array<Uri> = when {
            clip != null -> Array(clip.itemCount) { index -> clip.getItemAt(index).uri }
            data?.data != null -> arrayOf(data.data!!)
            // 拍照：相机把图写到 EXTRA_OUTPUT，回调里没有 data。
            cameraUri != null -> arrayOf(cameraUri)
            else -> emptyArray()
        }
        callback.onReceiveValue(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // 壳子自身的配色只用来填系统栏与加载/错误页，真正的界面在 WebView 里。
            MaterialTheme(
                colorScheme = if (pageDark) darkColorScheme() else lightColorScheme(),
            ) {
                LaunchedEffect(pageBackground) {
                    // 只调系统栏图标明暗；不设 statusBarColor/navigationBarColor——
                    // targetSdk 35 起系统强制 edge-to-edge，设了也会被忽略。
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !pageDark
                        isAppearanceLightNavigationBars = !pageDark
                    }
                }
                // 不用 Scaffold：它按 insets 内缩，页面就会「边缘没显示全」，
                // 状态栏位置露出的容器色也就是那条白边。全屏铺开交给页面自己处理。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(androidx.compose.ui.graphics.Color(pageBackground)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            // 全屏会让内容钻到状态栏下面、顶部按钮点不到；把系统栏内缩加回来，
                            // 外层同色背景保证看不出接缝。
                            .windowInsetsPadding(WindowInsets.systemBars),
                    ) {
                        DshWebView(
                            onCreated = { created ->
                                webView = created
                                created.loadUrl(PANEL_URL)
                            },
                            onProgress = { progress = it },
                            onStateChange = { loadState = it },
                            onBackgroundChange = { pageBackground = it },
                        )
                        when (val state = loadState) {
                            LoadState.Loading -> LoadingBar(progress)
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
        onBackgroundChange: (Int) -> Unit,
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                createWebView(context, onProgress, onStateChange, onBackgroundChange).also(onCreated)
            },
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(
        context: Context,
        onProgress: (Float) -> Unit,
        onStateChange: (LoadState) -> Unit,
        onBackgroundChange: (Int) -> Unit,
    ): WebView = WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true // dsh 的登录态与会话偏好存在 localStorage，必须开
            databaseEnabled = true
            // 固定 origin 才能让 localStorage 长期有效：这里不启用 file:// 访问。
            allowFileAccess = false
            // 文件选择返回的是 content:// URI，这个开关必须开（默认 true，上一版误设成了 false）。
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = false
            builtInZoomControls = false
            displayZoomControls = false
            // 不改 UA：dsh 按 UA 判断手机/平板，多一个后缀就可能换一套布局。
        }
        // WebView 默认白底，深色页面加载前会闪一下白；透明后露出壳子的主题底色。
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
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
                // 读页面实际背景色，并持续观察它的变化。
                view.evaluateJavascript(READ_BG_JS) { value ->
                    parseArgb(value?.trim('"'))?.let(onBackgroundChange)
                }
                view.evaluateJavascript(OBSERVE_BG_JS, null)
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
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                onProgress(newProgress / 100f)
            }

            /**
             * 让 `<input type="file">` 真正弹出系统选择器。
             *
             * WebView 默认不处理文件选择，点了没反应——用户会以为「只能 @ 引用文件」。
             */
            override fun onShowFileChooser(
                webView: WebView,
                resultCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams,
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = resultCallback
                pendingCameraUri = null
                return try {
                    val pick = fileChooserParams.createIntent()
                    // Chrome 的文件选择器不管 accept 都会带「相机」入口，照它学：总是加。
                    // dsh 的输入框只有子代理续聊才设 accept=image/*，普通会话 accept 为空。
                    val camera = cameraIntent(webView.context)
                    val chooser = if (camera == null) {
                        pick
                    } else {
                        Intent.createChooser(pick, null).apply {
                            putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camera))
                        }
                    }
                    fileChooserLauncher.launch(chooser)
                    true
                } catch (_: ActivityNotFoundException) {
                    fileChooserCallback = null
                    pendingCameraUri = null
                    resultCallback.onReceiveValue(null)
                    false
                }
            }

            /** 页面背景变化时通过 console 记号通知壳子（不引 JS 桥）。 */
            override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                val text = message.message()
                if (text.startsWith(BG_MARKER)) {
                    parseArgb(text.removePrefix(BG_MARKER))?.let(onBackgroundChange)
                }
                return false
            }
        }
        onStateChange(LoadState.Loading)
    }

    /**
     * 构造「拍照」Intent：照片写到 cacheDir/camera 下，经 FileProvider 授权给相机 App。
     *
     * 不声明 CAMERA 权限：ACTION_IMAGE_CAPTURE 由相机 App 自己拍，本 App 只接收文件，
     * 声明了反而要先做运行时授权。
     */
    private fun cameraIntent(context: Context): Intent? {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "shot-${System.currentTimeMillis()}.jpg")
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return null
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("", uri)
        }
        if (intent.resolveActivity(context.packageManager) == null) return null
        pendingCameraUri = uri
        return intent
    }

    /**
     * 把 CSS 颜色解析成 ARGB。
     *
     * 只认 rgb()/rgba()/#hex；`transparent` 与全透明视为无效——那说明 body 没画底色，
     * 真实底色在更外层，用它只会得到一片透明。
     */
    private fun parseArgb(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val text = raw.trim()
        if (text == "transparent") return null
        Regex("""rgba?\(\s*(\d+)[,\s]+(\d+)[,\s]+(\d+)(?:[,\s/]+([\d.]+))?\s*\)""")
            .find(text)?.let { m ->
                val a = m.groupValues[4].takeIf { it.isNotEmpty() }?.toFloatOrNull() ?: 1f
                if (a == 0f) return null
                val r = m.groupValues[1].toInt()
                val g = m.groupValues[2].toInt()
                val b = m.groupValues[3].toInt()
                return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        if (text.startsWith("#")) {
            val hex = text.removePrefix("#")
            return when (hex.length) {
                6 -> (0xFF000000 or hex.toLong(16)).toInt()
                8 -> hex.toLong(16).toInt()
                else -> null
            }
        }
        return null
    }

    private fun isPanelUrl(uri: Uri): Boolean {
        val host = uri.host ?: return false
        return host == "127.0.0.1" || host == "localhost" || host == "[::1]" || host == "::1"
    }

    /**
     * 加载中只画顶部一条细进度条。
     *
     * 不能自己再加转圈和「正在连接 Dsh…」：dsh 页面自己有加载屏（HARNESS + Loading plugins…），
     * 两个转圈叠在一起会撞。页面自己会报加载状态，壳子只留顶上的细条。
     */
    @Composable
    private fun BoxScope.LoadingBar(progress: Float) {
        AnimatedVisibility(
            visible = progress in 0.01f..0.99f,
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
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

        /** 取页面实际背景色（rgb()/rgba()/#hex 都可能）。 */
        private const val READ_BG_JS = """
            (function(){
              var el = document.body || document.documentElement;
              return getComputedStyle(el).backgroundColor || '';
            })()
        """

        /** 背景色变化时通过 console 记号告诉壳子，省掉轮询。 */
        private const val OBSERVE_BG_JS = """
            (function(){
              if (window.__dshShellBgHooked) return;
              window.__dshShellBgHooked = true;
              var report = function(){
                var el = document.body || document.documentElement;
                console.log('DSH_BG:' + (getComputedStyle(el).backgroundColor || ''));
              };
              report();
              new MutationObserver(report).observe(document.body, { attributes: true, attributeFilter: ['class', 'style', 'data-ds-dark-theme'] });
            })();
        """

        private const val BG_MARKER = "DSH_BG:"
    }
}

/** WebView 的加载状态。 */
private sealed interface LoadState {
    data object Loading : LoadState
    data object Ready : LoadState
    data class Failed(val reason: String) : LoadState
}
