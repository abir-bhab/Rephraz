// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/OnboardingScreen.kt
package com.abirhasanakib.fixpop.ui.screen

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.fixpop.engine.RestrictedSettingsResolution
import com.abirhasanakib.fixpop.engine.SettingsIntents
import com.abirhasanakib.fixpop.engine.SetupState
import com.abirhasanakib.fixpop.engine.SetupStepId
import com.abirhasanakib.fixpop.ui.components.FixPopCard
import com.abirhasanakib.fixpop.ui.components.FixPopDivider
import com.abirhasanakib.fixpop.ui.components.FixPopPrimaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopSecondaryButton
import com.abirhasanakib.fixpop.ui.theme.FixPopColors
import com.abirhasanakib.fixpop.ui.theme.FixPopMotion
import com.abirhasanakib.fixpop.ui.theme.FixPopRadius
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.theme.FixPopTextStyles
import com.abirhasanakib.fixpop.ui.theme.SourceCodeProFontFamily
import com.abirhasanakib.fixpop.ui.viewmodel.OnboardingViewModel

private const val GEMINI_API_KEY_URL = "https://aistudio.google.com/apikey"
private const val RESTRICTED_SETTINGS_ESCAPE_LINK = "This option isn't on my phone."

/**
 * 3-step Calm Dark Onboarding flow covering all 4 screens/variants:
 * - Step 1: Add your API key
 * - Step 2 (2-Row adaptive): Android 13+ sideloaded devices needing Allow Restricted Settings
 * - Step 2 (1-Row adaptive): Android 12 / Play Store / dismissed restricted settings
 * - Step 3: Try it (Before -> After demo card -> Get Started)
 *
 * Completion on Step 2 is auto-detected from the live accessibility service on ON_RESUME.
 */
@Composable
fun OnboardingScreen(
    viewModel: OnboardingViewModel,
    initialStep: Int = OnboardingViewModel.STEP_API_KEY,
    onFinished: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val currentStep by viewModel.currentStep.collectAsStateWithLifecycle()
    val setupState by viewModel.setupState.collectAsStateWithLifecycle()
    val hasAnyKey by viewModel.hasAnyKey.collectAsStateWithLifecycle()
    val triggerPrefix by viewModel.triggerPrefix.collectAsStateWithLifecycle()

    LaunchedEffect(initialStep) {
        viewModel.setStep(initialStep)
    }

    // Refresh SetupManager and live accessibility service state whenever returning from Settings
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSetup()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FixPopColors.Surface)
            .padding(
                horizontal = FixPopSpacing.PageMargin,
                vertical = FixPopSpacing.GutterXl
            ),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.SectionGap)
    ) {
        // Top row: Skip for now
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Text(
                text = "Skip for now",
                style = FixPopTextStyles.LabelMd,
                color = FixPopColors.OnSurfaceMuted,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable {
                        viewModel.skipOnboarding()
                        onFinished()
                    }
                    .padding(horizontal = FixPopSpacing.GutterSm, vertical = FixPopSpacing.GutterXs)
            )
        }

        // Main step body (vertically centered, scrollable for compact displays)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = currentStep,
                transitionSpec = {
                    (fadeIn(
                        animationSpec = tween(
                            durationMillis = FixPopMotion.SurfaceEnterMs,
                            easing = FixPopMotion.EnterEasing
                        )
                    ) + slideInVertically(
                        animationSpec = tween(
                            durationMillis = FixPopMotion.SurfaceEnterMs,
                            easing = FixPopMotion.EnterEasing
                        ),
                        initialOffsetY = { 16 }
                    )) togetherWith fadeOut(
                        animationSpec = tween(
                            durationMillis = FixPopMotion.SurfaceExitMs,
                            easing = FixPopMotion.ExitEasing
                        )
                    )
                },
                label = "onboardingStep"
            ) { step ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXl)
                ) {
                    when (step) {
                        OnboardingViewModel.STEP_API_KEY -> {
                            StepOneApiKeyContent(
                                hasAnyKey = hasAnyKey,
                                onOpenGeminiKeys = {
                                    runCatching {
                                        val intent = Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(GEMINI_API_KEY_URL)
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        context.startActivity(intent)
                                    }
                                }
                            )
                        }

                        OnboardingViewModel.STEP_ENABLE_SERVICE -> {
                            StepTwoEnableServiceContent(
                                setupState = setupState,
                                triggerPrefix = triggerPrefix,
                                onOpenRestrictedSettings = {
                                    viewModel.markRestrictedSettingsOpened()
                                    runCatching {
                                        context.startActivity(
                                            SettingsIntents.createRestrictedSettingsIntent(
                                                context.packageName
                                            )
                                        )
                                    }
                                },
                                onDismissRestrictedSettings = {
                                    viewModel.markRestrictedSettingsNotOnPhone()
                                },
                                onOpenAccessibilitySettings = {
                                    runCatching {
                                        context.startActivity(
                                            SettingsIntents.createAccessibilitySettingsIntent(
                                                context.packageName
                                            )
                                        )
                                    }
                                }
                            )
                        }

                        else -> {
                            StepThreeTryItContent(triggerPrefix = triggerPrefix)
                        }
                    }
                }
            }
        }

        // Bottom footer: Progress dots + single primary CTA
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterLg),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            OnboardingProgressDots(
                totalSteps = 3,
                currentStep = currentStep
            )

            FixPopPrimaryButton(
                text = if (currentStep == OnboardingViewModel.STEP_TRY_IT) {
                    "Get Started"
                } else {
                    "Continue"
                },
                onClick = {
                    if (currentStep == OnboardingViewModel.STEP_TRY_IT) {
                        viewModel.completeOnboarding()
                        onFinished()
                    } else {
                        val completed = viewModel.nextStep()
                        if (completed) {
                            onFinished()
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun StepOneApiKeyContent(
    hasAnyKey: Boolean,
    onOpenGeminiKeys: () -> Unit
) {
    OnboardingStepIcon(icon = Icons.Rounded.Key)

    Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)) {
        Text(
            text = "Step 1 of 3",
            style = FixPopTextStyles.LabelMd,
            color = FixPopColors.Mint
        )
        Text(
            text = "Add your API key",
            style = FixPopTextStyles.HeadlineLg,
            color = FixPopColors.OnSurface
        )
        Text(
            text = "FixPop connects directly to your chosen AI provider. Your key stays encrypted on your phone and is never shared.",
            style = FixPopTextStyles.BodyLg,
            color = FixPopColors.OnSurfaceMuted
        )
    }

    FixPopCard(
        onClick = if (hasAnyKey) null else onOpenGeminiKeys,
        verticalSpacing = FixPopSpacing.GutterXs
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (hasAnyKey) {
                    "API key ready on this phone"
                } else {
                    "Free keys available from Google Gemini"
                },
                style = FixPopTextStyles.BodyMd,
                color = FixPopColors.OnSurface,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (hasAnyKey) Icons.Rounded.CheckCircle else Icons.Rounded.Lock,
                contentDescription = null,
                tint = FixPopColors.Mint,
                modifier = Modifier
                    .padding(start = FixPopSpacing.GutterMd)
                    .size(20.dp)
            )
        }

        if (!hasAnyKey) {
            Text(
                text = "Tap to get a free key, or paste yours anytime in the Keys tab.",
                style = FixPopTextStyles.BodySm,
                color = FixPopColors.OnSurfaceMuted
            )
        }
    }
}

@Composable
private fun StepTwoEnableServiceContent(
    setupState: SetupState,
    triggerPrefix: String,
    onOpenRestrictedSettings: () -> Unit,
    onDismissRestrictedSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    // Rule B: Show 2-row variant only when SetupManager indicates restricted settings applies
    // and the user has not dismissed it via the escape link.
    val showTwoRowFlow = setupState.needsRestrictedSettingsStep &&
        setupState.restrictedSettingsResolution != RestrictedSettingsResolution.NOT_ON_MY_PHONE

    val restrictedStep = setupState.steps.find { it.id == SetupStepId.ALLOW_RESTRICTED_SETTINGS }
    val accessibilityStep = setupState.steps.find { it.id == SetupStepId.ENABLE_ACCESSIBILITY }

    val step1Completed = restrictedStep?.isCompleted == true
    val step2Unlocked = if (showTwoRowFlow) {
        accessibilityStep?.isUnlocked == true || step1Completed
    } else {
        true
    }
    val isAccessibilityRunning = setupState.isAccessibilityRunning

    OnboardingStepIcon(icon = Icons.Rounded.AccessibilityNew)

    Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)) {
        Text(
            text = "Step 2 of 3",
            style = FixPopTextStyles.LabelMd,
            color = FixPopColors.Mint
        )
        Text(
            text = "Turn it on",
            style = FixPopTextStyles.HeadlineLg,
            color = FixPopColors.OnSurface
        )
        Text(
            text = if (showTwoRowFlow) {
                "Follow these steps so FixPop can spot ${triggerPrefix}fix in any app."
            } else {
                "Turn on FixPop so it can spot ${triggerPrefix}fix in any app."
            },
            style = FixPopTextStyles.BodyLg,
            color = FixPopColors.OnSurfaceMuted
        )
    }

    AnimatedContent(
        targetState = showTwoRowFlow,
        transitionSpec = {
            fadeIn(
                animationSpec = tween(durationMillis = FixPopMotion.SurfaceEnterMs)
            ) togetherWith fadeOut(
                animationSpec = tween(durationMillis = FixPopMotion.SurfaceExitMs)
            )
        },
        label = "adaptiveSetupFlow"
    ) { twoRow ->
        Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)) {
            if (twoRow) {
                // Row 1: Allow Restricted Settings (Android 13+ sideload)
                FixPopCard(verticalSpacing = FixPopSpacing.GutterMd) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
                    ) {
                        StepNumberBadge(
                            number = 1,
                            isCompleted = step1Completed,
                            isActive = true
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
                        ) {
                            Text(
                                text = "Allow Restricted Settings",
                                style = FixPopTextStyles.TitleSm,
                                color = FixPopColors.OnSurface
                            )
                            Text(
                                text = if (step1Completed) {
                                    "Allowed."
                                } else {
                                    "In App info, tap the top-right menu and allow restricted settings."
                                },
                                style = FixPopTextStyles.BodySm,
                                color = FixPopColors.OnSurfaceMuted
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 40.dp),
                        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
                    ) {
                        if (step1Completed) {
                            CompletedStatusPill(
                                text = "Done",
                                onClick = onOpenRestrictedSettings
                            )
                        } else {
                            FixPopSecondaryButton(
                                text = "Open App Info",
                                onClick = onOpenRestrictedSettings,
                                mintStyle = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = RESTRICTED_SETTINGS_ESCAPE_LINK,
                                style = FixPopTextStyles.LabelSm.copy(
                                    textDecoration = TextDecoration.Underline
                                ),
                                color = FixPopColors.OnSurfaceMuted,
                                modifier = Modifier
                                    .clickable(onClick = onDismissRestrictedSettings)
                                    .padding(vertical = FixPopSpacing.GutterXs)
                            )
                        }
                    }
                }

                // Row 2: Turn on FixPop (Accessibility Service)
                AccessibilityStepCard(
                    stepNumber = 2,
                    triggerPrefix = triggerPrefix,
                    isUnlocked = step2Unlocked,
                    isEnabled = isAccessibilityRunning,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings
                )
            } else {
                // 1-Row Variant: Turn on FixPop directly
                AccessibilityStepCard(
                    stepNumber = 1,
                    triggerPrefix = triggerPrefix,
                    isUnlocked = true,
                    isEnabled = isAccessibilityRunning,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings
                )
            }

            Text(
                text = "No extra permissions are needed to set up. FixPop only activates when you type a command.",
                style = FixPopTextStyles.BodySm,
                color = FixPopColors.OnSurfaceMuted,
                modifier = Modifier.padding(horizontal = FixPopSpacing.GutterXs)
            )

            // Quiet secondary documentation note: banking apps limitation (owner approved copy)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = FixPopSpacing.GutterXs,
                        end = FixPopSpacing.GutterXs,
                        top = FixPopSpacing.GutterSm
                    ),
                verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
            ) {
                Text(
                    text = "Banking apps",
                    style = FixPopTextStyles.LabelMd,
                    color = FixPopColors.OnSurfaceMuted
                )
                Text(
                    text = "Some banking and payment apps may ask you to turn off accessibility services before they open. That is their security check. FixPop cannot change it. If that happens, turn FixPop off in Settings, use the banking app, then turn FixPop back on.",
                    style = FixPopTextStyles.BodySm,
                    color = FixPopColors.OnSurfaceMuted
                )
            }
        }
    }
}

@Composable
private fun AccessibilityStepCard(
    stepNumber: Int,
    triggerPrefix: String,
    isUnlocked: Boolean,
    isEnabled: Boolean,
    onOpenAccessibilitySettings: () -> Unit
) {
    FixPopCard(verticalSpacing = FixPopSpacing.GutterMd) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
        ) {
            StepNumberBadge(
                number = stepNumber,
                isCompleted = isEnabled,
                isActive = isUnlocked || isEnabled
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
            ) {
                Text(
                    text = "Turn on FixPop",
                    style = FixPopTextStyles.TitleSm,
                    color = if (isUnlocked || isEnabled) {
                        FixPopColors.OnSurface
                    } else {
                        FixPopColors.OnSurfaceMuted
                    }
                )
                Text(
                    text = "Only reads text ending with ${triggerPrefix}fix.",
                    style = FixPopTextStyles.BodySm,
                    color = FixPopColors.OnSurfaceMuted
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 40.dp)
        ) {
            if (isEnabled) {
                CompletedStatusPill(
                    text = "Enabled",
                    onClick = onOpenAccessibilitySettings
                )
            } else {
                FixPopSecondaryButton(
                    text = "Open Accessibility Settings",
                    onClick = onOpenAccessibilitySettings,
                    enabled = isUnlocked,
                    mintStyle = isUnlocked,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun CompletedStatusPill(
    text: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = CircleShape,
        color = FixPopColors.SurfaceElevated,
        contentColor = FixPopColors.Mint,
        border = BorderStroke(1.dp, FixPopColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FixPopSpacing.GutterLg, vertical = FixPopSpacing.GutterSm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
        ) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = FixPopColors.Mint,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = text,
                style = FixPopTextStyles.LabelMd,
                color = FixPopColors.Mint
            )
        }
    }
}

@Composable
private fun StepNumberBadge(
    number: Int,
    isCompleted: Boolean,
    isActive: Boolean
) {
    val bgColor = if (isActive || isCompleted) {
        FixPopColors.MintContainer
    } else {
        FixPopColors.SurfaceElevated
    }
    val borderColor = if (isActive || isCompleted) {
        FixPopColors.Mint
    } else {
        FixPopColors.BorderSubtle
    }
    val fgColor = if (isActive || isCompleted) {
        FixPopColors.OnMintContainer
    } else {
        FixPopColors.OnSurfaceMuted
    }

    Surface(
        modifier = Modifier.size(28.dp),
        shape = CircleShape,
        color = bgColor,
        contentColor = fgColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (isCompleted) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Completed",
                    tint = fgColor,
                    modifier = Modifier.size(16.dp)
                )
            } else {
                Text(
                    text = number.toString(),
                    style = FixPopTextStyles.LabelMd,
                    color = fgColor
                )
            }
        }
    }
}

@Composable
private fun StepThreeTryItContent(
    triggerPrefix: String
) {
    OnboardingStepIcon(icon = Icons.Rounded.AutoFixHigh)

    Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)) {
        Text(
            text = "Step 3 of 3",
            style = FixPopTextStyles.LabelMd,
            color = FixPopColors.Mint
        )
        Text(
            text = "Try it",
            style = FixPopTextStyles.HeadlineLg,
            color = FixPopColors.OnSurface
        )
        Text(
            text = "Type your message in any app, add ${triggerPrefix}fix at the end, and watch it transform.",
            style = FixPopTextStyles.BodyLg,
            color = FixPopColors.OnSurfaceMuted
        )
    }

    FixPopCard(verticalSpacing = FixPopSpacing.GutterMd) {
        Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)) {
            Text(
                text = "Before",
                style = FixPopTextStyles.LabelSm,
                color = FixPopColors.OnSurfaceMuted
            )
            Text(
                text = buildAnnotatedString {
                    append("i has a meeting tommorow")
                    withStyle(
                        SpanStyle(
                            fontFamily = SourceCodeProFontFamily,
                            fontWeight = FontWeight.Medium,
                            color = FixPopColors.Mint
                        )
                    ) {
                        append("${triggerPrefix}fix")
                    }
                },
                style = FixPopTextStyles.BodyMd,
                color = FixPopColors.OnSurfaceMuted
            )
        }

        FixPopDivider()

        Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)) {
            Text(
                text = "After",
                style = FixPopTextStyles.LabelSm,
                color = FixPopColors.Mint
            )
            Text(
                text = "I have a meeting tomorrow.",
                style = FixPopTextStyles.BodyLg,
                color = FixPopColors.OnSurface
            )
        }
    }
}

@Composable
private fun OnboardingStepIcon(icon: ImageVector) {
    Surface(
        modifier = Modifier.size(56.dp),
        shape = RoundedCornerShape(FixPopRadius.Card),
        color = FixPopColors.SurfaceCard,
        contentColor = FixPopColors.Mint,
        border = BorderStroke(1.dp, FixPopColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = FixPopColors.Mint,
                modifier = Modifier.size(28.dp)
            )
        }
    }
}

@Composable
private fun OnboardingProgressDots(
    totalSteps: Int,
    currentStep: Int
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
    ) {
        repeat(totalSteps) { index ->
            val isActive = index == currentStep
            val width by animateDpAsState(
                targetValue = if (isActive) 24.dp else 8.dp,
                animationSpec = tween(durationMillis = FixPopMotion.StateChangeMs),
                label = "dotWidth"
            )
            val color by animateColorAsState(
                targetValue = if (isActive) FixPopColors.Mint else FixPopColors.BorderSubtle,
                animationSpec = tween(durationMillis = FixPopMotion.StateChangeMs),
                label = "dotColor"
            )
            Box(
                modifier = Modifier
                    .width(width)
                    .height(8.dp)
                    .clip(CircleShape)
                    .background(color)
            )
        }
    }
}
