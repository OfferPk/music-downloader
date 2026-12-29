package com.offerpk.musicdownloader.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * The user's own Gemini API key (v3.63), entered by the user
 * in Settings.
 *
 * Storage rules, enforced here in one place:
 * - Encrypted with an Android Keystore AES-GCM key that never
 *   leaves the phone; only ciphertext + IV touch disk.
 * - The file lives in noBackupFilesDir, so neither Android
 *   cloud backup nor the app's own backup export (a settings
 *   whitelist that never names this) can carry it.
 * - The key is never logged, shown back, put in diagnostics
 *   or a screenshot; Settings only ever shows "saved".
 * - Delete removes the ciphertext AND the Keystore key.
 * - No key saved = the app behaves exactly as before.
 */
object GeminiKeyCrypto {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128

    /** Returns "iv:ciphertext", both Base64. */
    fun encrypt(key: SecretKey, plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // Android Keystore keys require randomized encryption:
        // the caller must NOT supply its own IV, or Cipher.init
        // throws on the phone ("Key could not be saved", v3.64
        // bug — the JVM unit test used a software key, which
        // accepts a caller IV, so CI never saw it). Let the
        // cipher/Keystore generate the IV and store that IV
        // with the ciphertext, exactly as decrypt expects.
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        return encoder.encodeToString(iv) + ":" +
            encoder.encodeToString(encrypted)
    }

    fun decrypt(key: SecretKey, stored: String): String? = runCatching {
        val parts = stored.split(":", limit = 2)
        if (parts.size != 2) return null
        val decoder = Base64.getDecoder()
        val iv = decoder.decode(parts[0])
        val encrypted = decoder.decode(parts[1])
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv),
        )
        String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }.getOrNull()
}

/**
 * Crash-safe key file writer (v3.70), split out pure so it
 * is unit-testable with a software key: unique temp, fsync,
 * decrypt-verify of the temp bytes BEFORE the rename, then
 * rename-over (never truncating the live file) and a
 * read-back verify. Any failure deletes only the temp and
 * leaves the previously saved key fully intact. Stray temps
 * from a crashed save are swept by the caller under the
 * shared vault lock.
 */
internal object GeminiKeyFile {

    fun writeVerified(
        dir: File,
        file: File,
        stored: String,
        verify: (String) -> Boolean,
    ): Boolean {
        dir.mkdirs()
        val tmp = File(
            dir,
            file.name + ".tmp-" +
                java.util.UUID.randomUUID().toString(),
        )
        // Snapshot the old ciphertext (v3.99): if the
        // post-rename read-back fails, the old working key
        // must come back — "false leaves any old key intact"
        // was untrue once the rename had landed.
        val oldBytes = if (file.isFile && file.length() in 1..65_536L) {
            runCatching { file.readBytes() }.getOrNull()
        } else {
            null
        }
        var renamed = false
        fun restoreOld() {
            runCatching {
                if (oldBytes != null) {
                    val back = File(
                        dir,
                        file.name + ".tmp-" +
                            java.util.UUID.randomUUID().toString(),
                    )
                    java.io.FileOutputStream(back).use { out ->
                        out.write(oldBytes); out.flush(); out.fd.sync()
                    }
                    if (!AiVault.renameOnto(back, file)) back.delete()
                } else {
                    // No old key: an unverified new key must
                    // not stay live pretending to be saved.
                    file.delete()
                }
                AiVault.fsyncDir(dir)
            }
        }
        return try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(stored.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            tmp.setReadable(true, true)
            tmp.setWritable(true, true)
            // The exact bytes about to land must decrypt back
            // to the key the user typed; otherwise keep the
            // old key and report failure.
            val tmpText = tmp.readText().trim()
            if (tmpText != stored || !verify(tmpText)) {
                tmp.delete()
                return false
            }
            if (!AiVault.renameOnto(tmp, file)) {
                tmp.delete()
                return false
            }
            renamed = true
            AiVault.fsyncDir(dir)
            file.setReadable(true, true)
            file.setWritable(true, true)
            // Read-back: what is on disk now must verify too.
            val ok = runCatching {
                verify(file.readText().trim())
            }.getOrDefault(false)
            if (!ok) restoreOld()
            ok
        } catch (_: Exception) {
            tmp.delete()
            if (renamed) restoreOld()
            false
        }
    }

    /** Sweep stray save temps (incl. the old fixed name). */
    fun sweepTmp(dir: File, fileName: String) {
        runCatching {
            dir.listFiles { _, name ->
                name.startsWith(fileName + ".tmp")
            }?.forEach { it.delete() }
        }
    }
}

/** Pure key-shape guard (v3.98): a huge wrong paste must
 *  never replace a working key and then read back as
 *  unreadable (read() is bounded at 8,192 ciphertext bytes).
 *  Real Gemini keys are short printable tokens. */
internal object GeminiKeyShape {
    const val MAX_CHARS = 512
    fun isPlausible(raw: String): Boolean {
        val key = raw.trim()
        return key.isNotEmpty() && key.length <= MAX_CHARS &&
            key.none { it.isWhitespace() || it.isISOControl() }
    }
}

class GeminiKeyStore(context: Context) {

    private val dir = File(context.noBackupFilesDir, "ai")
    private val file: File get() = File(dir, "gemini-key.enc")

    fun hasKey(): Boolean = AiVault.locked {
        file.isFile && file.length() > 0
    }

    enum class KeyState { MISSING, READABLE, UNREADABLE }

    /** Truthful key state (v3.94): a corrupt/undecryptable
     * file is not "saved" — UI must say so plainly. */
    fun keyState(): KeyState = when {
        !hasKey() -> KeyState.MISSING
        read() != null -> KeyState.READABLE
        else -> KeyState.UNREADABLE
    }

    /**
     * Save (or replace) the key under the shared vault lock:
     * unique fsynced temp, decrypt-verify before and after
     * the rename. False leaves any old key intact.
     */
    fun save(apiKey: String): Boolean {
        val key = apiKey.trim()
        if (!GeminiKeyShape.isPlausible(key)) return false
        return AiVault.locked {
            runCatching {
                val secret = keystoreKey()
                val stored = GeminiKeyCrypto.encrypt(secret, key)
                GeminiKeyFile.sweepTmp(dir, file.name)
                GeminiKeyFile.writeVerified(dir, file, stored) {
                    candidate ->
                    GeminiKeyCrypto.decrypt(secret, candidate) == key
                }
            }.getOrDefault(false)
        }
    }

    /** The key for one API call, or null. Never logged by callers. */
    fun read(): String? = AiVault.locked {
        if (!file.isFile || file.length() == 0L) {
            return@locked null
        }
        runCatching {
            // Bounded (v3.91): ciphertext is a few
            // hundred bytes; a huge corrupt file must
            // read as no key, not OOM.
            val stored = AiVault.readBoundedText(file, 8_192L)
                ?: return@runCatching null
            GeminiKeyCrypto.decrypt(keystoreKey(), stored.trim())
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** Delete ciphertext and the Keystore key itself. */
    fun delete(): Boolean = AiVault.locked {
        // v3.98 order: ciphertext first, verified gone, only
        // then the Keystore alias. Deleting the alias after a
        // failed file delete left hasKey()=true with a key
        // that could never decrypt again.
        val fileGone = !file.exists() || file.delete()
        if (!fileGone || file.exists()) return@locked false
        GeminiKeyFile.sweepTmp(dir, file.name)
        // Alias-gone is part of the truth (v3.99): reporting
        // success while the Keystore entry survived hid a
        // half-deleted key from the user.
        val aliasGone = runCatching {
            val keyStore = KeyStore.getInstance("AndroidKeyStore")
            keyStore.load(null)
            if (keyStore.containsAlias(ALIAS)) {
                keyStore.deleteEntry(ALIAS)
            }
            !keyStore.containsAlias(ALIAS)
        }.getOrDefault(false)
        !file.exists() && aliasGone
    }

    private fun keystoreKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
        keyStore.load(null)
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)
            ?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or
                    KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ALIAS = "gemini-api-key-v363"
    }
}

/**
 * Local recommendation memory: Skip/Listen feedback and
 * today's pick. Also in noBackupFilesDir — it is listening
 * history, so it stays on this phone only, exactly like the
 * key. Nothing here is ever deleted except by the user's
 * own Reset tap.
 */
class PodcastAiStore(context: Context) {

    private val dir = File(context.noBackupFilesDir, "ai")
    private val file: File get() = File(dir, "podcast-ai.json")

    data class State(
        val feedback: List<PodcastFeedback> = emptyList(),
        val today: PodcastRecommendation? = null,
        val skipsDay: String = "",
        val skipsToday: Int = 0,
        /**
         * Every pick ever shown (v3.71 seen policy),
         * bounded newest-last. Feedback alone capped at
         * 200 signals, so old picks could return as fresh.
         */
        val seenIds: List<String> = emptyList(),
    )

    fun load(): State = loadChecked() ?: State()

    /**
     * Like [load], but null when the store exists and
     * cannot be read (v4.43) — feedback/seen history
     * we cannot see is not "no history", and a save
     * derived from the empty fallback must never
     * overwrite it. Only explicit Reset clears it.
     */
    fun loadChecked(): State? {
        val text = when (
            val outcome = AiVault.readOutcome(
                file, ::isValidSchema,
            )
        ) {
            is AiVault.ReadOutcome.Absent -> return State()
            is AiVault.ReadOutcome.Unreadable -> return null
            is AiVault.ReadOutcome.Text -> outcome.text
        }
        return runCatching {
            val root = JSONObject(text)
            val feedbackArray = root.optJSONArray("feedback") ?: JSONArray()
            val feedback = buildList {
                for (i in 0 until feedbackArray.length()) {
                    val obj = feedbackArray.optJSONObject(i) ?: continue
                    val action = runCatching {
                        PodcastFeedbackAction.valueOf(obj.optString("action"))
                    }.getOrNull() ?: continue
                    val id = obj.optString("id").trim()
                    if (id.isBlank()) continue
                    val storedTitle = obj.optString("title")
                    val storedChannel =
                        obj.optString("channel")
                    add(
                        PodcastFeedback(
                            id = id.take(64),
                            title = storedTitle.take(160),
                            channel = storedChannel.take(120),
                            action = action,
                            atMs = obj.optLong("atMs"),
                            // v4.29: full-title fingerprint
                            // survives truncation; legacy
                            // rows derive it from what was
                            // stored.
                            fingerprint = obj.optString(
                                "fingerprint",
                            ).take(1_000).takeIf {
                                it.isNotBlank() && it != "|"
                            } ?: PodcastAiPolicy
                                .podcastFingerprintKey(
                                    storedTitle, storedChannel,
                                ),
                        ),
                    )
                }
            }
            val todayPick = root.optJSONObject("today")?.let {
                PodcastRecommendation.fromJson(it)
            }
            val storedSeen = buildList {
                val array = root.optJSONArray("seenIds")
                    ?: JSONArray()
                for (i in 0 until array.length()) {
                    array.optString(i).trim()
                        .takeIf { it.isNotBlank() }
                        ?.let { add(it) }
                }
            }
            State(
                feedback = feedback,
                today = todayPick,
                skipsDay = root.optString("skipsDay"),
                skipsToday = root.optInt("skipsToday").coerceAtLeast(0),
                // Old files have no seen list: derive it
                // from feedback + today's pick, never lose it.
                // v4.24 order: stored seen, then feedback
                // order, then today's pick last; a repeat
                // becomes the newest entry.
                seenIds = PodcastAiPolicy.retainSeenIds(
                    storedSeen +
                        feedback.map { it.id } +
                        listOfNotNull(todayPick?.videoId),
                ),
            )
        }.getOrNull()
    }

    /**
     * Fail-closed save (v4.43): refuse over an
     * unreadable record; quarantine stays preserved
     * and only explicit Reset clears the store.
     */
    fun save(state: State): AiVault.WriteResult =
        AiVault.locked {
            if (loadChecked() == null) {
                return@locked AiVault.storeUnreadable()
            }
            saveChecked(state)
        }

    private fun saveChecked(
        state: State,
    ): AiVault.WriteResult {
        // Seen policy (v3.71): whatever pick/feedback this
        // save carries is seen from now on, even when the
        // caller did not update the seen list itself.
        // v4.24 order: stored seen, then feedback order,
        // then today's pick last, so a repeat is retained
        // as the newest entry under the cap.
        val seen = PodcastAiPolicy.retainSeenIds(
            state.seenIds +
                state.feedback.map { it.id } +
                listOfNotNull(state.today?.videoId),
        )
        val root = JSONObject()
                .put(
                    "feedback",
                    JSONArray().apply {
                        // Bounded memory (v4.15): SKIP
                        // signals evict last, fields capped
                        // so a hostile title cannot bloat
                        // the vault write into failure.
                        PodcastAiPolicy.retainFeedback(
                            state.feedback, MAX_FEEDBACK,
                        ).forEach {
                            // v4.29: fingerprint from the
                            // FULL title/channel, computed
                            // before truncation below.
                            val stamped = PodcastAiPolicy
                                .withFingerprint(it)
                            put(
                                JSONObject()
                                    .put("id", it.id.take(64))
                                    .put("title", it.title.take(160))
                                    .put(
                                        "channel",
                                        it.channel.take(120),
                                    )
                                    .put("action", it.action.name)
                                    .put("atMs", it.atMs)
                                    .put(
                                        "fingerprint",
                                        stamped.fingerprint
                                            .take(1_000),
                                    ),
                            )
                        }
                    },
                )
                .put("today", state.today?.toJson() ?: JSONObject.NULL)
                .put("skipsDay", state.skipsDay)
                .put("skipsToday", state.skipsToday)
                .put(
                    "seenIds",
                    JSONArray().apply { seen.forEach { put(it) } },
                )
        return AiVault.writeResult(
            file, root.toString(), ::isValidSchema,
        )
    }

    /** User's own reset: forget feedback and today's pick. */
    fun reset(): Boolean = AiVault.delete(file)

    companion object {
        /**
         * Schema check (v3.70): feedback array present,
         * skip counters correctly typed when present.
         */
        internal fun isValidSchema(text: String): Boolean {
            val root = runCatching { JSONObject(text) }
                .getOrNull() ?: return false
            if (root.optJSONArray("feedback") == null) {
                return false
            }
            if (root.has("skipsDay") && !root.isNull("skipsDay") &&
                root.opt("skipsDay") !is String
            ) {
                return false
            }
            if (root.has("skipsToday") &&
                !root.isNull("skipsToday") &&
                root.opt("skipsToday") !is Number
            ) {
                return false
            }
            if (root.has("seenIds") && !root.isNull("seenIds") &&
                root.optJSONArray("seenIds") == null
            ) {
                return false
            }
            return !root.has("today") || root.isNull("today") ||
                root.optJSONObject("today") != null
        }

        private const val MAX_FEEDBACK = 2_000
    }
}
