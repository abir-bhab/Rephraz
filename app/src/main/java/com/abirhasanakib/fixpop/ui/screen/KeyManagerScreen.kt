// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/KeyManagerScreen.kt
package com.abirhasanakib.fixpop.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.engine.ModelCatalog
import com.abirhasanakib.fixpop.engine.ModelDescriptor
import com.abirhasanakib.fixpop.engine.ModelQuotaInfo
import com.abirhasanakib.fixpop.engine.SpeedMode
import com.abirhasanakib.fixpop.ui.theme.*
import com.abirhasanakib.fixpop.ui.viewmodel.KeyManagerViewModel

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
    val unavailableState by viewModel.unavailableState.collectAsStateWithLifecycle()
    val modelSearchQuery by viewModel.modelSearchQuery.collectAsStateWithLifecycle()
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

    val pinned = pinnedModels[activeProvider]
    val allModels = availableModels[activeProvider].orEmpty()
    val filteredModels = remember(allModels, modelSearchQuery) {
        viewModel.filterModels(allModels, modelSearchQuery)
    }
    val effective = viewModel.effectiveModelFor(activeProvider)
    val unavailableForActiveKey = remember(activeProvider, keysState, unavailableState) {
        viewModel.unavailableModelsFor(activeProvider, unavailableState)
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
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Active Provider Selector
            item(key = "active_provider_section") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
                }
            }

            // Speed Mode & Model Controls Header (Auto chip + search filter + count)
            item(key = "speed_mode_header") {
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

                        OutlinedTextField(
                            value = modelSearchQuery,
                            onValueChange = { viewModel.updateModelSearchQuery(it) },
                            placeholder = { Text("Search models…") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Search,
                                    contentDescription = "Search models"
                                )
                            },
                            trailingIcon = if (modelSearchQuery.isNotEmpty()) {
                                {
                                    IconButton(onClick = { viewModel.clearModelSearchQuery() }) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Clear search"
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Text(
                            text = "Showing ${filteredModels.size} of ${allModels.size} models",
                            style = MaterialTheme.typography.labelMedium,
                            color = OnSurfaceVariant
                        )
                    }
                }
            }

            // All matching models rendered directly in the single LazyColumn (no truncation, no nested scroll)
            if (filteredModels.isEmpty()) {
                item(key = "models_empty") {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = SurfaceContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (modelSearchQuery.isNotBlank()) {
                                "No models matching \"${modelSearchQuery.trim()}\""
                            } else {
                                "No models available"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = OnSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(
                    items = filteredModels,
                    key = { desc -> "model_${activeProvider.name}_${desc.id}" }
                ) { desc ->
                    val normalizedId = ModelCatalog.normalizeModelId(desc.id)
                    val quota = quotaState[normalizedId] ?: quotaState[desc.id]
                    val isUnavailable =
                        normalizedId in unavailableForActiveKey || desc.id in unavailableForActiveKey
                    ModelListRow(
                        descriptor = desc,
                        selected = pinned == desc.id,
                        quota = quota,
                        isUnavailable = isUnavailable,
                        onSelect = { viewModel.selectModel(activeProvider, desc.id) }
                    )
                }
            }

            // Add Key Section
            item(key = "add_key_section") {
                Card(
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = SurfaceContainer),
                    modifier = Modifier.padding(top = 4.dp)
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
            }

            // OpenAI Base URL Section
            if (formState.selectedProvider == Provider.OPENAI) {
                item(key = "openai_base_url_section") {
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
            }

            // Stored Keys List
            item(key = "stored_keys_header") {
                Text(
                    text = "Stored Keys",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            items(
                items = Provider.entries,
                key = { provider -> "stored_keys_${provider.name}" }
            ) { provider ->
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

            // Security Notice
            item(key = "security_notice") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 20.dp, bottom = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Keys are encrypted with AES-256 and stored in Android Keystore.",
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelListRow(
    descriptor: ModelDescriptor,
    selected: Boolean,
    quota: ModelQuotaInfo?,
    isUnavailable: Boolean,
    onSelect: () -> Unit
) {
    val countText = when {
        quota == null && descriptor.dailyFreeLimit != null -> "0/${descriptor.dailyFreeLimit}"
        quota == null -> "0"
        descriptor.dailyFreeLimit != null -> "${quota.todayCount}/${descriptor.dailyFreeLimit}"
        else -> "${quota.todayCount}"
    }
    val isExhausted = quota?.isExhausted == true

    Surface(
        shape = MaterialTheme.shapes.small,
        color = SurfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                FilterChip(
                    selected = selected,
                    onClick = onSelect,
                    label = {
                        Text(
                            text = descriptor.id,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isUnavailable) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Error.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "Unavailable",
                            style = MaterialTheme.typography.labelSmall,
                            color = Error,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                } else if (isExhausted) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Warning.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "Exhausted",
                            style = MaterialTheme.typography.labelSmall,
                            color = Warning,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                Text(
                    text = countText,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = when {
                        isUnavailable -> Error
                        isExhausted -> Warning
                        else -> OnSurfaceVariant
                    }
                )
            }
        }
    }
}
