package com.aistudio.aimusic.wltv.jqr8x.data.ai

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.aistudio.aimusic.wltv.jqr8x.data.model.Song
import com.aistudio.aimusic.wltv.jqr8x.data.repository.MusicRepository
import com.aistudio.aimusic.wltv.jqr8x.ui.create.CreateScreen
import com.aistudio.aimusic.wltv.jqr8x.ui.home.HomeScreen
import com.aistudio.aimusic.wltv.jqr8x.ui.library.SongActionBottomSheet
import com.aistudio.aimusic.wltv.jqr8x.ui.player.LocalMusicPlayer
import com.aistudio.aimusic.wltv.jqr8x.ui.player.MusicPlayerManager
import com.aistudio.aimusic.wltv.jqr8x.ui.profile.SettingsScreen
import com.aistudio.aimusic.wltv.jqr8x.ui.theme.WordAndLightTheme
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiMusicGenerationPipelineTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var firestore: FirebaseFirestore
    private lateinit var auth: FirebaseAuth

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val app = FirebaseApp.getApps(context).firstOrNull { it.name == "music-pipeline-test-app" }
            ?: FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setApplicationId("com.aistudio.aimusic.wltv.jqr8x")
                    .setProjectId("demo-no-project")
                    .setApiKey("fake-api-key")
                    .build(),
                "music-pipeline-test-app"
            ).also { initialized ->
                val db = FirebaseFirestore.getInstance(
                    initialized,
                    "ai-studio-android-wordligh-5ca335cd-2f1f-497a-b7bb-2021e1d6149e"
                )
                db.firestoreSettings = FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                    .build()
            }
        firestore = FirebaseFirestore.getInstance(
            app,
            "ai-studio-android-wordligh-5ca335cd-2f1f-497a-b7bb-2021e1d6149e"
        )
        auth = FirebaseAuth.getInstance(app)
        auth.signOut()
    }

    @Test
    fun musicAudioPolicy_blocksSpokenExoPlayerSamplesAndBlankUrls_allowsRealMusicalTracks() {
        assertTrue(MusicAudioPolicy.isSpokenOrInvalidSongAudio(""))
        assertTrue(MusicAudioPolicy.isSpokenOrInvalidSongAudio("   "))
        assertTrue(
            MusicAudioPolicy.isSpokenOrInvalidSongAudio(
                "https://storage.googleapis.com/exoplayer-test-media-0/play.mp3"
            )
        )
        assertTrue(
            MusicAudioPolicy.isSpokenOrInvalidSongAudio(
                "https://storage.googleapis.com/exoplayer-test-media-0/babylon.mp3"
            )
        )
        assertFalse(MusicAudioPolicy.isPlayableMusicalAudio("https://storage.googleapis.com/exoplayer-test-media-0/play.mp3"))

        assertFalse(MusicAudioPolicy.isSpokenOrInvalidSongAudio("file:///data/user/0/sample_pad.wav"))
        assertTrue(MusicAudioPolicy.isPlayableMusicalAudio("file:///data/user/0/sample_pad.wav"))
        assertTrue(MusicAudioPolicy.isPlayableMusicalAudio("https://example.com/audio/gospel_choir.mp3"))
    }

    @Test
    fun defaultRepository_doesNotGenerateFakeOrSpokenAudio_andReportsExactUnavailableMessage() = runBlocking {
        val repository = MusicRepository(firestore, auth)
        assertFalse(repository.isMusicGenerationAvailable())

        try {
            repository.generateMusicViaBackend(
                title = "Mawu Nyo",
                prompt = "Joyful Highlife Gospel praise",
                lyrics = "[Verse 1]\nOnyame ye",
                genre = "Highlife Gospel",
                modelId = "default",
                taskId = "task_1",
                language = "Twi"
            )
            fail("Expected MusicGenerationUnavailableException")
        } catch (e: MusicGenerationUnavailableException) {
            assertEquals(MusicAudioPolicy.UNAVAILABLE_MESSAGE, e.message)
        }
    }

    @Test
    fun repository_rejectsEngineReturningSpokenDemoAudioOrNoMusicalContent() = runBlocking {
        val spokenUrlEngine = object : AiMusicGenerator {
            override val isAvailable: Boolean = true
            override val engineName: String = "BrokenDemo"
            override suspend fun generateMusic(request: MusicGenerationRequest): MusicGenerationResult {
                return MusicGenerationResult(
                    audioUrl = "https://storage.googleapis.com/exoplayer-test-media-0/play.mp3",
                    hasSungVocals = true,
                    hasInstrumentalAccompaniment = true,
                    engineName = engineName
                )
            }
        }
        val repoWithSpokenUrl = MusicRepository(firestore, auth, aiMusicGenerator = spokenUrlEngine)
        try {
            repoWithSpokenUrl.generateMusicViaBackend(
                title = "Broken",
                prompt = "Gospel",
                lyrics = "Praise the Lord",
                genre = "Gospel",
                modelId = "broken",
                taskId = "task_broken_url"
            )
            fail("Expected MusicRepository to block spoken ExoPlayer play.mp3 URL")
        } catch (e: MusicGenerationUnavailableException) {
            assertEquals(MusicAudioPolicy.UNAVAILABLE_MESSAGE, e.message)
        }

        val noMusicEngine = object : AiMusicGenerator {
            override val isAvailable: Boolean = true
            override val engineName: String = "SpeechOnly"
            override suspend fun generateMusic(request: MusicGenerationRequest): MusicGenerationResult {
                return MusicGenerationResult(
                    audioUrl = "https://example.com/spoken_tts.mp3",
                    hasSungVocals = false,
                    hasInstrumentalAccompaniment = false,
                    engineName = engineName
                )
            }
        }
        val repoNoMusic = MusicRepository(firestore, auth, aiMusicGenerator = noMusicEngine)
        try {
            repoNoMusic.generateMusicViaBackend(
                title = "Spoken",
                prompt = "Gospel",
                lyrics = "Praise",
                genre = "Gospel",
                modelId = "tts",
                taskId = "task_no_music"
            )
            fail("Expected MusicRepository to reject non-musical audio")
        } catch (e: MusicGenerationUnavailableException) {
            assertEquals(MusicAudioPolicy.UNAVAILABLE_MESSAGE, e.message)
        }
    }

    @Test
    fun musicPlayerManager_blocksSpokenDemoPlaybackAndQueueing() {
        val manager = MusicPlayerManager(context = context, connectController = false)
        manager.playSong("https://storage.googleapis.com/exoplayer-test-media-0/play.mp3", "Spoken Clip")
        assertNull(manager.currentSongTitle.value)
        assertFalse(manager.isPlaying.value)
        assertEquals(MusicAudioPolicy.UNAVAILABLE_MESSAGE, manager.playbackError.value)

        manager.clearPlaybackError()
        manager.addToQueue("https://storage.googleapis.com/exoplayer-test-media-0/babylon.mp3", "Babylon Spoken")
        assertTrue(manager.queueTitles.value.isEmpty())
        assertEquals(MusicAudioPolicy.UNAVAILABLE_MESSAGE, manager.playbackError.value)
        manager.release()
    }

    @Test
    fun createScreen_displaysRequiredGenresLanguagesAndExactUnavailableDialogPreservingLyrics() {
        val repository = MusicRepository(firestore, auth)

        composeRule.setContent {
            WordAndLightTheme {
                CreateScreen(
                    onNavigateToLibrary = {},
                    repositoryOverride = repository
                )
            }
        }
        composeRule.waitForIdle()

        // Verify required genres, Ghanaian/English languages, and vocal styles exist in Simple mode
        listOf(
            "genre_chip_gospel",
            "genre_chip_worship",
            "genre_chip_african_gospel",
            "genre_chip_ghanaian_highlife_gospel",
            "genre_chip_highlife_gospel",
            "genre_chip_reggae_gospel",
            "genre_chip_afro_gospel",
            "genre_chip_instrumental_worship",
            "language_chip_english",
            "language_chip_twi",
            "language_chip_akan",
            "language_chip_ga",
            "language_chip_ewe",
            "vocal_chip_solo_male",
            "vocal_chip_solo_female",
            "vocal_chip_duet",
            "vocal_chip_gospel_choir"
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }

        // Switch to Custom mode, enter lyrics, attempt song generation -> exact unavailable dialog appears
        composeRule.onNodeWithTag("create_tab_custom").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_title_input").performScrollTo().performTextInput("Onyame Ye")
        composeRule.onNodeWithTag("genre_chip_highlife_gospel").performScrollTo().performClick()
        composeRule.onNodeWithTag("language_chip_twi").performScrollTo().performClick()
        composeRule.onNodeWithTag("custom_lyrics_input")
            .performScrollTo()
            .performTextInput("[Verse 1]\nOnyame ye kɛse")

        composeRule.onNodeWithTag("custom_compose_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("music_generation_error_dialog").assertIsDisplayed()
        composeRule.onNodeWithText(MusicAudioPolicy.UNAVAILABLE_MESSAGE, substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("music_error_save_lyrics_button").assertIsDisplayed()

        // Dismiss error and verify user's lyrics remain intact
        composeRule.onNodeWithTag("music_error_dismiss_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("custom_lyrics_input")
            .performScrollTo()
            .assertTextContains("Onyame ye kɛse", substring = true)
    }

    @Test
    fun homeScreen_removesFakeSpokenSongsAndDemoTrack() {
        val repository = MusicRepository(firestore, auth)
        val playerManager = MusicPlayerManager(context = context, connectController = false)

        composeRule.setContent {
            WordAndLightTheme {
                CompositionLocalProvider(LocalMusicPlayer provides playerManager) {
                    HomeScreen(
                        onNavigateToAudio = {},
                        onNavigateToVideo = {},
                        onNavigateToCreator = {},
                        repositoryOverride = repository
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("GROQ LYRICS ACTIVE", substring = true).assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Compose Demo Track").fetchSemanticsNodes().isEmpty())
        playerManager.release()
    }

    @Test
    fun songActionSheet_removesCreateVoiceAndBlocksSpokenAudio() {
        val repository = MusicRepository(firestore, auth)
        val playerManager = MusicPlayerManager(context = context, connectController = false)
        val legacySpokenSong = Song(
            id = "legacy_1",
            title = "Legacy Spoken Track",
            genre = "Gospel",
            audioUrl = "https://storage.googleapis.com/exoplayer-test-media-0/play.mp3"
        )

        composeRule.setContent {
            WordAndLightTheme {
                CompositionLocalProvider(LocalMusicPlayer provides playerManager) {
                    SongActionBottomSheet(
                        song = legacySpokenSong,
                        onDismiss = {},
                        repositoryOverride = repository
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("Create Voice (Demo)").fetchSemanticsNodes().isEmpty())
        assertFalse(MusicAudioPolicy.isPlayableMusicalAudio(legacySpokenSong.audioUrl))
        playerManager.release()
    }

    @Test
    fun settingsScreen_showsHonestMusicEngineStatusWithoutBilling() {
        val repository = MusicRepository(firestore, auth)
        val groqStore = GroqApiKeyStore(context, prefsName = "music_pipeline_groq_prefs")

        composeRule.setContent {
            WordAndLightTheme {
                SettingsScreen(
                    onNavigateBack = {},
                    onNavigateToEditProfile = {},
                    repositoryOverride = repository,
                    groqKeyStoreOverride = groqStore
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_music_engine_item")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_info_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Connected for AI Singing & Full Instruments: None.", substring = true)
            .assertIsDisplayed()
    }
}
