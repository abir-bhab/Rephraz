// app/src/main/java/com/swiftslate/ui/viewmodel/DashboardViewModel.kt
package com.swiftslate.ui.viewmodel

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.lifecycle.ViewModel
import com.swiftslate.service.ServiceDiagnostics
import com.swiftslate.service.TextReplaceService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * ViewModel for the Dashboard screen.
 *
 * Manages service permissions, OS-kill detection (MIUI/HyperOS), battery optimization state,
 * and live diagnostic snapshots refreshed on screen resume.
 */
class DashboardViewModel(private val appContext: Context) : ViewModel() {

    data class DashboardState(
        /** Whether the TextReplaceService is currently enabled in Accessibility Settings */
        val isAccessibilityEnabled: Boolean = false,
        /** Whether TextReplaceService.onServiceConnected() is actively bound in this process */
        val isServiceConnected: Boolean = false,
        /** Whether SYSTEM_ALERT_WINDOW permission is granted */
        val isOverlayPermissionGranted: Boolean = false,
        /** Whether TextFix is exempt from Android/MIUI battery optimizations */
        val isBatteryOptimizationIgnored: Boolean = false,
        /** Whether the app was sideloaded (not from Play Store) — relevant for Android 13+ restricted settings */
        val isSideloaded: Boolean = false,
        /** Android SDK version for conditional UI guidance */
        val sdkVersion: Int = Build.VERSION.SDK_INT,
        /** Compact live health header for one-screenshot troubleshooting */
        val diagnosticsHealthSummary: String = "",
        /** Recent in-memory milestone/error trace from TextReplaceService */
        val diagnosticLogs: List<String> = emptyList(),
        /** Recent keystroke traces kept separate from milestones */
        val recentTraces: List<String> = emptyList()
    )

    private val _state = MutableStateFlow(DashboardState())
    val state: StateFlow<DashboardState> = _state.asStateFlow()

    private var lastLoggedOsKilled: Boolean = false

    init {
        refreshState()
    }

    /**
     * Refresh all permission, battery, and service states.
     * Detects when Android Settings shows the service enabled but the OS (e.g. MIUI/HyperOS)
     * killed or unbound the service instance, logging `OS_KILLED_DETECTED` once per occurrence.
     */
    fun refreshState() {
        val isEnabled = checkAccessibilityServiceEnabled()
        val isConnected = TextReplaceService.instance != null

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

        val health = ServiceDiagnostics.healthSnapshot()
        _state.value = DashboardState(
            isAccessibilityEnabled = isEnabled,
            isServiceConnected = isConnected,
            isOverlayPermissionGranted = Settings.canDrawOverlays(appContext),
            isBatteryOptimizationIgnored = checkBatteryOptimizationIgnored(),
            isSideloaded = checkSideloaded(),
            sdkVersion = Build.VERSION.SDK_INT,
            diagnosticsHealthSummary = health.formatOneLine(),
            diagnosticLogs = ServiceDiagnostics.snapshot(),
            recentTraces = ServiceDiagnostics.traceSnapshot()
        )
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
        } catch (e: Exception) {
            false
        }
    }

    private fun checkSideloaded(): Boolean {
        return try {
            val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                appContext.packageManager
                    .getInstallSourceInfo(appContext.packageName)
                    .installingPackageName
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getInstallerPackageName(appContext.packageName)
            }
            installer != "com.android.vending"
        } catch (e: Exception) {
            true
        }
    }
}
