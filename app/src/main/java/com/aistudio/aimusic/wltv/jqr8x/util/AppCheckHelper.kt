package com.aistudio.aimusic.wltv.jqr8x.util

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.aistudio.aimusic.wltv.jqr8x.BuildConfig
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "AppCheckInit"
private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
const val FIREBASE_APPCHECK_CONSOLE_URL =
    "https://console.firebase.google.com/project/gen-lang-client-0518223416/appcheck"

data class AppCheckStatus(
    val initialized: Boolean = false,
    val initializedBeforeAi: Boolean = true,
    val providerName: String = "Uninitialized",
    val isDebugBuild: Boolean = BuildConfig.DEBUG,
    val launchExtraProvided: Boolean = false,
    val tokenCheckAttempted: Boolean = false,
    val tokenObtained: Boolean = false,
    val lastInitError: String? = null,
    val lastTokenError: String? = null
)

object AppCheckDiagnostics {
    @Volatile
    var status: AppCheckStatus = AppCheckStatus()
        private set

    @Volatile
    private var installedAppName: String? = null

    private val _debugTokenFlow = MutableStateFlow<String?>(null)
    val debugTokenFlow: StateFlow<String?> = _debugTokenFlow.asStateFlow()

    internal fun shouldInstall(firebaseAppName: String, hasDebugExtra: Boolean): Boolean =
        !status.initialized || installedAppName != firebaseAppName || (BuildConfig.DEBUG && hasDebugExtra)

    internal fun recordInstalled(
        firebaseAppName: String,
        providerName: String,
        launchExtraProvided: Boolean
    ) {
        installedAppName = firebaseAppName
        val prior = status
        status = prior.copy(
            initialized = true,
            providerName = providerName,
            isDebugBuild = BuildConfig.DEBUG,
            launchExtraProvided = launchExtraProvided,
            lastInitError = null
        )
    }

    internal fun recordDebugToken(token: String?) {
        if (!BuildConfig.DEBUG) {
            _debugTokenFlow.value = null
            return
        }
        val clean = token?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            _debugTokenFlow.value = clean
        }
    }

    internal fun recordTokenResult(tokenObtained: Boolean, errorDetail: String?) {
        status = status.copy(
            tokenCheckAttempted = true,
            tokenObtained = tokenObtained,
            lastTokenError = errorDetail
        )
    }

    internal fun recordInitError(errorDetail: String) {
        status = status.copy(
            initialized = false,
            lastInitError = errorDetail
        )
    }

    fun markAiRequested() {
        if (!status.initialized) {
            status = status.copy(initializedBeforeAi = false)
        }
    }

    @VisibleForTesting
    internal fun resetForTest() {
        installedAppName = null
        status = AppCheckStatus()
        _debugTokenFlow.value = null
    }
}

private fun resolveFirebaseApp(context: Context): FirebaseApp? =
    runCatching { FirebaseApp.getInstance() }.getOrElse {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        } else {
            FirebaseApp.getApps(context).firstOrNull()
        }
    }

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        val firebaseApp = resolveFirebaseApp(context)
        if (firebaseApp == null) {
            val detail = "FirebaseApp is not configured (google-services.json missing)"
            Log.e(TAG, detail)
            AppCheckDiagnostics.recordInitError(detail)
            return
        }

        val hasDebugExtra = !intent?.getStringExtra(DEBUG_TOKEN_EXTRA).isNullOrBlank()
        if (!AppCheckDiagnostics.shouldInstall(firebaseApp.name, hasDebugExtra)) {
            if (BuildConfig.DEBUG && AppCheckDiagnostics.debugTokenFlow.value == null) {
                AppCheckDiagnostics.recordDebugToken(
                    AppCheckProviderInstaller.readDeviceDebugToken(context, firebaseApp)
                )
            }
            Log.d(TAG, "App Check already initialized (${AppCheckDiagnostics.status.providerName}); skipping duplicate setup.")
            return
        }

        val launchExtraProvided = AppCheckProviderInstaller.install(
            context = context,
            firebaseApp = firebaseApp,
            intent = intent,
            onDebugTokenReady = { token ->
                AppCheckDiagnostics.recordDebugToken(token)
            },
            onTokenCheckResult = { tokenObtained, errorDetail ->
                AppCheckDiagnostics.recordTokenResult(tokenObtained, errorDetail)
            }
        )
        AppCheckDiagnostics.recordInstalled(
            firebaseAppName = firebaseApp.name,
            providerName = AppCheckProviderInstaller.PROVIDER_NAME,
            launchExtraProvided = launchExtraProvided
        )
    } catch (e: Exception) {
        val safeMsg = e.message?.take(160) ?: e::class.java.simpleName
        Log.e(TAG, "Failed to initialize Firebase App Check: ${e::class.java.simpleName}", e)
        AppCheckDiagnostics.recordInitError(safeMsg)
    }
}

fun getDeviceDebugToken(context: Context): String? {
    if (!BuildConfig.DEBUG) return null
    val firebaseApp = resolveFirebaseApp(context) ?: return null
    return AppCheckProviderInstaller.readDeviceDebugToken(context, firebaseApp)?.also {
        AppCheckDiagnostics.recordDebugToken(it)
    }
}

fun ensureDeviceDebugTokenLoaded(context: Context) {
    if (!BuildConfig.DEBUG) return
    val firebaseApp = resolveFirebaseApp(context) ?: return
    if (!AppCheckDiagnostics.status.initialized) {
        configureAppCheck(context, null)
    }
    AppCheckProviderInstaller.readDeviceDebugToken(context, firebaseApp)?.let { existing ->
        AppCheckDiagnostics.recordDebugToken(existing)
        return
    }
    AppCheckProviderInstaller.fetchOrRefreshDebugToken(
        context = context,
        firebaseApp = firebaseApp,
        onDebugTokenReady = { token -> AppCheckDiagnostics.recordDebugToken(token) },
        onTokenCheckResult = { tokenObtained, errorDetail ->
            AppCheckDiagnostics.recordTokenResult(tokenObtained, errorDetail)
        }
    )
}
