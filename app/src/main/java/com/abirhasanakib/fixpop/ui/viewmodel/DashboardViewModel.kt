// app/src/main/java/com/abirhasanakib/fixpop/ui/viewmodel/DashboardViewModel.kt
package com.abirhasanakib.fixpop.ui.viewmodel

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import android.view.accessibility.AccessibilityManager
import androidx.lifecycle.ViewModel
import com.abirhasanakib.fixpop.di.AppContainer
import com.abirhasanakib.fixpop.engine.EngineStateSnapshot
import com.abirhasanakib.fixpop.engine.SetupState
import com.abirhasanakib.fixpop.service.ServiceDiagnostics
import com.abirhasanakib.fixpop.service.TextReplaceService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * ViewModel for the Dashboard screen.
 *
 * Bridges [AppContainer.setupManager] (Rule B adaptive 2-step setup),
 * [AppContainer.engineStateRepository] (P6 unified engine snapshot), OS-kill detection,
 * and live diagnostic snapshots refreshed on screen resume.
 */
class DashboardViewModel(private val container: AppContainer) : ViewModel() {

    private val appContext: Context = container.appContext

    data class DashboardState(
        val isAccessibilityEnabled: Boolean = false,
        val isServiceConnected: Boolean = false,
        val isBatteryOptimizationIgnored: Boolean = false,
        val setupState: SetupState = SetupState(
            steps = emptyList(),
            totalSteps = 1,
            restrictedSettingsResolution = com.abirhasanakib.fixpop.engine.RestrictedSettingsResolution.NOT_APPLICABLE,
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
        val health = ServiceDiagnostics.healthSnapshot()

        _state.value = DashboardState(
            isAccessibilityEnabled = isEnabled,
            isServiceConnected = isConnected,
            isBatteryOptimizationIgnored = batteryExempt,
            setupState = engineSnap.setupState,
            engineState = engineSnap,
            diagnosticsHealthSummary = health.formatOneLine(),
            diagnosticLogs = ServiceDiagnostics.snapshot(),
            recentTraces = ServiceDiagnostics.traceSnapshot()
        )
    }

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
