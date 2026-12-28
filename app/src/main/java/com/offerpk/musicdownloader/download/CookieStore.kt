package com.offerpk.musicdownloader.download

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.UUID

/** Platforms whose login cookies the app can use (v3.31). */
enum class CookiePlatform {
    YOUTUBE, TIKTOK, FACEBOOK;

    /** Cookie domains that belong to this platform. */
    fun ownsDomain(domain: String): Boolean {
        val d = domain.trim().lowercase().removePrefix(".")
        return when (this) {
            // YouTube login cookies live on youtube.com and
            // google.com (SID/HSID family).
            YOUTUBE -> d == "youtube.com" ||
                d.endsWith(".youtube.com") ||
                d == "google.com" || d.endsWith(".google.com")
            TIKTOK -> d == "tiktok.com" ||
                d.endsWith(".tiktok.com")
            FACEBOOK -> d == "facebook.com" ||
                d.endsWith(".facebook.com") ||
                d == "fb.com" || d.endsWith(".fb.com")
        }
    }

    /** True when [url]'s host belongs to this platform. */
    fun ownsUrl(url: String): Boolean {
        // v4.06: real URI host; userinfo spoof
        // (youtube.com:443@evil) is not YouTube.
        val uri = runCatching { java.net.URI(url.trim()) }
            .getOrNull() ?: return false
        if (uri.userInfo != null) return false
        // Cookies only ever ride HTTPS (v4.08).
        if (!uri.scheme.equals("https", ignoreCase = true)) {
            return false
        }
        val host = uri.host?.lowercase()?.trimEnd('.')
            ?: return false
        if (host.isBlank()) return false
        return when (this) {
            YOUTUBE -> ownsDomain(host) || host == "youtu.be"
            TIKTOK -> ownsDomain(host)
            FACEBOOK -> ownsDomain(host) || host == "fb.watch"
        }
    }

    companion object {
        fun forUrl(url: String): CookiePlatform? =
            entries.firstOrNull { it.ownsUrl(url) }
    }
}

/**
 * What an imported cookies file contains — counts and
 * platform coverage ONLY. Cookie names/values are never
 * kept in this summary, never shown, never logged and
 * never put in diagnostics or backup (v3.31).
 */
data class CookieSummary(
    val total: Int,
    val expired: Int,
    /** Live (unexpired) cookie count per platform. */
    val liveByPlatform: Map<CookiePlatform, Int>,
    /** Soonest live expiry (epoch sec), 0 = none/session. */
    val soonestExpirySec: Long,
) {
    fun covers(platform: CookiePlatform): Boolean =
        (liveByPlatform[platform] ?: 0) > 0

    val anyLive: Boolean get() = liveByPlatform.values.any { it > 0 }

    companion object {
        val EMPTY = CookieSummary(0, 0, emptyMap(), 0L)
    }
}

/**
 * Optional user-imported login cookies (v3.31, P4).
 *
 * Why: YouTube bot-checks, age walls, TikTok/Facebook
 * login walls. The user may export a Netscape-format
 * cookies.txt from their own browser and import it here;
 * yt-dlp then presents those cookies (--cookies) exactly
 * like their browser would. Nothing is required — with
 * no file imported the app behaves exactly as before.
 *
 * Privacy rules, enforced here in one place:
 * - The file lives in noBackupFilesDir: app-private AND
 *   excluded from Android cloud backup (allowBackup is
 *   on for the library, so plain filesDir would have
 *   uploaded the cookies — that must never happen).
 * - It is never included in backup export, diagnostics,
 *   error history or logs; only [CookieSummary] counts
 *   ever leave this object.
 * - Cookies are only handed to yt-dlp for their own
 *   platform's URLs (a Facebook cookie is never sent to
 *   a YouTube/TikTok request and vice versa).
 * - Clear deletes the file at once (user's explicit tap).
 * - Import validates the Netscape shape and size before
 *   anything is stored; a malformed file changes nothing.
 */
class CookieStore(context: Context) {

    private val lock get() = sharedLock

    private val dir: File =
        File(context.noBackupFilesDir, "cookies")
    private val file: File get() = File(dir, "cookies.txt")

    /** Current summary; EMPTY when nothing is imported. */
    fun summary(nowSec: Long = System.currentTimeMillis() / 1000): CookieSummary {
        // v4.18: after Clear, a dying yt-dlp may write its
        // lease back; summary must sweep that resurrection
        // instead of reporting EMPTY over a live credential.
        // v4.22: sweep foreign leases even when the main
        // file exists — a dying process can write its lease
        // back after Clear/timeout, and that credential
        // copy must not linger just because cookies.txt is
        // present. Live leases are never touched.
        synchronized(lock) {
            dir.listFiles()?.forEach { candidate ->
                // v4.28: crash-import .tmp copies too.
                if ((candidate.name.startsWith("cookies-") &&
                        candidate.name.endsWith(".lease") &&
                        candidate.name !in liveLeases) ||
                    candidate.name.endsWith(".tmp")
                ) candidate.delete()
            }
        }
        val text = runCatching {
            if (file.isFile) file.readText() else null
        }.getOrNull() ?: return CookieSummary.EMPTY
        return parse(text, nowSec) ?: CookieSummary.EMPTY
    }

    fun hasCookiesFor(platform: CookiePlatform): Boolean =
        summary().covers(platform)

    /**
     * The cookies file to pass to yt-dlp for [url], or
     * null when nothing is imported or the imported file
     * holds no live cookie for that URL's platform.
     */
    fun fileForUrl(url: String): File? = synchronized(lock) {
        sweepOldLeases()
        // v4.12: leases from a previous process are dead
        // credentials — first use in this process sweeps
        // every lease not created by this process.
        sweepForeignLeases()
        val platform = CookiePlatform.forUrl(url) ?: return null
        if (!file.isFile) return null
        if (!summary().covers(platform)) return null
        // v4.05: yt-dlp receives only this platform's lines,
        // never the whole imported browser file.
        val text = runCatching { file.readText() }
            .getOrNull() ?: return null
        val filtered = filterForPlatform(text, platform)
        if (filtered.isBlank()) return null
        runCatching {
            dir.mkdirs()
            // Unique lease per invocation (v4.09): parallel
            // yt-dlp processes never share/overwrite one path,
            // and a cleared cookie cannot resurrect into the
            // deterministic file the UI reads as empty.
            val out = File(
                dir,
                leaseFileName(
                    platform, UUID.randomUUID().toString(),
                ),
            )
            out.writeText(filtered)
            out.setReadable(true, true)
            out.setWritable(true, true)
            liveLeases.add(out.name)
            // v4.33: capture platform + store generation
            // so release can merge yt-dlp's rotated lines
            // back only into the same import they came
            // from — never after a Clear/re-import.
            leaseMeta[out.name] = LeaseMeta(
                platform, storeGeneration,
            )
            out
        }.getOrNull()
    }

    /**
     * Import from a user-picked document. Returns the new
     * summary, or null when the file is not a usable
     * Netscape cookies file (nothing is stored then, and
     * any previous import stays untouched).
     */
    fun importFrom(
        context: Context,
        uri: Uri,
    ): CookieSummary? {
        // v4.30: the provider read + parse run WITHOUT
        // the shared lock (a slow document provider used
        // to block every download's cookie lease and the
        // UI thread that called this). Only the final
        // store is locked. A Clear landing during the
        // read bumps the generation and wins: the import
        // the user just cleared away is not resurrected.
        val generationAtStart = synchronized(lock) {
            importGeneration
        }
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(MAX_BYTES + 1)
                var read = 0
                while (read < buffer.size) {
                    val n = input.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                buffer.copyOf(read)
            }
        }.getOrNull() ?: return null
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        val text = runCatching { String(bytes, Charsets.UTF_8) }
            .getOrNull() ?: return null
        val summary = parse(
            text, System.currentTimeMillis() / 1000,
        ) ?: return null
        if (summary.total == 0 || !summary.anyLive) {
            return null
        }
        val storedText = storedImportText(
            text, System.currentTimeMillis() / 1000,
        ) ?: return null
        val storedSummary = parse(
            storedText, System.currentTimeMillis() / 1000,
        ) ?: return null
        // Write beside, then rename over: a crash mid-import
        // never leaves a half-written cookies file behind.
        return synchronized(lock) {
          if (generationAtStart != importGeneration) {
            return null
          }
          runCatching {
            dir.mkdirs()
            val tmp = File.createTempFile(
                "cookies-", ".tmp", dir,
            )
            tmp.writeText(storedText)
            tmp.setReadable(true, true)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(file)) {
                tmp.delete()
                return null
            }
            file.setReadable(true, true)
            file.setWritable(true, true)
            // Old platform-filtered copies must not survive a
            // replacement import (v4.08 credential truth).
            // v4.13: live leases from the old account are
            // invalidated too; a running process writing
            // its jar back is swept as foreign next use.
            // v4.33: the store generation moves too, so a
            // lease from the old account can never merge
            // its rotated lines into the new import.
            storeGeneration++
            liveLeases.clear()
            leaseMeta.clear()
            foreignSwept = false
            dir.listFiles()?.forEach { candidate ->
                if (candidate.name.startsWith("cookies-") &&
                    candidate.name != file.name
                ) {
                    candidate.delete()
                }
            }
            storedSummary
          }.getOrNull()
        }
    }

    private fun sweepForeignLeases() {
        // v4.13: every use, not once. Live leases are
        // tracked under the shared lock, so any other
        // lease is previous-process, cleared, replaced,
        // or written back after release.
        foreignSwept = true
        dir.listFiles()?.forEach { candidate ->
            if (candidate.name.startsWith("cookies-") &&
                candidate.name.endsWith(".lease") &&
                candidate.name !in liveLeases
            ) {
                candidate.delete()
            }
            // v4.17: crash mid-import tmp credential sweep;
            // import runs under the lock, so a tmp seen
            // here is foreign/dead.
            if (candidate.name.startsWith("cookies-") &&
                candidate.name.endsWith(".tmp")
            ) {
                candidate.delete()
            }
        }
    }

    /**
     * Release one lease after its process finished
     * (v4.33): yt-dlp rewrites the jar it was handed, so
     * the lease file may hold rotated session lines the
     * main store does not. Those lines merge back —
     * through the same shape/platform/google-name/
     * expiry checks as an import, deduped by identity —
     * only when this lease is still live and the store
     * generation it was cut from is still current. A
     * Clear or re-import in between means the rotated
     * lines belong to a credential the user replaced,
     * and they are dropped, never resurrected. The
     * lease file is deleted either way, as before.
     */
    fun releaseLease(file: File?) {
        if (file == null) return
        synchronized(lock) {
            val wasLive = liveLeases.remove(file.name)
            val meta = leaseMeta.remove(file.name)
            if (file.name.startsWith("cookies-") &&
                file.name.endsWith(".lease")
            ) {
                if (wasLive && meta != null &&
                    meta.generation == storeGeneration &&
                    platformFromLeaseFileName(file.name) ==
                    meta.platform
                ) {
                    runCatching { mergeLeaseBack(file, meta) }
                }
                file.delete()
            }
        }
    }

    /** Caller holds [lock]; lease file deleted by caller. */
    private fun mergeLeaseBack(lease: File, meta: LeaseMeta) {
        if (!lease.isFile || !file.isFile) return
        val mainText = runCatching { file.readText() }
            .getOrNull() ?: return
        val leaseText = runCatching { lease.readText() }
            .getOrNull() ?: return
        val merged = mergeLeaseLines(
            mainText = mainText,
            leaseText = leaseText,
            platform = meta.platform,
            leaseGeneration = meta.generation,
            currentGeneration = storeGeneration,
            nowSec = System.currentTimeMillis() / 1000,
        ) ?: return
        // Write beside, then rename over, like import: a
        // crash mid-merge never leaves a half-written
        // store. The tmp name matches the sweep pattern,
        // and the shared lock is held throughout.
        dir.mkdirs()
        val tmp = File.createTempFile("cookies-", ".tmp", dir)
        try {
            tmp.writeText(merged)
            tmp.setReadable(true, true)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(file)) {
                tmp.delete()
                return
            }
            file.setReadable(true, true)
            file.setWritable(true, true)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun sweepOldLeases(
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val cutoff = nowMs - LEASE_MAX_AGE_MS
        dir.listFiles()?.forEach { candidate ->
            if (candidate.name.startsWith("cookies-") &&
                candidate.name.endsWith(".lease") &&
                candidate.name !in liveLeases &&
                candidate.lastModified() in 1 until cutoff
            ) {
                candidate.delete()
            }
        }
    }

    /** Delete the imported cookies at once. True if gone. */
    fun clear(): Boolean = synchronized(lock) {
        // v4.30: an import still reading its document
        // must not store after this clear.
        importGeneration++
        // v4.33: a lease cut before this clear must not
        // merge its rotated lines back afterwards.
        storeGeneration++
        // v4.12: a running yt-dlp may write its jar back
        // after Clear; forgetting live leases lets the
        // next sweep delete that resurrection.
        liveLeases.clear()
        leaseMeta.clear()
        foreignSwept = false
        var gone = !file.exists() || file.delete()
        dir.listFiles()?.forEach { candidate ->
            if (candidate.name == "cookies.txt.tmp" ||
                candidate.name.startsWith("cookies-")
            ) {
                if (candidate.exists() &&
                    !candidate.delete()
                ) {
                    gone = false
                }
            }
        }
        gone && !file.exists() &&
            dir.listFiles().orEmpty().none {
                it.name.startsWith("cookies-")
            }
    }

    /** What a live lease was cut from (v4.33). */
    data class LeaseMeta(
        val platform: CookiePlatform,
        val generation: Long,
    )

    companion object {
        private val sharedLock = Any()
        private val liveLeases = mutableSetOf<String>()
        // v4.33 lease platform + generation, by file name.
        private val leaseMeta = mutableMapOf<String, LeaseMeta>()
        // v4.30 clear-vs-import generation (see importFrom).
        private var importGeneration = 0L
        // v4.33 store generation: moves on Clear and on
        // every successful import store, so a lease cut
        // from an older store can never merge back.
        private var storeGeneration = 0L
        @Volatile
        private var foreignSwept = false

        /** A real browser export is a few KB; cap hard. */
        const val MAX_BYTES = 512 * 1024
        const val MAX_LINES = 4_000
        const val LEASE_MAX_AGE_MS = 30L * 60 * 1000

        fun leaseFileName(
            platform: CookiePlatform,
            unique: String,
        ): String = "cookies-" +
            platform.name.lowercase() + "-" +
            unique.filter { it.isLetterOrDigit() || it == '-' } +
            ".lease"

        /** Platform named by a lease file name, if any. */
        fun platformFromLeaseFileName(
            name: String,
        ): CookiePlatform? {
            if (!name.startsWith("cookies-") ||
                !name.endsWith(".lease")
            ) {
                return null
            }
            val token = name.removePrefix("cookies-")
                .substringBefore('-')
            return CookiePlatform.entries.firstOrNull {
                it.name.lowercase() == token
            }
        }

        /**
         * Lease merge-back (v4.33), pure: the rotated
         * lines yt-dlp wrote into its lease jar, folded
         * into the main store. A lease line is accepted
         * only through the exact import checks —
         * [lineShapeAllowed], the lease's own platform
         * (cross-platform lines never merge), the
         * google.com name allowlist inside
         * [lineAllowedForPlatform], and live expiry.
         * Accepted lines win over the same dedupe
         * identity in the store; new identities append;
         * every other store line is kept untouched.
         * Returns the merged store text, or null when
         * nothing may be written: the store generation
         * moved since the lease was cut (Clear/re-import
         * — the old credential must not resurrect), no
         * lease line passes, or the result would exceed
         * the import size cap.
         */
        fun mergeLeaseLines(
            mainText: String,
            leaseText: String,
            platform: CookiePlatform,
            leaseGeneration: Long,
            currentGeneration: Long,
            nowSec: Long,
        ): String? {
            if (leaseGeneration != currentGeneration) {
                return null
            }
            val leaseLines = normalizeImportText(leaseText)
                .lineSequence().toList()
            if (leaseLines.size > MAX_LINES) return null
            val accepted = mutableListOf<String>()
            for (rawLine in leaseLines) {
                val line = rawLine.trim()
                if (line.isEmpty() ||
                    (line.startsWith("#") &&
                        !line.startsWith("#HttpOnly_"))
                ) {
                    continue
                }
                val data = line.removePrefix("#HttpOnly_")
                val fields = data.split("\t")
                if (!lineShapeAllowed(fields)) continue
                val expiry = fields[4].trim().toLongOrNull()
                    ?: continue
                if (expiry in 1..nowSec) continue
                if (!lineAllowedForPlatform(
                        fields[0].trim(),
                        fields[5].trim(),
                        platform,
                    )
                ) {
                    continue
                }
                accepted += line
            }
            if (accepted.isEmpty()) return null
            val mainLines = normalizeImportText(mainText)
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
            // Identical jar written back: nothing to do,
            // and no pointless reorder of the store.
            if (accepted.all { it in mainLines }) return null
            val merged = dedupeCookieLines(
                mainLines + accepted,
            ).joinToString("\n") + "\n"
            if (merged.toByteArray(Charsets.UTF_8).size >
                MAX_BYTES
            ) {
                return null
            }
            return merged
        }

        /**
         * Import data-minimization (v4.09): store only live
         * lines for the three supported platforms. Bank,
         * email and other browser cookies never persist.
         */
        // google.com name allowlist (v4.10): only the
        // YouTube login family may ride; Gmail/Drive and
        // every other google.com cookie stays out.
        private val GOOGLE_COOKIE_NAMES = setOf(
            "SID", "HSID", "SSID", "APISID", "SAPISID",
            "SIDCC", "LOGIN_INFO",
        )

        fun googleCookieNameAllowed(name: String): Boolean {
            val clean = name.trim()
            return clean in GOOGLE_COOKIE_NAMES ||
                // v4.18 exact family only; a substring match
                // let __Secure-XYZPSIDevil ride along.
                Regex(
                    "__Secure-[13]P(SID|APISID)(CC|TS)?",
                ).matches(clean)
        }

        /**
         * Cookie shape truth (v4.11): a `__Secure-` or
         * `__Host-` cookie only exists in a secure context,
         * so secure=FALSE lines with those prefixes are
         * forged/downgraded and drop. `__Host-` additionally
         * means host-only (no leading dot, flag FALSE) and
         * path exactly "/". Negative expiry is malformed,
         * never "live". Ordinary cookies are untouched.
         */
        fun lineShapeAllowed(fields: List<String>): Boolean {
            // v4.23: exact Netscape shape — an 8-field line
            // yt-dlp drops must not claim "live" here.
            if (fields.size != 7) return false
            val domain = fields[0].trim()
            val flag = fields[1].trim()
            val path = fields[2].trim()
            val secure = fields[3].trim()
            val expiry = fields[4].trim().toLongOrNull()
                ?: return false
            if (expiry < 0L) return false
            val name = fields[5]
            val value = fields[6]
            // v4.24: shape truth — an empty/space-only
            // value or a non-RFC-token name yt-dlp cannot
            // send is not a live login. The stored line is
            // judged exactly as written (no trim truth
            // split). Control characters in any field
            // drop only this line; the rest stays usable.
            // A value may contain '=' and inner spaces.
            if (name.isEmpty() || name != name.trim() ||
                value.isBlank() ||
                name.any { ch ->
                    !(ch.isLetterOrDigit() ||
                        ch in "!#$%&'*+-.^_`|~")
                } ||
                fields.any { field ->
                    field.any {
                        it.code < 32 || it.code == 127
                    }
                }
            ) {
                return false
            }
            // v4.19: every kept login cookie must be secure.
            // yt-dlp honours this flag, so secure=FALSE could
            // ride a plaintext hop even though the app itself
            // forbids cleartext.
            if (!secure.equals("TRUE", ignoreCase = true)) {
                return false
            }
            // Domain-flag consistency + absolute path.
            val flagTrue = flag.equals("TRUE", ignoreCase = true)
            if (!flagTrue &&
                !flag.equals("FALSE", ignoreCase = true)
            ) {
                return false
            }
            if (flagTrue != domain.startsWith(".")) return false
            if (!path.startsWith("/")) return false
            if (domain.isBlank() || "." !in domain) return false
            if (name.startsWith("__Host-")) {
                if (domain.startsWith(".")) return false
                if (flag.equals("TRUE", ignoreCase = true)) {
                    return false
                }
                if (path != "/") return false
            }
            return true
        }

        /** One Netscape line may be kept for [platform]. */
        fun lineAllowedForPlatform(
            domain: String,
            name: String,
            platform: CookiePlatform,
        ): Boolean {
            if (!platform.ownsDomain(domain)) return false
            val d = domain.trim().lowercase().removePrefix(".")
            val google = d == "google.com" ||
                d.endsWith(".google.com")
            return !google || googleCookieNameAllowed(name)
        }

        /**
         * Duplicate identity (domain,path,name,hostOnly)
         * keeps only the last line (v4.23) — summary,
         * stored file and yt-dlp must agree on one value.
         */
        fun dedupeCookieLines(lines: List<String>): List<String> {
            val byIdentity = LinkedHashMap<String, String>()
            val headers = mutableListOf<String>()
            for (line in lines) {
                val data = line.removePrefix("#HttpOnly_")
                if (line.startsWith("#") &&
                    !line.startsWith("#HttpOnly_")
                ) {
                    headers += line
                    continue
                }
                val fields = data.split("\t")
                if (fields.size != 7) continue
                val identity = listOf(
                    fields[0].trim().lowercase(),
                    fields[2].trim(),
                    fields[5].trim(),
                    fields[1].trim().uppercase(),
                ).joinToString("|")
                byIdentity.remove(identity)
                byIdentity[identity] = line
            }
            return headers + byIdentity.values
        }

        fun storedImportText(
            text: String,
            nowSec: Long,
        ): String? {
            val kept = mutableListOf(
                "# Netscape HTTP Cookie File",
            )
            for (rawLine in normalizeImportText(text)
                .lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() ||
                    (line.startsWith("#") &&
                        !line.startsWith("#HttpOnly_"))
                ) {
                    continue
                }
                val data = line.removePrefix("#HttpOnly_")
                val fields = data.split("\t")
                if (fields.size < 7) continue
                if (!lineShapeAllowed(fields)) continue
                val domain = fields[0].trim()
                val expiry = fields[4].trim().toLongOrNull()
                    ?: continue
                if (expiry in 1..nowSec) continue
                val name = fields[5].trim()
                if (CookiePlatform.entries.any {
                        lineAllowedForPlatform(domain, name, it)
                    }
                ) {
                    kept += line // v4.20 trimmed: yt-dlp parser agrees with summary
                }
            }
            val deduped = dedupeCookieLines(kept)
            return if (deduped.size > 1) {
                deduped.joinToString("\n") + "\n"
            } else {
                null
            }
        }

        /**
         * v4.05: only [platform] cookie lines, header kept.
         * Other domains never reach yt-dlp.
         */
        fun filterForPlatform(
            text: String,
            platform: CookiePlatform,
            nowSec: Long = System.currentTimeMillis() / 1000L,
        ): String {
            val kept = mutableListOf<String>()
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("#") &&
                    !line.startsWith("#HttpOnly_")
                ) {
                    kept += line // v4.20 trimmed: yt-dlp parser agrees with summary
                    continue
                }
                val data = line.removePrefix("#HttpOnly_")
                val fields = data.split("\t")
                if (!lineShapeAllowed(fields)) continue
                val domain = fields.firstOrNull()
                    ?.trim().orEmpty()
                // v4.10: expired lines drop here too, not
                // only at import; google.com is name-gated.
                val expiry = fields.getOrNull(4)?.trim()
                    ?.toLongOrNull()
                if (expiry != null && expiry in 1..nowSec) {
                    continue
                }
                val name = fields.getOrNull(5)?.trim().orEmpty()
                if (lineAllowedForPlatform(
                        domain, name, platform,
                    )
                ) {
                    kept += line // v4.20 trimmed: yt-dlp parser agrees with summary
                }
            }
            val deduped = dedupeCookieLines(kept)
            return if (deduped.any {
                    !it.trim().startsWith("#") ||
                        it.trim().startsWith("#HttpOnly_")
                }
            ) {
                deduped.joinToString("\n") + "\n"
            } else {
                ""
            }
        }

        /**
         * Parse a Netscape cookies.txt into a counts-only
         * summary, or null when it is not that format.
         * Data lines are tab-separated:
         * domain, flag, path, secure, expiry, name, value.
         * Names/values are read only to count the line and
         * are never retained.
         */
        /** v4.17: Windows exports arrive CRLF + BOM. */
        fun normalizeImportText(text: String): String =
            text.removePrefix("\uFEFF")
                .replace("\r\n", "\n")
                .replace('\r', '\n')

        /**
         * v4.25: coverage truth — a cookie only counts
         * live for a platform when its domain scope and
         * path would actually be sent to that platform's
         * target host. An accounts.google.com host-only
         * SID or a path=/accounts line never reaches
         * www.youtube.com/watch, so it must not claim
         * "YouTube cookies active" or suppress the
         * cookie hint. Counts only; names/values stay
         * inside this object.
         */
        fun scopeMatchesTarget(
            domain: String,
            path: String,
            platform: CookiePlatform,
        ): Boolean {
            val target = when (platform) {
                CookiePlatform.YOUTUBE -> "www.youtube.com"
                CookiePlatform.TIKTOK -> "www.tiktok.com"
                CookiePlatform.FACEBOOK -> "www.facebook.com"
            }
            val hostOnly = !domain.trim().startsWith(".")
            val d = domain.trim().lowercase()
                .removePrefix(".").trimEnd('.')
            val domainOk = when {
                hostOnly -> d == target
                target == d || target.endsWith(".$d") -> true
                // Google account family on the parent
                // domain is the YouTube login cookie set.
                platform == CookiePlatform.YOUTUBE &&
                    d == "google.com" -> true
                else -> false
            }
            if (!domainOk) return false
            val p = path.ifBlank { "/" }
            return p == "/" ||
                (platform == CookiePlatform.YOUTUBE &&
                    p == "/watch")
        }

        fun parse(rawText: String, nowSec: Long): CookieSummary? {
            val text = normalizeImportText(rawText)
            // v4.24: one control-character line drops alone
            // (lineShapeAllowed); it no longer rejects the
            // whole file and every good login with it. A
            // mostly-malformed file still fails below.
            val lines = text.lineSequence().take(MAX_LINES + 1).toList()
            if (lines.size > MAX_LINES) return null
            var total = 0
            var expired = 0
            var malformed = 0
            var soonest = 0L
            val live = mutableMapOf<CookiePlatform, Int>()
            for (rawLine in lines) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                // "#HttpOnly_" lines are real cookies; other
                // #-lines are comments/header.
                val data = when {
                    line.startsWith("#HttpOnly_") ->
                        line.removePrefix("#HttpOnly_")
                    line.startsWith("#") -> continue
                    else -> line
                }
                val fields = data.split("\t")
                if (fields.size != 7) {
                    malformed++
                    continue
                }
                val domain = fields[0].trim()
                val expiry = fields[4].trim().toLongOrNull()
                if (domain.isBlank() || "." !in domain ||
                    expiry == null || fields[5].isBlank() ||
                    !lineShapeAllowed(fields)
                ) {
                    malformed++
                    continue
                }
                total++
                // Expiry 0 = session cookie: live for now.
                if (expiry in 1..nowSec) {
                    expired++
                    continue
                }
                // v4.10: a Gmail cookie must not claim
                // YouTube coverage in the summary either.
                val platform = CookiePlatform.entries
                    .firstOrNull {
                        lineAllowedForPlatform(
                            domain, fields[5].trim(), it,
                        ) && scopeMatchesTarget(
                            domain, fields[2].trim(), it,
                        )
                    }
                if (platform != null) {
                    live[platform] =
                        (live[platform] ?: 0) + 1
                    // v4.26: soonest expiry counts only a
                    // cookie that would actually be sent;
                    // an unrelated domain must not raise a
                    // false re-import warning. Date only.
                    if (expiry > 0L &&
                        (soonest == 0L || expiry < soonest)
                    ) {
                        soonest = expiry
                    }
                }
            }
            // A file that is mostly malformed is not a
            // cookies file the user meant to import.
            if (total == 0 || malformed > total) return null
            return CookieSummary(total, expired, live, soonest)
        }

    }
}
