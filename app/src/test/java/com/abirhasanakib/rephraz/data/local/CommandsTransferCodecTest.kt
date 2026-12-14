// app/src/test/java/com/abirhasanakib/rephraz/data/local/CommandsTransferCodecTest.kt
package com.abirhasanakib.rephraz.data.local

import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandsTransferCodecTest {

    @Test
    fun exportAndImport_roundTripsCommandsAndSnippetsOnly_neverIncludesKeys() {
        val items = listOf(
            SnippetEntity(
                id = 10L,
                trigger = "?exec",
                body = "Rewrite as an executive summary.",
                label = "Executive",
                isAi = true,
                createdAt = 123456L
            ),
            SnippetEntity(
                id = 11L,
                trigger = "?sig",
                body = "Best regards,\nAkib",
                label = "Signature",
                isAi = false,
                createdAt = 123457L
            )
        )

        val json = CommandsTransferCodec.exportToJson(items)
        val rootObj = JSONObject(json)
        assertEquals("Rephraz", rootObj.getString("app"))
        assertEquals(CommandsTransferCodec.SCHEMA_VERSION, rootObj.getInt("version"))
        assertEquals(2, rootObj.getInt("version"))
        assertFalse("Export must never contain key fields", json.contains("apiKey", ignoreCase = true))
        assertFalse("Export must never contain gemini_keys", json.contains("gemini_keys", ignoreCase = true))
        assertFalse("Export must never leak DB id", json.contains("\"id\""))

        val parsed = CommandsTransferCodec.parseImportJson(json)
        assertTrue("Valid exported JSON must parse cleanly", parsed is CommandsTransferCodec.ParseResult.Valid)
        val decoded = (parsed as CommandsTransferCodec.ParseResult.Valid).commands
        assertEquals(2, decoded.size)
        assertEquals("?exec", decoded[0].trigger)
        assertEquals(null, decoded[0].alias)
        assertEquals("Rewrite as an executive summary.", decoded[0].body)
        assertEquals("Executive", decoded[0].label)
        assertTrue(decoded[0].isAi)
        assertEquals("?sig", decoded[1].trigger)
        assertEquals(null, decoded[1].alias)
        assertEquals("Best regards,\nAkib", decoded[1].body)
        assertEquals("Signature", decoded[1].label)
        assertFalse(decoded[1].isAi)
    }

    @Test
    fun parseImportJson_rejectsInvalidFilesWithExactErrorMessage() {
        val invalidPayloads = listOf(
            "",
            "not json at all",
            "[]",
            """[{"trigger":"?fix","prompt":"x","type":"AI"}]""",
            """{"app":"OtherApp","version":1,"commands":[]}""",
            """{"app":"Rephraz","version":3,"commands":[]}""",
            """{"app":"Rephraz","version":"1","commands":[]}""",
            """{"app":"Rephraz","version":1}""",
            """{"app":"Rephraz","version":1,"commands":[],"apiKey":"AIzaSecret123456"}""",
            """{"app":"Rephraz","version":1,"commands":[{"trigger":"fix","body":"no prefix","isAi":true}]}""",
            """{"app":"Rephraz","version":1,"commands":[{"trigger":"?bad trigger","body":"spaces","isAi":true}]}""",
            """{"app":"Rephraz","version":1,"commands":[{"trigger":"?ok","body":"","isAi":true}]}""",
            """{"app":"Rephraz","version":1,"commands":[{"trigger":"?ok","body":"valid"}]}""",
            """{"app":"Rephraz","version":1,"commands":[{"trigger":"?ok","body":"valid","isAi":"true"}]}""",
            """{"app":"Rephraz","version":1,"commands":[{"trigger":"?ok","body":"valid","isAi":true,"apiKey":"secret"}]}"""
        )

        for (payload in invalidPayloads) {
            val result = CommandsTransferCodec.parseImportJson(payload)
            assertTrue("Expected Invalid for payload: $payload", result is CommandsTransferCodec.ParseResult.Invalid)
            assertEquals(
                CommandsTransferCodec.INVALID_FILE_ERROR,
                (result as CommandsTransferCodec.ParseResult.Invalid).errorMessage
            )
            assertEquals("This is not a valid Rephraz commands file.", result.errorMessage)
        }
    }

    @Test
    fun applyImport_skipsExactDuplicatesAndListsThem_importsNewWithoutDeletingExistingCustomCommands() = runTest {
        val existing = mutableListOf(
            SnippetEntity(id = 1L, trigger = "?fix", body = "Old fix", label = "Fix", isAi = true),
            SnippetEntity(id = 2L, trigger = "?mycustom", body = "Keep me untouched", label = "Custom", isAi = true)
        )
        val inserted = mutableListOf<SnippetEntity>()
        val updated = mutableListOf<SnippetEntity>()

        val incomingJson = CommandsTransferCodec.exportToJson(
            listOf(
                SnippetEntity(trigger = "?fix", body = "Updated fix", label = "Fix Updated", isAi = true),
                SnippetEntity(trigger = "?fixup", body = "Polish lightly", label = "Fixup", isAi = true),
                SnippetEntity(trigger = "?addr", body = "123 Main St", label = "Address", isAi = false)
            )
        )

        val outcome = CommandsTransferCodec.applyImport(
            rawJson = incomingJson,
            existingCommands = existing,
            onInsert = { inserted.add(it) },
            onUpdate = { updated.add(it) }
        )

        assertTrue(outcome is CommandsTransferCodec.ImportOutcome.Success)
        val success = outcome as CommandsTransferCodec.ImportOutcome.Success
        assertEquals(2, success.addedCount)
        assertEquals(0, success.updatedCount)
        assertEquals(listOf("?fix"), success.skippedDuplicates)
        assertEquals(1, success.similarWarnings.size)
        assertEquals("?fixup", success.similarWarnings.first().importedTrigger)
        assertEquals("?fix", success.similarWarnings.first().similarToTrigger)
        assertEquals(2, inserted.size)
        assertEquals(listOf("?fixup", "?addr"), inserted.map { it.trigger })
        assertFalse(inserted[1].isAi)
        assertTrue("Exact duplicates must be skipped, never silently overwritten", updated.isEmpty())
    }

    @Test
    fun constants_matchContract() {
        assertEquals("Rephraz-commands.json", CommandsTransferCodec.EXPORT_FILENAME)
        assertEquals("Export or import your own commands as a JSON file.", CommandsTransferCodec.HELPER_TEXT)
        assertEquals("This is not a valid Rephraz commands file.", CommandsTransferCodec.INVALID_FILE_ERROR)
    }

    @Test
    fun parseAndApplyImport_acceptsLegacyFixPopExportFiles() = runTest {
        val legacyJson = """
            {
              "app": "FixPop",
              "version": 1,
              "commands": [
                {"trigger": "?legacycmd", "body": "Rewrite concisely.", "label": "Legacy", "isAi": true},
                {"trigger": "?legacysig", "body": "Best regards", "label": "Signature", "isAi": false}
              ]
            }
        """.trimIndent()

        val parsed = CommandsTransferCodec.parseImportJson(legacyJson)
        assertTrue("Legacy FixPop export JSON must remain importable", parsed is CommandsTransferCodec.ParseResult.Valid)
        val decoded = (parsed as CommandsTransferCodec.ParseResult.Valid).commands
        assertEquals(2, decoded.size)
        assertEquals("?legacycmd", decoded[0].trigger)
        assertEquals("?legacysig", decoded[1].trigger)
        assertTrue(decoded[0].isAi)
        assertFalse(decoded[1].isAi)

        val inserted = mutableListOf<SnippetEntity>()
        val outcome = CommandsTransferCodec.applyImport(
            rawJson = legacyJson,
            existingCommands = emptyList(),
            onInsert = { inserted.add(it) }
        )
        assertTrue(outcome is CommandsTransferCodec.ImportOutcome.Success)
        assertEquals(2, (outcome as CommandsTransferCodec.ImportOutcome.Success).addedCount)
        assertEquals(listOf("?legacycmd", "?legacysig"), inserted.map { it.trigger })
    }

    @Test
    fun item10_validateAndImportRespectActiveTriggerPrefix() = runTest {
        assertEquals(null, CommandsTransferCodec.validateTrigger("!exec", activePrefix = "!"))
        assertEquals(null, CommandsTransferCodec.validateTrigger("::exec", activePrefix = "::"))
        assertTrue(CommandsTransferCodec.validateTrigger("?exec", activePrefix = "!") != null)
        assertTrue(CommandsTransferCodec.validateTrigger("exec", activePrefix = "!") != null)

        // Importing a ?-prefixed export file while active prefix is "!" adapts triggers cleanly
        val exported = CommandsTransferCodec.exportToJson(
            listOf(
                SnippetEntity(trigger = "?fix", body = "Fix grammar", label = "Fix", isAi = true),
                SnippetEntity(trigger = "?sig", body = "Regards", label = "Sig", isAi = false)
            )
        )
        val parsed = CommandsTransferCodec.parseImportJson(exported, activePrefix = "!")
        assertTrue(parsed is CommandsTransferCodec.ParseResult.Valid)
        val decoded = (parsed as CommandsTransferCodec.ParseResult.Valid).commands
        assertEquals(listOf("!fix", "!sig"), decoded.map { it.trigger })
    }
}
