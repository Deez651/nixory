package com.example

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

class MainActivity : ComponentActivity() {

  companion object {
    private const val APP_HOST = "appassets.androidplatform.net"
    private const val APP_ORIGIN = "https://$APP_HOST"
    private const val APP_URL = "$APP_ORIGIN/assets/index.html"
    private const val BRIDGE_NAME = "BaseBridge"
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private lateinit var webView: WebView
  private lateinit var httpClient: NativeHttpClient
  private lateinit var cloudSync: CloudSyncController

  @Volatile
  private var bridgeReplyProxy: JavaScriptReplyProxy? = null

  private var pendingFileCallback: ValueCallback<Array<Uri>>? = null

  private val filePickerLauncher =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val callback = pendingFileCallback ?: return@registerForActivityResult
      pendingFileCallback = null

      if (result.resultCode != Activity.RESULT_OK || result.data == null) {
        callback.onReceiveValue(null)
        return@registerForActivityResult
      }

      val data = result.data!!
      val uris = mutableListOf<Uri>()
      val clip = data.clipData
      if (clip != null) {
        for (i in 0 until clip.itemCount) {
          clip.getItemAt(i).uri?.let { uris.add(it) }
        }
      } else {
        data.data?.let { uris.add(it) }
      }
      callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    val baseBgColor = ContextCompat.getColor(this, R.color.base_bg)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(baseBgColor),
      navigationBarStyle = SystemBarStyle.dark(baseBgColor)
    )
    WindowInsetsControllerCompat(window, window.decorView).apply {
      isAppearanceLightStatusBars = false
      isAppearanceLightNavigationBars = false
    }

    WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)

    val root = FrameLayout(this).apply {
      setBackgroundColor(baseBgColor)
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
      )
    }

    webView = WebView(this).apply {
      setBackgroundColor(baseBgColor)
      layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT
      )
    }

    val sendBridgeEvent: (JSONObject) -> Unit = { event ->
      mainHandler.post {
        try {
          bridgeReplyProxy?.postMessage(event.toString())
        } catch (_: IllegalStateException) {
          // WebView frame detached or navigated away
        }
      }
    }

    httpClient = NativeHttpClient(sendBridgeEvent)
    cloudSync = CloudSyncController(this, lifecycleScope, sendBridgeEvent)

    configureWebView(webView)
    root.addView(webView)
    setContentView(root)
    cloudSync.start()

    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
      val barsAndCutout = insets.getInsets(
        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
      )
      val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
      view.setPadding(
        barsAndCutout.left,
        barsAndCutout.top,
        barsAndCutout.right,
        maxOf(barsAndCutout.bottom, ime.bottom)
      )
      WindowInsetsCompat.CONSUMED
    }

    onBackPressedDispatcher.addCallback(
      this,
      object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
          webView.evaluateJavascript(
            "(typeof window.baseBack==='function')?Boolean(window.baseBack()):false"
          ) { result ->
            if (result?.trim() != "true") {
              moveTaskToBack(true)
            }
          }
        }
      }
    )

    if (savedInstanceState != null) {
      webView.restoreState(savedInstanceState)
    } else {
      webView.loadUrl(APP_URL)
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  @Suppress("DEPRECATION")
  private fun configureWebView(view: WebView) {
    val assetLoader = WebViewAssetLoader.Builder()
      .setDomain(APP_HOST)
      .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
      .build()

    view.settings.apply {
      javaScriptEnabled = true
      domStorageEnabled = true
      databaseEnabled = false
      allowFileAccess = false
      allowContentAccess = true
      allowFileAccessFromFileURLs = false
      allowUniversalAccessFromFileURLs = false
      mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
      setSupportMultipleWindows(true)
      javaScriptCanOpenWindowsAutomatically = false
      mediaPlaybackRequiresUserGesture = true
      cacheMode = WebSettings.LOAD_DEFAULT
      useWideViewPort = true
      loadWithOverviewMode = true
      setSupportZoom(false)
      builtInZoomControls = false
      displayZoomControls = false
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        safeBrowsingEnabled = true
      }
    }

    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
      WebViewCompat.addWebMessageListener(
        view,
        BRIDGE_NAME,
        setOf(APP_ORIGIN)
      ) { _, message, sourceOrigin, isMainFrame, replyProxy ->
        if (!isMainFrame || sourceOrigin.toString() != APP_ORIGIN) return@addWebMessageListener
        bridgeReplyProxy = replyProxy
        val raw = message.data ?: return@addWebMessageListener
        handleBridgeMessage(raw)
      }
    }

    if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
      val bridgeScript = assets.open("native-bridge.js").bufferedReader(Charsets.UTF_8).use {
        it.readText()
      }
      WebViewCompat.addDocumentStartJavaScript(view, bridgeScript, setOf(APP_ORIGIN))
    }

    view.webViewClient = object : WebViewClient() {
      override fun shouldInterceptRequest(
        webView: WebView,
        request: WebResourceRequest
      ): WebResourceResponse? {
        return assetLoader.shouldInterceptRequest(request.url)
      }

      override fun shouldOverrideUrlLoading(
        webView: WebView,
        request: WebResourceRequest
      ): Boolean {
        val url = request.url
        if (url.scheme == "https" && url.host == APP_HOST) {
          return false
        }
        if (url.scheme == "https" || url.scheme == "http") {
          NativeFileHandler.openExternalUrl(this@MainActivity, url.toString())
        }
        return true
      }
    }

    view.webChromeClient = object : WebChromeClient() {
      override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams
      ): Boolean {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = filePathCallback

        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
          addCategory(Intent.CATEGORY_OPENABLE)
          type = "*/*"
          putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        return try {
          filePickerLauncher.launch(
            Intent.createChooser(intent, getString(R.string.file_chooser_title))
          )
          true
        } catch (_: Exception) {
          pendingFileCallback?.onReceiveValue(null)
          pendingFileCallback = null
          false
        }
      }

      override fun onCreateWindow(
        webView: WebView,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?
      ): Boolean {
        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
        val tempView = WebView(this@MainActivity)
        tempView.webViewClient = object : WebViewClient() {
          override fun shouldOverrideUrlLoading(
            popup: WebView,
            request: WebResourceRequest
          ): Boolean {
            NativeFileHandler.openExternalUrl(this@MainActivity, request.url.toString())
            popup.post { popup.destroy() }
            return true
          }
        }
        transport.webView = tempView
        resultMsg.sendToTarget()
        return true
      }
    }

    view.setDownloadListener { url, _, _, _, _ ->
      if (url != null && (url.startsWith("https://") || url.startsWith("http://"))) {
        NativeFileHandler.openExternalUrl(this@MainActivity, url)
      }
    }
  }

  private fun handleBridgeMessage(raw: String) {
    val json = try {
      JSONObject(raw)
    } catch (_: Exception) {
      return
    }
    when (json.optString("type")) {
      "http_start" -> httpClient.startRequest(json)
      "http_abort" -> httpClient.abortRequest(json.optString("id"))
      "download_text" -> {
        val filename = json.optString("filename", "file.txt")
        val mimeType = json.optString("mimeType", "text/plain")
        val content = json.optString("content", "")
        mainHandler.post {
          val res = NativeFileHandler.saveOrShareTextFile(this, filename, mimeType, content)
          postDownloadResult(res)
        }
      }
      "download" -> {
        val filename = json.optString("filename", "file.txt")
        val mimeType = json.optString("mimeType", "application/octet-stream")
        val base64 = json.optString("base64", "")
        if (base64.isNotEmpty()) {
          mainHandler.post {
            val res = NativeFileHandler.saveOrShareBase64File(this, filename, mimeType, base64)
            postDownloadResult(res)
          }
        } else {
          postDownloadResult(NativeFileHandler.FileActionResult(false, getString(R.string.download_error)))
        }
      }
      "auth_status" -> cloudSync.emitAuthState(replayChats = true)
      "auth_sign_in" -> mainHandler.post { cloudSync.signInInteractive() }
      "auth_sign_out" -> mainHandler.post { cloudSync.signOut() }
      "cloud_upsert_chat" -> {
        json.optJSONObject("chat")?.let { cloudSync.upsertChat(it) }
      }
      "cloud_delete_chat" -> {
        val chatId = json.optString("chatId", "")
        if (chatId.isNotEmpty()) cloudSync.deleteChat(chatId)
      }
      "cloud_clear_chats" -> cloudSync.clearAllChats()
    }
  }

  private fun postDownloadResult(res: NativeFileHandler.FileActionResult) {
    mainHandler.post {
      try {
        bridgeReplyProxy?.postMessage(
          JSONObject().apply {
            put("type", "download_result")
            put("ok", res.ok)
            put("message", res.message)
          }.toString()
        )
      } catch (_: IllegalStateException) {
        // WebView detached
      }
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    webView.saveState(outState)
  }

  override fun onDestroy() {
    pendingFileCallback?.onReceiveValue(null)
    pendingFileCallback = null
    httpClient.cancelAll()
    cloudSync.stop()
    webView.stopLoading()
    webView.destroy()
    super.onDestroy()
  }
}
