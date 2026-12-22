package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.LifecycleCoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

class AiBrowserController(
  private val context: Context,
  private val root: FrameLayout,
  private val mainView: View,
  private val scope: LifecycleCoroutineScope,
  private val emitEvent: (JSONObject) -> Unit,
  private val onNeedsSaveFile: (filename: String, mimeType: String, tempFile: File) -> Unit
) {
  companion object {
    const val MAX_DOWNLOAD_BYTES = 40L * 1024L * 1024L
    private const val PAGE_LOAD_TIMEOUT_MS = 18_000L
    private const val CLICK_NAV_GRACE_MS = 450L
    private const val DEFAULT_WAIT_MS = 1_000L
    private const val MAX_WAIT_MS = 6_000L
    private const val DEFAULT_READ_LIMIT = 15_000
    private const val MAX_READ_LIMIT = 40_000
    private const val TEXT_PREVIEW_MAX_BYTES = 4 * 1024 * 1024
    private const val TEXT_PREVIEW_CHARS = 8_000
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private val httpClient = OkHttpClient.Builder()
    .connectTimeout(25, TimeUnit.SECONDS)
    .readTimeout(90, TimeUnit.SECONDS)
    .followRedirects(true)
    .followSslRedirects(true)
    .build()

  private val overlay: LinearLayout
  private val titleView: TextView
  private val urlView: TextView
  private val dotView: View
  private val progressBar: ProgressBar
  private val browserView: WebView

  @Volatile
  private var overlayVisible: Boolean = false

  @Volatile
  private var pageLoadSignal: CompletableDeferred<Boolean>? = null

  @Volatile
  private var lastPageUrl: String = ""

  @Volatile
  private var lastDownloadInfo: JSONObject? = null

  @Volatile
  private var destroyed: Boolean = false

  private fun dp(v: Int): Int = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_DIP,
    v.toFloat(),
    context.resources.displayMetrics
  ).toInt()

  init {
    val bgDark = Color.parseColor("#0B0B0A")
    val barBg = Color.parseColor("#131312")
    val lineColor = Color.parseColor("#2A2A27")
    val accColor = Color.parseColor("#FF6B35")
    val fgColor = Color.parseColor("#EDEDEA")
    val muteColor = Color.parseColor("#8A8A84")

    overlay = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setBackgroundColor(bgDark)
      layoutParams = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
      )
      isClickable = false
      isFocusable = false
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    val topBar = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(dp(12), dp(8), dp(12), dp(8))
      background = GradientDrawable().apply {
        setColor(barBg)
        setStroke(dp(1), lineColor)
      }
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
    }

    dotView = View(context).apply {
      layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
        marginEnd = dp(8)
      }
      background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(accColor)
      }
    }

    val textCol = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = dp(8)
      }
    }

    titleView = TextView(context).apply {
      text = "Браузер ИИ"
      setTextColor(fgColor)
      textSize = 13f
      typeface = Typeface.MONOSPACE
      maxLines = 1
      ellipsize = TextUtils.TruncateAt.END
    }

    urlView = TextView(context).apply {
      text = "ожидает команду"
      setTextColor(muteColor)
      textSize = 11f
      typeface = Typeface.MONOSPACE
      maxLines = 1
      ellipsize = TextUtils.TruncateAt.MIDDLE
    }

    textCol.addView(titleView)
    textCol.addView(urlView)

    fun makeBarBtn(label: String, accent: Boolean = false, onClick: () -> Unit): TextView {
      return TextView(context).apply {
        text = label
        setTextColor(if (accent) bgDark else fgColor)
        textSize = 12f
        typeface = Typeface.MONOSPACE
        gravity = Gravity.CENTER
        minWidth = dp(48)
        minHeight = dp(48)
        setPadding(dp(10), 0, dp(10), 0)
        background = GradientDrawable().apply {
          cornerRadius = dp(999).toFloat()
          setColor(if (accent) accColor else Color.parseColor("#1B1B19"))
          if (!accent) setStroke(dp(1), lineColor)
        }
        layoutParams = LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT,
          dp(48)
        ).apply {
          marginStart = dp(6)
        }
        contentDescription = label
        setOnClickListener { onClick() }
      }
    }

    val backBtn = makeBarBtn("←") {
      if (browserView.canGoBack()) browserView.goBack()
    }.apply {
      contentDescription = "Назад"
    }

    val reloadBtn = makeBarBtn("↻") {
      browserView.reload()
    }.apply {
      contentDescription = "Обновить"
    }

    val hideBtn = makeBarBtn("Скрыть", accent = true) {
      hide()
    }

    topBar.addView(dotView)
    topBar.addView(textCol)
    topBar.addView(backBtn)
    topBar.addView(reloadBtn)
    topBar.addView(hideBtn)

    progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
      max = 100
      progress = 0
      visibility = View.INVISIBLE
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        dp(2)
      )
      progressDrawable.setColorFilter(accColor, android.graphics.PorterDuff.Mode.SRC_IN)
    }

    browserView = createSandboxedWebView().apply {
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        0,
        1f
      )
    }

    overlay.addView(topBar)
    overlay.addView(progressBar)
    overlay.addView(browserView)

    // Keep behind the main opaque chat WebView while hidden so JS layout/viewport/scroll stay real
    root.addView(overlay, 0)
  }

  @SuppressLint("SetJavaScriptEnabled")
  @Suppress("DEPRECATION")
  private fun createSandboxedWebView(): WebView {
    return WebView(context).apply {
      setBackgroundColor(Color.WHITE)
      settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = false
        allowFileAccess = false
        allowContentAccess = false
        allowFileAccessFromFileURLs = false
        allowUniversalAccessFromFileURLs = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        setSupportMultipleWindows(false)
        javaScriptCanOpenWindowsAutomatically = false
        mediaPlaybackRequiresUserGesture = true
        cacheMode = WebSettings.LOAD_DEFAULT
        useWideViewPort = true
        loadWithOverviewMode = true
        builtInZoomControls = true
        displayZoomControls = false
        setSupportZoom(true)
        safeBrowsingEnabled = true
        userAgentString = userAgentString.replace("; wv)", ")").replace("Version/4.0 ", "")
      }

      CookieManager.getInstance().setAcceptCookie(true)
      CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

      webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
          val uri = request.url
          return !isAllowedExternalUrl(uri)
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
          super.onPageStarted(view, url, favicon)
          if (!url.isNullOrBlank()) {
            lastPageUrl = url
            urlView.text = url
          }
          progressBar.visibility = View.VISIBLE
          if (pageLoadSignal == null || pageLoadSignal?.isCompleted == true) {
            pageLoadSignal = CompletableDeferred()
          }
        }

        override fun onPageFinished(view: WebView?, url: String?) {
          super.onPageFinished(view, url)
          if (!url.isNullOrBlank()) {
            lastPageUrl = url
            urlView.text = url
          }
          val t = view?.title?.takeIf { it.isNotBlank() } ?: "Браузер ИИ"
          titleView.text = t
          progressBar.visibility = View.INVISIBLE
          pageLoadSignal?.complete(true)
        }

        override fun onReceivedError(
          view: WebView?,
          request: WebResourceRequest?,
          error: android.webkit.WebResourceError?
        ) {
          super.onReceivedError(view, request, error)
          if (request?.isForMainFrame == true) {
            progressBar.visibility = View.INVISIBLE
            pageLoadSignal?.complete(false)
          }
        }
      }

      webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
          progressBar.progress = newProgress
          progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.INVISIBLE
        }

        override fun onReceivedTitle(view: WebView?, title: String?) {
          if (!title.isNullOrBlank()) titleView.text = title
        }
      }

      setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
        if (url.isNullOrBlank()) return@setDownloadListener
        val guessed = URLUtil.guessFileName(url, contentDisposition, mimeType)
        scope.launch {
          val info = performDownload(url, guessed, mimeType, userAgent, lastPageUrl)
          lastDownloadInfo = info
          val msg = info.optString("message", "")
          if (msg.isNotBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
          }
        }
      }
    }
  }

  fun isVisible(): Boolean = overlayVisible

  fun show() {
    mainHandler.post {
      if (destroyed) return@post
      overlayVisible = true
      overlay.isClickable = true
      overlay.isFocusable = true
      overlay.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
      overlay.bringToFront()
      overlay.requestLayout()
      emitState()
    }
  }

  fun hide() {
    mainHandler.post {
      if (destroyed) return@post
      overlayVisible = false
      overlay.isClickable = false
      overlay.isFocusable = false
      overlay.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
      // Bring main chat WebView back to front without detaching the AI browser WebView
      mainView.bringToFront()
      mainView.requestLayout()
      emitState()
    }
  }

  private fun emitState() {
    emitEvent(
      JSONObject()
        .put("type", "browser_state")
        .put("visible", overlayVisible)
        .put("url", lastPageUrl)
    )
  }

  fun isAllowedExternalUrl(uri: Uri?): Boolean {
    if (uri == null) return false
    val scheme = uri.scheme?.lowercase() ?: return false
    if (scheme != "https" && scheme != "http") return false
    val host = uri.host?.lowercase()?.trim() ?: return false
    if (host.isBlank()) return false
    if (host == NativeFileHandler.APP_HOST || host.endsWith(".${NativeFileHandler.APP_HOST}")) return false
    if (host == "localhost" || host.endsWith(".localhost") || host == "0.0.0.0" || host == "::1") return false
    // Block raw private IPv4 literals
    val ipv4Match = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matchEntire(host)
    if (ipv4Match != null) {
      val a = ipv4Match.groupValues[1].toIntOrNull() ?: return false
      val b = ipv4Match.groupValues[2].toIntOrNull() ?: return false
      if (a == 127 || a == 10 || a == 0) return false
      if (a == 169 && b == 254) return false
      if (a == 192 && b == 168) return false
      if (a == 172 && b in 16..31) return false
    }
    return true
  }

  private suspend fun isResolvedUrlSafe(urlString: String): Boolean = withContext(Dispatchers.IO) {
    val uri = try { Uri.parse(urlString) } catch (_: Exception) { return@withContext false }
    if (!isAllowedExternalUrl(uri)) return@withContext false
    val host = uri.host ?: return@withContext false
    try {
      val addrs = InetAddress.getAllByName(host)
      for (addr in addrs) {
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress) return@withContext false
        if (addr is Inet4Address && addr.isSiteLocalAddress) return@withContext false
      }
      true
    } catch (_: Exception) {
      // Allow DNS errors to fail naturally inside WebView/OkHttp
      true
    }
  }

  fun handleAction(id: String, action: String, params: JSONObject) {
    if (destroyed || id.isBlank()) return
    scope.launch {
      try {
        val result = when (action) {
          "open" -> doOpen(params)
          "scroll" -> doScroll(params)
          "read" -> doRead(params)
          "click" -> doClick(params)
          "type" -> doType(params)
          "back" -> doBack()
          "download" -> doDownload(params)
          else -> throw IllegalArgumentException("Неизвестное действие браузера: $action")
        }
        emitEvent(
          JSONObject()
            .put("type", "browser_result")
            .put("id", id)
            .put("ok", true)
            .put("data", result)
        )
      } catch (e: Exception) {
        emitEvent(
          JSONObject()
            .put("type", "browser_result")
            .put("id", id)
            .put("ok", false)
            .put("error", e.message ?: "Ошибка браузера")
        )
      }
    }
  }

  private suspend fun evalJs(script: String): String {
    val def = CompletableDeferred<String>()
    mainHandler.post {
      if (destroyed) {
        def.complete("null")
        return@post
      }
      try {
        browserView.evaluateJavascript(script) { raw ->
          def.complete(raw ?: "null")
        }
      } catch (_: Exception) {
        def.complete("null")
      }
    }
    return def.await()
  }

  private suspend fun evalJsonObject(script: String): JSONObject {
    val raw = evalJs(script)
    if (raw == "null" || raw.isBlank()) return JSONObject()
    return try {
      val parsed = JSONTokener(raw).nextValue()
      when (parsed) {
        is String -> JSONObject(parsed)
        is JSONObject -> parsed
        else -> JSONObject()
      }
    } catch (_: Exception) {
      JSONObject()
    }
  }

  private fun attachLastDownload(obj: JSONObject): JSONObject {
    val dl = lastDownloadInfo
    if (dl != null) {
      obj.put("last_download", dl)
      lastDownloadInfo = null
    }
    return obj
  }

  private suspend fun waitForPageLoad(signal: CompletableDeferred<Boolean>, timeoutMs: Long = PAGE_LOAD_TIMEOUT_MS) {
    withTimeoutOrNull(timeoutMs) {
      signal.await()
    }
  }

  private suspend fun doOpen(params: JSONObject): JSONObject {
    val url = params.optString("url", "").trim()
    if (!isResolvedUrlSafe(url)) {
      throw IllegalArgumentException("Эту ссылку нельзя открыть в браузере")
    }
    val waitMs = params.optLong("wait_ms", DEFAULT_WAIT_MS).coerceIn(100L, MAX_WAIT_MS)
    val signal = CompletableDeferred<Boolean>()
    pageLoadSignal = signal

    mainHandler.post {
      if (!destroyed) {
        titleView.text = "загрузка…"
        urlView.text = url
        browserView.loadUrl(url)
      }
    }
    waitForPageLoad(signal)
    delay(waitMs)
    return attachLastDownload(snapshotViewport())
  }

  private suspend fun doScroll(params: JSONObject): JSONObject {
    val toTop = params.optBoolean("to_top", false)
    val toBottom = params.optBoolean("to_bottom", false)
    val direction = params.optString("direction", "down").lowercase()
    val amount = params.optInt("amount", 0)
    val waitMs = params.optLong("wait_ms", 650L).coerceIn(150L, 4_000L)

    val before = evalJsonObject(
      "(function(){return JSON.stringify({y:Math.round(window.scrollY||0),h:Math.round(document.documentElement.scrollHeight||0),vh:Math.round(window.innerHeight||0)});})()"
    )
    val beforeY = before.optInt("y", 0)

    val js = when {
      toTop -> "window.scrollTo(0, 0); 'ok';"
      toBottom -> "window.scrollTo(0, Math.max(document.documentElement.scrollHeight, document.body ? document.body.scrollHeight : 0)); 'ok';"
      else -> {
        val deltaExpr = if (amount > 0) amount.toString() else "Math.round((window.innerHeight || 720) * 0.78)"
        val sign = if (direction == "up") "-" else ""
        "window.scrollBy(0, $sign($deltaExpr)); 'ok';"
      }
    }
    evalJs(js)
    delay(waitMs)

    val snap = snapshotViewport()
    snap.put("moved_px", snap.optInt("scroll_y", 0) - beforeY)
    return attachLastDownload(snap)
  }

  private suspend fun doRead(params: JSONObject): JSONObject {
    val mode = params.optString("mode", "text").lowercase()
    if (mode == "interactive") {
      val res = evalJsonObject(INTERACTIVE_JS)
      return attachLastDownload(res)
    }
    val offset = params.optInt("offset", 0).coerceAtLeast(0)
    val limit = params.optInt("limit", DEFAULT_READ_LIMIT).coerceIn(500, MAX_READ_LIMIT)
    val fullObj = evalJsonObject(EXTRACT_TEXT_JS)
    val fullText = fullObj.optString("content", "")
    val total = fullText.length
    val start = offset.coerceAtMost(total)
    val end = (start + limit).coerceAtMost(total)
    val slice = fullText.substring(start, end)
    val hasMore = end < total

    val out = JSONObject()
      .put("url", fullObj.optString("url", lastPageUrl))
      .put("title", fullObj.optString("title", ""))
      .put("total_length", total)
      .put("offset", start)
      .put("returned_length", slice.length)
      .put("has_more", hasMore)
      .put("next_offset", if (hasMore) end else JSONObject.NULL)
      .put("content", slice)
    return attachLastDownload(out)
  }

  private suspend fun doClick(params: JSONObject): JSONObject {
    val ref = if (params.has("ref") && !params.isNull("ref")) params.optInt("ref", -1) else -1
    val text = params.optString("text", "").trim()
    val selector = params.optString("selector", "").trim()
    if (ref < 0 && text.isEmpty() && selector.isEmpty()) {
      throw IllegalArgumentException("Укажите ref, text или selector для клика")
    }

    val beforeUrl = lastPageUrl
    val navSignal = CompletableDeferred<Boolean>()
    pageLoadSignal = navSignal

    val argObj = JSONObject()
      .put("ref", ref)
      .put("text", text)
      .put("selector", selector)
    val clickRes = evalJsonObject(buildClickJs(argObj.toString()))
    if (!clickRes.optBoolean("ok", false)) {
      throw IllegalArgumentException(clickRes.optString("error", "Элемент не найден"))
    }

    // Give a brief window for a navigation to begin; if one started, wait for finish
    delay(CLICK_NAV_GRACE_MS)
    val navigated = navSignal.isCompleted || lastPageUrl != beforeUrl || (progressBar.progress in 1..99)
    if (navigated && !navSignal.isCompleted) {
      waitForPageLoad(navSignal, 15_000L)
      delay(800L)
    } else if (!navigated) {
      delay(400L)
    }

    val snap = snapshotViewport()
    snap.put("clicked", clickRes.optString("label", ""))
    snap.put("navigated", snap.optString("url", "") != beforeUrl)
    return attachLastDownload(snap)
  }

  private suspend fun doType(params: JSONObject): JSONObject {
    val ref = if (params.has("ref") && !params.isNull("ref")) params.optInt("ref", -1) else -1
    val selector = params.optString("selector", "").trim()
    val value = params.optString("text", "")
    val submit = params.optBoolean("submit", false)

    val beforeUrl = lastPageUrl
    val navSignal = CompletableDeferred<Boolean>()
    if (submit) pageLoadSignal = navSignal

    val argObj = JSONObject()
      .put("ref", ref)
      .put("selector", selector)
      .put("text", value)
      .put("submit", submit)
    val typeRes = evalJsonObject(buildTypeJs(argObj.toString()))
    if (!typeRes.optBoolean("ok", false)) {
      throw IllegalArgumentException(typeRes.optString("error", "Поле ввода не найдено"))
    }

    if (submit) {
      delay(CLICK_NAV_GRACE_MS)
      val navigated = navSignal.isCompleted || lastPageUrl != beforeUrl || (progressBar.progress in 1..99)
      if (navigated && !navSignal.isCompleted) {
        waitForPageLoad(navSignal, 15_000L)
      }
      delay(800L)
    } else {
      delay(250L)
    }

    val snap = snapshotViewport()
    snap.put("typed", true)
    snap.put("submitted", submit)
    return attachLastDownload(snap)
  }

  private suspend fun doBack(): JSONObject {
    val canBack = CompletableDeferred<Boolean>()
    val navSignal = CompletableDeferred<Boolean>()
    pageLoadSignal = navSignal
    mainHandler.post {
      if (!destroyed && browserView.canGoBack()) {
        browserView.goBack()
        canBack.complete(true)
      } else {
        canBack.complete(false)
      }
    }
    val wentBack = canBack.await()
    if (wentBack) {
      waitForPageLoad(navSignal, 10_000L)
      delay(500L)
    }
    val snap = snapshotViewport()
    snap.put("went_back", wentBack)
    return attachLastDownload(snap)
  }

  private suspend fun doDownload(params: JSONObject): JSONObject {
    val url = params.optString("url", "").trim().ifEmpty { lastPageUrl }
    if (url.isBlank()) throw IllegalArgumentException("Нет URL для скачивания")
    val customName = params.optString("filename", "").trim().ifEmpty { null }
    val ua = CompletableDeferred<String>()
    mainHandler.post {
      ua.complete(if (!destroyed) browserView.settings.userAgentString else "Mozilla/5.0")
    }
    val info = performDownload(url, customName, null, ua.await(), lastPageUrl)
    val msg = info.optString("message", "")
    if (msg.isNotBlank()) {
      mainHandler.post { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
    }
    return info
  }

  private suspend fun performDownload(
    url: String,
    requestedName: String?,
    requestedMime: String?,
    userAgent: String?,
    referer: String?
  ): JSONObject = withContext(Dispatchers.IO) {
    if (!isResolvedUrlSafe(url)) {
      return@withContext JSONObject()
        .put("ok", false)
        .put("message", "Недопустимая ссылка для скачивания")
    }

    val reqBuilder = Request.Builder().url(url)
    if (!userAgent.isNullOrBlank()) reqBuilder.header("User-Agent", userAgent)
    if (!referer.isNullOrBlank() && isAllowedExternalUrl(Uri.parse(referer))) {
      reqBuilder.header("Referer", referer)
    }
    try {
      CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let {
        reqBuilder.header("Cookie", it)
      }
    } catch (_: Exception) {}

    val tempDir = File(context.cacheDir, "ai_dl").apply { mkdirs() }
    val tempFile = File(tempDir, "dl_${System.currentTimeMillis()}.tmp")

    try {
      httpClient.newCall(reqBuilder.build()).execute().use { resp ->
        if (!resp.isSuccessful) {
          return@withContext JSONObject()
            .put("ok", false)
            .put("status", resp.code)
            .put("message", "Ошибка скачивания: HTTP ${resp.code}")
        }

        val contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
        if (contentLength > MAX_DOWNLOAD_BYTES) {
          return@withContext JSONObject()
            .put("ok", false)
            .put("message", "Файл больше 40 МБ")
        }

        val disp = resp.header("Content-Disposition")
        val respMime = resp.header("Content-Type")?.substringBefore(';')?.trim()
        val charsetName = resp.header("Content-Type")
          ?.let { Regex("charset\\s*=\\s*([^;\\s]+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
          ?.trim('"', '\'')
        val finalMime = respMime?.takeIf { it.isNotBlank() } ?: requestedMime
        val guessedName = requestedName
          ?: URLUtil.guessFileName(url, disp, finalMime)
          ?: "download.bin"
        val cleanName = NativeFileHandler.sanitizeFilename(guessedName)

        val body = resp.body ?: return@withContext JSONObject()
          .put("ok", false)
          .put("message", "Пустой ответ сервера")

        var totalBytes = 0L
        body.byteStream().use { input ->
          FileOutputStream(tempFile).use { output ->
            val buf = ByteArray(16 * 1024)
            while (true) {
              val n = input.read(buf)
              if (n == -1) break
              totalBytes += n
              if (totalBytes > MAX_DOWNLOAD_BYTES) {
                throw IllegalStateException("Файл больше 40 МБ")
              }
              output.write(buf, 0, n)
            }
            output.flush()
          }
        }

        val (saveRes, savedName) = NativeFileHandler.trySaveFileToDownloads(
          context,
          cleanName,
          finalMime,
          tempFile
        )

        val isTextLike = isTextMimeOrName(finalMime, savedName)
        var preview = ""
        var textLength = 0
        if (isTextLike && totalBytes <= TEXT_PREVIEW_MAX_BYTES) {
          try {
            val cs = try {
              if (!charsetName.isNullOrBlank()) Charset.forName(charsetName) else Charsets.UTF_8
            } catch (_: Exception) { Charsets.UTF_8 }
            val txt = tempFile.readText(cs)
            textLength = txt.length
            preview = txt.take(TEXT_PREVIEW_CHARS)
          } catch (_: Exception) {}
        }

        if (saveRes.ok) {
          tempFile.delete()
          return@withContext JSONObject()
            .put("ok", true)
            .put("url", url)
            .put("filename", cleanName)
            .put("saved_as", savedName)
            .put("size_bytes", totalBytes)
            .put("mime_type", NativeFileHandler.resolveMimeType(cleanName, finalMime))
            .put("total_text_length", textLength)
            .put("content_preview", preview)
            .put("message", saveRes.message)
        } else if (saveRes.needsPicker) {
          mainHandler.post {
            onNeedsSaveFile(cleanName, NativeFileHandler.resolveMimeType(cleanName, finalMime), tempFile)
          }
          return@withContext JSONObject()
            .put("ok", true)
            .put("pending_picker", true)
            .put("url", url)
            .put("filename", cleanName)
            .put("size_bytes", totalBytes)
            .put("mime_type", NativeFileHandler.resolveMimeType(cleanName, finalMime))
            .put("total_text_length", textLength)
            .put("content_preview", preview)
            .put("message", "Выберите место для сохранения: $cleanName")
        } else {
          tempFile.delete()
          return@withContext JSONObject()
            .put("ok", false)
            .put("message", saveRes.message.ifBlank { context.getString(R.string.download_error) })
        }
      }
    } catch (e: Exception) {
      tempFile.delete()
      return@withContext JSONObject()
        .put("ok", false)
        .put("message", e.message ?: context.getString(R.string.download_error))
    }
  }

  private fun isTextMimeOrName(mime: String?, filename: String): Boolean {
    val m = (mime ?: "").lowercase()
    if (m.startsWith("text/") || m.contains("json") || m.contains("xml") || m.contains("javascript") || m.contains("csv")) return true
    val ext = filename.substringAfterLast('.', "").lowercase()
    return ext in setOf("txt", "md", "html", "htm", "csv", "json", "xml", "js", "ts", "css", "py", "svg", "yml", "yaml", "sql", "log")
  }

  private suspend fun snapshotViewport(): JSONObject {
    return evalJsonObject(SNAPSHOT_JS)
  }

  fun destroy() {
    destroyed = true
    pageLoadSignal?.cancel()
    browserView.stopLoading()
    root.removeView(overlay)
    browserView.destroy()
    httpClient.dispatcher.executorService.shutdown()
  }

  private val SNAPSHOT_JS = """
    (function(){
      var doc = document;
      var body = doc.body || doc.documentElement;
      var vh = Math.round(window.innerHeight || 0);
      var sy = Math.round(window.scrollY || window.pageYOffset || 0);
      var sh = Math.round(Math.max(doc.documentElement.scrollHeight || 0, body ? body.scrollHeight : 0));
      var atBottom = (sy + vh) >= (sh - 24);
      var refs = 0;
      var inter = doc.querySelectorAll('a[href], button, input, textarea, select, [role="button"], [role="link"]');
      for (var i = 0; i < inter.length; i++) {
        var r = inter[i].getBoundingClientRect();
        if (r.width > 0 && r.height > 0 && r.bottom >= 0 && r.top <= vh) refs++;
      }
      var visible = [];
      var walker = doc.createTreeWalker(body, NodeFilter.SHOW_TEXT, null);
      var node, total = 0;
      while ((node = walker.nextNode()) && total < 5500) {
        var p = node.parentElement;
        if (!p) continue;
        var tg = p.tagName;
        if (tg === 'SCRIPT' || tg === 'STYLE' || tg === 'NOSCRIPT' || tg === 'SVG') continue;
        var txt = (node.nodeValue || '').replace(/\s+/g, ' ').trim();
        if (!txt) continue;
        var range = doc.createRange();
        range.selectNodeContents(node);
        var rect = range.getBoundingClientRect();
        if (rect.width > 0 && rect.height > 0 && rect.bottom >= -20 && rect.top <= vh + 20) {
          visible.push(txt);
          total += txt.length + 1;
        }
      }
      return JSON.stringify({
        url: location.href,
        title: (doc.title || '').trim(),
        viewport_height: vh,
        scroll_y: sy,
        scroll_height: sh,
        at_bottom: atBottom,
        visible_interactive: refs,
        content: visible.join('\n').slice(0, 5500)
      });
    })();
  """.trimIndent()

  private val EXTRACT_TEXT_JS = """
    (function(){
      var doc = document;
      var body = doc.body || doc.documentElement;
      if (!body) return JSON.stringify({url: location.href, title: doc.title || '', content: ''});
      var BLOCK = {P:1,DIV:1,SECTION:1,ARTICLE:1,HEADER:1,FOOTER:1,MAIN:1,ASIDE:1,NAV:1,BLOCKQUOTE:1,H1:1,H2:1,H3:1,H4:1,H5:1,H6:1,UL:1,OL:1,TABLE:1,FIGURE:1,FIGCAPTION:1};
      var SKIP = {SCRIPT:1,STYLE:1,NOSCRIPT:1,SVG:1,CANVAS:1,IFRAME:1,TEMPLATE:1,HEAD:1};
      var parts = [];
      function brk(k) {
        if (!parts.length) return;
        var p = parts[parts.length - 1];
        if (k === 'para') { if (!p.endsWith('\n\n')) parts.push(p.endsWith('\n') ? '\n' : '\n\n'); }
        else { if (!p.endsWith('\n')) parts.push('\n'); }
      }
      function walk(n, inPre) {
        if (!n) return;
        if (n.nodeType === 3) {
          var v = n.nodeValue || '';
          if (!inPre) {
            v = v.replace(/\u00a0/g, ' ').replace(/[ \t\r\n\f\v]+/g, ' ');
            if (!v.trim()) { if (parts.length && !/\s$/.test(parts[parts.length - 1])) parts.push(' '); return; }
          }
          parts.push(v);
          return;
        }
        if (n.nodeType !== 1) return;
        var t = n.tagName.toUpperCase();
        if (SKIP[t]) return;
        if (t === 'BR') { parts.push('\n'); return; }
        if (t === 'HR') { brk('para'); parts.push('---\n\n'); return; }
        if (t === 'PRE') { brk('para'); for (var c=n.firstChild;c;c=c.nextSibling) walk(c,true); brk('para'); return; }
        if (t === 'SPAN') {
          var cl = (n.getAttribute('class') || '').trim().toLowerCase();
          if (cl === 'p' || cl === 'pz' || cl === 'ep') brk('para');
        }
        if (t === 'LI') { brk('line'); parts.push('- '); for (var c=n.firstChild;c;c=c.nextSibling) walk(c,inPre); brk('line'); return; }
        if (t === 'TD' || t === 'TH') { for (var c=n.firstChild;c;c=c.nextSibling) walk(c,inPre); parts.push('\t'); return; }
        if (t === 'TR' || t === 'DT' || t === 'DD') { brk('line'); for (var c=n.firstChild;c;c=c.nextSibling) walk(c,inPre); brk('line'); return; }
        var b = !!BLOCK[t];
        if (b) brk('para');
        for (var c=n.firstChild;c;c=c.nextSibling) walk(c,inPre);
        if (b) brk('para');
      }
      walk(body, false);
      var out = parts.join('').replace(/\r\n?/g,'\n').split('\n').map(function(l){ return l.replace(/[ \t]+$/,'').replace(/^[ \t]{2,}/,''); }).join('\n').replace(/\n{3,}/g,'\n\n').trim();
      return JSON.stringify({url: location.href, title: (doc.title||'').trim(), content: out});
    })();
  """.trimIndent()

  private val INTERACTIVE_JS = """
    (function(){
      var doc = document;
      var vh = window.innerHeight || 0;
      var els = doc.querySelectorAll('a[href], button, input, textarea, select, [role="button"], [role="link"]');
      var items = [];
      var ref = 1;
      for (var i = 0; i < els.length && items.length < 80; i++) {
        var el = els[i];
        var r = el.getBoundingClientRect();
        if (r.width < 4 || r.height < 4) continue;
        var st = getComputedStyle(el);
        if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') continue;
        var tag = el.tagName.toLowerCase();
        var type = (el.getAttribute('type') || '').toLowerCase();
        if (tag === 'input' && type === 'hidden') continue;
        el.setAttribute('data-ai-ref', String(ref));
        var label = (el.innerText || el.getAttribute('aria-label') || el.getAttribute('title') || el.getAttribute('placeholder') || el.value || '').replace(/\s+/g, ' ').trim().slice(0, 100);
        var href = tag === 'a' ? (el.href || '') : '';
        var inView = (r.bottom >= 0 && r.top <= vh);
        var obj = { ref: ref, tag: tag, text: label, in_view: inView };
        if (type) obj.type = type;
        if (href) obj.href = href;
        items.push(obj);
        ref++;
      }
      return JSON.stringify({
        url: location.href,
        title: (doc.title || '').trim(),
        scroll_y: Math.round(window.scrollY || 0),
        scroll_height: Math.round(doc.documentElement.scrollHeight || 0),
        elements: items
      });
    })();
  """.trimIndent()

  private fun buildClickJs(argJson: String): String = """
    (function(){
      var a = $argJson;
      var el = null;
      if (a.ref > 0) el = document.querySelector('[data-ai-ref="' + a.ref + '"]');
      if (!el && a.selector) { try { el = document.querySelector(a.selector); } catch (e) {} }
      if (!el && a.text) {
        var want = a.text.toLowerCase();
        var list = document.querySelectorAll('a, button, [role="button"], [role="link"], input[type="submit"], input[type="button"]');
        var best = null;
        for (var i = 0; i < list.length; i++) {
          var t = (list[i].innerText || list[i].value || list[i].getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
          if (t === want) { el = list[i]; break; }
          if (!best && t.indexOf(want) >= 0) best = list[i];
        }
        if (!el) el = best;
      }
      if (!el) return JSON.stringify({ ok: false, error: 'Элемент не найден' });
      el.scrollIntoView({ block: 'center', behavior: 'instant' });
      var label = (el.innerText || el.value || el.getAttribute('aria-label') || el.tagName).replace(/\s+/g, ' ').trim().slice(0, 80);
      el.click();
      return JSON.stringify({ ok: true, label: label });
    })();
  """.trimIndent()

  private fun buildTypeJs(argJson: String): String = """
    (function(){
      var a = $argJson;
      var el = null;
      if (a.ref > 0) el = document.querySelector('[data-ai-ref="' + a.ref + '"]');
      if (!el && a.selector) { try { el = document.querySelector(a.selector); } catch (e) {} }
      if (!el) el = document.querySelector('input[type="search"], input[type="text"], input:not([type]), textarea');
      if (!el) return JSON.stringify({ ok: false, error: 'Поле ввода не найдено' });
      el.scrollIntoView({ block: 'center', behavior: 'instant' });
      el.focus();
      var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
      var setter = Object.getOwnPropertyDescriptor(proto, 'value');
      if (setter && setter.set) setter.set.call(el, a.text);
      else el.value = a.text;
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
      if (a.submit) {
        var ev = new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true });
        el.dispatchEvent(ev);
        if (el.form) {
          if (typeof el.form.requestSubmit === 'function') { try { el.form.requestSubmit(); } catch (e) { el.form.submit(); } }
          else { el.form.submit(); }
        }
      }
      return JSON.stringify({ ok: true });
    })();
  """.trimIndent()
}
