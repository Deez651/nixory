package com.example

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

class MainActivity : ComponentActivity() {

  companion object {
    private const val APP_HOST = NativeFileHandler.APP_HOST
    private const val APP_ORIGIN = "https://$APP_HOST"
    private const val APP_PATH = "/assets/index.html"
    private const val APP_URL = "$APP_ORIGIN$APP_PATH"
    private const val BRIDGE_NAME = "BaseBridge"
    private const val DIRECT_FILES_NAME = "BaseNativeFiles"
    private const val LOCAL_STORE_NAME = "BaseLocalStore"
    private const val BACKUP_DIR_NAME = "base_backup"
    private const val MAX_DIRECT_TEXT_BYTES = 40 * 1024 * 1024
    private const val MAX_DIRECT_TEXT_CHARS = 40_000_000
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private lateinit var webView: WebView
  private lateinit var httpClient: NativeHttpClient
  private lateinit var cloudSync: CloudSyncController
  private lateinit var aiBrowser: AiBrowserController

  @Volatile
  private var bridgeReplyProxy: JavaScriptReplyProxy? = null

  @Volatile
  private var isAppPageActive: Boolean = false

  private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
  private var pendingSaveFile: NativeFileHandler.PreparedFile? = null
  private var pendingSaveTempFile: File? = null
  private var pendingSaveTempName: String = "download.bin"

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

  private val createDocumentLauncher =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val prepared = pendingSaveFile
      val tempFile = pendingSaveTempFile
      val tempName = pendingSaveTempName
      pendingSaveFile = null
      pendingSaveTempFile = null
      if (prepared == null && tempFile == null) return@registerForActivityResult

      val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
      if (uri == null) {
        tempFile?.delete()
        postDownloadResult(NativeFileHandler.FileActionResult(false, "сохранение отменено"))
        return@registerForActivityResult
      }

      lifecycleScope.launch {
        val saveRes = withContext(Dispatchers.IO) {
          if (prepared != null) {
            NativeFileHandler.writeBytesToUri(this@MainActivity, uri, prepared.filename, prepared.bytes)
          } else {
            val r = NativeFileHandler.copyFileToUri(this@MainActivity, uri, tempName, tempFile!!)
            tempFile.delete()
            r
          }
        }
        Toast.makeText(this@MainActivity, saveRes.message, Toast.LENGTH_SHORT).show()
        postDownloadResult(saveRes)
      }
    }

  private inner class NativeFilesInterface {
    @JavascriptInterface
    fun available(): Boolean = true

    @JavascriptInterface
    fun saveText(filename: String?, content: String?, mimeType: String?): String {
      val safeContent = content ?: ""
      if (safeContent.length > MAX_DIRECT_TEXT_BYTES) {
        val err = NativeFileHandler.FileActionResult(false, "файл больше 40 МБ")
        mainHandler.post {
          Toast.makeText(this@MainActivity, err.message, Toast.LENGTH_SHORT).show()
          postDownloadResult(err)
        }
        return JSONObject().apply {
          put("ok", false)
          put("message", err.message)
        }.toString()
      }
      val prepared = NativeFileHandler.prepareTextFile(
        filename ?: "file.txt",
        mimeType,
        safeContent
      )
      if (prepared.bytes.size > MAX_DIRECT_TEXT_BYTES) {
        val err = NativeFileHandler.FileActionResult(false, "файл больше 40 МБ")
        mainHandler.post {
          Toast.makeText(this@MainActivity, err.message, Toast.LENGTH_SHORT).show()
          postDownloadResult(err)
        }
        return JSONObject().apply {
          put("ok", false)
          put("message", err.message)
        }.toString()
      }
      mainHandler.post {
        val curUrl = webView.url
        if (curUrl == null || curUrl.startsWith(APP_ORIGIN)) {
          isAppPageActive = true
          savePreparedFile(prepared)
        } else {
          val err = NativeFileHandler.FileActionResult(false, getString(R.string.download_error))
          Toast.makeText(this@MainActivity, err.message, Toast.LENGTH_SHORT).show()
          postDownloadResult(err)
        }
      }
      return JSONObject().apply {
        put("ok", true)
        put("pending", true)
        put("message", "сохранение: ${prepared.filename}")
      }.toString()
    }
  }

  private fun backupFile(name: String): File {
    val dir = File(filesDir, BACKUP_DIR_NAME)
    if (!dir.exists()) dir.mkdirs()
    return File(dir, name)
  }

  private fun writeBackupAtomic(name: String, content: String) {
    try {
      val target = backupFile(name)
      val tmp = File(target.parentFile, "$name.tmp")
      tmp.writeText(content, Charsets.UTF_8)
      if (!tmp.renameTo(target)) {
        target.writeText(content, Charsets.UTF_8)
        tmp.delete()
      }
    } catch (_: Exception) {
      // Ignore best-effort backup failure
    }
  }

  private inner class LocalBackupStoreInterface {
    @JavascriptInterface
    fun saveChats(json: String?) {
      val data = json ?: return
      if (data.length > MAX_DIRECT_TEXT_CHARS) return
      lifecycleScope.launch(Dispatchers.IO) {
        writeBackupAtomic("chats.json", data)
      }
    }

    @JavascriptInterface
    fun loadChats(): String {
      return try {
        val f = backupFile("chats.json")
        if (f.exists()) f.readText(Charsets.UTF_8) else ""
      } catch (_: Exception) {
        ""
      }
    }

    @JavascriptInterface
    fun saveSettings(json: String?) {
      val data = json ?: return
      if (data.length > 200_000) return
      lifecycleScope.launch(Dispatchers.IO) {
        writeBackupAtomic("settings.json", data)
      }
    }

    @JavascriptInterface
    fun loadSettings(): String {
      return try {
        val f = backupFile("settings.json")
        if (f.exists()) f.readText(Charsets.UTF_8) else ""
      } catch (_: Exception) {
        ""
      }
    }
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

    val sendBridgeEvent: (JSONObject) -> Unit = ::emitBridgeEvent

    httpClient = NativeHttpClient(sendBridgeEvent)
    cloudSync = CloudSyncController(this, lifecycleScope, sendBridgeEvent)

    configureWebView(webView)
    root.addView(webView)
    aiBrowser = AiBrowserController(
      context = this,
      root = root,
      mainView = webView,
      scope = lifecycleScope,
      emitEvent = sendBridgeEvent,
      onNeedsSaveFile = { filename, mimeType, tempFile ->
        if (pendingSaveFile == null && pendingSaveTempFile == null) {
          pendingSaveTempFile = tempFile
          pendingSaveTempName = filename
          val createIntent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
            putExtra(Intent.EXTRA_TITLE, filename)
          }
          try {
            createDocumentLauncher.launch(createIntent)
          } catch (_: Exception) {
            tempFile.delete()
            pendingSaveTempFile = null
            Toast.makeText(this@MainActivity, R.string.download_error, Toast.LENGTH_SHORT).show()
          }
        } else {
          tempFile.delete()
        }
      }
    )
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
          if (::aiBrowser.isInitialized && aiBrowser.isVisible()) {
            aiBrowser.hide()
            return
          }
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
      isAppPageActive = true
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

    view.addJavascriptInterface(NativeFilesInterface(), DIRECT_FILES_NAME)
    view.addJavascriptInterface(LocalBackupStoreInterface(), LOCAL_STORE_NAME)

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
      override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        isAppPageActive = url != null && url.startsWith(APP_ORIGIN)
      }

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
          if (url.path == APP_PATH) return false
          Toast.makeText(this@MainActivity, R.string.internal_link_error, Toast.LENGTH_SHORT).show()
          return true
        }
        if (url.scheme == "data") {
          val prepared = NativeFileHandler.prepareDataUrlFile("download.html", url.toString())
          if (prepared != null) {
            savePreparedFile(prepared)
          }
          return true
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
            val reqUrl = request.url.toString()
            if (reqUrl.startsWith("data:", ignoreCase = true)) {
              NativeFileHandler.prepareDataUrlFile("download.html", reqUrl)?.let {
                savePreparedFile(it)
              }
            } else if (NativeFileHandler.isInternalAppUrl(reqUrl)) {
              Toast.makeText(this@MainActivity, R.string.internal_link_error, Toast.LENGTH_SHORT).show()
            } else {
              NativeFileHandler.openExternalUrl(this@MainActivity, reqUrl)
            }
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
      if (url.isNullOrBlank()) return@setDownloadListener
      if (url.startsWith("data:", ignoreCase = true)) {
        val prepared = NativeFileHandler.prepareDataUrlFile("download.html", url)
        if (prepared != null) {
          savePreparedFile(prepared)
        } else {
          postDownloadResult(NativeFileHandler.FileActionResult(false, getString(R.string.download_error)))
        }
        return@setDownloadListener
      }
      if (NativeFileHandler.isInternalAppUrl(url)) {
        Toast.makeText(this@MainActivity, R.string.internal_link_error, Toast.LENGTH_SHORT).show()
        return@setDownloadListener
      }
      if (url.startsWith("https://") || url.startsWith("http://")) {
        NativeFileHandler.openExternalUrl(this@MainActivity, url)
      }
    }
  }

  private fun savePreparedFile(prepared: NativeFileHandler.PreparedFile) {
    lifecycleScope.launch {
      val result = withContext(Dispatchers.IO) {
        NativeFileHandler.trySaveToDownloads(this@MainActivity, prepared)
      }
      if (result.ok) {
        Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_SHORT).show()
        postDownloadResult(result)
        return@launch
      }
      if (result.needsPicker && pendingSaveFile == null) {
        pendingSaveFile = prepared
        val createIntent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
          addCategory(Intent.CATEGORY_OPENABLE)
          type = prepared.mimeType
          putExtra(Intent.EXTRA_TITLE, prepared.filename)
        }
        try {
          createDocumentLauncher.launch(createIntent)
          return@launch
        } catch (_: Exception) {
          pendingSaveFile = null
        }
      }
      val failMsg = result.message.takeIf { it.isNotBlank() }?.let {
        "${getString(R.string.download_error)}: $it"
      } ?: getString(R.string.download_error)
      val err = NativeFileHandler.FileActionResult(false, failMsg)
      Toast.makeText(this@MainActivity, err.message, Toast.LENGTH_SHORT).show()
      postDownloadResult(err)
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
        val prepared = NativeFileHandler.prepareTextFile(filename, mimeType, content)
        mainHandler.post { savePreparedFile(prepared) }
      }
      "download" -> {
        val filename = json.optString("filename", "file.txt")
        val mimeType = json.optString("mimeType", "application/octet-stream")
        val base64 = json.optString("base64", "")
        val prepared = if (base64.isNotEmpty()) {
          NativeFileHandler.prepareBase64File(filename, mimeType, base64)
        } else {
          null
        }
        if (prepared != null) {
          mainHandler.post { savePreparedFile(prepared) }
        } else {
          val err = NativeFileHandler.FileActionResult(false, getString(R.string.download_error))
          mainHandler.post {
            Toast.makeText(this, err.message, Toast.LENGTH_SHORT).show()
            postDownloadResult(err)
          }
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
      "browser_exec" -> {
        val reqId = json.optString("id", "")
        val action = json.optString("action", "")
        val params = json.optJSONObject("params") ?: JSONObject()
        if (::aiBrowser.isInitialized) {
          aiBrowser.handleAction(reqId, action, params)
        }
      }
      "browser_show" -> {
        if (::aiBrowser.isInitialized) aiBrowser.show()
      }
      "browser_hide" -> {
        if (::aiBrowser.isInitialized) aiBrowser.hide()
      }
      "file_build" -> {
        val reqId = json.optString("id", "")
        val params = json.optJSONObject("params") ?: JSONObject()
        lifecycleScope.launch {
          val res = FileBuilder.buildAndSave(this@MainActivity, params) { filename, mimeType, tempFile ->
            if (pendingSaveFile == null && pendingSaveTempFile == null) {
              pendingSaveTempFile = tempFile
              pendingSaveTempName = filename
              val createIntent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mimeType
                putExtra(Intent.EXTRA_TITLE, filename)
              }
              try {
                createDocumentLauncher.launch(createIntent)
              } catch (_: Exception) {
                tempFile.delete()
                pendingSaveTempFile = null
                Toast.makeText(this@MainActivity, R.string.download_error, Toast.LENGTH_SHORT).show()
              }
            } else {
              tempFile.delete()
            }
          }
          emitBridgeEvent(
            JSONObject()
              .put("type", "file_build_result")
              .put("id", reqId)
              .put("ok", res.optBoolean("ok", false))
              .put("data", res)
          )
        }
      }
    }
  }

  private fun emitBridgeEvent(event: JSONObject) {
    mainHandler.post {
      try {
        bridgeReplyProxy?.postMessage(event.toString())
      } catch (_: IllegalStateException) {
        // WebView frame detached or navigated away
      }
    }
  }

  private fun postDownloadResult(res: NativeFileHandler.FileActionResult) {
    val payload = JSONObject().apply {
      put("type", "download_result")
      put("ok", res.ok)
      put("message", res.message)
    }.toString()

    mainHandler.post {
      val proxy = bridgeReplyProxy
      if (proxy != null) {
        try {
          proxy.postMessage(payload)
          return@post
        } catch (_: IllegalStateException) {
          // Fall back to evaluateJavascript below
        }
      }
      try {
        webView.evaluateJavascript(
          "if(typeof window.__baseDownloadEvent==='function'){window.__baseDownloadEvent($payload);}",
          null
        )
      } catch (_: Exception) {
        // WebView destroyed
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
    pendingSaveFile = null
    pendingSaveTempFile?.delete()
    pendingSaveTempFile = null
    httpClient.cancelAll()
    cloudSync.stop()
    if (::aiBrowser.isInitialized) aiBrowser.destroy()
    webView.stopLoading()
    webView.destroy()
    super.onDestroy()
  }
}
