// app/src/main/java/com/abirhasanakib/fixpop/ui/viewmodel/DashboardViewModel.kt
package com.abirhasanakib.fixpop.ui.viewmodel

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import android.view.accessibility.AccessibilityManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
     * Detects when Android Settings shows the service enabled but the OS killed/unbound it.
     */
    fun refreshState() {
        val isEnabled = checkAccessibilityServiceEnabled()
        val isConnected = TextReplaceService.instance != null
        val batteryExempt = checkBatteryOptimizationIgnored()

        if (isEnabled && !isConnected) {
            if (!lastLoggedOsKilled) {
                lastLoggedOsKilled = true
                ServiceDiagnostics.log(
                    "OS_KILLED_DETECTED",
                    "enabled_in_settings=true instance=null (MIUI/HyperOS background stop)"
                )
            }
        } else {
            lastLoggedOsKilled = false
        }

        val engineSnap = container.engineStateRepository.refreshSystemChecks(
            isAccessibilityEnabled = isEnabled,
            isAccessibilityRunning = isConnected,
            isBatteryOptimizationExempt = batteryExempt
        )
        publishState(engineSnap, isEnabled, isConnected, batteryExempt)
    }

    private fun publishState(
        engineSnap: EngineStateSnapshot,
        isEnabledOverride: Boolean? = null,
        isConnectedOverride: Boolean? = null,
        batteryExemptOverride: Boolean? = null
    ) {
        val isEnabled = isEnabledOverride ?: engineSnap.systemsCheck.isAccessibilityEnabled
        val isConnected = isConnectedOverride ?: engineSnap.isServiceRunning
        val batteryExempt = batteryExemptOverride ?: engineSnap.systemsCheck.isBatteryOptimizationExempt
        val health = ServiceDiagnostics.healthSnapshot()

        val activeKeys = container.keyManager.getKeys(engineSnap.activeProvider).size
        val totalKeys = com.abirhasanakib.fixpop.data.secure.KeyManager.Provider.entries
            .sumOf { container.keyManager.getKeys(it).size }
        val effectiveQuota = container.quotaTracker.getModelQuota(engineSnap.effectiveModel)
        val resetLabel = UserMessages.formatApproxResetTime(
            effectiveQuota.exhaustedUntilMs ?: container.quotaTracker.nextResetEpochMs()
        )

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
            diagnosticsHealthSummary = health.formatOneLine(),
            diagnosticLogs = ServiceDiagnostics.snapshot(),
            recentTraces = ServiceDiagnostics.traceSnapshot()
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

    private fun checkAccessibilityServiceEnabled(): Boolean {
        val am = appContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return false

        val enabledServices = am.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        )

        val expectedComponent = ComponentName(appContext, TextReplaceService::class.java)

        return enabledServices.any { info ->
            val serviceComponent = info.resolveInfo?.serviceInfo?.let {
                ComponentName(it.packageName, it.name)
            }
            serviceComponent == expectedComponent
        }
    }

    private fun checkBatteryOptimizationIgnored(): Boolean {
        return try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(appContext.packageName) == true
        } catch (_: Exception) {
            false
        }
    }
}
