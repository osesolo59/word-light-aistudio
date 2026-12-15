package com.aistudio.aimusic.wltv.jqr8x.data.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.aistudio.aimusic.wltv.jqr8x.ui.create.isGroqKeyActionableError
import com.aistudio.aimusic.wltv.jqr8x.ui.create.lyricsErrorHeadline
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Timeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GroqAiTextServiceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        GroqApiKeyStore.resetInstanceForTest()
    }

    private fun fakeCallFactory(
        handler: (Request) -> Response
    ): Call.Factory = Call.Factory { request ->
        object : Call {
            @Volatile private var canceled = false
            @Volatile private var executed = false

            override fun request(): Request = request
            override fun execute(): Response {
                executed = true
                return handler(request)
            }

            override fun enqueue(responseCallback: Callback) {
                executed = true
                try {
                    responseCallback.onResponse(this, handler(request))
                } catch (e: IOException) {
                    responseCallback.onFailure(this, e)
                }
            }

            override fun cancel() {
                canceled = true
            }

            override fun isExecuted(): Boolean = executed
            override fun isCanceled(): Boolean = canceled
            override fun clone(): Call = fakeCallFactory(handler).newCall(request)
            override fun timeout(): Timeout = Timeout.NONE
        }
    }

    private fun jsonResponse(
        request: Request,
        code: Int,
        body: String,
        headers: Map<String, String> = emptyMap()
    ): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
    }

    private fun sseResponse(request: Request, ssePayload: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "text/event-stream")
            .body(ssePayload.toResponseBody("text/event-stream; charset=utf-8".toMediaType()))
            .build()

    private fun readRequestBody(request: Request): String {
        val buf = Buffer()
        request.body?.writeTo(buf)
        return buf.readUtf8()
    }

    @Test
    fun keyStore_savesUpdatesRemovesEncryptedKey_withoutPlaintextLeak() {
        val prefsName = "test_groq_store_prefs"
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val store = GroqApiKeyStore(context, prefsName = prefsName)
        assertFalse(store.currentConfig().hasKey)
        assertNull(store.getApiKeyOrNull())

        val rawKey = "gsk_exampleSecretKey1234567890abcd"
        store.saveOrUpdateKey("  Bearer $rawKey  ")
        assertTrue(store.currentConfig().hasKey)
        assertEquals(rawKey, store.getApiKeyOrNull())
        assertTrue(store.currentConfig().maskedKey.startsWith("gsk_"))
        assertTrue(store.currentConfig().maskedKey.endsWith("abcd"))
        assertFalse(store.currentConfig().maskedKey.contains("SecretKey"))

        // Verify SharedPreferences ciphertext never contains plaintext key
        val rawPrefsValues = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .all.values.joinToString(" ")
        assertFalse(rawPrefsValues.contains(rawKey))

        // Update key
        val updatedKey = "gsk_rotatedSecretKey9988776655wxyz"
        store.saveOrUpdateKey(updatedKey)
        assertEquals(updatedKey, store.getApiKeyOrNull())
        assertNotEquals(rawKey, store.getApiKeyOrNull())
        assertTrue(store.currentConfig().maskedKey.endsWith("wxyz"))

        // Remove key
        store.removeKey()
        assertFalse(store.currentConfig().hasKey)
        assertEquals("", store.currentConfig().maskedKey)
        assertNull(store.getApiKeyOrNull())
    }

    @Test(expected = SecurityException::class)
    fun keyStore_failsClosedWhenKeystoreUnavailableOnRealDevice() {
        val store = GroqApiKeyStore(
            context = context,
            prefsName = "test_groq_fail_closed",
            keystoreAvailabilityCheck = { false },
            allowRobolectricTestCipher = false
        )
        store.saveOrUpdateKey("gsk_shouldNeverBeStoredInPlaintext1234")
    }

    @Test
    fun testConnection_discoversAvailableChatModels_andVerifiesBearerHeader() = runBlocking {
        val store = GroqApiKeyStore(context, prefsName = "test_groq_models_prefs")
        val secretKey = "gsk_testConnectionKey1234567890"
        store.saveOrUpdateKey(secretKey)

        var capturedUrl = ""
        var capturedAuth = ""
        val modelsPayload = JSONObject().put(
            "data",
            JSONArray().apply {
                put(JSONObject().put("id", "whisper-large-v3").put("active", true))
                put(JSONObject().put("id", "llama-3.1-8b-instant").put("active", true))
                put(JSONObject().put("id", "llama-3.3-70b-versatile").put("active", true))
            }
        ).toString()

        val generator = GroqAiTextGenerator(
            keyStore = store,
            callFactory = fakeCallFactory { req ->
                capturedUrl = req.url.toString()
                capturedAuth = req.header("Authorization").orEmpty()
                jsonResponse(req, 200, modelsPayload)
            }
        )

        val result = generator.testConnectionAndDiscoverModels()
        assertTrue(result.isSuccess)
        assertEquals(GroqModels.MODELS_URL, capturedUrl)
        assertEquals("Bearer $secretKey", capturedAuth)
        val info = result.getOrThrow()
        assertEquals("llama-3.3-70b-versatile", info.activeModel)
        assertEquals(listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant"), info.availableModels)
        assertEquals(info.availableModels, store.currentConfig().availableModels)
    }

    @Test
    fun generateLyrics_englishGospelSong_sendsFullPromptAndReturnsAllSections() = runBlocking {
        val secretKey = "gsk_englishGospelTestKey12345678"
        var capturedEndpoint = ""
        var capturedPayloadJson: JSONObject? = null

        val groqChatJson = JSONObject().put(
            "choices",
            JSONArray().put(
                JSONObject().put(
                    "message",
                    JSONObject().put(
                        "content",
                        JSONObject().apply {
                            put("title", "Rivers of Living Grace")
                            put("verse1", "Jesus, You stepped into our deepest night\nTurning our ashes to morning light")
                            put("chorus", "Holy, holy, Jesus our King\nOf Your salvation forever we sing")
                            put("verse2", "Mercy has broken the chains of fear\nBy faith we stand knowing You are near")
                            put("bridge", "Revive our hearts by Your Spirit and Word\nLet every prayer across nations be heard")
                            put("finalChorus", "Holy, holy, Jesus our Redeemer and Friend\nYour grace endures without an end")
                            put("outro", "Amen, Amen, all glory to Jesus our Lord")
                        }.toString()
                    )
                )
            )
        ).toString()

        val generator = GroqAiTextGenerator(
            apiKeyProvider = { secretKey },
            modelProvider = { GroqModels.DEFAULT_MODEL },
            callFactory = fakeCallFactory { req ->
                capturedEndpoint = req.url.toString()
                capturedPayloadJson = JSONObject(readRequestBody(req))
                jsonResponse(req, 200, groqChatJson)
            }
        )

        val request = AiLyricsRequest(
            title = "Rivers of Living Grace",
            topic = "Salvation, repentance, and revival in Jesus Christ",
            genre = "Gospel Worship",
            mood = "Reverent",
            language = "English"
        )
        val result = generator.generateLyrics(request)

        assertEquals(GroqModels.CHAT_COMPLETIONS_URL, capturedEndpoint)
        assertEquals("llama-3.3-70b-versatile", capturedPayloadJson?.getString("model"))
        val userMessage = capturedPayloadJson!!.getJSONArray("messages").getJSONObject(1).getString("content")
        assertTrue(userMessage.contains("Rivers of Living Grace"))
        assertTrue(userMessage.contains("Gospel Worship"))
        assertTrue(userMessage.contains("English"))
        assertTrue(userMessage.contains("Jesus Christ"))

        assertFalse(result.isDemo)
        assertEquals("llama-3.3-70b-versatile", result.modelName)
        assertTrue(result.lyrics.contains("[Verse 1]"))
        assertTrue(result.lyrics.contains("[Chorus]"))
        assertTrue(result.lyrics.contains("[Verse 2]"))
        assertTrue(result.lyrics.contains("[Bridge]"))
        assertTrue(result.lyrics.contains("[Final Chorus]"))
        assertTrue(result.lyrics.contains("[Outro]"))
        assertTrue(result.lyrics.contains("Jesus, You stepped into our deepest night"))
    }

    @Test
    fun generateLyrics_twiGospel_generatesAuthenticTwiSongAndCues() = runBlocking {
        val twiChatJson = JSONObject().put(
            "choices",
            JSONArray().put(
                JSONObject().put(
                    "message",
                    JSONObject().put(
                        "content",
                        JSONObject().apply {
                            put("title", "Yesu Ne Yɛn Hann")
                            put("verse1", "Awurade Yesu, Wo ne yɛn gyefoɔ\nWo dom ne Wo nokware hyerɛn daa")
                            put("chorus", "Ayeyi nka Wo din, Yesu Kristo\nYɛbɛsom Wo kɔsi daapem")
                            put("verse2", "Yɛn mpaebɔ foro kɔ soro ma Wo\nWode asomdwoeɛ ma yɛn kra")
                            put("bridge", "Honhom Kronkron, sɔ yɛn mu foforɔ")
                            put("finalChorus", "Ayeyi ne anuonyam nka Wo din daa")
                            put("outro", "Amen, Amen, Awurade Yesu yɛ kɛse")
                        }.toString()
                    )
                )
            )
        ).toString()

        var capturedUserMsg = ""
        val generator = GroqAiTextGenerator(
            apiKeyProvider = { "gsk_twiTestKey1234567890" },
            callFactory = fakeCallFactory { req ->
                capturedUserMsg = JSONObject(readRequestBody(req))
                    .getJSONArray("messages").getJSONObject(1).getString("content")
                jsonResponse(req, 200, twiChatJson)
            }
        )

        val result = generator.generateLyrics(
            AiLyricsRequest(
                title = "Yesu Ne Yɛn Hann",
                topic = "Praise and faith in Jesus Christ",
                genre = "Ghanaian Gospel",
                mood = "Joyful",
                language = "Twi"
            )
        )

        assertTrue(capturedUserMsg.contains("Language (write strictly in this language): Twi"))
        assertFalse(result.isDemo)
        assertTrue(result.lyrics.contains("Awurade Yesu"))
        assertTrue(result.lyrics.contains("[Verse 2]"))
        assertTrue(result.captionCues.isNotEmpty())
    }

    @Test
    fun generateLyricsStream_readsSseChunksAndCompletes() = runBlocking {
        val sseBody = listOf(
            """data: {"choices":[{"delta":{"content":"Title: Grace Abounds\n\n[Verse 1]\nJesus walks beside us\n"}}]}""",
            """data: {"choices":[{"delta":{"content":"\n[Chorus]\nEvery heart sings hallelujah\n\n[Verse 2]\nMorning mercy greets the soul\n\n[Bridge]\nFaith rises strong\n\n[Outro]\nAmen"}}]}""",
            "data: [DONE]"
        ).joinToString("\n\n") + "\n"

        val generator = GroqAiTextGenerator(
            apiKeyProvider = { "gsk_streamKey1234567890" },
            callFactory = fakeCallFactory { req -> sseResponse(req, sseBody) }
        )

        val events = generator.generateLyricsStream(
            AiLyricsRequest(
                title = "Grace Abounds",
                topic = "Faith and grace",
                genre = "Contemporary Worship",
                mood = "Uplifting",
                language = "English"
            )
        ).toList()

        assertTrue(events.any { it is LyricsStreamEvent.Chunk })
        val completed = events.filterIsInstance<LyricsStreamEvent.Completed>().single()
        assertFalse(completed.result.isDemo)
        assertTrue(completed.result.lyrics.contains("[Verse 1]"))
        assertTrue(completed.result.lyrics.contains("[Outro]"))
    }

    @Test
    fun generateIdeas_viaGroq_parsesFiveGospelIdeas() = runBlocking {
        val ideasArray = JSONArray()
        for (i in 1..5) {
            ideasArray.put(
                JSONObject().apply {
                    put("category", "Song Ideas")
                    put("title", "Gospel Light $i")
                    put("summary", "Worship anthem celebrating Jesus' grace #$i.")
                    put("topic", "Faith and salvation #$i")
                    put("genre", "Gospel")
                    put("mood", "Uplifting")
                    put("tempo", "Moderate (95 BPM)")
                    put("instruments", JSONArray().put("Piano").put("Choir"))
                    put("vocalStyle", "Gospel Choir")
                    put("lyricsPreview", "[Chorus]\nShine on us Lord")
                    put("videoPrompt", "Warm sunrise over worship sanctuary")
                    put("videoTemplateName", "Sunlight Over Cross")
                    put("bibleVerse", "John 8:12")
                    put("targetStudio", "AUDIO")
                }
            )
        }
        val chatJson = JSONObject().put(
            "choices",
            JSONArray().put(
                JSONObject().put(
                    "message",
                    JSONObject().put("content", JSONObject().put("ideas", ideasArray).toString())
                )
            )
        ).toString()

        val generator = GroqAiTextGenerator(
            apiKeyProvider = { "gsk_ideasTestKey1234567890" },
            callFactory = fakeCallFactory { req -> jsonResponse(req, 200, chatJson) }
        )

        val ideasResult = generator.generateIdeas(
            category = "Song Ideas",
            genre = "Gospel",
            mood = "Uplifting",
            language = "English",
            batchSeed = 2
        )

        assertFalse(ideasResult.isDemo)
        assertEquals(GroqModels.DEFAULT_MODEL, ideasResult.modelName)
        assertEquals(5, ideasResult.ideas.size)
        assertEquals("Gospel Light 1", ideasResult.ideas.first().title)
    }

    @Test
    fun invalidApiKey401_redactsSecretKeyAndMapsToActionableError() = runBlocking {
        val leakedKey = "gsk_superSecretDoNotLeak123456789"
        val errBody = JSONObject().put(
            "error",
            JSONObject().put("message", "Invalid API Key provided: $leakedKey")
        ).toString()

        val generator = GroqAiTextGenerator(
            apiKeyProvider = { leakedKey },
            callFactory = fakeCallFactory { req -> jsonResponse(req, 401, errBody) }
        )

        var thrown: AiGenerationException? = null
        try {
            generator.generateLyrics(AiLyricsRequest(topic = "Grace", language = "English"))
        } catch (e: AiGenerationException) {
            thrown = e
        }

        assertEquals("GROQ_INVALID_KEY", thrown?.diagnosticCode)
        assertEquals(401, thrown?.httpStatus)
        assertEquals(AiFailureReason.PERMISSION_OR_APP_CHECK, thrown?.reason)
        assertEquals("Invalid Groq API Key", lyricsErrorHeadline(thrown?.reason, thrown?.diagnosticCode.orEmpty()))
        assertTrue(isGroqKeyActionableError(thrown?.diagnosticCode.orEmpty()))
        assertFalse("Secret key must never appear in error message", thrown?.message?.contains(leakedKey) == true)
        assertFalse("gsk_ pattern must never appear in error message", thrown?.message?.contains("gsk_") == true)
    }

    @Test
    fun rateLimit429_mapsToQuotaExceededWithRetryAfterHint() = runBlocking {
        val errBody = JSONObject().put(
            "error",
            JSONObject().put("message", "Rate limit reached for model llama-3.3-70b-versatile")
        ).toString()

        val generator = GroqAiTextGenerator(
            apiKeyProvider = { "gsk_rateLimitKey1234567890" },
            callFactory = fakeCallFactory { req ->
                jsonResponse(req, 429, errBody, headers = mapOf("Retry-After" to "12"))
            }
        )

        var thrown: AiGenerationException? = null
        try {
            generator.generateLyrics(AiLyricsRequest(topic = "Grace", language = "English"))
        } catch (e: AiGenerationException) {
            thrown = e
        }

        assertEquals("GROQ_RATE_LIMIT_429", thrown?.diagnosticCode)
        assertEquals(429, thrown?.httpStatus)
        assertEquals(AiFailureReason.QUOTA_EXCEEDED, thrown?.reason)
        assertEquals("Groq Rate Limit Reached", lyricsErrorHeadline(thrown?.reason, thrown?.diagnosticCode.orEmpty()))
        assertTrue(thrown?.message?.contains("12s") == true)
        assertTrue(thrown?.message?.contains("Retry") == true)
    }

    @Test
    fun missingApiKey_returnsKeyMissingAndNeverFakesLyrics() = runBlocking {
        val generator = GroqAiTextGenerator(
            apiKeyProvider = { null },
            callFactory = fakeCallFactory { error("Network must not be called without key") }
        )

        var thrown: AiGenerationException? = null
        try {
            generator.generateLyrics(AiLyricsRequest(topic = "Revival", language = "English"))
        } catch (e: AiGenerationException) {
            thrown = e
        }

        assertEquals("GROQ_KEY_MISSING", thrown?.diagnosticCode)
        assertEquals("Groq API Key Required", lyricsErrorHeadline(thrown?.reason, thrown?.diagnosticCode.orEmpty()))
        assertTrue(isGroqKeyActionableError(thrown?.diagnosticCode.orEmpty()))
    }

    @Test
    fun networkFailureAndServerError_mapCleanlyWithRetry() = runBlocking {
        val networkGen = GroqAiTextGenerator(
            apiKeyProvider = { "gsk_netTestKey1234567890" },
            callFactory = fakeCallFactory { throw UnknownHostException("api.groq.com") }
        )

        var netErr: AiGenerationException? = null
        try {
            networkGen.generateLyrics(AiLyricsRequest(topic = "Faith"))
        } catch (e: AiGenerationException) {
            netErr = e
        }
        assertEquals("GROQ_NETWORK_ERROR", netErr?.diagnosticCode)
        assertEquals(AiFailureReason.NETWORK_UNAVAILABLE, netErr?.reason)

        val serverGen = GroqAiTextGenerator(
            apiKeyProvider = { "gsk_serverErrKey1234567890" },
            callFactory = fakeCallFactory { req ->
                jsonResponse(req, 503, """{"error":{"message":"Service temporarily unavailable"}}""")
            }
        )
        var srvErr: AiGenerationException? = null
        try {
            serverGen.generateLyrics(AiLyricsRequest(topic = "Faith"))
        } catch (e: AiGenerationException) {
            srvErr = e
        }
        assertEquals("GROQ_SERVER_ERROR_503", srvErr?.diagnosticCode)
        assertTrue(srvErr?.message?.contains("Retry") == true)
    }
}
