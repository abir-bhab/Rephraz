// app/src/main/java/com/swiftslate/ui/viewmodel/DashboardViewModel.kt
package com.swiftslate.ui.viewmodel

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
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
 * Manages the state of service permissions and status indicators.
 * State is refreshed on every screen resume (not just on composition)
 * to reflect changes made in external Settings screens.
 */
class DashboardViewModel(private val appContext: Context) : ViewModel() {

    data class DashboardState(
        /** Whether the TextReplaceService is currently enabled in Accessibility Settings */
        val isAccessibilityEnabled: Boolean = false,
        /** Whether TextReplaceService.onServiceConnected() is actively bound in this process */
        val isServiceConnected: Boolean = false,
        /** Whether SYSTEM_ALERT_WINDOW permission is granted for the overlay indicator */
        val isOverlayPermissionGranted: Boolean = false,
        /** Whether the app was sideloaded (not from Play Store) — relevant for Android 13+ restricted settings */
        val isSideloaded: Boolean = false,
        /** Android SDK version for conditional UI guidance */
        val sdkVersion: Int = android.os.Build.VERSION.SDK_INT,
        /** Recent in-memory diagnostic trace from TextReplaceService */
        val diagnosticLogs: List<String> = emptyList()
    )

    private val _state = MutableStateFlow(DashboardState())
    val state: StateFlow<DashboardState> = _state.asStateFlow()

    init {
        refreshState()
    }

    /**
     * Refresh all permission and service states.
     * Called on screen resume and after returning from Settings intents.
     */
    fun refreshState() {
        _state.value = DashboardState(
            isAccessibilityEnabled = checkAccessibilityServiceEnabled(),
            isServiceConnected = TextReplaceService.instance != null,
            isOverlayPermissionGranted = Settings.canDrawOverlays(appContext),
            isSideloaded = checkSideloaded(),
            sdkVersion = android.os.Build.VERSION.SDK_INT,
            diagnosticLogs = ServiceDiagnostics.snapshot()
        )
    }

    fun clearDiagnostics() {
        ServiceDiagnostics.clear()
        refreshState()
    }

    /**
     * Check if TextReplaceService is currently enabled in the system's
     * Accessibility Settings.
     *
     * Uses AccessibilityManager.getEnabledAccessibilityServiceList() which
     * is the reliable way to check — parsing the Settings.Secure string
     * directly is fragile across OEMs.
     */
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

    /**
     * Check if the app was installed from a source other than the Play Store.
     *
     * On Android 13+ (API 33), sideloaded apps have their Accessibility Services
     * blocked by default under "Restricted Settings". Users must manually
     * navigate to App Info → "Allow restricted settings" to enable the service.
     */
    private fun checkSideloaded(): Boolean {
        return try {
            val installer = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                appContext.packageManager
                    .getInstallSourceInfo(appContext.packageName)
                    .installingPackageName
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getInstallerPackageName(appContext.packageName)
            }
            // Play Store installer package is "com.android.vending"
            installer != "com.android.vending"
        } catch (e: Exception) {
            true // Assume sideloaded if we can't determine
        }
    }
}
