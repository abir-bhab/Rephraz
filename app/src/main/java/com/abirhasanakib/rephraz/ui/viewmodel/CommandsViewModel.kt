// app/src/main/java/com/abirhasanakib/rephraz/ui/viewmodel/CommandsViewModel.kt
package com.abirhasanakib.rephraz.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.rephraz.data.local.CommandsTransferCodec
import com.abirhasanakib.rephraz.data.local.DatabaseSeeder
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.data.network.AiCommand
import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.di.AppContainer
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.engine.SpeedMode
import com.abirhasanakib.rephraz.engine.UserMessages
import com.abirhasanakib.rephraz.service.CommandRegistry
import com.abirhasanakib.rephraz.service.TextReplaceService
import com.abirhasanakib.rephraz.service.TriggerEngine
import com.abirhasanakib.rephraz.service.TriggerSimilarityChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
 * Top-level segments inside the Commands tab (exact order from Screens 06-15).
 */
enum class CommandsSegment(val label: String) {
    COMMANDS("Commands"),
    SNIPPETS("Snippets"),
    PLAYGROUND("Playground")
}

/**
 * Static descriptor for non-editable engine built-in commands shown at the top of Commands.
 */
data class BuiltInCommandInfo(
    val trigger: String,
    val description: String,
    val isTestableInPlayground: Boolean = false
)

/**
 * Unified ViewModel powering Commands, Snippets, Playground, and Add/Edit Snippet.
 */
class CommandsViewModel(private val container: AppContainer) : ViewModel() {

    companion object {
        private const val KEY_HAS_CREATED_SNIPPET = "has_created_snippet_ever"
        private const val UNDO_WINDOW_MS = 5_000L

        const val DEFAULT_PLAYGROUND_SAMPLE = "i has a meeting tommorow"
        val SNIPPET_CATEGORIES = listOf("All", "Personal", "Work", "Study", "Business")
        val SNIPPET_ASSIGNABLE_CATEGORIES = listOf("Personal", "Work", "Study", "Business")

        fun builtInCommandsFor(prefix: String): List<BuiltInCommandInfo> {
            val p = ModelPreferences.sanitizeTriggerPrefix(prefix) ?: ModelPreferences.DEFAULT_TRIGGER_PREFIX
            return listOf(
                BuiltInCommandInfo("${p}copy", "Copy text to clipboard", isTestableInPlayground = false),
                BuiltInCommandInfo("${p}cut", "Cut text to clipboard", isTestableInPlayground = false),
                BuiltInCommandInfo("${p}paste", "Insert clipboard text", isTestableInPlayground = false),
                BuiltInCommandInfo("${p}replace", "Replace old>new in text", isTestableInPlayground = false),
                BuiltInCommandInfo("${p}undo", "Revert the last replacement", isTestableInPlayground = false),
                BuiltInCommandInfo("${p}redo", "Reapply the last undone fix", isTestableInPlayground = false),
                BuiltInCommandInfo("${p}translate:xx", "Translate to language code", isTestableInPlayground = true)
            )
        }

        val CORE_BUILT_IN_COMMANDS = builtInCommandsFor(ModelPreferences.DEFAULT_TRIGGER_PREFIX)

        fun displayNameForCommand(command: SnippetEntity, activePrefix: String): String {
            val cleanedLabel = command.label.trim()
            if (cleanedLabel.isNotEmpty()) return cleanedLabel
            val bare = stripPrefix(command.trigger, activePrefix).lowercase()
            return bare.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }

        private fun stripPrefix(raw: String, activePrefix: String): String {
            val trimmed = raw.trim()
            return when {
                trimmed.startsWith(activePrefix) -> trimmed.substring(activePrefix.length)
                else -> trimmed.dropWhile { !it.isLetterOrDigit() }
            }
        }
    }

    data class CommandFormState(
        val trigger: String = "",
        val name: String = "",
        val body: String = "",
        val editingId: Long? = null,
        val editingOriginalTrigger: String? = null,
        val isAddExpanded: Boolean = false,
        val isEditDialogOpen: Boolean = false,
        val triggerError: String? = null,
        val triggerWarning: String? = null,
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
        val editingOriginalTrigger: String? = null,
        val triggerError: String? = null,
        val triggerWarning: String? = null,
        val bodyError: String? = null,
        val isSaving: Boolean = false
    ) {
        val isEditing: Boolean get() = editingId != null
    }

    data class DeletedItemUndo(
        val entity: SnippetEntity,
        val message: String,
        val forAiCommands: Boolean
    )

    data class ImportSummaryState(
        val addedCount: Int,
        val skippedDuplicates: List<String>,
        val similarWarnings: List<CommandsTransferCodec.ImportSimilarityWarning>
    )

    data class PlaygroundState(
        val selectedTrigger: String = "${ModelPreferences.DEFAULT_TRIGGER_PREFIX}fix",
        val inputText: String = DEFAULT_PLAYGROUND_SAMPLE,
        val resultText: String? = null,
        val errorMessage: String? = null,
        val noticeMessage: String? = null,
        val isRunning: Boolean = false,
        val hasResult: Boolean = false
    )

    private val repository = container.snippetRepository
    private val uiPrefs = runCatching {
        container.appContext.getSharedPreferences(OnboardingViewModel.UI_PREFS_NAME, Context.MODE_PRIVATE)
    }.getOrNull()

    // ── Active Trigger Symbol ──

    val triggerPrefix: StateFlow<String> = container.modelPreferences.triggerPrefixFlow

    // ── Usage Counts ──

    val commandUsageCounts: StateFlow<Map<String, Int>> = container.engineStateRepository.state
        .map { it.commandUsageCounts }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            container.engineStateRepository.state.value.commandUsageCounts
        )

    fun usageCountFor(trigger: String, counts: Map<String, Int>): Int {
        val norm = trigger.trim().lowercase()
        if (norm.isEmpty()) return 0
        counts[norm]?.let { if (it > 0) return it }
        val bare = norm.dropWhile { !it.isLetterOrDigit() }
        if (bare.isNotEmpty()) {
            counts["?$bare"]?.let { if (it > 0) return it }
            counts["${triggerPrefix.value.lowercase()}$bare"]?.let { if (it > 0) return it }
        }
        return 0
    }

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
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val filteredBuiltInCommands: StateFlow<List<BuiltInCommandInfo>> = combine(
        triggerPrefix,
        _searchQuery
    ) { prefix, query ->
        val commands = builtInCommandsFor(prefix)
        val q = query.trim()
        if (q.isEmpty()) {
            commands
        } else {
            commands.filter {
                it.trigger.contains(q, ignoreCase = true) ||
                    it.description.contains(q, ignoreCase = true)
            }
        }
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        builtInCommandsFor(container.modelPreferences.getTriggerPrefix())
    )

    // Includes ?fix and all other AI commands in Room DB; searches trigger, name, and prompt body
    val filteredAiCommands: StateFlow<List<SnippetEntity>> = combine(
        allItems,
        _searchQuery,
        triggerPrefix
    ) { items, query, prefix ->
        val q = query.trim()
        items.filter { item ->
            if (!item.isAi) return@filter false
            if (q.isEmpty()) return@filter true
            val displayName = displayNameForCommand(item, prefix)
            item.trigger.contains(q, ignoreCase = true) ||
                item.label.contains(q, ignoreCase = true) ||
                displayName.contains(q, ignoreCase = true) ||
                item.body.contains(q, ignoreCase = true)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val migrationCollisions: StateFlow<List<DatabaseSeeder.TriggerRenameCollision>> =
        DatabaseSeeder.pendingCollisions

    fun dismissMigrationCollisions() {
        DatabaseSeeder.dismissCollisions()
    }

    val allAiCommandsForPlayground: StateFlow<List<SnippetEntity>> = combine(
        allItems,
        triggerPrefix
    ) { items, prefix ->
        val fixTrigger = "${prefix}fix"
        val aiFromDb = items.filter { it.isAi }
        if (aiFromDb.any { it.trigger.equals(fixTrigger, ignoreCase = true) }) {
            aiFromDb
        } else {
            listOf(
                SnippetEntity(
                    id = -1L,
                    trigger = fixTrigger,
                    body = AiCommand.FIX.instruction,
                    label = "Fix",
                    isAi = true
                )
            ) + aiFromDb
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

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

    // Snippets example card disappears forever after first real snippet
    private val _hasEverCreatedSnippet = MutableStateFlow(
        runCatching { uiPrefs?.getBoolean(KEY_HAS_CREATED_SNIPPET, false) }.getOrNull() ?: false
    )
    val hasEverCreatedSnippet: StateFlow<Boolean> = _hasEverCreatedSnippet.asStateFlow()

    // ── Speed Mode (synced with ModelPreferences) ──

    val speedMode: StateFlow<SpeedMode> = container.modelPreferences.speedModeFlow

    fun setSpeedMode(mode: SpeedMode) {
        container.modelPreferences.setSpeedMode(mode)
        container.engineStateRepository.refresh()
    }

    // ── Delete Undo Bar (Screen 27 & Snippets) ──

    private val _pendingUndo = MutableStateFlow<DeletedItemUndo?>(null)
    val pendingUndo: StateFlow<DeletedItemUndo?> = _pendingUndo.asStateFlow()
    private var undoTimerJob: Job? = null

    /**
     * Restore the deleted command/snippet to its EXACT original list position by re-inserting
     * with its original [SnippetEntity.id] and [SnippetEntity.createdAt] intact (Item 7).
     */
    fun undoLastDelete() {
        val pending = _pendingUndo.value ?: return
        undoTimerJob?.cancel()
        _pendingUndo.value = null
        viewModelScope.launch {
            runCatching {
                repository.insert(pending.entity)
                TextReplaceService.instance?.refreshCommands()
            }
        }
    }

    fun dismissUndo() {
        undoTimerJob?.cancel()
        _pendingUndo.value = null
    }

    // ── Custom Command Form (Inline expand + Edit dialog) ──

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
        val activePrefix = container.modelPreferences.getTriggerPrefix()
        _commandForm.value = CommandFormState(
            trigger = command.trigger,
            name = displayNameForCommand(command, activePrefix),
            body = command.body,
            editingId = command.id,
            editingOriginalTrigger = command.trigger,
            isAddExpanded = false,
            isEditDialogOpen = true
        )
    }

    fun dismissEditCommand() {
        _commandForm.value = CommandFormState()
    }

    private fun normalizeTriggerWithActivePrefix(rawInput: String, activePrefix: String): String {
        val rawTrigger = rawInput.trim()
        return if (rawTrigger.isNotEmpty() &&
            !rawTrigger.startsWith(activePrefix) &&
            rawTrigger.first().isLetterOrDigit()
        ) {
            "$activePrefix$rawTrigger"
        } else {
            rawTrigger
        }
    }

    private fun evaluateTriggerFlags(
        rawInput: String,
        activePrefix: String,
        roomItems: List<SnippetEntity>,
        editingId: Long?,
        editingOriginalTrigger: String?
    ): Pair<String?, String?> {
        val candidate = normalizeTriggerWithActivePrefix(rawInput, activePrefix)
        if (candidate.isEmpty()) return null to null
        val existingTriggers = TriggerSimilarityChecker.collectExistingTriggers(
            activePrefix = activePrefix,
            roomItems = roomItems,
            excludeId = editingId,
            excludeOriginalTrigger = editingOriginalTrigger,
            includeBuiltInPresets = false
        )
        return when (val check = TriggerSimilarityChecker.check(candidate, activePrefix, existingTriggers)) {
            is TriggerSimilarityChecker.CheckResult.ExactDuplicate -> check.message to null
            is TriggerSimilarityChecker.CheckResult.Similar -> null to check.message
            is TriggerSimilarityChecker.CheckResult.None -> null to null
        }
    }

    fun updateCommandTrigger(value: String) {
        val current = _commandForm.value
        val activePrefix = container.modelPreferences.getTriggerPrefix()
        val (dupError, warning) = evaluateTriggerFlags(
            rawInput = value,
            activePrefix = activePrefix,
            roomItems = allItems.value,
            editingId = current.editingId,
            editingOriginalTrigger = current.editingOriginalTrigger
        )
        _commandForm.value = current.copy(
            trigger = value,
            triggerError = dupError,
            triggerWarning = warning
        )
    }

    fun updateCommandName(value: String) {
        _commandForm.value = _commandForm.value.copy(name = value)
    }

    fun updateCommandBody(value: String) {
        _commandForm.value = _commandForm.value.copy(body = value, bodyError = null)
    }

    private fun stripAnyTriggerPrefix(raw: String, activePrefix: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith(activePrefix) -> trimmed.substring(activePrefix.length)
            else -> trimmed.dropWhile { !it.isLetterOrDigit() }
        }
    }

    fun saveCustomCommand() {
        val current = _commandForm.value
        val activePrefix = container.modelPreferences.getTriggerPrefix()
        val trigger = normalizeTriggerWithActivePrefix(current.trigger, activePrefix)
        val body = current.body.trim()

        val syntaxError = CommandsTransferCodec.validateTrigger(trigger, activePrefix)
        val bodyError = if (body.isEmpty()) "Describe what this command should do" else null
        if (syntaxError != null || bodyError != null) {
            _commandForm.value = current.copy(triggerError = syntaxError, bodyError = bodyError)
            return
        }

        _commandForm.value = current.copy(isSaving = true)
        viewModelScope.launch {
            try {
                val allExisting = withContext(Dispatchers.IO) { repository.getAllSnippets() }
                val (dupError, _) = evaluateTriggerFlags(
                    rawInput = trigger,
                    activePrefix = activePrefix,
                    roomItems = allExisting,
                    editingId = current.editingId,
                    editingOriginalTrigger = current.editingOriginalTrigger
                )
                if (dupError != null) {
                    _commandForm.value = _commandForm.value.copy(
                        triggerError = dupError,
                        triggerWarning = null,
                        isSaving = false
                    )
                    return@launch
                }

                val fallbackLabel = stripAnyTriggerPrefix(trigger, activePrefix).replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase() else it.toString()
                }
                val finalLabel = current.name.trim().ifEmpty { fallbackLabel }

                if (current.isEditing && current.editingId != null) {
                    val existing = allExisting.find { it.id == current.editingId }
                    repository.update(
                        SnippetEntity(
                            id = current.editingId,
                            trigger = trigger,
                            body = body,
                            label = finalLabel,
                            isAi = true,
                            createdAt = existing?.createdAt ?: System.currentTimeMillis()
                        )
                    )
                    TextReplaceService.instance?.refreshCommands()
                    _commandForm.value = CommandFormState()
                    _toastMessage.value = "Updated $trigger"
                } else {
                    repository.insert(
                        SnippetEntity(
                            trigger = trigger,
                            body = body,
                            label = finalLabel,
                            isAi = true
                        )
                    )
                    TextReplaceService.instance?.refreshCommands()
                    _commandForm.value = CommandFormState()
                    _toastMessage.value = "Saved $trigger"
                }
            } catch (_: Exception) {
                _commandForm.value = _commandForm.value.copy(isSaving = false)
                _toastMessage.value = "Could not save command"
            }
        }
    }

    fun deleteCommand(command: SnippetEntity) {
        val activePrefix = container.modelPreferences.getTriggerPrefix()
        val displayName = if (command.isAi) {
            displayNameForCommand(command, activePrefix)
        } else {
            command.trigger
        }
        viewModelScope.launch {
            try {
                repository.delete(command)
                TextReplaceService.instance?.refreshCommands()
                undoTimerJob?.cancel()
                _pendingUndo.value = DeletedItemUndo(
                    entity = command,
                    message = "$displayName deleted",
                    forAiCommands = command.isAi
                )
                undoTimerJob = viewModelScope.launch {
                    delay(UNDO_WINDOW_MS)
                    _pendingUndo.value = null
                }
            } catch (_: Exception) {
                _toastMessage.value = "Could not delete command"
            }
        }
    }

    // ── Static Snippet Form (Add / Edit Snippet contextual screen 14) ──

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
                    editingId = found.id,
                    editingOriginalTrigger = found.trigger
                )
            } else {
                prepareCreateSnippet()
            }
        }
    }

    fun updateSnippetTrigger(value: String) {
        val current = _snippetForm.value
        val activePrefix = container.modelPreferences.getTriggerPrefix()
        val (dupError, warning) = evaluateTriggerFlags(
            rawInput = value,
            activePrefix = activePrefix,
            roomItems = allItems.value,
            editingId = current.editingId,
            editingOriginalTrigger = current.editingOriginalTrigger
        )
        _snippetForm.value = current.copy(
            trigger = value,
            triggerError = dupError,
            triggerWarning = warning
        )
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
        val activePrefix = container.modelPreferences.getTriggerPrefix()
        val trigger = normalizeTriggerWithActivePrefix(current.trigger, activePrefix)
        val body = current.body.trim()

        val syntaxError = CommandsTransferCodec.validateTrigger(trigger, activePrefix)
        val bodyError = if (body.isEmpty()) "Enter the text it should expand to" else null
        if (syntaxError != null || bodyError != null) {
            _snippetForm.value = current.copy(triggerError = syntaxError, bodyError = bodyError)
            return
        }

        _snippetForm.value = current.copy(isSaving = true)
        viewModelScope.launch {
            try {
                val allExisting = withContext(Dispatchers.IO) { repository.getAllSnippets() }
                val (dupError, _) = evaluateTriggerFlags(
                    rawInput = trigger,
                    activePrefix = activePrefix,
                    roomItems = allExisting,
                    editingId = current.editingId,
                    editingOriginalTrigger = current.editingOriginalTrigger
                )
                if (dupError != null) {
                    _snippetForm.value = _snippetForm.value.copy(
                        triggerError = dupError,
                        triggerWarning = null,
                        isSaving = false
                    )
                    return@launch
                }

                markSnippetCreatedForever()

                if (current.isEditing && current.editingId != null) {
                    val existing = allExisting.find { it.id == current.editingId }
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

    private fun markSnippetCreatedForever() {
        if (!_hasEverCreatedSnippet.value) {
            _hasEverCreatedSnippet.value = true
            runCatching { uiPrefs?.edit()?.putBoolean(KEY_HAS_CREATED_SNIPPET, true)?.apply() }
        }
    }

    // ── Export / Import Commands JSON (Rephraz-commands.json — NEVER keys) ──

    private val _importError = MutableStateFlow<String?>(null)
    val importError: StateFlow<String?> = _importError.asStateFlow()

    private val _importSummary = MutableStateFlow<ImportSummaryState?>(null)
    val importSummary: StateFlow<ImportSummaryState?> = _importSummary.asStateFlow()

    fun dismissImportError() {
        _importError.value = null
    }

    fun dismissImportSummary() {
        _importSummary.value = null
    }

    suspend fun buildExportJson(): String = withContext(Dispatchers.IO) {
        val all = repository.getAllSnippets()
        CommandsTransferCodec.exportToJson(all)
    }

    fun importCommandsJson(rawJson: String) {
        val activePrefix = container.modelPreferences.getTriggerPrefix()
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val existing = repository.getAllSnippets()
                CommandsTransferCodec.applyImport(
                    rawJson = rawJson,
                    existingCommands = existing,
                    onInsert = { repository.insert(it) },
                    onUpdate = { repository.update(it) },
                    activePrefix = activePrefix
                )
            }
            when (outcome) {
                is CommandsTransferCodec.ImportOutcome.Success -> {
                    _importError.value = null
                    TextReplaceService.instance?.refreshCommands()
                    if (outcome.skippedDuplicates.isNotEmpty() || outcome.similarWarnings.isNotEmpty()) {
                        _importSummary.value = ImportSummaryState(
                            addedCount = outcome.addedCount,
                            skippedDuplicates = outcome.skippedDuplicates,
                            similarWarnings = outcome.similarWarnings
                        )
                    } else {
                        _importSummary.value = null
                        _toastMessage.value = if (outcome.addedCount == 0) {
                            "No commands found in file"
                        } else {
                            "Imported ${outcome.addedCount} command(s)"
                        }
                    }
                }
                is CommandsTransferCodec.ImportOutcome.Invalid -> {
                    _importSummary.value = null
                    _importError.value = "This isn't a Rephraz commands file."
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
        val activePrefix = container.modelPreferences.getTriggerPrefix()
        viewModelScope.launch {
            try {
                val restored = withContext(Dispatchers.IO) {
                    DatabaseSeeder.restoreDefaultCommands(
                        context = container.appContext,
                        snippetDao = container.database.snippetDao(),
                        activePrefix = activePrefix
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

    private val _playgroundState = MutableStateFlow(
        PlaygroundState(selectedTrigger = "${container.modelPreferences.getTriggerPrefix()}fix")
    )
    val playgroundState: StateFlow<PlaygroundState> = _playgroundState.asStateFlow()

    init {
        viewModelScope.launch {
            allStaticSnippets.collect { staticList ->
                if (staticList.isNotEmpty()) {
                    markSnippetCreatedForever()
                }
            }
        }
        viewModelScope.launch {
            allItems.collect { items ->
                val activePrefix = container.modelPreferences.getTriggerPrefix()
                val cmdForm = _commandForm.value
                if (cmdForm.trigger.isNotBlank() && !cmdForm.isSaving) {
                    val (dupError, warning) = evaluateTriggerFlags(
                        rawInput = cmdForm.trigger,
                        activePrefix = activePrefix,
                        roomItems = items,
                        editingId = cmdForm.editingId,
                        editingOriginalTrigger = cmdForm.editingOriginalTrigger
                    )
                    if (dupError != cmdForm.triggerError || warning != cmdForm.triggerWarning) {
                        _commandForm.value = cmdForm.copy(
                            triggerError = dupError,
                            triggerWarning = warning
                        )
                    }
                }
                val snpForm = _snippetForm.value
                if (snpForm.trigger.isNotBlank() && !snpForm.isSaving) {
                    val (dupError, warning) = evaluateTriggerFlags(
                        rawInput = snpForm.trigger,
                        activePrefix = activePrefix,
                        roomItems = items,
                        editingId = snpForm.editingId,
                        editingOriginalTrigger = snpForm.editingOriginalTrigger
                    )
                    if (dupError != snpForm.triggerError || warning != snpForm.triggerWarning) {
                        _snippetForm.value = snpForm.copy(
                            triggerError = dupError,
                            triggerWarning = warning
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            var previousPrefix = container.modelPreferences.getTriggerPrefix()
            triggerPrefix.collect { newPrefix ->
                if (newPrefix != previousPrefix) {
                    val currentTrigger = _playgroundState.value.selectedTrigger
                    val bare = if (currentTrigger.startsWith(previousPrefix)) {
                        currentTrigger.substring(previousPrefix.length)
                    } else {
                        currentTrigger.dropWhile { !it.isLetterOrDigit() }
                    }
                    val updatedTrigger = if (bare.isNotEmpty()) "$newPrefix$bare" else "${newPrefix}fix"
                    _playgroundState.value = _playgroundState.value.copy(selectedTrigger = updatedTrigger)
                    previousPrefix = newPrefix
                }
            }
        }
    }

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

    fun runPlaygroundTest() {
        val current = _playgroundState.value
        if (current.isRunning) return
        val activePrefix = container.modelPreferences.getTriggerPrefix()
        val input = current.inputText.trim()
        val trigger = current.selectedTrigger.trim().ifEmpty { "${activePrefix}fix" }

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
                    repository.findMatchingTrigger(trigger, activePrefix)
                }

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

                val bareTrigger = stripAnyTriggerPrefix(trigger, activePrefix)
                val instruction = when {
                    matchedRow != null && matchedRow.isAi -> TriggerEngine.sanitizePrompt(matchedRow.body)
                    else -> AiCommand.fromTrigger(trigger)?.instruction
                        ?: AiCommand.fromTrigger("?$bareTrigger")?.instruction
                        ?: AiCommand.resolveDynamicTranslationCommand(bareTrigger, activePrefix)?.instruction
                        ?: CommandRegistry.DEFAULT_FALLBACK_INSTRUCTION
                }

                val canonicalTrigger = matchedRow?.trigger ?: trigger
                val aiResult = container.aiProviderClient.transform(
                    text = input,
                    instruction = instruction,
                    trigger = canonicalTrigger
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

    // ── Toast Feedback ──

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    fun clearToast() {
        _toastMessage.value = null
    }
}
