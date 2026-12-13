// app/src/main/java/com/abirhasanakib/rephraz/engine/SetupManager.kt
package com.abirhasanakib.rephraz.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import com.abirhasanakib.rephraz.service.TextReplaceService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Identifiers for the two (and only two) guided onboarding setup steps under Rule B.
 * Display/overlay permission and battery/autostart are NEVER part of setup.
 */
enum class SetupStepId {
    ALLOW_RESTRICTED_SETTINGS,
    ENABLE_ACCESSIBILITY
}

/**
 * Resolution state for adaptive Step 1 (Allow Restricted Settings on Android 13+ sideloads).
 */
enum class RestrictedSettingsResolution {
    NOT_APPLICABLE,
    PENDING,
    OPENED_SETTINGS,
    NOT_ON_MY_PHONE
}

/**
 * A single guided step in onboarding setup.
 */
data class SetupStep(
    val id: SetupStepId,
    val stepNumber: Int,
    val title: String,
    val description: String,
    val buttonLabel: String,
    val isCompleted: Boolean,
    val isUnlocked: Boolean,
    val escapeLinkLabel: String? = null
)

/**
 * Adaptive guided setup state snapshot enforcing Rule B:
 * - Step 1 ("Allow Restricted Settings") appears ONLY when Android 13+ (SDK >= 33) AND sideloaded.
 * - Otherwise onboarding is automatically 1 step ("Turn on Accessibility").
 * - Step 1 carries an escape link "This option isn't on my phone" that marks it not-needed and unlocks Step 2.
 * - Setup is complete iff the accessibility service is actually running — regardless of how Step 1 was resolved.
 * - Display permission (overlay) and battery/autostart are NEVER part of setup.
 */
data class SetupState(
    val steps: List<SetupStep>,
    val totalSteps: Int,
    val restrictedSettingsResolution: RestrictedSettingsResolution,
    val isAccessibilityRunning: Boolean,
    val isSetupComplete: Boolean,
    val needsRestrictedSettingsStep: Boolean
)

/**
 * Exact Android Settings deep links for onboarding (Rule B) and post-setup Systems Check / Preview.
 */
object SettingsIntents {

    const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"
    const val PLAY_STORE_PACKAGE = "com.android.vending"

    /**
     * Step 1 deep link: opens Rephraz's exact App Info page where Android 13+ shows
     * the ⋮ -> "Allow restricted settings" option.
     */
    fun createRestrictedSettingsIntent(packageName: String): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Step 2 deep link: opens Android Accessibility Settings, passing component highlight extras
     * so supported Android/OEM builds scroll straight to Rephraz.
     */
    fun createAccessibilitySettingsIntent(
        packageName: String,
        serviceClassName: String = TextReplaceService::class.java.name
    ): Intent {
        val componentKey = "$packageName/$serviceClassName"
        val argsBundle = Bundle().apply {
            putString(EXTRA_FRAGMENT_ARG_KEY, componentKey)
        }
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            putExtra(EXTRA_FRAGMENT_ARG_KEY, componentKey)
            putExtra(EXTRA_SHOW_FRAGMENT_ARGS, argsBundle)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Preview-only deep link (NEVER part of setup — called only when user turns Preview ON).
     */
    fun createOverlayPermissionIntent(packageName: String): Intent {
        return Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.fromParts("package", packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Systems Check deep link (NEVER part of setup — used only if OS blocks/kills the app).
     */
    fun createBatteryOptimizationIntent(): Intent {
        return Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Detect whether the app was sideloaded (not installed via Google Play Store).
     */
    fun isSideloadedInstall(context: Context): Boolean {
        return try {
            val pm = context.packageManager
            val pkg = context.packageName
            val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val info = pm.getInstallSourceInfo(pkg)
                info.installingPackageName ?: info.initiatingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(pkg)
            }
            installer != PLAY_STORE_PACKAGE
        } catch (_: Exception) {
            true
        }
    }
}

/**
 * Engine manager for Rule B two-step adaptive guided setup.
 */
class SetupManager private constructor(
    private val prefs: android.content.SharedPreferences?,
    private val sdkIntProvider: () -> Int,
    private val isSideloadedProvider: () -> Boolean,
    private val isServiceRunningProvider: () -> Boolean
) {
    constructor(
        context: Context,
        sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
        isSideloadedProvider: () -> Boolean = { SettingsIntents.isSideloadedInstall(context.applicationContext) },
        isServiceRunningProvider: () -> Boolean = { TextReplaceService.instance != null }
    ) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        sdkIntProvider = sdkIntProvider,
        isSideloadedProvider = isSideloadedProvider,
        isServiceRunningProvider = isServiceRunningProvider
    )

    companion object {
        private const val PREFS_NAME = "rephraz_setup_prefs"
        private const val KEY_RESTRICTED_OPENED = "restricted_settings_opened"
        private const val KEY_RESTRICTED_NOT_ON_PHONE = "restricted_settings_not_on_phone"
        const val ESCAPE_LINK_TEXT = "This option isn't on my phone"

        fun createForTesting(
            sdkInt: Int = 34,
            isSideloaded: Boolean = true,
            isServiceRunningProvider: () -> Boolean = { false }
        ): SetupManager = SetupManager(
            prefs = null,
            sdkIntProvider = { sdkInt },
            isSideloadedProvider = { isSideloaded },
            isServiceRunningProvider = isServiceRunningProvider
        )
    }

    private val lock = Any()
    private var restrictedOpened: Boolean = false
    private var restrictedNotOnPhone: Boolean = false

    private val _state = MutableStateFlow(computeStateLocked())
    val state: StateFlow<SetupState> = _state.asStateFlow()

    init {
        synchronized(lock) {
            restrictedOpened = runCatching { prefs?.getBoolean(KEY_RESTRICTED_OPENED, false) }.getOrNull() ?: false
            restrictedNotOnPhone = runCatching { prefs?.getBoolean(KEY_RESTRICTED_NOT_ON_PHONE, false) }.getOrNull() ?: false
            _state.value = computeStateLocked()
        }
    }

    /**
     * Re-evaluate setup state (called on screen resume and service connect/disconnect).
     */
    fun refresh(): SetupState = synchronized(lock) {
        val next = computeStateLocked()
        _state.value = next
        next
    }

    /**
     * Record that the user tapped Step 1 to open App Info -> Allow Restricted Settings,
     * unlocking Step 2 on return.
     */
    fun markRestrictedSettingsOpened(): SetupState = synchronized(lock) {
        restrictedOpened = true
        runCatching { prefs?.edit()?.putBoolean(KEY_RESTRICTED_OPENED, true)?.apply() }
        val next = computeStateLocked()
        _state.value = next
        next
    }

    /**
     * Handle escape link "This option isn't on my phone": marks Step 1 not-needed and unlocks Step 2.
     */
    fun markRestrictedSettingsNotOnPhone(): SetupState = synchronized(lock) {
        restrictedNotOnPhone = true
        runCatching { prefs?.edit()?.putBoolean(KEY_RESTRICTED_NOT_ON_PHONE, true)?.apply() }
        val next = computeStateLocked()
        _state.value = next
        next
    }

    fun currentState(): SetupState = refresh()

    private fun computeStateLocked(): SetupState {
        val sdkInt = sdkIntProvider()
        val sideloaded = isSideloadedProvider()
        val isRunning = isServiceRunningProvider()
        val needsStep1 = sdkInt >= 33 && sideloaded

        val resolution = when {
            !needsStep1 -> RestrictedSettingsResolution.NOT_APPLICABLE
            restrictedNotOnPhone -> RestrictedSettingsResolution.NOT_ON_MY_PHONE
            restrictedOpened -> RestrictedSettingsResolution.OPENED_SETTINGS
            else -> RestrictedSettingsResolution.PENDING
        }

        val steps = if (needsStep1) {
            val step1Done = resolution == RestrictedSettingsResolution.OPENED_SETTINGS ||
                resolution == RestrictedSettingsResolution.NOT_ON_MY_PHONE ||
                isRunning
            listOf(
                SetupStep(
                    id = SetupStepId.ALLOW_RESTRICTED_SETTINGS,
                    stepNumber = 1,
                    title = "Allow Restricted Settings",
                    description = "Open App Info, tap the ⋮ menu in the top-right corner, and tap \"Allow restricted settings\".",
                    buttonLabel = "Open App Info",
                    isCompleted = step1Done,
                    isUnlocked = true,
                    escapeLinkLabel = ESCAPE_LINK_TEXT
                ),
                SetupStep(
                    id = SetupStepId.ENABLE_ACCESSIBILITY,
                    stepNumber = 2,
                    title = "Turn on Accessibility",
                    description = "Open Accessibility Settings, find Rephraz, and turn it on.",
                    buttonLabel = "Open Accessibility Settings",
                    isCompleted = isRunning,
                    isUnlocked = step1Done,
                    escapeLinkLabel = null
                )
            )
        } else {
            listOf(
                SetupStep(
                    id = SetupStepId.ENABLE_ACCESSIBILITY,
                    stepNumber = 1,
                    title = "Turn on Accessibility",
                    description = "Open Accessibility Settings, find Rephraz, and turn it on.",
                    buttonLabel = "Open Accessibility Settings",
                    isCompleted = isRunning,
                    isUnlocked = true,
                    escapeLinkLabel = null
                )
            )
        }

        return SetupState(
            steps = steps,
            totalSteps = steps.size,
            restrictedSettingsResolution = resolution,
            isAccessibilityRunning = isRunning,
            isSetupComplete = isRunning,
            needsRestrictedSettingsStep = needsStep1
        )
    }
}
