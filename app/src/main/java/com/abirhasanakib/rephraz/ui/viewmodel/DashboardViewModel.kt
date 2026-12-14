// app/src/main/java/com/abirhasanakib/rephraz/ui/viewmodel/DashboardViewModel.kt
package com.abirhasanakib.rephraz.ui.viewmodel

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.di.AppContainer
import com.abirhasanakib.rephraz.engine.EngineStateSnapshot
import com.abirhasanakib.rephraz.engine.ModelQuotaInfo
import com.abirhasanakib.rephraz.engine.RestrictedSettingsResolution
import com.abirhasanakib.rephraz.engine.SetupState
import com.abirhasanakib.rephraz.engine.UserMessages
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
import com.abirhasanakib.rephraz.service.TextReplaceService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * ViewModel for the Home (Dashboard) and Setup & Permissions screens.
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
        val isSetupIncomplete: Boolean = false,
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
     * source shared with Diagnostics so Home never reports Inactive while Connected.
     */
    fun refreshState() {
        val serviceConnected = runCatching { TextReplaceService.isServiceConnected() }
            .onFailure { err ->
                runCatching { Log.w(TAG, "Service connection check failed", err) }
            }
            .getOrDefault(false)
        val isEnabled = serviceConnected || checkAccessibilityServiceEnabled()
        val batteryExempt = checkBatteryOptimizationIgnored()

        if (serviceConnected) {
            OnboardingViewModel.markSetupEverCompleted(appContext)
        }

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

        if (isConnected) {
            OnboardingViewModel.markSetupEverCompleted(appContext)
        }

        val activeKeys = runCatching {
            container.keyManager.getKeys(engineSnap.activeProvider).size
        }.getOrDefault(0)
        val totalKeys = runCatching {
            KeyManager.Provider.entries.sumOf { container.keyManager.getKeys(it).size }
        }.getOrDefault(0)

        val setupEverCompleted = OnboardingViewModel.isSetupEverCompleted(appContext)
        val skippedIncomplete = OnboardingViewModel.isSkippedOnboardingIncomplete(appContext)
        val isSetupIncomplete = !isConnected && !setupEverCompleted && (skippedIncomplete || totalKeys == 0)

        // Today's Limit reflects the active provider's selected model
        val activeModelId = engineSnap.effectiveModel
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
        }.getOrDefault("midnight")

        _state.value = DashboardState(
            isAccessibilityEnabled = isEnabled,
            isServiceConnected = isConnected,
            isBatteryOptimizationIgnored = batteryExempt,
            activeProviderKeyCount = activeKeys,
            totalKeyCount = totalKeys,
            isSetupIncomplete = isSetupIncomplete,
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
