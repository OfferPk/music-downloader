package com.offerpk.musicdownloader.data

import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Encrypted backup (v2.71): format/header validation, published
 * PBKDF2 vectors, a deterministic AES-256-GCM envelope vector
 * (computed independently of this code), wrong-password and
 * tamper behaviour, and plain-backup backward compatibility.
 */
class EncryptedBackupTest {
    private val password = "correct horse battery staple".toCharArray()
    private val plainBackup =
        """{"version":2,"exportedAt":123,"songs":[],"libraries":[]}"""

    // One shared envelope for the read-only/mutation-copy tests:
    // 310k PBKDF2 iterations per fresh encrypt add up in CI.
    private val sharedEnvelope: String by lazy {
        EncryptedBackupCrypto.encrypt(plainBackup, password)
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun expectError(
        error: EncryptedBackupError,
        block: () -> Unit,
    ) {
        try {
            block()
            fail("expected EncryptedBackupException($error)")
        } catch (e: EncryptedBackupException) {
            assertEquals(error, e.error)
        }
    }

    @Test fun pbkdf2PublishedVectors() {
        // Widely published PBKDF2-HMAC-SHA256 vectors, password/salt.
        val cases = mapOf(
            1 to "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            2 to "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
            4096 to "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
        )
        for ((iterations, expected) in cases) {
            assertEquals(
                "iterations=$iterations",
                expected,
                hex(
                    EncryptedBackupCrypto.deriveKeyBytes(
                        "password".toCharArray(),
                        "salt".toByteArray(Charsets.UTF_8),
                        iterations,
                    ),
                ),
            )
        }
    }

    @Test fun deterministicEnvelopeVector() {
        // Fixed salt/IV/iterations: the ciphertext below was computed
        // independently (PBKDF2 + AES-256-GCM with the header as AAD),
        // so this pins the whole construction, not just round-trip.
        val envelope = EncryptedBackupCrypto.encrypt(
            plainText = plainBackup,
            password = password,
            salt = ByteArray(16) { it.toByte() },
            iv = ByteArray(12) { it.toByte() },
            iterations = EncryptedBackupFormat.DEFAULT_ITERATIONS,
        )
        val root = JSONObject(envelope)
        assertEquals(EncryptedBackupFormat.FORMAT, root.getString("format"))
        assertEquals(1, root.getInt("envelopeVersion"))
        assertEquals("PBKDF2WithHmacSHA256", root.getString("kdf"))
        assertEquals(310_000, root.getInt("iterations"))
        assertEquals("AAECAwQFBgcICQoLDA0ODw==", root.getString("salt"))
        assertEquals("AES/GCM/NoPadding", root.getString("cipher"))
        assertEquals("AAECAwQFBgcICQoL", root.getString("iv"))
        assertEquals(
            "cEX00EhnW59MR8OCpf1u7alYuOP/NrBI+7ePxUg9y0Ulg/" +
                "bRfdvdo2ud1uJ9IE7TwY4oEsF3fqjOYTJFqlVp5oB1DON1EmW/",
            root.getString("ciphertext"),
        )
        assertEquals(
            plainBackup,
            EncryptedBackupCrypto.decrypt(envelope, password),
        )
    }

    @Test fun roundTripAndPasswordNeverInEnvelope() {
        val envelope = EncryptedBackupCrypto.encrypt(plainBackup, password)
        assertTrue(EncryptedBackupFormat.isEncrypted(envelope))
        assertFalse(
            "password must never be written into the backup",
            envelope.contains(String(password)),
        )
        assertFalse(
            "plaintext must not be readable in the envelope",
            envelope.contains("exportedAt"),
        )
        assertEquals(
            plainBackup,
            EncryptedBackupCrypto.decrypt(envelope, password),
        )
        // Two exports of the same backup differ (random salt + IV).
        val again = EncryptedBackupCrypto.encrypt(plainBackup, password)
        assertFalse(envelope == again)
        assertEquals(
            plainBackup,
            EncryptedBackupCrypto.decrypt(again, password),
        )
    }

    @Test fun unicodePasswordAndPlaintextRoundTrip() {
        val urduPassword = "میرا خفیہ پاس ورڈ ۱۲۳".toCharArray()
        val text = """{"version":2,"songs":[{"title":"نعت شریف"}]}"""
        val envelope = EncryptedBackupCrypto.encrypt(text, urduPassword)
        assertEquals(
            text,
            EncryptedBackupCrypto.decrypt(envelope, urduPassword),
        )
    }

    @Test fun wrongPasswordAndEmptyPasswordRejected() {
        val envelope = sharedEnvelope
        expectError(EncryptedBackupError.WRONG_PASSWORD_OR_TAMPERED) {
            EncryptedBackupCrypto.decrypt(
                envelope, "wrong horse battery staple".toCharArray(),
            )
        }
        expectError(EncryptedBackupError.WRONG_PASSWORD_OR_TAMPERED) {
            EncryptedBackupCrypto.decrypt(envelope, CharArray(0))
        }
    }

    @Test fun shortPasswordRefusedAtExport() {
        expectError(EncryptedBackupError.PASSWORD_TOO_SHORT) {
            EncryptedBackupCrypto.encrypt(
                plainBackup, "short".toCharArray(),
            )
        }
    }

    @Test fun tamperedCiphertextRejected() {
        val envelope = sharedEnvelope
        val root = JSONObject(envelope)
        val bytes = Base64.getDecoder().decode(root.getString("ciphertext"))
        bytes[0] = (bytes[0].toInt() xor 1).toByte()
        root.put(
            "ciphertext",
            Base64.getEncoder().encodeToString(bytes),
        )
        expectError(EncryptedBackupError.WRONG_PASSWORD_OR_TAMPERED) {
            EncryptedBackupCrypto.decrypt(root.toString(), password)
        }
    }

    @Test fun tamperedHeaderRejectedByAad() {
        // Salt, IV and iterations are authenticated: editing any of
        // them (while keeping the header well-formed) must fail the
        // tag, never silently decrypt under weaker parameters.
        val envelope = sharedEnvelope

        val saltRoot = JSONObject(envelope)
        val salt = Base64.getDecoder().decode(saltRoot.getString("salt"))
        salt[0] = (salt[0].toInt() xor 1).toByte()
        saltRoot.put("salt", Base64.getEncoder().encodeToString(salt))
        expectError(EncryptedBackupError.WRONG_PASSWORD_OR_TAMPERED) {
            EncryptedBackupCrypto.decrypt(saltRoot.toString(), password)
        }

        val ivRoot = JSONObject(envelope)
        val iv = Base64.getDecoder().decode(ivRoot.getString("iv"))
        iv[0] = (iv[0].toInt() xor 1).toByte()
        ivRoot.put("iv", Base64.getEncoder().encodeToString(iv))
        expectError(EncryptedBackupError.WRONG_PASSWORD_OR_TAMPERED) {
            EncryptedBackupCrypto.decrypt(ivRoot.toString(), password)
        }

        val iterRoot = JSONObject(envelope)
        iterRoot.put(
            "iterations",
            EncryptedBackupFormat.DEFAULT_ITERATIONS + 1,
        )
        expectError(EncryptedBackupError.WRONG_PASSWORD_OR_TAMPERED) {
            EncryptedBackupCrypto.decrypt(iterRoot.toString(), password)
        }
    }

    @Test fun headerValidationRejectsMalformedEnvelopes() {
        val envelope = sharedEnvelope
        fun mutated(mutate: (JSONObject) -> Unit): String {
            val root = JSONObject(envelope)
            mutate(root)
            return root.toString()
        }
        val malformed = listOf(
            "not json at all",
            "{}",
            mutated { it.remove("salt") },
            mutated { it.put("extra", "smuggled") },
            mutated { it.put("format", "something-else") },
            mutated { it.put("envelopeVersion", 0) },
            mutated { it.put("envelopeVersion", "1") },
            mutated { it.put("iterations", "310000") },
            mutated { it.put("iterations", 310_000.5) },
            // Downgrade below the floor, and CPU-burn above the cap.
            mutated {
                it.put(
                    "iterations",
                    EncryptedBackupFormat.MIN_ITERATIONS - 1,
                )
            },
            mutated {
                it.put(
                    "iterations",
                    EncryptedBackupFormat.MAX_ITERATIONS + 1,
                )
            },
            mutated { it.put("salt", "!!!not-base64!!!") },
            mutated {
                it.put(
                    "salt",
                    Base64.getEncoder().encodeToString(ByteArray(8)),
                )
            },
            mutated {
                it.put(
                    "iv",
                    Base64.getEncoder().encodeToString(ByteArray(16)),
                )
            },
            mutated {
                it.put(
                    "ciphertext",
                    Base64.getEncoder().encodeToString(ByteArray(16)),
                )
            },
            // Non-canonical base64 (padding stripped) is rejected.
            mutated {
                it.put(
                    "salt",
                    it.getString("salt").trimEnd('='),
                )
            },
        )
        for (bad in malformed) {
            expectError(EncryptedBackupError.MALFORMED) {
                EncryptedBackupFormat.parseHeader(bad)
            }
        }
    }

    @Test fun newerEnvelopeAndUnknownAlgorithmsAreUnsupported() {
        val envelope = sharedEnvelope
        fun mutated(mutate: (JSONObject) -> Unit): String {
            val root = JSONObject(envelope)
            mutate(root)
            return root.toString()
        }
        for (bad in listOf(
            mutated { it.put("envelopeVersion", 2) },
            mutated { it.put("kdf", "scrypt") },
            mutated { it.put("cipher", "AES/CBC/PKCS5Padding") },
        )) {
            expectError(EncryptedBackupError.UNSUPPORTED) {
                EncryptedBackupFormat.parseHeader(bad)
            }
        }
    }

    @Test fun plainBackupStillParsesAndIsNotEncrypted() {
        // Backward compatibility: yesterday's plain export imports
        // through the unchanged plain path, untouched by encryption.
        assertFalse(EncryptedBackupFormat.isEncrypted(plainBackup))
        val parsed = BackupFormat.parse(plainBackup)
        assertEquals(2, parsed.version)
        assertTrue(parsed.songs.isEmpty())
    }

    @Test fun encryptedEnvelopeRejectedByPlainParser() {
        // An older app (or the plain path) must refuse the envelope,
        // never half-import it as an empty backup: it has no
        // top-level "version" key for BackupFormat to accept.
        val envelope = sharedEnvelope
        try {
            BackupFormat.parse(envelope)
            fail("plain parser must reject an encrypted envelope")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test fun decryptedBackupImportsThroughPlainFormat() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 456L,
            songs = listOf(
                BackupSong(
                    videoId = "naat1",
                    title = "Naat Title",
                    uploader = "Reciter",
                    isFavourite = true,
                    category = "NAAT",
                ),
            ),
            libraries = listOf(BackupLibrary("Morning", listOf("naat1"))),
        )
        val envelope = EncryptedBackupCrypto.encrypt(
            BackupFormat.toJson(data), password,
        )
        val parsed = BackupFormat.parse(
            EncryptedBackupCrypto.decrypt(envelope, password),
        )
        assertEquals(data.songs, parsed.songs)
        assertEquals(data.libraries, parsed.libraries)
    }
}
