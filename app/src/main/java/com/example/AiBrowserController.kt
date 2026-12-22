package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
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
import java.io.ByteArrayOutputStream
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
    private const val DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val PAGE_LOAD_TIMEOUT_MS = 18_000L
    private const val CLICK_NAV_GRACE_MS = 500L
    private const val DEFAULT_WAIT_MS = 1_100L
    private const val MAX_WAIT_MS = 6_000L
    private const val DEFAULT_READ_LIMIT = 15_000
    private const val MAX_READ_LIMIT = 40_000
    private const val TEXT_PREVIEW_MAX_BYTES = 4 * 1024 * 1024
    private const val TEXT_PREVIEW_CHARS = 8_000
    private const val SCREENSHOT_MAX_WIDTH = 1024
    private const val SCREENSHOT_QUALITY = 74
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
  private val modeBtn: TextView
  private val progressBar: ProgressBar
  private val humanBanner: LinearLayout
  private val humanReasonView: TextView
  private val commentRow: LinearLayout
  private val commentInput: EditText
  private val browserView: WebView
  private val defaultMobileUa: String

  @Volatile
  private var desktopMode: Boolean = true

  @Volatile
  private var overlayVisible: Boolean = false

  @Volatile
  private var pageLoadSignal: CompletableDeferred<Boolean>? = null

  @Volatile
  private var humanSignal: CompletableDeferred<Boolean>? = null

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
    val chipBg = Color.parseColor("#1B1B19")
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
      setPadding(dp(10), dp(6), dp(10), dp(6))
      background = GradientDrawable().apply {
        setColor(barBg)
        setStroke(dp(1), lineColor)
      }
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
    }

    val dotView = View(context).apply {
      layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) }
      background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(accColor)
      }
    }

    val textCol = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = dp(6)
      }
    }

    titleView = TextView(context).apply {
      text = "Браузер ИИ · ПК"
      setTextColor(fgColor)
      textSize = 12.5f
      typeface = Typeface.MONOSPACE
      maxLines = 1
      ellipsize = TextUtils.TruncateAt.END
    }

    urlView = TextView(context).apply {
      text = "ожидает команду"
      setTextColor(muteColor)
      textSize = 10.5f
      typeface = Typeface.MONOSPACE
      maxLines = 1
      ellipsize = TextUtils.TruncateAt.MIDDLE
    }

    textCol.addView(titleView)
    textCol.addView(urlView)

    fun makeBarBtn(label: String, desc: String = label, accent: Boolean = false, onClick: () -> Unit): TextView {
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
          setColor(if (accent) accColor else chipBg)
          if (!accent) setStroke(dp(1), lineColor)
        }
        layoutParams = LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT,
          dp(48)
        ).apply { marginStart = dp(4) }
        contentDescription = desc
        setOnClickListener { onClick() }
      }
    }

    modeBtn = makeBarBtn("ПК", "Переключить режим ПК/Мобильный") {
      applyDesktopMode(!desktopMode, reload = true)
    }
    val backBtn = makeBarBtn("←", "Назад") {
      if (browserView.canGoBack()) browserView.goBack()
    }
    val reloadBtn = makeBarBtn("↻", "Обновить") {
      browserView.reload()
    }
    val hideBtn = makeBarBtn("Скрыть", "Скрыть браузер", accent = true) {
      hide()
    }

    topBar.addView(dotView)
    topBar.addView(textCol)
    topBar.addView(modeBtn)
    topBar.addView(backBtn)
    topBar.addView(reloadBtn)
    topBar.addView(hideBtn)

    progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
      max = 100
      progress = 0
      visibility = View.INVISIBLE
      layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2))
      progressDrawable.setColorFilter(accColor, android.graphics.PorterDuff.Mode.SRC_IN)
    }

    humanBanner = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      visibility = View.GONE
      setPadding(dp(12), dp(8), dp(12), dp(8))
      setBackgroundColor(Color.parseColor("#2A1811"))
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
    }
    humanReasonView = TextView(context).apply {
      text = "Нужна проверка на странице"
      setTextColor(fgColor)
      textSize = 12f
      typeface = Typeface.MONOSPACE
      layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = dp(8)
      }
    }
    val humanDoneBtn = makeBarBtn("Готово", "Продолжить работу ИИ", accent = true) {
      humanBanner.visibility = View.GONE
      humanSignal?.complete(true)
    }
    humanBanner.addView(humanReasonView)
    humanBanner.addView(humanDoneBtn)

    browserView = createSandboxedWebView().apply {
      layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    }
    defaultMobileUa = browserView.settings.userAgentString

    // Live steering comment bar right inside the browser view so user can guide AI without stopping it
    commentRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(dp(10), dp(8), dp(10), dp(8))
      background = GradientDrawable().apply {
        setColor(barBg)
        setStroke(dp(1), lineColor)
      }
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
    }
    commentInput = EditText(context).apply {
      hint = "Комментарий ИИ (не останавливает работу)…"
      setHintTextColor(muteColor)
      setTextColor(fgColor)
      textSize = 12.5f
      typeface = Typeface.MONOSPACE
      isSingleLine = true
      imeOptions = EditorInfo.IME_ACTION_SEND
      setPadding(dp(12), dp(10), dp(12), dp(10))
      background = GradientDrawable().apply {
        cornerRadius = dp(999).toFloat()
        setColor(chipBg)
        setStroke(dp(1), lineColor)
      }
      layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) }
    }
    val sendCommentAction = {
      val txt = commentInput.text?.toString()?.trim().orEmpty()
      if (txt.isNotEmpty()) {
        commentInput.setText("")
        emitEvent(JSONObject().put("type", "user_comment").put("text", txt))
        Toast.makeText(context, "Комментарий передан ИИ", Toast.LENGTH_SHORT).show()
      }
    }
    commentInput.setOnEditorActionListener { _, actionId, _ ->
      if (actionId == EditorInfo.IME_ACTION_SEND) {
        sendCommentAction()
        true
      } else false
    }
    val commentSendBtn = makeBarBtn("→", "Отправить комментарий ИИ", accent = true) {
      sendCommentAction()
    }
    commentRow.addView(commentInput)
    commentRow.addView(commentSendBtn)

    overlay.addView(topBar)
    overlay.addView(progressBar)
    overlay.addView(humanBanner)
    overlay.addView(browserView)
    overlay.addView(commentRow)

    applyDesktopMode(true, reload = false)

    // Keep behind opaque main chat WebView so viewport/layout/JS/scroll stay active
    root.addView(overlay, 0)
  }

  private fun applyDesktopMode(enabled: Boolean, reload: Boolean) {
    desktopMode = enabled
    modeBtn.text = if (enabled) "ПК" else "Моб"
    titleView.text = if (enabled) "Браузер ИИ · ПК" else "Браузер ИИ · Моб"
    browserView.settings.apply {
      userAgentString = if (enabled) DESKTOP_UA else defaultMobileUa.replace("; wv)", ")").replace("Version/4.0 ", "")
      useWideViewPort = true
      loadWithOverviewMode = enabled
      textZoom = if (enabled) 92 else 100
    }
    if (reload && lastPageUrl.isNotBlank()) {
      browserView.reload()
    }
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
      }

      CookieManager.getInstance().setAcceptCookie(true)
      CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

      webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
          return !isAllowedExternalUrl(request.url)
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
          val t = view?.title?.takeIf { it.isNotBlank() } ?: if (desktopMode) "Браузер ИИ · ПК" else "Браузер ИИ"
          titleView.text = t
          progressBar.visibility = View.INVISIBLE
          if (desktopMode) {
            view?.evaluateJavascript(DESKTOP_VIEWPORT_JS, null)
          }
          view?.evaluateJavascript(CURSOR_INIT_JS, null)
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
        .put("desktop", desktopMode)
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
          "click_xy" -> doClickXy(params)
          "move" -> doMove(params)
          "type" -> doType(params)
          "back" -> doBack()
          "screenshot" -> doScreenshot()
          "request_human" -> doRequestHuman(params)
          "toggle_desktop" -> doToggleDesktop(params)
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
        browserView.evaluateJavascript(script) { raw -> def.complete(raw ?: "null") }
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
    withTimeoutOrNull(timeoutMs) { signal.await() }
  }

  private suspend fun doToggleDesktop(params: JSONObject): JSONObject {
    val enable = params.optBoolean("enabled", !desktopMode)
    val done = CompletableDeferred<Boolean>()
    mainHandler.post {
      applyDesktopMode(enable, reload = true)
      done.complete(true)
    }
    done.await()
    delay(900L)
    return snapshotViewport().put("desktop", desktopMode)
  }

  private suspend fun doOpen(params: JSONObject): JSONObject {
    val url = params.optString("url", "").trim()
    if (!isResolvedUrlSafe(url)) {
      throw IllegalArgumentException("Эту ссылку нельзя открыть в браузере")
    }
    val waitMs = params.optLong("wait_ms", DEFAULT_WAIT_MS).coerceIn(150L, MAX_WAIT_MS)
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
    evalJs(CURSOR_INIT_JS)
    return attachLastDownload(snapshotViewport()).put("desktop", desktopMode)
  }

  private suspend fun doMove(params: JSONObject): JSONObject {
    val x = params.optDouble("x", 0.0).toInt().coerceAtLeast(0)
    val y = params.optDouble("y", 0.0).toInt().coerceAtLeast(0)
    val label = params.optString("label", "")
    val res = evalJsonObject(buildCursorMoveJs(x, y, label, false))
    delay(220L)
    return snapshotViewport().put("cursor_x", res.optInt("x", x)).put("cursor_y", res.optInt("y", y))
  }

  private suspend fun doClickXy(params: JSONObject): JSONObject {
    val x = params.optDouble("x", 0.0).toInt().coerceAtLeast(0)
    val y = params.optDouble("y", 0.0).toInt().coerceAtLeast(0)
    val beforeUrl = lastPageUrl
    val navSignal = CompletableDeferred<Boolean>()
    pageLoadSignal = navSignal

    val clickRes = evalJsonObject(buildClickXyJs(x, y))
    if (!clickRes.optBoolean("ok", false)) {
      throw IllegalArgumentException(clickRes.optString("error", "Точка клика недоступна"))
    }
    delay(CLICK_NAV_GRACE_MS)
    val navigated = navSignal.isCompleted || lastPageUrl != beforeUrl || (progressBar.progress in 1..99)
    if (navigated && !navSignal.isCompleted) {
      waitForPageLoad(navSignal, 15_000L)
      delay(800L)
    } else {
      delay(400L)
    }
    val snap = snapshotViewport()
    snap.put("clicked", clickRes.optString("label", ""))
    snap.put("cursor_x", x).put("cursor_y", y)
    snap.put("navigated", snap.optString("url", "") != beforeUrl)
    return attachLastDownload(snap)
  }

  private suspend fun doScroll(params: JSONObject): JSONObject {
    val toTop = params.optBoolean("to_top", false)
    val toBottom = params.optBoolean("to_bottom", false)
    val direction = params.optString("direction", "down").lowercase()
    val amount = params.optInt("amount", 0)
    val waitMs = params.optLong("wait_ms", 650L).coerceIn(150L, 4_000L)

    val before = evalJsonObject(
      "(function(){return JSON.stringify({y:Math.round(window.scrollY||0),w:Math.round(window.innerWidth||800),h:Math.round(window.innerHeight||600)});})()"
    )
    val beforeY = before.optInt("y", 0)
    val label = if (toTop) "вверх" else if (toBottom) "вниз" else if (direction == "up") "↑ скролл" else "↓ скролл"
    evalJs(buildCursorMoveJs(before.optInt("w", 800) / 2, before.optInt("h", 600) / 2, label, false))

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
      return attachLastDownload(evalJsonObject(INTERACTIVE_JS))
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

    return attachLastDownload(
      JSONObject()
        .put("url", fullObj.optString("url", lastPageUrl))
        .put("title", fullObj.optString("title", ""))
        .put("total_length", total)
        .put("offset", start)
        .put("returned_length", slice.length)
        .put("has_more", hasMore)
        .put("next_offset", if (hasMore) end else JSONObject.NULL)
        .put("content", slice)
    )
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

    val argObj = JSONObject().put("ref", ref).put("text", text).put("selector", selector)
    val clickRes = evalJsonObject(buildClickJs(argObj.toString()))
    if (!clickRes.optBoolean("ok", false)) {
      throw IllegalArgumentException(clickRes.optString("error", "Элемент не найден"))
    }

    delay(CLICK_NAV_GRACE_MS)
    val navigated = navSignal.isCompleted || lastPageUrl != beforeUrl || (progressBar.progress in 1..99)
    if (navigated && !navSignal.isCompleted) {
      waitForPageLoad(navSignal, 15_000L)
      delay(800L)
    } else {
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

    return attachLastDownload(snapshotViewport()).put("typed", true).put("submitted", submit)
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
    return attachLastDownload(snapshotViewport()).put("went_back", wentBack)
  }

  private suspend fun doScreenshot(): JSONObject {
    val def = CompletableDeferred<JSONObject>()
    mainHandler.post {
      if (destroyed) {
        def.complete(JSONObject().put("ok", false).put("error", "Браузер закрыт"))
        return@post
      }
      try {
        val w = browserView.width.coerceAtLeast(320)
        val h = browserView.height.coerceAtLeast(400)
        val scale = if (w > SCREENSHOT_MAX_WIDTH) SCREENSHOT_MAX_WIDTH.toFloat() / w else 1f
        val bmpW = (w * scale).toInt().coerceAtLeast(1)
        val bmpH = (h * scale).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        canvas.scale(scale, scale)
        browserView.draw(canvas)
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_QUALITY, bos)
        bmp.recycle()
        val b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        def.complete(
          JSONObject()
            .put("ok", true)
            .put("url", lastPageUrl)
            .put("title", browserView.title ?: "")
            .put("width", bmpW)
            .put("height", bmpH)
            .put("image_data_url", "data:image/jpeg;base64,$b64")
        )
      } catch (e: Exception) {
        def.complete(JSONObject().put("ok", false).put("error", e.message ?: "Не удалось сделать снимок"))
      }
    }
    val snap = def.await()
    if (!snap.optBoolean("ok", false)) {
      throw IllegalStateException(snap.optString("error", "Ошибка снимка экрана"))
    }
    return snap
  }

  private suspend fun doRequestHuman(params: JSONObject): JSONObject {
    val reason = params.optString("reason", "Пройдите проверку или войдите на сайте и нажмите «Готово».")
    val waitSignal = CompletableDeferred<Boolean>()
    humanSignal = waitSignal
    mainHandler.post {
      if (!destroyed) {
        humanReasonView.text = reason
        humanBanner.visibility = View.VISIBLE
        show()
      }
    }
    val finished = withTimeoutOrNull(180_000L) { waitSignal.await() } ?: false
    mainHandler.post {
      if (!destroyed) humanBanner.visibility = View.GONE
    }
    humanSignal = null
    delay(400L)
    return snapshotViewport()
      .put("human_completed", finished)
      .put("note", if (finished) "Пользователь подтвердил завершение проверки" else "Таймаут ожидания пользователя")
  }

  private suspend fun doDownload(params: JSONObject): JSONObject {
    val url = params.optString("url", "").trim().ifEmpty { lastPageUrl }
    if (url.isBlank()) throw IllegalArgumentException("Нет URL для скачивания")
    val customName = params.optString("filename", "").trim().ifEmpty { null }
    val ua = CompletableDeferred<String>()
    mainHandler.post {
      ua.complete(if (!destroyed) browserView.settings.userAgentString else DESKTOP_UA)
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
      return@withContext JSONObject().put("ok", false).put("message", "Недопустимая ссылка для скачивания")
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
          return@withContext JSONObject().put("ok", false).put("message", "Файл больше 40 МБ")
        }
        val disp = resp.header("Content-Disposition")
        val respMime = resp.header("Content-Type")?.substringBefore(';')?.trim()
        val charsetName = resp.header("Content-Type")
          ?.let { Regex("charset\\s*=\\s*([^;\\s]+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
          ?.trim('"', '\'')
        val finalMime = respMime?.takeIf { it.isNotBlank() } ?: requestedMime
        val guessedName = requestedName ?: URLUtil.guessFileName(url, disp, finalMime) ?: "download.bin"
        val cleanName = NativeFileHandler.sanitizeFilename(guessedName)
        val body = resp.body ?: return@withContext JSONObject().put("ok", false).put("message", "Пустой ответ сервера")

        var totalBytes = 0L
        body.byteStream().use { input ->
          FileOutputStream(tempFile).use { output ->
            val buf = ByteArray(16 * 1024)
            while (true) {
              val n = input.read(buf)
              if (n == -1) break
              totalBytes += n
              if (totalBytes > MAX_DOWNLOAD_BYTES) throw IllegalStateException("Файл больше 40 МБ")
              output.write(buf, 0, n)
            }
            output.flush()
          }
        }

        val (saveRes, savedName) = NativeFileHandler.trySaveFileToDownloads(context, cleanName, finalMime, tempFile)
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
            .put("ok", true).put("url", url).put("filename", cleanName).put("saved_as", savedName)
            .put("size_bytes", totalBytes).put("mime_type", NativeFileHandler.resolveMimeType(cleanName, finalMime))
            .put("total_text_length", textLength).put("content_preview", preview).put("message", saveRes.message)
        } else if (saveRes.needsPicker) {
          mainHandler.post { onNeedsSaveFile(cleanName, NativeFileHandler.resolveMimeType(cleanName, finalMime), tempFile) }
          return@withContext JSONObject()
            .put("ok", true).put("pending_picker", true).put("url", url).put("filename", cleanName)
            .put("size_bytes", totalBytes).put("mime_type", NativeFileHandler.resolveMimeType(cleanName, finalMime))
            .put("total_text_length", textLength).put("content_preview", preview)
            .put("message", "Выберите место для сохранения: $cleanName")
        } else {
          tempFile.delete()
          return@withContext JSONObject().put("ok", false).put("message", saveRes.message.ifBlank { context.getString(R.string.download_error) })
        }
      }
    } catch (e: Exception) {
      tempFile.delete()
      return@withContext JSONObject().put("ok", false).put("message", e.message ?: context.getString(R.string.download_error))
    }
  }

  private fun isTextMimeOrName(mime: String?, filename: String): Boolean {
    val m = (mime ?: "").lowercase()
    if (m.startsWith("text/") || m.contains("json") || m.contains("xml") || m.contains("javascript") || m.contains("csv")) return true
    val ext = filename.substringAfterLast('.', "").lowercase()
    return ext in setOf("txt", "md", "html", "htm", "csv", "tsv", "json", "xml", "js", "ts", "css", "py", "svg", "yml", "yaml", "sql", "log", "ics", "vcf", "srt", "vtt")
  }

  private suspend fun snapshotViewport(): JSONObject = evalJsonObject(SNAPSHOT_JS)

  fun destroy() {
    destroyed = true
    pageLoadSignal?.cancel()
    humanSignal?.cancel()
    browserView.stopLoading()
    root.removeView(overlay)
    browserView.destroy()
    httpClient.dispatcher.executorService.shutdown()
  }

  private val DESKTOP_VIEWPORT_JS = """
    (function(){
      var m = document.querySelector('meta[name="viewport"]');
      if (m) m.setAttribute('content', 'width=1280, initial-scale=0.35, user-scalable=yes');
      else {
        m = document.createElement('meta');
        m.name = 'viewport';
        m.content = 'width=1280, initial-scale=0.35, user-scalable=yes';
        if (document.head) document.head.appendChild(m);
      }
    })();
  """.trimIndent()

  private val CURSOR_INIT_JS = """
    (function(){
      if (document.getElementById('__ai_cursor')) return 'exists';
      if (!document.body) return 'no-body';
      var wrap = document.createElement('div');
      wrap.id = '__ai_cursor';
      wrap.style.cssText = 'position:fixed;left:40px;top:40px;width:24px;height:24px;z-index:2147483647;pointer-events:none;transition:left 0.22s ease,top 0.22s ease;transform:translate(-2px,-2px);filter:drop-shadow(0 2px 5px rgba(0,0,0,0.45));';
      wrap.innerHTML = '<svg width="24" height="24" viewBox="0 0 24 24"><path d="M3 2l7.5 18 2.6-7.2L20 10.2 3 2z" fill="#FF6B35" stroke="#FFFFFF" stroke-width="1.6" stroke-linejoin="round"/></svg><span id="__ai_cursor_lbl" style="position:absolute;left:22px;top:16px;background:#131312;color:#FF6B35;border:1px solid #FF6B35;border-radius:999px;padding:2px 8px;font:600 11px/1.3 monospace;white-space:nowrap;opacity:0;transition:opacity 0.18s;"></span>';
      document.body.appendChild(wrap);
      window.__aiMoveCursor = function(x, y, label, ripple) {
        var c = document.getElementById('__ai_cursor');
        if (!c) return;
        c.style.left = Math.round(x) + 'px';
        c.style.top = Math.round(y) + 'px';
        var l = document.getElementById('__ai_cursor_lbl');
        if (l) {
          if (label) { l.textContent = label; l.style.opacity = '1'; clearTimeout(window.__aiLblT); window.__aiLblT = setTimeout(function(){ l.style.opacity = '0'; }, 1400); }
          else l.style.opacity = '0';
        }
        if (ripple) {
          var r = document.createElement('div');
          r.style.cssText = 'position:fixed;left:' + Math.round(x - 14) + 'px;top:' + Math.round(y - 14) + 'px;width:28px;height:28px;border-radius:50%;border:2px solid #FF6B35;background:rgba(255,107,53,0.22);z-index:2147483646;pointer-events:none;transition:transform 0.35s ease,opacity 0.35s ease;';
          document.body.appendChild(r);
          requestAnimationFrame(function(){ r.style.transform = 'scale(2.1)'; r.style.opacity = '0'; });
          setTimeout(function(){ r.remove(); }, 400);
        }
      };
      return 'ok';
    })();
  """.trimIndent()

  private fun buildCursorMoveJs(x: Int, y: Int, label: String, ripple: Boolean): String {
    val safeLbl = JSONObject.quote(label)
    return "$CURSOR_INIT_JS; if(window.__aiMoveCursor) window.__aiMoveCursor($x, $y, $safeLbl, $ripple); JSON.stringify({x:$x,y:$y});"
  }

  private fun buildClickXyJs(x: Int, y: Int): String = """
    (function(){
      $CURSOR_INIT_JS;
      var el = document.elementFromPoint($x, $y);
      if (!el) return JSON.stringify({ok:false, error:'В этой точке нет элемента'});
      if (window.__aiMoveCursor) window.__aiMoveCursor($x, $y, 'клик', true);
      var opts = {bubbles:true, cancelable:true, view:window, clientX:$x, clientY:$y};
      try { el.dispatchEvent(new PointerEvent('pointerdown', opts)); } catch(e){}
      el.dispatchEvent(new MouseEvent('mousedown', opts));
      try { el.dispatchEvent(new PointerEvent('pointerup', opts)); } catch(e){}
      el.dispatchEvent(new MouseEvent('mouseup', opts));
      el.click();
      var lbl = (el.innerText || el.value || el.getAttribute('aria-label') || el.tagName || '').replace(/\s+/g,' ').trim().slice(0,80);
      return JSON.stringify({ok:true, label:lbl});
    })();
  """.trimIndent()

  private val SNAPSHOT_JS = """
    (function(){
      var doc = document;
      var body = doc.body || doc.documentElement;
      var vw = Math.round(window.innerWidth || 0);
      var vh = Math.round(window.innerHeight || 0);
      var sy = Math.round(window.scrollY || window.pageYOffset || 0);
      var sh = Math.round(Math.max(doc.documentElement.scrollHeight || 0, body ? body.scrollHeight : 0));
      var atBottom = (sy + vh) >= (sh - 24);
      var visible = [];
      var walker = doc.createTreeWalker(body, NodeFilter.SHOW_TEXT, null);
      var node, total = 0;
      while ((node = walker.nextNode()) && total < 5500) {
        var p = node.parentElement;
        if (!p || p.id === '__ai_cursor_lbl' || p.closest('#__ai_cursor')) continue;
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
        viewport_width: vw,
        viewport_height: vh,
        scroll_y: sy,
        scroll_height: sh,
        at_bottom: atBottom,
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
        if (n.nodeType === 1 && n.id === '__ai_cursor') return;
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
        var obj = { ref: ref, tag: tag, text: label, x: Math.round(r.left + r.width/2), y: Math.round(r.top + r.height/2), in_view: (r.bottom >= 0 && r.top <= vh) };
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
      $CURSOR_INIT_JS;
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
      var r = el.getBoundingClientRect();
      var cx = Math.round(r.left + r.width / 2);
      var cy = Math.round(r.top + r.height / 2);
      if (window.__aiMoveCursor) window.__aiMoveCursor(cx, cy, 'клик', true);
      var opts = {bubbles:true, cancelable:true, view:window, clientX:cx, clientY:cy};
      try { el.dispatchEvent(new PointerEvent('pointerdown', opts)); } catch(e){}
      el.dispatchEvent(new MouseEvent('mousedown', opts));
      try { el.dispatchEvent(new PointerEvent('pointerup', opts)); } catch(e){}
      el.dispatchEvent(new MouseEvent('mouseup', opts));
      var label = (el.innerText || el.value || el.getAttribute('aria-label') || el.tagName).replace(/\s+/g, ' ').trim().slice(0, 80);
      el.click();
      return JSON.stringify({ ok: true, label: label, x: cx, y: cy });
    })();
  """.trimIndent()

  private fun buildTypeJs(argJson: String): String = """
    (function(){
      $CURSOR_INIT_JS;
      var a = $argJson;
      var el = null;
      if (a.ref > 0) el = document.querySelector('[data-ai-ref="' + a.ref + '"]');
      if (!el && a.selector) { try { el = document.querySelector(a.selector); } catch (e) {} }
      if (!el) el = document.querySelector('input[type="search"], input[type="text"], input:not([type]), textarea');
      if (!el) return JSON.stringify({ ok: false, error: 'Поле ввода не найдено' });
      el.scrollIntoView({ block: 'center', behavior: 'instant' });
      var r = el.getBoundingClientRect();
      if (window.__aiMoveCursor) window.__aiMoveCursor(r.left + r.width/2, r.top + r.height/2, 'ввод', true);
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
