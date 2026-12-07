// app/src/main/java/com/abirhasanakib/fixpop/ui/viewmodel/CommandsViewModel.kt
package com.abirhasanakib.fixpop.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.fixpop.data.local.CommandsTransferCodec
import com.abirhasanakib.fixpop.data.local.DatabaseSeeder
import com.abirhasanakib.fixpop.data.local.entity.SnippetEntity
import com.abirhasanakib.fixpop.data.network.AiCommand
import com.abirhasanakib.fixpop.data.network.AiResult
import com.abirhasanakib.fixpop.di.AppContainer
import com.abirhasanakib.fixpop.engine.SpeedMode
import com.abirhasanakib.fixpop.engine.UserMessages
import com.abirhasanakib.fixpop.service.CommandRegistry
import com.abirhasanakib.fixpop.service.TextReplaceService
import com.abirhasanakib.fixpop.service.TriggerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Top-level segments inside the Commands tab.
 */
enum class CommandsSegment(val label: String) {
    COMMANDS("Commands"),
    PLAYGROUND("Playground"),
    SNIPPETS("Snippets")
}

/**
 * Static descriptor for the 4 core built-in commands shown at the top of the Commands tab.
 */
data class BuiltInCommandInfo(
    val trigger: String,
    val description: String,
    val isTestableInPlayground: Boolean
)

/**
 * Unified ViewModel powering Commands, Playground, Snippets, and Add/Edit Snippet.
 *
 * Handles:
 * - Room CRUD for AI commands (`isAi = true`) and offline snippets (`isAi = false`)
 * - Strict Export/Import JSON (`fixpop-commands.json`, commands + snippets ONLY, never keys)
 * - Restore Default Commands without overwriting user custom commands or keys
 * - Live Playground execution through the real [AppContainer.aiProviderClient] or local snippet engine
 */
class CommandsViewModel(private val container: AppContainer) : ViewModel() {

    companion object {
        const val DEFAULT_PLAYGROUND_SAMPLE = "i has a meeting tommorow"
        val SNIPPET_CATEGORIES = listOf("All", "Personal", "Work", "Study", "Business")
        val SNIPPET_ASSIGNABLE_CATEGORIES = listOf("Personal", "Work", "Study", "Business")

        val CORE_BUILT_IN_COMMANDS = listOf(
            BuiltInCommandInfo("?fix", "Fix grammar, spelling, and clarity", isTestableInPlayground = true),
            BuiltInCommandInfo("?cut", "Cut field text to clipboard", isTestableInPlayground = false),
            BuiltInCommandInfo("?undo", "Revert the last text replacement", isTestableInPlayground = false),
            BuiltInCommandInfo("?redo", "Reapply the undone replacement", isTestableInPlayground = false)
        )
    }

    data class CommandFormState(
        val trigger: String = "",
        val body: String = "",
        val editingId: Long? = null,
        val isAddExpanded: Boolean = false,
        val isEditDialogOpen: Boolean = false,
        val triggerError: String? = null,
        val bodyError: String? = null,
        val isSaving: Boolean = false
    ) {
        val isEditing: Boolean get() = editingId != null
    }

    data class SnippetFormState(
        val trigger: String = "",
        val body: String = "",
        val category: String = "",
        val editingId: Long? = null,
        val triggerError: String? = null,
        val bodyError: String? = null,
        val isSaving: Boolean = false
    ) {
        val isEditing: Boolean get() = editingId != null
    }

    data class PlaygroundState(
        val selectedTrigger: String = "?fix",
        val inputText: String = DEFAULT_PLAYGROUND_SAMPLE,
        val resultText: String? = null,
        val errorMessage: String? = null,
        val noticeMessage: String? = null,
        val isRunning: Boolean = false,
        val hasResult: Boolean = false
    )

    private val repository = container.snippetRepository

    // ── Segment ──

    private val _selectedSegment = MutableStateFlow(CommandsSegment.COMMANDS)
    val selectedSegment: StateFlow<CommandsSegment> = _selectedSegment.asStateFlow()

    fun selectSegment(segment: CommandsSegment) {
        _selectedSegment.value = segment
    }

    // ── Search & Category Filter ──

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedSnippetCategory = MutableStateFlow("All")
    val selectedSnippetCategory: StateFlow<String> = _selectedSnippetCategory.asStateFlow()

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectSnippetCategory(category: String) {
        _selectedSnippetCategory.value = category
    }

    // ── Reactive Command & Snippet Streams ──

    val allItems: StateFlow<List<SnippetEntity>> = repository.allSnippets
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val filteredBuiltInCommands: StateFlow<List<BuiltInCommandInfo>> = _searchQuery
        .map { query ->
            val q = query.trim()
            if (q.isEmpty()) {
                CORE_BUILT_IN_COMMANDS
            } else {
                CORE_BUILT_IN_COMMANDS.filter {
                    it.trigger.contains(q, ignoreCase = true) ||
                        it.description.contains(q, ignoreCase = true)
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CORE_BUILT_IN_COMMANDS)

    val filteredAiCommands: StateFlow<List<SnippetEntity>> = combine(allItems, _searchQuery) { items, query ->
        val q = query.trim()
        items.filter { item ->
            item.isAi &&
                !item.trigger.equals("?fix", ignoreCase = true) &&
                (q.isEmpty() ||
                    item.trigger.contains(q, ignoreCase = true) ||
                    item.label.contains(q, ignoreCase = true) ||
                    item.body.contains(q, ignoreCase = true))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val allAiCommandsForPlayground: StateFlow<List<SnippetEntity>> = allItems
        .map { items ->
            val aiFromDb = items.filter { it.isAi }.sortedBy { it.trigger.lowercase() }
            if (aiFromDb.any { it.trigger.equals("?fix", ignoreCase = true) }) {
                aiFromDb
            } else {
                listOf(
                    SnippetEntity(
                        id = -1L,
                        trigger = AiCommand.FIX.trigger,
                        body = AiCommand.FIX.instruction,
                        label = "Fix",
                        isAi = true
                    )
                ) + aiFromDb
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val allStaticSnippets: StateFlow<List<SnippetEntity>> = allItems
        .map { items -> items.filter { !it.isAi } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val filteredStaticSnippets: StateFlow<List<SnippetEntity>> = combine(
        allItems,
        _selectedSnippetCategory
    ) { items, category ->
        val staticOnly = items.filter { !it.isAi }
        if (category == "All") {
            staticOnly
        } else {
            staticOnly.filter { it.label.equals(category, ignoreCase = true) }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // ── Speed Mode (synced with ModelPreferences) ──

    val speedMode: StateFlow<SpeedMode> = container.modelPreferences.speedModeFlow

    fun setSpeedMode(mode: SpeedMode) {
        container.modelPreferences.setSpeedMode(mode)
        container.engineStateRepository.refresh()
    }

    // ── Custom Command Form (Add collapsible card + Edit dialog) ──

    private val _commandForm = MutableStateFlow(CommandFormState())
    val commandForm: StateFlow<CommandFormState> = _commandForm.asStateFlow()

    fun toggleAddCommandExpanded() {
        val current = _commandForm.value
        if (current.isAddExpanded) {
            _commandForm.value = CommandFormState(isAddExpanded = false)
        } else {
            _commandForm.value = CommandFormState(isAddExpanded = true)
        }
    }

    fun openEditCommand(command: SnippetEntity) {
        _commandForm.value = CommandFormState(
            trigger = command.trigger,
            body = command.body,
            editingId = command.id,
            isAddExpanded = false,
            isEditDialogOpen = true
        )
    }

    fun dismissEditCommand() {
        _commandForm.value = CommandFormState()
    }

    fun updateCommandTrigger(value: String) {
        _commandForm.value = _commandForm.value.copy(trigger = value, triggerError = null)
    }

    fun updateCommandBody(value: String) {
        _commandForm.value = _commandForm.value.copy(body = value, bodyError = null)
    }

    fun saveCustomCommand() {
        val current = _commandForm.value
        val trigger = current.trigger.trim()
        val body = current.body.trim()

        val triggerError = CommandsTransferCodec.validateTrigger(trigger)
        val bodyError = if (body.isEmpty()) "Describe what this command should do" else null
        if (triggerError != null || bodyError != null) {
            _commandForm.value = current.copy(triggerError = triggerError, bodyError = bodyError)
            return
        }

        _commandForm.value = current.copy(isSaving = true)
        viewModelScope.launch {
            try {
                val label = trigger.trimStart('?', '/').replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase() else it.toString()
                }
                if (current.isEditing && current.editingId != null) {
                    val existing = repository.getAllSnippets().find { it.id == current.editingId }
                    val conflict = repository.findByTrigger(trigger)
                    if (conflict != null && conflict.id != current.editingId) {
                        _commandForm.value = _commandForm.value.copy(
                            triggerError = "Command '$trigger' already exists",
                            isSaving = false
                        )
                        return@launch
                    }
                    repository.update(
                        SnippetEntity(
                            id = current.editingId,
                            trigger = trigger,
                            body = body,
                            label = existing?.label?.takeIf { it.isNotBlank() } ?: label,
                            isAi = true,
                            createdAt = existing?.createdAt ?: System.currentTimeMillis()
                        )
                    )
                    TextReplaceService.instance?.refreshCommands()
                    _commandForm.value = CommandFormState()
                    _toastMessage.value = "Updated $trigger"
                } else {
                    if (repository.triggerExists(trigger)) {
                        _commandForm.value = _commandForm.value.copy(
                            triggerError = "Command '$trigger' already exists",
                            isSaving = false
                        )
                        return@launch
                    }
                    repository.insert(
                        SnippetEntity(
                            trigger = trigger,
                            body = body,
                            label = label,
                            isAi = true
                        )
                    )
                    TextReplaceService.instance?.refreshCommands()
                    _commandForm.value = CommandFormState()
                    _toastMessage.value = "Saved $trigger"
                }
            } catch (e: Exception) {
                _commandForm.value = _commandForm.value.copy(isSaving = false)
                _toastMessage.value = "Could not save command"
            }
        }
    }

    fun deleteCommand(command: SnippetEntity) {
        viewModelScope.launch {
            try {
                repository.delete(command)
                TextReplaceService.instance?.refreshCommands()
                _toastMessage.value = "Deleted ${command.trigger}"
            } catch (_: Exception) {
                _toastMessage.value = "Could not delete command"
            }
        }
    }

    // ── Static Snippet Form (Add / Edit Snippet contextual screen) ──

    private val _snippetForm = MutableStateFlow(SnippetFormState())
    val snippetForm: StateFlow<SnippetFormState> = _snippetForm.asStateFlow()

    fun prepareCreateSnippet() {
        val currentCat = _selectedSnippetCategory.value.takeIf { it != "All" } ?: ""
        _snippetForm.value = SnippetFormState(category = currentCat)
    }

    fun prepareEditSnippet(snippetId: Long) {
        if (snippetId <= 0L) {
            prepareCreateSnippet()
            return
        }
        viewModelScope.launch {
            val found = repository.getAllSnippets().find { it.id == snippetId }
            if (found != null) {
                _snippetForm.value = SnippetFormState(
                    trigger = found.trigger,
                    body = found.body,
                    category = found.label,
                    editingId = found.id
                )
            } else {
                prepareCreateSnippet()
            }
        }
    }

    fun updateSnippetTrigger(value: String) {
        _snippetForm.value = _snippetForm.value.copy(trigger = value, triggerError = null)
    }

    fun updateSnippetBody(value: String) {
        _snippetForm.value = _snippetForm.value.copy(body = value, bodyError = null)
    }

    fun updateSnippetCategory(category: String) {
        val next = if (_snippetForm.value.category == category) "" else category
        _snippetForm.value = _snippetForm.value.copy(category = next)
    }

    fun saveSnippet(onSaved: () -> Unit) {
        val current = _snippetForm.value
        val trigger = current.trigger.trim()
        val body = current.body.trim()

        val triggerError = CommandsTransferCodec.validateTrigger(trigger)
        val bodyError = if (body.isEmpty()) "Enter the text it should expand to" else null
        if (triggerError != null || bodyError != null) {
            _snippetForm.value = current.copy(triggerError = triggerError, bodyError = bodyError)
            return
        }

        _snippetForm.value = current.copy(isSaving = true)
        viewModelScope.launch {
            try {
                if (current.isEditing && current.editingId != null) {
                    val existing = repository.getAllSnippets().find { it.id == current.editingId }
                    val conflict = repository.findByTrigger(trigger)
                    if (conflict != null && conflict.id != current.editingId) {
                        _snippetForm.value = _snippetForm.value.copy(
                            triggerError = "Code '$trigger' already exists",
                            isSaving = false
                        )
                        return@launch
                    }
                    repository.update(
                        SnippetEntity(
                            id = current.editingId,
                            trigger = trigger,
                            body = body,
                            label = current.category.trim(),
                            isAi = false,
                            createdAt = existing?.createdAt ?: System.currentTimeMillis()
                        )
                    )
                    TextReplaceService.instance?.refreshCommands()
                    _snippetForm.value = SnippetFormState()
                    _toastMessage.value = "Snippet updated"
                    onSaved()
                } else {
                    if (repository.triggerExists(trigger)) {
                        _snippetForm.value = _snippetForm.value.copy(
                            triggerError = "Code '$trigger' already exists",
                            isSaving = false
                        )
                        return@launch
                    }
                    repository.insert(
                        SnippetEntity(
                            trigger = trigger,
                            body = body,
                            label = current.category.trim(),
                            isAi = false
                        )
                    )
                    TextReplaceService.instance?.refreshCommands()
                    _snippetForm.value = SnippetFormState()
                    _toastMessage.value = "Snippet saved"
                    onSaved()
                }
            } catch (_: Exception) {
                _snippetForm.value = _snippetForm.value.copy(isSaving = false)
                _toastMessage.value = "Could not save snippet"
            }
        }
    }

    fun deleteEditingSnippet(onDeleted: () -> Unit) {
        val editingId = _snippetForm.value.editingId ?: return
        viewModelScope.launch {
            try {
                repository.deleteById(editingId)
                TextReplaceService.instance?.refreshCommands()
                _snippetForm.value = SnippetFormState()
                _toastMessage.value = "Snippet deleted"
                onDeleted()
            } catch (_: Exception) {
                _toastMessage.value = "Could not delete snippet"
            }
        }
    }

    // ── Export / Import Commands JSON (fixpop-commands.json — NEVER keys) ──

    private val _importError = MutableStateFlow<String?>(null)
    val importError: StateFlow<String?> = _importError.asStateFlow()

    fun dismissImportError() {
        _importError.value = null
    }

    suspend fun buildExportJson(): String = withContext(Dispatchers.IO) {
        val all = repository.getAllSnippets()
        CommandsTransferCodec.exportToJson(all)
    }

    fun importCommandsJson(rawJson: String) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val existing = repository.getAllSnippets()
                CommandsTransferCodec.applyImport(
                    rawJson = rawJson,
                    existingCommands = existing,
                    onInsert = { repository.insert(it) },
                    onUpdate = { repository.update(it) }
                )
            }
            when (outcome) {
                is CommandsTransferCodec.ImportOutcome.Success -> {
                    _importError.value = null
                    TextReplaceService.instance?.refreshCommands()
                    _toastMessage.value = when {
                        outcome.totalCount == 0 -> "No commands found in file"
                        outcome.updatedCount == 0 -> "Imported ${outcome.addedCount} command(s)"
                        outcome.addedCount == 0 -> "Updated ${outcome.updatedCount} command(s)"
                        else -> "Imported ${outcome.addedCount} new, updated ${outcome.updatedCount}"
                    }
                }
                is CommandsTransferCodec.ImportOutcome.Invalid -> {
                    _importError.value = outcome.errorMessage
                }
            }
        }
    }

    fun reportExportSucceeded() {
        _toastMessage.value = "Exported ${CommandsTransferCodec.EXPORT_FILENAME}"
    }

    fun reportFileTransferFailed(message: String) {
        _toastMessage.value = message
    }

    // ── Restore Default Commands ──

    fun restoreDefaultCommands() {
        viewModelScope.launch {
            try {
                val restored = withContext(Dispatchers.IO) {
                    DatabaseSeeder.restoreDefaultCommands(
                        context = container.appContext,
                        snippetDao = container.database.snippetDao()
                    )
                }
                TextReplaceService.instance?.refreshCommands()
                _toastMessage.value = if (restored > 0) {
                    "Restored $restored default command(s)"
                } else {
                    "All default commands are already here"
                }
            } catch (_: Exception) {
                _toastMessage.value = "Could not restore default commands"
            }
        }
    }

    // ── Playground Runner ──

    private val _playgroundState = MutableStateFlow(PlaygroundState())
    val playgroundState: StateFlow<PlaygroundState> = _playgroundState.asStateFlow()

    /**
     * Switch to the Playground segment, optionally pre-selecting [trigger] and [inputText].
     */
    fun openPlayground(trigger: String? = null, inputText: String? = null) {
        _selectedSegment.value = CommandsSegment.PLAYGROUND
        val current = _playgroundState.value
        val nextTrigger = trigger?.trim()?.takeIf { it.isNotEmpty() } ?: current.selectedTrigger
        val nextInput = inputText?.takeIf { it.isNotBlank() } ?: current.inputText
        _playgroundState.value = PlaygroundState(
            selectedTrigger = nextTrigger,
            inputText = nextInput
        )
    }

    fun selectPlaygroundTrigger(trigger: String) {
        _playgroundState.value = _playgroundState.value.copy(
            selectedTrigger = trigger,
            errorMessage = null
        )
    }

    fun updatePlaygroundInput(text: String) {
        _playgroundState.value = _playgroundState.value.copy(
            inputText = text,
            errorMessage = null
        )
    }

    /**
     * Execute the selected command against the Playground input text using the real
     * [AppContainer.aiProviderClient] (or local static snippet expansion for non-AI snippets).
     * Never exposes elapsed timing / latency metrics.
     */
    fun runPlaygroundTest() {
        val current = _playgroundState.value
        if (current.isRunning) return
        val input = current.inputText.trim()
        val trigger = current.selectedTrigger.trim().ifEmpty { "?fix" }

        if (input.isEmpty()) {
            _playgroundState.value = current.copy(
                hasResult = true,
                resultText = null,
                errorMessage = "Enter some text to test first.",
                noticeMessage = null
            )
            return
        }

        _playgroundState.value = current.copy(
            isRunning = true,
            errorMessage = null,
            noticeMessage = null
        )

        viewModelScope.launch {
            try {
                val matchedRow = withContext(Dispatchers.IO) {
                    repository.findMatchingTrigger(trigger)
                }

                // Offline static snippet path
                if (matchedRow != null && !matchedRow.isAi) {
                    val expanded = matchedRow.body
                    _playgroundState.value = _playgroundState.value.copy(
                        isRunning = false,
                        hasResult = true,
                        resultText = expanded,
                        errorMessage = null,
                        noticeMessage = "Expanded offline snippet."
                    )
                    return@launch
                }

                val instruction = when {
                    matchedRow != null && matchedRow.isAi -> TriggerEngine.sanitizePrompt(matchedRow.body)
                    else -> AiCommand.fromTrigger(trigger)?.instruction
                        ?: CommandRegistry.DEFAULT_FALLBACK_INSTRUCTION
                }

                val aiResult = container.aiProviderClient.transform(
                    text = input,
                    instruction = instruction,
                    trigger = trigger
                )
                container.engineStateRepository.refresh()

                when (aiResult) {
                    is AiResult.Success -> {
                        val cleaned = aiResult.text.trim()
                        if (cleaned.isEmpty()) {
                            _playgroundState.value = _playgroundState.value.copy(
                                isRunning = false,
                                hasResult = true,
                                resultText = null,
                                errorMessage = UserMessages.EMPTY_RESPONSE,
                                noticeMessage = null
                            )
                        } else {
                            _playgroundState.value = _playgroundState.value.copy(
                                isRunning = false,
                                hasResult = true,
                                resultText = cleaned,
                                errorMessage = null,
                                noticeMessage = UserMessages.forAiResult(aiResult)
                            )
                        }
                    }
                    is AiResult.Error -> {
                        _playgroundState.value = _playgroundState.value.copy(
                            isRunning = false,
                            hasResult = true,
                            resultText = null,
                            errorMessage = UserMessages.forError(aiResult),
                            noticeMessage = null
                        )
                    }
                    is AiResult.NoKeysConfigured -> {
                        _playgroundState.value = _playgroundState.value.copy(
                            isRunning = false,
                            hasResult = true,
                            resultText = null,
                            errorMessage = UserMessages.NO_API_KEY,
                            noticeMessage = null
                        )
                    }
                }
            } catch (_: Exception) {
                _playgroundState.value = _playgroundState.value.copy(
                    isRunning = false,
                    hasResult = true,
                    resultText = null,
                    errorMessage = UserMessages.UNEXPECTED,
                    noticeMessage = null
                )
            }
        }
    }

    // ── Toast ──

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    fun clearToast() {
        _toastMessage.value = null
    }
}
