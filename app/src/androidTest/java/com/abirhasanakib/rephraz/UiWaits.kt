package com.abirhasanakib.rephraz

import android.app.UiAutomation
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice

/**
 * Condition-based replacement for fixed sleeps: blocks until the UI is idle (animations, recomposition,
 * layout settled) or the bounded timeout elapses. Never a readiness assumption on its own; callers still
 * wait for the concrete element they need with [ELEMENT_TIMEOUT_MS].
 *
 * Always preserves [UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES] so acquiring [UiDevice]
 * never causes Android to unbind [com.abirhasanakib.rephraz.service.TextReplaceService].
 */
internal const val ELEMENT_TIMEOUT_MS = 10_000L
internal const val IDLE_TIMEOUT_MS = 3_000L

internal fun ensureNonSuppressingUiAutomation() {
    Configurator.getInstance().setUiAutomationFlags(
        UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
    )
}

internal fun settleUi(timeoutMs: Long = IDLE_TIMEOUT_MS) {
    ensureNonSuppressingUiAutomation()
    UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).waitForIdle(timeoutMs)
}
