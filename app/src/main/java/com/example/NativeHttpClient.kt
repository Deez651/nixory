package com.example

import android.net.Uri
import android.util.Base64
import okhttp3.Call
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class NativeHttpClient(
  private val emitEvent: (JSONObject) -> Unit
) {
  private val client = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(90, TimeUnit.SECONDS)
    .readTimeout(600, TimeUnit.SECONDS)
    .pingInterval(20, TimeUnit.SECONDS)
    .retryOnConnectionFailure(true)
    .followRedirects(true)
    .followSslRedirects(true)
    .build()

  private val executor = Executors.newCachedThreadPool()
  private val activeCalls = ConcurrentHashMap<String, Call>()
  private val abortedIds = ConcurrentHashMap.newKeySet<String>()

  fun startRequest(payload: JSONObject) {
    val id = payload.optString("id")
    val urlString = payload.optString("url")
    val method = payload.optString("method", "GET").uppercase()
    if (id.isBlank() || urlString.isBlank()) return

    val parsed = Uri.parse(urlString)
    val scheme = parsed.scheme?.lowercase()
    val host = parsed.host?.lowercase()
    if (scheme != "https" && !(scheme == "http" && (host == "localhost" || host == "127.0.0.1"))) {
      emitError(id, aborted = false, message = "Cleartext HTTP is not permitted")
      return
    }

    val headersBuilder = Headers.Builder()
    val headersObj = payload.optJSONObject("headers")
    var contentType: String? = null
    if (headersObj != null) {
      val keys = headersObj.keys()
      while (keys.hasNext()) {
        val key = keys.next()
        val lower = key.lowercase()
        if (lower == "host" || lower == "content-length" || lower == "connection") continue
        val value = headersObj.optString(key, "")
        if (lower == "content-type") contentType = value
        try {
          headersBuilder.add(key, value)
        } catch (_: IllegalArgumentException) {
          // Skip invalid header names or values safely
        }
      }
    }

    val rawBody: String? = if (payload.has("body") && !payload.isNull("body")) {
      payload.optString("body")
    } else {
      null
    }

    val requestBody: RequestBody? = when (method) {
      "GET", "HEAD" -> null
      "POST", "PUT", "PATCH", "DELETE" -> {
        val mediaType = contentType?.toMediaTypeOrNull() ?: "application/json; charset=utf-8".toMediaType()
        when {
          rawBody != null -> rawBody.toRequestBody(mediaType)
          method == "DELETE" -> null
          else -> ByteArray(0).toRequestBody(mediaType)
        }
      }
      else -> rawBody?.toRequestBody(contentType?.toMediaTypeOrNull())
    }

    val request = try {
      Request.Builder()
        .url(urlString)
        .headers(headersBuilder.build())
        .method(method, requestBody)
        .build()
    } catch (_: IllegalArgumentException) {
      emitError(id, aborted = false, message = "Invalid request URL")
      return
    }

    val call = client.newCall(request)
    activeCalls[id] = call

    if (abortedIds.remove(id)) {
      activeCalls.remove(id)
      call.cancel()
      emitError(id, aborted = true, message = "Aborted")
      return
    }

    executor.execute {
      try {
        call.execute().use { response ->
          val respHeaders = JSONObject()
          for (name in response.headers.names()) {
            val values = response.headers.values(name)
            respHeaders.put(name.lowercase(), values.joinToString(", "))
          }

          emitEvent(
            JSONObject()
              .put("type", "headers")
              .put("id", id)
              .put("status", response.code)
              .put("statusText", response.message)
              .put("headers", respHeaders)
          )

          val body = response.body
          val status = response.code
          val noBodyStatus = status == 101 || status == 204 || status == 205 || status == 304
          if (body != null && !noBodyStatus) {
            body.byteStream().use { input ->
              val buffer = ByteArray(8192)
              while (true) {
                if (call.isCanceled()) {
                  emitError(id, aborted = true, message = "Aborted")
                  return@execute
                }
                val read = input.read(buffer)
                if (read == -1) break
                if (read > 0) {
                  val b64 = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                  emitEvent(
                    JSONObject()
                      .put("type", "chunk")
                      .put("id", id)
                      .put("data", b64)
                  )
                }
              }
            }
          }

          if (call.isCanceled()) {
            emitError(id, aborted = true, message = "Aborted")
          } else {
            emitEvent(JSONObject().put("type", "end").put("id", id))
          }
        }
      } catch (e: IOException) {
        val aborted = call.isCanceled() || abortedIds.remove(id)
        val detail = e.message?.takeIf { it.isNotBlank() }?.take(160) ?: "Connection interrupted"
        emitError(id, aborted = aborted, message = if (aborted) "Aborted" else detail)
      } finally {
        activeCalls.remove(id)
        abortedIds.remove(id)
      }
    }
  }

  fun abortRequest(id: String) {
    if (id.isBlank()) return
    val call = activeCalls[id]
    if (call != null) {
      call.cancel()
    } else {
      abortedIds.add(id)
    }
  }

  fun cancelAll() {
    for (call in activeCalls.values) {
      call.cancel()
    }
    activeCalls.clear()
    abortedIds.clear()
    executor.shutdownNow()
  }

  private fun emitError(id: String, aborted: Boolean, message: String) {
    emitEvent(
      JSONObject()
        .put("type", "error")
        .put("id", id)
        .put("aborted", aborted)
        .put("message", message)
    )
  }
}
