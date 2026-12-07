// app/src/main/java/com/abirhasanakib/fixpop/ui/viewmodel/SnippetViewModel.kt
package com.abirhasanakib.fixpop.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.fixpop.data.local.entity.SnippetEntity
import com.abirhasanakib.fixpop.data.local.repository.SnippetRepository
import com.abirhasanakib.fixpop.service.TextReplaceService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * ViewModel for the Snippet Manager screen.
 *
 * Provides reactive snippet list via StateFlow and CRUD operations
 * with validation. Form state is managed here so it survives
 * configuration changes.
 */
class SnippetViewModel(private val repository: SnippetRepository) : ViewModel() {

    /**
     * Represents the state of the snippet creation/editing form.
     */
    data class FormState(
        val trigger: String = "",
        val body: String = "",
        val label: String = "",
        val isAi: Boolean = false,
        val editingSnippetId: Long? = null,
        val triggerError: String? = null,
        val bodyError: String? = null,
        val isFormVisible: Boolean = false,
        val isSaving: Boolean = false
    ) {
        val isEditing: Boolean get() = editingSnippetId != null
    }

    // ── Search ──

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    /**
     * Reactive list of snippets — automatically updates when the DB changes
     * or when the search query changes.
     */
    val snippets: StateFlow<List<SnippetEntity>> = _searchQuery
        .flatMapLatest { query ->
            if (query.isBlank()) {
                repository.allSnippets
            } else {
                repository.search(query)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // ── Form State ──

    private val _formState = MutableStateFlow(FormState())
    val formState: StateFlow<FormState> = _formState.asStateFlow()

    // ── Event State ──

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    // ── Search Actions ──

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    // ── Form Actions ──

    /**
     * Show the creation form with empty fields.
     */
    fun showCreateForm() {
        _formState.value = FormState(isFormVisible = true)
    }

    /**
     * Show the edit form pre-populated with the given snippet's data.
     */
    fun showEditForm(snippet: SnippetEntity) {
        _formState.value = FormState(
            trigger = snippet.trigger,
            body = snippet.body,
            label = snippet.label,
            isAi = snippet.isAi,
            editingSnippetId = snippet.id,
            isFormVisible = true
        )
    }

    /**
     * Hide the form and reset all fields.
     */
    fun dismissForm() {
        _formState.value = FormState()
    }

    fun updateTrigger(value: String) {
        _formState.value = _formState.value.copy(
            trigger = value,
            triggerError = null // Clear error on edit
        )
    }

    fun updateBody(value: String) {
        _formState.value = _formState.value.copy(
            body = value,
            bodyError = null
        )
    }

    fun updateLabel(value: String) {
        _formState.value = _formState.value.copy(label = value)
    }

    fun updateIsAi(value: Boolean) {
        _formState.value = _formState.value.copy(isAi = value)
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    /**
     * Validate the form and save (insert or update) the snippet.
     *
     * Validation rules:
     * - Trigger must start with ? or /
     * - Trigger must contain only alphanumeric, underscore, colon, hyphen (after prefix)
     * - Trigger must not contain spaces
     * - Body must not be empty
     * - Trigger must be unique (for new snippets)
     */
    fun saveSnippet() {
        val current = _formState.value
        var hasError = false

        // Validate trigger
        val trigger = current.trigger.trim()
        val triggerError = validateTrigger(trigger)
        if (triggerError != null) {
            _formState.value = current.copy(triggerError = triggerError)
            hasError = true
        }

        // Validate body
        val body = current.body.trim()
        if (body.isEmpty()) {
            _formState.value = _formState.value.copy(bodyError = "Replacement text is required")
            hasError = true
        }

        if (hasError) return

        _formState.value = _formState.value.copy(isSaving = true)

        viewModelScope.launch {
            try {
                if (current.isEditing) {
                    // Update existing snippet
                    repository.update(
                        SnippetEntity(
                            id = current.editingSnippetId!!,
                            trigger = trigger,
                            body = body,
                            label = current.label.trim(),
                            isAi = current.isAi
                        )
                    )
                    TextReplaceService.instance?.refreshCommands()
                    _toastMessage.value = "Snippet updated"
                } else {
                    // Check for duplicate trigger
                    if (repository.triggerExists(trigger)) {
                        _formState.value = _formState.value.copy(
                            triggerError = "Trigger '$trigger' already exists",
                            isSaving = false
                        )
                        return@launch
                    }

                    // Insert new snippet
                    repository.insert(
                        SnippetEntity(
                            trigger = trigger,
                            body = body,
                            label = current.label.trim(),
                            isAi = current.isAi
                        )
                    )
                    TextReplaceService.instance?.refreshCommands()
                    _toastMessage.value = "Snippet created"
                }

                dismissForm()
            } catch (e: Exception) {
                _formState.value = _formState.value.copy(isSaving = false)
                _toastMessage.value = "Error: ${e.message}"
            }
        }
    }

    /**
     * Delete a snippet by entity.
     */
    fun deleteSnippet(snippet: SnippetEntity) {
        viewModelScope.launch {
            try {
                repository.delete(snippet)
                TextReplaceService.instance?.refreshCommands()
                _toastMessage.value = "Snippet '${snippet.trigger}' deleted"
            } catch (e: Exception) {
                _toastMessage.value = "Error deleting snippet: ${e.message}"
            }
        }
    }

    /**
     * Validate the trigger string.
     * Returns an error message or null if valid.
     */
    private fun validateTrigger(trigger: String): String? {
        if (trigger.isEmpty()) {
            return "Trigger is required"
        }
        if (!trigger.startsWith("?") && !trigger.startsWith("/")) {
            return "Trigger must start with ? or /"
        }
        if (trigger.length < 2) {
            return "Trigger must have at least one character after the prefix"
        }
        if (trigger.contains(" ")) {
            return "Trigger must not contain spaces"
        }
        val afterPrefix = trigger.substring(1)
        val validPattern = Regex("^[a-zA-Z0-9_:\\-]+$")
        if (!validPattern.matches(afterPrefix)) {
            return "Trigger may only contain letters, numbers, _, :, -"
        }
        return null
    }
}
