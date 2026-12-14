// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/SetupPermissionsScreen.kt
package com.abirhasanakib.rephraz.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.engine.KeyStatus
import com.abirhasanakib.rephraz.engine.SettingsIntents
import com.abirhasanakib.rephraz.engine.SetupStepId
import com.abirhasanakib.rephraz.ui.components.RephrazDividedCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazScreenHeader
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.DashboardViewModel

/**
 * Setup & Permissions screen matching Screen 22:
 * - Full-screen contextual route (no bottom bar)
 * - Exactly 4 checks in one divided panel:
 *   1. Accessibility service
 *   2. Allow restricted settings
 *   3. Battery unrestricted
 *   4. API key
 * - "On" in mint when passing; "Needs action" + "Fix" in amber when failing
 * - Quiet banking apps note at the bottom
 */
@Composable
fun SetupPermissionsScreen(
    viewModel: DashboardViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToKeys: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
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

    val accessibilityOk = state.isServiceConnected
    val restrictedStep = state.setupState.steps.find { it.id == SetupStepId.ALLOW_RESTRICTED_SETTINGS }
    val restrictedOk = accessibilityOk ||
        !state.setupState.needsRestrictedSettingsStep ||
        restrictedStep?.isCompleted == true
    val batteryOk = state.isBatteryOptimizationIgnored
    val apiKeyOk = state.activeProviderKeyCount > 0 && state.engineState.keyStatus != KeyStatus.INVALID

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = RephrazSpacing.PageMargin,
                end = RephrazSpacing.PageMargin,
                top = RephrazSpacing.GutterLg,
                bottom = RephrazSpacing.GutterXl
            ),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterLg)
    ) {
        RephrazScreenHeader(
            title = "Setup & Permissions",
            onBack = onNavigateBack
        )

        RephrazDividedCard {
            PermissionCheckRow(
                title = "Accessibility service",
                isPassing = accessibilityOk,
                onFix = {
                    openSystemIntentSafely(
                        context = context,
                        intent = SettingsIntents.createAccessibilitySettingsIntent(context.packageName)
                    )
                }
            )
            RephrazDivider()
            PermissionCheckRow(
                title = "Allow restricted settings",
                isPassing = restrictedOk,
                onFix = {
                    viewModel.markRestrictedSettingsOpened()
                    openSystemIntentSafely(
                        context = context,
                        intent = SettingsIntents.createRestrictedSettingsIntent(context.packageName)
                    )
                }
            )
            RephrazDivider()
            PermissionCheckRow(
                title = "Battery unrestricted",
                isPassing = batteryOk,
                onFix = {
                    openSystemIntentSafely(
                        context = context,
                        intent = SettingsIntents.createBatteryOptimizationIntent()
                    )
                }
            )
            RephrazDivider()
            PermissionCheckRow(
                title = "API key",
                isPassing = apiKeyOk,
                onFix = onNavigateToKeys
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        Text(
            text = "Some banking apps may ask you to turn Rephraz off while you use them. That is their security rule, not a problem with Rephraz.",
            style = RephrazTextStyles.BodySm,
            color = RephrazColors.OnSurfaceMuted
        )
    }
}

@Composable
private fun PermissionCheckRow(
    title: String,
    isPassing: Boolean,
    onFix: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = RephrazSpacing.GutterLg, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (isPassing) {
            Text(
                text = title,
                style = RephrazTextStyles.TitleSm,
                color = RephrazColors.OnSurface,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "On",
                style = RephrazTextStyles.LabelSm,
                color = RephrazColors.Mint
            )
        } else {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = RephrazTextStyles.TitleSm,
                    color = RephrazColors.OnSurface
                )
                Text(
                    text = "Needs action",
                    style = RephrazTextStyles.LabelSm,
                    color = RephrazColors.Warning
                )
            }
            Text(
                text = "Fix",
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.Warning,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onFix)
                    .padding(horizontal = RephrazSpacing.GutterXs, vertical = 2.dp)
            )
        }
    }
}
