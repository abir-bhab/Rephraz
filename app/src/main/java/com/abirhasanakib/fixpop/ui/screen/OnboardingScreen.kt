// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/OnboardingScreen.kt
package com.abirhasanakib.fixpop.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import com.abirhasanakib.fixpop.ui.components.FixPopPrimaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopScreenHeader
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.viewmodel.OnboardingViewModel

/**
 * 3-step Calm Dark Onboarding screen slot — owned by `ui-settings-rest`.
 */
@Composable
fun OnboardingScreen(
    viewModel: OnboardingViewModel,
    initialStep: Int = OnboardingViewModel.STEP_API_KEY,
    onFinished: () -> Unit
) {
    LaunchedEffect(initialStep) {
        viewModel.setStep(initialStep)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = FixPopSpacing.PageMargin, vertical = FixPopSpacing.GutterXl),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        FixPopScreenHeader(title = "Add your API key")
        FixPopPrimaryButton(
            text = "Continue",
            onClick = {
                viewModel.completeOnboarding()
                onFinished()
            }
        )
    }
}
