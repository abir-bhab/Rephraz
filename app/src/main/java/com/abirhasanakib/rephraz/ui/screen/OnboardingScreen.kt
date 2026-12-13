// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/OnboardingScreen.kt
package com.abirhasanakib.rephraz.ui.screen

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
import com.abirhasanakib.rephraz.engine.RestrictedSettingsResolution
import com.abirhasanakib.rephraz.engine.SettingsIntents
import com.abirhasanakib.rephraz.engine.SetupState
import com.abirhasanakib.rephraz.engine.SetupStepId
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazMotion
import com.abirhasanakib.rephraz.ui.theme.RephrazRadius
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.theme.SourceCodeProFontFamily
import com.abirhasanakib.rephraz.ui.viewmodel.OnboardingViewModel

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
            .background(RephrazColors.Surface)
            .padding(
                horizontal = RephrazSpacing.PageMargin,
                vertical = RephrazSpacing.GutterXl
            ),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.SectionGap)
    ) {
        // Top row: Skip for now
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Text(
                text = "Skip for now",
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.OnSurfaceMuted,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable {
                        viewModel.skipOnboarding()
                        onFinished()
                    }
                    .padding(horizontal = RephrazSpacing.GutterSm, vertical = RephrazSpacing.GutterXs)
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
                            durationMillis = RephrazMotion.SurfaceEnterMs,
                            easing = RephrazMotion.EnterEasing
                        )
                    ) + slideInVertically(
                        animationSpec = tween(
                            durationMillis = RephrazMotion.SurfaceEnterMs,
                            easing = RephrazMotion.EnterEasing
                        ),
                        initialOffsetY = { 16 }
                    )) togetherWith fadeOut(
                        animationSpec = tween(
                            durationMillis = RephrazMotion.SurfaceExitMs,
                            easing = RephrazMotion.ExitEasing
                        )
                    )
                },
                label = "onboardingStep"
            ) { step ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXl)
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
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterLg),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            OnboardingProgressDots(
                totalSteps = 3,
                currentStep = currentStep
            )

            RephrazPrimaryButton(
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

    Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)) {
        Text(
            text = "Step 1 of 3",
            style = RephrazTextStyles.LabelMd,
            color = RephrazColors.Mint
        )
        Text(
            text = "Add your API key",
            style = RephrazTextStyles.HeadlineLg,
            color = RephrazColors.OnSurface
        )
        Text(
            text = "Rephraz connects directly to your chosen AI provider. Your key stays encrypted on your phone and is never shared.",
            style = RephrazTextStyles.BodyLg,
            color = RephrazColors.OnSurfaceMuted
        )
    }

    RephrazCard(
        onClick = if (hasAnyKey) null else onOpenGeminiKeys,
        verticalSpacing = RephrazSpacing.GutterXs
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
                style = RephrazTextStyles.BodyMd,
                color = RephrazColors.OnSurface,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (hasAnyKey) Icons.Rounded.CheckCircle else Icons.Rounded.Lock,
                contentDescription = null,
                tint = RephrazColors.Mint,
                modifier = Modifier
                    .padding(start = RephrazSpacing.GutterMd)
                    .size(20.dp)
            )
        }

        if (!hasAnyKey) {
            Text(
                text = "Tap to get a free key, or paste yours anytime in the Keys tab.",
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted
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

    Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)) {
        Text(
            text = "Step 2 of 3",
            style = RephrazTextStyles.LabelMd,
            color = RephrazColors.Mint
        )
        Text(
            text = "Turn it on",
            style = RephrazTextStyles.HeadlineLg,
            color = RephrazColors.OnSurface
        )
        Text(
            text = if (showTwoRowFlow) {
                "Follow these steps so Rephraz can spot ${triggerPrefix}fix in any app."
            } else {
                "Turn on Rephraz so it can spot ${triggerPrefix}fix in any app."
            },
            style = RephrazTextStyles.BodyLg,
            color = RephrazColors.OnSurfaceMuted
        )
    }

    AnimatedContent(
        targetState = showTwoRowFlow,
        transitionSpec = {
            fadeIn(
                animationSpec = tween(durationMillis = RephrazMotion.SurfaceEnterMs)
            ) togetherWith fadeOut(
                animationSpec = tween(durationMillis = RephrazMotion.SurfaceExitMs)
            )
        },
        label = "adaptiveSetupFlow"
    ) { twoRow ->
        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)) {
            if (twoRow) {
                // Row 1: Allow Restricted Settings (Android 13+ sideload)
                RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
                    ) {
                        StepNumberBadge(
                            number = 1,
                            isCompleted = step1Completed,
                            isActive = true
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                        ) {
                            Text(
                                text = "Allow Restricted Settings",
                                style = RephrazTextStyles.TitleSm,
                                color = RephrazColors.OnSurface
                            )
                            Text(
                                text = if (step1Completed) {
                                    "Allowed."
                                } else {
                                    "In App info, tap the top-right menu and allow restricted settings."
                                },
                                style = RephrazTextStyles.BodySm,
                                color = RephrazColors.OnSurfaceMuted
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 40.dp),
                        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                    ) {
                        if (step1Completed) {
                            CompletedStatusPill(
                                text = "Done",
                                onClick = onOpenRestrictedSettings
                            )
                        } else {
                            RephrazSecondaryButton(
                                text = "Open App Info",
                                onClick = onOpenRestrictedSettings,
                                mintStyle = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = RESTRICTED_SETTINGS_ESCAPE_LINK,
                                style = RephrazTextStyles.LabelSm.copy(
                                    textDecoration = TextDecoration.Underline
                                ),
                                color = RephrazColors.OnSurfaceMuted,
                                modifier = Modifier
                                    .clickable(onClick = onDismissRestrictedSettings)
                                    .padding(vertical = RephrazSpacing.GutterXs)
                            )
                        }
                    }
                }

                // Row 2: Turn on Rephraz (Accessibility Service)
                AccessibilityStepCard(
                    stepNumber = 2,
                    triggerPrefix = triggerPrefix,
                    isUnlocked = step2Unlocked,
                    isEnabled = isAccessibilityRunning,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings
                )
            } else {
                // 1-Row Variant: Turn on Rephraz directly
                AccessibilityStepCard(
                    stepNumber = 1,
                    triggerPrefix = triggerPrefix,
                    isUnlocked = true,
                    isEnabled = isAccessibilityRunning,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings
                )
            }

            Text(
                text = "No extra permissions are needed to set up. Rephraz only activates when you type a command.",
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted,
                modifier = Modifier.padding(horizontal = RephrazSpacing.GutterXs)
            )

            // Quiet secondary documentation note: banking apps limitation (owner approved copy)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = RephrazSpacing.GutterXs,
                        end = RephrazSpacing.GutterXs,
                        top = RephrazSpacing.GutterSm
                    ),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
            ) {
                Text(
                    text = "Banking apps",
                    style = RephrazTextStyles.LabelMd,
                    color = RephrazColors.OnSurfaceMuted
                )
                Text(
                    text = "Some banking and payment apps may ask you to turn off accessibility services before they open. That is their security check. Rephraz cannot change it. If that happens, turn Rephraz off in Settings, use the banking app, then turn Rephraz back on.",
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.OnSurfaceMuted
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
    RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
        ) {
            StepNumberBadge(
                number = stepNumber,
                isCompleted = isEnabled,
                isActive = isUnlocked || isEnabled
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
            ) {
                Text(
                    text = "Turn on Rephraz",
                    style = RephrazTextStyles.TitleSm,
                    color = if (isUnlocked || isEnabled) {
                        RephrazColors.OnSurface
                    } else {
                        RephrazColors.OnSurfaceMuted
                    }
                )
                Text(
                    text = "Only reads text ending with ${triggerPrefix}fix.",
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.OnSurfaceMuted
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
                RephrazSecondaryButton(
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
        color = RephrazColors.SurfaceElevated,
        contentColor = RephrazColors.Mint,
        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterSm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
        ) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = RephrazColors.Mint,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = text,
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.Mint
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
        RephrazColors.MintContainer
    } else {
        RephrazColors.SurfaceElevated
    }
    val borderColor = if (isActive || isCompleted) {
        RephrazColors.Mint
    } else {
        RephrazColors.BorderSubtle
    }
    val fgColor = if (isActive || isCompleted) {
        RephrazColors.OnMintContainer
    } else {
        RephrazColors.OnSurfaceMuted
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
                    style = RephrazTextStyles.LabelMd,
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

    Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)) {
        Text(
            text = "Step 3 of 3",
            style = RephrazTextStyles.LabelMd,
            color = RephrazColors.Mint
        )
        Text(
            text = "Try it",
            style = RephrazTextStyles.HeadlineLg,
            color = RephrazColors.OnSurface
        )
        Text(
            text = "Type your message in any app, add ${triggerPrefix}fix at the end, and watch it transform.",
            style = RephrazTextStyles.BodyLg,
            color = RephrazColors.OnSurfaceMuted
        )
    }

    RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
            Text(
                text = "Before",
                style = RephrazTextStyles.LabelSm,
                color = RephrazColors.OnSurfaceMuted
            )
            Text(
                text = buildAnnotatedString {
                    append("i has a meeting tommorow")
                    withStyle(
                        SpanStyle(
                            fontFamily = SourceCodeProFontFamily,
                            fontWeight = FontWeight.Medium,
                            color = RephrazColors.Mint
                        )
                    ) {
                        append("${triggerPrefix}fix")
                    }
                },
                style = RephrazTextStyles.BodyMd,
                color = RephrazColors.OnSurfaceMuted
            )
        }

        RephrazDivider()

        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
            Text(
                text = "After",
                style = RephrazTextStyles.LabelSm,
                color = RephrazColors.Mint
            )
            Text(
                text = "I have a meeting tomorrow.",
                style = RephrazTextStyles.BodyLg,
                color = RephrazColors.OnSurface
            )
        }
    }
}

@Composable
private fun OnboardingStepIcon(icon: ImageVector) {
    Surface(
        modifier = Modifier.size(56.dp),
        shape = RoundedCornerShape(RephrazRadius.Card),
        color = RephrazColors.SurfaceCard,
        contentColor = RephrazColors.Mint,
        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = RephrazColors.Mint,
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
        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
    ) {
        repeat(totalSteps) { index ->
            val isActive = index == currentStep
            val width by animateDpAsState(
                targetValue = if (isActive) 24.dp else 8.dp,
                animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
                label = "dotWidth"
            )
            val color by animateColorAsState(
                targetValue = if (isActive) RephrazColors.Mint else RephrazColors.BorderSubtle,
                animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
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
