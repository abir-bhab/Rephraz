// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/OnboardingScreen.kt
package com.abirhasanakib.rephraz.ui.screen

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.engine.SettingsIntents
import com.abirhasanakib.rephraz.engine.SetupState
import com.abirhasanakib.rephraz.engine.SetupStepId
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazMotion
import com.abirhasanakib.rephraz.ui.theme.RephrazRadius
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.theme.SourceCodeProFontFamily
import com.abirhasanakib.rephraz.ui.viewmodel.OnboardingViewModel

/**
 * 3-step Calm Dark Onboarding flow:
 * - Step 1: See It Work (WhatsApp in-place demo)
 * - Step 2: Turn on Rephraz (Allow restricted settings + Turn on)
 * - Step 2 Escape: Full Step 2 screen with only the "Allow restricted settings" box removed
 * - Step 3: You're ready
 *
 * Layout rule (Items 20-21):
 * - Step dots and "Skip for now" pinned at the very top of the screen
 * - Primary Continue / Continue setup / Finish button pinned at the very bottom
 * - Content group vertically centered between them across all onboarding steps
 */
@Composable
fun OnboardingScreen(
    viewModel: OnboardingViewModel,
    initialStep: Int = OnboardingViewModel.STEP_SEE_IT_WORK,
    onFinished: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val currentStep by viewModel.currentStep.collectAsStateWithLifecycle()
    val isEscapeMode by viewModel.isEscapeMode.collectAsStateWithLifecycle()
    val setupState by viewModel.setupState.collectAsStateWithLifecycle()
    val triggerPrefix by viewModel.triggerPrefix.collectAsStateWithLifecycle()

    LaunchedEffect(initialStep) {
        viewModel.setStep(initialStep)
    }

    BackHandler(enabled = isEscapeMode) {
        viewModel.exitEscapeMode()
    }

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

    val dotIndex = when (currentStep) {
        OnboardingViewModel.STEP_SEE_IT_WORK -> 0
        OnboardingViewModel.STEP_TURN_ON -> 1
        else -> 2
    }
    val showSkip = currentStep != OnboardingViewModel.STEP_READY
    val bottomCtaLabel = when (currentStep) {
        OnboardingViewModel.STEP_SEE_IT_WORK -> "Continue"
        OnboardingViewModel.STEP_TURN_ON -> "Continue setup"
        else -> "Finish"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RephrazColors.Surface)
            .padding(
                start = RephrazSpacing.PageMargin,
                end = RephrazSpacing.PageMargin,
                top = 4.dp,
                bottom = RephrazSpacing.GutterMd
            )
    ) {
        // Pinned very top safe area: Step dots + Skip for now (Item 6)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            OnboardingProgressDots(totalSteps = 3, currentStep = dotIndex)
            if (showSkip) {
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
                        .padding(horizontal = RephrazSpacing.GutterXs, vertical = 4.dp)
                )
            }
        }

        // Vertically centered content group between top bar and bottom CTA
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = Pair(currentStep, isEscapeMode),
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
                label = "onboardingStepContent"
            ) { (step, escape) ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = RephrazSpacing.GutterSm),
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
                ) {
                    when (step) {
                        OnboardingViewModel.STEP_SEE_IT_WORK -> {
                            Step1SeeItWorkBody(triggerPrefix = triggerPrefix)
                        }

                        OnboardingViewModel.STEP_TURN_ON -> {
                            Step2TurnOnBody(
                                setupState = setupState,
                                triggerPrefix = triggerPrefix,
                                hideRestrictedSettingsCard = escape || !setupState.needsRestrictedSettingsStep,
                                onOpenAppSettings = {
                                    viewModel.markRestrictedSettingsOpened()
                                    openSystemIntentSafely(
                                        context = context,
                                        intent = SettingsIntents.createRestrictedSettingsIntent(context.packageName)
                                    )
                                },
                                onTapEscape = {
                                    viewModel.enterEscapeMode()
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
                        }

                        else -> {
                            Step3ReadyBody(triggerPrefix = triggerPrefix)
                        }
                    }
                }
            }
        }

        // Pinned very bottom: Primary CTA
        RephrazPrimaryButton(
            text = bottomCtaLabel,
            onClick = {
                when (currentStep) {
                    OnboardingViewModel.STEP_SEE_IT_WORK -> viewModel.nextStep()
                    OnboardingViewModel.STEP_TURN_ON -> viewModel.nextStep()
                    else -> {
                        viewModel.completeOnboarding()
                        onFinished()
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun Step1SeeItWorkBody(
    triggerPrefix: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
        Text(
            text = "Step 1 of 3",
            style = RephrazTextStyles.LabelMd,
            color = RephrazColors.Mint
        )
        Text(
            text = "Fix your writing in any app",
            style = RephrazTextStyles.HeadlineLg,
            color = RephrazColors.OnSurface
        )
        Text(
            text = "Type a command at the end of your text. Rephraz fixes it without leaving the chat.",
            style = RephrazTextStyles.BodyMd,
            color = RephrazColors.OnSurfaceMuted
        )
    }

    // Demo Box Hero
    RephrazCard(
        contentPadding = PaddingValues(RephrazSpacing.GutterLg),
        verticalSpacing = RephrazSpacing.GutterMd
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChatBubble,
                    contentDescription = null,
                    tint = RephrazColors.Mint,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "WhatsApp · In-place",
                    style = RephrazTextStyles.LabelMd,
                    color = RephrazColors.OnSurface
                )
            }
            Surface(
                shape = CircleShape,
                color = RephrazColors.MintContainer,
                shadowElevation = 0.dp,
                tonalElevation = 0.dp
            ) {
                Text(
                    text = "380ms",
                    style = RephrazTextStyles.LabelSm.copy(fontFeatureSettings = "tnum"),
                    color = RephrazColors.OnMintContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
            Text(
                text = "You type",
                style = RephrazTextStyles.LabelSm,
                color = RephrazColors.OnSurfaceMuted
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(RephrazRadius.Md),
                color = RephrazColors.SurfaceElevated,
                border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
                shadowElevation = 0.dp,
                tonalElevation = 0.dp
            ) {
                Text(
                    text = buildAnnotatedString {
                        append("hey sorry cant make it to the 3pm sync, can we move to tomorrow morning ")
                        withStyle(
                            SpanStyle(
                                fontFamily = SourceCodeProFontFamily,
                                fontWeight = FontWeight.Medium,
                                color = RephrazColors.Mint
                            )
                        ) {
                            append("${triggerPrefix}formal")
                        }
                    },
                    style = RephrazTextStyles.BodyMd,
                    color = RephrazColors.OnSurfaceMuted,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = RephrazSpacing.GutterMd)
                )
            }
        }

        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.ArrowDownward,
                contentDescription = null,
                tint = RephrazColors.Mint,
                modifier = Modifier.size(20.dp)
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
            Text(
                text = "Replaced in place",
                style = RephrazTextStyles.LabelSm,
                color = RephrazColors.Mint
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(RephrazRadius.Md),
                color = RephrazColors.SurfaceElevated,
                border = BorderStroke(1.dp, RephrazColors.Mint.copy(alpha = 0.4f)),
                shadowElevation = 0.dp,
                tonalElevation = 0.dp
            ) {
                Text(
                    text = "Hi there, I won't be able to make our 3:00 PM sync today. Would tomorrow morning work for you instead?",
                    style = RephrazTextStyles.BodyMd,
                    color = RephrazColors.OnSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = RephrazSpacing.GutterMd)
                )
            }
        }
    }
}

@Composable
private fun Step2TurnOnBody(
    setupState: SetupState,
    triggerPrefix: String,
    hideRestrictedSettingsCard: Boolean,
    onOpenAppSettings: () -> Unit,
    onTapEscape: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenBatterySettings: () -> Unit
) {
    val restrictedStep = setupState.steps.find { it.id == SetupStepId.ALLOW_RESTRICTED_SETTINGS }
    val accessibilityStep = setupState.steps.find { it.id == SetupStepId.ENABLE_ACCESSIBILITY }
    val restrictedProvenCompleted = restrictedStep?.isCompleted == true
    val accessibilityUnlocked = hideRestrictedSettingsCard || accessibilityStep?.isUnlocked == true
    val isRunning = setupState.isAccessibilityRunning
    val isBatteryUnrestricted = setupState.isBatteryUnrestricted
    val cardPadding = PaddingValues(horizontal = RephrazSpacing.GutterLg, vertical = 12.dp)

    Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
        Text(
            text = "Step 2 of 3",
            style = RephrazTextStyles.LabelMd,
            color = RephrazColors.Mint
        )
        Text(
            text = "Turn on Rephraz",
            style = RephrazTextStyles.HeadlineLg,
            color = RephrazColors.OnSurface
        )
        Text(
            text = buildAnnotatedString {
                append("Follow these steps so Rephraz can spot ")
                withStyle(
                    SpanStyle(
                        fontFamily = SourceCodeProFontFamily,
                        fontWeight = FontWeight.Medium,
                        color = RephrazColors.Mint
                    )
                ) {
                    append("${triggerPrefix}fix")
                }
                append(" in any app.")
            },
            style = RephrazTextStyles.BodyMd,
            color = RephrazColors.OnSurfaceMuted
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!hideRestrictedSettingsCard) {
            // Card 1: Allow restricted settings (completed ONLY when truly proven allowed)
            RephrazCard(
                contentPadding = cardPadding,
                verticalSpacing = 10.dp
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
                ) {
                    OnboardingStepCircle(number = 1, isActive = true, isCompleted = restrictedProvenCompleted)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Allow restricted settings",
                            style = RephrazTextStyles.TitleSm,
                            color = RephrazColors.OnSurface
                        )
                        Text(
                            text = "In App info, tap the top right menu and allow restricted settings.",
                            style = RephrazTextStyles.BodySm,
                            color = RephrazColors.OnSurfaceMuted
                        )
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Surface(
                        onClick = onOpenAppSettings,
                        modifier = Modifier.fillMaxWidth(),
                        shape = CircleShape,
                        color = RephrazColors.MintContainer,
                        contentColor = RephrazColors.Mint,
                        border = BorderStroke(1.dp, RephrazColors.Mint.copy(alpha = 0.5f)),
                        shadowElevation = 0.dp,
                        tonalElevation = 0.dp
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (restrictedProvenCompleted) "Allowed" else "Open App Settings",
                                style = RephrazTextStyles.LabelMd,
                                color = RephrazColors.Mint
                            )
                        }
                    }

                    if (!restrictedProvenCompleted) {
                        Text(
                            text = "This option isn't on my phone.",
                            style = RephrazTextStyles.BodySm.copy(textDecoration = TextDecoration.Underline),
                            color = RephrazColors.OnSurfaceMuted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .clickable(onClick = onTapEscape)
                                .padding(vertical = 2.dp)
                        )
                    }
                }
            }
        }

        // Card 2: Turn on accessibility
        RephrazCard(
            contentPadding = cardPadding,
            verticalSpacing = 10.dp
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
            ) {
                OnboardingStepCircle(
                    number = if (hideRestrictedSettingsCard) 1 else 2,
                    isActive = accessibilityUnlocked || isRunning,
                    isCompleted = isRunning
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Turn on accessibility",
                        style = RephrazTextStyles.TitleSm,
                        color = RephrazColors.OnSurface
                    )
                    Text(
                        text = "Only reads text ending with a command.",
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted
                    )
                }
            }

            RephrazSecondaryButton(
                text = if (isRunning) "Enabled" else "Open Accessibility Settings",
                onClick = onOpenAccessibilitySettings,
                mintStyle = accessibilityUnlocked || isRunning,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 9.dp, horizontal = RephrazSpacing.GutterLg)
            )
        }

        // Card 3: Battery No restrictions
        RephrazCard(
            contentPadding = cardPadding,
            verticalSpacing = 10.dp
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
            ) {
                OnboardingStepCircle(
                    number = if (hideRestrictedSettingsCard) 2 else 3,
                    isActive = isRunning || isBatteryUnrestricted,
                    isCompleted = isBatteryUnrestricted
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Battery No restrictions",
                        style = RephrazTextStyles.TitleSm,
                        color = RephrazColors.OnSurface
                    )
                    Text(
                        text = "Keep Rephraz active in the background (App info › Power › No restrictions).",
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted
                    )
                }
            }

            RephrazSecondaryButton(
                text = if (isBatteryUnrestricted) "Unrestricted" else "Open Battery Settings",
                onClick = onOpenBatterySettings,
                mintStyle = isBatteryUnrestricted || isRunning,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 9.dp, horizontal = RephrazSpacing.GutterLg)
            )
        }
    }
}

@Composable
private fun Step3ReadyBody(
    triggerPrefix: String
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(RephrazColors.MintContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = RephrazColors.OnMintContainer,
                modifier = Modifier.size(32.dp)
            )
        }
        Text(
            text = "You're ready",
            style = RephrazTextStyles.HeadlineLg,
            color = RephrazColors.OnSurface,
            textAlign = TextAlign.Center
        )
        Text(
            text = buildAnnotatedString {
                append("One last thing inside the app: add your free API key. Then type ")
                withStyle(
                    SpanStyle(
                        fontFamily = SourceCodeProFontFamily,
                        fontWeight = FontWeight.Medium,
                        color = RephrazColors.Mint
                    )
                ) {
                    append("${triggerPrefix}fix")
                }
                append(" at the end of any message, in any app, and watch it fix itself.")
            },
            style = RephrazTextStyles.BodyMd,
            color = RephrazColors.OnSurfaceMuted,
            textAlign = TextAlign.Center
        )
    }

    RephrazCard(
        contentPadding = PaddingValues(RephrazSpacing.GutterLg),
        verticalSpacing = RephrazSpacing.GutterMd
    ) {
        ReadyCheckRow("Rephraz is on")
        ReadyCheckRow("Works in WhatsApp, Gmail, and any app")
        ReadyCheckRow("Your key stays on your phone")
    }
}

@Composable
private fun ReadyCheckRow(label: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
    ) {
        Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = RephrazColors.Mint,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            style = RephrazTextStyles.BodyMd,
            color = RephrazColors.OnSurface
        )
    }
}

@Composable
private fun OnboardingStepCircle(
    number: Int,
    isActive: Boolean,
    isCompleted: Boolean
) {
    val bgColor = if (isActive || isCompleted) RephrazColors.MintContainer else RephrazColors.SurfaceElevated
    val borderColor = if (isActive || isCompleted) RephrazColors.Mint.copy(alpha = 0.6f) else RephrazColors.BorderSubtle
    val fgColor = if (isActive || isCompleted) RephrazColors.Mint else RephrazColors.OnSurfaceMuted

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
                targetValue = if (isActive) 20.dp else 6.dp,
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
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(color)
            )
        }
    }
}
