// app/src/main/java/com/abirhasanakib/fixpop/ui/viewmodel/DashboardViewModel.kt
package com.abirhasanakib.fixpop.ui.viewmodel

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.di.AppContainer
import com.abirhasanakib.fixpop.engine.EngineStateSnapshot
import com.abirhasanakib.fixpop.engine.ModelQuotaInfo
import com.abirhasanakib.fixpop.engine.RestrictedSettingsResolution
import com.abirhasanakib.fixpop.engine.SetupState
import com.abirhasanakib.fixpop.engine.UserMessages
import com.abirhasanakib.fixpop.service.ServiceDiagnostics
import com.abirhasanakib.fixpop.service.TextReplaceService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * ViewModel for the Home (Dashboard) screen.
 *
 * Bridges [AppContainer.setupManager], [AppContainer.engineStateRepository],
 * [AppContainer.quotaTracker], OS-kill detection, and live system checks.
 */
class DashboardViewModel(private val container: AppContainer) : ViewModel() {

    companion object {
        private const val TAG = "DashboardViewModel"
    }

    private val appContext: Context = container.appContext

    data class DashboardState(
        val isAccessibilityEnabled: Boolean = false,
        val isServiceConnected: Boolean = false,
        val isBatteryOptimizationIgnored: Boolean = false,
        val activeProviderKeyCount: Int = 0,
        val totalKeyCount: Int = 0,
        val effectiveModelQuota: ModelQuotaInfo? = null,
        val nextQuotaResetLabel: String = "",
        val setupState: SetupState = SetupState(
            steps = emptyList(),
            totalSteps = 1,
            restrictedSettingsResolution = RestrictedSettingsResolution.NOT_APPLICABLE,
            isAccessibilityRunning = false,
            isSetupComplete = false,
            needsRestrictedSettingsStep = false
        ),
        val engineState: EngineStateSnapshot = EngineStateSnapshot(),
        val diagnosticsHealthSummary: String = "",
        val diagnosticLogs: List<String> = emptyList(),
        val recentTraces: List<String> = emptyList()
    )

    private val _state = MutableStateFlow(DashboardState())
    val state: StateFlow<DashboardState> = _state.asStateFlow()

    private var lastLoggedOsKilled: Boolean = false

    init {
        refreshState()
        viewModelScope.launch {
            container.engineStateRepository.state.collect { snap ->
                publishState(snap)
            }
        }
    }

    /**
     * Refresh all setup, systems-check, engine state, and diagnostic snapshots.
     * Derives connection state from the canonical [TextReplaceService.isServiceConnected]
     * source shared with Diagnostics so Home never reports Inactive while Connected (Item 8).
     */
    fun refreshState() {
        val serviceConnected = runCatching { TextReplaceService.isServiceConnected() }
            .onFailure { err ->
                runCatching { Log.w(TAG, "Service connection check failed", err) }
            }
            .getOrDefault(false)
        val isEnabled = serviceConnected || checkAccessibilityServiceEnabled()
        val batteryExempt = checkBatteryOptimizationIgnored()

        if (isEnabled && !serviceConnected) {
            if (!lastLoggedOsKilled) {
                lastLoggedOsKilled = true
                ServiceDiagnostics.log(
                    "OS_KILLED_DETECTED",
                    "enabled_in_settings=true connected=false (MIUI/HyperOS background stop)"
                )
            }
        } else {
            lastLoggedOsKilled = false
        }

        val engineSnap = container.engineStateRepository.refreshSystemChecks(
            isAccessibilityEnabled = isEnabled,
            isAccessibilityRunning = serviceConnected,
            isBatteryOptimizationExempt = batteryExempt
        )
        publishState(engineSnap, isEnabled, serviceConnected, batteryExempt)
    }

    private fun publishState(
        engineSnap: EngineStateSnapshot,
        isEnabledOverride: Boolean? = null,
        isConnectedOverride: Boolean? = null,
        batteryExemptOverride: Boolean? = null
    ) {
        val liveConnected = runCatching { TextReplaceService.isServiceConnected() }.getOrDefault(false)
        val isConnected = (isConnectedOverride ?: engineSnap.isServiceRunning) || liveConnected
        val isEnabled = (isEnabledOverride ?: engineSnap.systemsCheck.isAccessibilityEnabled) || isConnected
        val batteryExempt = batteryExemptOverride ?: engineSnap.systemsCheck.isBatteryOptimizationExempt
        val healthSummary = runCatching { ServiceDiagnostics.healthSnapshot().formatOneLine() }.getOrDefault("")

        val activeKeys = runCatching {
            container.keyManager.getKeys(engineSnap.activeProvider).size
        }.getOrDefault(0)
        val totalKeys = runCatching {
            KeyManager.Provider.entries.sumOf { container.keyManager.getKeys(it).size }
        }.getOrDefault(0)

        // Item 3: headline model & quota reflect the model actually in use (activeRuntimeModel)
        val activeModelId = engineSnap.activeRuntimeModel.ifBlank { engineSnap.effectiveModel }
        val effectiveQuota = runCatching {
            container.quotaTracker.getModelQuota(activeModelId)
        }.onFailure { err ->
            runCatching { Log.w(TAG, "Quota lookup failed for $activeModelId", err) }
            ServiceDiagnostics.log("HOME_QUOTA_ERR", "${err.javaClass.simpleName}: ${err.message}")
        }.getOrElse {
            ModelQuotaInfo(
                modelId = activeModelId,
                todayCount = 0,
                dailyLimit = null,
                exhaustedUntilMs = null,
                isExhausted = false
            )
        }
        val resetLabel = runCatching {
            UserMessages.formatApproxResetTime(
                effectiveQuota.exhaustedUntilMs ?: container.quotaTracker.nextResetEpochMs()
            )
        }.onFailure { err ->
            runCatching { Log.w(TAG, "Reset-time format failed", err) }
        }.getOrDefault("tomorrow")

        _state.value = DashboardState(
            isAccessibilityEnabled = isEnabled,
            isServiceConnected = isConnected,
            isBatteryOptimizationIgnored = batteryExempt,
            activeProviderKeyCount = activeKeys,
            totalKeyCount = totalKeys,
            effectiveModelQuota = effectiveQuota,
            nextQuotaResetLabel = resetLabel,
            setupState = engineSnap.setupState,
            engineState = engineSnap,
            diagnosticsHealthSummary = healthSummary,
            diagnosticLogs = runCatching { ServiceDiagnostics.snapshot() }.getOrDefault(emptyList()),
            recentTraces = runCatching { ServiceDiagnostics.traceSnapshot() }.getOrDefault(emptyList())
        )
    }

    fun resolveAppDisplayName(packageName: String): String =
        UiFormatters.resolveAppDisplayName(appContext, packageName)

    fun formatRelativeTime(timestampMs: Long): String =
        UiFormatters.formatRelativeTime(timestampMs)

    fun markRestrictedSettingsOpened() {
        container.setupManager.markRestrictedSettingsOpened()
        refreshState()
    }

    fun markRestrictedSettingsNotOnPhone() {
        container.setupManager.markRestrictedSettingsNotOnPhone()
        refreshState()
    }

    fun clearDiagnostics() {
        ServiceDiagnostics.clear()
        refreshState()
    }

    fun exportDiagnosticsReport(): String = ServiceDiagnostics.exportReport()

    private fun checkAccessibilityServiceEnabled(): Boolean = runCatching {
        val am = appContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return@runCatching false

        val enabledServices = am.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        ) ?: return@runCatching false

        val expectedComponent = ComponentName(appContext, TextReplaceService::class.java)

        enabledServices.any { info ->
            val serviceInfo = info?.resolveInfo?.serviceInfo ?: return@any false
            val pkg = serviceInfo.packageName?.takeIf { it.isNotBlank() } ?: return@any false
            val cls = serviceInfo.name?.takeIf { it.isNotBlank() } ?: return@any false
            ComponentName(pkg, cls) == expectedComponent
        }
    }.onFailure { err ->
        runCatching { Log.w(TAG, "Accessibility service check failed", err) }
        ServiceDiagnostics.log("ACCESSIBILITY_CHECK_ERR", "${err.javaClass.simpleName}: ${err.message}")
    }.getOrDefault(false)

    private fun checkBatteryOptimizationIgnored(): Boolean {
        return try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(appContext.packageName) == true
        } catch (_: Exception) {
            false
        }
    }
}
