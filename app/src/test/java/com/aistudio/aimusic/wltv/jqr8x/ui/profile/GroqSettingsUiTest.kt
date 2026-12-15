package com.aistudio.aimusic.wltv.jqr8x.ui.profile

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.aistudio.aimusic.wltv.jqr8x.data.ai.AiFailureReason
import com.aistudio.aimusic.wltv.jqr8x.data.ai.AiGenerationException
import com.aistudio.aimusic.wltv.jqr8x.data.ai.AiIdeasResult
import com.aistudio.aimusic.wltv.jqr8x.data.ai.AiLyricsRequest
import com.aistudio.aimusic.wltv.jqr8x.data.ai.AiLyricsResult
import com.aistudio.aimusic.wltv.jqr8x.data.ai.AiTextGenerator
import com.aistudio.aimusic.wltv.jqr8x.data.ai.GroqApiKeyStore
import com.aistudio.aimusic.wltv.jqr8x.data.ai.GroqConnectionInfo
import com.aistudio.aimusic.wltv.jqr8x.data.ai.GroqModels
import com.aistudio.aimusic.wltv.jqr8x.data.repository.MusicRepository
import com.aistudio.aimusic.wltv.jqr8x.ui.create.AiLyricsGeneratorScreen
import com.aistudio.aimusic.wltv.jqr8x.ui.theme.WordAndLightTheme
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GroqSettingsUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var firestore: FirebaseFirestore
    private lateinit var auth: FirebaseAuth

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val app = FirebaseApp.getApps(context).firstOrNull { it.name == "groq-settings-ui-test" }
            ?: FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setApplicationId("com.aistudio.aimusic.wltv.jqr8x")
                    .setProjectId("demo-no-project")
                    .setApiKey("fake-api-key")
                    .build(),
                "groq-settings-ui-test"
            ).also { initialized ->
                val db = FirebaseFirestore.getInstance(
                    initialized,
                    "ai-studio-android-wordligh-6c38febb-2572-4fb1-840d-e10fc09376b8"
                )
                db.firestoreSettings = FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                    .build()
            }
        firestore = FirebaseFirestore.getInstance(
            app,
            "ai-studio-android-wordligh-6c38febb-2572-4fb1-840d-e10fc09376b8"
        )
        auth = FirebaseAuth.getInstance(app)
        auth.signOut()
    }

    @Test
    fun settingsScreen_groqAiProvider_supportsSaveUpdateTestAndRemoveKey() {
        val prefsName = "groq_ui_test_prefs"
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val keyStore = GroqApiKeyStore(context, prefsName = prefsName)
        val repository = MusicRepository(firestore, auth)

        val firstKey = "gsk_firstKeyValue1234567890"
        val updatedKey = "gsk_updatedKeyValue987654321"
        var connectionTested = false

        composeRule.setContent {
            WordAndLightTheme {
                SettingsScreen(
                    onNavigateBack = {},
                    onNavigateToEditProfile = {},
                    repositoryOverride = repository,
                    groqKeyStoreOverride = keyStore,
                    groqTestConnectionOverride = {
                        connectionTested = true
                        keyStore.saveDiscoveredModels(
                            listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant"),
                            preferredModel = "llama-3.3-70b-versatile"
                        )
                        Result.success(
                            GroqConnectionInfo(
                                activeModel = "llama-3.3-70b-versatile",
                                availableModels = listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant")
                            )
                        )
                    }
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Open Groq AI Provider section in Settings
        composeRule.onNodeWithTag("settings_ai_provider_item")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("groq_settings_dialog").assertIsDisplayed()

        // 2. Save Key
        composeRule.onNodeWithTag("groq_api_key_input").performTextInput(firstKey)
        composeRule.onNodeWithTag("groq_save_key_button").performClick()
        composeRule.waitForIdle()

        assertEquals(firstKey, keyStore.getApiKeyOrNull())
        composeRule.onNodeWithTag("groq_settings_feedback")
            .performScrollTo()
            .assertTextContains("saved securely", substring = true)

        // 3. Test Connection
        composeRule.onNodeWithTag("groq_test_connection_button").performClick()
        composeRule.waitForIdle()
        assertTrue(connectionTested)
        composeRule.onNodeWithTag("groq_settings_feedback")
            .performScrollTo()
            .assertTextContains("llama-3.3-70b-versatile", substring = true)

        // 4. Update Key
        composeRule.onNodeWithTag("groq_api_key_input").performTextInput(updatedKey)
        composeRule.onNodeWithTag("groq_save_key_button").performClick()
        composeRule.waitForIdle()
        assertEquals(updatedKey, keyStore.getApiKeyOrNull())
        composeRule.onNodeWithTag("groq_settings_feedback")
            .performScrollTo()
            .assertTextContains("updated securely", substring = true)

        // 5. Remove Key
        composeRule.onNodeWithTag("groq_remove_key_button").performClick()
        composeRule.waitForIdle()
        assertNull(keyStore.getApiKeyOrNull())
        assertFalse(keyStore.currentConfig().hasKey)
        composeRule.onNodeWithTag("groq_settings_feedback")
            .performScrollTo()
            .assertTextContains("removed", substring = true)
    }

    @Test
    fun songwriterScreen_missingGroqKey_offersOpenAiSettingsButton() {
        val missingKeyGen = object : AiTextGenerator {
            override val providerName: String = "Groq AI"
            override val modelName: String = GroqModels.DEFAULT_MODEL

            override suspend fun generateLyrics(request: AiLyricsRequest): AiLyricsResult {
                throw AiGenerationException(
                    message = "Groq API key not configured. Open Settings -> AI Provider to save your free Groq API key, then tap Retry.",
                    reason = AiFailureReason.PERMISSION_OR_APP_CHECK,
                    diagnosticCode = "GROQ_KEY_MISSING"
                )
            }

            override suspend fun generateIdeas(
                category: String?,
                genre: String?,
                mood: String?,
                language: String,
                batchSeed: Int
            ): AiIdeasResult = AiIdeasResult(emptyList(), modelName, isDemo = false)
        }
        val repo = MusicRepository(firestore, auth, missingKeyGen)
        var settingsOpened = false

        composeRule.setContent {
            WordAndLightTheme {
                AiLyricsGeneratorScreen(
                    onNavigateBack = {},
                    onOpenAiSettings = { settingsOpened = true },
                    repositoryOverride = repo
                )
            }
        }

        composeRule.onNodeWithTag("lyrics_screen_mode_pill").assertTextContains("GROQ AI")
        composeRule.onNodeWithTag("lyrics_gen_title_input")
            .performScrollTo()
            .performTextInput("Light of Zion")
        composeRule.onNodeWithTag("lyrics_gen_submit_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lyrics_gen_error_headline")
            .performScrollTo()
            .assertTextContains("Groq API Key Required")
        composeRule.onNodeWithTag("lyrics_gen_open_settings_button")
            .performScrollTo()
            .performClick()
        assertTrue(settingsOpened)
    }
}
