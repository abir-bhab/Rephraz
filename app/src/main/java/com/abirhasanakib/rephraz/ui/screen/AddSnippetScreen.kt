// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/AddSnippetScreen.kt
package com.abirhasanakib.rephraz.ui.screen

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazScreenHeader
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazRadius
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsViewModel

/**
 * Full-screen contextual Add / Edit Snippet screen matching final Screen 14 (no bottom bar).
 */
@Composable
fun AddSnippetScreen(
    viewModel: CommandsViewModel,
    snippetId: Long?,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val form by viewModel.snippetForm.collectAsStateWithLifecycle()
    val triggerPrefix by viewModel.triggerPrefix.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()
    val isEditingRoute = snippetId != null && snippetId > 0L

    LaunchedEffect(snippetId) {
        if (snippetId != null && snippetId > 0L) {
            viewModel.prepareEditSnippet(snippetId)
        } else {
            viewModel.prepareCreateSnippet()
        }
    }

    LaunchedEffect(toastMessage) {
        toastMessage?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = RephrazSpacing.PageMargin, vertical = RephrazSpacing.GutterXl),
        verticalArrangement = Arrangement.spacedBy(28.dp)
    ) {
        RephrazScreenHeader(
            title = if (isEditingRoute) "Edit Snippet" else "Add Snippet",
            onBack = onNavigateBack
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterLg)
        ) {
            // Trigger field (surface-card fill, mint monospace text matching Screen 14)
            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                OutlinedTextField(
                    value = form.trigger,
                    onValueChange = viewModel::updateSnippetTrigger,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !form.isSaving,
                    singleLine = true,
                    isError = form.triggerError != null,
                    textStyle = RephrazTextStyles.MonoMd.copy(color = RephrazColors.Mint),
                    placeholder = {
                        Text(
                            text = "${triggerPrefix}addr",
                            style = RephrazTextStyles.MonoMd,
                            color = RephrazColors.OnSurfaceMuted
                        )
                    },
                    shape = RoundedCornerShape(RephrazRadius.Md),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = RephrazColors.SurfaceCard,
                        unfocusedContainerColor = RephrazColors.SurfaceCard,
                        errorContainerColor = RephrazColors.SurfaceCard,
                        focusedBorderColor = RephrazColors.Mint,
                        unfocusedBorderColor = RephrazColors.BorderSubtle,
                        errorBorderColor = RephrazColors.Danger,
                        cursorColor = RephrazColors.Mint
                    )
                )

                if (form.triggerError != null) {
                    Text(
                        text = form.triggerError!!,
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.Danger
                    )
                } else if (!form.triggerWarning.isNullOrBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = "Warning",
                            tint = RephrazColors.Warning,
                            modifier = Modifier
                                .padding(top = 1.dp)
                                .size(16.dp)
                        )
                        Text(
                            text = form.triggerWarning.orEmpty(),
                            style = RephrazTextStyles.BodySm,
                            color = RephrazColors.Warning
                        )
                    }
                }
            }

            // Snippet expansion text field
            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                OutlinedTextField(
                    value = form.body,
                    onValueChange = viewModel::updateSnippetBody,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !form.isSaving,
                    singleLine = false,
                    minLines = 4,
                    maxLines = 8,
                    isError = form.bodyError != null,
                    textStyle = RephrazTextStyles.BodyMd.copy(color = RephrazColors.OnSurface),
                    placeholder = {
                        Text(
                            text = "742 Maple Street, Austin, TX",
                            style = RephrazTextStyles.BodyMd,
                            color = RephrazColors.OnSurfaceMuted
                        )
                    },
                    shape = RoundedCornerShape(RephrazRadius.Md),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = RephrazColors.SurfaceCard,
                        unfocusedContainerColor = RephrazColors.SurfaceCard,
                        errorContainerColor = RephrazColors.SurfaceCard,
                        focusedBorderColor = RephrazColors.Mint,
                        unfocusedBorderColor = RephrazColors.BorderSubtle,
                        errorBorderColor = RephrazColors.Danger,
                        cursorColor = RephrazColors.Mint
                    )
                )
                if (form.bodyError != null) {
                    Text(
                        text = form.bodyError!!,
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.Danger
                    )
                }
            }

            val saveLabel = when {
                form.isSaving -> "Saving..."
                form.triggerError == null && !form.triggerWarning.isNullOrBlank() -> "Save anyway"
                else -> "Save Snippet"
            }
            RephrazPrimaryButton(
                text = saveLabel,
                onClick = { viewModel.saveSnippet(onSaved = onNavigateBack) },
                enabled = !form.isSaving && form.triggerError == null,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
