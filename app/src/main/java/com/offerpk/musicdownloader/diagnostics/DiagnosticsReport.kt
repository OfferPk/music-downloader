package com.offerpk.musicdownloader.diagnostics

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds the copyable diagnostics report (v2.45).
 *
 * Privacy rule, enforced here in one place: the report carries only
 * counts, sizes, version numbers and sanitized error text. It never
 * carries song titles, download links, file paths, account details
 * or tokens — callers pass counts/owners only, and [sanitize] scrubs
 * anything link-, path-, email- or secret-shaped out of error text
 * before it can reach the clipboard.
 */
object DiagnosticsReport {

    data class StorageLine(
        val bucket: String,
        val count: Int,
        val bytes: Long,
    )

    data class QueueCounts(
        val active: Int = 0,
        val queued: Int = 0,
        val done: Int = 0,
        val failed: Int = 0,
        val cancelled: Int = 0,
        /** Saved held-overflow links (v3.44), count only. */
        val heldSaved: Int = 0,
        /** Podcast queue work (v3.45), counts only. */
        val podcastDownloading: Int = 0,
        val podcastQueued: Int = 0,
        val podcastWaiting: Int = 0,
        val podcastFailed: Int = 0,
        /** Subscription checks (v3.46), counts only. */
        val subscriptionTotal: Int = 0,
        val subscriptionFailed: Int = 0,
        val subscriptionDue: Int = 0,
        val subscriptionNever: Int = 0,
    )

    data class ErrorEntry(
        val owner: String,
        val message: String,
        val details: String? = null,
        /** When it last happened (history entries); 0 = unknown. */
        val timestampMs: Long = 0L,
        /** How many times this same error repeated. */
        val count: Int = 1,
    )

    /**
     * Last AI daily-run status as an allowlist code (v3.76).
     * The stored status string itself never enters the
     * report: [aiLastStatusCode] maps it to one of these,
     * anything unrecognised is [OTHER], blank is [NONE].
     */
    enum class AiLastStatusCode {
        NONE, OFF, WAITING_WIFI, LOW_STORAGE,
        ENGINE_NOT_READY, DONE_TODAY, ALREADY_QUEUED,
        SEARCH_FAILED, NO_CANDIDATES, ADDED, WAITING,
        CHECKING, MIXED, OTHER,
    }

    /**
     * AI counts (v3.76), type-level only: Int / Boolean /
     * enum, no String field exists that could carry a key,
     * title, query or reason into the report.
     */
    /** Truthful key state (v4.32); never the key. */
    enum class AiKeyState { SAVED, UNREADABLE, MISSING }

    data class AiCounts(
        val dailyEnabled: Boolean = false,
        /** Key saved on the phone — the key itself never. */
        val keySaved: Boolean = false,
        val keyState: AiKeyState = AiKeyState.MISSING,
        val todayCount: Int = 0,
        val todayRemaining: Int = 0,
        val queued: Int = 0,
        val downloaded: Int = 0,
        val removed: Int = 0,
        val failed: Int = 0,
        val indexCacheEntries: Int = 0,
        val lastStatus: AiLastStatusCode = AiLastStatusCode.NONE,
    )

    /** Player state for radio, from the raw state number. */
    enum class RadioPlaybackState {
        IDLE, BUFFERING, READY, ENDED, UNKNOWN,
    }

    /** Declared stream codec, allowlist only (v3.76). */
    enum class RadioCodec {
        MP3, AAC, AAC_PLUS, OGG, OPUS, FLAC, HLS, UNKNOWN,
    }

    /**
     * Radio counts (v3.76), type-level only: Int / Boolean /
     * enum. No station name, url, uuid, tags or cache key
     * field exists; the declared bitrate is clamped to
     * 0..1024 kbps when the line is built.
     */
    data class RadioCounts(
        val active: Boolean = false,
        val state: RadioPlaybackState =
            RadioPlaybackState.UNKNOWN,
        val declaredBitrateKbps: Int = 0,
        val codec: RadioCodec = RadioCodec.UNKNOWN,
        /** Player error code number, null = no error. */
        val errorCode: Int? = null,
        val favourites: Int = 0,
        val cacheEntries: Int = 0,
        val cacheStations: Int = 0,
        /** Newest cache age in days; -1 = unknown. */
        val cacheAgeDays: Int = -1,
    )

    /**
     * Auto-backup status (v4.36), type-level only: enum
     * names, times and a folder-chosen flag. No folder
     * name, URI or path field exists, so none can leak
     * into the screen line or the copied report.
     */
    enum class AutoBackupFrequencyCode {
        OFF, DAILY, WEEKLY,
    }

    enum class AutoBackupStatusCode {
        NEVER, SUCCESS, FAILED, PERMISSION_LOST,
    }

    data class AutoBackupLine(
        val frequency: AutoBackupFrequencyCode =
            AutoBackupFrequencyCode.OFF,
        val status: AutoBackupStatusCode =
            AutoBackupStatusCode.NEVER,
        val folderChosen: Boolean = false,
        val lastSuccessAtMs: Long = 0L,
        val lastAttemptAtMs: Long = 0L,
        /** v4.37 prune counts; -1 = not recorded. */
        val prunedCount: Int = -1,
        val pruneFailedCount: Int = -1,
    )

    /** Allowlist parse of the stored frequency name. */
    fun autoBackupFrequencyCode(
        raw: String?,
    ): AutoBackupFrequencyCode =
        AutoBackupFrequencyCode.entries.firstOrNull {
            it.name == raw?.trim()?.uppercase(Locale.US)
        } ?: AutoBackupFrequencyCode.OFF

    /**
     * Allowlist parse of the stored status name.
     * v4.37: `SUCCESS:pruned=N,prune_failed=M` still
     * reads as SUCCESS (counts ride separately).
     */
    fun autoBackupStatusCode(
        raw: String?,
    ): AutoBackupStatusCode {
        val head = raw?.trim()?.uppercase(Locale.US)
            ?.substringBefore(':')
        return AutoBackupStatusCode.entries.firstOrNull {
            it.name == head
        } ?: AutoBackupStatusCode.NEVER
    }

    data class Input(
        val versionName: String,
        val versionCode: Long,
        val androidRelease: String,
        val androidSdk: Int,
        val engineReady: Boolean,
        /**
         * Engine still starting (v4.36): the report says
         * "checking", never a false "no", while init is
         * inside its grace window.
         */
        val engineChecking: Boolean = false,
        /** Auto-backup status line; path-free by type. */
        val autoBackup: AutoBackupLine? = null,
        val ytdlpVersion: String?,
        val librarySongCount: Int,
        val storage: List<StorageLine>,
        val deviceFreeBytes: Long?,
        val deviceTotalBytes: Long?,
        val queue: QueueCounts,
        val activeOwners: List<String>,
        val errors: List<ErrorEntry>,
        /** Download health score (v2.89); codes/counts only. */
        val health: DownloadHealth.Result? = null,
        /**
         * Last save rescue / publish failure (R1, v3.52):
         * engine/kind/freeMB/time only, already path-free;
         * sanitized again here before it can be copied.
         */
        val saveRecord: String? = null,
        /** Cache size/limit (v3.73); numbers only. */
        val cacheBytes: Long? = null,
        val cacheLimitBytes: Long = 0L,
        /** DB integrity: ok / problem / unknown only. */
        val dbIntegrity: String? = null,
        /** Snapshot recovery code + time; no ids/titles. */
        val snapshotRecoveryCode: String? = null,
        val snapshotRecoveryAtMs: Long = 0L,
        /** AI counts (v3.76); numbers/flags/code only. */
        val ai: AiCounts? = null,
        /** Radio counts (v3.76); numbers/flags/code only. */
        val radio: RadioCounts? = null,
        /** When this snapshot was taken (v3.81); 0 = unknown. */
        val generatedAtMs: Long = 0L,
        /** IANA zone id for generatedAtMs; blank = phone zone. */
        val generatedZoneId: String = "",
    )

    const val MAX_ERRORS = 5
    private const val MAX_ERROR_CHARS = 280

    private val KNOWN_OWNERS = setOf(
        "youtube", "facebook", "tiktok", "instagram", "web", "podcast",
        // v3.89: handled backup-export failures record a
        // fixed code under this owner; never a path/URI.
        "backup",
    )

    private val KNOWN_BUCKETS = setOf(
        "library", "tiktok", "video", "partial",
        "quarantine", "orphan_temp", "cache", "other",
    )

    private val KNOWN_RECOVERY_CODES = setOf(
        "backup_recovered_blank",
        "backup_recovered_checksum_mismatch",
        "backup_recovered_undecodable",
        "snapshot_unusable_blank",
        "snapshot_unusable_checksum_mismatch",
        "snapshot_unusable_undecodable",
    )

    /** Count queue jobs by status name (DownloadQueue.JobStatus). */
    fun queueCounts(
        statusNames: List<String>,
        heldSaved: Int = 0,
        podcastDownloading: Int = 0,
        podcastQueued: Int = 0,
        podcastWaiting: Int = 0,
        podcastFailed: Int = 0,
        subscriptionTotal: Int = 0,
        subscriptionFailed: Int = 0,
        subscriptionDue: Int = 0,
        subscriptionNever: Int = 0,
    ): QueueCounts {
        fun count(name: String) = statusNames.count { it == name }
        return QueueCounts(
            active = count("ACTIVE"),
            queued = count("QUEUED"),
            done = count("DONE"),
            failed = count("FAILED"),
            cancelled = count("CANCELLED"),
            heldSaved = heldSaved.coerceAtLeast(0),
            podcastDownloading = podcastDownloading.coerceAtLeast(0),
            podcastQueued = podcastQueued.coerceAtLeast(0),
            podcastWaiting = podcastWaiting.coerceAtLeast(0),
            podcastFailed = podcastFailed.coerceAtLeast(0),
            subscriptionTotal = subscriptionTotal
                .coerceAtLeast(0),
            subscriptionFailed = subscriptionFailed
                .coerceIn(0, subscriptionTotal.coerceAtLeast(0)),
            subscriptionDue = subscriptionDue
                .coerceIn(0, subscriptionTotal.coerceAtLeast(0)),
            subscriptionNever = subscriptionNever
                .coerceIn(0, subscriptionTotal.coerceAtLeast(0)),
        )
    }

    /** Only known engine names survive; anything else is "other". */
    fun safeOwner(owner: String): String =
        owner.trim().lowercase(Locale.US)
            .takeIf { it in KNOWN_OWNERS } ?: "other"

    /**
     * Map a stored AI last-status to its allowlist code.
     * Known shapes: the plain gate words, the batch words
     * (added_<n> / waiting_<n> / checking_<n> /
     * mixed_q<q>_w<w>_c<c>), each optionally suffixed with
     * a section (_SONGS / _NAAT / _QAWWALI). Anything else —
     * including poisoned text — is [AiLastStatusCode.OTHER]
     * and the raw text is dropped here, never reported.
     */
    fun aiLastStatusCode(raw: String?): AiLastStatusCode {
        var code = raw.orEmpty().trim().lowercase(Locale.US)
        if (code.isBlank()) return AiLastStatusCode.NONE
        for (suffix in listOf("_songs", "_naat", "_qawwali")) {
            if (code.endsWith(suffix)) {
                code = code.dropLast(suffix.length)
                break
            }
        }
        return when {
            code == "off" -> AiLastStatusCode.OFF
            code == "waiting_wifi" ->
                AiLastStatusCode.WAITING_WIFI
            code == "low_storage" ->
                AiLastStatusCode.LOW_STORAGE
            code == "engine_not_ready" ->
                AiLastStatusCode.ENGINE_NOT_READY
            code == "done_today" ->
                AiLastStatusCode.DONE_TODAY
            code == "already_queued" ->
                AiLastStatusCode.ALREADY_QUEUED
            code == "search_failed" ->
                AiLastStatusCode.SEARCH_FAILED
            code == "no_candidates" ->
                AiLastStatusCode.NO_CANDIDATES
            Regex("""added_\d{1,3}""").matches(code) ->
                AiLastStatusCode.ADDED
            Regex("""waiting_\d{1,3}""").matches(code) ->
                AiLastStatusCode.WAITING
            Regex("""checking_\d{1,3}""").matches(code) ->
                AiLastStatusCode.CHECKING
            Regex("""mixed_q\d{1,3}_w\d{1,3}_c\d{1,3}""")
                .matches(code) -> AiLastStatusCode.MIXED
            else -> AiLastStatusCode.OTHER
        }
    }

    /**
     * Raw player state number to its code: 1 idle,
     * 2 buffering, 3 ready, 4 ended (Player.STATE_*);
     * anything else is UNKNOWN.
     */
    fun radioPlaybackState(
        playerState: Int,
    ): RadioPlaybackState = when (playerState) {
        1 -> RadioPlaybackState.IDLE
        2 -> RadioPlaybackState.BUFFERING
        3 -> RadioPlaybackState.READY
        4 -> RadioPlaybackState.ENDED
        else -> RadioPlaybackState.UNKNOWN
    }

    /**
     * Declared codec to the allowlist. Directory spellings
     * only; anything else — including poisoned text — is
     * UNKNOWN and the raw text is dropped here.
     */
    fun radioCodec(raw: String?): RadioCodec =
        when (raw.orEmpty().trim().lowercase(Locale.US)) {
            "mp3" -> RadioCodec.MP3
            "aac" -> RadioCodec.AAC
            "aac+", "aacp", "he-aac", "heaac" ->
                RadioCodec.AAC_PLUS
            "ogg", "vorbis" -> RadioCodec.OGG
            "opus" -> RadioCodec.OPUS
            "flac" -> RadioCodec.FLAC
            "hls" -> RadioCodec.HLS
            else -> RadioCodec.UNKNOWN
        }

    /**
     * Scrub error text for the clipboard: links, emails, file paths,
     * token/secret assignments, long secret-shaped strings and long
     * digit runs (phone/account numbers) are removed, whitespace is
     * collapsed, and the result is truncated.
     */
    fun sanitize(text: String, maxChars: Int = MAX_ERROR_CHARS): String {
        // Cookie material first (v3.31): headers, session
        // assignments, Netscape lines, --cookies path.
        // Pre-cap (v3.90): a huge raw log must not run
        // every scrub regex over megabytes on the way to
        // a 500-char entry; anything past the cap is
        // dropped before it can leak or stall.
        var out = SecretScrub.scrub(text.take(8_192))
        // v3.73 title/key holes: a Destination line or a
        // title/track/song assignment names the user's own
        // music, and dotted key shapes slip past the long
        // contiguous-secret rule below.
        out = Regex("""(?im)^.*\bDestination:.*$""")
            .replace(out, "[path removed]")
        out = Regex("""(?i)\b(?:title|track|song)\s*[:=]\s*[^,;|]+""")
            .replace(out, "title=[removed]")
        // More private shapes (v3.94): artist/album/channel/
        // query/search/handle assignments, @handles, dotted
        // phone numbers and a bare 11-char video id.
        out = Regex(
            """(?i)\b(?:artist|album|playlist|channel|query|""" +
                """search|handle|uploader)\s*[:=]\s*[^,;|]+""",
        ).replace(out, "detail=[removed]")
        out = Regex("""(?<![\w.])@[A-Za-z0-9_.]{3,30}\b""")
            .replace(out, "[handle removed]")
        out = Regex("""(?<![0-9])\d{4}[.\- ]\d{3}[.\- ]\d{4}(?![0-9])""")
            .replace(out, "[number removed]")
        out = Regex(
            """AIza[0-9A-Za-z_\-]{35}|AQ\.[0-9A-Za-z_\-]{10,}""" +
                """|sk-(?:proj-)?[0-9A-Za-z_\-]{20,}""" +
                """|eyJ[0-9A-Za-z_\-]+\.[0-9A-Za-z_\-]+\.[0-9A-Za-z_\-]+""",
        ).replace(out, "[token removed]")
        out = Regex("""(?i)\b(?:https?|ftp)://\S+""")
            .replace(out, "[link removed]")
        out = Regex("""(?i)\bwww\.\S+""").replace(out, "[link removed]")
        // Bare-domain YouTube links (v3.78): no scheme, so the
        // rules above miss them, but the path still carries the
        // video id. A path is required, so a plain mention of
        // the site name in ordinary words survives.
        out = Regex(
            """(?i)\b(?:m\.|music\.|www\.)?""" +
                """(?:youtube\.com|youtube-nocookie\.com)/\S+""" +
                """|\byoutu\.be/\S+""",
        ).replace(out, "[link removed]")
        // Bare-domain link with path/query (v3.91):
        // facebook.com/watch?v=... has no scheme, so
        // the rules above missed it and the query id
        // leaked. A path or query is required, so an
        // ordinary mention ("version 3.90 failed",
        // "example.com is down") survives.
        out = Regex(
            """(?i)\b[a-z0-9-]+(?:\.[a-z0-9-]+)+""" +
                """(?:/[^\s"' ]*|\?[^\s"' ]+)""",
        ).replace(out, "[link removed]")
        // yt-dlp extractor line (v3.78): "[youtube] <11-char
        // id>: ..." names the exact video. Keep the extractor
        // tag (useful, not private), drop only the id. The
        // 11-char + colon shape keeps ordinary words after the
        // tag ("[youtube] Extracting URL: ...") intact.
        out = Regex(
            """(?i)(\[youtube(?::[a-z]+)?\])\s*""" +
                """[A-Za-z0-9_\-]{11}\s*:""",
        ).replace(out) { "${it.groupValues[1]} [id removed]:" }
        // IPv4 address, optional port (v3.78): a LAN/public
        // address in an error names the user's network. Each
        // octet is range-checked, so a dotted version or other
        // ordinary dotted number that is not a real address
        // (999.1.2.3, 2025.01.01) is left alone.
        out = Regex(
            """(?<![0-9.])((?:\d{1,3}\.){3}\d{1,3})""" +
                """(?::\d{1,5})?(?![0-9]|\.[0-9])""",
        ).replace(out) { match ->
            val isAddress = match.groupValues[1]
                .split('.')
                .all { (it.toIntOrNull() ?: 256) <= 255 }
            if (isAddress) "[address removed]" else match.value
        }
        out = Regex("""[\w.+-]+@[\w-]+\.[\w.-]+""")
            .replace(out, "[email removed]")
        out = Regex("""(?i)\bcontent://\S+""")
            .replace(out, "[link removed]")
        // IPv6 (v3.90), bracketed or bare; ordinary clock
        // times have too few groups to match.
        out = Regex(
            """\[[0-9a-fA-F:]{2,}\]""" +
                """|(?<![0-9a-fA-F:])(?:[0-9a-fA-F]{1,4}:){4,}""" +
                """[0-9a-fA-F]{1,4}(?![0-9a-fA-F:])""",
        ).replace(out, "[address removed]")
        out = Regex(
            """(?i)\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]+""" +
                """|\bgithub_pat_\S+|\bBearer\s+\S+""",
        ).replace(out, "[token removed]")
        out = Regex(
            """(?i)\b(x-goog-api-key|api[_-]?key|access[_-]?token|""" +
                """auth[_-]?token|""" +
                """token|password|passwd|secret|authorization|cookie)""" +
                """\s*[:=]\s*\S+""",
        ).replace(out) { "${it.groupValues[1]}=[removed]" }
        // Spaced unquoted path ending in a media file
        // (v3.91): /storage/.../Dil Diyan Gallan/track.mp3
        // used to leave the folder title behind. The
        // whole path, spaces included, is one unit;
        // the media extension anchors the end so
        // ordinary sentences survive.
        out = Regex(
            """(?i)(?:[A-Za-z]:\\|/)[^"'\n]*?""" +
                """\.(?:mp3|m4a|aac|ogg|opus|webm|mp4|mkv|""" +
                """part|flac|wav|json|m3u)\b""",
        ).replace(out, "[path removed]")
        // Unix and Windows file paths (they name the user's folders),
        // quoted paths first so a spaced file name goes with them,
        // then any leftover media file name on its own.
        out = Regex("""["'][^"']*/[^"']*["']""")
            .replace(out, "[path removed]")
        out = Regex("""[A-Za-z]:\\[^\s"']+""")
            .replace(out, "[path removed]")
        out = Regex("""(?:/[\w.\-]+){2,}""")
            .replace(out, "[path removed]")
        out = Regex(
            """(?i)\b[\w\-]+\.(?:mp3|m4a|aac|ogg|opus|webm|mp4|mkv|part|flac|wav|json|m3u)\b""",
        ).replace(out, "[file removed]")
        // Long secret-shaped strings and long digit runs.
        out = Regex("""\b[A-Za-z0-9_\-]{32,}\b""")
            .replace(out, "[removed]")
        out = Regex("""\+?\d[\d\s\-]{9,}\d""")
            .replace(out, "[number removed]")
        out = out.replace(Regex("""\s+"""), " ").trim()
        if (out.length > maxChars) {
            out = out.take(maxChars).trimEnd() + "…"
        }
        return out
    }

    /** Version strings keep only version-shaped characters. */
    fun safeVersion(version: String?): String? {
        val cleaned = version.orEmpty()
            .filter { it.isLetterOrDigit() || it in "._-+" }
            .take(40)
        return cleaned.ifBlank { null }
    }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1_000L -> "$safe B"
            safe < 1_000_000L ->
                "%.1f KB".format(Locale.US, safe / 1_000.0)
            safe < 1_000_000_000L ->
                "%.1f MB".format(Locale.US, safe / 1_000_000.0)
            else -> "%.2f GB".format(Locale.US, safe / 1_000_000_000.0)
        }
    }

    /**
     * Sanitized, de-duplicated, newest-first errors, capped.
     * Repeats of the same error merge into one entry whose count
     * sums them and whose time is the latest occurrence.
     */
    fun cleanErrors(
        errors: List<ErrorEntry>,
        nowMs: Long = Long.MAX_VALUE,
    ): List<ErrorEntry> {
        val merged = LinkedHashMap<String, ErrorEntry>()
        errors.map {
            ErrorEntry(
                owner = safeOwner(it.owner),
                message = sanitize(it.message),
                details = it.details?.let { d -> sanitize(d) }
                    ?.ifBlank { null },
                // Future stamps clamp to now (v3.81): a
                // wrong phone clock must not print a report
                // from tomorrow.
                timestampMs = it.timestampMs
                    .coerceIn(0L, nowMs.coerceAtLeast(0L)),
                count = it.count.coerceIn(1, 999),
            )
        }.filter { it.message.isNotBlank() || it.details != null }
            .forEach { entry ->
                val key = "${entry.owner}|${entry.message}|${entry.details}"
                val existing = merged[key]
                merged[key] = if (existing == null) {
                    entry
                } else {
                    existing.copy(
                        timestampMs = maxOf(
                            existing.timestampMs,
                            entry.timestampMs,
                        ),
                        count = (existing.count + entry.count)
                            .coerceAtMost(999),
                    )
                }
            }
        return merged.values
            .sortedByDescending { it.timestampMs }
            .take(MAX_ERRORS)
    }

    /** "2026-12-17 20:56" in the phone's timezone; "" when unknown. */
    fun formatErrorTime(timestampMs: Long): String {
        if (timestampMs <= 0L) return ""
        return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            .format(Date(timestampMs))
    }

    /** "2026-12-26 22:28:13 Asia/Karachi" or "" when unknown. */
    fun formatTimestamp(ms: Long, zoneId: String): String {
        if (ms <= 0L) return ""
        val zone = runCatching {
            java.util.TimeZone.getTimeZone(zoneId)
        }.getOrNull()?.takeIf { zoneId.isNotBlank() }
            ?: java.util.TimeZone.getDefault()
        val format = SimpleDateFormat(
            "yyyy-MM-dd HH:mm:ss", Locale.US,
        )
        format.timeZone = zone
        return format.format(Date(ms)) + " " + zone.id
    }

    fun build(input: Input): String {
        val lines = mutableListOf<String>()
        lines += "Music Downloader diagnostics"
        formatTimestamp(
            input.generatedAtMs, input.generatedZoneId,
        ).takeIf { it.isNotBlank() }?.let {
            lines += "Generated: $it"
        }
        val version = safeVersion(input.versionName) ?: "unknown"
        lines += "App: $version (${input.versionCode})"
        val release = safeVersion(input.androidRelease) ?: "unknown"
        lines += "Android: $release (SDK ${input.androidSdk})"
        lines += "Download engine ready: " + when {
            input.engineReady -> "yes"
            input.engineChecking -> "checking"
            else -> "no"
        }
        input.autoBackup?.let { backup ->
            // Status only (v4.36): frequency, last outcome
            // and times — never a folder name, URI or path.
            val lastSuccess = formatErrorTime(
                backup.lastSuccessAtMs,
            )
            val lastAttempt = formatErrorTime(
                backup.lastAttemptAtMs,
            )
            lines += "Auto backup: " +
                backup.frequency.name.lowercase(Locale.US) +
                "; folder " +
                (if (backup.folderChosen) {
                    "chosen"
                } else {
                    "not chosen"
                }) +
                "; status " +
                backup.status.name.lowercase(Locale.US) +
                "; last success " +
                lastSuccess.ifBlank { "never" } +
                "; last attempt " +
                lastAttempt.ifBlank { "never" } +
                if (backup.prunedCount >= 0) {
                    "; pruned " + backup.prunedCount +
                        ", prune failed " +
                        backup.pruneFailedCount
                            .coerceAtLeast(0)
                } else {
                    ""
                }
        }
        safeVersion(input.ytdlpVersion)?.let { lines += "yt-dlp: $it" }
        input.saveRecord?.takeIf { it.isNotBlank() }?.let {
            lines += "Last save event: " + sanitize(it)
        }
        lines += "Library songs: ${input.librarySongCount.coerceAtLeast(0)}"
        lines += ""
        lines += "Storage:"
        if (input.storage.isEmpty()) {
            lines += "- not scanned yet"
        } else {
            input.storage.forEach { line ->
                val bucket = line.bucket.trim().lowercase(Locale.US)
                    .takeIf { it in KNOWN_BUCKETS } ?: "other"
                lines += "- $bucket: ${line.count.coerceAtLeast(0)} file(s), " +
                    formatBytes(line.bytes)
            }
        }
        if (input.deviceFreeBytes != null &&
            input.deviceTotalBytes != null
        ) {
            lines += "- device free: ${formatBytes(input.deviceFreeBytes)}" +
                " of ${formatBytes(input.deviceTotalBytes)}"
        }
        input.cacheBytes?.let { rawCache ->
            val cache = rawCache.coerceAtLeast(0L)
            val limit = input.cacheLimitBytes
            if (limit > 0L) {
                val percent = (cache * 100L / limit)
                    .coerceIn(0L, 999L)
                val headroom = (limit - cache).coerceAtLeast(0L)
                val over = if (cache > limit) {
                    ", over limit by " +
                        formatBytes(cache - limit)
                } else {
                    ", headroom " + formatBytes(headroom)
                }
                lines += "- cache health: " + formatBytes(cache) +
                    " of " + formatBytes(limit) +
                    " limit ($percent%)" + over
            } else {
                lines += "- cache health: " + formatBytes(cache) +
                    ", limit unknown"
            }
        }
        input.dbIntegrity?.trim()?.lowercase(Locale.US)
            ?.takeIf { it in setOf("ok", "problem", "unknown") }
            ?.let { lines += "Library database: $it" }
        input.snapshotRecoveryCode?.trim()
            ?.takeIf { it in KNOWN_RECOVERY_CODES }
            ?.let { code ->
                val time = formatErrorTime(
                    input.snapshotRecoveryAtMs,
                )
                lines += "Last queue recovery: $code" +
                    if (time.isBlank()) "" else " ($time)"
            }
        lines += ""
        val q = input.queue
        lines += "Download queue: active ${q.active}, queued ${q.queued}, " +
            "done ${q.done}, failed ${q.failed}, cancelled ${q.cancelled}, " +
            "held-saved ${q.heldSaved.coerceAtLeast(0)}"
        lines += "Podcast queue: downloading " +
            "${q.podcastDownloading.coerceAtLeast(0)}, queued " +
            "${q.podcastQueued.coerceAtLeast(0)}, waiting " +
            "${q.podcastWaiting.coerceAtLeast(0)}, failed " +
            "${q.podcastFailed.coerceAtLeast(0)}"
        lines += "Podcast subscriptions: total " +
            "${q.subscriptionTotal.coerceAtLeast(0)}, failed " +
            "${q.subscriptionFailed.coerceAtLeast(0)}, due " +
            "${q.subscriptionDue.coerceAtLeast(0)}, never checked " +
            "${q.subscriptionNever.coerceAtLeast(0)}"
        val owners = input.activeOwners.map { safeOwner(it) }.distinct()
        lines += "Active engines: " +
            if (owners.isEmpty()) "none" else owners.joinToString(", ")
        input.ai?.let { ai ->
            fun n(value: Int) = value.coerceIn(0, 100_000)
            lines += ""
            lines += "AI daily songs: " +
                (if (ai.dailyEnabled) "on" else "off") +
                "; key state: " +
                when (ai.keyState) {
                    AiKeyState.SAVED -> "saved"
                    AiKeyState.UNREADABLE -> "unreadable"
                    AiKeyState.MISSING -> "missing"
                } +
                "; today ${n(ai.todayCount)}, remaining " +
                "${n(ai.todayRemaining)}"
            lines += "AI entries: queued ${n(ai.queued)}, " +
                "downloaded ${n(ai.downloaded)}, removed " +
                "${n(ai.removed)}, failed ${n(ai.failed)}; " +
                "index cache ${n(ai.indexCacheEntries)}; " +
                "last status " +
                ai.lastStatus.name.lowercase(Locale.US)
        }
        input.radio?.let { radio ->
            fun n(value: Int) = value.coerceIn(0, 100_000)
            val age = radio.cacheAgeDays
            lines += ""
            lines += "Radio: active " +
                (if (radio.active) "yes" else "no") +
                "; state " +
                radio.state.name.lowercase(Locale.US) +
                "; declared bitrate " +
                "${radio.declaredBitrateKbps.coerceIn(0, 1024)}" +
                " kbps; codec " + radio.codec.name +
                "; error code " +
                (radio.errorCode?.toString() ?: "none")
            lines += "Radio saved: favourites " +
                "${n(radio.favourites)}; cache entries " +
                "${n(radio.cacheEntries)}, stations " +
                "${n(radio.cacheStations)}, newest age " +
                if (age >= 0) {
                    "${age.coerceAtMost(100_000)} day(s)"
                } else {
                    "unknown"
                }
        }
        input.health?.let { health ->
            lines += ""
            lines += DownloadHealth.reportLines(health)
        }
        lines += ""
        lines += "Last errors:"
        val errors = cleanErrors(
            input.errors,
            nowMs = if (input.generatedAtMs > 0L) {
                input.generatedAtMs
            } else {
                Long.MAX_VALUE
            },
        )
        if (errors.isEmpty()) {
            lines += "- none"
        } else {
            errors.forEachIndexed { index, error ->
                val detail = error.details?.let { " — $it" }.orEmpty()
                val time = formatErrorTime(error.timestampMs)
                val meta = listOfNotNull(
                    time.ifBlank { null },
                    if (error.count > 1) "x${error.count}" else null,
                ).joinToString(", ")
                val metaText = if (meta.isBlank()) "" else " ($meta)"
                lines += "${index + 1}. [${error.owner}] " +
                    "${error.message}$detail$metaText"
            }
        }
        lines += ""
        lines += "No links, titles, file paths, account details " +
            "or tokens are included in this report."
        return lines.joinToString("\n")
    }
}

/**
 * Engine checking truth (v4.36): engineReady starts
 * false while Python/yt-dlp unpacks (a few seconds,
 * bounded retries with 2s/5s backoff after an update).
 * Calling that "not ready" and deducting the health
 * score in the first moments is a false verdict, so
 * inside [GRACE_MS] of the screen opening the engine
 * reads CHECKING and the health check is excluded
 * (null), exactly like an unmeasured storage scan.
 * Past the grace window a still-unready engine is the
 * honest NOT_READY and the score deducts as before.
 * A ready engine is READY at any elapsed time.
 */
object DiagnosticsEnginePolicy {

    /** Init unpack + bounded retries fit inside this. */
    const val GRACE_MS: Long = 30_000L

    enum class State { READY, CHECKING, NOT_READY }

    fun state(engineReady: Boolean, elapsedMs: Long): State =
        when {
            engineReady -> State.READY
            elapsedMs in 0 until GRACE_MS -> State.CHECKING
            else -> State.NOT_READY
        }

    /**
     * Health-score input: null while checking (excluded,
     * never guessed), the real boolean otherwise.
     */
    fun healthEngineReady(state: State): Boolean? =
        when (state) {
            State.READY -> true
            State.CHECKING -> null
            State.NOT_READY -> false
        }
}
