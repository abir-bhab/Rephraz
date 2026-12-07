// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/DashboardScreen.kt
package com.abirhasanakib.fixpop.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.TextSnippet
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.abirhasanakib.fixpop.engine.SettingsIntents
import com.abirhasanakib.fixpop.engine.SetupState
import com.abirhasanakib.fixpop.engine.SetupStep
import com.abirhasanakib.fixpop.engine.SetupStepId
import com.abirhasanakib.fixpop.ui.theme.*
import com.abirhasanakib.fixpop.ui.viewmodel.DashboardViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    onNavigateToSnippets: () -> Unit,
    onNavigateToKeys: () -> Unit,
    onNavigateToBlacklist: () -> Unit
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(Unit) {
        viewModel.refreshState()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "FixPop",
                        style = MaterialTheme.typography.titleLarge
                    )
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Spacer(modifier = Modifier.height(4.dp))
                ServiceStatusCard(
                    isAccessibilityEnabled = state.isAccessibilityEnabled,
                    isServiceConnected = state.isServiceConnected,
                    setupState = state.setupState,
                    activeModelSummary = "${state.engineState.activeProvider.displayName} • ${state.engineState.effectiveModel} (${state.engineState.speedMode.displayName})",
                    keySourceSummary = state.engineState.keySourceLabel,
                    onOpenRestrictedSettings = {
                        viewModel.markRestrictedSettingsOpened()
                        context.startActivity(SettingsIntents.createRestrictedSettingsIntent(context.packageName))
                    },
                    onRestrictedSettingsNotOnPhone = {
                        viewModel.markRestrictedSettingsNotOnPhone()
                    },
                    onOpenAccessibilitySettings = {
                        try {
                            context.startActivity(SettingsIntents.createAccessibilitySettingsIntent(context.packageName))
                        } catch (_: Exception) {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    },
                    onOpenBatterySettings = {
                        try {
                            context.startActivity(SettingsIntents.createBatteryOptimizationIntent())
                        } catch (_: Exception) {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:${context.packageName}")
                                )
                            )
                        }
                    },
                    onOpenAppInfo = {
                        context.startActivity(SettingsIntents.createRestrictedSettingsIntent(context.packageName))
                    }
                )
            }

            item {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Management",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }

            item {
                NavigationCard(
                    title = "Snippet Manager",
                    description = "Manage AI commands & offline static text triggers",
                    icon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.TextSnippet,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    onClick = onNavigateToSnippets
                )
            }

            item {
                NavigationCard(
                    title = "API Keys & Models",
                    description = "Configure keys, speed mode, and model selector",
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    onClick = onNavigateToKeys
                )
            }

            item {
                NavigationCard(
                    title = "App Blacklist",
                    description = "Disable triggers in specific apps",
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Block,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    onClick = onNavigateToBlacklist
                )
            }

            item {
                Spacer(modifier = Modifier.height(8.dp))
                LiveDiagnosticsCard(
                    healthSummary = state.diagnosticsHealthSummary,
                    logs = state.diagnosticLogs,
                    recentTraces = state.recentTraces,
                    onRefresh = { viewModel.refreshState() },
                    onCopy = {
                        val report = viewModel.exportDiagnosticsReport()
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("FixPop Diagnostics", report))
                        Toast.makeText(context, "Diagnostics copied", Toast.LENGTH_SHORT).show()
                    },
                    onClear = { viewModel.clearDiagnostics() }
                )
            }

            item {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ServiceStatusCard(
    isAccessibilityEnabled: Boolean,
    isServiceConnected: Boolean,
    setupState: SetupState,
    activeModelSummary: String,
    keySourceSummary: String,
    onOpenRestrictedSettings: () -> Unit,
    onRestrictedSettingsNotOnPhone: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAppInfo: () -> Unit
) {
    val isHealthy = setupState.isSetupComplete
    val isOsKilled = isAccessibilityEnabled && !isServiceConnected
    val statusColor = when {
        isHealthy -> Success
        isOsKilled -> Warning
        else -> Error
    }
    val statusLabel = when {
        isHealthy -> "Active & connected"
        isOsKilled -> "Enabled in Settings, but stopped by OS"
        else -> "Setup required (${setupState.totalSteps} step${if (setupState.totalSteps == 1) "" else "s"})"
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Accessibility Service",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = statusLabel,
                    color = statusColor,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isOsKilled) FontWeight.SemiBold else FontWeight.Normal
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "$activeModelSummary • $keySourceSummary",
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceVariant
            )

            // Systems Check recovery ONLY when the phone actually stopped/killed the app (Rule B)
            if (isOsKilled) {
                Spacer(modifier = Modifier.height(12.dp))
                Card(
                    shape = RoundedCornerShape(8.dp),
                    colors = CardDefaults.cardColors(containerColor = SurfaceContainerHigh),
                    border = BorderStroke(1.dp, Warning),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "OS stopped the background AccessibilityService",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            color = Warning
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "1. Tap 'Re-enable Accessibility' -> toggle FixPop OFF then ON\n" +
                                "2. Tap 'App Info / Autostart' -> enable Autostart & set Battery to 'No restrictions'\n" +
                                "3. Lock FixPop in Recents so the OS doesn't kill it",
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onOpenAccessibilitySettings,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Re-enable Accessibility Service")
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onOpenBatterySettings,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Battery Settings", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onOpenAppInfo,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("App Info / Autostart", fontSize = 12.sp)
                    }
                }
            }

            // Adaptive 1- or 2-step Guided Setup (Rule B: never asks for Display or Battery)
            if (!isHealthy && !isOsKilled) {
                Spacer(modifier = Modifier.height(12.dp))
                setupState.steps.forEach { step ->
                    GuidedSetupStepRow(
                        step = step,
                        totalSteps = setupState.totalSteps,
                        onStepAction = {
                            when (step.id) {
                                SetupStepId.ALLOW_RESTRICTED_SETTINGS -> onOpenRestrictedSettings()
                                SetupStepId.ENABLE_ACCESSIBILITY -> onOpenAccessibilitySettings()
                            }
                        },
                        onEscapeLinkClick = if (step.escapeLinkLabel != null) {
                            onRestrictedSettingsNotOnPhone
                        } else {
                            null
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun GuidedSetupStepRow(
    step: SetupStep,
    totalSteps: Int,
    onStepAction: () -> Unit,
    onEscapeLinkClick: (() -> Unit)?
) {
    Card(
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceContainerHigh),
        border = BorderStroke(
            width = 1.dp,
            color = when {
                step.isCompleted -> Success
                step.isUnlocked -> MaterialTheme.colorScheme.primary
                else -> OnSurfaceVariant.copy(alpha = 0.3f)
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            val prefix = if (totalSteps > 1) "Step ${step.stepNumber} of $totalSteps: " else ""
            Text(
                text = "$prefix${step.title}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = if (step.isCompleted) Success else MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = step.description,
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = onStepAction,
                enabled = step.isUnlocked,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (step.isCompleted) "${step.buttonLabel} (Done)" else step.buttonLabel)
            }
            if (step.escapeLinkLabel != null && onEscapeLinkClick != null && !step.isCompleted) {
                TextButton(
                    onClick = onEscapeLinkClick,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(step.escapeLinkLabel, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun NavigationCard(
    title: String,
    description: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceContainer),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(SurfaceContainerHigh, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                icon()
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "Navigate",
                tint = OnSurfaceVariant
            )
        }
    }
}

@Composable
private fun LiveDiagnosticsCard(
    healthSummary: String,
    logs: List<String>,
    recentTraces: List<String>,
    onRefresh: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Live Diagnostics (${logs.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onRefresh) { Text("Refresh") }
                    TextButton(onClick = onCopy) { Text("Copy") }
                    TextButton(onClick = onClear) { Text("Clear") }
                }
            }

            if (healthSummary.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(SurfaceContainerHigh)
                        .padding(10.dp)
                ) {
                    Text(
                        text = healthSummary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            if (logs.isEmpty()) {
                Text(
                    text = "No events logged yet. Type a trigger + Space (e.g. 'hello ?fix ') in another app then return here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant
                )
            } else {
                Text(
                    text = logs.take(28).joinToString("\n"),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = OnSurfaceVariant
                )
            }

            if (recentTraces.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Last input: ${recentTraces.first()}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    color = OnSurfaceVariant
                )
            }
        }
    }
}
