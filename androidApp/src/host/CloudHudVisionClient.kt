package com.shamim.remotemonitor.host

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.core.graphics.scale
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request as HttpRequest
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/** Asynchronous OpenAI-compatible vision client. It never runs on the encoder/EGL thread. */
class CloudHudVisionClient(
    context: Context,
    private val defaultBaseUrl: String = "",
    private val defaultToken: String = "",
    private val onResult: (trackId: Int, fingerprint: Long, result: CloudHudIdentification) -> Unit,
) {
    private data class Request(
        val trackId: Int,
        val fingerprint: Long,
        val jpeg: ByteArray,
        val baseUrl: String,
        val model: String,
        val token: String,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Request) return false
            if (trackId != other.trackId) return false
            if (fingerprint != other.fingerprint) return false
            if (!jpeg.contentEquals(other.jpeg)) return false
            if (baseUrl != other.baseUrl) return false
            if (model != other.model) return false
            if (token != other.token) return false
            return true
        }

        override fun hashCode(): Int {
            var result = trackId
            result = 31 * result + fingerprint.hashCode()
            result = 31 * result + jpeg.contentHashCode()
            result = 31 * result + baseUrl.hashCode()
            result = 31 * result + model.hashCode()
            result = 31 * result + token.hashCode()
            return result
        }
    }
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val queue = Channel<Request>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val budget = CloudHudRequestBudget(MIN_INTERVAL_MS)
    private val breaker = CloudHudCircuitBreaker()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .build()
    @Volatile private var severeThermal = false
    @Volatile private var closed = false

    init { scope.launch { for (request in queue) execute(request) } }

    fun close() {
        if (closed) return
        closed = true
        runCatching { queue.close() }
        runCatching { scope.cancel() }
        runCatching { httpClient.dispatcher.cancelAll() }
        runCatching { httpClient.dispatcher.executorService.shutdown() }
        runCatching { httpClient.connectionPool.evictAll() }
    }

    fun updateThermalStatus(status: String?, headroom: Float?) {
        severeThermal = (status in setOf("SEVERE", "CRITICAL", "EMERGENCY", "SHUTDOWN")) ||
            (headroom != null && headroom >= 0.85f)
    }

    /** Crop with 10% margin and compact it before enqueueing; callers are analyzer workers. */
    fun enqueue(
        trackId: Int,
        fingerprint: Long,
        frame: Bitmap,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ) {
        if (closed || trackId <= 0 || frame.isRecycled) return
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("vision_enabled", true)) return
        val url = prefs.getString("vision_base_url", null)?.takeIf(String::isNotBlank) ?: defaultBaseUrl
        if (url.isBlank()) return
        val model = prefs.getString("vision_model", null).orEmpty().ifBlank { DEFAULT_MODEL }
        val token = prefs.getString("vision_token", null)?.takeIf(String::isNotBlank) ?: defaultToken
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (!budget.tryAcquire(nowMs, severeThermal)) return
        if (!breaker.allowRequest(nowMs)) return
        val crop = cropJpeg(frame, left, top, right, bottom) ?: run {
            breaker.recordFailure(0, nowMs)
            return
        }
        val request = Request(
            trackId = trackId,
            fingerprint = fingerprint,
            jpeg = crop,
            baseUrl = url.trim().trimEnd('/'),
            model = model,
            token = token,
        )
        if (!queue.trySend(request).isSuccess) {
            breaker.recordFailure(0, android.os.SystemClock.elapsedRealtime())
        }
    }

    private fun cropJpeg(frame: Bitmap, l: Float, t: Float, r: Float, b: Float): ByteArray? {
        var crop: Bitmap? = null
        return try {
            val x1 = (l.coerceIn(0f, 1f) * frame.width).roundToInt().coerceIn(0, frame.width - 1)
            val y1 = (t.coerceIn(0f, 1f) * frame.height).roundToInt().coerceIn(0, frame.height - 1)
            val x2 = (r.coerceIn(0f, 1f) * frame.width).roundToInt().coerceIn(x1 + 1, frame.width)
            val y2 = (b.coerceIn(0f, 1f) * frame.height).roundToInt().coerceIn(y1 + 1, frame.height)
            val marginX = max(1, ((x2 - x1) * 0.1f).roundToInt())
            val marginY = max(1, ((y2 - y1) * 0.1f).roundToInt())
            val rect = Rect(
                (x1 - marginX).coerceAtLeast(0),
                (y1 - marginY).coerceAtLeast(0),
                (x2 + marginX).coerceAtMost(frame.width),
                (y2 + marginY).coerceAtMost(frame.height),
            )
            if (rect.width() < 2 || rect.height() < 2) return null
            crop = Bitmap.createBitmap(frame, rect.left, rect.top, rect.width(), rect.height())
            if (max(crop.width, crop.height) > 512) {
                val scale = 512f / max(crop.width, crop.height)
                val resized = crop.scale(
                    (crop.width * scale).roundToInt().coerceAtLeast(1),
                    (crop.height * scale).roundToInt().coerceAtLeast(1),
                )
                if (resized !== crop) crop.recycle()
                crop = resized
            }
            ByteArrayOutputStream().use { out ->
                if (!crop.compress(Bitmap.CompressFormat.JPEG, 75, out)) return null
                out.toByteArray()
            }
        } catch (error: Exception) {
            Log.w(TAG, "crop_failed error=${error.javaClass.simpleName}")
            null
        } finally {
            crop?.takeUnless(Bitmap::isRecycled)?.recycle()
        }
    }

    private fun providerRetryAfterMs(retryAfterHeader: String?, errorBody: String): Long {
        val headerDelayMs = retryAfterHeader?.toLongOrNull()?.let { it * 1_000L }
            ?: retryAfterHeader?.let { value ->
                runCatching {
                    ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli() - System.currentTimeMillis()
                }.getOrDefault(0L)
            }
            ?: 0L
        val retryAtEpochMs = runCatching {
            val error = JSONObject(errorBody).optJSONObject("error")
            error?.optLong("retryAtMs", 0L) ?: JSONObject(errorBody).optLong("retryAtMs", 0L)
        }.getOrDefault(0L)
        val bodyDelayMs = (retryAtEpochMs - System.currentTimeMillis()).coerceAtLeast(0L)
        return max(headerDelayMs, bodyDelayMs).coerceIn(0L, MAX_PROVIDER_RETRY_AFTER_MS)
    }

    private fun execute(request: Request) {
        var code = 0
        try {
            val endpoint = if (request.baseUrl.endsWith("/chat/completions")) request.baseUrl
                else request.baseUrl.trimEnd('/') + "/chat/completions"
            val image = "data:image/jpeg;base64," + Base64.encodeToString(request.jpeg, Base64.NO_WRAP)
            val content = JSONArray()
                .put(JSONObject().put("type", "text").put("text", PROMPT))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", image)))
            val body = JSONObject()
                .put("model", request.model)
                .put("temperature", 0)
                .put("response_format", JSONObject().put("type", "json_object"))
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
                .toString()
                .toRequestBody(JSON_MEDIA_TYPE)
            val builder = HttpRequest.Builder().url(endpoint).post(body)
                .header("Content-Type", "application/json")
            if (request.token.isNotBlank()) builder.header("Authorization", "Bearer ${request.token}")
            httpClient.newCall(builder.build()).execute().use { response ->
                code = response.code
                if (!response.isSuccessful) {
                    val errorBody = response.body.string()
                    val retryAfterMs = providerRetryAfterMs(response.header("Retry-After"), errorBody)
                    Log.w(TAG, "request_failed status=$code retryAfterMs=$retryAfterMs")
                    breaker.recordFailure(
                        code,
                        android.os.SystemClock.elapsedRealtime(),
                        retryAfterMs = retryAfterMs,
                    )
                    return
                }
                val identification = CloudHudResponseParser.parseOpenAiChatCompletion(
                    response.body.string(),
                ) ?: run {
                    Log.w(TAG, "response_parse_failed status=$code")
                    breaker.recordFailure(502, android.os.SystemClock.elapsedRealtime())
                    return
                }
                breaker.recordSuccess(android.os.SystemClock.elapsedRealtime())
                Log.i(TAG, "result track=${request.trackId} confidence=${identification.confidence}")
                onResult(request.trackId, request.fingerprint, identification)
            }
        } catch (error: Exception) {
            Log.w(TAG, "request_failed status=$code error=${error.javaClass.simpleName}")
            breaker.recordFailure(code, android.os.SystemClock.elapsedRealtime())
        }
    }

    companion object {
        private const val TAG = "CloudHudVision"
        const val PREFS = "hud_knowledge"
        private const val DEFAULT_MODEL = "moondream-3.1-9b-a2b"
        private const val MIN_INTERVAL_MS = 2_500L
        private const val CONNECT_TIMEOUT_MS = 4_000
        private const val READ_TIMEOUT_MS = 8_000
        private const val CALL_TIMEOUT_MS = 12_000
        private const val MAX_PROVIDER_RETRY_AFTER_MS = 24L * 60L * 60L * 1_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val PROMPT = "Identify the primary object in the image. Reply with only strict JSON: {\"label\":\"...\",\"category\":\"...\",\"attributes\":[\"...\"],\"confidence\":0.0}"
    }
}
