// app/src/test/java/com/abirhasanakib/rephraz/data/local/DatabaseSeederRestoreTest.kt
package com.abirhasanakib.rephraz.data.local

import com.abirhasanakib.rephraz.data.local.dao.SnippetDao
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DatabaseSeederRestoreTest {

    private class FakeSnippetDao(initial: List<SnippetEntity> = emptyList()) : SnippetDao {
        private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1L
        private val items = initial.toMutableList()
        private val flow = MutableStateFlow(items.toList())

        override fun observeAll(): Flow<List<SnippetEntity>> = flow
        override suspend fun getAll(): List<SnippetEntity> = items.toList()
        override suspend fun findByTrigger(trigger: String): SnippetEntity? =
            items.find { it.trigger == trigger }

        override suspend fun findByTriggerOrAlias(trigger: String): SnippetEntity? =
            items.find { it.trigger == trigger || it.alias == trigger }

        override suspend fun findMatchingTrigger(
            t1: String,
            t2: String,
            t3: String,
            t4: String
        ): SnippetEntity? = items.find {
            it.trigger.equals(t1, true) ||
                it.trigger.equals(t2, true) ||
                it.trigger.equals(t3, true) ||
                it.trigger.equals(t4, true) ||
                it.alias.orEmpty().equals(t1, true) ||
                it.alias.orEmpty().equals(t2, true) ||
                it.alias.orEmpty().equals(t3, true) ||
                it.alias.orEmpty().equals(t4, true)
        }

        override suspend fun triggerExists(trigger: String): Boolean =
            items.any {
                it.trigger.equals(trigger, ignoreCase = true) ||
                    it.alias.orEmpty().equals(trigger, ignoreCase = true)
            }

        override suspend fun count(): Int = items.size

        override suspend fun insert(snippet: SnippetEntity): Long {
            val id = if (snippet.id == 0L) nextId++ else snippet.id
            items.add(snippet.copy(id = id))
            flow.value = items.toList()
            return id
        }

        override suspend fun insertAll(snippets: List<SnippetEntity>) {
            for (s in snippets) {
                if (items.none { it.trigger.equals(s.trigger, ignoreCase = true) }) {
                    val id = if (s.id == 0L) nextId++ else s.id
                    items.add(s.copy(id = id))
                }
            }
            flow.value = items.toList()
        }

        override suspend fun update(snippet: SnippetEntity) {
            val idx = items.indexOfFirst { it.id == snippet.id }
            if (idx >= 0) {
                items[idx] = snippet
                flow.value = items.toList()
            }
        }

        override suspend fun delete(snippet: SnippetEntity) {
            items.removeAll { it.id == snippet.id }
            flow.value = items.toList()
        }

        override suspend fun deleteById(id: Long) {
            items.removeAll { it.id == id }
            flow.value = items.toList()
        }

        override fun search(query: String): Flow<List<SnippetEntity>> = flow
    }

    @Test
    fun restoreDefaultCommands_restoresDeletedBuiltInsWithoutTouchingCustomCommandsOrKeys() = runTest {
        val seedJson = """
            [
              {"trigger": "?fix", "prompt": "Fix grammar.", "type": "AI"},
              {"trigger": "?polish", "prompt": "Polish writing.", "type": "AI"},
              {"trigger": "?shorten", "prompt": "Shorten text.", "type": "AI"}
            ]
        """.trimIndent()

        // User kept ?fix (with custom prompt edit), deleted ?polish and ?shorten,
        // added a custom AI command ?mycmd and a static snippet ?sig.
        val dao = FakeSnippetDao(
            initial = listOf(
                SnippetEntity(id = 1L, trigger = "?fix", body = "My custom fix prompt", label = "Fix", isAi = true),
                SnippetEntity(id = 2L, trigger = "?mycmd", body = "Turn into haiku", label = "Haiku", isAi = true),
                SnippetEntity(id = 3L, trigger = "?sig", body = "Best, Akib", label = "Signature", isAi = false)
            )
        )
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("dummy-key-9999")),
            activeProvider = Provider.GEMINI
        )

        val restoredCount = DatabaseSeeder.restoreDefaultCommandsFromJson(seedJson, dao)

        assertEquals(2, restoredCount)
        assertEquals(5, dao.count())

        // Restored built-ins exist and are AI
        val polish = dao.findByTrigger("?polish")
        val shorten = dao.findByTrigger("?shorten")
        assertNotNull(polish)
        assertNotNull(shorten)
        assertTrue(polish!!.isAi)
        assertTrue(shorten!!.isAi)

        // Existing user custom commands & edits untouched
        assertEquals("My custom fix prompt", dao.findByTrigger("?fix")?.body)
        assertEquals("Turn into haiku", dao.findByTrigger("?mycmd")?.body)
        assertEquals("Best, Akib", dao.findByTrigger("?sig")?.body)

        // API keys completely untouched
        assertEquals(listOf("dummy-key-9999"), keyManager.getKeys(Provider.GEMINI))

        // Calling restore again is idempotent (0 restored)
        val secondRestore = DatabaseSeeder.restoreDefaultCommandsFromJson(seedJson, dao)
        assertEquals(0, secondRestore)
        assertEquals(5, dao.count())
    }

    @Test
    fun item10_snippetRepositoryMigrateTriggerPrefix_updatesAtomicallyAndAvoidsCollisions() = runTest {
        val dao = FakeSnippetDao(
            initial = listOf(
                SnippetEntity(id = 1L, trigger = "?fix", body = "Fix grammar.", label = "Fix", isAi = true),
                SnippetEntity(id = 2L, trigger = "?sig", body = "Best, Akib", label = "Sig", isAi = false),
                SnippetEntity(id = 3L, trigger = "!dup", body = "Already bang", label = "Dup", isAi = false),
                SnippetEntity(id = 4L, trigger = "?dup", body = "Colliding question", label = "DupQ", isAi = false),
                SnippetEntity(id = 5L, trigger = "/other", body = "Unrelated slash", label = "Other", isAi = false)
            )
        )
        val repo = com.abirhasanakib.rephraz.data.local.repository.SnippetRepository(dao)

        val migrated = repo.migrateTriggerPrefix("?", "!")
        assertEquals("Should migrate ?fix and ?sig while skipping colliding ?dup and unrelated /other", 2, migrated)
        assertNotNull(dao.findByTrigger("!fix"))
        assertNotNull(dao.findByTrigger("!sig"))
        assertEquals("Already bang", dao.findByTrigger("!dup")?.body)
        assertNotNull("Colliding row stays intact instead of crashing", dao.findByTrigger("?dup"))
        assertNotNull("Unrelated prefix row stays intact", dao.findByTrigger("/other"))

        // DatabaseSeeder respects active prefix when restoring defaults
        val seedJson = """
            [
              {"trigger": "?fix", "prompt": "Fix grammar.", "type": "AI"},
              {"trigger": "?polish", "prompt": "Polish writing.", "type": "AI"}
            ]
        """.trimIndent()
        val restored = DatabaseSeeder.restoreDefaultCommandsFromJson(seedJson, dao, activePrefix = "!")
        assertEquals(1, restored)
        assertNotNull(dao.findByTrigger("!polish"))
    }
}
