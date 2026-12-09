// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/HomeScreen.kt
package com.abirhasanakib.fixpop.ui.screen

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.KeyOff
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.engine.KeyStatus
import com.abirhasanakib.fixpop.engine.ModelFailureKind
import com.abirhasanakib.fixpop.engine.ModelQuotaInfo
import com.abirhasanakib.fixpop.engine.SettingsIntents
import com.abirhasanakib.fixpop.engine.UserMessages
import com.abirhasanakib.fixpop.ui.components.BadgeTone
import com.abirhasanakib.fixpop.ui.components.FixPopCard
import com.abirhasanakib.fixpop.ui.components.FixPopDivider
import com.abirhasanakib.fixpop.ui.components.FixPopPrimaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopScreenHeader
import com.abirhasanakib.fixpop.ui.components.FixPopSecondaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopStatusBadge
import com.abirhasanakib.fixpop.ui.theme.FixPopColors
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.theme.FixPopTextStyles
import com.abirhasanakib.fixpop.ui.viewmodel.DashboardViewModel

private const val NEAR_LIMIT_THRESHOLD = 0.8f

private data class SystemIssue(
    val message: String,
    val onFix: () -> Unit
)

/**
 * FixPop Home (Dashboard) screen covering Dashboard, No Key, and Limit & Attention states.
 *
 * Enforces the One-Problem-One-Message rule:
 * - Missing API key is reported ONLY in the No-Key Banner.
 * - Status Card reports service Active/Inactive state and (when a key exists) configured key status.
 * - Today's Limit Card reports per-model daily quota counts and nearing/reached states.
 * - Systems Self-Check reports ONLY Accessibility and Battery problems (never key problems),
 *   and uses key state solely for the all-good confirmation line.
 */
@Composable
fun HomeScreen(
    viewModel: DashboardViewModel,
    onNavigateToKeys: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToHistory: () -> Unit,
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

    val hasActiveKey = state.activeProviderKeyCount > 0
    val keyStatus = state.engineState.keyStatus
    val lastReplacement = state.engineState.lastSuccessfulReplacement
    val lastWorkedLine = lastReplacement?.let { info ->
        val relTime = viewModel.formatRelativeTime(info.timestampMs)
        val appName = viewModel.resolveAppDisplayName(info.packageName)
        "Last worked $relTime · $appName"
    }

    val headerSubtitle = when {
        state.isServiceConnected || !hasActiveKey -> "Your writing assistant is ready"
        else -> "Turn on FixPop to use commands in any app"
    }

    val systemIssues = buildSystemIssues(
        state = state,
        context = context,
        onNavigateToOnboardingStep2 = onNavigateToOnboardingStep2
    )

    val showAllSystemsGood = systemIssues.isEmpty() &&
        hasActiveKey &&
        keyStatus != KeyStatus.INVALID

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            horizontal = FixPopSpacing.PageMargin,
            vertical = FixPopSpacing.GutterXl
        ),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.SectionGap)
    ) {
        // 1. Page Header
        item(key = "home_header") {
            FixPopScreenHeader(
                title = "Dashboard",
                subtitle = headerSubtitle
            )
        }

        // 2. Status Card (+ No-Key Banner when no key is configured)
        item(key = "home_status_section") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)
            ) {
                ServiceStatusCard(
                    isServiceConnected = state.isServiceConnected,
                    lastWorkedLine = lastWorkedLine,
                    hasActiveKey = hasActiveKey,
                    activeProviderKeyCount = state.activeProviderKeyCount,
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

                if (!hasActiveKey) {
                    NoKeyBanner(onAddKey = onNavigateToKeys)
                }
            }
        }

        // 3. Today's Limit Card (shown only when a key is configured)
        if (hasActiveKey) {
            item(key = "home_today_limit") {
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

        // 4. Systems Self-Check Row (system issues OR all-good confirmation line)
        if (systemIssues.isNotEmpty() || showAllSystemsGood) {
            item(key = "home_systems_check") {
                if (systemIssues.isNotEmpty()) {
                    SystemsCheckAttentionCard(
                        issues = systemIssues
                    )
                } else {
                    SystemsCheckHealthyCard(
                        keyStatus = keyStatus,
                        onClick = onNavigateToSettings
                    )
                }
            }
        }

        // 5. Quiet History Row
        item(key = "home_history_row") {
            HistoryNavigationRow(onClick = onNavigateToHistory)
        }
    }
}

@Composable
private fun ServiceStatusCard(
    isServiceConnected: Boolean,
    lastWorkedLine: String?,
    hasActiveKey: Boolean,
    activeProviderKeyCount: Int,
    keyStatus: KeyStatus,
    onToggleService: () -> Unit,
    onNavigateToKeys: () -> Unit
) {
    val statusDotColor = if (isServiceConnected) FixPopColors.Mint else FixPopColors.OnSurfaceMuted
    val statusTitle = if (isServiceConnected) "Active" else "Inactive"
    val statusSubtitle = when {
        isServiceConnected && !lastWorkedLine.isNullOrBlank() -> lastWorkedLine
        isServiceConnected -> "Ready in any app"
        else -> "Paused across all apps"
    }

    FixPopCard(verticalSpacing = FixPopSpacing.GutterLg) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(statusDotColor)
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = statusTitle,
                        style = FixPopTextStyles.TitleSm,
                        color = FixPopColors.OnSurface
                    )
                    Text(
                        text = statusSubtitle,
                        style = FixPopTextStyles.BodySm,
                        color = FixPopColors.OnSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(FixPopSpacing.GutterMd))

            FixPopSecondaryButton(
                text = if (isServiceConnected) "Disable" else "Enable",
                onClick = onToggleService,
                contentPadding = PaddingValues(
                    horizontal = FixPopSpacing.GutterLg,
                    vertical = FixPopSpacing.GutterSm
                )
            )
        }

        if (hasActiveKey) {
            FixPopDivider()

            val keyCountLabel = if (activeProviderKeyCount == 1) {
                "· 1 key configured"
            } else {
                "· $activeProviderKeyCount keys configured"
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onNavigateToKeys)
                    .padding(top = FixPopSpacing.GutterXs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        tint = FixPopColors.OnSurfaceMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "API Keys",
                        style = FixPopTextStyles.BodyMd,
                        color = FixPopColors.OnSurface,
                        maxLines = 1
                    )
                    Text(
                        text = keyCountLabel,
                        style = FixPopTextStyles.BodySm,
                        color = FixPopColors.OnSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(FixPopSpacing.GutterSm))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
                ) {
                    val (badgeText, badgeTone) = when (keyStatus) {
                        KeyStatus.WORKING -> "Working" to BadgeTone.MINT
                        KeyStatus.INVALID -> "Invalid key" to BadgeTone.DANGER
                        KeyStatus.UNVERIFIED, KeyStatus.NONE -> "Not tested" to BadgeTone.NEUTRAL
                    }
                    FixPopStatusBadge(text = badgeText, tone = badgeTone)
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "Manage API keys",
                        tint = FixPopColors.OnSurfaceMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun NoKeyBanner(
    onAddKey: () -> Unit
) {
    FixPopCard(
        containerColor = FixPopColors.WarningContainer,
        borderColor = FixPopColors.BorderSubtle,
        verticalSpacing = FixPopSpacing.GutterMd
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
            ) {
                Icon(
                    imageVector = Icons.Outlined.KeyOff,
                    contentDescription = null,
                    tint = FixPopColors.OnWarningContainer,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(20.dp)
                )
                Text(
                    text = "Add an API key to use AI commands",
                    style = FixPopTextStyles.BodySm,
                    color = FixPopColors.OnWarningContainer
                )
            }

            Spacer(modifier = Modifier.width(FixPopSpacing.GutterMd))

            FixPopPrimaryButton(
                text = "Add Key",
                onClick = onAddKey,
                contentPadding = PaddingValues(
                    horizontal = FixPopSpacing.GutterLg,
                    vertical = FixPopSpacing.GutterSm
                )
            )
        }
    }
}

internal object TodayLimitCardStyles {
    /** Modest card title ("Today's Limit") — smaller than the count line. */
    val Title: TextStyle
        get() = FixPopTextStyles.LabelMd

    /** Current model name (e.g. "gemini-3.5-flash-lite") — largest text in the card, bold. */
    val ModelName: TextStyle
        get() = FixPopTextStyles.TitleMd.copy(
            fontSize = 22.sp,
            lineHeight = 28.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.3).sp
        )

    /** Count line ("N of LIMIT requests used") — one step smaller than model name, larger than title & button label. */
    val CountLine: TextStyle
        get() = FixPopTextStyles.TitleSm.copy(
            fontSize = 17.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Medium,
            fontFeatureSettings = "tnum"
        )

    /** "Limit resets ..." line — small, grey/muted, smallest text in the card. */
    val ResetLine: TextStyle
        get() = FixPopTextStyles.BodySm.copy(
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
    val dailyLimit = quota.dailyLimit
    val successCount = quota.successCount
    val failedCount = quota.failedCount
    val hasOnlyFailures = successCount == 0 && failedCount > 0
    val isZeroFreeTier = dailyLimit == 0
    // Never falsely show "Limit reached" for non-quota failures when dailyLimit is unknown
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
    val isNearingLimit = !isLimitReached &&
        dailyLimit != null &&
        dailyLimit > 0 &&
        usageFraction >= NEAR_LIMIT_THRESHOLD

    val cardBorderColor = if (isLimitReached || isNearingLimit) {
        FixPopColors.Warning.copy(alpha = 0.45f)
    } else {
        FixPopColors.BorderSubtle
    }

    val counterText = when {
        hasOnlyFailures -> "0 worked · $failedCount tried"
        dailyLimit != null && dailyLimit > 0 -> "$successCount of $dailyLimit requests used"
        isZeroFreeTier -> "Not included in free tier"
        else -> {
            val noun = if (successCount == 1) "request" else "requests"
            "$successCount $noun used today"
        }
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

    val resetHint = when {
        isZeroFreeTier -> "Switch to a free-tier model to continue."
        isLimitReached && resetLabel.isNotBlank() ->
            "Daily limit reached for this model. Resets ~$resetLabel."
        isLimitReached ->
            "Daily limit reached for this model. Resets tomorrow."
        hasOnlyFailures ->
            "Switch to a working model or check your provider."
        isNearingLimit && resetLabel.isNotBlank() ->
            "Nearing today's limit. Resets ~$resetLabel."
        isNearingLimit ->
            "Nearing today's limit. Resets tomorrow."
        resetLabel.isNotBlank() ->
            "Limit resets ~$resetLabel."
        else ->
            "Limit resets tomorrow."
    }

    FixPopCard(
        borderColor = cardBorderColor,
        verticalSpacing = FixPopSpacing.GutterMd
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Today's Limit",
                style = TodayLimitCardStyles.Title,
                color = FixPopColors.OnSurfaceMuted
            )

            if (isLimitReached) {
                Spacer(modifier = Modifier.width(FixPopSpacing.GutterSm))
                FixPopStatusBadge(text = "Limit reached", tone = BadgeTone.WARNING)
            } else if (isNearingLimit) {
                Spacer(modifier = Modifier.width(FixPopSpacing.GutterSm))
                FixPopStatusBadge(text = "Near limit", tone = BadgeTone.WARNING)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)) {
            Text(
                text = quota.modelId,
                style = TodayLimitCardStyles.ModelName,
                color = FixPopColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = counterText,
                style = TodayLimitCardStyles.CountLine,
                color = when {
                    isNearingLimit -> FixPopColors.Warning
                    else -> FixPopColors.OnSurface
                }
            )
            if (!failureCaption.isNullOrBlank()) {
                Text(
                    text = failureCaption,
                    style = FixPopTextStyles.BodySm,
                    color = if (hasOnlyFailures) FixPopColors.Warning else FixPopColors.OnSurfaceMuted
                )
            }
        }

        if (dailyLimit != null || isLimitReached) {
            val barFillFraction = when {
                isLimitReached -> 1f
                successCount > 0 -> usageFraction.coerceAtLeast(0.03f)
                else -> 0f
            }
            val barFillColor = when {
                isLimitReached -> FixPopColors.Danger
                isNearingLimit -> FixPopColors.Warning
                else -> FixPopColors.Mint
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(FixPopColors.SurfaceElevated)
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

        if (otherModelQuotas.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = FixPopSpacing.GutterXs),
                verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
            ) {
                otherModelQuotas.forEach { other ->
                    val otherLabel = when {
                        other.successCount == 0 && other.failedCount > 0 ->
                            "0 worked · ${other.failedCount} tried"
                        other.dailyLimit != null && other.dailyLimit > 0 ->
                            "${other.successCount} of ${other.dailyLimit} used"
                        other.dailyLimit == 0 ->
                            "Limit 0"
                        other.failedCount > 0 ->
                            "${other.successCount} used · ${other.failedCount} failed"
                        else ->
                            "${other.successCount} used"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = other.modelId,
                            style = FixPopTextStyles.MonoSm,
                            color = FixPopColors.OnSurfaceMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(FixPopSpacing.GutterSm))
                        Text(
                            text = otherLabel,
                            style = FixPopTextStyles.BodySm.copy(fontFeatureSettings = "tnum"),
                            color = if (other.isExhausted || (other.successCount == 0 && other.failedCount > 0)) {
                                FixPopColors.Warning
                            } else {
                                FixPopColors.OnSurfaceMuted
                            }
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = FixPopSpacing.GutterXs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = resetHint,
                style = TodayLimitCardStyles.ResetLine,
                color = FixPopColors.OnSurfaceMuted,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(FixPopSpacing.GutterMd))
            FixPopPrimaryButton(
                text = "Switch Model",
                onClick = onSwitchModel,
                contentPadding = PaddingValues(
                    horizontal = FixPopSpacing.GutterLg,
                    vertical = FixPopSpacing.GutterSm
                )
            )
        }
    }
}

@Composable
private fun SystemsCheckHealthyCard(
    keyStatus: KeyStatus,
    onClick: () -> Unit
) {
    val keyNote = if (keyStatus == KeyStatus.WORKING) "Key valid" else "Key ready"

    FixPopCard(onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = FixPopColors.Mint,
                    modifier = Modifier.size(22.dp)
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
                ) {
                    Text(
                        text = "All systems good",
                        style = FixPopTextStyles.TitleSm,
                        color = FixPopColors.OnSurface
                    )
                    Text(
                        text = "Accessibility on · Battery not blocking · $keyNote",
                        style = FixPopTextStyles.BodySm,
                        color = FixPopColors.OnSurfaceMuted
                    )
                }
            }

            Spacer(modifier = Modifier.width(FixPopSpacing.GutterSm))

            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Open settings",
                tint = FixPopColors.OnSurfaceMuted,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun SystemsCheckAttentionCard(
    issues: List<SystemIssue>
) {
    val primaryIssue = issues.firstOrNull() ?: return
    val heading = if (issues.size == 1) {
        "One thing needs attention"
    } else {
        "${issues.size} things need attention"
    }

    FixPopCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = FixPopColors.Warning,
                    modifier = Modifier.size(22.dp)
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
                ) {
                    Text(
                        text = heading,
                        style = FixPopTextStyles.TitleSm,
                        color = FixPopColors.OnSurface
                    )
                    Text(
                        text = primaryIssue.message,
                        style = FixPopTextStyles.BodySm,
                        color = FixPopColors.OnSurfaceMuted
                    )
                }
            }

            Spacer(modifier = Modifier.width(FixPopSpacing.GutterMd))

            FixPopSecondaryButton(
                text = "Fix",
                onClick = primaryIssue.onFix,
                contentPadding = PaddingValues(
                    horizontal = FixPopSpacing.GutterLg,
                    vertical = FixPopSpacing.GutterSm
                )
            )
        }
    }
}

@Composable
private fun HistoryNavigationRow(
    onClick: () -> Unit
) {
    FixPopCard(
        onClick = onClick,
        contentPadding = PaddingValues(
            horizontal = FixPopSpacing.CardPad,
            vertical = FixPopSpacing.GutterLg
        )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "History",
                style = FixPopTextStyles.BodyLg,
                color = FixPopColors.OnSurface
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Open history",
                tint = FixPopColors.OnSurfaceMuted,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

private fun buildSystemIssues(
    state: DashboardViewModel.DashboardState,
    context: Context,
    onNavigateToOnboardingStep2: () -> Unit
): List<SystemIssue> {
    val issues = mutableListOf<SystemIssue>()

    if (state.isAccessibilityEnabled && !state.isServiceConnected) {
        issues += SystemIssue(
            message = "FixPop was stopped in the background",
            onFix = {
                openSystemIntentSafely(
                    context = context,
                    intent = SettingsIntents.createAccessibilitySettingsIntent(context.packageName)
                )
            }
        )
    } else if (!state.isServiceConnected) {
        issues += SystemIssue(
            message = "Accessibility service is turned off",
            onFix = onNavigateToOnboardingStep2
        )
    }

    if (!state.isBatteryOptimizationIgnored) {
        issues += SystemIssue(
            message = "Battery settings may stop FixPop",
            onFix = {
                openSystemIntentSafely(
                    context = context,
                    intent = SettingsIntents.createBatteryOptimizationIntent()
                )
            }
        )
    }

    return issues
}

private fun openSystemIntentSafely(context: Context, intent: Intent) {
    runCatching {
        context.startActivity(intent)
    }.onFailure {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
