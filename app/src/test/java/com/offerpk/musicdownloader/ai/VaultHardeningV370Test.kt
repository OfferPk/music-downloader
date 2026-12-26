package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupLibrary
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.EncryptedBackupCrypto
import java.io.File
import javax.crypto.KeyGenerator
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.70 Slice VAULT: bak last-good rotation (never poisoned),
 * schema-valid reads, UUID quarantine kept (no prune),
 * corrupt bak quarantined + recovery flag/sidecar, stray
 * tmp sweep, low-space precheck (unknown = proceed),
 * accessible write result, Gemini key file verify + old key
 * preserved on failure, deleted-keys copy-verify migration
 * out of backup-eligible storage, and backup whitelist
 * (full doc, hostile import, encrypted) — key/taste never
 * leave the phone, categories never mix.
 */
class VaultHardeningV370Test {

    private val dirs = mutableListOf<File>()

    private fun tempDir(): File =
        createTempDir("vault-v370").also { dirs += it }

    @After
    fun cleanup() {
        AiVault.freeSpaceBytes = { dir ->
            runCatching { dir.usableSpace }.getOrNull()
                ?.takeIf { it > 0L }
        }
        dirs.forEach { it.deleteRecursively() }
    }

    private val validJson: (String) -> Boolean = {
        runCatching { JSONObject(it) }.isSuccess &&
            JSONObject(it).has("v")
    }

    @Test
    fun `bak holds previous last good not current copy`() {
        val dir = tempDir()
        val file = File(dir, "store.json")
        assertTrue(AiVault.writeResult(file, """{"v":1}""", validJson).ok)
        // First write seeds the bak with the landed text.
        assertEquals("""{"v":1}""", File(dir, "store.json.bak").readText())
        assertTrue(AiVault.writeResult(file, """{"v":2}""", validJson).ok)
        assertEquals("""{"v":2}""", file.readText())
        // Bak rotated BEFORE the new main: it is the previous
        // last-good, so a corrupt v2 still recovers v1.
        assertEquals("""{"v":1}""", File(dir, "store.json.bak").readText())
    }

    @Test
    fun `corrupt main write does not poison bak`() {
        val dir = tempDir()
        val file = File(dir, "store.json")
        AiVault.writeResult(file, """{"v":1}""", validJson)
        AiVault.writeResult(file, """{"v":2}""", validJson)
        // Main rots on disk; next save must quarantine it,
        // not copy it over the good bak (v1).
        file.writeText("rotten!!")
        assertTrue(AiVault.writeResult(file, """{"v":3}""", validJson).ok)
        assertEquals("""{"v":3}""", file.readText())
        assertEquals("""{"v":1}""", File(dir, "store.json.bak").readText())
        assertTrue(
            dir.listFiles().orEmpty().any {
                it.name.startsWith("store.json.corrupt-") &&
                    it.readText() == "rotten!!"
            },
        )
    }

    @Test
    fun `schema invalid main quarantined bak served recovery noted`() {
        val dir = tempDir()
        val file = File(dir, "store.json")
        AiVault.writeResult(file, """{"v":1}""", validJson)
        AiVault.writeResult(file, """{"v":2}""", validJson)
        // Parseable JSON, wrong schema: still corruption.
        file.writeText("""{"other":true}""")
        assertEquals("""{"v":1}""", AiVault.read(file, validJson))
        val recovery = AiVault.lastRecovery
        assertNotNull(recovery)
        assertEquals(
            AiVault.RecoverySource.MAIN_CORRUPT_BAK_USED,
            recovery!!.source,
        )
        assertTrue(recovery.quarantineName!!.contains(".corrupt-"))
        val note = AiVault.recoveryNote(file)
        assertNotNull(note)
        assertTrue(note!!.contains("MAIN_CORRUPT_BAK_USED"))
        // Sidecar carries reason only, never store content.
        assertFalse(note.contains("other"))
    }

    @Test
    fun `corrupt bak quarantined too and null returned`() {
        val dir = tempDir()
        val file = File(dir, "store.json")
        AiVault.writeResult(file, """{"v":1}""", validJson)
        file.writeText("bad main")
        File(dir, "store.json.bak").writeText("bad bak")
        assertNull(AiVault.read(file, validJson))
        val names = dir.listFiles().orEmpty().map { it.name }
        assertTrue(names.any { it.startsWith("store.json.corrupt-") })
        assertTrue(
            names.any { it.startsWith("store.json.bak.corrupt-") },
        )
        assertEquals(
            AiVault.RecoverySource.MAIN_CORRUPT_NO_BAK,
            AiVault.lastRecovery!!.source,
        )
    }

    @Test
    fun `quarantines are kept never pruned and names unique`() {
        val dir = tempDir()
        val file = File(dir, "store.json")
        repeat(6) { i ->
            file.writeText("corrupt-$i")
            File(dir, "store.json.bak").writeText("""{"v":1}""")
            assertEquals("""{"v":1}""", AiVault.read(file, validJson))
        }
        val quarantines = dir.listFiles().orEmpty().filter {
            it.name.startsWith("store.json.corrupt-")
        }
        // Old behaviour pruned to 3; v3.70 keeps them all,
        // each with a UUID so same-ms collisions cannot merge.
        assertEquals(6, quarantines.size)
        assertEquals(
            6, quarantines.map { it.name }.distinct().size,
        )
        assertEquals(
            (0..5).map { "corrupt-$it" }.toSet(),
            quarantines.map { it.readText() }.toSet(),
        )
    }

    @Test
    fun `stray tmp swept under lock on read and write`() {
        val dir = tempDir()
        val file = File(dir, "store.json")
        AiVault.writeResult(file, """{"v":1}""", validJson)
        File(dir, "store.json.tmp-deadbeef").writeText("half")
        File(dir, "store.json.bak.tmp-deadbeef").writeText("half")
        File(dir, "other.json.tmp-deadbeef").writeText("keep")
        assertEquals("""{"v":1}""", AiVault.read(file, validJson))
        assertFalse(File(dir, "store.json.tmp-deadbeef").exists())
        assertFalse(File(dir, "store.json.bak.tmp-deadbeef").exists())
        // Another store's temp is not this store's to sweep.
        assertTrue(File(dir, "other.json.tmp-deadbeef").exists())
    }

    @Test
    fun `low space precheck fails distinct and touches nothing`() {
        val dir = tempDir()
        val file = File(dir, "store.json")
        AiVault.writeResult(file, """{"v":1}""", validJson)
        AiVault.freeSpaceBytes = { 10L }
        val result = AiVault.writeResult(file, """{"v":2}""", validJson)
        assertTrue(result is AiVault.WriteResult.Failed)
        assertEquals(
            AiVault.FailReason.NO_SPACE,
            (result as AiVault.WriteResult.Failed).reason,
        )
        assertEquals(result, AiVault.lastWriteResult)
        // Old main and bak exactly as they were.
        assertEquals("""{"v":1}""", file.readText())
        assertEquals("""{"v":1}""", File(dir, "store.json.bak").readText())
    }

    @Test
    fun `unknown free space proceeds`() {
        val dir = tempDir()
        val file = File(dir, "store.json")
        AiVault.freeSpaceBytes = { null }
        assertTrue(AiVault.writeResult(file, """{"v":1}""", validJson).ok)
        AiVault.freeSpaceBytes = { 0L }
        assertTrue(AiVault.writeResult(file, """{"v":2}""", validJson).ok)
        AiVault.freeSpaceBytes = { throw RuntimeException("probe") }
        assertTrue(AiVault.writeResult(file, """{"v":3}""", validJson).ok)
        assertEquals("""{"v":3}""", file.readText())
    }

    @Test
    fun `write result accessible and boolean view agrees`() {
        val dir = tempDir()
        val file = File(dir, "store.json")
        assertTrue(AiVault.write(file, """{"v":1}""", validJson))
        assertEquals(AiVault.WriteResult.Ok, AiVault.lastWriteResult)
        val noDir = File(dir, "missing/store.json")
        // Parent is created; still a clean Ok, never a throw.
        assertTrue(AiVault.writeResult(noDir, """{"v":1}""").ok)
    }

    @Test
    fun `store schema predicates reject wrong shapes`() {
        assertTrue(
            AiGeminiIdeasStore.isValidSchema(
                """{"review":[],"tombstones":[],"muted":[],"dismissedReview":[]}""",
            ),
        )
        assertFalse(AiGeminiIdeasStore.isValidSchema("""{}"""))
        assertFalse(
            AiGeminiIdeasStore.isValidSchema(
                """{"tombstones":"nope"}""",
            ),
        )
        assertTrue(
            AiSongsStore.isValidSchema(
                """{"entries":[],"lastRunDay":"2026-12-26","lastStatus":"ok"}""",
            ),
        )
        assertFalse(
            AiSongsStore.isValidSchema("""{"entries":{}}"""),
        )
        assertFalse(
            AiSongsStore.isValidSchema(
                """{"entries":[],"lastRunDay":7}""",
            ),
        )
        assertTrue(AiRecordStore.isValidSchema("""{"events":[]}"""))
        assertFalse(AiRecordStore.isValidSchema("""{"events":1}"""))
        assertTrue(
            PodcastAiStore.isValidSchema(
                """{"feedback":[],"today":null,"skipsDay":"","skipsToday":0}""",
            ),
        )
        assertFalse(
            PodcastAiStore.isValidSchema(
                """{"feedback":[],"skipsToday":"many"}""",
            ),
        )
        assertTrue(
            AiIndexPolicy.isValidCacheSchema("""{"entries":[]}"""),
        )
        assertFalse(
            AiIndexPolicy.isValidCacheSchema("""{"keys":[]}"""),
        )
        assertTrue(
            AiIndexPolicy.isValidDeletedSchema(
                """{"keys":["SONGS|a|b"]}""",
            ),
        )
        assertFalse(
            AiIndexPolicy.isValidDeletedSchema("""{"keys":[7]}"""),
        )
    }

    @Test
    fun `gemini key file verify failure preserves old key`() {
        val dir = tempDir()
        val file = File(dir, "gemini-key.enc")
        val key = KeyGenerator.getInstance("AES")
            .apply { init(256) }.generateKey()
        val oldStored = GeminiKeyCrypto.encrypt(key, "old-key-value")
        assertTrue(
            GeminiKeyFile.writeVerified(dir, file, oldStored) {
                GeminiKeyCrypto.decrypt(key, it) == "old-key-value"
            },
        )
        // A save whose bytes do not verify must not land.
        val badStored = GeminiKeyCrypto.encrypt(key, "new-key-value")
        assertFalse(
            GeminiKeyFile.writeVerified(dir, file, badStored) {
                GeminiKeyCrypto.decrypt(key, it) == "something-else"
            },
        )
        assertEquals(oldStored, file.readText())
        assertEquals(
            "old-key-value",
            GeminiKeyCrypto.decrypt(key, file.readText()),
        )
        // No stray temp left behind either way.
        assertTrue(
            dir.listFiles().orEmpty().none {
                it.name.contains(".tmp")
            },
        )
        // And a verifying replace does land.
        assertTrue(
            GeminiKeyFile.writeVerified(dir, file, badStored) {
                GeminiKeyCrypto.decrypt(key, it) == "new-key-value"
            },
        )
        assertEquals(
            "new-key-value",
            GeminiKeyCrypto.decrypt(key, file.readText()),
        )
    }

    @Test
    fun `gemini key tmp sweep clears legacy fixed name`() {
        val dir = tempDir()
        File(dir, "gemini-key.enc.tmp").writeText("stale")
        File(dir, "gemini-key.enc.tmp-uuid").writeText("stale")
        File(dir, "gemini-key.enc").writeText("live")
        GeminiKeyFile.sweepTmp(dir, "gemini-key.enc")
        assertEquals(
            listOf("gemini-key.enc"),
            dir.listFiles().orEmpty().map { it.name },
        )
    }

    @Test
    fun `deleted keys migrate copy verify then legacy removed`() {
        val legacyDir = tempDir()
        val targetDir = tempDir()
        val legacy = File(legacyDir, "ai-index-deleted.json")
        val target = File(targetDir, "ai-index-deleted.json")
        legacy.writeText(
            AiIndexPolicy.deletedKeysJson(
                setOf("SONGS|a|x", "NAAT|b|y"),
            ),
        )
        File(legacyDir, "ai-index-deleted.json.bak")
            .writeText(legacy.readText())
        // Existing phone-only keys merge, never replaced.
        target.writeText(
            AiIndexPolicy.deletedKeysJson(setOf("QAWWALI|c|z")),
        )
        assertTrue(AiIndexDeletedMigration.migrate(legacy, target))
        assertEquals(
            setOf("SONGS|a|x", "NAAT|b|y", "QAWWALI|c|z"),
            AiIndexPolicy.parseDeletedKeys(target.readText()),
        )
        // Backup-eligible duplicates are gone after verify.
        assertTrue(legacyDir.listFiles().orEmpty().isEmpty())
        // Idempotent: nothing left to migrate.
        assertTrue(AiIndexDeletedMigration.migrate(legacy, target))
    }

    @Test
    fun `corrupt legacy deleted keys preserved phone only`() {
        val legacyDir = tempDir()
        val targetDir = tempDir()
        val legacy = File(legacyDir, "ai-index-deleted.json")
        val target = File(targetDir, "ai-index-deleted.json")
        legacy.writeText("rotten keys")
        assertTrue(AiIndexDeletedMigration.migrate(legacy, target))
        assertTrue(legacyDir.listFiles().orEmpty().isEmpty())
        assertTrue(
            targetDir.listFiles().orEmpty().any {
                it.name.contains(".legacy-") &&
                    it.readText() == "rotten keys"
            },
        )
    }

    @Test
    fun `migration failure keeps legacy copy`() {
        val legacyDir = tempDir()
        val targetDir = tempDir()
        val legacy = File(legacyDir, "ai-index-deleted.json")
        val target = File(targetDir, "ai-index-deleted.json")
        legacy.writeText(
            AiIndexPolicy.deletedKeysJson(setOf("SONGS|a|x")),
        )
        // No space for the target write: legacy must stay.
        AiVault.freeSpaceBytes = { 1L }
        assertFalse(AiIndexDeletedMigration.migrate(legacy, target))
        assertTrue(legacy.isFile)
        assertEquals(
            setOf("SONGS|a|x"),
            AiIndexPolicy.parseDeletedKeys(legacy.readText()),
        )
    }

    private fun fullBackupJson(): String = BackupFormat.toJson(
        BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 1_700_000_000_000L,
            songs = listOf(
                BackupSong(
                    videoId = "abc123",
                    title = "Song One",
                    uploader = "Artist",
                    isFavourite = true,
                    category = "SONGS",
                ),
            ),
            libraries = listOf(
                BackupLibrary("Favourites", listOf("abc123")),
            ),
            settings = BackupSettings(
                aiDailySongsEnabled = true,
                aiDailyWifiOnly = true,
            ),
        ),
    )

    private val forbidden = listOf(
        "gemini", "apiKey", "taste", "tombstone", "aiRecord",
        "muted", "deletedKeys", "podcastAi", "profile",
    )

    @Test
    fun `full backup doc carries ai switches only`() {
        val json = fullBackupJson()
        assertTrue(json.contains("aiDailySongsEnabled"))
        assertTrue(json.contains("aiDailyWifiOnly"))
        forbidden.forEach { word ->
            assertFalse(
                "full backup must not carry $word",
                json.contains(word, ignoreCase = true),
            )
        }
        val parsed = BackupFormat.parse(json)
        assertEquals(true, parsed.settings!!.aiDailySongsEnabled)
        assertEquals(true, parsed.settings!!.aiDailyWifiOnly)
        assertEquals("SONGS", parsed.songs.single().category)
    }

    @Test
    fun `hostile import cannot smuggle key or taste back out`() {
        val hostile = """
            {"version":2,"exportedAt":1,
             "songs":[{"videoId":"x1","title":"T","uploader":"U",
               "favourite":false,"category":"NAAT",
               "apiKey":"SECRET-KEY-VALUE","taste":"SECRET-TASTE"}],
             "libraries":[],
             "settings":{"aiDailySongsEnabled":false,
               "geminiApiKey":"SECRET-KEY-VALUE",
               "tombstones":["SECRET-TASTE"],
               "aiRecord":{"events":["SECRET-TASTE"]},
               "muted":["SECRET-TASTE"],
               "deletedKeys":["NAAT|a|b"]}}
        """.trimIndent()
        val parsed = BackupFormat.parse(hostile)
        assertEquals(false, parsed.settings!!.aiDailySongsEnabled)
        assertNull(parsed.settings!!.aiDailyWifiOnly)
        // Re-export is whitelist-only: hostile fields and
        // their values never come back out.
        val reExported = BackupFormat.toJson(parsed)
        forbidden.forEach { word ->
            assertFalse(
                "re-export must not carry $word",
                reExported.contains(word, ignoreCase = true),
            )
        }
        assertFalse(reExported.contains("SECRET-KEY-VALUE"))
        assertFalse(reExported.contains("SECRET-TASTE"))
        assertEquals("NAAT", parsed.songs.single().category)
    }

    @Test
    fun `encrypted backup keeps switches and hides plaintext`() {
        val password = "vault-test-password".toCharArray()
        val envelope = EncryptedBackupCrypto.encrypt(
            fullBackupJson(), password,
        )
        assertFalse(envelope.contains("aiDailySongsEnabled"))
        forbidden.forEach { word ->
            assertFalse(envelope.contains(word, ignoreCase = true))
        }
        val plain = EncryptedBackupCrypto.decrypt(envelope, password)
        val parsed = BackupFormat.parse(plain)
        assertEquals(true, parsed.settings!!.aiDailySongsEnabled)
        assertEquals(true, parsed.settings!!.aiDailyWifiOnly)
    }
}
