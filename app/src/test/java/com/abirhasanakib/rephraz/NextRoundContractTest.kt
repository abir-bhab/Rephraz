// app/src/test/java/com/abirhasanakib/rephraz/NextRoundContractTest.kt
package com.abirhasanakib.rephraz

import android.provider.Settings
import com.abirhasanakib.rephraz.data.local.DatabaseSeeder
import com.abirhasanakib.rephraz.data.local.dao.SnippetDao
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.data.network.AiCommand
import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.data.network.TextTransformClient
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.engine.CommandModelOverride
import com.abirhasanakib.rephraz.engine.EngineStateRepository
import com.abirhasanakib.rephraz.engine.KeyStatus
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.engine.RestrictedSettingsResolution
import com.abirhasanakib.rephraz.engine.SettingsIntents
import com.abirhasanakib.rephraz.engine.SetupManager
import com.abirhasanakib.rephraz.engine.SetupStepId
import com.abirhasanakib.rephraz.service.CommandRegistry
import com.abirhasanakib.rephraz.service.ReplacementCoordinator
import com.abirhasanakib.rephraz.service.TextFieldPort
import com.abirhasanakib.rephraz.ui.ProcessTextActivity
import com.abirhasanakib.rephraz.ui.screen.CommandsScreenStyles
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.DashboardViewModel
import com.abirhasanakib.rephraz.ui.viewmodel.HomeProblemKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class NextRoundContractTest {

    private class MemoryDao(initial: List<SnippetEntity> = emptyList()) : SnippetDao {
        private val items = initial.toMutableList()
        private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1L
        private val flow = MutableStateFlow(items.toList())

        private fun emit() {
            flow.value = items.sortedWith(compareByDescending<SnippetEntity> { it.createdAt }.thenBy { it.id })
        }

        override fun observeAll(): Flow<List<SnippetEntity>> = flow
        override suspend fun getAll(): List<SnippetEntity> = items.toList()
        override suspend fun findByTrigger(trigger: String): SnippetEntity? =
            items.find { it.trigger.equals(trigger, ignoreCase = true) }
        override suspend fun findMatchingTrigger(t1: String, t2: String, t3: String, t4: String): SnippetEntity? {
            val targets = setOf(t1.lowercase(), t2.lowercase(), t3.lowercase(), t4.lowercase())
            return items.find { it.trigger.lowercase() in targets }
        }
        override suspend fun triggerExists(trigger: String): Boolean = findByTrigger(trigger) != null
        override suspend fun insert(snippet: SnippetEntity): Long {
            val assigned = if (snippet.id == 0L) snippet.copy(id = nextId++) else snippet
            items.removeAll { it.id == assigned.id }
            items.add(assigned)
            emit()
            return assigned.id
        }
        override suspend fun insertAll(snippets: List<SnippetEntity>) {
            snippets.forEach { insert(it) }
        }
        override suspend fun update(snippet: SnippetEntity) {
            val idx = items.indexOfFirst { it.id == snippet.id }
            if (idx >= 0) items[idx] = snippet
            emit()
        }
        override suspend fun delete(snippet: SnippetEntity) {
            items.removeAll { it.id == snippet.id }
            emit()
        }
        override suspend fun deleteById(id: Long) {
            items.removeAll { it.id == id }
            emit()
        }
        override suspend fun count(): Int = items.size
        override fun search(query: String): Flow<List<SnippetEntity>> = flow
    }

    private class MemoryPrefs(initial: Map<String, Any?> = emptyMap()) : android.content.SharedPreferences {
        private val map = initial.toMutableMap()
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                map.putAll(pending)
                return true
            }
            override fun apply() { commit() }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private fun loadAssetsJson(): String = listOf(
        File("src/main/assets/Rephraz_commands.json"),
        File("app/src/main/assets/Rephraz_commands.json")
    ).first { it.exists() }.readText()

    @Test
    fun item1_and_14_restrictedSettingsNeverFalseGreenCheck_andThreeSetupStepsInExactOrder() {
        var enabledInSettings = false
        var serviceRunning = false
        var batteryUnrestricted = false

        val manager = SetupManager.createForTesting(
            sdkInt = 34,
            isSideloaded = true,
            isServiceRunningProvider = { serviceRunning },
            isAccessibilityEnabledProvider = { enabledInSettings },
            isBatteryUnrestrictedProvider = { batteryUnrestricted }
        )

        val initial = manager.currentState()
        assertEquals(
            listOf(
                SetupStepId.ALLOW_RESTRICTED_SETTINGS,
                SetupStepId.ENABLE_ACCESSIBILITY,
                SetupStepId.BATTERY_UNRESTRICTED
            ),
            initial.steps.map { it.id }
        )
        assertFalse(initial.steps[0].isCompleted)
        assertFalse(initial.steps[1].isCompleted)
        assertFalse(initial.steps[2].isCompleted)

        // Merely tapping Open App Settings MUST NOT mark Restricted Settings completed
        val afterOpen = manager.markRestrictedSettingsOpened()
        assertEquals(RestrictedSettingsResolution.OPENED_SETTINGS, afterOpen.restrictedSettingsResolution)
        assertFalse("Uncertain restricted settings must stay pending", afterOpen.steps[0].isCompleted)

        // Proven allowed when Accessibility is enabled in Settings
        enabledInSettings = true
        val afterEnabled = manager.refresh()
        assertTrue("Proven allowed when Accessibility is enabled", afterEnabled.steps[0].isCompleted)
        assertFalse("Accessibility running still false until connected", afterEnabled.steps[1].isCompleted)

        // Connected + Battery unrestricted
        serviceRunning = true
        batteryUnrestricted = true
        val allDone = manager.refresh()
        assertTrue(allDone.steps.all { it.isCompleted })
        assertTrue(allDone.isBatteryUnrestricted)
    }

    @Test
    fun item11_batteryFixIntentChain_usesStandardPerPackageIntentsAndNeverGenericAppList() {
        val pkg = "com.abirhasanakib.rephraz"
        val specs = SettingsIntents.batteryOptimizationIntentSpecs(pkg)
        assertEquals(2, specs.size)
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, specs[0].action)
        assertEquals("package:$pkg", specs[0].dataUri)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, specs[1].action)
        assertEquals("package:$pkg", specs[1].dataUri)
        assertTrue(
            "Generic battery app list must NEVER be used",
            specs.none { it.action == Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS }
        )
    }

    @Test
    fun item12_commandsScreenTypographyHierarchy_isCalmAndStrictlyOrdered() {
        assertTrue(RephrazTextStyles.HeadlineLg.fontSize.value > CommandsScreenStyles.SectionHeading.fontSize.value)
        assertTrue(CommandsScreenStyles.SectionHeading.fontSize.value > CommandsScreenStyles.CommandName.fontSize.value)
        assertTrue(CommandsScreenStyles.CommandName.fontSize.value > CommandsScreenStyles.TriggerChipMono.fontSize.value)
        assertTrue(CommandsScreenStyles.TriggerChipMono.fontSize.value >= CommandsScreenStyles.BuiltInDescription.fontSize.value)
        assertTrue(CommandsScreenStyles.BuiltInDescription.fontSize.value > CommandsScreenStyles.UsedCount.fontSize.value)
    }

    @Test
    fun commandA_rephrazMigrationInPlace_preservesPositionUsagePin_andBlocksRewrite() = runTest {
        val rawJson = loadAssetsJson()
        val existingRows = listOf(
            SnippetEntity(id = 1L, trigger = "?fix", body = "Fix prompt", label = "Fix", isAi = true, createdAt = 1000L),
            SnippetEntity(id = 2L, trigger = "?improve", body = "Improve prompt", label = "Improve Writing", isAi = true, createdAt = 999L),
            SnippetEntity(id = 3L, trigger = "?grammar", body = "Grammar prompt", label = "Fix Grammar", isAi = true, createdAt = 998L),
            SnippetEntity(
                id = 4L,
                trigger = "?rewrite",
                body = "Rewrite the text for better readability, keeping the same meaning, tone, and key details.",
                label = "Rewrite",
                isAi = true,
                createdAt = 997L
            ),
            SnippetEntity(id = 5L, trigger = "?reply", body = "Reply prompt", label = "Reply", isAi = true, createdAt = 996L),
            SnippetEntity(id = 99L, trigger = "?custom", body = "My custom command", label = "Custom", isAi = true, createdAt = 500L),
            SnippetEntity(id = 100L, trigger = "?sig", body = "Best, Abir", label = "Personal", isAi = false, createdAt = 400L)
        )
        val dao = MemoryDao(existingRows)
        val prefs = MemoryPrefs(mapOf(DatabaseSeeder.KEY_SEED_VERSION to 4))

        val modelPrefs = ModelPreferences.createForTesting()
        modelPrefs.setCommandOverride("?rewrite", CommandModelOverride(explicitModelId = "gemini-2.5-flash"))
        val engineRepo = EngineStateRepository.createForTesting(
            keyManager = KeyManager.createForTesting(),
            modelPreferences = modelPrefs
        )
        engineRepo.recordSuccessfulReplacement("?rewrite", "com.whatsapp", "hi", "hello")
        engineRepo.recordSuccessfulReplacement("?rewrite", "com.whatsapp", "bye", "goodbye")

        val outcome = DatabaseSeeder.seedCommandsIfNeededFromJson(
            prefs = prefs,
            jsonString = rawJson,
            snippetDao = dao,
            onTriggerRenamesApplied = { renames ->
                engineRepo.rekeyCommandTriggers(renames)
                modelPrefs.rekeyCommandOverrides(renames)
            }
        )

        assertEquals(mapOf("?rewrite" to "?rephraz"), outcome.renamedTriggers)
        assertNull("Old ?rewrite row must be migrated away", dao.findByTrigger("?rewrite"))

        val rephrazRow = dao.findByTrigger("?rephraz")
        assertNotNull("?rephraz must exist in place", rephrazRow)
        assertEquals("Row id preserved", 4L, rephrazRow!!.id)
        assertEquals("Row position (createdAt) preserved", 997L, rephrazRow.createdAt)
        assertEquals("Rephrase", rephrazRow.label)
        assertTrue("Faithfulness prompt applied", rephrazRow.body.contains("different words", ignoreCase = true))
        assertTrue("Faithfulness prompt freezes names/numbers/facts", rephrazRow.body.contains("names, numbers, and facts", ignoreCase = true))

        // Usage count and model pin preserved under ?rephraz; History untouched
        assertEquals(2, engineRepo.snapshot().commandUsageCounts["?rephraz"])
        assertNull(engineRepo.snapshot().commandUsageCounts["?rewrite"])
        assertEquals("gemini-2.5-flash", modelPrefs.resolvePlan(KeyManager.Provider.GEMINI, "?rephraz").primaryModelId)
        assertNull(modelPrefs.getCommandOverride("?rewrite"))

        // Other built-in names updated without touching prompts
        assertEquals("Improve", dao.findByTrigger("?improve")?.label)
        assertEquals("Improve prompt", dao.findByTrigger("?improve")?.body)
        assertEquals("Grammar", dao.findByTrigger("?grammar")?.label)
        assertEquals("Grammar prompt", dao.findByTrigger("?grammar")?.body)

        // Custom command and snippet preserved untouched
        assertEquals("My custom command", dao.findByTrigger("?custom")?.body)
        assertEquals("Best, Abir", dao.findByTrigger("?sig")?.body)

        // Command B: ?email inserted on v4 -> v5 upgrade
        val emailRow = dao.findByTrigger("?email")
        assertNotNull("?email must be added on v4->v5 upgrade", emailRow)
        assertEquals("Email", emailRow!!.label)
        assertTrue(emailRow.body.contains("polite greeting", ignoreCase = true))
        assertTrue(emailRow.body.contains("Do not invent", ignoreCase = true))

        // Verify ?rephraz and ?email fire, and ?rewrite does NOT fire
        val registry = CommandRegistry.fromDatabaseSnippets(dao.getAll(), activePrefix = "?")
        assertNotNull(registry.matchBestCandidate(listOf("hello world ?rephraz ")))
        assertNotNull(registry.matchBestCandidate(listOf("meeting tomorrow 10am ?email ")))
        assertNull("?rewrite must NOT fire", registry.matchBestCandidate(listOf("hello world ?rewrite ")))
        assertNull("AiCommand must NOT resolve ?rewrite", AiCommand.fromTrigger("?rewrite"))
        assertNull("ProcessTextActivity must NOT resolve ?rewrite", ProcessTextActivity.resolveTrailingCommand("hello ?rewrite", registry))
        assertNotNull("ProcessTextActivity must resolve ?rephraz", ProcessTextActivity.resolveTrailingCommand("hello ?rephraz", registry))
        assertNotNull("ProcessTextActivity must resolve ?email", ProcessTextActivity.resolveTrailingCommand("notes ?email", registry))
    }

    @Test
    fun commandA_and_B_replacementCoordinatorExecutesRephrazAndEmail_andIgnoresRewrite() = runTest {
        val snippets = DatabaseSeeder.parseSeedCommandsJson(loadAssetsJson(), activePrefix = "?")
        val registry = CommandRegistry.fromDatabaseSnippets(snippets, activePrefix = "?")
        val seenTriggers = mutableListOf<String?>()
        val seenInstructions = mutableListOf<String>()

        val fakeClient = object : TextTransformClient {
            override suspend fun transform(text: String, instruction: String): AiResult = AiResult.Success("OK: $text")
            override suspend fun transform(text: String, instruction: String, trigger: String?): AiResult {
                seenTriggers.add(trigger)
                seenInstructions.add(instruction)
                return when (trigger) {
                    "?rephraz" -> AiResult.Success("Rephrased: $text")
                    "?email" -> AiResult.Success("Hi,\n\n$text\n\nBest regards,")
                    else -> AiResult.Success("Other: $text")
                }
            }
            override fun resetClient(reason: String) {}
        }

        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { fakeClient },
            mainDispatcher = dispatcher
        )
        coordinator.updateRegistry(registry)

        fun portFor(initial: String) = object : TextFieldPort {
            override val packageName = "com.example.mail"
            var text = initial
            override fun readCurrentTextIfSameTarget(): CharSequence = text
            override fun setTextAndMoveCursorToEnd(newText: String): Boolean { text = newText; return true }
            override fun replaceViaClipboardFallback(newText: String): Boolean { text = newText; return true }
            override fun copyToClipboard(label: String, text: String): Boolean = true
            override fun readFromClipboard(): String? = null
            override fun showToast(message: String, longDuration: Boolean) {}
        }

        // 1. ?rewrite MUST NOT fire
        val rewritePort = portFor("this should not trigger ?rewrite ")
        assertFalse(coordinator.onTextCandidates(listOf(rewritePort.text), rewritePort))
        advanceUntilIdle()
        assertEquals("this should not trigger ?rewrite ", rewritePort.text)

        // 2. ?rephraz fires
        val rephrazPort = portFor("The meeting starts at 3pm ?rephraz ")
        assertTrue(coordinator.onTextCandidates(listOf(rephrazPort.text), rephrazPort))
        advanceUntilIdle()
        assertEquals("Rephrased: The meeting starts at 3pm", rephrazPort.text)

        // 3. ?email fires
        val emailPort = portFor("ask boss for friday off, dental appointment ?email ")
        assertTrue(coordinator.onTextCandidates(listOf(emailPort.text), emailPort))
        advanceUntilIdle()
        assertTrue(emailPort.text.startsWith("Hi,"))
        assertEquals(listOf("?rephraz", "?email"), seenTriggers)
    }

    @Test
    fun item15_setupCardStaysUntilAllThreeStepsIncludingBatteryAreProven_andNeverShowsDuplicateBanner() {
        var enabledInSettings = false
        var serviceRunning = false
        var batteryUnrestricted = false

        val manager = SetupManager.createForTesting(
            sdkInt = 34,
            isSideloaded = true,
            isServiceRunningProvider = { serviceRunning },
            isAccessibilityEnabledProvider = { enabledInSettings },
            isBatteryUnrestrictedProvider = { batteryUnrestricted }
        )

        // Phase 0: Nothing complete -> all 3 steps in exact order, no false green check, setup card visible
        val phase0 = manager.currentState()
        assertEquals(
            listOf(
                SetupStepId.ALLOW_RESTRICTED_SETTINGS,
                SetupStepId.ENABLE_ACCESSIBILITY,
                SetupStepId.BATTERY_UNRESTRICTED
            ),
            phase0.steps.map { it.id }
        )
        assertTrue(phase0.steps.none { it.isCompleted })
        assertFalse(phase0.isSetupComplete)
        assertTrue(
            DashboardViewModel.computeIsSetupIncomplete(
                isServiceConnected = false,
                isBatteryOptimizationIgnored = false,
                setupEverCompleted = false,
                skippedOnboardingIncomplete = true,
                totalKeyCount = 0
            )
        )

        // Phase 1: Merely opening App Settings -> still no false green check
        val phase1 = manager.markRestrictedSettingsOpened()
        assertFalse(phase1.steps[0].isCompleted)
        assertFalse(phase1.isSetupComplete)

        // Phase 2: Steps 1 & 2 complete (restricted allowed + accessibility running), battery STILL pending
        enabledInSettings = true
        serviceRunning = true
        val phase2 = manager.refresh()
        assertTrue("Step 1 proven complete", phase2.steps[0].isCompleted)
        assertTrue("Step 2 proven complete", phase2.steps[1].isCompleted)
        assertFalse("Step 3 battery must still be pending (no false green check)", phase2.steps[2].isCompleted)
        assertFalse("SetupState.isSetupComplete must stay false until battery is proven", phase2.isSetupComplete)
        assertFalse(
            "All three steps must NOT be considered proven while battery is pending",
            DashboardViewModel.isAllThreeSetupStepsProven(
                isServiceConnected = true,
                isBatteryOptimizationIgnored = false
            )
        )
        assertTrue(
            "Home setup card MUST STAY visible after steps 1 & 2 while battery is pending",
            DashboardViewModel.computeIsSetupIncomplete(
                isServiceConnected = true,
                isBatteryOptimizationIgnored = false,
                setupEverCompleted = false,
                skippedOnboardingIncomplete = true,
                totalKeyCount = 0
            )
        )
        assertTrue(
            "Home setup card MUST STAY visible even if user added a key before finishing battery",
            DashboardViewModel.computeIsSetupIncomplete(
                isServiceConnected = true,
                isBatteryOptimizationIgnored = false,
                setupEverCompleted = false,
                skippedOnboardingIncomplete = true,
                totalKeyCount = 1
            )
        )
        // While setup card is showing, NO separate battery banner or problem banner may show
        assertTrue(
            "No separate battery banner while setup card is showing",
            DashboardViewModel.detectHomeProblems(
                isSetupIncomplete = true,
                isAccessibilityEnabled = true,
                isServiceConnected = true,
                isBatteryOptimizationIgnored = false,
                totalKeyCount = 0,
                keyStatus = KeyStatus.NONE
            ).isEmpty()
        )

        // Phase 3: Battery No restrictions proven -> all 3 steps complete, setup card GONE!
        batteryUnrestricted = true
        val phase3 = manager.refresh()
        assertTrue("All 3 steps proven complete", phase3.steps.all { it.isCompleted })
        assertTrue("SetupState.isSetupComplete becomes true once battery is proven", phase3.isSetupComplete)
        assertTrue(
            DashboardViewModel.isAllThreeSetupStepsProven(
                isServiceConnected = true,
                isBatteryOptimizationIgnored = true
            )
        )
        assertFalse(
            "Home setup card MUST DISAPPEAR once battery No restrictions is proven",
            DashboardViewModel.computeIsSetupIncomplete(
                isServiceConnected = true,
                isBatteryOptimizationIgnored = true,
                setupEverCompleted = false,
                skippedOnboardingIncomplete = true,
                totalKeyCount = 0
            )
        )

        // Phase 4: Once setup has ever completed, later battery restriction does NOT regress to setup card
        assertFalse(
            DashboardViewModel.computeIsSetupIncomplete(
                isServiceConnected = true,
                isBatteryOptimizationIgnored = false,
                setupEverCompleted = true,
                skippedOnboardingIncomplete = false,
                totalKeyCount = 1
            )
        )
    }

    @Test
    fun item16_troubleshootBannerOnlyOnDetectedRealProblemAfterSetup_neverOnHealthyOrNoKeyHome() {
        // 1. Healthy Home with working keys -> zero problems (no Troubleshoot text at all)
        assertTrue(
            "Healthy Home must report zero detected problems",
            DashboardViewModel.detectHomeProblems(
                isSetupIncomplete = false,
                isAccessibilityEnabled = true,
                isServiceConnected = true,
                isBatteryOptimizationIgnored = true,
                totalKeyCount = 2,
                keyStatus = KeyStatus.WORKING
            ).isEmpty()
        )

        // 2. Healthy Home with unverified key -> zero problems
        assertTrue(
            "Unverified saved key is not known invalid",
            DashboardViewModel.detectHomeProblems(
                isSetupIncomplete = false,
                isAccessibilityEnabled = true,
                isServiceConnected = true,
                isBatteryOptimizationIgnored = true,
                totalKeyCount = 1,
                keyStatus = KeyStatus.UNVERIFIED
            ).isEmpty()
        )

        // 3. No key added -> NOT a problem banner (amber Add Key line already covers this)
        assertTrue(
            "Missing API key must NOT trigger the Troubleshoot problem banner",
            DashboardViewModel.detectHomeProblems(
                isSetupIncomplete = false,
                isAccessibilityEnabled = true,
                isServiceConnected = true,
                isBatteryOptimizationIgnored = true,
                totalKeyCount = 0,
                keyStatus = KeyStatus.NONE
            ).isEmpty()
        )

        // 4. Real problem A: Accessibility turned off
        val a11yOff = DashboardViewModel.detectHomeProblems(
            isSetupIncomplete = false,
            isAccessibilityEnabled = false,
            isServiceConnected = false,
            isBatteryOptimizationIgnored = true,
            totalKeyCount = 1,
            keyStatus = KeyStatus.WORKING
        )
        assertEquals(listOf(HomeProblemKind.ACCESSIBILITY_OFF), a11yOff.map { it.kind })
        assertTrue(a11yOff.first().title.contains("Accessibility", ignoreCase = true))

        // 5. Real problem B: Service disconnected (enabled in settings, OS killed/stopped)
        val disconnected = DashboardViewModel.detectHomeProblems(
            isSetupIncomplete = false,
            isAccessibilityEnabled = true,
            isServiceConnected = false,
            isBatteryOptimizationIgnored = true,
            totalKeyCount = 1,
            keyStatus = KeyStatus.WORKING
        )
        assertEquals(listOf(HomeProblemKind.SERVICE_DISCONNECTED), disconnected.map { it.kind })
        assertTrue(disconnected.first().title.contains("disconnected", ignoreCase = true))

        // 6. Real problem C: Battery restricted again
        val batteryRestricted = DashboardViewModel.detectHomeProblems(
            isSetupIncomplete = false,
            isAccessibilityEnabled = true,
            isServiceConnected = true,
            isBatteryOptimizationIgnored = false,
            totalKeyCount = 1,
            keyStatus = KeyStatus.WORKING
        )
        assertEquals(listOf(HomeProblemKind.BATTERY_RESTRICTED), batteryRestricted.map { it.kind })
        assertTrue(batteryRestricted.first().title.contains("Battery", ignoreCase = true))

        // 7. Real problem D: Saved key known invalid
        val invalidKey = DashboardViewModel.detectHomeProblems(
            isSetupIncomplete = false,
            isAccessibilityEnabled = true,
            isServiceConnected = true,
            isBatteryOptimizationIgnored = true,
            totalKeyCount = 1,
            keyStatus = KeyStatus.INVALID
        )
        assertEquals(listOf(HomeProblemKind.INVALID_API_KEY), invalidKey.map { it.kind })
        assertTrue(invalidKey.first().title.contains("invalid", ignoreCase = true))
    }
}
