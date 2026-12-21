package com.offerpk.musicdownloader.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest
import java.util.Locale

/**
 * The one signing identity every published build must carry
 * (v3.47). CI pins this exact certificate digest on all three
 * APKs, and the update-proof job asserts it on device, so an
 * update can always install over the installed app and the
 * library survives. The key itself is never changed here —
 * this only reads and compares, and lets Diagnostics show
 * Chief the identity on his phone as screenshot proof after
 * the signed-differently error (his old install was signed
 * with a different key; a fresh install of a published build
 * carries this one).
 */
object SignerIdentity {

    /** SHA-256 of the committed app/debug.keystore certificate. */
    const val PINNED_CERT_SHA256: String =
        "facb0ba660db0ce70a9073d4dcbd5241a1d0f3d4a5930651309449c801c3b06a"

    /** True only when [digests] is exactly the pinned identity. */
    fun matchesPinned(digests: Set<String>): Boolean =
        digests.map { it.trim().lowercase(Locale.US) }.toSet() ==
            setOf(PINNED_CERT_SHA256)

    /** Short form for display, e.g. facb0ba6. */
    fun short(digest: String?): String =
        UpdateLogic.shortSignerDigest(digest)

    /**
     * Certificate digests of the installed app, read through
     * both PackageManager paths like the updater does (some
     * phones return no signingInfo for one of them).
     */
    fun installedDigests(context: Context): Set<String> {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val primary = digestsOf(
            runCatching {
                pm.getPackageInfo(context.packageName, flags)
            }.getOrNull(),
        )
        if (primary.isNotEmpty()) return primary
        return digestsOf(
            runCatching {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNATURES,
                )
            }.getOrNull(),
        )
    }

    private fun digestsOf(
        info: android.content.pm.PackageInfo?,
    ): Set<String> {
        if (info == null) return emptySet()
        @Suppress("DEPRECATION")
        val legacy = info.signatures
        val signatures =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners ?: legacy
            } else {
                legacy
            } ?: return emptySet()
        return signatures.map { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }
}
