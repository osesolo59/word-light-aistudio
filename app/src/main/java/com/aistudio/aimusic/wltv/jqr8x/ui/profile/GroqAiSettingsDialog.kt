package com.aistudio.aimusic.wltv.jqr8x.ui.profile

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.aistudio.aimusic.wltv.jqr8x.data.ai.GroqAiTextGenerator
import com.aistudio.aimusic.wltv.jqr8x.data.ai.GroqApiKeyStore
import com.aistudio.aimusic.wltv.jqr8x.data.ai.GroqConnectionInfo
import com.aistudio.aimusic.wltv.jqr8x.data.ai.GroqModels
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroqAiSettingsDialog(
    keyStore: GroqApiKeyStore,
    onDismiss: () -> Unit,
    testConnectionAction: (suspend () -> Result<GroqConnectionInfo>)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config by keyStore.configFlow.collectAsState()

    var apiKeyInput by remember { mutableStateOf("") }
    var revealInput by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val runConnectionTest: suspend () -> Result<GroqConnectionInfo> = remember(keyStore, testConnectionAction) {
        testConnectionAction ?: { GroqAiTextGenerator(keyStore).testConnectionAndDiscoverModels() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("groq_settings_dialog"),
        icon = {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Text(
                text = "Groq AI Provider",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {}
                        .testTag("groq_status_card")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (config.hasKey) Icons.Default.CheckCircle else Icons.Default.Key,
                                contentDescription = null,
                                tint = if (config.hasKey) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (config.hasKey) {
                                    "Key saved: ${config.maskedKey}"
                                } else {
                                    "No Groq API key saved"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "Active model: ${config.selectedModel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Endpoint: api.groq.com/openai/v1/chat/completions",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = {
                        apiKeyInput = it
                        errorMessage = null
                    },
                    label = {
                        Text(if (config.hasKey) "Enter New Key to Update" else "Groq API Key")
                    },
                    placeholder = { Text("Paste gsk_... key") },
                    singleLine = true,
                    visualTransformation = if (revealInput) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = { revealInput = !revealInput },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                imageVector = if (revealInput) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (revealInput) "Hide API key" else "Show API key"
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("groq_api_key_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val hadKey = config.hasKey
                            errorMessage = null
                            statusMessage = null
                            runCatching {
                                keyStore.saveOrUpdateKey(apiKeyInput)
                            }.onSuccess {
                                apiKeyInput = ""
                                revealInput = false
                                statusMessage = if (hadKey) {
                                    "Groq API key updated securely in Android Keystore."
                                } else {
                                    "Groq API key saved securely in Android Keystore."
                                }
                            }.onFailure { err ->
                                errorMessage = GroqApiKeyStore.redactSensitiveKeys(
                                    err.message ?: "Could not save Groq API key.",
                                    apiKeyInput
                                )
                            }
                        },
                        enabled = apiKeyInput.isNotBlank() && !isTesting,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("groq_save_key_button")
                    ) {
                        Text(if (config.hasKey) "Update Key" else "Save Key")
                    }

                    OutlinedButton(
                        onClick = {
                            errorMessage = null
                            statusMessage = null
                            scope.launch {
                                isTesting = true
                                val result = runConnectionTest()
                                isTesting = false
                                result.onSuccess { info ->
                                    statusMessage = "Connected to Groq! Active model: ${info.activeModel} " +
                                        "(${info.availableModels.size} model(s) available)."
                                }.onFailure { err ->
                                    errorMessage = GroqApiKeyStore.redactSensitiveKeys(
                                        err.message ?: "Connection test failed.",
                                        keyStore.getApiKeyOrNull()
                                    )
                                }
                            }
                        },
                        enabled = config.hasKey && !isTesting,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("groq_test_connection_button")
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text("Test")
                        }
                    }
                }

                if (config.hasKey) {
                    OutlinedButton(
                        onClick = {
                            errorMessage = null
                            apiKeyInput = ""
                            revealInput = false
                            keyStore.removeKey()
                            statusMessage = "Groq API key removed from encrypted device storage."
                        },
                        enabled = !isTesting,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("groq_remove_key_button")
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Remove Key")
                    }
                }

                val modelChoices = config.availableModels.ifEmpty {
                    listOf(GroqModels.DEFAULT_MODEL, GroqModels.FALLBACK_MODEL)
                }.take(6)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (config.availableModels.isNotEmpty()) {
                            "Available Account Models"
                        } else {
                            "Supported Groq Models"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        modelChoices.forEach { modelId ->
                            FilterChip(
                                selected = config.selectedModel == modelId,
                                onClick = {
                                    keyStore.setSelectedModel(modelId)
                                    statusMessage = "Selected model: $modelId"
                                },
                                label = { Text(modelId, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("groq_model_chip_$modelId")
                            )
                        }
                    }
                }

                if (statusMessage != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {}
                            .testTag("groq_settings_feedback")
                    ) {
                        Text(
                            text = statusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                if (errorMessage != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {}
                            .testTag("groq_settings_error")
                    ) {
                        Text(
                            text = errorMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Encrypted on-device via Android Keystore (AES-256-GCM) and never hardcoded, logged, or exported. Direct mobile requests send your key over HTTPS directly to api.groq.com; use a dedicated key you can revoke anytime.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                TextButton(
                    onClick = {
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://console.groq.com/keys"))
                                .addCategory(Intent.CATEGORY_BROWSABLE)
                            context.startActivity(intent)
                        }.onFailure {
                            statusMessage = "Create a free key at console.groq.com/keys"
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("groq_get_key_link")
                ) {
                    Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Get Free Groq Key (console.groq.com)")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("groq_settings_close_button")
            ) {
                Text("Done")
            }
        }
    )
}
