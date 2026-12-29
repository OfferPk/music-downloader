package com.offerpk.musicdownloader.search

import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Discover offline cache packs (v2.78): the last successful Discover
 * suggestions, saved on the phone in one pack per category — Songs,
 * Naat and Qawwali never mix, exactly like the library itself.
 *
 * Honesty rules, enforced by the pure helpers below and pinned by
 * unit tests:
 *  - A pack only ever holds real search results that were actually
 *    fetched; nothing is invented to fill an empty pack.
 *  - Cached sections are always marked [DiscoverSection.fromCache]
 *    with their original fetch time, so the UI can never present
 *    saved suggestions as live results.
 *  - A pack older than [DISCOVER_CACHE_STALE_MS] is stale and the UI
 *    says so plainly instead of implying it is fresh.
 *  - Refreshing is manual (or the first load) and can be limited to
 *    Wi-Fi only; when the gate blocks a refresh, no search runs at
 *    all and the saved packs are shown as saved.
 *
 * The store writes only its own small JSON files inside the app's
 * private folder. It never touches downloaded audio, the library
 * database, or any user file, and it offers no delete: a pack is
 * only ever replaced by a newer successful fetch for that category.
 */

/** One category's saved Discover suggestions. */
data class DiscoverCachePack(
    val category: ContentCategory,
    /** When these results were really fetched (epoch ms). */
    val savedAtMs: Long,
    val items: List<SearchResult> = emptyList(),
)

/** What the UI shows about one pack: count, size and freshness. */
data class DiscoverCachePackInfo(
    val category: ContentCategory,
    val itemCount: Int,
    /** Size of the pack's JSON on disk, in bytes (0 when unsaved). */
    val sizeBytes: Long,
    /** Original fetch time, or null when nothing is saved yet. */
    val savedAtMs: Long?,
    val stale: Boolean,
)

/** Network the phone is on, as far as a Discover refresh cares. */
enum class DiscoverNetworkState {
    OFFLINE,
    WIFI,
    MOBILE_OR_OTHER,
}

/** Whether a Discover refresh may run, and if not, why not. */
enum class DiscoverRefreshGate {
    ALLOWED,
    BLOCKED_OFFLINE,
    BLOCKED_WIFI_ONLY,
}

/** Most suggestions kept in one category pack. */
internal const val DISCOVER_CACHE_MAX_ITEMS_PER_PACK = 24

/** A pack this old (or older) is labelled stale, never fresh. */
internal const val DISCOVER_CACHE_STALE_MS = 24L * 60 * 60 * 1000

/**
 * Decide whether a refresh may run. Offline never runs (it could
 * only fail and churn); with the Wi-Fi-only option on, mobile data
 * never runs either — the saved packs are shown instead, labelled
 * as saved. Wi-Fi always runs.
 */
internal fun discoverRefreshGate(
    wifiOnly: Boolean,
    network: DiscoverNetworkState,
): DiscoverRefreshGate = when {
    network == DiscoverNetworkState.OFFLINE ->
        DiscoverRefreshGate.BLOCKED_OFFLINE
    wifiOnly && network != DiscoverNetworkState.WIFI ->
        DiscoverRefreshGate.BLOCKED_WIFI_ONLY
    else -> DiscoverRefreshGate.ALLOWED
}

/** True when a pack saved at [savedAtMs] is stale at [nowMs].
 *  A future timestamp (clock moved backwards) is never stale. */
internal fun isDiscoverCacheStale(savedAtMs: Long, nowMs: Long): Boolean =
    nowMs - savedAtMs >= DISCOVER_CACHE_STALE_MS

/** Whole days of age, at least 1 when shown as "Xd old". */
internal fun discoverAgeDays(savedAtMs: Long, nowMs: Long): Long =
    ((nowMs - savedAtMs).coerceAtLeast(0L) / 86_400_000L).coerceAtLeast(1L)

/**
 * Group real fetched [items] into one pack per category. Each item
 * lands in exactly one pack (the same classifier that files
 * downloads), duplicates collapse keeping the first offer, blank
 * ids/titles are dropped, and each pack is capped. Categories with
 * no items produce no pack — an empty category is never faked.
 */
internal fun buildDiscoverCachePacks(
    items: List<SearchResult>,
    savedAtMs: Long,
    classify: (SearchResult) -> ContentCategory = { item ->
        ContentCategoryClassifier.classify(item.title, item.artist)
    },
): List<DiscoverCachePack> {
    val seen = mutableSetOf<String>()
    val byCategory = linkedMapOf<ContentCategory, MutableList<SearchResult>>()
    for (item in items) {
        if (item.videoId.isBlank() || item.title.isBlank()) continue
        if (!seen.add(item.videoId)) continue
        val bucket = byCategory.getOrPut(classify(item)) { mutableListOf() }
        if (bucket.size < DISCOVER_CACHE_MAX_ITEMS_PER_PACK) {
            bucket.add(item)
        }
    }
    // Stable category order (Songs, Naat, Qawwali) for the UI card.
    return ContentCategory.entries.mapNotNull { category ->
        val bucket = byCategory[category].orEmpty()
        if (bucket.isEmpty()) {
            null
        } else {
            DiscoverCachePack(category, savedAtMs, bucket.toList())
        }
    }
}

/**
 * Merge freshly fetched [fresh] packs over the [existing] ones: a
 * category the fresh fetch actually filled replaces its old pack
 * (new timestamp); a category it did not fill keeps its old pack
 * with its old timestamp, so it ages into the stale label honestly
 * instead of being silently refreshed or wiped.
 */
internal fun mergeDiscoverCachePacks(
    existing: List<DiscoverCachePack>,
    fresh: List<DiscoverCachePack>,
): List<DiscoverCachePack> {
    val freshByCategory = fresh
        .filter { it.items.isNotEmpty() }
        .associateBy { it.category }
    val existingByCategory = existing.associateBy { it.category }
    return ContentCategory.entries.mapNotNull { category ->
        freshByCategory[category] ?: existingByCategory[category]
    }
}

/**
 * Turn saved packs into Discover sections for offline / blocked
 * display. Owned songs are filtered out (never suggest what the
 * user already has), empty packs disappear, and every section is
 * marked as cached with its real saved time and stale flag — saved
 * suggestions are never dressed up as live results.
 */
internal fun discoverSectionsFromPacks(
    packs: List<DiscoverCachePack>,
    ownedVideoIds: Set<String>,
    nowMs: Long,
): List<DiscoverSection> =
    ContentCategory.entries.mapNotNull { category ->
        val pack = packs.firstOrNull { it.category == category }
            ?: return@mapNotNull null
        val items = pack.items
            .filter { it.videoId !in ownedVideoIds }
            .distinctBy { it.videoId }
        if (items.isEmpty()) {
            null
        } else {
            DiscoverSection(
                title = category.label,
                loading = false,
                items = items,
                fetchedAtMs = pack.savedAtMs,
                fromCache = true,
                category = category,
                stale = isDiscoverCacheStale(pack.savedAtMs, nowMs),
                offlinePack = true,
            )
        }
    }

/** Pack facts for the UI card, one row per category, always all
 *  three so an unsaved category reads as empty, not missing. */
internal fun discoverCachePackInfos(
    packs: List<DiscoverCachePack>,
    sizeBytesByCategory: Map<ContentCategory, Long>,
    nowMs: Long,
): List<DiscoverCachePackInfo> =
    ContentCategory.entries.map { category ->
        val pack = packs.firstOrNull { it.category == category }
        DiscoverCachePackInfo(
            category = category,
            itemCount = pack?.items?.size ?: 0,
            sizeBytes = sizeBytesByCategory[category] ?: 0L,
            savedAtMs = pack?.savedAtMs,
            stale = pack != null &&
                isDiscoverCacheStale(pack.savedAtMs, nowMs),
        )
    }

/** Human size for a pack: "0 B", "812 B", "12 KB", "1.2 MB". */
internal fun formatDiscoverCacheSize(
    bytes: Long,
    urdu: Boolean = EffectiveAppLanguage.isUrdu(),
): String {
    val safe = bytes.coerceAtLeast(0L)
    val b = if (urdu) "بائٹ" else "B"
    val kb = if (urdu) "کے بی" else "KB"
    val mb = if (urdu) "ایم بی" else "MB"
    return when {
        safe < 1_024L -> "$safe $b"
        safe < 1_024L * 1_024L -> "${safe / 1_024L} $kb"
        else -> {
            val tenths = safe * 10L / (1_024L * 1_024L)
            "${tenths / 10L}.${tenths % 10L} $mb"
        }
    }
}

/** Serialise one pack. Versioned so a future format can migrate. */
internal fun encodeDiscoverCachePack(pack: DiscoverCachePack): String {
    val items = JSONArray()
    for (item in pack.items) {
        val obj = JSONObject()
        obj.put("videoId", item.videoId)
        obj.put("title", item.title)
        obj.put("artist", item.artist)
        obj.put("durationSec", item.durationSec)
        if (item.thumbnailUrl != null) {
            obj.put("thumbnailUrl", item.thumbnailUrl)
        }
        if (item.viewCount != null) {
            obj.put("viewCount", item.viewCount)
        }
        if (item.likeCount != null) {
            obj.put("likeCount", item.likeCount)
        }
        if (item.uploadDateMs != null) {
            obj.put("uploadDateMs", item.uploadDateMs)
        }
        items.put(obj)
    }
    val root = JSONObject()
    root.put("version", DISCOVER_CACHE_FORMAT_VERSION)
    root.put("category", pack.category.name)
    root.put("savedAtMs", pack.savedAtMs)
    root.put("items", items)
    return root.toString()
}

/**
 * Parse one pack, or null when the text is not a valid pack for
 * [expectedCategory]. Corrupt, truncated, wrong-version or
 * wrong-category data reads as "nothing saved" — never a crash and
 * never half-invented results. Individual broken items are dropped;
 * the rest keep their real values (unknown views stay unknown).
 */
internal fun decodeDiscoverCachePack(
    text: String?,
    expectedCategory: ContentCategory,
): DiscoverCachePack? {
    if (text.isNullOrBlank()) return null
    return try {
        val root = JSONObject(text)
        if (root.optInt("version", -1) != DISCOVER_CACHE_FORMAT_VERSION) {
            return null
        }
        if (root.optString("category") != expectedCategory.name) {
            return null
        }
        val savedAtMs = root.optLong("savedAtMs", 0L)
        if (savedAtMs <= 0L) return null
        val array = root.optJSONArray("items") ?: return null
        val seen = mutableSetOf<String>()
        val items = mutableListOf<SearchResult>()
        for (i in 0 until array.length()) {
            if (items.size >= DISCOVER_CACHE_MAX_ITEMS_PER_PACK) break
            val obj = array.optJSONObject(i) ?: continue
            val videoId = obj.optString("videoId").trim()
            val title = obj.optString("title").trim()
            if (videoId.isBlank() || title.isBlank()) continue
            if (!seen.add(videoId)) continue
            items.add(
                SearchResult(
                    videoId = videoId,
                    title = title,
                    artist = obj.optString("artist"),
                    durationSec = obj.optLong("durationSec", 0L)
                        .coerceAtLeast(0L),
                    thumbnailUrl = obj.optString("thumbnailUrl")
                        .takeIf { it.isNotBlank() },
                    viewCount = if (obj.has("viewCount") &&
                        !obj.isNull("viewCount")
                    ) {
                        obj.optLong("viewCount").coerceAtLeast(0L)
                    } else {
                        null
                    },
                    likeCount = if (obj.has("likeCount") &&
                        !obj.isNull("likeCount")
                    ) {
                        obj.optLong("likeCount").coerceAtLeast(0L)
                    } else {
                        null
                    },
                    uploadDateMs = if (obj.has("uploadDateMs") &&
                        !obj.isNull("uploadDateMs")
                    ) {
                        obj.optLong("uploadDateMs")
                            .takeIf { it > 0L }
                    } else {
                        null
                    },
                ),
            )
        }
        if (items.isEmpty()) {
            null
        } else {
            DiscoverCachePack(expectedCategory, savedAtMs, items)
        }
    } catch (e: Exception) {
        null
    }
}

private const val DISCOVER_CACHE_FORMAT_VERSION = 1

/**
 * File-backed pack store: one small JSON file per category inside
 * [dir] (the app's private files folder). Writes go to a temp file
 * in the same folder and are renamed over the pack, so a process
 * death mid-write can never leave a half-written pack behind.
 * Reads that fail for any reason read as "nothing saved".
 */
class DiscoverOfflineCacheStore(private val dir: File) {

    private fun packFile(category: ContentCategory): File =
        File(dir, "discover_pack_${category.name.lowercase()}.json")

    /** All saved packs (missing/corrupt categories simply absent). */
    fun loadPacks(): List<DiscoverCachePack> =
        ContentCategory.entries.mapNotNull { category ->
            val file = packFile(category)
            val text = try {
                if (file.isFile) file.readText() else null
            } catch (e: Exception) {
                null
            }
            decodeDiscoverCachePack(text, category)
        }

    /** On-disk size per category (0 when nothing is saved). */
    fun packSizes(): Map<ContentCategory, Long> =
        ContentCategory.entries.associateWith { category ->
            val file = packFile(category)
            try {
                if (file.isFile) file.length() else 0L
            } catch (e: Exception) {
                0L
            }
        }

    /**
     * Save [packs], replacing each named category's pack file.
     * Categories not named keep their existing file untouched.
     * Returns false when a write failed; the old pack then stays.
     */
    fun savePacks(packs: List<DiscoverCachePack>): Boolean {
        var allSaved = true
        for (pack in packs) {
            if (pack.items.isEmpty()) continue
            val target = packFile(pack.category)
            val temp = File(dir, target.name + ".tmp")
            val saved = try {
                dir.mkdirs()
                temp.writeText(encodeDiscoverCachePack(pack))
                if (temp.renameTo(target)) {
                    true
                } else {
                    // Rename can refuse across filesystems; same
                    // folder here, but fall back to a plain copy
                    // rather than losing the pack.
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                    true
                }
            } catch (e: Exception) {
                runCatching { temp.delete() }
                false
            }
            if (!saved) allSaved = false
        }
        return allSaved
    }
}
