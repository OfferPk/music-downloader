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

class GeminiKeyStore(context: Context) {

    private val dir = File(context.noBackupFilesDir, "ai")
    private val file: File get() = File(dir, "gemini-key.enc")

    fun hasKey(): Boolean = file.isFile && file.length() > 0

    /** Save (or replace) the key. False leaves any old key intact. */
    fun save(apiKey: String): Boolean {
        val key = apiKey.trim()
        if (key.isBlank()) return false
        return runCatching {
            val stored = GeminiKeyCrypto.encrypt(keystoreKey(), key)
            dir.mkdirs()
            val tmp = File(dir, "gemini-key.enc.tmp")
            tmp.writeText(stored)
            tmp.setReadable(true, true)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(file)) {
                tmp.delete()
                return false
            }
            file.setReadable(true, true)
            file.setWritable(true, true)
            true
        }.getOrDefault(false)
    }

    /** The key for one API call, or null. Never logged by callers. */
    fun read(): String? {
        if (!hasKey()) return null
        return runCatching {
            GeminiKeyCrypto.decrypt(keystoreKey(), file.readText().trim())
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** Delete ciphertext and the Keystore key itself. */
    fun delete(): Boolean {
        val fileGone = !file.exists() || file.delete()
        File(dir, "gemini-key.enc.tmp").delete()
        runCatching {
            val keyStore = KeyStore.getInstance("AndroidKeyStore")
            keyStore.load(null)
            if (keyStore.containsAlias(ALIAS)) keyStore.deleteEntry(ALIAS)
        }
        return fileGone && !file.exists()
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
    )

    fun load(): State {
        val text = runCatching {
            if (file.isFile) file.readText() else null
        }.getOrNull() ?: return State()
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
                    add(
                        PodcastFeedback(
                            id = id,
                            title = obj.optString("title"),
                            channel = obj.optString("channel"),
                            action = action,
                            atMs = obj.optLong("atMs"),
                        ),
                    )
                }
            }
            State(
                feedback = feedback,
                today = root.optJSONObject("today")?.let {
                    PodcastRecommendation.fromJson(it)
                },
                skipsDay = root.optString("skipsDay"),
                skipsToday = root.optInt("skipsToday").coerceAtLeast(0),
            )
        }.getOrDefault(State())
    }

    fun save(state: State) {
        runCatching {
            val root = JSONObject()
                .put(
                    "feedback",
                    JSONArray().apply {
                        // Bounded memory: the newest 200 signals
                        // are plenty to learn a style.
                        state.feedback.takeLast(MAX_FEEDBACK).forEach {
                            put(
                                JSONObject()
                                    .put("id", it.id)
                                    .put("title", it.title)
                                    .put("channel", it.channel)
                                    .put("action", it.action.name)
                                    .put("atMs", it.atMs),
                            )
                        }
                    },
                )
                .put("today", state.today?.toJson() ?: JSONObject.NULL)
                .put("skipsDay", state.skipsDay)
                .put("skipsToday", state.skipsToday)
            dir.mkdirs()
            val tmp = File(dir, "podcast-ai.json.tmp")
            tmp.writeText(root.toString())
            tmp.setReadable(true, true)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(file)) tmp.delete()
        }
    }

    /** User's own reset: forget feedback and today's pick. */
    fun reset() {
        file.delete()
        File(dir, "podcast-ai.json.tmp").delete()
    }

    private companion object {
        const val MAX_FEEDBACK = 200
    }
}
