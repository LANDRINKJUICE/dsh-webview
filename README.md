# Dsh WebView 壳

把 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)（dsh）的网页面板
原样装进一个 Android App。**它只是壳**：不启动、不停止、不修改 dsh，页面本身一行都不动。

## 它怎么工作

```
Eta（启停 dsh）                      这个 App
  └─ dsh web --port 4097   ←—— 连 ——  WebView.loadUrl("http://127.0.0.1:4097/")
     （固定端口，只监听回环）
```

- **启停全在 Eta**：壳子不管理进程。dsh 没在跑时它会显示「连不上」，并提示先去 Eta 启动。
- **登录靠 Eta 传链接**：Eta 从 dsh 启动日志里取官方 `?token=` 链接，通过 `Intent` extra `url`
  交给本壳；第一次打开即种下 30 天 Cookie，之后直接进。壳子不再依赖任何 dsh 插件。
- **页面不改动**：WebView 加载的就是 dsh 自己的前端，UI 与浏览器里完全一致。

## 端口约定

| 程序 | 端口 |
|---|---|
| dsh | 4097 |
| Opencode（另一个面板） | 4096 |

端口由 Eta 固定。换端口时这里和 Eta 的 `DshRuntimeManager.PANEL_PORT` 要一起改。

## 构建

推 `main` 会自动跑 GitHub Actions，产物在 Actions 的 `dsh-webview-apk` artifact 里。

本地构建：

```sh
./gradlew :app:assembleDebug
```

Release 签名用仓库 secrets 里的 keystore（`KEYSTORE_PATH` / `KEYSTORE_PASSWORD` /
`KEY_ALIAS` / `KEY_PASSWORD`）；没有时退回 debug 签名，不阻断构建。

## 已知边界

- **文件选择**：已实现 `onShowFileChooser`，`<input type="file">` 会弹出系统选择器。
- **主题**：dsh 的主题写在 `body[data-ds-dark-theme]` 上，壳子读它来切换系统栏图标颜色与底色，
  避免「深色页面 + 白色状态栏」。
- **图标位置**：右上角那颗「展开右栏」按钮属于 dsh 自己的 header corner 布局，壳子不改页面。

## 几个实现上的取舍

- **明文 HTTP 只对回环放开**：`network_security_config.xml` 里只给 `127.0.0.1` 与
  `localhost` 开了 `cleartextTrafficPermitted`，其余域仍然要求 HTTPS。
- **cookie 持久化**：`onPause` 会调 `CookieManager.flush()`；不落盘的话冷启动会丢登录态。
- **外部链接交给系统浏览器**：面板里的文档、GitHub 等链接不在壳内打开，
  免得变成「没有地址栏、退不回去」的浏览器。
- **失败要说清原因**：连不上时显示实际错误与目标地址，而不是白屏。

## 许可证

本仓库代码为 MIT。dsh 的图标与前端资源版权归 DeepSeek 所有，这里只是引用其官方发布物。
