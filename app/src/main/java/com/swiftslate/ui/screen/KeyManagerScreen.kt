// app/src/main/java/com/swiftslate/ui/screen/KeyManagerScreen.kt
package com.swiftslate.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.swiftslate.data.secure.KeyManager.Provider
import com.swiftslate.engine.SpeedMode
import com.swiftslate.ui.theme.*
import com.swiftslate.ui.viewmodel.KeyManagerViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeyManagerScreen(
    viewModel: KeyManagerViewModel,
    onNavigateBack: () -> Unit
) {
    val keysState by viewModel.keysState.collectAsStateWithLifecycle()
    val activeProvider by viewModel.activeProvider.collectAsStateWithLifecycle()
    val speedMode by viewModel.speedMode.collectAsStateWithLifecycle()
    val pinnedModels by viewModel.pinnedModels.collectAsStateWithLifecycle()
    val availableModels by viewModel.availableModels.collectAsStateWithLifecycle()
    val quotaState by viewModel.quotaState.collectAsStateWithLifecycle()
    val isFetchingModels by viewModel.isFetchingModels.collectAsStateWithLifecycle()
    val formState by viewModel.formState.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(toastMessage) {
        toastMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearToast()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("API Keys & Models") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Active Provider Selector
            Text(
                text = "Active Provider",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Provider.entries.forEach { provider ->
                    FilterChip(
                        selected = activeProvider == provider,
                        onClick = { viewModel.setActiveProvider(provider) },
                        label = { Text(provider.displayName) }
                    )
                }
            }

            // Speed Mode & Model Selector (P1/P2 testable controls)
            Card(
                shape = MaterialTheme.shapes.medium,
                colors = CardDefaults.cardColors(containerColor = SurfaceContainer)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Speed Mode & Model", style = MaterialTheme.typography.titleMedium)
                        TextButton(
                            onClick = { viewModel.fetchModelsForActiveProvider() },
                            enabled = !isFetchingModels
                        ) {
                            Text(if (isFetchingModels) "Fetching…" else "Refresh Models")
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SpeedMode.entries.forEach { mode ->
                            FilterChip(
                                selected = speedMode == mode,
                                onClick = { viewModel.setSpeedMode(mode) },
                                label = { Text(mode.displayName) }
                            )
                        }
                    }

                    val pinned = pinnedModels[activeProvider]
                    val models = availableModels[activeProvider].orEmpty()
                    val effective = viewModel.effectiveModelFor(activeProvider)

                    Text(
                        text = if (pinned == null) {
                            "Active model: Auto ($effective)"
                        } else {
                            "Active model: Pinned ($pinned)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        FilterChip(
                            selected = pinned == null,
                            onClick = { viewModel.selectModel(activeProvider, null) },
                            label = { Text("Auto") }
                        )
                    }

                    models.take(8).forEach { desc ->
                        val quota = quotaState[desc.id]
                        val countText = when {
                            quota == null && desc.dailyFreeLimit != null -> "0/${desc.dailyFreeLimit}"
                            quota == null -> "0"
                            desc.dailyFreeLimit != null -> "${quota.todayCount}/${desc.dailyFreeLimit}"
                            else -> "${quota.todayCount}"
                        }
                        val statusSuffix = if (quota?.isExhausted == true) " • Exhausted" else ""
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            FilterChip(
                                selected = pinned == desc.id,
                                onClick = { viewModel.selectModel(activeProvider, desc.id) },
                                label = { Text(desc.id) }
                            )
                            Text(
                                text = "$countText$statusSuffix",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (quota?.isExhausted == true) Warning else OnSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Add Key Section
            Card(
                shape = MaterialTheme.shapes.medium,
                colors = CardDefaults.cardColors(containerColor = SurfaceContainer)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Add New Key", style = MaterialTheme.typography.titleMedium)

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Provider.entries.forEach { provider ->
                            FilterChip(
                                selected = formState.selectedProvider == provider,
                                onClick = { viewModel.updateSelectedProvider(provider) },
                                label = { Text(provider.displayName) }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = formState.newKeyText,
                        onValueChange = { viewModel.updateNewKeyText(it) },
                        label = { Text("API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        isError = formState.error != null,
                        supportingText = formState.error?.let { { Text(it) } },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Button(
                        onClick = { viewModel.addKey() },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("Add Key")
                    }
                }
            }

            // OpenAI Base URL Section
            if (formState.selectedProvider == Provider.OPENAI) {
                Card(
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = SurfaceContainer)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("Custom Base URL", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = formState.customBaseUrl,
                            onValueChange = { viewModel.updateCustomBaseUrl(it) },
                            label = { Text("Base URL (Ollama / LM Studio)") },
                            placeholder = { Text("http://localhost:11434/v1") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(
                            onClick = { viewModel.saveCustomBaseUrl() },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text("Save URL")
                        }
                    }
                }
            }

            // Stored Keys List
            Text(
                text = "Stored Keys",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 8.dp)
            )

            Provider.entries.forEach { provider ->
                val keys = keysState[provider] ?: emptyList()
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = provider.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (keys.isEmpty()) {
                        Text(
                            text = "No keys configured",
                            style = MaterialTheme.typography.bodyMedium,
                            color = OnSurfaceVariant
                        )
                    } else {
                        keys.forEach { key ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = viewModel.maskKey(key),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                IconButton(onClick = { viewModel.removeKey(provider, key) }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = "Delete key",
                                        tint = Error
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f, fill = false))

            // Security Notice
            Text(
                text = "Keys are encrypted with AES-256 and stored in Android Keystore.",
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceVariant,
                modifier = Modifier
                    .padding(top = 24.dp)
                    .align(Alignment.CenterHorizontally)
            )
        }
    }
}
