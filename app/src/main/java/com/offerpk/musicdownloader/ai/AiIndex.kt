package com.offerpk.musicdownloader.ai

import android.content.Context
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * GitHub AI index (v3.64): a public metadata-only list in
 * the repo (name, artist, source search, category, score,
 * date). Copyright audio is NEVER in the repo — the app
 * fetches the index, caches it on the phone so the list
 * works offline, and audio downloads on the phone through
 * the normal engine only when the user taps Download.
 *
 * Categories stay separate: each Library section shows only
 * its own index entries. Deleting an index entry writes a
 * local tombstone, so it never returns even after the next
 * fetch. The user's own liked list is never uploaded.
 */
data class AiIndexEntry(
    val name: String,
    val artist: String,
    val source: String,
    val category: ContentCategory,
    val score: Int,
    val date: String,
) {
    val key: String get() = keyOf(name, artist, category)

    companion object {
        /**
         * Normalized identity (v3.80): punctuation, extra
         * spaces and feat./ft. variants of the same song
         * share one tombstone, so a deleted entry cannot
         * return wearing slightly different spelling.
         */
        fun keyOf(
            name: String,
            artist: String,
            category: ContentCategory,
        ): String =
            // v4.23: tombstone-variant identity — a deleted
            // "Dil" must not return as "Dil (Slowed Reverb)",
            // "Dil Piano Version" or artist "X - Topic".
            "${category.name}|" +
                (AiGeminiIdeasPolicy.noiseOnlyTitleKey(name)
                    ?: AiGeminiIdeasPolicy
                        .tombstoneTitleKey(name, artist)
                        .ifBlank { normalize(name) }) + "|" +
                AiGeminiIdeasPolicy.canonicalSourceKey(artist)
                    .ifBlank { normalize(artist) }

        /** v4.15-v4.22 key, still honoured for old tombstones. */
        fun v415KeyOf(
            name: String,
            artist: String,
            category: ContentCategory,
        ): String = "${category.name}|${normalize(name)}|" +
            normalize(artist)

        /**
         * v3.80-v4.14 key, still honoured so tombstones
         * stored before Urdu folding keep blocking.
         */
        fun previousKeyOf(
            name: String,
            artist: String,
            category: ContentCategory,
        ): String = "${category.name}|${normalizePrevious(name)}|" +
            normalizePrevious(artist)

        /** Pre-v3.80 key, still honoured for old tombstones. */
        fun legacyKeyOf(
            name: String,
            artist: String,
            category: ContentCategory,
        ): String = "${category.name}|${name.trim().lowercase()}|" +
            artist.trim().lowercase()

        /**
         * v4.15: same Urdu/Arabic folding + upload-noise
         * stripping as the AI tombstone, so a deleted
         * index entry cannot return with Arabic spelling
         * or an "(Official)" suffix.
         */
        internal fun normalize(raw: String): String =
            AiGeminiIdeasPolicy.normalizeKey(
                raw.replace(
                    Regex("(?i)\\b(feat|ft|featuring)\\b.*$"),
                    "",
                ),
            ).ifBlank { normalizePrevious(raw) }

        internal fun normalizePrevious(raw: String): String =
            java.text.Normalizer.normalize(
                raw, java.text.Normalizer.Form.NFKC,
            ).lowercase()
                .replace(Regex("\\b(feat|ft|featuring)\\b.*$"), "")
                .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
                .trim().replace(Regex("\\s+"), " ")
    }
}

object AiIndexPolicy {

    /** Overall fetch deadline (v4.32), all hops + body. */
    const val FETCH_DEADLINE_MS = 20_000L

    /**
     * Automatic-fetch cache lifetime (v4.39): opening
     * Library / AI Downloads used to refetch the public
     * index every time. An automatic fetch now serves
     * the cached metadata while it is younger than this;
     * a manual refresh always bypasses the TTL. Metadata
     * only either way — taste never leaves the phone.
     */
    const val AUTO_CACHE_TTL_MS = 6L * 60L * 60L * 1000L

    /**
     * May an automatic fetch serve the cache instead of
     * the network? Fresh = a real mtime, not in the
     * future, younger than [AUTO_CACHE_TTL_MS]. Clock
     * skew is safe both ways: a future mtime (clock set
     * back, restored file) is stale, so one refetch
     * rewrites it instead of pinning the cache fresh
     * forever; an absent/zero mtime is stale. Manual
     * refresh is never served from TTL.
     */
    fun autoCacheFresh(
        cacheModifiedMs: Long,
        nowMs: Long,
        manual: Boolean,
    ): Boolean {
        if (manual) return false
        if (cacheModifiedMs <= 0L) return false
        if (cacheModifiedMs > nowMs) return false
        return nowMs - cacheModifiedMs < AUTO_CACHE_TTL_MS
    }

    /** Remaining ms until [deadlineMs]; 0 when expired. */
    fun remainingMs(deadlineMs: Long, nowMs: Long): Long =
        (deadlineMs - nowMs).coerceAtLeast(0L)

    /** Socket timeout capped by the remaining deadline. */
    fun cappedTimeoutMs(
        capMs: Int,
        deadlineMs: Long,
        nowMs: Long,
    ): Int = minOf(
        capMs.toLong(), remainingMs(deadlineMs, nowMs),
    ).coerceAtLeast(1L).toInt()

    const val INDEX_URL =
        "https://raw.githubusercontent.com/OfferPk/" +
            "music-downloader/main/ai-index.json"

    fun parse(text: String): List<AiIndexEntry> {
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: return emptyList()
        val array = root.optJSONArray("entries") ?: JSONArray()
        return buildList {
            // v3.80 scan cap: hostile/huge index stops here.
            for (i in 0 until minOf(array.length(), 2000)) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                val artist = obj.optString("artist").trim()
                val source = obj.optString("source").trim()
                    .ifBlank { "$name $artist".trim() }
                if (name.isBlank() || source.isBlank()) continue
                // Strict (v3.70 Boundary): unknown category
                // drops the index row, never reads as Songs.
                val category = ContentCategory.parseStrict(
                    obj.optString("category"),
                ) ?: continue
                add(
                    AiIndexEntry(
                        name = name.take(160),
                        artist = artist.take(120),
                        source = source.take(160),
                        category = category,
                        score = obj.optInt("score").coerceIn(0, 100),
                        date = obj.optString("date").trim().take(20),
                    ),
                )
            }
        }.distinctBy { it.key }
            .sortedWith(
                compareByDescending<AiIndexEntry> { it.score }
                    .thenByDescending { it.date },
            )
    }

    /** Cache schema (v3.70): entries must be an array. */
    internal fun isValidCacheSchema(text: String): Boolean {
        val root = runCatching { JSONObject(text) }
            .getOrNull() ?: return false
        return root.optJSONArray("entries") != null
    }

    /** Deleted-keys schema (v3.70): keys array of strings. */
    internal fun isValidDeletedSchema(text: String): Boolean {
        val root = runCatching { JSONObject(text) }
            .getOrNull() ?: return false
        val array = root.optJSONArray("keys") ?: return false
        for (i in 0 until array.length()) {
            if (array.opt(i) !is String) return false
        }
        return true
    }

    /** Deleted-key retention cap (v4.24, was 20,000). */
    const val MAX_DELETED_KEYS = 100_000
    private const val MAX_DELETED_SCAN = 120_000
    private const val MAX_DELETED_KEY_CHARS = 1_024

    /**
     * Retention when the cap is hit (v4.24): newest keys
     * per category first, then newest overall — file
     * order alone used to evict whichever category sat
     * at the end, and its deleted songs returned.
     */
    internal fun retainDeletedKeys(
        keys: List<String>,
        max: Int = MAX_DELETED_KEYS,
    ): Set<String> {
        if (max <= 0) return emptySet()
        // Repeated delete moves the key to newest.
        val unique = keys.asReversed().distinct()
            .asReversed()
        if (unique.size <= max) return unique.toSet()
        val groups = unique.withIndex()
            .groupBy { it.value.substringBefore("|") }
        val quota = (max / groups.size).coerceAtLeast(1)
        val keep = mutableSetOf<Int>()
        groups.values.forEach { rows ->
            rows.takeLast(quota).forEach { keep += it.index }
        }
        if (keep.size < max) {
            unique.indices.reversed()
                .filter { it !in keep }
                .take(max - keep.size)
                .forEach { keep += it }
        }
        return unique.filterIndexed { i, _ -> i in keep }
            .toSet()
    }

    fun parseDeletedKeys(text: String): Set<String> =
        runCatching {
            val array = JSONObject(text).optJSONArray("keys")
                ?: JSONArray()
            val keys = buildList {
                // Bounded scan; an over-long key drops
                // whole instead of truncating into a key
                // that can never match (v4.24).
                // Scan the newest tail, not the oldest
                // head, when a hostile/huge file exceeds
                // the bounded scan (v4.24).
                val scanStart = maxOf(
                    0, array.length() - MAX_DELETED_SCAN,
                )
                for (i in scanStart until array.length()) {
                    array.optString(i).trim()
                        .takeIf {
                            it.isNotBlank() &&
                                it.length <=
                                MAX_DELETED_KEY_CHARS
                        }
                        ?.let { add(it) }
                }
            }
            retainDeletedKeys(keys)
        }.getOrDefault(emptySet())

    fun deletedKeysJson(keys: Set<String>): String =
        JSONObject().put(
            "keys",
            JSONArray().apply {
                // Retention applies on write too, in
                // chronological survivor order (v4.24).
                retainDeletedKeys(keys.toList())
                    .forEach { put(it) }
            },
        ).toString()

    /**
     * Stated-category truth (v3.71): an index row is only
     * directly visible/downloadable in its stated section
     * when its own name/artist/source carry explicit
     * evidence of that same category. A row stated SONGS
     * whose text says naat, or with no category evidence
     * at all (unknown — never Songs by default), is held
     * for Review instead; see [reviewEntries].
     */
    fun statedCategoryConfirmed(entry: AiIndexEntry): Boolean =
        ContentCategoryClassifier.classifyForAi(
            entry.name, entry.artist, entry.source,
        ) == entry.category

    /**
     * Search-result identity for an index pick (v4.12):
     * the result must actually BE the index song — name
     * tokens in its title and artist evidence in its
     * artist or title — never merely the first result
     * that passes the common gate.
     */
    fun matchesEntry(
        entry: AiIndexEntry,
        resultTitle: String,
        resultArtist: String,
    ): Boolean {
        val nameKey = AiGeminiIdeasPolicy
            .normalizeKey(entry.name)
        val titleKey = AiGeminiIdeasPolicy
            .normalizeKey(resultTitle)
        if (nameKey.isBlank() || titleKey.isBlank()) {
            return false
        }
        val titleTokens = titleKey.split(' ')
            .filter { it.length >= 2 }
        val nameHit = AiGeminiIdeasPolicy
            .tokenBoundaryContains(titleKey, nameKey) ||
            // v4.18: reverse match needs real coverage; a
            // one-word generic result is not the index song.
            (titleTokens.size >= 2 &&
                AiGeminiIdeasPolicy.tokenBoundaryContains(
                    nameKey, titleKey,
                ))
        if (!nameHit) return false
        val artistKey = AiGeminiIdeasPolicy
            .normalizeKey(entry.artist)
        if (artistKey.isBlank()) return true
        return AiGeminiIdeasPolicy.artistEvidenceMatch(
            artistKey,
            AiGeminiIdeasPolicy.normalizeKey(resultArtist),
        ) || AiGeminiIdeasPolicy.tokenBoundaryContains(
            titleKey, artistKey,
        )
    }

    /** One category only, tombstones never return. */
    fun visible(
        entries: List<AiIndexEntry>,
        category: ContentCategory,
        deletedKeys: Set<String>,
        tombstones: List<AiTombstone> = emptyList(),
    ): List<AiIndexEntry> = entries.filter {
        it.category == category && !isDeleted(it, deletedKeys) &&
            // v4.27: an AI-section removal also hides the
            // Index row; the two delete doors agree.
            !AiGeminiIdeasPolicy.isTombstoned(
                it.name, it.artist, 0L, tombstones, category,
            ) &&
            statedCategoryConfirmed(it)
    }

    /** New normalized or legacy tombstone both block (v3.80). */
    fun isDeleted(
        entry: AiIndexEntry,
        deletedKeys: Set<String>,
    ): Boolean = entry.key in deletedKeys ||
        AiIndexEntry.v415KeyOf(
            entry.name, entry.artist, entry.category,
        ) in deletedKeys ||
        AiIndexEntry.previousKeyOf(
            entry.name, entry.artist, entry.category,
        ) in deletedKeys ||
        AiIndexEntry.legacyKeyOf(
            entry.name, entry.artist, entry.category,
        ) in deletedKeys ||
        // v4.24: an old noise-only tombstone ("Live")
        // blocks its variant ("Cover") for the same
        // category + canonical artist.
        (AiGeminiIdeasPolicy.isNoiseOnlyTitle(entry.name) &&
            deletedKeys.any { key ->
                val parts = key.split("|")
                parts.size >= 3 &&
                    parts[0] == entry.category.name &&
                    AiGeminiIdeasPolicy.isNoiseOnlyTitle(
                        parts[1],
                    ) &&
                    AiGeminiIdeasPolicy.canonicalSourceKey(
                        parts.drop(2).joinToString("|"),
                    ) == AiGeminiIdeasPolicy
                        .canonicalSourceKey(entry.artist)
            })

    /**
     * Index rows for [category] held for Review (v3.71):
     * stated for this section but explicit evidence says
     * another category, or there is no evidence at all.
     * Tombstoned rows never return here either.
     */
    fun reviewEntries(
        entries: List<AiIndexEntry>,
        category: ContentCategory,
        deletedKeys: Set<String>,
        tombstones: List<AiTombstone> = emptyList(),
    ): List<AiIndexEntry> = entries.filter {
        it.category == category && !isDeleted(it, deletedKeys) &&
            !AiGeminiIdeasPolicy.isTombstoned(
                it.name, it.artist, 0L, tombstones, category,
            ) &&
            !statedCategoryConfirmed(it)
    }

    /** One parsed deleted key: category|title|artist. */
    data class ParsedDeletedKey(
        val category: ContentCategory,
        val titleKey: String,
        val artistKey: String,
    )

    /**
     * Parse a stored deleted key (v4.34). The artist part
     * may itself contain '|', so only the first two
     * separators split. An unknown category parses as
     * null — never as Songs — and such a key is left
     * untouched by unblock matching.
     */
    fun parseDeletedKey(key: String): ParsedDeletedKey? {
        val first = key.indexOf('|')
        if (first <= 0) return null
        val second = key.indexOf('|', first + 1)
        if (second < 0) return null
        val category = ContentCategory.parseStrict(
            key.substring(0, first),
        ) ?: return null
        return ParsedDeletedKey(
            category = category,
            titleKey = key.substring(first + 1, second),
            artistKey = key.substring(second + 1),
        )
    }

    /**
     * Does this deleted key belong to [stone] (v4.34)?
     * The key's stored title/artist go through the same
     * [AiGeminiIdeasPolicy.tombstoneMatches] rule that
     * blocks candidates, so every key form delete() wrote
     * (current, v4.15, previous, legacy) is recognised.
     * Deleted keys carry no duration, so duration never
     * vetoes here: the key blocks its index row at any
     * duration, and leaving it would keep the row hidden
     * after a claimed unblock. A scoped stone only claims
     * its own category's keys; a legacy stone claims
     * matching keys in every category, which is exactly
     * what its confirm wording promises.
     */
    fun deletedKeyMatchesTombstone(
        key: String,
        stone: AiTombstone,
    ): Boolean {
        val parsed = parseDeletedKey(key) ?: return false
        // Cheap scope gate before the full match: a scoped
        // stone can never claim another section's key.
        if (stone.category != null &&
            stone.category != parsed.category
        ) {
            return false
        }
        // Blank-title key form of a symbol-only delete:
        // keyOf stores "" where the tombstone stores the
        // "__symbol__" bucket, so tombstoneMatches (which
        // needs a title) cannot see it. Artist + scope
        // still have to agree.
        if (parsed.titleKey.isBlank() &&
            stone.titleKey == "__symbol__"
        ) {
            return AiGeminiIdeasPolicy.artistKeysMatch(
                stone.artistKey, parsed.artistKey,
            ) || AiGeminiIdeasPolicy.artistKeysMatch(
                AiGeminiIdeasPolicy
                    .canonicalSourceKey(stone.artistKey),
                AiGeminiIdeasPolicy
                    .canonicalSourceKey(parsed.artistKey),
            )
        }
        return AiGeminiIdeasPolicy.tombstoneMatches(
            stone,
            parsed.titleKey,
            parsed.artistKey,
            durationSec = 0L,
            category = parsed.category,
        )
    }

    /**
     * Deleted keys left after allowing [stones] back
     * (v4.34): every key matching any of the stones goes,
     * everything else — other songs, other sections,
     * unparseable keys — stays exactly as stored.
     */
    fun withoutDeletedKeysFor(
        deletedKeys: Set<String>,
        stones: List<AiTombstone>,
    ): Set<String> {
        if (stones.isEmpty() || deletedKeys.isEmpty()) {
            return deletedKeys
        }
        return deletedKeys.filterNot { key ->
            stones.any { stone ->
                deletedKeyMatchesTombstone(key, stone)
            }
        }.toSet()
    }

    /**
     * Orphan deleted keys (v4.35): parseable keys no
     * tombstone claims. The key alone still blocks its
     * Index row, but the AI door is open — the song can
     * return as a fresh AI pick. Purging such a key would
     * open BOTH doors, so it is never done; the honest
     * repair is backfill (below). Unparseable keys (no
     * known category) are excluded: their section cannot
     * be known, so they stay exactly as stored.
     */
    fun orphanDeletedKeys(
        deletedKeys: Set<String>,
        tombstones: List<AiTombstone>,
        category: ContentCategory? = null,
    ): Set<String> = deletedKeys.filter { key ->
        val parsed = parseDeletedKey(key)
            ?: return@filter false
        if (category != null &&
            parsed.category != category
        ) {
            return@filter false
        }
        tombstones.none { stone ->
            deletedKeyMatchesTombstone(key, stone)
        }
    }.toSet()

    /**
     * Tombstones to backfill for orphan keys (v4.35): one
     * scoped stone per distinct song, built from the
     * key's own stored title/artist through the same
     * [AiGeminiIdeasPolicy.tombstoneFor] a delete writes
     * today, so both doors block the same song again.
     * The four key forms one delete writes collapse by
     * tombstone identity into one stone. A blank title
     * key is the symbol-only form and backfills into the
     * "__symbol__" bucket, never a blank stone. Nothing
     * is removed here and no key is ever purged; after
     * backfill each stone appears in the tombstone list,
     * where the user can still allow that one song back.
     * Deterministic order: category, title, artist.
     */
    fun backfillTombstones(
        deletedKeys: Set<String>,
        tombstones: List<AiTombstone>,
        category: ContentCategory? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): List<AiTombstone> {
        val orphans = orphanDeletedKeys(
            deletedKeys, tombstones, category,
        )
        val stones = orphans.mapNotNull { key ->
            val parsed = parseDeletedKey(key)
                ?: return@mapNotNull null
            if (parsed.titleKey.isBlank()) {
                AiTombstone(
                    titleKey = "__symbol__",
                    artistKey = AiGeminiIdeasPolicy
                        .canonicalSourceKey(parsed.artistKey)
                        .ifBlank { parsed.artistKey },
                    durationSec = 0L,
                    atMs = nowMs,
                    category = parsed.category,
                )
            } else {
                AiGeminiIdeasPolicy.tombstoneFor(
                    parsed.titleKey,
                    parsed.artistKey,
                    0L,
                    parsed.category,
                ).copy(atMs = nowMs)
            }
        }.filter { it.titleKey.isNotBlank() }
        return stones
            .distinctBy {
                AiGeminiIdeasPolicy.tombstoneIdentity(it)
            }
            .sortedWith(
                compareBy<AiTombstone> {
                    it.category?.name ?: ""
                }.thenBy { it.titleKey }
                    .thenBy { it.artistKey },
            )
    }
}

/**
 * Missing-download offer exclusion by videoId (v4.35).
 * A backup row with a blank title can never match a
 * tombstone (tombstones carry no videoId, and a blank
 * title matches nothing), so a song the user removed as
 * an AI song could be offered back in bulk. The records
 * that DO carry the videoId decide instead: a REMOVED
 * entry the user removed (cleanup-removed never counts —
 * cleanup carries no dislike) in the same section, or a
 * dismissed Review row for that videoId in that section
 * (or unscoped). Nothing is guessed from the title.
 */
object AiRemovedVideoPolicy {

    fun isUserRemoved(
        videoId: String,
        category: ContentCategory,
        removedUserKeys: Set<Pair<String, ContentCategory>>,
        dismissedReviewIds: Collection<String>,
    ): Boolean {
        val id = videoId.trim()
        if (id.isBlank()) return false
        if ((id to category) in removedUserKeys) {
            return true
        }
        return id in dismissedReviewIds ||
            "$id|${category.name}" in dismissedReviewIds
    }

    /**
     * Honest label for a missing row (v4.35): its title,
     * else its uploader, else its videoId — never blank,
     * never an invented song name.
     */
    fun label(
        title: String,
        uploader: String,
        videoId: String,
    ): String = title.trim().ifBlank { uploader.trim() }
        .ifBlank { videoId.trim() }
}

/**
 * Deleted-keys migration (v3.70): tombstones are taste, so
 * they belong in noBackupFilesDir like every other AI
 * store — the old filesDir copy was eligible for Android
 * cloud backup. Copy-verify first: the merged keys are
 * written to the new home through the vault and read back;
 * only after that verify are the old backup-eligible copies
 * (main, bak, temps, quarantines, recovery note) removed.
 * A corrupt legacy file is preserved as a quarantine in the
 * new phone-only home before its old copies are removed.
 * If anything fails, the legacy copy stays and the caller
 * keeps reading it — tombstones are never lost to migrate.
 */
internal object AiIndexDeletedMigration {

    /** True when no legacy copy remains (or none existed). */
    fun migrate(legacy: File, target: File): Boolean {
        val legacyDir = legacy.parentFile ?: return false
        val related = legacyDir.listFiles { _, name ->
            name == legacy.name ||
                name.startsWith(legacy.name + ".")
        }?.toList().orEmpty()
        if (related.isEmpty()) return true
        val targetDir = target.parentFile ?: return false
        targetDir.mkdirs()

        val legacyText = runCatching {
            if (legacy.isFile) legacy.let { AiVault.readBoundedText(it, AiVault.MAX_STORE_BYTES) } else null
        }.getOrNull()
        val legacyKeys = legacyText
            ?.takeIf { AiIndexPolicy.isValidDeletedSchema(it) }
            ?.let { AiIndexPolicy.parseDeletedKeys(it) }
        if (legacyKeys != null) {
            val targetText = AiVault.read(
                target, AiIndexPolicy::isValidDeletedSchema,
            )
            val merged = legacyKeys +
                (targetText?.let {
                    AiIndexPolicy.parseDeletedKeys(it)
                } ?: emptySet())
            val written = AiVault.writeResult(
                target,
                AiIndexPolicy.deletedKeysJson(merged),
                AiIndexPolicy::isValidDeletedSchema,
            )
            if (!written.ok) return false
            val readBack = AiVault.read(
                target, AiIndexPolicy::isValidDeletedSchema,
            )?.let { AiIndexPolicy.parseDeletedKeys(it) }
            val retained = AiIndexPolicy
                .retainDeletedKeys(merged.toList())
            if (readBack == null ||
                !readBack.containsAll(retained)
            ) {
                return false
            }
            // Older quarantines may hold keys the merged set
            // no longer has: preserve them phone-only too.
            if (!preserveRelated(legacy, related, targetDir)) {
                return false
            }
        } else {
            // Corrupt/unreadable legacy bytes: preserve them
            // in the phone-only home before removing the
            // backup-eligible copies. Also preserve a valid
            // legacy bak's keys if one exists.
            val bak = File(legacyDir, legacy.name + ".bak")
            val bakText = runCatching {
                if (bak.isFile) bak.let { AiVault.readBoundedText(it, AiVault.MAX_STORE_BYTES) } else null
            }.getOrNull()
            val bakKeys = bakText
                ?.takeIf { AiIndexPolicy.isValidDeletedSchema(it) }
                ?.let { AiIndexPolicy.parseDeletedKeys(it) }
            if (bakKeys != null) {
                val targetText = AiVault.read(
                    target, AiIndexPolicy::isValidDeletedSchema,
                )
                val merged = bakKeys +
                    (targetText?.let {
                        AiIndexPolicy.parseDeletedKeys(it)
                    } ?: emptySet())
                val written = AiVault.writeResult(
                    target,
                    AiIndexPolicy.deletedKeysJson(merged),
                    AiIndexPolicy::isValidDeletedSchema,
                )
                if (!written.ok) return false
            }
            if (!preserveRelated(
                    legacy, related, targetDir,
                    includeMainAndBak = true,
                )
            ) {
                return false
            }
        }
        // Verified in the phone-only home: now, and only
        // now, remove the backup-eligible duplicates.
        related.forEach { runCatching { it.delete() } }
        return related.none { it.exists() }
    }

    /**
     * Copy legacy side files (quarantines; optionally the
     * main/bak too) into the phone-only home, verified by
     * size. Temps and the recovery note carry no keys and
     * are not preserved.
     */
    private fun preserveRelated(
        legacy: File,
        related: List<File>,
        targetDir: File,
        includeMainAndBak: Boolean = false,
    ): Boolean {
        for (old in related) {
            if (!old.isFile) continue
            val isMainOrBak = old.name == legacy.name ||
                old.name == legacy.name + ".bak"
            if (isMainOrBak && !includeMainAndBak) continue
            if (old.name.contains(".tmp") ||
                old.name == legacy.name + ".recovery"
            ) {
                continue
            }
            val aside = File(
                targetDir,
                old.name + ".legacy-" +
                    java.util.UUID.randomUUID().toString(),
            )
            // v3.97: an oversize legacy side file is not
            // read into memory; returning false keeps the
            // legacy copy in place, never deleted.
            if (old.length() > AiVault.MAX_STORE_BYTES) {
                return false
            }
            val copied = runCatching {
                AiVault.writeAtomicBytes(aside, old.readBytes())
            }.getOrNull()
            if (copied == null || !copied.ok ||
                aside.length() != old.length()
            ) {
                return false
            }
        }
        return true
    }
}

class AiIndexStore(private val context: Context) {

    // Public index cache: filesDir is fine, it is public
    // metadata and re-fetchable.
    private val cacheDir = File(context.filesDir, "ai")
    private val cacheFile: File
        get() = File(cacheDir, "ai-index-cache.json")

    // Deleted keys are taste: noBackupFilesDir (v3.70),
    // migrated copy-verify from the old filesDir home.
    private val deletedDir = File(context.noBackupFilesDir, "ai")
    private val deletedFile: File
        get() = File(deletedDir, "ai-index-deleted.json")
    private val legacyDeletedFile: File
        get() = File(cacheDir, "ai-index-deleted.json")

    /** Cached list for offline use; empty before first fetch. */
    fun cached(): List<AiIndexEntry> {
        val text = AiVault.read(
            cacheFile, AiIndexPolicy::isValidCacheSchema,
        ) ?: return emptyList()
        return AiIndexPolicy.parse(text)
    }

    fun deletedKeys(): Set<String> = AiVault.locked {
        val migrated = AiIndexDeletedMigration.migrate(
            legacyDeletedFile, deletedFile,
        )
        val text = AiVault.read(
            deletedFile, AiIndexPolicy::isValidDeletedSchema,
        )
        val keys = text?.let {
            AiIndexPolicy.parseDeletedKeys(it)
        } ?: emptySet()
        if (migrated) {
            keys
        } else {
            // Migration could not verify yet: keep honouring
            // the legacy tombstones so nothing returns.
            val legacyText = runCatching {
                if (legacyDeletedFile.isFile) {
                    legacyDeletedFile.let { AiVault.readBoundedText(it, AiVault.MAX_STORE_BYTES) }
                } else {
                    null
                }
            }.getOrNull()
            keys + (legacyText
                ?.takeIf { AiIndexPolicy.isValidDeletedSchema(it) }
                ?.let { AiIndexPolicy.parseDeletedKeys(it) }
                ?: emptySet())
        }
    }

    /**
     * Deleted keys, or null when the deleted-keys
     * record exists but cannot be read (v4.43).
     * [deletedKeys] reads that as empty, which is
     * fine for display filtering but fatal for a
     * mutator: writing the empty-derived set back
     * would forget every deleted key in the unknown
     * record and let deleted songs return. Mutators
     * must use this and refuse on null; only the
     * explicit reset may clear the store, and the
     * quarantined bytes stay preserved.
     */
    fun deletedKeysChecked(): Set<String>? =
        AiVault.locked {
            // Check before the migration inside
            // deletedKeys() can write anything: a
            // corrupt target must not be merged over.
            if (AiVault.readOutcome(
                    deletedFile,
                    AiIndexPolicy::isValidDeletedSchema,
                ) is AiVault.ReadOutcome.Unreadable
            ) {
                return@locked null
            }
            val keys = deletedKeys()
            // Migration may have surfaced corruption
            // the first check could not see.
            if (AiVault.readOutcome(
                    deletedFile,
                    AiIndexPolicy::isValidDeletedSchema,
                ) is AiVault.ReadOutcome.Unreadable
            ) {
                null
            } else {
                keys
            }
        }

    /**
     * Explicit reset (v3.81): forget deleted-index keys so
     * entries can return, as the reset wording promises.
     * Only the user's own reset tap calls this.
     */
    fun resetDeleted(): AiVault.WriteResult = AiVault.locked {
        val main = AiVault.writeResult(
            deletedFile,
            AiIndexPolicy.deletedKeysJson(emptySet()),
            AiIndexPolicy::isValidDeletedSchema,
        )
        if (!main.ok) return@locked main
        // v4.14: when migration never verified, deletedKeys
        // still merges the legacy file — reset must clear
        // it too or the reset silently does nothing.
        if (legacyDeletedFile.isFile) {
            AiVault.writeResult(
                legacyDeletedFile,
                AiIndexPolicy.deletedKeysJson(emptySet()),
                AiIndexPolicy::isValidDeletedSchema,
            )
        } else {
            main
        }
    }

    /** Delete from the index on this phone; never returns. */
    fun delete(entry: AiIndexEntry): AiVault.WriteResult =
        AiVault.locked {
            // Fail-closed (v4.43): if either record
            // (tombstones or deleted keys) is
            // unreadable, refuse before any write —
            // a partial delete over an unknown record
            // could erase the blocks already in it.
            if (deletedKeysChecked() == null ||
                AiGeminiIdeasStore(context)
                    .loadChecked() == null
            ) {
                return@locked AiVault.storeUnreadable()
            }
            // v4.27: Index delete writes the shared AI
            // tombstone first, so daily AI cannot bring
            // the same recording back either.
            val stone = AiGeminiIdeasStore(context)
                .addTombstone(
                    AiGeminiIdeasPolicy.tombstoneFor(
                        entry.name, entry.artist, 0L,
                        entry.category,
                    ),
                )
            if (!stone.ok) return@locked stone
            // v4.23: write every key form, so a downgrade
            // or old reader still honours the deletion.
            val touched = setOf(
                entry.key,
                AiIndexEntry.v415KeyOf(
                    entry.name, entry.artist, entry.category,
                ),
                AiIndexEntry.previousKeyOf(
                    entry.name, entry.artist, entry.category,
                ),
                AiIndexEntry.legacyKeyOf(
                    entry.name, entry.artist, entry.category,
                ),
            )
            val current = deletedKeysChecked()
                ?: return@locked AiVault.storeUnreadable()
            val keys = (current - touched) + touched
            AiVault.writeResult(
                deletedFile,
                AiIndexPolicy.deletedKeysJson(keys),
                AiIndexPolicy::isValidDeletedSchema,
            )
        }

    /**
     * Allow ONE tombstoned song back (v4.34), across every
     * store that blocks it: the AI Index deleted keys
     * matching this stone go first, then the exact
     * tombstone row (by identity) is removed from a fresh
     * load under the shared lock. Order matters: if the
     * deleted-key write fails, nothing has changed; if
     * the tombstone write then fails, the tombstone still
     * blocks everywhere (index rows check tombstones too)
     * and the same row can be retried — a half-unblock is
     * never reported as done. A legacy stone also clears
     * its matching deleted keys in every category, as its
     * confirm wording says. What this cannot do: a
     * tombstone carries no videoId, so a REMOVED AI-record
     * row for the exact same video cannot be derived or
     * cleared here, and a muted source still blocks on
     * its own — the UI wording promises only that AI may
     * choose the song again. Everything stays in
     * noBackupFilesDir; tombstones never enter backup.
     */
    fun unblockTombstone(
        stone: AiTombstone,
    ): AiVault.WriteResult = AiVault.locked {
        // v4.43: unreadable tombstone/deleted record
        // refuses before anything is unblocked.
        val ideas = AiGeminiIdeasStore(context)
        val state = ideas.loadChecked()
            ?: return@locked AiVault.storeUnreadable()
        if (deletedKeysChecked() == null) {
            return@locked AiVault.storeUnreadable()
        }
        val keys = removeDeletedKeysFor(listOf(stone))
        if (!keys.ok) return@locked keys
        val remaining = AiGeminiIdeasPolicy
            .withoutTombstoneIdentity(
                state.tombstones,
                AiGeminiIdeasPolicy.tombstoneIdentity(stone),
            )
        if (remaining.size == state.tombstones.size) {
            // Already gone (stale row): its deleted keys
            // were still cleaned above, so this is done,
            // not a failure.
            return@locked AiVault.WriteResult.Ok
        }
        ideas.save(state.copy(tombstones = remaining))
    }

    /**
     * Backfill tombstones for this category's orphan
     * deleted keys (v4.35): additive only, under the
     * shared lock, from a fresh read of both stores.
     * Deleted keys are never purged — the key is the
     * only block on its Index row, and removing it would
     * let a deleted song return through both doors. The
     * new stones close the AI door too and then appear
     * in the tombstone list, where the user can allow
     * one song back with the existing unblock. Returns
     * the stones added with the write result; on failure
     * nothing changed and the same tap can retry.
     */
    fun backfillOrphanTombstones(
        category: ContentCategory,
    ): Pair<Int, AiVault.WriteResult> = AiVault.locked {
        val ideas = AiGeminiIdeasStore(context)
        val state = ideas.loadChecked()
            ?: return@locked 0 to AiVault.storeUnreadable()
        val deleted = deletedKeysChecked()
            ?: return@locked 0 to AiVault.storeUnreadable()
        val stones = AiIndexPolicy.backfillTombstones(
            deleted, state.tombstones, category,
        )
        if (stones.isEmpty()) {
            return@locked 0 to AiVault.WriteResult.Ok
        }
        val result = ideas.save(
            state.copy(
                tombstones = state.tombstones + stones,
            ),
        )
        (if (result.ok) stones.size else 0) to result
    }

    /**
     * Allow this category's scoped tombstones back
     * (v4.34): same multi-store order as
     * [unblockTombstone] — matching Index deleted keys
     * first, then the scoped rows — so clear-all cannot
     * claim success while deleted keys keep index rows
     * hidden. Legacy tombstones and their keys are never
     * cleared from one section; they are allowed back one
     * by one, with wording that says all categories.
     */
    fun clearScopedTombstones(
        category: ContentCategory,
    ): AiVault.WriteResult = AiVault.locked {
        val ideas = AiGeminiIdeasStore(context)
        val state = ideas.loadChecked()
            ?: return@locked AiVault.storeUnreadable()
        if (deletedKeysChecked() == null) {
            return@locked AiVault.storeUnreadable()
        }
        val scoped = state.tombstones.filter {
            it.category == category
        }
        if (scoped.isEmpty()) {
            return@locked AiVault.WriteResult.Ok
        }
        val keys = removeDeletedKeysFor(scoped)
        if (!keys.ok) return@locked keys
        ideas.save(
            state.copy(
                tombstones = AiGeminiIdeasPolicy
                    .clearScopedTombstones(
                        state.tombstones, category,
                    ),
            ),
        )
    }

    /**
     * Remove deleted keys matching [stones] from the
     * phone-only deleted-keys file, and from the legacy
     * file too when migration never verified and
     * [deletedKeys] still merges it — otherwise the
     * merged read would resurrect the removed keys.
     * A corrupt legacy file is left exactly as found:
     * its keys are not honoured by the merged read, and
     * overwriting it would destroy preserved bytes.
     * Caller must hold the vault lock (reentrant).
     */
    private fun removeDeletedKeysFor(
        stones: List<AiTombstone>,
    ): AiVault.WriteResult {
        // v4.43: an unreadable deleted record refuses
        // whole — writing the empty-derived remainder
        // would forget every key it still holds.
        if (deletedKeysChecked() == null) {
            return AiVault.storeUnreadable()
        }
        val targetKeys = readDeletedKeysFile(deletedFile)
            ?: emptySet()
        val targetRemaining = AiIndexPolicy
            .withoutDeletedKeysFor(targetKeys, stones)
        if (targetRemaining != targetKeys) {
            val written = AiVault.writeResult(
                deletedFile,
                AiIndexPolicy.deletedKeysJson(targetRemaining),
                AiIndexPolicy::isValidDeletedSchema,
            )
            if (!written.ok) return written
        }
        if (legacyDeletedFile.isFile) {
            // Bounded plain read, not the vault read: a
            // corrupt legacy file must stay exactly where
            // migration left it, never quarantined aside
            // by an unblock tap.
            val legacyText = runCatching {
                AiVault.readBoundedText(
                    legacyDeletedFile, AiVault.MAX_STORE_BYTES,
                )
            }.getOrNull()
            val legacyKeys = legacyText
                ?.takeIf {
                    AiIndexPolicy.isValidDeletedSchema(it)
                }
                ?.let { AiIndexPolicy.parseDeletedKeys(it) }
            if (legacyKeys != null) {
                val legacyRemaining = AiIndexPolicy
                    .withoutDeletedKeysFor(legacyKeys, stones)
                if (legacyRemaining != legacyKeys) {
                    val written = AiVault.writeResult(
                        legacyDeletedFile,
                        AiIndexPolicy
                            .deletedKeysJson(legacyRemaining),
                        AiIndexPolicy::isValidDeletedSchema,
                    )
                    if (!written.ok) return written
                }
            }
        }
        return AiVault.WriteResult.Ok
    }

    /** Keys in one deleted-keys file; null if absent/bad. */
    private fun readDeletedKeysFile(file: File): Set<String>? {
        val text = AiVault.read(
            file, AiIndexPolicy::isValidDeletedSchema,
        ) ?: return null
        return AiIndexPolicy.parseDeletedKeys(text)
    }

    /**
     * Category move (v3.71): if this song's index row was
     * deleted in its old section, the tombstone also
     * covers the new section (the old key is kept —
     * zero deletion), so it never returns in either.
     */
    fun migrateDeletedCategory(
        name: String,
        artist: String,
        from: ContentCategory,
        to: ContentCategory,
    ) {
        if (from == to) return
        AiVault.locked {
            val keys = deletedKeysChecked()
                ?: return@locked
            // v4.14: a pre-v3.80 legacy key guards the old
            // section too; the move must carry both key
            // forms into the new section or the entry
            // returns there.
            // v4.16: previous (v3.80-v4.14) form too —
            // isDeleted honours all three, so the move
            // must carry all three.
            val oldKeys = setOf(
                AiIndexEntry.keyOf(name, artist, from),
                AiIndexEntry.v415KeyOf(name, artist, from),
                AiIndexEntry.previousKeyOf(name, artist, from),
                AiIndexEntry.legacyKeyOf(name, artist, from),
            )
            if (oldKeys.none { it in keys }) return@locked
            val newKeys = setOf(
                AiIndexEntry.keyOf(name, artist, to),
                AiIndexEntry.v415KeyOf(name, artist, to),
                AiIndexEntry.previousKeyOf(name, artist, to),
                AiIndexEntry.legacyKeyOf(name, artist, to),
            )
            if (true) {
                AiVault.writeResult(
                    deletedFile,
                    AiIndexPolicy.deletedKeysJson(
                        (keys - newKeys) + newKeys,
                    ),
                    AiIndexPolicy::isValidDeletedSchema,
                )
            }
        }
    }

    /**
     * Fetch the public index and cache it. On any failure
     * the cached list is returned, so offline still works.
     * Automatic fetches obey the index auto-network switch
     * and the Wi-Fi gate (v3.71) and serve the cache when
     * gated; [manual] is the user's own refresh tap and
     * is never blocked by the auto switches.
     *
     * v4.39: single-flight + 6-hour TTL. Every caller
     * builds its own store, so the mutex is shared: two
     * sections opening together run one fetch, and the
     * second automatic caller then sees the fresh cache
     * mtime inside the lock and serves it with no second
     * network hit. A manual refresh queued behind an
     * automatic fetch still fetches for itself (TTL
     * bypass), never silently served the TTL result.
     */
    suspend fun fetchOrCache(
        manual: Boolean = false,
    ): List<AiIndexEntry> = fetchMutex.withLock {
        withContext(Dispatchers.IO) {
            val decision = AiNetworkPolicy.decide(
                context, AiAutoNetworkKind.INDEX, manual,
            )
            if (!AiNetworkPolicy.mayUseNetwork(decision)) {
                return@withContext cached()
            }
            if (AiIndexPolicy.autoCacheFresh(
                    cacheModifiedMs = cacheFile.lastModified(),
                    nowMs = System.currentTimeMillis(),
                    manual = manual,
                )
            ) {
                val hit = cached()
                // An empty/corrupt cache is never pinned
                // fresh for six hours; fetch instead.
                if (hit.isNotEmpty()) return@withContext hit
            }
            var connection: HttpURLConnection? = null
            // v4.32 overall deadline: hops x 10s + slow
            // drip used to hold the fetch for minutes;
            // expiry serves the cache, never partials.
            val deadlineMs = System.currentTimeMillis() +
                AiIndexPolicy.FETCH_DEADLINE_MS
            try {
                // v4.30: redirects are followed manually and
                // only to a safe https host (see
                // HttpsRedirectPolicy); the platform default
                // followed them anywhere.
                var currentUrl = AiIndexPolicy.INDEX_URL
                var hops = 0
                while (true) {
                    if (AiIndexPolicy.remainingMs(
                            deadlineMs,
                            System.currentTimeMillis(),
                        ) <= 0L
                    ) {
                        return@withContext cached()
                    }
                    connection?.disconnect()
                    connection = (URL(currentUrl)
                        .openConnection() as HttpURLConnection).apply {
                        connectTimeout = AiIndexPolicy
                            .cappedTimeoutMs(
                                10_000, deadlineMs,
                                System.currentTimeMillis(),
                            )
                        readTimeout = AiIndexPolicy
                            .cappedTimeoutMs(
                                10_000, deadlineMs,
                                System.currentTimeMillis(),
                            )
                        instanceFollowRedirects = false
                        setRequestProperty(
                            "Accept", "application/json",
                        )
                    }
                    val code = connection.responseCode
                    if (!com.offerpk.musicdownloader.download
                            .HttpsRedirectPolicy.isRedirect(code)
                    ) {
                        break
                    }
                    if (++hops > com.offerpk.musicdownloader
                            .download.HttpsRedirectPolicy
                            .MAX_REDIRECTS
                    ) {
                        return@withContext cached()
                    }
                    currentUrl = com.offerpk.musicdownloader
                        .download.HttpsRedirectPolicy.nextUrl(
                            currentUrl,
                            connection.getHeaderField("Location"),
                        ) ?: return@withContext cached()
                }
                val conn = connection
                    ?: return@withContext cached()
                if (conn.responseCode != 200) {
                    return@withContext cached()
                }
                // v3.80 bounded read: cap during the read,
                // never whole-response-then-truncate (which
                // also produced broken JSON). Too large =
                // keep the cache, crash nothing.
                val text = try {
                    conn.inputStream.use { stream ->
                        com.offerpk.musicdownloader.data
                            .BoundedTextReader.read(
                                stream, 512L * 1024L,
                                deadlineMs,
                            )
                    }
                } catch (e: CancellationException) {
                    // v4.40: never serve cache as if a
                    // cancelled fetch merely failed.
                    throw e
                } catch (_: Exception) {
                    return@withContext cached()
                }
                val parsed = AiIndexPolicy.parse(text)
                if (parsed.isEmpty()) return@withContext cached()
                AiVault.writeResult(
                    cacheFile, text,
                    AiIndexPolicy::isValidCacheSchema,
                )
                parsed
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                cached()
            } finally {
                connection?.disconnect()
            }
        }
    }

    companion object {
        /**
         * Single-flight fetch lock (v4.39), shared by
         * every store instance. Held only around the
         * index fetch/cache read; tombstone work keeps
         * its own vault lock and is never blocked
         * behind a network fetch.
         */
        private val fetchMutex = Mutex()
    }
}
