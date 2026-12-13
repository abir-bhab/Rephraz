// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/AddSnippetScreen.kt
package com.abirhasanakib.rephraz.ui.screen

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDestructiveButton
import com.abirhasanakib.rephraz.ui.components.RephrazPillChip
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazScreenHeader
import com.abirhasanakib.rephraz.ui.components.RephrazTextField
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsViewModel

/**
 * Full-screen contextual Add / Edit Snippet screen (no bottom navigation bar).
 */
@OptIn(ExperimentalLayoutApi::class)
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
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.SectionGap)
    ) {
        RephrazScreenHeader(
            title = if (isEditingRoute) "Edit Snippet" else "Add Snippet",
            onBack = onNavigateBack
        )

        RephrazCard(verticalSpacing = RephrazSpacing.GutterLg) {
            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                RephrazTextField(
                    value = form.trigger,
                    onValueChange = viewModel::updateSnippetTrigger,
                    label = "Code",
                    placeholder = "${triggerPrefix}email",
                    errorText = form.triggerError,
                    monospace = true,
                    singleLine = true,
                    enabled = !form.isSaving
                )
                if (form.triggerError == null && !form.triggerWarning.isNullOrBlank()) {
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

            RephrazTextField(
                value = form.body,
                onValueChange = viewModel::updateSnippetBody,
                label = "Text it expands to",
                placeholder = "hello@example.com",
                errorText = form.bodyError,
                singleLine = false,
                minLines = 4,
                maxLines = 8,
                enabled = !form.isSaving
            )

            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)) {
                Text(
                    text = "Category (optional)",
                    style = RephrazTextStyles.LabelMd,
                    color = RephrazColors.OnSurfaceMuted
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm),
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                ) {
                    CommandsViewModel.SNIPPET_ASSIGNABLE_CATEGORIES.forEach { category ->
                        RephrazPillChip(
                            text = category,
                            selected = form.category.equals(category, ignoreCase = true),
                            onClick = { viewModel.updateSnippetCategory(category) },
                            enabled = !form.isSaving
                        )
                    }
                }
            }

            val saveLabel = when {
                form.isSaving -> "Saving…"
                form.triggerError == null && !form.triggerWarning.isNullOrBlank() -> "Save anyway"
                else -> "Save"
            }
            RephrazPrimaryButton(
                text = saveLabel,
                onClick = { viewModel.saveSnippet(onSaved = onNavigateBack) },
                enabled = !form.isSaving && form.triggerError == null,
                modifier = Modifier.fillMaxWidth()
            )

            if (form.isEditing) {
                RephrazDestructiveButton(
                    text = "Delete",
                    onClick = { viewModel.deleteEditingSnippet(onDeleted = onNavigateBack) },
                    enabled = !form.isSaving,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(
                        horizontal = RephrazSpacing.GutterXl,
                        vertical = RephrazSpacing.GutterMd
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(RephrazSpacing.GutterLg))
    }
}
