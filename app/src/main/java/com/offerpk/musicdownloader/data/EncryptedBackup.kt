package com.offerpk.musicdownloader.data

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONException
import org.json.JSONObject

/**
 * Optional password-encrypted backup (v2.71) — manual Export/Import
 * only.
 *
 * The envelope is a small JSON document wrapping the exact same
 * backup JSON the plain export writes ([BackupFormat.toJson]), so a
 * decrypted backup imports through the unchanged merge path and a
 * plain (unencrypted) backup from any older version still imports
 * exactly as before. Encryption is opt-in per export: plain export
 * stays available and stays the automatic-backup format.
 *
 * Why automatic backup is NOT encrypted: the scheduled worker runs
 * with nobody present to type a password, and this app never stores
 * the backup password anywhere (not in settings, not in the backup,
 * not in logs) — so there is no safe key for it to encrypt with.
 * Storing the password, or a key derived from it, next to the
 * backups would make the encryption decoration. Automatic backups
 * therefore stay plain, Settings says so plainly, and a
 * password-protected copy is made with the manual Export button.
 *
 * Envelope (all values except the ciphertext are public parameters,
 * bound into the GCM additional authenticated data, so changing any
 * of them — iterations, salt, IV, algorithm names — fails
 * decryption instead of silently weakening it):
 *
 *     {
 *       "format": "music-downloader-encrypted-backup",
 *       "envelopeVersion": 1,
 *       "kdf": "PBKDF2WithHmacSHA256",
 *       "iterations": 310000,
 *       "salt": "<base64, 16 random bytes>",
 *       "cipher": "AES/GCM/NoPadding",
 *       "iv": "<base64, 12 random bytes>",
 *       "ciphertext": "<base64, AES-256-GCM ciphertext + 128-bit tag>"
 *     }
 *
 * There is deliberately no top-level "version" key: an older app
 * version feeding this file to the plain importer rejects it as
 * "not a valid backup file" instead of half-importing an empty
 * document. The password itself is never written into the envelope
 * (only a salted, stretched derivation of it ever touches the
 * ciphertext), and a wrong password is indistinguishable from a
 * tampered file — both fail the GCM tag and import nothing.
 */

/** Why an encrypted-backup operation failed, for a clear UI message. */
enum class EncryptedBackupError {
    /** Not an encrypted backup, or the envelope is damaged/incomplete. */
    MALFORMED,

    /** Envelope written by a newer app version / unknown algorithm. */
    UNSUPPORTED,

    /** Wrong password, or the file was changed after export. */
    WRONG_PASSWORD_OR_TAMPERED,

    /** Export password shorter than [EncryptedBackupFormat.MIN_PASSWORD_LENGTH]. */
    PASSWORD_TOO_SHORT,
}

class EncryptedBackupException(
    val error: EncryptedBackupError,
    message: String,
) : Exception(message)

/** Validated envelope parameters; arrays are freshly decoded copies. */
class EncryptedBackupHeader(
    val iterations: Int,
    val salt: ByteArray,
    val iv: ByteArray,
    val ciphertext: ByteArray,
)

object EncryptedBackupFormat {
    const val FORMAT = "music-downloader-encrypted-backup"
    const val ENVELOPE_VERSION = 1
    const val KDF = "PBKDF2WithHmacSHA256"
    const val CIPHER = "AES/GCM/NoPadding"

    /** OWASP-recommended PBKDF2-HMAC-SHA256 work factor (2023+). */
    const val DEFAULT_ITERATIONS = 310_000

    /**
     * Accepted iteration range on import. The floor stops a tampered
     * envelope from quietly downgrading the work factor; the ceiling
     * stops a hostile file from making the phone burn minutes of CPU
     * on one import attempt.
     */
    const val MIN_ITERATIONS = 100_000
    const val MAX_ITERATIONS = 2_000_000

    const val SALT_BYTES = 16
    const val IV_BYTES = 12
    const val KEY_BITS = 256
    const val TAG_BITS = 128

    /** Export-side minimum; import accepts any non-empty attempt. */
    const val MIN_PASSWORD_LENGTH = 8

    // A backup is small (no audio); anything near this size is not
    // one of ours and must not be loaded into a decryption attempt.
    private const val MAX_CIPHERTEXT_BYTES = 64 * 1024 * 1024

    private val KEYS = setOf(
        "format", "envelopeVersion", "kdf", "iterations",
        "salt", "cipher", "iv", "ciphertext",
    )

    private fun malformed(): EncryptedBackupException =
        EncryptedBackupException(
            EncryptedBackupError.MALFORMED,
            "Encrypted backup file is damaged or incomplete",
        )

    private fun unsupported(): EncryptedBackupException =
        EncryptedBackupException(
            EncryptedBackupError.UNSUPPORTED,
            "Encrypted backup was made by a newer app version",
        )

    /** True when [text] claims to be one of our encrypted envelopes. */
    fun isEncrypted(text: String): Boolean = try {
        JSONObject(text).opt("format") == FORMAT
    } catch (e: JSONException) {
        false
    }

    /**
     * Strictly validates an envelope before any password work: exact
     * format/algorithm names, supported version, bounded iterations,
     * canonical base64 of the right lengths, and no unknown keys
     * (a future format must bump [ENVELOPE_VERSION] instead of
     * smuggling meaning past this parser).
     *
     * @throws EncryptedBackupException MALFORMED or UNSUPPORTED.
     */
    fun parseHeader(text: String): EncryptedBackupHeader {
        val root = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw malformed()
        }
        if (root.opt("format") != FORMAT) throw malformed()
        val keys = root.keys().asSequence().toSet()
        if (keys != KEYS) throw malformed()

        val version = root.opt("envelopeVersion") as? Number
            ?: throw malformed()
        if (version.toDouble() % 1.0 != 0.0) throw malformed()
        if (version.toInt() > ENVELOPE_VERSION) throw unsupported()
        if (version.toInt() != ENVELOPE_VERSION) throw malformed()

        val kdf = root.opt("kdf") as? String ?: throw malformed()
        if (kdf != KDF) throw unsupported()
        val cipher = root.opt("cipher") as? String ?: throw malformed()
        if (cipher != CIPHER) throw unsupported()

        val iterationsNumber = root.opt("iterations") as? Number
            ?: throw malformed()
        if (iterationsNumber.toDouble() % 1.0 != 0.0) throw malformed()
        val iterations = iterationsNumber.toLong()
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            throw malformed()
        }

        val salt = decodeCanonical(root.opt("salt"))
        if (salt.size < SALT_BYTES || salt.size > 64) throw malformed()
        val iv = decodeCanonical(root.opt("iv"))
        if (iv.size != IV_BYTES) throw malformed()
        val ciphertext = decodeCanonical(root.opt("ciphertext"))
        // At least the GCM tag plus one plaintext byte, and bounded.
        if (ciphertext.size <= TAG_BITS / 8 ||
            ciphertext.size > MAX_CIPHERTEXT_BYTES
        ) {
            throw malformed()
        }
        return EncryptedBackupHeader(
            iterations = iterations.toInt(),
            salt = salt,
            iv = iv,
            ciphertext = ciphertext,
        )
    }

    private fun decodeCanonical(value: Any?): ByteArray {
        val text = value as? String ?: throw malformed()
        val bytes = try {
            Base64.getDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            throw malformed()
        }
        // Reject non-canonical spellings (missing padding, stray
        // whitespace already fails above): one envelope, one spelling,
        // so the authenticated header below is unambiguous.
        if (Base64.getEncoder().encodeToString(bytes) != text) {
            throw malformed()
        }
        return bytes
    }

    /**
     * The authenticated header: every public parameter, in a fixed
     * order, fed to GCM as additional data. Tampering with any of
     * them fails the tag exactly like a wrong password.
     */
    fun aad(iterations: Int, salt: ByteArray, iv: ByteArray): ByteArray {
        val encoder = Base64.getEncoder()
        return listOf(
            FORMAT,
            ENVELOPE_VERSION.toString(),
            KDF,
            iterations.toString(),
            encoder.encodeToString(salt),
            CIPHER,
            encoder.encodeToString(iv),
        ).joinToString("\n").toByteArray(Charsets.UTF_8)
    }

    fun toEnvelopeJson(
        iterations: Int,
        salt: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
    ): String {
        val encoder = Base64.getEncoder()
        return JSONObject()
            .put("format", FORMAT)
            .put("envelopeVersion", ENVELOPE_VERSION)
            .put("kdf", KDF)
            .put("iterations", iterations)
            .put("salt", encoder.encodeToString(salt))
            .put("cipher", CIPHER)
            .put("iv", encoder.encodeToString(iv))
            .put("ciphertext", encoder.encodeToString(ciphertext))
            .toString(2)
    }
}

object EncryptedBackupCrypto {
    private val random = SecureRandom()

    /**
     * Encrypts [plainText] (the normal backup JSON) under a key
     * derived from [password]. The caller owns [password] and wipes
     * it; this function never stores, logs or returns it.
     *
     * @throws EncryptedBackupException PASSWORD_TOO_SHORT.
     */
    fun encrypt(plainText: String, password: CharArray): String {
        val salt = ByteArray(EncryptedBackupFormat.SALT_BYTES)
            .also { random.nextBytes(it) }
        val iv = ByteArray(EncryptedBackupFormat.IV_BYTES)
            .also { random.nextBytes(it) }
        return encrypt(
            plainText, password, salt, iv,
            EncryptedBackupFormat.DEFAULT_ITERATIONS,
        )
    }

    /** Deterministic core, split out so tests can pin a test vector. */
    internal fun encrypt(
        plainText: String,
        password: CharArray,
        salt: ByteArray,
        iv: ByteArray,
        iterations: Int,
    ): String {
        if (password.size < EncryptedBackupFormat.MIN_PASSWORD_LENGTH) {
            throw EncryptedBackupException(
                EncryptedBackupError.PASSWORD_TOO_SHORT,
                "Backup password is too short",
            )
        }
        require(salt.size >= EncryptedBackupFormat.SALT_BYTES) {
            "salt too short"
        }
        require(iv.size == EncryptedBackupFormat.IV_BYTES) { "bad iv" }
        require(
            iterations in EncryptedBackupFormat.MIN_ITERATIONS..
                EncryptedBackupFormat.MAX_ITERATIONS,
        ) { "iterations out of range" }
        val keyBytes = deriveKeyBytes(password, salt, iterations)
        try {
            val cipher = Cipher.getInstance(EncryptedBackupFormat.CIPHER)
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(EncryptedBackupFormat.TAG_BITS, iv),
            )
            cipher.updateAAD(
                EncryptedBackupFormat.aad(iterations, salt, iv),
            )
            val ciphertext = cipher.doFinal(
                plainText.toByteArray(Charsets.UTF_8),
            )
            return EncryptedBackupFormat.toEnvelopeJson(
                iterations, salt, iv, ciphertext,
            )
        } finally {
            keyBytes.fill(0)
        }
    }

    /**
     * Decrypts an envelope back to the plain backup JSON. Import
     * then runs the unchanged [BackupFormat.parse] merge, so a
     * decrypted backup can never do anything a plain one could not.
     *
     * @throws EncryptedBackupException MALFORMED, UNSUPPORTED, or
     * WRONG_PASSWORD_OR_TAMPERED (the two are indistinguishable by
     * design, and nothing is imported either way).
     */
    fun decrypt(envelopeText: String, password: CharArray): String {
        val header = EncryptedBackupFormat.parseHeader(envelopeText)
        if (password.isEmpty()) throw wrongPassword()
        val keyBytes = deriveKeyBytes(
            password, header.salt, header.iterations,
        )
        try {
            val cipher = Cipher.getInstance(EncryptedBackupFormat.CIPHER)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(
                    EncryptedBackupFormat.TAG_BITS, header.iv,
                ),
            )
            cipher.updateAAD(
                EncryptedBackupFormat.aad(
                    header.iterations, header.salt, header.iv,
                ),
            )
            return String(
                cipher.doFinal(header.ciphertext), Charsets.UTF_8,
            )
        } catch (e: AEADBadTagException) {
            throw wrongPassword()
        } catch (e: BadPaddingException) {
            throw wrongPassword()
        } catch (e: IllegalBlockSizeException) {
            throw wrongPassword()
        } finally {
            keyBytes.fill(0)
        }
    }

    private fun wrongPassword(): EncryptedBackupException =
        EncryptedBackupException(
            EncryptedBackupError.WRONG_PASSWORD_OR_TAMPERED,
            "Wrong password, or the backup file was changed",
        )

    /**
     * PBKDF2-HMAC-SHA256 over the password's explicit UTF-8 bytes,
     * using the platform HMAC. PBEKeySpec is deliberately not used:
     * its char-to-byte conversion differs between Android and
     * desktop JCE providers for non-ASCII passwords, which would
     * make a backup exported with an Urdu password unopenable
     * elsewhere. This loop is the RFC 8018 algorithm (one 32-byte
     * block is all a 256-bit key needs) and is pinned by the
     * published PBKDF2 test vectors in EncryptedBackupTest.
     */
    internal fun deriveKeyBytes(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
    ): ByteArray {
        require(password.isNotEmpty()) { "empty password" }
        require(iterations >= 1) { "iterations must be positive" }
        val passwordBytes = String(password).toByteArray(Charsets.UTF_8)
        try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(passwordBytes, "HmacSHA256"))
            // U1 = HMAC(password, salt || INT32_BE(1))
            mac.update(salt)
            var u = mac.doFinal(byteArrayOf(0, 0, 0, 1))
            val result = u.copyOf()
            repeat(iterations - 1) {
                u = mac.doFinal(u)
                for (i in result.indices) {
                    result[i] = (result[i].toInt() xor u[i].toInt())
                        .toByte()
                }
            }
            u.fill(0)
            check(result.size == EncryptedBackupFormat.KEY_BITS / 8)
            return result
        } finally {
            passwordBytes.fill(0)
        }
    }
}
