package com.aistudio.aimusic.wltv.jqr8x.data.ai

/**
 * Policy & validation helpers ensuring song/music playback and generation NEVER use
 * Text-to-Speech, spoken dialogue, voice narration, or ExoPlayer spoken test clips.
 */
object MusicAudioPolicy {
    const val UNAVAILABLE_MESSAGE =
        "Music generation is currently unavailable. Your lyrics are ready, but singing and instrumental music could not be generated."

    private val FORBIDDEN_SPOKEN_MEDIA_FRAGMENTS = listOf(
        "exoplayer-test-media-0/play.mp3",
        "exoplayer-test-media-0/babylon.mp3"
    )

    fun isSpokenOrInvalidSongAudio(url: String?): Boolean {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty()) return true
        val lower = clean.lowercase()
        return FORBIDDEN_SPOKEN_MEDIA_FRAGMENTS.any { lower.contains(it) }
    }

    fun isPlayableMusicalAudio(url: String?): Boolean = !isSpokenOrInvalidSongAudio(url)
}

data class MusicGenerationRequest(
    val title: String,
    val prompt: String,
    val lyrics: String,
    val genre: String,
    val language: String = "English",
    val mood: String = "",
    val tempo: String = "",
    val instruments: List<String> = emptyList(),
    val vocalStyle: String = "",
    val isShortClip: Boolean = false
)

data class MusicGenerationResult(
    val audioUrl: String,
    val durationSec: Int = 0,
    val engineName: String,
    val modelName: String = "",
    val hasSungVocals: Boolean = true,
    val hasInstrumentalAccompaniment: Boolean = true
)

class MusicGenerationUnavailableException(
    message: String = MusicAudioPolicy.UNAVAILABLE_MESSAGE,
    val reason: String = "NO_FREE_MUSIC_ENGINE"
) : Exception(message)

/**
 * Abstraction for genuine AI music synthesis engines that produce actual sung vocals
 * and instrumental accompaniment (melody, rhythm, chords, instruments).
 *
 * Text-to-Speech (TTS), speech synthesis, spoken dialogue, and LLM text engines (Groq)
 * must NEVER implement or back this interface.
 */
interface AiMusicGenerator {
    val engineName: String
    val isAvailable: Boolean

    suspend fun generateMusic(request: MusicGenerationRequest): MusicGenerationResult
}

/**
 * Default music engine state when no genuinely free AI singing + instrumental synthesis
 * API/backend is configured (without paid APIs, Firebase Blaze billing, or Cloud Functions).
 */
class UnavailableAiMusicGenerator : AiMusicGenerator {
    override val engineName: String = "Unavailable"
    override val isAvailable: Boolean = false

    override suspend fun generateMusic(request: MusicGenerationRequest): MusicGenerationResult {
        throw MusicGenerationUnavailableException(MusicAudioPolicy.UNAVAILABLE_MESSAGE)
    }
}
