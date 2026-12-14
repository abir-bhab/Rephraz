// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/HomeScreen.kt
package com.abirhasanakib.rephraz.ui.screen

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.engine.DailyUsagePoint
import com.abirhasanakib.rephraz.engine.KeyStatus
import com.abirhasanakib.rephraz.engine.ModelFailureKind
import com.abirhasanakib.rephraz.engine.ModelQuotaInfo
import com.abirhasanakib.rephraz.engine.RestrictedSettingsResolution
import com.abirhasanakib.rephraz.engine.SettingsIntents
import com.abirhasanakib.rephraz.engine.SetupState
import com.abirhasanakib.rephraz.engine.SetupStepId
import com.abirhasanakib.rephraz.engine.UserMessages
import com.abirhasanakib.rephraz.ui.components.BadgeTone
import com.abirhasanakib.rephraz.ui.components.RephrazAmberButton
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazScreenHeader
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazStatusBadge
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazMotion
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.DashboardViewModel
import com.abirhasanakib.rephraz.ui.viewmodel.HomeProblem

private const val USAGE_BARS_MIN_TOTAL = 10

/**
 * Rephraz Home screen matching final Screens 01-05 and 30:
 * - Screen 01: Home Healthy (Active + API Keys panel, taller Usage card, compact Today's Limit, History)
 * - Screen 02: Home Problem Banner (clear banner naming detected problem + Troubleshoot button)
 * - Screen 03: Home No Key (Active + amber Add Key line, slim 0-state Usage, History)
 * - Screen 04: Home Limit Reached (danger count, full red progress bar, switch model hint)
 * - Screen 05: Home Limit Expanded (chevron expands other models used today)
 * - Screen 30: Home Setup Incomplete (Setup checklist card until all 3 steps including battery are proven)
 */
@Composable
fun HomeScreen(
    viewModel: DashboardViewModel,
    onNavigateToKeys: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToHistory: () -> Unit,
    onNavigateToSetupPermissions: () -> Unit,
    onNavigateToOnboardingStep2: () -> Unit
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

    val hasAnyKey = state.totalKeyCount > 0
    val keyStatus = state.engineState.keyStatus

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val viewportHeight = maxHeight
        // Grow chart area naturally on tall phones while keeping all Home panels (including History) unclipped above the nav bar
        val chartBarAreaHeight = (viewportHeight * 0.175f).coerceIn(116.dp, 152.dp)
        val scrollState = rememberScrollState()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(
                    start = RephrazSpacing.PageMargin,
                    end = RephrazSpacing.PageMargin,
                    top = 10.dp,
                    bottom = 10.dp
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = (viewportHeight - 20.dp).coerceAtLeast(0.dp)),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 1. Page Header
                    RephrazScreenHeader(title = "Home")

                    if (state.isSetupIncomplete) {
                        // ── Screen 30: Setup Incomplete (stays until all 3 steps including battery are proven, Item 15) ──
                        SetupIncompleteCard(
                            setupState = state.setupState,
                            isAccessibilityEnabled = state.isAccessibilityEnabled,
                            isAccessibilityConnected = state.isServiceConnected,
                            isBatteryUnrestricted = state.isBatteryOptimizationIgnored,
                            onOpenAppSettings = {
                                viewModel.markRestrictedSettingsOpened()
                                openSystemIntentSafely(
                                    context = context,
                                    intent = SettingsIntents.createRestrictedSettingsIntent(context.packageName)
                                )
                            },
                            onDismissRestrictedSettings = {
                                viewModel.markRestrictedSettingsNotOnPhone()
                            },
                            onOpenAccessibilitySettings = {
                                openSystemIntentSafely(
                                    context = context,
                                    intent = SettingsIntents.createAccessibilitySettingsIntent(context.packageName)
                                )
                            },
                            onOpenBatterySettings = {
                                SettingsIntents.openBatteryOptimizationSettings(context)
                            }
                        )

                        SlimApiKeysRow(
                            hasAnyKey = hasAnyKey,
                            totalKeyCount = state.totalKeyCount,
                            keyStatus = keyStatus,
                            onClick = onNavigateToKeys
                        )
                    } else {
                        // ── Screens 01-05: Setup Complete ──

                        // Item 16: Clear Problem Banner ONLY when a real problem is detected after setup
                        if (state.detectedProblems.isNotEmpty()) {
                            HomeProblemBanner(
                                problems = state.detectedProblems,
                                onTroubleshoot = onNavigateToSetupPermissions
                            )
                        }

                        // Active & API Keys Panel (Items 2, 5, 16)
                        ActiveAndKeysPanel(
                            isServiceConnected = state.isServiceConnected,
                            hasAnyKey = hasAnyKey,
                            totalKeyCount = state.totalKeyCount,
                            keyStatus = keyStatus,
                            onToggleService = {
                                if (!state.isServiceConnected &&
                                    !state.isAccessibilityEnabled &&
                                    state.setupState.needsRestrictedSettingsStep &&
                                    !state.setupState.isSetupComplete
                                ) {
                                    onNavigateToOnboardingStep2()
                                } else {
                                    openSystemIntentSafely(
                                        context = context,
                                        intent = SettingsIntents.createAccessibilitySettingsIntent(context.packageName)
                                    )
                                }
                            },
                            onNavigateToKeys = onNavigateToKeys
                        )

                        // Usage Card (Items 3 & 4: matching smaller metric font, auto-shrink trigger, no busiest-day line)
                        UsageCard(
                            monthlyTotal = state.engineState.monthlyUsageTotal,
                            topCommand = state.engineState.topCommandTrigger,
                            dailyPoints = state.engineState.dailyUsagePoints,
                            barAreaHeight = chartBarAreaHeight
                        )

                        // Item 2: No separate amber Add Key card below Usage; Today's Limit shows when a key exists
                        if (hasAnyKey) {
                            val activeModelId = state.engineState.effectiveModel
                            val activeQuota = state.effectiveModelQuota ?: ModelQuotaInfo(
                                modelId = activeModelId,
                                todayCount = 0,
                                dailyLimit = null,
                                exhaustedUntilMs = null,
                                isExhausted = false
                            )
                            val otherModelQuotas = state.engineState.todayModelQuotas.values
                                .filter { info ->
                                    !info.modelId.equals(activeQuota.modelId, ignoreCase = true) &&
                                        (info.successCount > 0 || info.failedCount > 0 || info.todayCount > 0 || info.isExhausted)
                                }
                                .sortedByDescending { maxOf(it.successCount, it.failedCount, it.todayCount) }

                            TodayLimitCard(
                                quota = activeQuota,
                                otherModelQuotas = otherModelQuotas,
                                resetLabel = state.nextQuotaResetLabel,
                                provider = state.engineState.activeProvider,
                                onSwitchModel = onNavigateToSettings
                            )
                        }
                    }
                }

                // Quiet History Row anchored cleanly at the bottom of the Home stack (no trailing gap)
                Spacer(modifier = Modifier.height(10.dp))
                HistoryNavigationRow(onClick = onNavigateToHistory)
            }
        }
    }
}

@Composable
private fun HomeProblemBanner(
    problems: List<HomeProblem>,
    onTroubleshoot: () -> Unit
) {
    val primary = problems.firstOrNull() ?: return
    val detailText = if (problems.size > 1) {
        val extras = problems.drop(1).joinToString(", ") { it.title.lowercase() }
        "${primary.detail} Also: $extras."
    } else {
        primary.detail
    }

    RephrazCard(
        containerColor = RephrazColors.WarningContainer,
        borderColor = RephrazColors.Warning.copy(alpha = 0.45f),
        contentPadding = PaddingValues(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterMd),
        verticalSpacing = 0.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = RephrazColors.Warning,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = primary.title,
                        style = RephrazTextStyles.TitleSm,
                        color = RephrazColors.OnSurface
                    )
                    Text(
                        text = detailText,
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted
                    )
                }
                RephrazAmberButton(
                    text = "Troubleshoot",
                    onClick = onTroubleshoot,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 7.dp)
                )
            }
        }
    }
}

@Composable
private fun ActiveAndKeysPanel(
    isServiceConnected: Boolean,
    hasAnyKey: Boolean,
    totalKeyCount: Int,
    keyStatus: KeyStatus,
    onToggleService: () -> Unit,
    onNavigateToKeys: () -> Unit
) {
    val statusDotColor = if (isServiceConnected) RephrazColors.Mint else RephrazColors.OnSurfaceMuted
    val statusTitle = if (isServiceConnected) "Active" else "Inactive"
    val statusSubtitle = if (isServiceConnected) "Rephraz is on and ready" else "Paused across all apps"

    RephrazCard(
        contentPadding = PaddingValues(horizontal = RephrazSpacing.GutterLg, vertical = 12.dp),
        verticalSpacing = 10.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(statusDotColor)
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = statusTitle,
                        style = RephrazTextStyles.TitleSm,
                        color = RephrazColors.OnSurface
                    )
                    Text(
                        text = statusSubtitle,
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))

            RephrazSecondaryButton(
                text = if (isServiceConnected) "Disable" else "Enable",
                onClick = onToggleService,
                contentPadding = PaddingValues(
                    horizontal = RephrazSpacing.GutterLg,
                    vertical = RephrazSpacing.GutterXs
                )
            )
        }

        RephrazDivider()

        if (!hasAnyKey) {
            // Item 2: Single amber Add Key line inside Active panel (replaces API Keys row when no key exists)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        tint = RephrazColors.Warning,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Add an API key to use AI commands",
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.Warning
                    )
                }

                Spacer(modifier = Modifier.width(RephrazSpacing.GutterSm))

                RephrazPrimaryButton(
                    text = "Add Key",
                    onClick = onNavigateToKeys,
                    contentPadding = PaddingValues(
                        horizontal = 14.dp,
                        vertical = 6.dp
                    )
                )
            }
        } else {
            // Item 5: API Keys count matches total saved keys exactly
            val keyMetaText = if (totalKeyCount == 1) {
                "· 1 key configured"
            } else {
                "· $totalKeyCount keys configured"
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onNavigateToKeys),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        tint = RephrazColors.OnSurfaceMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "API Keys",
                        style = RephrazTextStyles.BodyMd,
                        color = RephrazColors.OnSurface,
                        maxLines = 1
                    )
                    Text(
                        text = keyMetaText,
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(RephrazSpacing.GutterSm))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                ) {
                    val (badgeText, badgeTone) = when (keyStatus) {
                        KeyStatus.WORKING -> "Working" to BadgeTone.MINT
                        KeyStatus.INVALID -> "Invalid key" to BadgeTone.DANGER
                        KeyStatus.UNVERIFIED, KeyStatus.NONE -> "Working" to BadgeTone.MINT
                    }
                    RephrazStatusBadge(text = badgeText, tone = badgeTone)
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "Manage API keys",
                        tint = RephrazColors.OnSurfaceMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

private val UsageMetricTextStyle: TextStyle
    get() = RephrazTextStyles.HeadlineLg.copy(
        fontSize = 22.sp,
        lineHeight = 28.sp
    )

@Composable
private fun AutoShrinkMetricText(
    text: String,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    minFontSizeSp: Float = 14f
) {
    val baseSizeSp = UsageMetricTextStyle.fontSize.value
    var currentSizeSp by androidx.compose.runtime.remember(text) { mutableStateOf(baseSizeSp) }

    Text(
        text = text,
        style = UsageMetricTextStyle.copy(
            fontSize = currentSizeSp.sp,
            lineHeight = (currentSizeSp + 6f).sp
        ),
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { result ->
            if (result.didOverflowWidth && currentSizeSp > minFontSizeSp) {
                currentSizeSp = (currentSizeSp - 1f).coerceAtLeast(minFontSizeSp)
            }
        },
        modifier = modifier
    )
}

@Composable
private fun UsageCard(
    monthlyTotal: Int,
    topCommand: String?,
    dailyPoints: List<DailyUsagePoint>,
    barAreaHeight: Dp = 152.dp
) {
    val showChart = monthlyTotal >= USAGE_BARS_MIN_TOTAL && dailyPoints.isNotEmpty()

    if (!showChart) {
        // Slim zero / early state (bars hidden under 10 transformations)
        RephrazCard(
            contentPadding = PaddingValues(RephrazSpacing.GutterLg),
            verticalSpacing = RephrazSpacing.GutterSm
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                    Text(
                        text = monthlyTotal.toString(),
                        style = UsageMetricTextStyle.copy(fontFeatureSettings = "tnum"),
                        color = RephrazColors.OnSurface
                    )
                    Text(
                        text = "This Month",
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted
                    )
                }
                if (monthlyTotal > 0 && !topCommand.isNullOrBlank()) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                    ) {
                        AutoShrinkMetricText(
                            text = topCommand,
                            color = RephrazColors.Mint
                        )
                        Text(
                            text = "Top Command",
                            style = RephrazTextStyles.BodySm,
                            color = RephrazColors.OnSurfaceMuted
                        )
                    }
                }
            }

            RephrazDivider()

            Text(
                text = if (monthlyTotal == 0) {
                    "Your first fix will appear here."
                } else {
                    "Weekly activity will appear after 10 fixes."
                },
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted
            )
        }
    } else {
        // Taller 7-day strictly proportional pill bar chart (Items 3 & 4)
        val maxDayCount = dailyPoints.maxOfOrNull { it.count }?.coerceAtLeast(1) ?: 1
        val maxBarFloat = barAreaHeight.value.coerceAtLeast(120f)

        RephrazCard(
            contentPadding = PaddingValues(horizontal = RephrazSpacing.GutterLg, vertical = 14.dp),
            verticalSpacing = 10.dp
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                ) {
                    Text(
                        text = monthlyTotal.toString(),
                        style = UsageMetricTextStyle.copy(fontFeatureSettings = "tnum"),
                        color = RephrazColors.OnSurface
                    )
                    Text(
                        text = "This Month",
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                ) {
                    AutoShrinkMetricText(
                        text = topCommand.orEmpty().ifBlank { "?fix" },
                        color = RephrazColors.Mint
                    )
                    Text(
                        text = "Top Command",
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted
                    )
                }
            }

            // 7-day strictly proportional bars: today mint, other days muted grey, counts above bars
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = RephrazSpacing.GutterXs),
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs),
                verticalAlignment = Alignment.Bottom
            ) {
                dailyPoints.forEach { point ->
                    val labelColor = if (point.isToday) RephrazColors.Mint else RephrazColors.OnSurfaceMuted
                    val barColor = if (point.isToday) {
                        RephrazColors.Mint
                    } else {
                        RephrazColors.OnSurfaceMuted.copy(alpha = 0.35f)
                    }
                    val barHeightDp = if (point.count <= 0) {
                        4.dp
                    } else {
                        ((point.count.toFloat() / maxDayCount.toFloat()) * maxBarFloat)
                            .coerceIn(8f, maxBarFloat)
                            .dp
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = point.count.toString(),
                            style = RephrazTextStyles.LabelSm.copy(fontFeatureSettings = "tnum"),
                            color = labelColor,
                            maxLines = 1
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(barAreaHeight),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(16.dp)
                                    .height(barHeightDp)
                                    .clip(CircleShape)
                                    .background(barColor)
                            )
                        }
                        Text(
                            text = point.shortDay,
                            style = RephrazTextStyles.LabelSm,
                            color = labelColor,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

internal object TodayLimitCardStyles {
    /** Modest card title ("Today's Limit") — smaller than the count line. */
    val Title: TextStyle
        get() = RephrazTextStyles.BodySm

    /** Current model name (e.g. "gemini-3.5-flash-lite") — largest text in the card, bold. */
    val ModelName: TextStyle
        get() = RephrazTextStyles.TitleMd.copy(
            fontSize = 19.sp,
            lineHeight = 23.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.2).sp
        )

    /** Count line ("N of LIMIT used today") — one step smaller than model name, larger than title & button label. */
    val CountLine: TextStyle
        get() = RephrazTextStyles.BodyMd.copy(
            fontSize = 16.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            fontFeatureSettings = "tnum"
        )

    /** "Limit resets ..." line — small, muted, smallest text in the card. */
    val ResetLine: TextStyle
        get() = RephrazTextStyles.BodySm.copy(
            fontSize = 12.sp,
            lineHeight = 16.sp
        )
}

@Composable
private fun TodayLimitCard(
    quota: ModelQuotaInfo,
    otherModelQuotas: List<ModelQuotaInfo>,
    resetLabel: String,
    provider: KeyManager.Provider,
    onSwitchModel: () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "limitChevron"
    )

    val dailyLimit = quota.dailyLimit
    val successCount = quota.successCount
    val failedCount = quota.failedCount
    val hasOnlyFailures = successCount == 0 && failedCount > 0
    val isZeroFreeTier = dailyLimit == 0
    val isDailyQuotaExhausted = quota.isExhausted &&
        (quota.lastFailureKind == null || quota.lastFailureKind == ModelFailureKind.QUOTA_OVER)
    val isLimitReached = isDailyQuotaExhausted ||
        isZeroFreeTier ||
        (dailyLimit != null && dailyLimit > 0 && successCount >= dailyLimit)

    val usageFraction = if (dailyLimit != null && dailyLimit > 0) {
        (successCount.toFloat() / dailyLimit.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val counterText = when {
        hasOnlyFailures -> "0 worked · $failedCount tried"
        dailyLimit != null && dailyLimit > 0 -> "$successCount of $dailyLimit used today"
        isZeroFreeTier -> "Not included in free tier"
        else -> "$successCount used today"
    }

    val failureCaption = when {
        hasOnlyFailures -> UserMessages.failureReasonCaption(quota.lastFailureKind, resetLabel, provider)
        successCount > 0 && failedCount > 0 -> {
            val totalTried = successCount + failedCount
            val reason = quota.lastFailureKind?.let {
                " · ${UserMessages.failureReasonCaption(it, resetLabel, provider)}"
            }.orEmpty()
            "$failedCount failed · $totalTried tried$reason"
        }
        else -> null
    }

    // Item 4: Compact Today's Limit card with tighter padding and height
    RephrazCard(
        borderColor = RephrazColors.BorderSubtle,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalSpacing = 8.dp
    ) {
        // Header row with expand/collapse chevron
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "Today's Limit",
                    style = TodayLimitCardStyles.Title,
                    color = RephrazColors.OnSurfaceMuted
                )
                Text(
                    text = quota.modelId,
                    style = TodayLimitCardStyles.ModelName,
                    color = RephrazColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse other models" else "Expand other models",
                tint = RephrazColors.OnSurfaceMuted,
                modifier = Modifier
                    .size(20.dp)
                    .rotate(chevronRotation)
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = counterText,
                style = TodayLimitCardStyles.CountLine,
                color = when {
                    isLimitReached -> RephrazColors.Danger
                    hasOnlyFailures -> RephrazColors.Warning
                    else -> RephrazColors.OnSurfaceMuted
                }
            )
            if (!failureCaption.isNullOrBlank()) {
                Text(
                    text = failureCaption,
                    style = RephrazTextStyles.BodySm,
                    color = if (hasOnlyFailures) RephrazColors.Warning else RephrazColors.OnSurfaceMuted
                )
            }
        }

        // Progress bar (mint healthy, full danger when limit reached)
        if (dailyLimit != null || isLimitReached) {
            val barFillFraction = when {
                isLimitReached -> 1f
                successCount > 0 -> usageFraction.coerceAtLeast(0.03f)
                else -> 0f
            }
            val barFillColor = if (isLimitReached) RephrazColors.Danger else RephrazColors.Mint

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(RephrazColors.SurfaceElevated)
            ) {
                if (barFillFraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(barFillFraction)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(barFillColor)
                    )
                }
            }
        }

        if (isLimitReached) {
            Text(
                text = "Limit reached for today. Switch model or wait for midnight.",
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted
            )
        }

        // Expandable other models used today (Screen 05)
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(RephrazMotion.StateChangeMs)) + expandVertically(tween(RephrazMotion.SurfaceEnterMs)),
            exit = fadeOut(tween(RephrazMotion.StateChangeMs)) + shrinkVertically(tween(RephrazMotion.SurfaceExitMs))
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                RephrazDivider()
                if (otherModelQuotas.isEmpty()) {
                    Text(
                        text = "No other models used today",
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                        otherModelQuotas.forEach { other ->
                            val countValue = maxOf(other.successCount, other.todayCount)
                            val otherLabel = when {
                                other.successCount == 0 && other.failedCount > 0 -> "0 worked · ${other.failedCount} tried"
                                else -> "$countValue used"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = other.modelId,
                                    style = RephrazTextStyles.BodySm,
                                    color = RephrazColors.OnSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))
                                Text(
                                    text = otherLabel,
                                    style = RephrazTextStyles.BodySm.copy(fontFeatureSettings = "tnum"),
                                    color = if (other.isExhausted) RephrazColors.Warning else RephrazColors.OnSurfaceMuted
                                )
                            }
                        }
                    }
                }
                RephrazDivider()
            }
        }

        // Footer: Limit resets line + compact Switch Model pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Limit resets at midnight",
                style = TodayLimitCardStyles.ResetLine,
                color = RephrazColors.OnSurfaceMuted,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))
            RephrazPrimaryButton(
                text = "Switch Model",
                onClick = onSwitchModel,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun SetupIncompleteCard(
    setupState: SetupState,
    isAccessibilityEnabled: Boolean,
    isAccessibilityConnected: Boolean,
    isBatteryUnrestricted: Boolean,
    onOpenAppSettings: () -> Unit,
    onDismissRestrictedSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenBatterySettings: () -> Unit
) {
    val showRestrictedRow = setupState.needsRestrictedSettingsStep &&
        setupState.restrictedSettingsResolution != RestrictedSettingsResolution.NOT_ON_MY_PHONE
    val restrictedStep = setupState.steps.find { it.id == SetupStepId.ALLOW_RESTRICTED_SETTINGS }
    val restrictedProvenCompleted = restrictedStep?.isCompleted == true || isAccessibilityEnabled || isAccessibilityConnected
    val accessibilityCompleted = isAccessibilityConnected
    val batteryCompleted = isBatteryUnrestricted

    val remainingSteps = listOf(
        showRestrictedRow && !restrictedProvenCompleted,
        !accessibilityCompleted,
        !batteryCompleted
    ).count { it }

    val subtitleText = when (remainingSteps) {
        0 -> "You're all set — Rephraz works in any app."
        1 -> "One quick step left and Rephraz works in any app."
        2 -> "Two quick steps left and Rephraz works in any app."
        else -> "Three quick steps left and Rephraz works in any app."
    }

    // Screen 30: subtle card border; amber ONLY on title dot and primary unfinished CTA
    RephrazCard(
        borderColor = RephrazColors.BorderSubtle,
        contentPadding = PaddingValues(RephrazSpacing.GutterLg),
        verticalSpacing = RephrazSpacing.GutterMd
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(RephrazColors.Warning)
                )
                Text(
                    text = "Finish setting up Rephraz",
                    style = RephrazTextStyles.TitleMd,
                    color = RephrazColors.OnSurface
                )
            }
            Text(
                text = subtitleText,
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)) {
            var stepNumber = 1

            if (showRestrictedRow) {
                // 1. Allow restricted settings (completed ONLY when truly proven allowed)
                val currentNum = stepNumber++
                SetupCardRow(
                    number = currentNum,
                    title = "Allow restricted settings",
                    description = "In App info, tap the top right menu and allow restricted settings.",
                    isCompleted = restrictedProvenCompleted,
                    actionLabel = "Open App Settings",
                    isPrimaryAction = !restrictedProvenCompleted,
                    onAction = onOpenAppSettings,
                    escapeLabel = if (!restrictedProvenCompleted) "This option isn't on my phone." else null,
                    onEscape = onDismissRestrictedSettings
                )
                RephrazDivider()
            }

            // 2. Turn on accessibility
            val accessibilityNum = stepNumber++
            SetupCardRow(
                number = accessibilityNum,
                title = "Turn on accessibility",
                description = "Only reads text ending with a command.",
                isCompleted = accessibilityCompleted,
                actionLabel = "Open Accessibility Settings",
                isPrimaryAction = !accessibilityCompleted && (!showRestrictedRow || restrictedProvenCompleted),
                onAction = onOpenAccessibilitySettings
            )

            RephrazDivider()

            // 3. Battery No restrictions
            val batteryNum = stepNumber
            SetupCardRow(
                number = batteryNum,
                title = "Battery No restrictions",
                description = "Keep Rephraz active in the background (App info › Power › No restrictions).",
                isCompleted = batteryCompleted,
                actionLabel = "Open Battery Settings",
                isPrimaryAction = !batteryCompleted && accessibilityCompleted,
                onAction = onOpenBatterySettings
            )
        }
    }
}

@Composable
private fun SetupCardRow(
    number: Int,
    title: String,
    description: String,
    isCompleted: Boolean,
    actionLabel: String,
    isPrimaryAction: Boolean,
    onAction: () -> Unit,
    escapeLabel: String? = null,
    onEscape: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
    ) {
        if (isCompleted) {
            Box(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(RephrazColors.MintContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Completed",
                    tint = RephrazColors.OnMintContainer,
                    modifier = Modifier.size(16.dp)
                )
            }
        } else {
            Surface(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(24.dp),
                shape = CircleShape,
                color = RephrazColors.SurfaceElevated,
                border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
                shadowElevation = 0.dp,
                tonalElevation = 0.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = number.toString(),
                        style = RephrazTextStyles.LabelSm,
                        color = RephrazColors.OnSurfaceMuted
                    )
                }
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                Text(
                    text = title,
                    style = RephrazTextStyles.TitleSm,
                    color = RephrazColors.OnSurface
                )
                Text(
                    text = description,
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.OnSurfaceMuted
                )
            }
            if (!isCompleted) {
                if (isPrimaryAction) {
                    RephrazAmberButton(
                        text = actionLabel,
                        onClick = onAction
                    )
                } else {
                    RephrazSecondaryButton(
                        text = actionLabel,
                        onClick = onAction
                    )
                }
                if (!escapeLabel.isNullOrBlank() && onEscape != null) {
                    Text(
                        text = escapeLabel,
                        style = RephrazTextStyles.BodySm.copy(textDecoration = TextDecoration.Underline),
                        color = RephrazColors.OnSurfaceMuted,
                        modifier = Modifier.clickable(onClick = onEscape)
                    )
                }
            }
        }
    }
}

@Composable
private fun SlimApiKeysRow(
    hasAnyKey: Boolean,
    totalKeyCount: Int,
    keyStatus: KeyStatus,
    onClick: () -> Unit
) {
    RephrazCard(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterMd),
        verticalSpacing = 0.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Key,
                    contentDescription = null,
                    tint = RephrazColors.OnSurfaceMuted,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "API Keys",
                    style = RephrazTextStyles.BodyMd,
                    color = RephrazColors.OnSurface
                )
                Text(
                    text = when {
                        !hasAnyKey -> "No key yet"
                        totalKeyCount == 1 -> "1 key configured"
                        else -> "$totalKeyCount keys configured"
                    },
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.OnSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
            ) {
                if (!hasAnyKey) {
                    Text(
                        text = "Add a key",
                        style = RephrazTextStyles.LabelMd,
                        color = RephrazColors.Mint
                    )
                } else {
                    val (badgeText, badgeTone) = when (keyStatus) {
                        KeyStatus.INVALID -> "Invalid key" to BadgeTone.DANGER
                        else -> "Working" to BadgeTone.MINT
                    }
                    RephrazStatusBadge(text = badgeText, tone = badgeTone)
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "Manage API keys",
                    tint = RephrazColors.OnSurfaceMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun HistoryNavigationRow(
    onClick: () -> Unit
) {
    RephrazCard(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterMd),
        verticalSpacing = 0.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "History",
                style = RephrazTextStyles.BodyLg,
                color = RephrazColors.OnSurface
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Open history",
                tint = RephrazColors.OnSurfaceMuted,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

internal fun openSystemIntentSafely(context: Context, intent: Intent) {
    val launched = runCatching {
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    if (!launched) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
