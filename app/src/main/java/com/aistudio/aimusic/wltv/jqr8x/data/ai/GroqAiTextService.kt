package com.aistudio.aimusic.wltv.jqr8x.data.ai

import android.util.Log
import com.aistudio.aimusic.wltv.jqr8x.data.model.CreativeIdea
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object GroqModels {
    const val CHAT_COMPLETIONS_URL = "https://api.groq.com/openai/v1/chat/completions"
    const val MODELS_URL = "https://api.groq.com/openai/v1/models"

    // Supported Groq production chat model (131k context, fast inference, JSON mode)
    const val DEFAULT_MODEL = "llama-3.3-70b-versatile"
    const val FALLBACK_MODEL = "llama-3.1-8b-instant"

    val PREFERRED_CHAT_MODELS = listOf(
        DEFAULT_MODEL,
        FALLBACK_MODEL,
        "openai/gpt-oss-120b",
        "openai/gpt-oss-20b"
    )
}

data class GroqConnectionInfo(
    val activeModel: String,
    val availableModels: List<String>
)

/**
 * Real Groq Cloud AI integration using the OpenAI-compatible Chat Completions endpoint:
 * https://api.groq.com/openai/v1/chat/completions
 *
 * Security & honesty rules:
 * - Reads the user's personal API key from Android Keystore-backed GroqApiKeyStore.
 * - Sends HTTPS requests directly with Authorization: Bearer <key>; never hardcodes or exports keys.
 * - Redacts keys (including gsk_... prefixes) from all errors and logs.
 * - Never fabricates demo/template lyrics when requests fail.
 */
class GroqAiTextGenerator(
    private val apiKeyProvider: () -> String?,
    private val modelProvider: () -> String = { GroqModels.DEFAULT_MODEL },
    private val callFactory: Call.Factory = defaultHttpClient(),
    private val onModelsDiscovered: (List<String>, String) -> Unit = { _, _ -> }
) : AiTextGenerator {

    constructor(
        keyStore: GroqApiKeyStore,
        callFactory: Call.Factory = defaultHttpClient()
    ) : this(
        apiKeyProvider = { keyStore.getApiKeyOrNull() },
        modelProvider = { keyStore.currentConfig().selectedModel },
        callFactory = callFactory,
        onModelsDiscovered = { models, preferred ->
            keyStore.saveDiscoveredModels(models, preferredModel = preferred)
        }
    )

    override val providerName: String
        get() = "Groq AI"

    override val modelName: String
        get() = modelProvider().trim().ifBlank { GroqModels.DEFAULT_MODEL }

    suspend fun testConnectionAndDiscoverModels(): Result<GroqConnectionInfo> = runCatching {
        val apiKey = requireApiKey()
        val request = Request.Builder()
            .url(requireHttpsUrl(GroqModels.MODELS_URL))
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .get()
            .build()

        val response = executeCallWithTimeout(request, apiKey)
        val rawBody = response.use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw mapGroqHttpFailure(
                    statusCode = resp.code,
                    rawBody = bodyStr,
                    retryAfterHeader = resp.header("Retry-After"),
                    model = modelName,
                    apiKey = apiKey
                )
            }
            bodyStr
        }

        val discovered = parseAvailableChatModels(rawBody)
        if (discovered.isEmpty()) {
            throw AiGenerationException(
                message = "Groq account returned no active text-generation models.",
                reason = AiFailureReason.MODEL_UNAVAILABLE,
                diagnosticCode = "GROQ_NO_MODELS_AVAILABLE"
            )
        }
        val current = modelName
        val selected = when {
            discovered.contains(current) -> current
            else -> GroqModels.PREFERRED_CHAT_MODELS.firstOrNull { discovered.contains(it) }
                ?: discovered.first()
        }
        onModelsDiscovered(discovered, selected)
        GroqConnectionInfo(activeModel = selected, availableModels = discovered)
    }

    override suspend fun generateLyrics(request: AiLyricsRequest): AiLyricsResult {
        val apiKey = requireApiKey()
        val activeModel = modelName
        val userPrompt = buildGroqLyricsUserPrompt(request, forStreaming = false)
        val payload = buildChatCompletionPayload(
            model = activeModel,
            systemPrompt = GROQ_LYRICS_JSON_SYSTEM_INSTRUCTION,
            userPrompt = userPrompt,
            temperature = 0.85,
            jsonMode = true,
            stream = false
        )

        return try {
            val content = executeChatCompletion(payload, activeModel, apiKey)
            val jsonBody = extractJsonObjectString(content)
            FirebaseAiTextGenerator.parseLyricsJson(jsonBody, request, activeModel)
        } catch (e: CancellationException) {
            throw mapCancellationOrRethrow(e, "lyrics", activeModel, apiKey)
        } catch (e: AiGenerationException) {
            logSafeFailure("lyrics", activeModel, e, e, apiKey)
            throw e
        } catch (e: JSONException) {
            val mapped = AiGenerationException(
                message = "Groq AI returned an unexpected response format. Please tap Retry.",
                reason = AiFailureReason.UNKNOWN,
                cause = e,
                diagnosticCode = "GROQ_MALFORMED_JSON"
            )
            logSafeFailure("lyrics", activeModel, e, mapped, apiKey)
            throw mapped
        } catch (e: Exception) {
            val mapped = mapGroqThrowable(e, activeModel, apiKey)
            logSafeFailure("lyrics", activeModel, e, mapped, apiKey)
            throw mapped
        }
    }

    override fun generateLyricsStream(request: AiLyricsRequest): Flow<LyricsStreamEvent> = flow {
        val apiKey = requireApiKey()
        val activeModel = modelName
        val userPrompt = buildGroqLyricsUserPrompt(request, forStreaming = true)
        val payload = buildChatCompletionPayload(
            model = activeModel,
            systemPrompt = GROQ_STREAMING_LYRICS_SYSTEM_INSTRUCTION,
            userPrompt = userPrompt,
            temperature = 0.85,
            jsonMode = false,
            stream = true
        )

        val accumulated = StringBuilder()
        try {
            val httpRequest = Request.Builder()
                .url(requireHttpsUrl(GroqModels.CHAT_COMPLETIONS_URL))
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            val response = executeCallWithTimeout(httpRequest, apiKey)
            response.use { resp ->
                if (!resp.isSuccessful) {
                    val errorBody = resp.body?.string().orEmpty()
                    throw mapGroqHttpFailure(
                        statusCode = resp.code,
                        rawBody = errorBody,
                        retryAfterHeader = resp.header("Retry-After"),
                        model = activeModel,
                        apiKey = apiKey
                    )
                }

                val body = resp.body ?: throw AiGenerationException(
                    message = "Groq AI returned an empty response stream. Please tap Retry.",
                    reason = AiFailureReason.UNKNOWN,
                    diagnosticCode = "GROQ_EMPTY_STREAM"
                )
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (contentType.contains("application/json") && !contentType.contains("event-stream")) {
                    val fullJson = body.string()
                    val text = extractChatContentFromJsonResponse(fullJson)
                    val parsed = parseStreamedOrFallback(text, request, activeModel)
                    emit(LyricsStreamEvent.Completed(parsed))
                    return@flow
                }

                val source = body.source()
                withTimeout(AI_TIMEOUT_MS) {
                    while (!source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) continue
                        if (trimmed.startsWith("{")) {
                            // Some errors come as raw JSON lines instead of SSE data:
                            checkEmbeddedSseError(trimmed, activeModel, apiKey)
                            val singleContent = runCatching { extractChatContentFromJsonResponse(trimmed) }.getOrNull()
                            if (!singleContent.isNullOrBlank()) {
                                accumulated.append(singleContent)
                            }
                            continue
                        }
                        if (!trimmed.startsWith("data:")) continue
                        val dataPayload = trimmed.removePrefix("data:").trim()
                        if (dataPayload == "[DONE]") break
                        checkEmbeddedSseError(dataPayload, activeModel, apiKey)
                        val deltaText = extractStreamDeltaText(dataPayload)
                        if (deltaText.isNotEmpty()) {
                            accumulated.append(deltaText)
                            val livePreview = FirebaseAiTextGenerator.sanitizeStreamingPreview(accumulated.toString())
                            if (livePreview.isNotBlank()) {
                                emit(LyricsStreamEvent.Chunk(livePreview))
                            }
                        }
                    }
                }
            }

            val finalText = accumulated.toString().trim()
            if (finalText.isBlank()) {
                emit(LyricsStreamEvent.Completed(generateLyrics(request)))
            } else {
                val parsed = parseStreamedOrFallback(finalText, request, activeModel)
                emit(LyricsStreamEvent.Completed(parsed))
            }
        } catch (e: CancellationException) {
            throw mapCancellationOrRethrow(e, "lyrics_stream", activeModel, apiKey)
        } catch (e: AiGenerationException) {
            logSafeFailure("lyrics_stream", activeModel, e, e, apiKey)
            throw e
        } catch (e: Exception) {
            val mapped = mapGroqThrowable(e, activeModel, apiKey)
            logSafeFailure("lyrics_stream", activeModel, e, mapped, apiKey)
            throw mapped
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun generateIdeas(
        category: String?,
        genre: String?,
        mood: String?,
        language: String,
        batchSeed: Int
    ): AiIdeasResult {
        val apiKey = requireApiKey()
        val activeModel = modelName
        val prompt = buildGroqIdeasUserPrompt(category, genre, mood, language, batchSeed)
        val payload = buildChatCompletionPayload(
            model = activeModel,
            systemPrompt = GROQ_IDEAS_JSON_SYSTEM_INSTRUCTION,
            userPrompt = prompt,
            temperature = 0.9,
            jsonMode = true,
            stream = false
        )

        return try {
            val content = executeChatCompletion(payload, activeModel, apiKey)
            val jsonBody = extractJsonObjectString(content)
            val parsed: List<CreativeIdea> = FirebaseAiTextGenerator.parseIdeasJson(
                rawJson = jsonBody,
                fallbackCategory = category,
                fallbackGenre = genre,
                fallbackMood = mood,
                language = language
            )
            if (parsed.isEmpty()) {
                throw AiGenerationException(
                    message = "Groq AI returned no usable creative ideas. Please tap Retry.",
                    reason = AiFailureReason.UNKNOWN,
                    diagnosticCode = "GROQ_EMPTY_IDEAS"
                )
            }
            AiIdeasResult(
                ideas = parsed,
                modelName = activeModel,
                isDemo = false
            )
        } catch (e: CancellationException) {
            throw mapCancellationOrRethrow(e, "ideas", activeModel, apiKey)
        } catch (e: AiGenerationException) {
            logSafeFailure("ideas", activeModel, e, e, apiKey)
            throw e
        } catch (e: JSONException) {
            val mapped = AiGenerationException(
                message = "Groq AI returned an unexpected ideas JSON format. Please tap Retry.",
                reason = AiFailureReason.UNKNOWN,
                cause = e,
                diagnosticCode = "GROQ_MALFORMED_IDEAS_JSON"
            )
            logSafeFailure("ideas", activeModel, e, mapped, apiKey)
            throw mapped
        } catch (e: Exception) {
            val mapped = mapGroqThrowable(e, activeModel, apiKey)
            logSafeFailure("ideas", activeModel, e, mapped, apiKey)
            throw mapped
        }
    }

    private suspend fun parseStreamedOrFallback(
        finalText: String,
        request: AiLyricsRequest,
        activeModel: String
    ): AiLyricsResult {
        val parsed = runCatching {
            FirebaseAiTextGenerator.parseStreamingLyricsText(finalText, request, activeModel)
        }.getOrNull()
        return parsed ?: run {
            Log.w(TAG, "Streamed Groq lyrics lacked required sections; requesting structured JSON completion.")
            generateLyrics(request)
        }
    }

    private suspend fun executeChatCompletion(
        payload: JSONObject,
        activeModel: String,
        apiKey: String
    ): String {
        val request = Request.Builder()
            .url(requireHttpsUrl(GroqModels.CHAT_COMPLETIONS_URL))
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val response = executeCallWithTimeout(request, apiKey)
        return response.use { resp ->
            val rawBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw mapGroqHttpFailure(
                    statusCode = resp.code,
                    rawBody = rawBody,
                    retryAfterHeader = resp.header("Retry-After"),
                    model = activeModel,
                    apiKey = apiKey
                )
            }
            extractChatContentFromJsonResponse(rawBody)
        }
    }

    private suspend fun executeCallWithTimeout(
        request: Request,
        apiKey: String
    ): Response = withContext(Dispatchers.IO) {
        withTimeout(AI_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val call = callFactory.newCall(request)
                continuation.invokeOnCancellation {
                    runCatching { call.cancel() }
                }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(e)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (continuation.isActive) {
                            continuation.resume(response)
                        } else {
                            response.close()
                        }
                    }
                })
            }
        }
    }

    private fun requireApiKey(): String {
        val key = apiKeyProvider()?.trim().orEmpty()
        if (key.isBlank()) {
            throw AiGenerationException(
                message = "Groq API key not configured. Open Settings -> AI Provider to save your free Groq API key, then tap Retry.",
                reason = AiFailureReason.PERMISSION_OR_APP_CHECK,
                diagnosticCode = "GROQ_KEY_MISSING"
            )
        }
        return key
    }

    private fun mapCancellationOrRethrow(
        e: CancellationException,
        operation: String,
        activeModel: String,
        apiKey: String
    ): CancellationException {
        if (e is TimeoutCancellationException) {
            val mapped = AiGenerationException(
                message = "Internet connection problem or Groq network timeout after 60 seconds. Check your connection and tap Retry.",
                reason = AiFailureReason.NETWORK_UNAVAILABLE,
                cause = e,
                diagnosticCode = "GROQ_CLIENT_TIMEOUT"
            )
            logSafeFailure(operation, activeModel, e, mapped, apiKey)
            throw mapped
        }
        return e
    }

    companion object {
        private const val TAG = "GroqAiTextGen"
        private const val AI_TIMEOUT_MS = 60_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        internal fun requireHttpsUrl(url: String): String {
            require(url.startsWith("https://")) { "Groq API endpoint must use HTTPS." }
            return url
        }

        internal fun buildChatCompletionPayload(
            model: String,
            systemPrompt: String,
            userPrompt: String,
            temperature: Double,
            jsonMode: Boolean,
            stream: Boolean
        ): JSONObject = JSONObject().apply {
            put("model", model)
            put("temperature", temperature)
            put("max_completion_tokens", 2048)
            put("stream", stream)
            if (jsonMode) {
                put("response_format", JSONObject().put("type", "json_object"))
            }
            put(
                "messages",
                JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(JSONObject().put("role", "user").put("content", userPrompt))
                }
            )
        }

        internal fun buildGroqLyricsUserPrompt(
            request: AiLyricsRequest,
            forStreaming: Boolean
        ): String {
            val basePrompt = FirebaseAiTextGenerator.buildLyricsPrompt(request, forStreaming = forStreaming)
            return buildString {
                appendLine(basePrompt.trim())
                appendLine()
                appendLine("SPIRITUAL & STRUCTURAL FOCUS:")
                appendLine("- Root the message in authentic Christian Gospel truth centered on Jesus Christ, worship, biblical truth, prayer, faith, salvation, grace, repentance, revival, or testimony (matching the user's title and theme).")
                if (!request.genre.contains("Instrumental", ignoreCase = true)) {
                    if (forStreaming) {
                        appendLine("- Include complete, original sections: [Verse 1], [Chorus], [Verse 2], [Bridge], [Final Chorus], and [Outro] (plus optional [Intro] and [Pre-Chorus]).")
                    } else {
                        appendLine("- Return a single JSON object with keys: \"title\", \"intro\", \"verse1\", \"preChorus\", \"chorus\", \"verse2\", \"bridge\", \"finalChorus\", \"outro\" (and optional \"cues\" array when Twi/Mixed English + Twi is chosen). Every field value must contain singable lyrics without bracket section tags inside the JSON values.")
                    }
                }
            }
        }

        internal fun buildGroqIdeasUserPrompt(
            category: String?,
            genre: String?,
            mood: String?,
            language: String,
            batchSeed: Int
        ): String {
            val base = FirebaseAiTextGenerator.buildIdeasPrompt(category, genre, mood, language, batchSeed)
            return buildString {
                appendLine(base.trim())
                appendLine()
                appendLine("Return a JSON object: {\"ideas\": [ ...5 items... ]}. Each item MUST include:")
                appendLine("category, title, summary, topic, genre, mood, tempo, instruments (array of 2-4 strings), vocalStyle, lyricsPreview, videoPrompt, videoTemplateName, bibleVerse (reference label only), targetStudio (one of AUDIO, LYRICS, VIDEO, MUSIC_VIDEO).")
            }
        }

        internal fun parseAvailableChatModels(rawJson: String): List<String> {
            val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
            val data = root.optJSONArray("data") ?: return emptyList()
            val rawIds = buildList {
                for (i in 0 until data.length()) {
                    val item = data.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    val active = item.optBoolean("active", true)
                    if (id.isNotBlank() && active && isTextChatModel(id)) {
                        add(id)
                    }
                }
            }.distinct()

            val preferredOrder = GroqModels.PREFERRED_CHAT_MODELS
            val preferred = preferredOrder.filter { rawIds.contains(it) }
            val others = rawIds.filterNot { preferredOrder.contains(it) }.sorted()
            return preferred + others
        }

        private fun isTextChatModel(id: String): Boolean {
            val lower = id.lowercase()
            return !lower.contains("whisper") &&
                !lower.contains("tts") &&
                !lower.contains("playai") &&
                !lower.contains("guard") &&
                !lower.contains("safeguard")
        }

        internal fun extractChatContentFromJsonResponse(rawJson: String): String {
            if (rawJson.isBlank()) {
                throw AiGenerationException(
                    message = "Groq AI returned an empty response. Please tap Retry.",
                    reason = AiFailureReason.UNKNOWN,
                    diagnosticCode = "GROQ_EMPTY_RESPONSE"
                )
            }
            val root = JSONObject(rawJson)
            val choices = root.optJSONArray("choices")
            if (choices == null || choices.length() == 0) {
                throw AiGenerationException(
                    message = "Groq AI returned no choices. Please tap Retry.",
                    reason = AiFailureReason.UNKNOWN,
                    diagnosticCode = "GROQ_NO_CHOICES"
                )
            }
            val message = choices.optJSONObject(0)?.optJSONObject("message")
            val content = message?.optString("content").orEmpty().trim()
            if (content.isBlank()) {
                throw AiGenerationException(
                    message = "Groq AI returned empty lyric content. Please tap Retry.",
                    reason = AiFailureReason.UNKNOWN,
                    diagnosticCode = "GROQ_EMPTY_CONTENT"
                )
            }
            return content
        }

        internal fun extractStreamDeltaText(dataPayload: String): String {
            val root = runCatching { JSONObject(dataPayload) }.getOrNull() ?: return ""
            val choices = root.optJSONArray("choices") ?: return ""
            if (choices.length() == 0) return ""
            val first = choices.optJSONObject(0) ?: return ""
            val delta = first.optJSONObject("delta") ?: first.optJSONObject("message") ?: return ""
            return delta.optString("content", "")
        }

        internal fun extractJsonObjectString(raw: String): String {
            val stripped = raw.trim()
                .replace(Regex("^```(?:json)?\\s*", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s*```$"), "")
                .trim()
            val startIdx = stripped.indexOf('{')
            val endIdx = stripped.lastIndexOf('}')
            return if (startIdx >= 0 && endIdx > startIdx) {
                stripped.substring(startIdx, endIdx + 1)
            } else {
                stripped
            }
        }

        private fun checkEmbeddedSseError(jsonLine: String, model: String, apiKey: String) {
            val obj = runCatching { JSONObject(jsonLine) }.getOrNull() ?: return
            if (!obj.has("error")) return
            val errObj = obj.optJSONObject("error")
            val errMsg = errObj?.optString("message").orEmpty()
            val errType = errObj?.optString("type").orEmpty()
            val status = when {
                errType.contains("rate_limit", ignoreCase = true) ||
                    errMsg.contains("rate limit", ignoreCase = true) -> 429
                errType.contains("invalid_request", ignoreCase = true) -> 400
                errType.contains("authentication", ignoreCase = true) -> 401
                else -> 500
            }
            throw mapGroqHttpFailure(
                statusCode = status,
                rawBody = jsonLine,
                retryAfterHeader = null,
                model = model,
                apiKey = apiKey
            )
        }

        internal fun mapGroqHttpFailure(
            statusCode: Int,
            rawBody: String,
            retryAfterHeader: String? = null,
            model: String = GroqModels.DEFAULT_MODEL,
            apiKey: String? = null
        ): AiGenerationException {
            val apiErrorMessage = runCatching {
                JSONObject(rawBody).optJSONObject("error")?.optString("message").orEmpty()
            }.getOrDefault("")
            val safeErrorMsg = GroqApiKeyStore.redactSensitiveKeys(
                apiErrorMessage.ifBlank { rawBody },
                apiKey
            ).take(160)
            val lower = safeErrorMsg.lowercase()

            return when (statusCode) {
                401 -> AiGenerationException(
                    message = "Invalid Groq API key (HTTP 401). Open Settings -> AI Provider to update your key, then tap Retry.",
                    reason = AiFailureReason.PERMISSION_OR_APP_CHECK,
                    httpStatus = 401,
                    diagnosticCode = "GROQ_INVALID_KEY"
                )
                403 -> AiGenerationException(
                    message = "Groq access forbidden (HTTP 403). Verify your API key permissions in Settings -> AI Provider and tap Retry.",
                    reason = AiFailureReason.PERMISSION_OR_APP_CHECK,
                    httpStatus = 403,
                    diagnosticCode = "GROQ_FORBIDDEN"
                )
                429 -> {
                    val waitHint = retryAfterHeader?.trim()?.toIntOrNull()?.let { sec ->
                        " Please wait ~${sec}s and tap Retry."
                    } ?: " Wait briefly and tap Retry."
                    AiGenerationException(
                        message = "Groq free-tier rate limit or account quota reached (HTTP 429).$waitHint",
                        reason = AiFailureReason.QUOTA_EXCEEDED,
                        httpStatus = 429,
                        diagnosticCode = "GROQ_RATE_LIMIT_429"
                    )
                }
                404 -> AiGenerationException(
                    message = "Selected Groq model '$model' is unavailable (HTTP 404). Open Settings -> AI Provider and tap Test Connection to pick an active model.",
                    reason = AiFailureReason.MODEL_UNAVAILABLE,
                    httpStatus = 404,
                    diagnosticCode = "GROQ_MODEL_UNAVAILABLE"
                )
                400 -> {
                    val isModelIssue = lower.contains("model") &&
                        (lower.contains("decommissioned") || lower.contains("not found") || lower.contains("does not exist"))
                    if (isModelIssue) {
                        AiGenerationException(
                            message = "Groq model '$model' is unavailable or deprecated (HTTP 400). Open Settings -> AI Provider and tap Test Connection.",
                            reason = AiFailureReason.MODEL_UNAVAILABLE,
                            httpStatus = 400,
                            diagnosticCode = "GROQ_MODEL_UNAVAILABLE"
                        )
                    } else {
                        val suffix = if (safeErrorMsg.isNotBlank()) " ($safeErrorMsg)" else ""
                        AiGenerationException(
                            message = "Groq rejected the request (HTTP 400)$suffix. Adjust your prompt and tap Retry.",
                            reason = AiFailureReason.UNKNOWN,
                            httpStatus = 400,
                            diagnosticCode = "GROQ_BAD_REQUEST_400"
                        )
                    }
                }
                in 500..599 -> AiGenerationException(
                    message = "Groq AI server temporarily unavailable (HTTP $statusCode). Please tap Retry.",
                    reason = AiFailureReason.UNKNOWN,
                    httpStatus = statusCode,
                    diagnosticCode = "GROQ_SERVER_ERROR_$statusCode"
                )
                else -> AiGenerationException(
                    message = "Groq AI request failed (HTTP $statusCode). Please tap Retry.",
                    reason = AiFailureReason.UNKNOWN,
                    httpStatus = statusCode,
                    diagnosticCode = "GROQ_HTTP_$statusCode"
                )
            }
        }

        internal fun mapGroqThrowable(
            error: Throwable,
            model: String = GroqModels.DEFAULT_MODEL,
            apiKey: String? = null
        ): AiGenerationException {
            if (error is AiGenerationException) return error
            val chain = generateSequence(error) { it.cause }.toList()
            val isNetwork = chain.any {
                it is UnknownHostException ||
                    it is SocketTimeoutException ||
                    it is ConnectException ||
                    it is TimeoutCancellationException ||
                    it is IOException
            }
            if (isNetwork) {
                return AiGenerationException(
                    message = "Network unavailable — Could not reach Groq AI (api.groq.com). Check your internet connection and tap Retry.",
                    reason = AiFailureReason.NETWORK_UNAVAILABLE,
                    cause = error,
                    diagnosticCode = "GROQ_NETWORK_ERROR"
                )
            }
            val safeDetail = GroqApiKeyStore.redactSensitiveKeys(error.message, apiKey).take(140)
            val detailSuffix = if (safeDetail.isNotBlank()) ": $safeDetail" else ""
            return AiGenerationException(
                message = "Groq AI generation failure ($model)$detailSuffix. Please tap Retry.",
                reason = AiFailureReason.UNKNOWN,
                cause = error,
                diagnosticCode = "GROQ_${error.javaClass.simpleName.uppercase()}"
            )
        }

        private fun logSafeFailure(
            operation: String,
            modelName: String,
            original: Throwable,
            mapped: AiGenerationException,
            apiKey: String?
        ) {
            val causeTypes = generateSequence(original) { it.cause }
                .joinToString(" -> ") { it.javaClass.simpleName }
            val safeMsg = GroqApiKeyStore.redactSensitiveKeys(original.message, apiKey).take(160)
            Log.e(
                TAG,
                "Groq AI failure op=$operation model=$modelName reason=${mapped.reason} " +
                    "code=${mapped.diagnosticCode} http=${mapped.httpStatus ?: "n/a"} " +
                    "chain=[$causeTypes] detail=\"$safeMsg\""
            )
        }

        private const val GROQ_LYRICS_JSON_SYSTEM_INSTRUCTION = """
You are an accomplished Christian Gospel songwriter and worship lyricist.
Write 100% original, complete, coherent, singable, biblically faithful song lyrics tailored strictly to the user's title, theme, genre, mood, language, tempo, instruments, and vocal style.
Focus on Jesus Christ, worship, biblical truth, prayer, faith, salvation, grace, repentance, revival, and testimonies.

STRICT RULES YOU MUST OBEY:
1. ORIGINALITY & COMPLETENESS:
   - Write fresh, meaningful, poetic lyrics with complete grammatical sentences.
   - Never copy existing published songs. Never write placeholder filler, random words, or incomplete lines.
   - Never repeat Verse 1 as Verse 2. Each verse must advance the song's message.
   - Include rich Verse 1, Chorus, Verse 2, Bridge, Final Chorus, and Outro (plus Intro/Pre-Chorus where appropriate).
   - Do not repeat the song title mindlessly inside unrelated verse lines, and do not duplicate identical chorus blocks back-to-back.
2. STRICT GENRE CONTROL:
   - Write exclusively in the SINGLE requested genre. Never mix or blend other genres unless the user explicitly enters a fusion genre.
3. STRICT LANGUAGE FIDELITY:
   - English: write completely in natural, rich English.
   - Twi / Akan: authentic, idiomatic Ghanaian Asante Twi Gospel worship expressions with proper orthography (ɛ, ɔ).
   - Mixed English + Twi: weave natural English and Asante Twi according to the per-section language plan.
   - Ga / Ewe: write naturally and idiomatically in the requested Ghanaian language (Ga or Ewe Gospel worship).
4. ZERO PROMPT ECHOING & ZERO COMMENTARY:
   - NEVER repeat prompt instructions, metadata labels, studio names, or conversational commentary.
   - NEVER invent fake Bible quotes inside lyrics.
5. OUTPUT JSON ONLY:
   - Return one valid JSON object with keys: title, intro, verse1, preChorus, chorus, verse2, bridge, finalChorus, outro, and optional cues (array of {startSec, endSec, section, english, twi} when bilingual/Twi is chosen).
   - Keep JSON values clean without bracket headers like [Verse 1].
"""

        private const val GROQ_STREAMING_LYRICS_SYSTEM_INSTRUCTION = """
You are an accomplished Christian Gospel songwriter and worship lyricist.
Write 100% original, complete, coherent, singable, biblically faithful song lyrics tailored strictly to the user's title, theme, genre, mood, language, tempo, instruments, and vocal style.
Focus on Jesus Christ, worship, biblical truth, prayer, faith, salvation, grace, repentance, revival, and testimonies.

STRICT RULES YOU MUST OBEY:
1. Write ONLY in the single requested genre (do not mix genres unless fusion is requested) and strictly in the requested language (English, Twi, Akan, Ga, Ewe, or Mixed English + Twi).
2. Verse 1 and Verse 2 MUST be completely different and meaningful. Never duplicate verses, never repeat chorus blocks back-to-back, and never insert unfinished lines.
3. NEVER include prompt instructions, field labels (Genre:, Mood:, Language:, Theme:), app names, disclaimers, or conversational notes anywhere in the output.
4. NEVER invent fake Bible quotations inside the lyrics.
5. Output ONLY clean formatted song lyrics as plain text (NO JSON, NO markdown fences, NO commentary) using this structure:
Title: <Song Title>

[Intro] (optional)
...

[Verse 1]
...

[Pre-Chorus] (optional)
...

[Chorus]
...

[Verse 2]
...

[Bridge]
...

[Final Chorus]
...

[Outro]
...
"""

        private const val GROQ_IDEAS_JSON_SYSTEM_INSTRUCTION = """
You are a creative Gospel music and Christian video producer for Word & Light AI STUDIO.
Generate exactly 5 distinct, practical, spiritually grounded Gospel creative ideas in the requested language (English, Twi, Mixed English + Twi, Akan, Ga, or Ewe).
Respect these category-to-targetStudio mappings:
- "Lyrics Ideas" -> targetStudio = "LYRICS"
- "Christian Video Ideas" -> targetStudio = "VIDEO"
- "Music Video Ideas" -> targetStudio = "MUSIC_VIDEO"
- "Song Ideas", "Music Style Ideas", "Gospel Worship Ideas", "Praise and Reggae Ideas" -> targetStudio = "AUDIO"
Never invent fake Bible quotations; provide only a valid book/chapter:verse reference label in bibleVerse (e.g., Psalm 23:1 or Romans 12:12).
Return ONLY valid JSON: {"ideas": [ ...5 idea objects... ]}.
"""
    }
}
