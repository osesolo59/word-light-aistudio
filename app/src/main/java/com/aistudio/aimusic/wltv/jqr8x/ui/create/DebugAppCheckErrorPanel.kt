package com.aistudio.aimusic.wltv.jqr8x.ui.create

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aistudio.aimusic.wltv.jqr8x.BuildConfig
import com.aistudio.aimusic.wltv.jqr8x.data.ai.AiFailureReason
import com.aistudio.aimusic.wltv.jqr8x.util.AppCheckDiagnostics
import com.aistudio.aimusic.wltv.jqr8x.util.FIREBASE_APPCHECK_CONSOLE_URL
import com.aistudio.aimusic.wltv.jqr8x.util.ensureDeviceDebugTokenLoaded
import com.aistudio.aimusic.wltv.jqr8x.util.getDeviceDebugToken

fun isAppCheckHttp403Error(
    reason: AiFailureReason?,
    diagnosticCode: String,
    message: String
): Boolean {
    if (!BuildConfig.DEBUG) return false
    return diagnosticCode == "APP_CHECK_ATTESTATION_FAILED" ||
        diagnosticCode == "APP_CHECK_TOKEN_MISSING" ||
        (reason == AiFailureReason.PERMISSION_OR_APP_CHECK &&
            (message.contains("App Check", ignoreCase = true) ||
                message.contains("attestation", ignoreCase = true) ||
                message.contains("403", ignoreCase = true)))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DebugAppCheckErrorPanel(
    modifier: Modifier = Modifier,
    onOpenRegisterUrl: ((Context, String) -> Unit)? = null
) {
    if (!BuildConfig.DEBUG) return

    val context = LocalContext.current
    val flowToken by AppCheckDiagnostics.debugTokenFlow.collectAsState()
    var localToken by remember { mutableStateOf(getDeviceDebugToken(context)) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        ensureDeviceDebugTokenLoaded(context)
        localToken = getDeviceDebugToken(context)
    }

    val resolvedToken = flowToken ?: localToken

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("debug_app_check_panel")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Debug Build: App Check Token Helper",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "Copy your device's Firebase App Check debug token below, tap Register Token to add it under your Android app → Manage debug tokens, then tap Retry.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedTextField(
                value = resolvedToken ?: "Retrieving token from Firebase App Check...",
                onValueChange = {},
                readOnly = true,
                singleLine = true,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                label = { Text("Device App Check Debug Token") },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("debug_app_check_token_field")
            )

            if (resolvedToken == null) {
                val diagnosticHint = AppCheckDiagnostics.status.lastInitError
                    ?: AppCheckDiagnostics.status.lastTokenError
                Text(
                    text = diagnosticHint?.let {
                        "Waiting for DebugAppCheckProvider secret ($it). Tap Retry after Firebase initializes."
                    } ?: "Waiting for DebugAppCheckProvider to store the local debug token...",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val tokenToCopy = resolvedToken ?: return@OutlinedButton
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("Firebase App Check Debug Token", tokenToCopy))
                        feedbackMessage = "Debug token copied to clipboard."
                    },
                    enabled = !resolvedToken.isNullOrBlank(),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("copy_debug_token_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy Debug Token")
                }

                Button(
                    onClick = {
                        if (onOpenRegisterUrl != null) {
                            onOpenRegisterUrl(context, FIREBASE_APPCHECK_CONSOLE_URL)
                        } else {
                            val intent = Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse(FIREBASE_APPCHECK_CONSOLE_URL)
                            ).apply {
                                if (context !is Activity) {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            }
                            runCatching {
                                context.startActivity(intent)
                            }.onFailure {
                                feedbackMessage = "No browser app found. Open: $FIREBASE_APPCHECK_CONSOLE_URL"
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("register_debug_token_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Register Token")
                }
            }

            if (feedbackMessage != null) {
                Text(
                    text = feedbackMessage!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("debug_app_check_feedback")
                )
            }
        }
    }
}
