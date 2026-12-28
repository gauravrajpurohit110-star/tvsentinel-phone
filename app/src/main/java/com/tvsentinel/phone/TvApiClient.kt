package com.tvsentinel.phone

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class TvApiClient(
    private val prefs: PhonePrefs,
    private val onWsMessage: (String, JSONObject) -> Unit,
    private val onWsState: (Boolean, String) -> Unit
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    private val connSeq = AtomicLong(0L)
    private val candidateIdx = AtomicInteger(0)

    @Volatile
    var isActive: Boolean = false
        private set

    fun connectWebSocket() {
        disconnectWebSocket()
        val candidates = prefs.candidateBaseUrls()
        if (candidates.isEmpty()) {
            isActive = false
            onWsState(false, "Not paired")
            return
        }
        val idx = Math.floorMod(candidateIdx.get(), candidates.size)
        val url = prefs.baseWsUrl(candidates[idx])
        val mySeq = connSeq.incrementAndGet()
        isActive = true
        onWsState(false, "Connecting…")
        val req = Request.Builder().url(url).build()
        val ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                if (connSeq.get() != mySeq) return
                isActive = true
                onWsState(true, "Connected")
            }

            override fun onMessage(ws: WebSocket, text: String) {
                if (connSeq.get() != mySeq) return
                try {
                    val obj = JSONObject(text)
                    val type = obj.optString("type")
                    val data = obj.optJSONObject("data") ?: JSONObject()
                    onWsMessage(type, data)
                } catch (_: Exception) {
                }
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                if (connSeq.get() != mySeq) return
                onWsState(false, "Closing…")
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (connSeq.get() != mySeq) return
                isActive = false
                onWsState(false, if (reason.isBlank()) "Offline" else reason)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (connSeq.get() != mySeq) return
                isActive = false
                // Rotate to MagicDNS / IP fallback on next reconnect attempt
                if (candidates.size > 1 && response?.code != 401) {
                    candidateIdx.incrementAndGet()
                }
                val msg = when {
                    response?.code == 401 -> "Invalid Token/PIN"
                    !t.message.isNullOrBlank() -> t.message!!
                    else -> "Offline"
                }
                onWsState(false, msg)
            }
        })
        webSocket = ws
    }

    fun disconnectWebSocket() {
        connSeq.incrementAndGet()
        isActive = false
        val old = webSocket
        webSocket = null
        old?.close(1000, "reconnect")
    }

    fun getJson(path: String): Result<JSONObject> = withFallback { base ->
        val req = Request.Builder()
            .url("$base$path")
            .header("X-Tv-Token", prefs.activeToken())
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) error(parseError(res.code, body))
            JSONObject(body)
        }
    }

    fun postJson(path: String, payload: JSONObject = JSONObject()): Result<JSONObject> = withFallback { base ->
        val req = Request.Builder()
            .url("$base$path")
            .header("X-Tv-Token", prefs.activeToken())
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) error(parseError(res.code, body))
            if (body.isBlank()) JSONObject() else JSONObject(body)
        }
    }

    fun postBytes(
        path: String,
        bytes: ByteArray,
        contentType: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): Result<JSONObject> = withFallback { base ->
        val builder = Request.Builder()
            .url("$base$path")
            .header("X-Tv-Token", prefs.activeToken())
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        val req = builder
            .post(bytes.toRequestBody(contentType.toMediaType()))
            .build()
        client.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) error(parseError(res.code, body))
            if (body.isBlank()) JSONObject() else JSONObject(body)
        }
    }

    fun getBytes(path: String): Result<ByteArray> = withFallback { base ->
        val req = Request.Builder()
            .url("$base$path")
            .header("X-Tv-Token", prefs.activeToken())
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                val msg = parseError(res.code, res.body?.string().orEmpty())
                error(msg)
            }
            res.body?.bytes() ?: error("Empty image")
        }
    }

    private fun <T> withFallback(block: (String) -> T): Result<T> {
        val candidates = prefs.candidateBaseUrls()
        if (candidates.isEmpty()) return Result.failure(IllegalStateException("Pair your TV first"))
        var lastError: Throwable? = null
        for (offset in candidates.indices) {
            val idx = Math.floorMod(candidateIdx.get() + offset, candidates.size)
            try {
                val value = block(candidates[idx])
                candidateIdx.set(idx)
                return Result.success(value)
            } catch (t: Throwable) {
                lastError = t
            }
        }
        return Result.failure(lastError ?: IllegalStateException("TV unreachable"))
    }

    private fun parseError(code: Int, body: String): String {
        val fromJson = try { JSONObject(body).optString("error") } catch (_: Exception) { "" }
        return if (fromJson.isNotBlank()) fromJson else "HTTP $code"
    }
}
