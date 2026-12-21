package com.example

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

object NativeFileHandler {

  const val APP_HOST = "appassets.androidplatform.net"

  data class FileActionResult(
    val ok: Boolean,
    val message: String,
    val needsPicker: Boolean = false
  )

  data class PreparedFile(
    val filename: String,
    val mimeType: String,
    val bytes: ByteArray
  )

  private const val MAX_FILENAME_LENGTH = 120
  private val FORBIDDEN_CHARS = Regex("[\\\\/:*?\"<>|\\x00-\\x1F]")

  fun sanitizeFilename(rawName: String): String {
    val base = rawName.substringAfterLast('/').substringAfterLast('\\')
    var cleaned = FORBIDDEN_CHARS.replace(base, "_").replace("..", "_").trim().trimStart('.')
    if (cleaned.isBlank()) cleaned = "file.txt"
    if (cleaned.length > MAX_FILENAME_LENGTH) {
      val dot = cleaned.lastIndexOf('.')
      cleaned = if (dot > 0 && cleaned.length - dot <= 12) {
        val ext = cleaned.substring(dot)
        cleaned.substring(0, MAX_FILENAME_LENGTH - ext.length) + ext
      } else {
        cleaned.substring(0, MAX_FILENAME_LENGTH)
      }
    }
    return cleaned
  }

  fun resolveMimeType(filename: String, requestedMime: String?): String {
    val cleanMime = requestedMime?.substringBefore(';')?.trim()?.lowercase()
    if (!cleanMime.isNullOrBlank() && cleanMime != "application/octet-stream") {
      return cleanMime
    }
    val ext = filename.substringAfterLast('.', "").lowercase()
    if (ext.isNotEmpty()) {
      when (ext) {
        "md" -> return "text/markdown"
        "csv" -> return "text/csv"
        "json" -> return "application/json"
        "svg" -> return "image/svg+xml"
        "html", "htm" -> return "text/html"
        "js" -> return "text/javascript"
        "css" -> return "text/css"
        "py" -> return "text/x-python"
        "txt" -> return "text/plain"
      }
      MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
    }
    return "application/octet-stream"
  }

  fun prepareTextFile(rawFilename: String, requestedMime: String?, content: String): PreparedFile {
    val filename = sanitizeFilename(rawFilename)
    val mimeType = resolveMimeType(filename, requestedMime)
    return PreparedFile(filename, mimeType, content.toByteArray(Charsets.UTF_8))
  }

  fun prepareBase64File(rawFilename: String, requestedMime: String?, base64Data: String): PreparedFile? {
    val filename = sanitizeFilename(rawFilename)
    val mimeType = resolveMimeType(filename, requestedMime)
    val bytes = try {
      Base64.decode(base64Data, Base64.DEFAULT)
    } catch (_: IllegalArgumentException) {
      return null
    }
    return PreparedFile(filename, mimeType, bytes)
  }

  fun prepareDataUrlFile(rawFilename: String, dataUrl: String): PreparedFile? {
    val comma = dataUrl.indexOf(',')
    if (!dataUrl.startsWith("data:") || comma < 5) return null
    val meta = dataUrl.substring(5, comma)
    val body = dataUrl.substring(comma + 1)
    val isBase64 = meta.endsWith(";base64", ignoreCase = true)
    val mime = meta.substringBefore(';').trim().ifEmpty { "text/plain" }
    val bytes = try {
      if (isBase64) Base64.decode(body, Base64.DEFAULT)
      else Uri.decode(body).toByteArray(Charsets.UTF_8)
    } catch (_: Exception) {
      return null
    }
    val filename = sanitizeFilename(rawFilename)
    return PreparedFile(filename, resolveMimeType(filename, mime), bytes)
  }

  fun trySaveToDownloads(context: Context, prepared: PreparedFile): FileActionResult {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val savedName = saveToMediaStoreDownloads(context, prepared.filename, prepared.mimeType, prepared.bytes)
        ?: if (prepared.mimeType != "application/octet-stream") {
          saveToMediaStoreDownloads(context, prepared.filename, "application/octet-stream", prepared.bytes)
        } else {
          null
        }
      if (savedName != null) {
        return FileActionResult(true, context.getString(R.string.download_saved, savedName))
      }
    }
    return FileActionResult(false, "", needsPicker = true)
  }

  fun writeBytesToUri(context: Context, uri: Uri, filename: String, bytes: ByteArray): FileActionResult {
    return try {
      context.contentResolver.openOutputStream(uri)?.use { stream ->
        stream.write(bytes)
        stream.flush()
      } ?: throw IOException("Failed to open output stream")
      FileActionResult(true, context.getString(R.string.download_saved, filename))
    } catch (e: Exception) {
      val msg = context.getString(R.string.download_error)
      FileActionResult(
        false,
        e.localizedMessage?.takeIf { it.isNotBlank() }?.let { "$msg: $it" } ?: msg
      )
    }
  }

  fun saveToMediaStoreDownloads(
    context: Context,
    filename: String,
    mimeType: String,
    bytes: ByteArray
  ): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    val resolver = context.contentResolver
    val values = ContentValues().apply {
      put(MediaStore.Downloads.DISPLAY_NAME, filename)
      put(MediaStore.Downloads.MIME_TYPE, mimeType)
      put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
      put(MediaStore.Downloads.IS_PENDING, 1)
    }

    val uri = try {
      resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    } catch (_: Exception) {
      null
    } ?: return null

    return try {
      resolver.openOutputStream(uri)?.use { stream ->
        stream.write(bytes)
        stream.flush()
      } ?: throw IOException("Failed to open output stream")

      values.clear()
      values.put(MediaStore.Downloads.IS_PENDING, 0)
      resolver.update(uri, values, null, null)

      var actualName = filename
      try {
        resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
          if (c.moveToFirst()) {
            val idx = c.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
            if (idx >= 0) {
              c.getString(idx)?.takeIf { it.isNotBlank() }?.let { actualName = it }
            }
          }
        }
      } catch (_: Exception) {
        // Keep requested filename
      }
      actualName
    } catch (_: Exception) {
      try {
        resolver.delete(uri, null, null)
      } catch (_: Exception) {
        // Ignore cleanup failure
      }
      null
    }
  }

  fun shareViaCacheFile(context: Context, prepared: PreparedFile): FileActionResult {
    return try {
      val dir = File(context.cacheDir, "shared").apply { mkdirs() }
      val file = File(dir, prepared.filename)
      file.writeBytes(prepared.bytes)

      val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file
      )

      val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = prepared.mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, prepared.filename)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      val chooser = Intent.createChooser(shareIntent, context.getString(R.string.share_file_title))
      chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(chooser)
      FileActionResult(true, "файл передан: ${prepared.filename}")
    } catch (e: Exception) {
      val msg = context.getString(R.string.download_error)
      FileActionResult(
        false,
        e.localizedMessage?.takeIf { it.isNotBlank() }?.let { "$msg: $it" } ?: msg
      )
    }
  }

  fun isInternalAppHost(url: Uri?): Boolean {
    val host = url?.host?.lowercase() ?: return false
    return host == APP_HOST || host.endsWith(".$APP_HOST")
  }

  fun isInternalAppUrl(urlString: String?): Boolean {
    if (urlString.isNullOrBlank()) return false
    val trimmed = urlString.trim()
    if (trimmed.startsWith("blob:", ignoreCase = true)) {
      val inner = try {
        Uri.parse(trimmed.substring(5))
      } catch (_: Exception) {
        null
      }
      return isInternalAppHost(inner)
    }
    val uri = try {
      Uri.parse(trimmed)
    } catch (_: Exception) {
      return false
    }
    return isInternalAppHost(uri)
  }

  fun openExternalUrl(context: Context, urlString: String) {
    val uri = try {
      Uri.parse(urlString)
    } catch (_: Exception) {
      return
    }
    val scheme = uri.scheme?.lowercase()
    if (scheme != "https" && scheme != "http") return
    if (isInternalAppHost(uri)) {
      Toast.makeText(context, R.string.internal_link_error, Toast.LENGTH_SHORT).show()
      return
    }

    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
      addCategory(Intent.CATEGORY_BROWSABLE)
    }
    try {
      context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
      Toast.makeText(context, R.string.open_link_error, Toast.LENGTH_SHORT).show()
    }
  }
}
