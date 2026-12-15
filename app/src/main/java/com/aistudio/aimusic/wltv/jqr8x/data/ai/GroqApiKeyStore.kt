package com.aistudio.aimusic.wltv.jqr8x.data.ai

import android.content.Context
import android.content.SharedPreferences
import com.aistudio.aimusic.wltv.jqr8x.data.publishing.AndroidKeyStoreAesGcmCipher
import com.aistudio.aimusic.wltv.jqr8x.data.publishing.EncryptedSessionStore
import com.aistudio.aimusic.wltv.jqr8x.data.publishing.EphemeralRobolectricAesGcmCipher
import com.aistudio.aimusic.wltv.jqr8x.data.publishing.SessionCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class GroqKeyConfig(
    val hasKey: Boolean = false,
    val maskedKey: String = "",
    val selectedModel: String = GroqModels.DEFAULT_MODEL,
    val availableModels: List<String> = emptyList(),
    val secureStorageAvailable: Boolean = true
)

/**
 * Android Keystore-backed encrypted storage for the user's personal Groq API key.
 * - Uses hardware-backed AES-256-GCM encryption via AndroidKeyStore on real devices.
 * - Fails closed with SecurityException if Keystore is unavailable on a real device.
 * - Ephemeral AES-256-GCM cipher is restricted strictly to Robolectric JVM unit tests.
 * - Never exposes raw API keys in UI state, logs, crash diagnostics, or exported project data.
 */
class GroqApiKeyStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
    cipherOverride: SessionCipher? = null,
    private val keystoreAvailabilityCheck: () -> Boolean = { AndroidKeyStoreAesGcmCipher.isAvailable() },
    private val allowRobolectricTestCipher: Boolean = EncryptedSessionStore.isRobolectricRuntime()
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    private val cipherProvider: SessionCipher? by lazy {
        cipherOverride ?: when {
            keystoreAvailabilityCheck() -> AndroidKeyStoreAesGcmCipher(KEY_ALIAS)
            allowRobolectricTestCipher && EncryptedSessionStore.isRobolectricRuntime() ->
                EphemeralRobolectricAesGcmCipher()
            else -> null
        }
    }

    private fun requireCipher(): SessionCipher {
        return cipherProvider ?: throw SecurityException(
            "Android Keystore AES-256-GCM encryption is unavailable on this device. API keys cannot be stored safely."
        )
    }

    private val _configFlow = MutableStateFlow(readNonSecretConfig())
    val configFlow: StateFlow<GroqKeyConfig> = _configFlow.asStateFlow()

    fun isSecureStorageAvailable(): Boolean = runCatching { requireCipher() }.isSuccess

    fun saveOrUpdateKey(rawKey: String) {
        val normalized = normalizeApiKey(rawKey)
        require(normalized.isNotBlank()) { "Please enter a valid Groq API key." }
        require(normalized.length >= 16 && !normalized.contains(Regex("\\s"))) {
            "Groq API key format looks invalid. Paste your full gsk_... key without spaces."
        }
        val cipher = requireCipher()
        val encrypted = cipher.encrypt(normalized)
        val masked = maskKey(normalized)
        prefs.edit()
            .putString(KEY_ENCRYPTED_API_KEY, encrypted)
            .putString(KEY_MASKED_PREVIEW, masked)
            .commit()
        refreshConfigFlow()
    }

    fun getApiKeyOrNull(): String? {
        val encrypted = prefs.getString(KEY_ENCRYPTED_API_KEY, null) ?: return null
        val cipher = runCatching { requireCipher() }.getOrNull() ?: return null
        return cipher.decrypt(encrypted)?.trim()?.takeIf { it.isNotBlank() }
    }

    fun removeKey() {
        prefs.edit()
            .remove(KEY_ENCRYPTED_API_KEY)
            .remove(KEY_MASKED_PREVIEW)
            .remove(KEY_AVAILABLE_MODELS)
            .putString(KEY_SELECTED_MODEL, GroqModels.DEFAULT_MODEL)
            .commit()
        refreshConfigFlow()
    }

    fun setSelectedModel(modelId: String) {
        val cleanModel = modelId.trim()
        require(cleanModel.isNotBlank()) { "Model ID cannot be blank." }
        prefs.edit()
            .putString(KEY_SELECTED_MODEL, cleanModel)
            .commit()
        refreshConfigFlow()
    }

    fun saveDiscoveredModels(models: List<String>, preferredModel: String? = null) {
        val cleanModels = models.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val array = JSONArray(cleanModels)
        val editor = prefs.edit().putString(KEY_AVAILABLE_MODELS, array.toString())
        val currentSelected = prefs.getString(KEY_SELECTED_MODEL, GroqModels.DEFAULT_MODEL)
            ?.takeIf { it.isNotBlank() }
            ?: GroqModels.DEFAULT_MODEL
        val nextSelected = when {
            !preferredModel.isNullOrBlank() && cleanModels.contains(preferredModel) -> preferredModel
            cleanModels.isNotEmpty() && !cleanModels.contains(currentSelected) -> cleanModels.first()
            else -> currentSelected
        }
        editor.putString(KEY_SELECTED_MODEL, nextSelected).commit()
        refreshConfigFlow()
    }

    fun currentConfig(): GroqKeyConfig = _configFlow.value

    private fun refreshConfigFlow() {
        _configFlow.value = readNonSecretConfig()
    }

    private fun readNonSecretConfig(): GroqKeyConfig {
        val hasEncrypted = !prefs.getString(KEY_ENCRYPTED_API_KEY, null).isNullOrBlank()
        val storedMasked = prefs.getString(KEY_MASKED_PREVIEW, "").orEmpty()
        val selected = prefs.getString(KEY_SELECTED_MODEL, GroqModels.DEFAULT_MODEL)
            ?.trim()
            ?.ifBlank { GroqModels.DEFAULT_MODEL }
            ?: GroqModels.DEFAULT_MODEL
        val models = readAvailableModels()
        return GroqKeyConfig(
            hasKey = hasEncrypted,
            maskedKey = if (hasEncrypted) storedMasked.ifBlank { "gsk_••••" } else "",
            selectedModel = selected,
            availableModels = models,
            secureStorageAvailable = isSecureStorageAvailable()
        )
    }

    private fun readAvailableModels(): List<String> {
        val raw = prefs.getString(KEY_AVAILABLE_MODELS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }.getOrElse { emptyList() }
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "wltv_encrypted_ai_provider"
        private const val KEY_ALIAS = "wltv_groq_api_key_aes_v1"
        private const val KEY_ENCRYPTED_API_KEY = "groq_api_key_enc_v1"
        private const val KEY_MASKED_PREVIEW = "groq_api_key_masked_v1"
        private const val KEY_SELECTED_MODEL = "groq_selected_model_v1"
        private const val KEY_AVAILABLE_MODELS = "groq_available_models_v1"

        @Volatile
        private var instance: GroqApiKeyStore? = null

        fun getInstance(context: Context): GroqApiKeyStore {
            return instance ?: synchronized(this) {
                instance ?: GroqApiKeyStore(context.applicationContext).also { instance = it }
            }
        }

        internal fun resetInstanceForTest() {
            synchronized(this) {
                instance = null
            }
        }

        internal fun normalizeApiKey(rawKey: String): String =
            rawKey.trim()
                .removePrefix("Bearer ")
                .removePrefix("bearer ")
                .trim()

        internal fun maskKey(key: String): String {
            val clean = key.trim()
            if (clean.length <= 8) return "••••"
            val prefix = if (clean.startsWith("gsk_")) "gsk_" else clean.take(3)
            val suffix = clean.takeLast(4)
            return "$prefix••••$suffix"
        }

        internal fun redactSensitiveKeys(text: String?, rawKey: String? = null): String {
            if (text.isNullOrBlank()) return ""
            var result = text
            val cleanKey = rawKey?.trim().orEmpty()
            if (cleanKey.length >= 6) {
                result = result.replace(cleanKey, "[REDACTED_GROQ_KEY]")
            }
            return result
                .replace(Regex("gsk_[A-Za-z0-9_-]{8,}"), "[REDACTED_GROQ_KEY]")
                .replace(Regex("Bearer\\s+[A-Za-z0-9._~+/=-]+", RegexOption.IGNORE_CASE), "Bearer [REDACTED_TOKEN]")
                .replace(Regex("(?i)(api_?key|authorization|auth|token|secret)[=:]\\s*[^\\s,;\"']+"), "$1=[REDACTED]")
                .trim()
        }

        internal fun jsonObjectOfModels(models: List<String>): String =
            JSONObject().put("models", JSONArray(models)).toString()
    }
}
