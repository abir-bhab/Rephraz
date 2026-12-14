// app/src/main/java/com/abirhasanakib/rephraz/engine/SetupManager.kt
package com.abirhasanakib.rephraz.engine

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
import com.abirhasanakib.rephraz.service.TextReplaceService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Identifiers for the three setup items shown in onboarding Step 2 and the Home setup card:
 * 1. Allow restricted settings (Android 13+ sideloads)
 * 2. Turn on accessibility
 * 3. Battery No restrictions
 */
enum class SetupStepId {
    ALLOW_RESTRICTED_SETTINGS,
    ENABLE_ACCESSIBILITY,
    BATTERY_UNRESTRICTED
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
 * Which Android system screen was launched by [SettingsIntents.openBatteryOptimizationSettings].
 */
enum class BatteryIntentLaunchResult {
    REQUEST_IGNORE_DIALOG,
    APP_DETAILS_FALLBACK,
    FAILED
}

/**
 * A single guided setup item in onboarding Step 2 / Home setup card.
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
 * Adaptive guided setup state snapshot:
 * - Step 1 ("Allow restricted settings") appears on Android 13+ (SDK >= 33) sideloads and is
 *   marked completed ONLY when truly proven allowed (Accessibility service enabled or running,
 *   or not applicable). Merely opening App Info never produces a false green check.
 * - Step 2 ("Turn on accessibility") is completed when the AccessibilityService is connected.
 * - Step 3 ("Battery No restrictions") is completed when PowerManager.isIgnoringBatteryOptimizations
 *   returns true for this package.
 */
data class SetupState(
    val steps: List<SetupStep>,
    val totalSteps: Int,
    val restrictedSettingsResolution: RestrictedSettingsResolution,
    val isAccessibilityRunning: Boolean,
    val isBatteryUnrestricted: Boolean = false,
    val isSetupComplete: Boolean,
    val needsRestrictedSettingsStep: Boolean
)

/**
 * Exact Android Settings deep links for onboarding, Home setup card, and Setup & Permissions.
 */
object SettingsIntents {

    const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"
    const val PLAY_STORE_PACKAGE = "com.android.vending"

    /**
     * Opens Rephraz's exact App Info page where Android 13+ shows
     * the ⋮ -> "Allow restricted settings" option (and Power / Battery on OEMs).
     */
    fun createRestrictedSettingsIntent(packageName: String): Intent {
        return createAppDetailsSettingsIntent(packageName)
    }

    /**
     * Opens Rephraz's own App Info page directly (never an app list).
     */
    fun createAppDetailsSettingsIntent(packageName: String): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Opens Android Accessibility Settings, passing component highlight extras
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
     * Primary universal battery optimization intent: opens the standard Android system dialog
     * requesting "Ignore battery optimizations / No restrictions" directly for this package.
     * Never opens an app list.
     */
    fun createRequestIgnoreBatteryOptimizationsIntent(packageName: String): Intent {
        return Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.fromParts("package", packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Pure-JVM testable descriptor for a per-package battery optimization intent.
     */
    data class BatteryIntentSpec(
        val action: String,
        val dataUri: String
    )

    /**
     * Ordered universal battery-fix intent specs for this package only:
     * 1. [Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS] with `package:<packageName>`
     * 2. Fallback [Settings.ACTION_APPLICATION_DETAILS_SETTINGS] with `package:<packageName>`
     *    (where Pixel/stock Android has App battery usage -> Unrestricted, Samsung has Battery ->
     *    Unrestricted, and Xiaomi/MIUI/HyperOS has Power / Battery saver -> No restrictions).
     *
     * Never includes [Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS] (the generic app list).
     */
    fun batteryOptimizationIntentSpecs(packageName: String): List<BatteryIntentSpec> = listOf(
        BatteryIntentSpec(
            action = Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            dataUri = "package:$packageName"
        ),
        BatteryIntentSpec(
            action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            dataUri = "package:$packageName"
        )
    )

    fun createBatteryOptimizationIntentChain(packageName: String): List<Intent> = listOf(
        createRequestIgnoreBatteryOptimizationsIntent(packageName),
        createAppDetailsSettingsIntent(packageName)
    )

    /**
     * Launches the best available per-package battery optimization screen directly for Rephraz.
     * Tries the standard direct request dialog first, then falls back to Rephraz's App Info page.
     * Never opens a generic app list.
     */
    fun openBatteryOptimizationSettings(context: Context): BatteryIntentLaunchResult {
        val pkg = context.packageName
        val primary = createRequestIgnoreBatteryOptimizationsIntent(pkg)
        val primaryLaunched = runCatching {
            val pm = context.packageManager
            if (primary.resolveActivity(pm) != null) {
                context.startActivity(primary)
                true
            } else {
                false
            }
        }.getOrDefault(false)

        if (primaryLaunched) {
            ServiceDiagnostics.log("BATTERY_INTENT", "path=request_ignore_dialog pkg=$pkg")
            return BatteryIntentLaunchResult.REQUEST_IGNORE_DIALOG
        }

        val fallback = createAppDetailsSettingsIntent(pkg)
        val fallbackLaunched = runCatching {
            context.startActivity(fallback)
            true
        }.getOrDefault(false)

        return if (fallbackLaunched) {
            ServiceDiagnostics.log("BATTERY_INTENT", "path=app_details_fallback pkg=$pkg")
            BatteryIntentLaunchResult.APP_DETAILS_FALLBACK
        } else {
            ServiceDiagnostics.log("BATTERY_INTENT", "path=failed pkg=$pkg")
            BatteryIntentLaunchResult.FAILED
        }
    }

    /**
     * Authoritative Android OS signal proving this package is exempt from Doze / battery restrictions.
     */
    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        return try {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Checks whether [TextReplaceService] is currently enabled in Android Accessibility Settings.
     */
    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        return try {
            val am = context.applicationContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                ?: return false
            val enabledServices = am.getEnabledAccessibilityServiceList(
                AccessibilityServiceInfo.FEEDBACK_ALL_MASK
            ) ?: return false
            val expectedComponent = ComponentName(context.applicationContext, TextReplaceService::class.java)
            enabledServices.any { info ->
                val serviceInfo = info?.resolveInfo?.serviceInfo ?: return@any false
                val pkg = serviceInfo.packageName?.takeIf { it.isNotBlank() } ?: return@any false
                val cls = serviceInfo.name?.takeIf { it.isNotBlank() } ?: return@any false
                ComponentName(pkg, cls) == expectedComponent
            }
        } catch (_: Exception) {
            false
        }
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
 * Engine manager for the 3-item adaptive guided setup (Restricted Settings, Accessibility, Battery).
 */
class SetupManager private constructor(
    private val prefs: android.content.SharedPreferences?,
    private val sdkIntProvider: () -> Int,
    private val isSideloadedProvider: () -> Boolean,
    private val isServiceRunningProvider: () -> Boolean,
    private val isAccessibilityEnabledProvider: () -> Boolean,
    private val isBatteryUnrestrictedProvider: () -> Boolean
) {
    constructor(
        context: Context,
        sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
        isSideloadedProvider: () -> Boolean = { SettingsIntents.isSideloadedInstall(context.applicationContext) },
        isServiceRunningProvider: () -> Boolean = { TextReplaceService.instance != null },
        isAccessibilityEnabledProvider: () -> Boolean = {
            TextReplaceService.instance != null ||
                SettingsIntents.isAccessibilityServiceEnabled(context.applicationContext)
        },
        isBatteryUnrestrictedProvider: () -> Boolean = {
            SettingsIntents.isBatteryOptimizationIgnored(context.applicationContext)
        }
    ) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        sdkIntProvider = sdkIntProvider,
        isSideloadedProvider = isSideloadedProvider,
        isServiceRunningProvider = isServiceRunningProvider,
        isAccessibilityEnabledProvider = isAccessibilityEnabledProvider,
        isBatteryUnrestrictedProvider = isBatteryUnrestrictedProvider
    )

    companion object {
        private const val PREFS_NAME = "rephraz_setup_prefs"
        private const val KEY_RESTRICTED_OPENED = "restricted_settings_opened"
        private const val KEY_RESTRICTED_NOT_ON_PHONE = "restricted_settings_not_on_phone"
        const val ESCAPE_LINK_TEXT = "This option isn't on my phone"

        fun createForTesting(
            sdkInt: Int = 34,
            isSideloaded: Boolean = true,
            isServiceRunningProvider: () -> Boolean = { false },
            isAccessibilityEnabledProvider: () -> Boolean = isServiceRunningProvider,
            isBatteryUnrestrictedProvider: () -> Boolean = { false }
        ): SetupManager = SetupManager(
            prefs = null,
            sdkIntProvider = { sdkInt },
            isSideloadedProvider = { isSideloaded },
            isServiceRunningProvider = isServiceRunningProvider,
            isAccessibilityEnabledProvider = isAccessibilityEnabledProvider,
            isBatteryUnrestrictedProvider = isBatteryUnrestrictedProvider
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
     * Record that the user tapped Step 1 to open App Info -> Allow Restricted Settings.
     * Unlocks Step 2 on return, but NEVER marks Step 1 as completed until proven allowed.
     */
    fun markRestrictedSettingsOpened(): SetupState = synchronized(lock) {
        restrictedOpened = true
        runCatching { prefs?.edit()?.putBoolean(KEY_RESTRICTED_OPENED, true)?.apply() }
        val next = computeStateLocked()
        _state.value = next
        next
    }

    /**
     * Handle escape link "This option isn't on my phone": hides Step 1 in UI and unlocks Step 2.
     */
    fun markRestrictedSettingsNotOnPhone(): SetupState = synchronized(lock) {
        restrictedNotOnPhone = true
        runCatching { prefs?.edit()?.putBoolean(KEY_RESTRICTED_NOT_ON_PHONE, true)?.apply() }
        val next = computeStateLocked()
        _state.value = next
        next
    }

    /**
     * Reset persisted and in-memory restricted-settings flags (for deterministic tests).
     */
    internal fun resetForTesting(): SetupState = synchronized(lock) {
        restrictedOpened = false
        restrictedNotOnPhone = false
        runCatching { prefs?.edit()?.clear()?.commit() }
        val next = computeStateLocked()
        _state.value = next
        next
    }

    fun currentState(): SetupState = refresh()

    private fun computeStateLocked(): SetupState {
        val sdkInt = sdkIntProvider()
        val sideloaded = isSideloadedProvider()
        val isRunning = isServiceRunningProvider()
        val isAccessibilityEnabled = isRunning || isAccessibilityEnabledProvider()
        val isBatteryUnrestricted = isBatteryUnrestrictedProvider()
        val needsStep1 = sdkInt >= 33 && sideloaded

        val resolution = when {
            !needsStep1 -> RestrictedSettingsResolution.NOT_APPLICABLE
            restrictedNotOnPhone -> RestrictedSettingsResolution.NOT_ON_MY_PHONE
            restrictedOpened -> RestrictedSettingsResolution.OPENED_SETTINGS
            else -> RestrictedSettingsResolution.PENDING
        }

        // Strict proof rule: Restricted settings is completed ONLY when truly proven allowed
        // (Accessibility service enabled or running on Android 13+, or not applicable).
        // Merely opening App Info leaves it pending (never a false green check).
        val restrictedProvenAllowed = !needsStep1 || isAccessibilityEnabled
        val step2Unlocked = restrictedProvenAllowed || restrictedOpened || restrictedNotOnPhone

        val steps = buildList {
            var nextNum = 1
            if (needsStep1) {
                add(
                    SetupStep(
                        id = SetupStepId.ALLOW_RESTRICTED_SETTINGS,
                        stepNumber = nextNum++,
                        title = "Allow restricted settings",
                        description = "Open App info, tap the ⋮ menu in the top-right corner, and tap \"Allow restricted settings\".",
                        buttonLabel = "Open App Settings",
                        isCompleted = restrictedProvenAllowed,
                        isUnlocked = true,
                        escapeLinkLabel = ESCAPE_LINK_TEXT
                    )
                )
            }
            add(
                SetupStep(
                    id = SetupStepId.ENABLE_ACCESSIBILITY,
                    stepNumber = nextNum++,
                    title = "Turn on accessibility",
                    description = "Open Accessibility Settings, find Rephraz, and turn it on.",
                    buttonLabel = "Open Accessibility Settings",
                    isCompleted = isRunning,
                    isUnlocked = step2Unlocked,
                    escapeLinkLabel = null
                )
            )
            add(
                SetupStep(
                    id = SetupStepId.BATTERY_UNRESTRICTED,
                    stepNumber = nextNum,
                    title = "Battery No restrictions",
                    description = "Allow Rephraz to stay active in the background (App info › Power › No restrictions).",
                    buttonLabel = "Open Battery Settings",
                    isCompleted = isBatteryUnrestricted,
                    isUnlocked = true,
                    escapeLinkLabel = null
                )
            )
        }

        val allStepsComplete = restrictedProvenAllowed && isRunning && isBatteryUnrestricted

        return SetupState(
            steps = steps,
            totalSteps = steps.size,
            restrictedSettingsResolution = resolution,
            isAccessibilityRunning = isRunning,
            isBatteryUnrestricted = isBatteryUnrestricted,
            isSetupComplete = allStepsComplete,
            needsRestrictedSettingsStep = needsStep1
        )
    }
}
