package com.example

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.annotation.Keep
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_CHAT_TITLE_LEN = 200
private const val MAX_CHAT_MESSAGES = 500
private const val MAX_ATTACHMENT_DATA_LEN = 4096
private const val MAX_SYNC_JSON_BYTES = 850_000
private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9_\\-]{1,128}$")

@Keep
@IgnoreExtraProperties
data class CloudChat(
  @DocumentId val id: String = "",
  val userId: String = "",
  val title: String = "",
  val clientCreatedMs: Long = 0L,
  val clientUpdatedMs: Long = 0L,
  val messages: List<Map<String, Any?>> = emptyList(),
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

class ChatRepository(
  private val db: FirebaseFirestore,
  private val auth: FirebaseAuth = Firebase.auth,
) {
  constructor(context: Context) : this(
    FirebaseFirestore.getInstance(
      context.applicationContext.getString(R.string.firestore_database_id)
    )
  )

  private fun requireUserId(): String {
    return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
      ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
  }

  fun observeChats(userId: String): Flow<List<CloudChat>> {
    val path = "users/$userId/chats"
    return db.collection("users").document(userId).collection("chats")
      .snapshots()
      .map { snapshot ->
        snapshot.toObjects(
          CloudChat::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
        )
      }
      .catch { error ->
        val firestoreError = generateSequence(error) { it.cause }
          .filterIsInstance<FirebaseFirestoreException>()
          .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && auth.currentUser?.uid == userId) {
          handleFirestoreError(exceptionToLog, OperationType.LIST, path)
        }
        throw error
      }
  }

  suspend fun upsertChat(chatJson: JSONObject): Result<Unit> {
    val rawId = chatJson.optString("id", "").trim()
    val docId = sanitizeDocId(rawId)
    var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/chats/$docId"
    return try {
      val uid = requireUserId()
      require(VALID_ID_REGEX.matches(docId)) { "Invalid chat ID." }
      val title = chatJson.optString("title", "").take(MAX_CHAT_TITLE_LEN)
      val clientCreatedMs = chatJson.optLong("created", System.currentTimeMillis()).coerceAtLeast(0L)
      val clientUpdatedMs = chatJson.optLong("updated", System.currentTimeMillis()).coerceAtLeast(clientCreatedMs)
      val rawMsgs = chatJson.optJSONArray("messages") ?: JSONArray()
      val messages = sanitizeMessages(rawMsgs)

      val docRef = db.collection("users").document(uid).collection("chats").document(docId)
      docPath = docRef.path

      val existingSnap = docRef.get().await()
      if (existingSnap.exists()) {
        docRef.update(
          mapOf(
            "title" to title,
            "clientUpdatedMs" to clientUpdatedMs,
            "messages" to messages,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        ).await()
      } else {
        docRef.set(
          mapOf(
            "userId" to uid,
            "title" to title,
            "clientCreatedMs" to clientCreatedMs,
            "clientUpdatedMs" to clientUpdatedMs,
            "messages" to messages,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        ).await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, docPath)
      Result.failure(e)
    }
  }

  suspend fun deleteChat(chatId: String): Result<Unit> {
    val docId = sanitizeDocId(chatId)
    var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/chats/$docId"
    return try {
      val uid = requireUserId()
      if (!VALID_ID_REGEX.matches(docId)) return Result.success(Unit)
      val docRef = db.collection("users").document(uid).collection("chats").document(docId)
      docPath = docRef.path
      docRef.delete().await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, docPath)
      Result.failure(e)
    }
  }

  suspend fun clearAllChats(): Result<Unit> {
    val uid = try {
      requireUserId()
    } catch (e: Exception) {
      return Result.failure(e)
    }
    val path = "users/$uid/chats"
    return try {
      val snapshot = db.collection("users").document(uid).collection("chats").get().await()
      for (doc in snapshot.documents) {
        doc.reference.delete().await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  private fun sanitizeDocId(raw: String): String {
    val cleaned = raw.replace(Regex("[^a-zA-Z0-9_\\-]"), "").take(128)
    return cleaned
  }

  private fun sanitizeMessages(arr: JSONArray): List<Map<String, Any>> {
    val limit = minOf(arr.length(), MAX_CHAT_MESSAGES)
    val result = ArrayList<Map<String, Any>>(limit)
    var approxBytes = 0
    for (i in 0 until limit) {
      val obj = arr.optJSONObject(i) ?: continue
      val map = LinkedHashMap<String, Any>()
      map["id"] = obj.optString("id", "m$i").take(128)
      map["role"] = obj.optString("role", "user").take(32)
      map["t"] = obj.optLong("t", 0L)
      obj.optString("content", "").let { map["content"] = it }
      if (obj.has("reasoning") && !obj.isNull("reasoning")) {
        val r = obj.optString("reasoning", "")
        if (r.isNotEmpty()) map["reasoning"] = r
      }
      if (obj.has("model") && !obj.isNull("model")) {
        val m = obj.optString("model", "")
        if (m.isNotEmpty()) map["model"] = m.take(200)
      }
      if (obj.has("error") && !obj.isNull("error")) {
        val err = obj.optString("error", "")
        if (err.isNotEmpty()) map["error"] = err.take(500)
      }
      obj.optJSONArray("activity")?.let { actArr ->
        val acts = jsonArrayToList(actArr, maxItems = 40)
        if (acts.isNotEmpty()) map["activity"] = acts
      }
      obj.optJSONArray("sources")?.let { srcArr ->
        val srcs = jsonArrayToList(srcArr, maxItems = 20)
        if (srcs.isNotEmpty()) map["sources"] = srcs
      }
      obj.optJSONArray("attachments")?.let { attArr ->
        val atts = ArrayList<Map<String, Any>>(minOf(attArr.length(), 10))
        for (j in 0 until minOf(attArr.length(), 10)) {
          val a = attArr.optJSONObject(j) ?: continue
          val am = LinkedHashMap<String, Any>()
          am["id"] = a.optString("id", "a$j").take(64)
          am["name"] = a.optString("name", "file").take(200)
          am["size"] = a.optLong("size", 0L)
          am["type"] = a.optString("type", "").take(120)
          am["kind"] = a.optString("kind", "text").take(32)
          val dataStr = if (a.isNull("data")) "" else a.optString("data", "")
          if (dataStr.isNotEmpty() && dataStr.length <= MAX_ATTACHMENT_DATA_LEN && !dataStr.startsWith("data:image/")) {
            am["data"] = dataStr
          } else if (dataStr.isNotEmpty()) {
            am["stripped"] = true
          }
          atts.add(am)
        }
        if (atts.isNotEmpty()) map["attachments"] = atts
      }

      val estSize = obj.toString().length
      if (approxBytes + estSize > MAX_SYNC_JSON_BYTES) {
        throw IllegalArgumentException("Чат превышает лимит 1 МБ для облачного сохранения.")
      }
      approxBytes += estSize
      result.add(map)
    }
    return result
  }

  private fun jsonArrayToList(arr: JSONArray, maxItems: Int): List<Any> {
    val out = ArrayList<Any>(minOf(arr.length(), maxItems))
    for (i in 0 until minOf(arr.length(), maxItems)) {
      val v = jsonValueToFirestore(arr.opt(i)) ?: continue
      out.add(v)
    }
    return out
  }

  private fun jsonObjectToMap(obj: JSONObject): Map<String, Any> {
    val out = LinkedHashMap<String, Any>()
    val keys = obj.keys()
    while (keys.hasNext()) {
      val k = keys.next()
      val v = jsonValueToFirestore(obj.opt(k)) ?: continue
      out[k] = v
    }
    return out
  }

  private fun jsonValueToFirestore(value: Any?): Any? {
    return when (value) {
      null, JSONObject.NULL -> null
      is JSONObject -> jsonObjectToMap(value)
      is JSONArray -> jsonArrayToList(value, 100)
      is Int -> value.toLong()
      is Long, is Double, is Boolean, is String -> value
      is Number -> value.toDouble()
      else -> value.toString()
    }
  }
}

private tailrec fun Context?.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}

class CloudSyncController(
  private val activity: ComponentActivity,
  private val scope: CoroutineScope,
  private val onEvent: (JSONObject) -> Unit,
) {
  private val isConfigured: Boolean = try {
    FirebaseApp.getApps(activity).isNotEmpty()
  } catch (_: Exception) {
    false
  }
  private val auth: FirebaseAuth? by lazy {
    if (isConfigured) Firebase.auth else null
  }
  private val credentialManager: CredentialManager? by lazy {
    if (isConfigured) CredentialManager.create(activity) else null
  }
  private val db: FirebaseFirestore? by lazy {
    if (isConfigured) {
      FirebaseFirestore.getInstance(activity.getString(R.string.firestore_database_id))
    } else null
  }
  private val repository: ChatRepository? by lazy {
    val firestore = db
    val firebaseAuth = auth
    if (firestore != null && firebaseAuth != null) ChatRepository(firestore, firebaseAuth) else null
  }

  private var chatsJob: Job? = null
  private var activeUserId: String? = null
  private var autoSignInAttempted = false
  private var lastChatsJson: JSONArray? = null

  private val authStateListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
    val user = firebaseAuth.currentUser
    emitAuthState()
    if (user != null && user.uid.isNotBlank()) {
      startObservingChats(user.uid)
    } else {
      stopObservingChats()
    }
  }

  fun start() {
    val firebaseAuth = auth ?: return
    firebaseAuth.addAuthStateListener(authStateListener)
    if (!autoSignInAttempted) {
      autoSignInAttempted = true
      attemptAutoSignIn()
    }
  }

  fun stop() {
    auth?.removeAuthStateListener(authStateListener)
    stopObservingChats()
  }

  fun emitAuthState(replayChats: Boolean = false) {
    val user = auth?.currentUser
    val payload = JSONObject().apply {
      put("type", "auth_state")
      put("configured", isConfigured)
      put("signedIn", user != null)
      if (user != null) {
        put("uid", user.uid)
        put("email", user.email ?: "")
        put("displayName", user.displayName ?: "")
      }
    }
    onEvent(payload)
    if (replayChats && user != null) {
      lastChatsJson?.let { cached ->
        onEvent(
          JSONObject().apply {
            put("type", "cloud_chats")
            put("chats", cached)
          }
        )
      }
    }
  }

  private fun startObservingChats(userId: String) {
    val repo = repository ?: return
    if (activeUserId == userId && chatsJob?.isActive == true) return
    stopObservingChats()
    activeUserId = userId

    chatsJob = scope.launch {
      repo.observeChats(userId)
        .catch { error ->
          val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val rootError = firestoreError ?: error
          Log.w("CloudSync", "Error observing cloud chats", rootError)
          emitSyncStatus(ok = false, message = "ошибка синхронизации: ${rootError.message ?: "неизвестно"}")
        }
        .collect { list ->
          val arr = JSONArray()
          for (chat in list) {
            arr.put(cloudChatToJson(chat))
          }
          lastChatsJson = arr
          onEvent(
            JSONObject().apply {
              put("type", "cloud_chats")
              put("chats", arr)
            }
          )
        }
    }
  }

  private fun stopObservingChats() {
    chatsJob?.cancel()
    chatsJob = null
    activeUserId = null
    lastChatsJson = null
  }

  private fun attemptAutoSignIn() {
    val firebaseAuth = auth ?: return
    val cm = credentialManager ?: return
    if (firebaseAuth.currentUser != null) return
    val host = activity.findActivity() ?: return
    val clientId = try {
      activity.getString(R.string.default_web_client_id).trim()
    } catch (_: Exception) {
      return
    }
    if (clientId.isEmpty()) return
    val googleIdOption = GetGoogleIdOption.Builder()
      .setFilterByAuthorizedAccounts(true)
      .setServerClientId(clientId)
      .setAutoSelectEnabled(true)
      .build()
    val request = GetCredentialRequest.Builder()
      .addCredentialOption(googleIdOption)
      .build()

    scope.launch {
      try {
        val cred = cm.getCredential(host, request).credential
        if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
          val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
          firebaseAuth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // Silent auto sign-in is optional; keep user in local mode
      }
    }
  }

  fun signInInteractive() {
    val firebaseAuth = auth ?: run {
      emitAuthError("В этой сборке нет google-services.json — вход через Google недоступен.")
      return
    }
    val cm = credentialManager ?: run {
      emitAuthError("Не удалось инициализировать Google Sign-In.")
      return
    }
    val host = activity.findActivity() ?: run {
      emitAuthError("Не удалось открыть окно входа Google.")
      return
    }
    val clientId = try {
      activity.getString(R.string.default_web_client_id).trim()
    } catch (_: Exception) {
      ""
    }
    if (clientId.isEmpty()) {
      emitAuthError("В этой сборке отсутствует google-services.json (default_web_client_id).")
      return
    }
    val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
    val request = GetCredentialRequest.Builder()
      .addCredentialOption(signInOption)
      .build()

    scope.launch {
      try {
        val cred = cm.getCredential(host, request).credential
        if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
          val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
          firebaseAuth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
          emitAuthState()
          emitSyncStatus(ok = true, message = "вход выполнен, синхронизация...")
        } else {
          emitAuthError("Неподдерживаемый тип учётных данных.")
        }
      } catch (e: GetCredentialCancellationException) {
        Log.w("Auth", "Google Sign-In flow cancelled or dismissed: ${e.message}", e)
        onEvent(JSONObject().apply { put("type", "auth_cancelled") })
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e("Auth", "Google Sign-In failed", e)
        emitAuthError(e.localizedMessage ?: "Ошибка входа через Google.")
      }
    }
  }

  fun signOut() {
    val firebaseAuth = auth ?: return
    val cm = credentialManager ?: return
    stopObservingChats()
    scope.launch {
      withContext(NonCancellable) {
        try {
          cm.clearCredentialState(ClearCredentialStateRequest())
        } catch (e: Exception) {
          Log.w("Auth", "Failed to clear credential state: ${e.message}")
        } finally {
          firebaseAuth.signOut()
          emitAuthState()
          emitSyncStatus(ok = true, message = "вы вышли; локальные чаты сохранены")
        }
      }
    }
  }

  fun upsertChat(chatJson: JSONObject) {
    val firebaseAuth = auth ?: return
    val repo = repository ?: return
    if (firebaseAuth.currentUser == null) return
    scope.launch {
      val result = repo.upsertChat(chatJson)
      if (result.isSuccess) {
        emitSyncStatus(ok = true, message = "сохранено в облаке")
      } else {
        val msg = result.exceptionOrNull()?.message ?: "не удалось сохранить чат"
        emitSyncStatus(ok = false, message = msg)
      }
    }
  }

  fun deleteChat(chatId: String) {
    val firebaseAuth = auth ?: return
    val repo = repository ?: return
    if (firebaseAuth.currentUser == null) return
    scope.launch {
      val result = repo.deleteChat(chatId)
      if (result.isFailure) {
        emitSyncStatus(ok = false, message = "не удалось удалить чат из облака")
      }
    }
  }

  fun clearAllChats() {
    val firebaseAuth = auth ?: return
    val repo = repository ?: return
    if (firebaseAuth.currentUser == null) return
    scope.launch {
      val result = repo.clearAllChats()
      if (result.isSuccess) {
        emitSyncStatus(ok = true, message = "облачная история очищена")
      } else {
        emitSyncStatus(ok = false, message = "не удалось очистить облачную историю")
      }
    }
  }

  private fun emitAuthError(message: String) {
    onEvent(
      JSONObject().apply {
        put("type", "auth_error")
        put("message", message)
      }
    )
  }

  private fun emitSyncStatus(ok: Boolean, message: String) {
    onEvent(
      JSONObject().apply {
        put("type", "cloud_sync_status")
        put("ok", ok)
        put("message", message)
      }
    )
  }

  private fun cloudChatToJson(chat: CloudChat): JSONObject {
    val msgs = JSONArray()
    for (m in chat.messages) {
      msgs.put(anyToJson(m))
    }
    val updatedMs = chat.clientUpdatedMs.takeIf { it > 0L }
      ?: chat.updatedAt?.toDate()?.time
      ?: chat.clientCreatedMs
    val createdMs = chat.clientCreatedMs.takeIf { it > 0L }
      ?: chat.createdAt?.toDate()?.time
      ?: updatedMs
    return JSONObject().apply {
      put("id", chat.id)
      put("title", chat.title)
      put("created", createdMs)
      put("updated", updatedMs)
      put("messages", msgs)
    }
  }

  private fun anyToJson(value: Any?): Any {
    return when (value) {
      null -> JSONObject.NULL
      is Map<*, *> -> JSONObject().apply {
        for ((k, v) in value) {
          if (k is String) put(k, anyToJson(v))
        }
      }
      is List<*> -> JSONArray().apply {
        for (item in value) put(anyToJson(item))
      }
      is Number, is Boolean, is String -> value
      is Timestamp -> value.toDate().time
      else -> value.toString()
    }
  }
}
