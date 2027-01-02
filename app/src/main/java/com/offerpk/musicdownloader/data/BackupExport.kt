package com.offerpk.musicdownloader.data

import com.offerpk.musicdownloader.download.ShareDownloadOutcome
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Backup / restore of the user's library structure as one JSON document.
 *
 * Format v2 exports, per song: videoId, title, uploader, favourite flag
 * (+ when it was favourited), content category (SONGS / NAAT / QAWWALI),
 * duration, quality label, editable album/year/genre (v2.69;
 * absent in older backups, fill-only on import like the other
 * metadata), bookmarks/chapters/notes with their timestamps and
 * section snapshot (v2.79; add-only on import, a bookmark whose
 * section does not match the track on this phone is skipped, never
 * imported across Songs/Naat/Qawwali), listening stats (play count + last played,
 * v2.58; older app versions simply ignore the extra keys) and cached lyrics — synced and/or plain,
 * which includes lyrics the user pasted in themselves, since those live
 * in the same track_lyrics table. It also exports every custom library
 * (playlist) with its songs in playlist order, and the user's relevant
 * settings (download, playback, equalizer and discover preferences).
 * Device/session state is deliberately NOT exported: pending download
 * jobs, last-played position, permission-asked flags and update-check
 * timestamps are meaningless or harmful on another phone.
 *
 * What is NOT exported: audio files, thumbnails, custom-cover image
 * bytes and absolute file paths — paths are meaningless on another
 * phone, and the files themselves are re-downloadable by videoId.
 * Custom artwork contributes only its managed file name as metadata
 * (v2.63): on the same phone, if that copy still exists, import can
 * relink a fresh copy; on another phone the original thumbnail is
 * used until the user picks a cover again. A backup therefore stays
 * small enough to share as a plain .json file.
 *
 * Backward compatibility: format v1 documents (songs + libraries only)
 * still parse; every field v1 did not have stays null/absent, and an
 * absent field means "the backup says nothing about this" — import
 * leaves the phone's current value untouched instead of resetting it
 * to a default.
 *
 * Import is a merge, never a wipe, and never silently overwrites:
 *  - favourites are only added, never removed;
 *  - a category is only applied when the phone still has the default
 *    SONGS and the backup carries NAAT/QAWWALI — a differing category
 *    already chosen on this phone is kept and counted, not replaced;
 *  - lyrics only fill in what is missing (a missing synced or plain
 *    half); differing lyrics already on the phone are kept and counted.
 *    Lyrics the user pasted themselves (custom) and their per-track
 *    timing offset travel in the backup: custom lyrics in a backup
 *    replace merely-fetched lyrics on the phone, and fetched lyrics
 *    in a backup never replace custom lyrics already on the phone.
 *    The user's translation/transliteration (v2.83) travels the same
 *    way: the phone's own alternate wins, the backup's only fills a
 *    gap, and one whose checksum no longer matches the merged
 *    original is stripped instead of restored against wrong words;
 *  - bookmarks/chapters/notes are only added, never replaced or
 *    deleted; duplicates and section mismatches are skipped, so
 *    re-importing the same backup adds zero;
 *  - playlist links are added in backup order after any existing
 *    tracks; existing links and their order are untouched;
 *  - settings from the backup are applied (that is what restoring
 *    preferences means) and the number actually changed is reported
 *    in the summary, so the change is never silent;
 *  - podcast subscriptions (v3.72) travel as canonical
 *    channel/playlist URLs plus the user's auto-download toggles
 *    only — never show titles, seen episode ids, check times or
 *    errors, and never episode audio or resume points. Import is
 *    add-only: a subscription already on the phone is untouched,
 *    a new one arrives unchecked so its first check seeds a
 *    baseline instead of flooding. Absent in older backups =
 *    the phone's subscriptions are left exactly as they are;
 *  - nothing is deleted, and no download is started. Songs not on the
 *    phone yet are reported in [ImportResult.missingSongs] (with a
 *    count of how many of them carry lyrics waiting for them).
 */

/** Lyrics as stored in a backup; at least one half is non-blank. */
/**
 * Typed backup failure (v4.33): the UI maps [code] to a
 * localized string, so raw English exception text never
 * reaches the user. The message stays for diagnostics
 * only. Still an [IllegalArgumentException], so every
 * existing catch keeps working unchanged.
 */
enum class BackupErrorCode {
    /** File/entry too large to restore safely. */
    TOO_LARGE,

    /** Written by a newer backup format than this app. */
    NEWER_VERSION,

    /** Not a backup file this app understands. */
    INVALID_FILE,

    /** Integrity checksum failed. */
    CORRUPT,

    /** Export read-back verification failed. */
    VERIFICATION_FAILED,

    /**
     * Podcast subscriptions over the 500 cap (v4.36):
     * export refuses with the exact count instead of a
     * generic verification failure, and deletes nothing.
     */
    PODCAST_SUBSCRIPTIONS_OVER_CAP,

    /** Anything else; UI shows a plain localized line. */
    GENERIC,
}

open class BackupException(
    val code: BackupErrorCode,
    message: String,
    cause: Throwable? = null,
    /** Exact count for count-bearing errors (v4.36 cap). */
    val detailCount: Int? = null,
) : IllegalArgumentException(message, cause)

/** The typed code for [e]; unknown failures are GENERIC. */
fun backupErrorCodeOf(e: Throwable): BackupErrorCode =
    (e as? BackupException)?.code ?: BackupErrorCode.GENERIC

/** Integrity checksum failed; UI maps this to localized text. */
class BackupCorruptException :
    BackupException(
        BackupErrorCode.CORRUPT,
        "Backup file is corrupt (integrity check failed)",
    )

data class BackupLyrics(
    val syncedLrc: String?,
    val plainLyrics: String?,
    /** True when the user pasted/edited these lyrics themselves. */
    val isCustom: Boolean = false,
    /** Per-track synced-lyrics timing adjustment, milliseconds. */
    val offsetMs: Long = 0L,
    /** True when the user saved this track's own offset profile
     * (an explicit 0 included), so the all-songs default must not
     * override it after a restore. */
    val hasOffsetProfile: Boolean = false,
    /** User's own translation/transliteration (v2.83); absent in
     * older backups. Travels with its kind, language and the
     * checksum of the original it was written for, so a restore can
     * strip it if the restored original is different words. */
    val alternateLyrics: String? = null,
    val alternateKind: String? = null,
    val alternateLanguage: String? = null,
    val alternateOriginalChecksum: String? = null,
) {
    /** The stored alternate, or null when the backup carries none. */
    fun alternate(): LyricsAlternate? = LyricsTranslation.fromStored(
        alternateLyrics, alternateKind, alternateLanguage,
        alternateOriginalChecksum,
    )
}

/** One bookmark/chapter/note as stored in a backup (v2.79). */
data class BackupBookmark(
    val positionMs: Long,
    val endPositionMs: Long? = null,
    val title: String = "",
    val note: String = "",
    /** BOOKMARK / CHAPTER / NOTE. */
    val kind: String = BookmarkKind.BOOKMARK.name,
    /** Section snapshot; import skips it if the track's section differs. */
    val category: String = ContentCategory.SONGS.name,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/** One song as stored in a backup — identity and labels only, no paths. */
data class BackupSong(
    val videoId: String,
    val title: String,
    val uploader: String,
    val isFavourite: Boolean,
    /** SONGS / NAAT / QAWWALI, or null when the backup predates categories. */
    val category: String? = null,
    val favoritedAt: Long? = null,
    val durationSec: Long = 0L,
    val qualityLabel: String? = null,
    val lyrics: BackupLyrics? = null,
    /** Listening stats (v2.58); 0 / null when the backup predates them. */
    val playCount: Int = 0,
    val lastPlayedAt: Long? = null,
    /** Managed custom-cover file name only, never bytes or a path. */
    val customArtworkFileName: String? = null,
    /** Editable metadata (v2.69); null when the backup predates it. */
    val album: String? = null,
    val releaseYear: Int? = null,
    val genre: String? = null,
    /** Bookmarks/chapters/notes (v2.79); empty in older backups. */
    val bookmarks: List<BackupBookmark> = emptyList(),
    val skipStartMs: Long? = null,
    val skipEndMs: Long? = null,
    val skipUpdatedAt: Long? = null,
    val boostSpeakerDb: Float? = null,
    val boostHeadphoneDb: Float? = null,
    val boostCarDb: Float? = null,
    /** Auto-DJ measurement (v3.60); null in older backups. */
    val djBpm: Float? = null,
    val djEnergy: Float? = null,
    val djConfidence: Float? = null,
    /** v3.72: asal measurement waqt, taake stale purani naap restore par fresh na lage. */
    val djAnalyzedAt: Long? = null,
    /** v4.21: original library-add time; null in older backups. */
    val dateAddedMs: Long? = null,
    /**
     * v4.32: durable AI-download tag only. Taste,
     * tombstones and the AI record never enter a
     * backup — this one boolean is the whole carry.
     */
    val isAiDownload: Boolean = false,
)

/** Pure restore truths (v4.21), unit-tested. */
object BackupRestorePolicy {
    /**
     * A DJ measurement may pin to the file on this phone only
     * when it is plausibly the same recording (duration within
     * 3s, both known) and energy/confidence are real measured
     * values — never invented defaults.
     */
    fun djMeasurementRestorable(
        backupDurationSec: Long,
        existingDurationSec: Long,
        energy: Float?,
        confidence: Float?,
    ): Boolean = backupDurationSec > 0L &&
        existingDurationSec > 0L &&
        kotlin.math.abs(backupDurationSec - existingDurationSec) <= 3L &&
        energy != null && energy.isFinite() &&
        confidence != null && confidence.isFinite()

    /** Earlier add time wins; restore never makes a song newer. */
    fun mergedDateAddedMs(existingMs: Long, backupMs: Long?): Long =
        if (backupMs != null && backupMs > 0L &&
            (existingMs <= 0L || backupMs < existingMs)
        ) backupMs else existingMs
}

/**
 * Merged listening stats for one track: the higher play count and
 * the later last-played win, so restoring a backup can never erase
 * listening that happened on this phone after the backup was made.
 * Pure, so the rule is unit-tested.
 */
fun mergePlayStats(
    existingCount: Int,
    existingLastPlayedAt: Long?,
    backupCount: Int,
    backupLastPlayedAt: Long?,
): Pair<Int, Long?> {
    val count = maxOf(existingCount, backupCount).coerceAtLeast(0)
    val last = listOfNotNull(existingLastPlayedAt, backupLastPlayedAt)
        .filter { it > 0L }
        .maxOrNull()
    return count to last
}

/**
 * How many fill-only detail groups importing [backup] into
 * [existing] would restore (v4.36) — the exact groups and
 * policies `importJson` counts in
 * [ImportResult.metadataRestored], computed without
 * mutating anything so the preview can promise the same
 * number. One count per group, never per field: the
 * album/year/genre/title/uploader fill is one group, the
 * three boost fills are one, the DJ measurement is one.
 * [artworkRelinkable] is the preview's read-only check
 * that the managed cover copy still exists on this phone;
 * import counts the group only when the copy really lands.
 * Keep in step with the import increments.
 */
fun metadataRestoreCount(
    existing: Song,
    backup: BackupSong,
    artworkRelinkable: Boolean,
): Int {
    var count = 0
    // Favourited-at fill (the favourite itself is counted
    // separately, never as metadata).
    if (existing.isFavourite && existing.favoritedAt == null &&
        backup.favoritedAt != null
    ) {
        count++
    }
    if (existing.durationSec <= 0L && backup.durationSec > 0L) {
        count++
    }
    if (existing.qualityLabel.isNullOrBlank() &&
        !backup.qualityLabel.isNullOrBlank()
    ) {
        count++
    }
    val filledAlbum = existing.album ?: backup.album
    val filledYear = existing.releaseYear ?: backup.releaseYear
    val filledGenre = existing.genre ?: backup.genre
    val filledTitle = existing.title.ifBlank { backup.title }
    val filledUploader = existing.uploader.ifBlank {
        backup.uploader
    }
    if (filledAlbum != existing.album ||
        filledYear != existing.releaseYear ||
        filledGenre != existing.genre ||
        filledTitle != existing.title ||
        filledUploader != existing.uploader
    ) {
        count++
    }
    if (existing.customArtworkPath.isNullOrBlank() &&
        backup.customArtworkFileName != null &&
        artworkRelinkable
    ) {
        count++
    }
    val (mergedCount, mergedLast) = mergePlayStats(
        existing.playCount,
        existing.lastPlayedAt,
        backup.playCount,
        backup.lastPlayedAt,
    )
    if (mergedCount != existing.playCount ||
        mergedLast != existing.lastPlayedAt
    ) {
        count++
    }
    if (backup.isAiDownload && !existing.isAiDownload) count++
    val backupSkipNewer = (backup.skipUpdatedAt ?: 0L) >
        (existing.skipUpdatedAt ?: 0L)
    if (backupSkipNewer &&
        (backup.skipStartMs != existing.skipStartMs ||
            backup.skipEndMs != existing.skipEndMs)
    ) {
        count++
    }
    if ((existing.boostSpeakerDb ?: backup.boostSpeakerDb) !=
        existing.boostSpeakerDb ||
        (existing.boostHeadphoneDb ?: backup.boostHeadphoneDb) !=
        existing.boostHeadphoneDb ||
        (existing.boostCarDb ?: backup.boostCarDb) !=
        existing.boostCarDb
    ) {
        count++
    }
    if (BackupRestorePolicy.mergedDateAddedMs(
            existing.dateAdded, backup.dateAddedMs,
        ) != existing.dateAdded
    ) {
        count++
    }
    // DJ fill-only, judged against the duration on the row
    // now — exactly as import judges it (its in-memory row
    // still carries the pre-fill duration).
    if (existing.djBpm == null && backup.djBpm != null &&
        BackupRestorePolicy.djMeasurementRestorable(
            backup.durationSec,
            existing.durationSec,
            backup.djEnergy,
            backup.djConfidence,
        )
    ) {
        count++
    }
    return count
}

/** One custom library as stored in a backup, songs in playlist order. */
data class BackupLibrary(
    val name: String,
    val songVideoIds: List<String>,
    /** Managed custom-cover file name only, never bytes or a path. */
    val customArtworkFileName: String? = null,
    /**
     * Category-exact membership (v3.83): "CATEGORY:videoId" in
     * playlist order. Empty in old backups, where [songVideoIds]
     * alone decides (any live copy, the pre-v3.83 behaviour).
     */
    val songKeys: List<String> = emptyList(),
)

/** Encode one playlist membership key (v3.83). */
fun backupSongKey(category: String, videoId: String): String =
    "$category:$videoId"

/**
 * Decode a playlist membership key; null when the category is
 * not a real section or the id is blank (hand-edited guard).
 */
fun parseBackupSongKey(key: String): Pair<String, String>? {
    val sep = key.indexOf(':')
    if (sep <= 0) return null
    val category = key.substring(0, sep)
    val videoId = key.substring(sep + 1)
    if (videoId.isBlank() ||
        ContentCategory.entries.none { it.name == category }
    ) {
        return null
    }
    return category to videoId
}

/**
 * Ids whose playlist key is present but carries an
 * unknown section (v4.44): the key exists, so the
 * member is NOT a legacy ids-only member and must
 * never claim any copy on the phone. Only a member
 * with no key at all is legacy.
 */
fun backupLibraryUnknownKeyIds(
    songKeys: List<String>,
): Set<String> = songKeys.mapNotNull { key ->
    if (parseBackupSongKey(key) != null) {
        null
    } else {
        key.substringAfter(':', "")
            .takeIf { it.isNotBlank() }
    }
}.toSet()

/**
 * Library members (v4.24): category-exact keys plus any
 * legacy ids-only member not already represented by a
 * key. One duplicate copy carrying keys must not make
 * the other copy's ids-only members vanish. A member
 * whose key is present-but-unknown (v4.44) is dropped,
 * never read as legacy: legacy is only a truly absent
 * key.
 */
fun backupLibraryMemberKeys(
    library: BackupLibrary,
): List<String> {
    val validKeys = library.songKeys.filter {
        parseBackupSongKey(it) != null
    }
    val keyedIds = validKeys.mapNotNull {
        parseBackupSongKey(it)?.second
    }.toSet()
    val unknownKeyIds =
        backupLibraryUnknownKeyIds(library.songKeys)
    return validKeys + library.songVideoIds
        .filter { it !in keyedIds && it !in unknownKeyIds }
        .map { ":$it" }
}

/** Smart playlists over cap on restore (v4.24). */
fun smartPlaylistsOverflow(
    currentEncoded: String?,
    backupEncoded: String?,
): Int {
    if (backupEncoded.isNullOrBlank()) return 0
    val cur = SmartPlaylistRules.decode(currentEncoded)
    val inc = SmartPlaylistRules.decode(backupEncoded)
    val seen = mutableSetOf<String>()
    val union = (cur + inc).filter { row ->
        seen.add(
            row.rules.category.name + "|" +
                row.name.trim().lowercase(),
        )
    }
    return (union.size - SmartPlaylistRules.MAX_PLAYLISTS)
        .coerceAtLeast(0)
}

/** How one backup song resolves against the copies on the phone. */
enum class BackupSongResolution {
    /** Exact (videoId, category) copy is on the phone. */
    EXACT,

    /**
     * Only the default SONGS copy is here and the backup carries
     * no SONGS copy of this id: lift it to the backup section
     * (the category move the user made on the old phone).
     */
    LIFT_FROM_SONGS,

    /**
     * A differently-categorised copy is here and the backup has
     * no copy in that section: present, category kept.
     */
    KEEP_EXISTING,

    /** No copy this backup row may claim: report missing. */
    MISSING,
}

/**
 * Backup identity is (videoId, category) (v3.83). The same
 * videoId in Songs and Naat is two songs; a backup row may
 * claim another section's copy only for the one safe move
 * (SONGS lift / keep-existing) and only when the backup does
 * not also carry that section's own copy — otherwise the
 * missing copy is reported missing, never merged into the
 * wrong section. A null backup category (v1 backup) claims
 * any live copy, as before.
 */
fun backupSongResolution(
    backupCategory: String?,
    backupCategoriesForId: Set<String?>,
    phoneCategories: Set<String>,
): BackupSongResolution {
    if (phoneCategories.isEmpty()) return BackupSongResolution.MISSING
    if (backupCategory == null) return BackupSongResolution.EXACT
    if (backupCategory in phoneCategories) {
        return BackupSongResolution.EXACT
    }
    val songs = ContentCategory.SONGS.name
    if (songs in phoneCategories && songs !in backupCategoriesForId) {
        return BackupSongResolution.LIFT_FROM_SONGS
    }
    val claimable = phoneCategories - backupCategoriesForId
        .filterNotNull().toSet()
    return if (claimable.isNotEmpty()) {
        BackupSongResolution.KEEP_EXISTING
    } else {
        BackupSongResolution.MISSING
    }
}

/**
 * One podcast subscription as stored in a backup (v3.72):
 * identity and the user's own toggles only. The show title,
 * seen episode ids and check state deliberately never travel
 * (privacy + no flood on restore; see file header).
 */
data class BackupPodcastSubscription(
    /** Canonical channel/playlist URL (planner-normalised). */
    val url: String,
    val autoDownload: Boolean = false,
    val autoWifiOnly: Boolean = true,
    val addedAtMs: Long = 0L,
    /**
     * Charging-only auto rule (v4.58 slice C).
     * An older backup carries no key and reads
     * false; the restrictive merge ORs it, so a
     * backup can turn it on, never off.
     */
    val autoChargingOnly: Boolean = false,
    /**
     * Per-show auto queue choice 1/3/5 (v4.58
     * slice C). An older backup reads the shipped
     * default 3; the restrictive merge takes the
     * minimum, so a backup can only lower it.
     */
    val autoMaxQueue: Int = 3,
)

/**
 * v4.18: restore can only make auto-download MORE
 * restrictive; a backup never brings mobile-data
 * auto-download onto this phone.
 */
fun restrictiveBackupSubscription(
    sub: BackupPodcastSubscription,
): BackupPodcastSubscription =
    if (sub.autoDownload) sub.copy(autoWifiOnly = true) else sub

/** v4.18: favourites over the cap, counted not silent. */
fun radioFavouritesOverflow(
    currentEncoded: String?,
    backupEncoded: String?,
): Int {
    if (backupEncoded.isNullOrBlank()) return 0
    val radio = com.offerpk.musicdownloader.playback.RadioBrowser
    val merged = radio.mergeStations(
        radio.decodeStations(currentEncoded.orEmpty()),
        radio.decodeStations(backupEncoded),
    )
    return (merged.size - radio.MAX_FAVOURITES).coerceAtLeast(0)
}

/**
 * Cap on subscriptions one backup may carry (hand-edited
 * guard) — the same 500 the subscribe path enforces
 * (v4.36), one constant so the two can never drift apart.
 */
const val MAX_BACKUP_PODCAST_SUBSCRIPTIONS =
    com.offerpk.musicdownloader.download
        .PodcastSubscriptionPlanner.MAX_SUBSCRIPTIONS

/**
 * How many valid new subscriptions fall over the cap
 * (v4.27): counted in the preview, never silently
 * dropped. Duplicates/existing/invalid rows are not
 * overflow — only genuinely new rows past the cap.
 */
fun podcastSubscriptionsOverflow(
    existingUrls: Set<String>,
    backup: List<BackupPodcastSubscription>,
): Int {
    val seen = existingUrls.toMutableSet()
    var validNew = 0
    for (sub in backup) {
        if (sub.url.length > 2048 ||
            sub.url.any { it.code < 32 || it.code == 127 }
        ) {
            continue
        }
        val url = com.offerpk.musicdownloader.download
            .PodcastSubscriptionPlanner
            .normalizeSubscriptionUrl(sub.url) ?: continue
        if (seen.add(url)) validNew++
    }
    // v4.28: cap is TOTAL subscriptions, not new rows —
    // existing 400 + 500 new must not become 900.
    return (existingUrls.size + validNew -
        MAX_BACKUP_PODCAST_SUBSCRIPTIONS).coerceAtLeast(0)
}

/**
 * Which backup subscriptions are genuinely new on this phone:
 * canonicalised, de-duplicated, capped, and never one the phone
 * already has — import adds, it never overwrites or removes.
 * Duplicates of a NEW show merge most-restrictive first
 * (v4.44: auto AND, Wi-Fi OR, through the same
 * [restrictiveBackupByUrl] the existing-show merge uses),
 * so a loose first row can never win over a restrictive
 * duplicate; order is first appearance, and the cap
 * applies after the merge. Preview, summary and owner
 * all read this one list. Pure, so the rule is tested.
 */
fun podcastSubscriptionsToAdd(
    existingUrls: Set<String>,
    backup: List<BackupPodcastSubscription>,
): List<BackupPodcastSubscription> =
    restrictiveBackupByUrl(backup).values
        .filter { it.url !in existingUrls }
        .map {
            it.copy(addedAtMs = it.addedAtMs.coerceAtLeast(0L))
        }
        .take(
            (MAX_BACKUP_PODCAST_SUBSCRIPTIONS -
                existingUrls.size).coerceAtLeast(0),
        )

/**
 * Backup rows by canonical URL for the restrictive merge
 * (v4.27/v4.28), shared by the subscription owner, the
 * restore preview and the import summary so the three can
 * never drift: strict rows only, duplicates merge
 * most-restrictive (auto AND, Wi-Fi OR), never
 * last-duplicate-wins loosening.
 */
fun restrictiveBackupByUrl(
    backup: List<BackupPodcastSubscription>,
): Map<String, BackupPodcastSubscription> {
    val byUrl = mutableMapOf<String, BackupPodcastSubscription>()
    for (sub in backup) {
        if (sub.url.length > 2048 ||
            sub.url.any { it.code < 32 || it.code == 127 }
        ) {
            continue
        }
        val url = com.offerpk.musicdownloader.download
            .PodcastSubscriptionPlanner
            .normalizeSubscriptionUrl(sub.url) ?: continue
        val prev = byUrl[url]
        byUrl[url] = if (prev == null) {
            sub.copy(
                url = url,
                autoMaxQueue = com.offerpk.musicdownloader
                    .download.PodcastSubscriptionPlanner
                    .normalizedAutoMaxQueue(sub.autoMaxQueue),
            )
        } else {
            prev.copy(
                autoDownload = prev.autoDownload &&
                    sub.autoDownload,
                autoWifiOnly = prev.autoWifiOnly ||
                    sub.autoWifiOnly,
                // v4.58 slice C: duplicates merge
                // most-restrictive — charging OR,
                // queue choice minimum.
                autoChargingOnly = prev.autoChargingOnly ||
                    sub.autoChargingOnly,
                autoMaxQueue = minOf(
                    com.offerpk.musicdownloader.download
                        .PodcastSubscriptionPlanner
                        .normalizedAutoMaxQueue(
                            prev.autoMaxQueue,
                        ),
                    com.offerpk.musicdownloader.download
                        .PodcastSubscriptionPlanner
                        .normalizedAutoMaxQueue(
                            sub.autoMaxQueue,
                        ),
                ),
                // Earliest real add time wins (v4.44):
                // a duplicate row with 0 must not erase
                // the show's actual added-at.
                addedAtMs = listOf(
                    prev.addedAtMs, sub.addedAtMs,
                ).filter { it > 0L }.minOrNull() ?: 0L,
            )
        }
    }
    return byUrl
}

/**
 * The toggles an existing subscription ends with after the
 * restrictive merge (v4.27): auto-download off in the
 * backup turns it off here, Wi-Fi-only on in the backup
 * turns it on here, and auto-download that stays on is
 * always Wi-Fi-only after a restore. A backup can never
 * loosen either toggle. Returns autoDownload to
 * autoWifiOnly.
 */
fun restrictiveMergedToggles(
    existingAutoDownload: Boolean,
    existingAutoWifiOnly: Boolean,
    incoming: BackupPodcastSubscription,
): Pair<Boolean, Boolean> =
    (existingAutoDownload && incoming.autoDownload) to
        (existingAutoWifiOnly || incoming.autoWifiOnly ||
            (existingAutoDownload && incoming.autoDownload))

/**
 * The full auto rules an existing subscription
 * ends with after the restrictive merge (v4.58
 * slice C): auto AND, Wi-Fi OR, charging OR,
 * queue choice minimum. A backup can never
 * loosen any of them; lowering the queue choice
 * never cancels already-queued work.
 */
data class RestrictiveMergedAutoRules(
    val autoDownload: Boolean,
    val autoWifiOnly: Boolean,
    val autoChargingOnly: Boolean,
    val autoMaxQueue: Int,
)

fun restrictiveMergedAutoRules(
    existing: BackupPodcastSubscription,
    incoming: BackupPodcastSubscription,
): RestrictiveMergedAutoRules {
    val (auto, wifi) = restrictiveMergedToggles(
        existing.autoDownload,
        existing.autoWifiOnly,
        incoming,
    )
    val planner = com.offerpk.musicdownloader.download
        .PodcastSubscriptionPlanner
    return RestrictiveMergedAutoRules(
        autoDownload = auto,
        autoWifiOnly = wifi,
        autoChargingOnly = existing.autoChargingOnly ||
            incoming.autoChargingOnly,
        autoMaxQueue = minOf(
            planner.normalizedAutoMaxQueue(
                existing.autoMaxQueue,
            ),
            planner.normalizedAutoMaxQueue(
                incoming.autoMaxQueue,
            ),
        ),
    )
}

/**
 * How many subscriptions already on this phone the
 * restrictive merge would tighten (v4.42): the preview
 * used to count only new subscriptions, so a restore
 * that only turned auto-download off / Wi-Fi-only on
 * (and dequeued queued auto episodes) read as "changes
 * nothing". Pure twin of the owner's merge: existing
 * rows match by their stored URL exactly, as the owner
 * matches them.
 */
fun podcastSubscriptionsToRestrict(
    existing: List<BackupPodcastSubscription>,
    backup: List<BackupPodcastSubscription>,
): Int {
    val backupByUrl = restrictiveBackupByUrl(backup)
    if (backupByUrl.isEmpty()) return 0
    return existing.count { current ->
        val incoming = backupByUrl[current.url]
            ?: return@count false
        val merged = restrictiveMergedAutoRules(
            current, incoming,
        )
        merged.autoDownload != current.autoDownload ||
            merged.autoWifiOnly != current.autoWifiOnly ||
            merged.autoChargingOnly !=
            current.autoChargingOnly ||
            merged.autoMaxQueue !=
            com.offerpk.musicdownloader.download
                .PodcastSubscriptionPlanner
                .normalizedAutoMaxQueue(current.autoMaxQueue)
    }
}

/**
 * The undo-journal entries for the restrictions a
 * restore would apply (v4.43): one per existing
 * subscription whose toggles the restrictive merge
 * tightens, before and after, computed with the
 * preview's own policy so preview, summary and
 * journal can never drift. New subscriptions are
 * never journalled — undo never unsubscribes.
 */
fun podcastToggleUndoEntries(
    existing: List<BackupPodcastSubscription>,
    backup: List<BackupPodcastSubscription>,
): List<PodcastToggleUndoEntry> {
    val backupByUrl = restrictiveBackupByUrl(backup)
    if (backupByUrl.isEmpty()) return emptyList()
    val seen = mutableSetOf<String>()
    return existing.mapNotNull { current ->
        if (!seen.add(current.url)) return@mapNotNull null
        val incoming = backupByUrl[current.url]
            ?: return@mapNotNull null
        val merged = restrictiveMergedAutoRules(
            current, incoming,
        )
        val beforeMax = com.offerpk.musicdownloader
            .download.PodcastSubscriptionPlanner
            .normalizedAutoMaxQueue(current.autoMaxQueue)
        if (merged.autoDownload == current.autoDownload &&
            merged.autoWifiOnly == current.autoWifiOnly &&
            merged.autoChargingOnly ==
            current.autoChargingOnly &&
            merged.autoMaxQueue == beforeMax
        ) {
            null
        } else {
            PodcastToggleUndoEntry(
                url = current.url,
                beforeAutoDownload = current.autoDownload,
                beforeAutoWifiOnly = current.autoWifiOnly,
                afterAutoDownload = merged.autoDownload,
                afterAutoWifiOnly = merged.autoWifiOnly,
                beforeAutoChargingOnly =
                    current.autoChargingOnly,
                afterAutoChargingOnly =
                    merged.autoChargingOnly,
                beforeAutoMaxQueue = beforeMax,
                afterAutoMaxQueue = merged.autoMaxQueue,
            )
        }
    }
}

/**
 * Restorable preferences. Every field is nullable: null means the
 * backup does not carry it (older format, or hand-edited away) and
 * import must leave the phone's current value alone.
 */
data class BackupSettings(
    val bluetoothAutoplay: Boolean? = null,
    val carModeOpenOnBluetooth: Boolean? = null,
    val autoResume: Boolean? = null,
    val hindiUrduOnly: Boolean? = null,
    val autoStartShareDownloads: Boolean? = null,
    val downloadQuality: String? = null,
    // Per-section quality (v4.58 slice B), additive:
    // absent in older backups = leave the phone's
    // section choices alone; present = that section's
    // own stored choice (never the global seed spread
    // into a section the user never set apart).
    val songsDownloadQuality: String? = null,
    val naatDownloadQuality: String? = null,
    val qawwaliDownloadQuality: String? = null,
    val wifiOnlyDownloads: Boolean? = null,
    val maxConcurrentDownloads: Int? = null,
    val autoRetryDownloads: Boolean? = null,
    // Download data saver (v2.67) settings; the measured-usage
    // ledger itself is device-local and never backed up.
    val downloadGlobalSpeedLimitKbPerSec: Int? = null,
    val downloadPerDownloadSpeedLimitKbPerSec: Int? = null,
    val mobileDailyBudgetMb: Int? = null,
    val mobileMonthlyBudgetMb: Int? = null,
    val budgetAction: String? = null,
    val wifiUnlimitedDataSaver: Boolean? = null,
    val eqEnabled: Boolean? = null,
    val eqPreset: String? = null,
    val eqCustomBands: String? = null,
    val bassBoost: Int? = null,
    /** 8D Bass player toggle (v3.67); absent = leave as-is. */
    val surround8dEnabled: Boolean? = null,
    /** Songs speed (legacy field name, kept for old backups). */
    val musicSpeed: Float? = null,
    val naatSpeed: Float? = null,
    val qawwaliSpeed: Float? = null,
    /** All-songs default lyrics timing offset, milliseconds. */
    val lyricsGlobalOffsetMs: Long? = null,
    // ---- Added in v3.08 (missing-settings audit) -----------------
    // Whole groups of user settings used to stay behind on the old
    // phone: discover Wi-Fi-only refresh, lyrics alternate
    // language/visibility, automatic EQ presets (per output and
    // per section), track transition/crossfade, loudness
    // normalisation (global + per section), shuffle/smart-shuffle/
    // repeat choices, the download scheduler, the theme, auto-
    // backup frequency/keep (the folder itself is device-local and
    // never travels), and the user's own saved searches, smart
    // playlist rules and listening goals. All nullable like the
    // rest: absent = the backup says nothing, leave the phone's
    // value alone. A per-section EQ override or alternate-language
    // that is absent likewise leaves the phone's choice in place
    // (merge, never a silent clear).
    val discoverWifiOnlyRefresh: Boolean? = null,
    val lyricsAlternateLanguageTag: String? = null,
    val lyricsAlternateVisible: Boolean? = null,
    val eqAutoOutput: Boolean? = null,
    val eqSpeakerPreset: String? = null,
    val eqWiredPreset: String? = null,
    val eqBluetoothPreset: String? = null,
    val eqSongsPreset: String? = null,
    val eqNaatPreset: String? = null,
    val eqQawwaliPreset: String? = null,
    val transitionMode: String? = null,
    // Added in v3.33 (Gemini P6): audio-focus duck/pause
    // choice. Absent in older backups = leave the
    // phone's choice alone, like every field here.
    val focusDuckMode: String? = null,
    val crossfadeSeconds: Int? = null,
    val crossfadeAllowNaatQawwali: Boolean? = null,
    val loudnessEnabled: Boolean? = null,
    val loudnessSongs: Boolean? = null,
    val loudnessNaat: Boolean? = null,
    val loudnessQawwali: Boolean? = null,
    val shuffleEnabled: Boolean? = null,
    val smartShuffleEnabled: Boolean? = null,
    val smartShuffleFixedSeedEnabled: Boolean? = null,
    val smartShuffleSeed: Long? = null,
    val playbackRepeatMode: Int? = null,
    val scheduleEnabled: Boolean? = null,
    val scheduleWindowStartMinute: Int? = null,
    val scheduleWindowEndMinute: Int? = null,
    val scheduleQuietEnabled: Boolean? = null,
    val scheduleQuietStartMinute: Int? = null,
    val scheduleQuietEndMinute: Int? = null,
    val scheduleRequireWifi: Boolean? = null,
    val scheduleRequireCharging: Boolean? = null,
    val scheduleScope: String? = null,
    /** Theme Studio encoded line; empty = factory theme. */
    val themeStudio: String? = null,
    val radioFavourites: String? = null,
    val ambientVolumes: String? = null,
    /**
     * Default 100 entries hidden from the list (v3.67), encoded
     * by Default100Policy. Absent in older backups = leave the
     * phone's hidden set alone; restoring it only hides list
     * entries, never deletes a song or file.
     */
    val default100HiddenIds: String? = null,
    val autoBackupFrequency: String? = null,
    val autoBackupKeep: Int? = null,
    /** Encoded saved searches / smart playlists / listening goals. */
    val savedSearches: String? = null,
    val smartPlaylists: String? = null,
    val listeningGoals: String? = null,
    /** Aggregate seconds/day/section only; no titles or ids. */
    val listeningHistory: String? = null,
    val boostSpeakerDb: Float? = null,
    val boostHeadphoneDb: Float? = null,
    val boostCarDb: Float? = null,
    val carAutoSource: String? = null,
    val carAutoPlaylistName: String? = null,
    val carAutoIdleOnly: Boolean? = null,
    val carAutoWindowEnabled: Boolean? = null,
    val carAutoWindowStartMinute: Int? = null,
    val carAutoWindowEndMinute: Int? = null,
    val autoDjMode: String? = null,
    val autoDjSource: String? = null,
    val autoDjCrossfadeSeconds: Int? = null,
    // Podcast language (v3.67 Hissa 5): "original"/"urdu" and
    // the original-voice choice under Urdu, "muted"/"low".
    // Absent in older backups = leave the phone's choice alone.
    val podcastLanguage: String? = null,
    val podcastUrduOriginalVolume: String? = null,
    /**
     * AI switches only (v3.69 backup truth): the Gemini key,
     * taste profile, tombstones and AI record NEVER enter
     * backup. Absent in older backups = leave the phone's
     * switches exactly as they are.
     */
    val aiDailySongsEnabled: Boolean? = null,
    val aiDailyWifiOnly: Boolean? = null,
    // Privacy switches (v3.75): auto-network choices travel
    // with the backup so restore never silently turns them
    // back on. Absent in older backups = leave as-is.
    val aiPodcastAutoNetworkEnabled: Boolean? = null,
    val aiIndexAutoNetworkEnabled: Boolean? = null,
    val aiAutoNetworkWifiOnly: Boolean? = null,
    /**
     * App language (v4.33): AppLanguage stored form
     * ("phone"/"urdu"/"english"). Absent in older backups
     * = leave the phone's language exactly as it is, so
     * restoring an old backup never flips the language.
     */
    val appLanguage: String? = null,
    /**
     * Library sort (v4.33): LibrarySort name. Absent =
     * leave the phone's sort alone, like every field here.
     */
    val librarySortName: String? = null,
    /**
     * Lyrics text size in sp (v4.36): 14/16/20/24 only.
     * Absent in older backups = leave this phone's size
     * exactly as it is, like every field here.
     */
    val lyricsFontSizeSp: Int? = null,
    /** TalkBack announces each synced lyrics line (v4.36). */
    val lyricsTalkBackAnnounce: Boolean? = null,
    /** Dim Now Playing while a sleep timer runs (v4.36). */
    val sleepDimEnabled: Boolean? = null,
    /**
     * Podcast playback speed (v4.36): one of the offered
     * podcast speeds only. The resume link/position never
     * travel — this one preference is the whole carry.
     * Absent = leave this phone's speed alone.
     */
    val podcastSpeed: Float? = null,
    /**
     * Podcast backlog-prefetch opt-in (v4.38): the switch
     * only. Absent in older backups = leave this phone's
     * choice exactly as it is; the Gemini key, taste
     * profile and tombstones still never travel.
     */
    val podcastBacklogPrefetchEnabled: Boolean? = null,
    /**
     * Facebook tab choice (v4.53 Core 4):
     * FacebookDownloadOptions Mode / VideoQuality
     * names, strict — an unknown name is ignored,
     * never guessed. Absent in older backups =
     * leave this phone's Facebook choice alone.
     * The choice lives in the Facebook engine's
     * own prefs, so it travels through the
     * provider/restorer hook like podcast speed.
     */
    val facebookMode: String? = null,
    val facebookVideoQuality: String? = null,
    /**
     * Sleep finish-track choice (v4.53 Core 4):
     * the flag only. The armed deadline/total
     * never travel, so restoring it can never arm
     * a timer on this phone. Absent = leave as-is.
     */
    val sleepTimerFinishTrack: Boolean? = null,
)

/** A whole parsed backup document. */
data class BackupData(
    val version: Int,
    val exportedAt: Long,
    val songs: List<BackupSong>,
    val libraries: List<BackupLibrary>,
    val settings: BackupSettings? = null,
    /**
     * Podcast subscriptions (v3.72). Null = the backup predates
     * them and says nothing; import leaves the phone's list
     * alone. Empty = the backup carried none.
     */
    val podcastSubscriptions: List<BackupPodcastSubscription>? = null,
    /** v3.96: true only when a present checksum verified. */
    val integrityVerified: Boolean = false,
    /** Present-but-unknown category rows dropped (v4.09). */
    val droppedUnknownCategorySongs: Int = 0,
    /** Bookmarks dropped for unknown category (v4.11). */
    val droppedUnknownCategoryBookmarks: Int = 0,
    /** Duplicate song rows merged field-wise (v4.24). */
    val duplicateSongRowsMerged: Int = 0,
    /** Duplicate library rows merged (v4.24). */
    val duplicateLibraryRowsMerged: Int = 0,
    /** Bookmarks past the per-track cap (v4.24). */
    val duplicateBookmarksOverCap: Int = 0,
)

/** What an import actually did, for showing the user a summary. */
data class ImportResult(
    /** Songs already on the phone whose favourite flag was restored. */
    val favouritesRestored: Int,
    /** Libraries that did not exist yet and were created. */
    val librariesCreated: Int,
    /** Song-to-library links (re)made for songs present on the phone. */
    val songsLinkedToLibraries: Int,
    /**
     * Backup songs not downloaded on this phone yet. Nothing was
     * downloaded for them; the caller decides whether to offer that.
     */
    val missingSongs: List<BackupSong>,
    /** Default-SONGS tracks that took the backup's NAAT/QAWWALI. */
    val categoriesRestored: Int = 0,
    /**
     * Tracks whose category move was attempted through the
     * category-move hook and did not land (v3.85): the label
     * stayed exactly as it was, counted here so the summary
     * never claims a move that did not happen.
     */
    val categoryMoveFailures: Int = 0,
    /** Tracks whose on-phone category differed and was kept as-is. */
    val categoryConflictsKept: Int = 0,
    /** Tracks whose missing lyrics (or missing half) were filled in. */
    val lyricsRestored: Int = 0,
    /** Tracks whose differing on-phone lyrics were kept, not replaced. */
    val lyricsKeptExisting: Int = 0,
    /** Missing songs that carry lyrics, restored once downloaded + re-imported. */
    val lyricsForMissingSongs: Int = 0,
    /** Preference values actually changed by the restore. */
    val settingsRestored: Int = 0,
    /** Tracks whose missing duration/quality/favourited-at was filled in. */
    val metadataRestored: Int = 0,
    /** Bookmarks/chapters/notes added (add-only; duplicates skipped). */
    val bookmarksRestored: Int = 0,
    /** Missing songs that carry bookmarks, restored on re-import. */
    val bookmarksForMissingSongs: Int = 0,
    /** Podcast subscriptions added (add-only; existing kept). */
    val podcastSubscriptionsRestored: Int = 0,
    /**
     * Existing subscriptions the restrictive merge
     * tightened (v4.42): auto-download turned off and/or
     * Wi-Fi-only turned on, queued auto episodes
     * dequeued by the owner. Counted with the preview's
     * own policy against the snapshot taken just before
     * the merge, so summary and preview agree.
     */
    val podcastSubscriptionsRestricted: Int = 0,
    /**
     * Inverse of everything this restore changed (v3.08), for the
     * guarded undo. Null when nothing changed. Also persisted by
     * the manager, so undo survives closing the summary.
     */
    val undoJournal: RestoreUndoJournal? = null,
    /**
     * Whether [undoJournal] really landed on disk
     * (v4.44). False when the journal write (or the
     * clear of the previous journal for a no-change
     * restore) failed: the summary must say the undo
     * was not saved, and whatever older journal is
     * still on disk must never be presented as this
     * restore's undo. The in-memory [undoJournal]
     * itself stays usable from the summary.
     */
    val undoJournalPersisted: Boolean = true,
) {
    /** Summary must disclose a journal that did not land. */
    val undoJournalNotSaved: Boolean
        get() = !undoJournalPersisted
}

/**
 * One journal persist attempt's truth (v4.44): the
 * journal assembled for this restore and whether it
 * really landed (or, for a no-change restore, whether
 * the previous journal really cleared). A failed
 * write never masquerades as a saved undo.
 */
data class UndoJournalPersistOutcome(
    val journal: RestoreUndoJournal?,
    val persisted: Boolean,
)

/**
 * One missing backup song the user may opt to download
 * (v4.34): a clean YouTube id plus the exact section the
 * backup recorded, so the download lands in its own
 * Songs/Naat/Qawwali section and never mixes. [isAiDownload]
 * carries the backup's durable AI tag for the pending-mark
 * store; it is restored only when this exact
 * (videoId, category) pair lands.
 */
data class BackupMissingDownloadItem(
    val videoId: String,
    val category: ContentCategory,
    val title: String,
    val uploader: String,
    val durationSec: Long,
    val isAiDownload: Boolean,
) {
    /** The only link a backup can honestly rebuild. */
    val watchUrl: String
        get() = "https://www.youtube.com/watch?v=$videoId"
}

/**
 * The whole opt-in offer, counted truthfully (v4.34):
 * [items] may be downloaded; every other unique missing
 * row is counted in exactly one exclusion bucket, so
 * items + buckets always add up to the unique missing
 * count the summary reported. Nothing is guessed.
 */
data class BackupMissingDownloadPlan(
    val items: List<BackupMissingDownloadItem>,
    /**
     * Rows a backup cannot download: Instagram ("ig-"),
     * web ("web-"), Facebook ("fb-") and TikTok numeric
     * ids carry no YouTube link in the backup, and no
     * other id shape is trusted either.
     */
    val notDownloadableCount: Int,
    /**
     * Rows left out because this phone tombstoned that
     * AI song in that section: a bulk offer must never
     * bring back what the user removed here. A manual
     * link stays the user's own decision.
     */
    val tombstonedCount: Int,
    /**
     * Rows whose backup records no section (pre-category
     * backup): downloading would mean guessing
     * Songs/Naat/Qawwali, so they are left out and said.
     */
    val unknownCategoryCount: Int,
    /**
     * Rows held back because this phone's removed-AI
     * record (tombstones / user-removed / dismissed)
     * could not be read (v4.42): unreadable is not
     * empty, so nothing is offered in bulk until the
     * record can be checked — a removed AI song must
     * never come back through a bulk offer. Rows that
     * are not downloadable or carry no section keep
     * their own buckets; every other unique row lands
     * here, so the buckets still add up.
     */
    val heldUnreadableCount: Int = 0,
) {
    val total: Int get() = items.size

    /** Exact per-section count for the confirm dialog. */
    fun countFor(category: ContentCategory): Int =
        items.count { it.category == category }

    /** Offered rows whose AI tag must survive the landing. */
    val aiTagCount: Int get() = items.count { it.isAiDownload }

    val excludedCount: Int
        get() = notDownloadableCount + tombstonedCount +
            unknownCategoryCount + heldUnreadableCount
}

/**
 * Pure eligibility planner for the missing-songs download
 * offer (v4.34). No IO, no engine, no guessing:
 *  - only a clean 11-character YouTube videoId is
 *    downloadable; "ig-"/"web-"/"fb-" prefixed ids and
 *    all-numeric (TikTok) ids are counted, never
 *    reinterpreted as a YouTube id;
 *  - the section must be recorded in the backup
 *    (strict parse, unknown never reads as Songs);
 *  - a row this phone tombstoned in that section is
 *    excluded via the caller's category-scoped check;
 *  - duplicate (videoId, category) rows collapse into
 *    one item (the AI tag merges upward), while the
 *    same videoId in two sections stays two items —
 *    the pair is the identity, as everywhere else.
 */
object BackupMissingDownloadPlanner {

    private val CLEAN_ID = Regex("[A-Za-z0-9_-]{11}")

    /** Prefixes other platforms stamp on library ids. */
    private val FOREIGN_PREFIXES = listOf(
        "ig-", "web-", "fb-", "tiktok",
    )

    /**
     * True only for an id that can honestly rebuild a
     * YouTube watch link. An 11-character "ig-…" id
     * passes the charset alone, so the foreign prefixes
     * and the all-numeric TikTok shape are refused
     * explicitly, before the charset is trusted.
     */
    fun isCleanYouTubeVideoId(videoId: String): Boolean {
        val id = videoId.trim()
        if (id.length != 11) return false
        val lower = id.lowercase()
        if (FOREIGN_PREFIXES.any { lower.startsWith(it) }) {
            return false
        }
        if (id.all { it.isDigit() }) return false
        return CLEAN_ID.matches(id)
    }

    fun plan(
        missing: List<BackupSong>,
        /**
         * False when the removed-AI record could not be
         * read at all (v4.42): fail closed — no offer
         * rows, would-be rows counted held instead.
         * A genuinely empty record is readable and
         * offers exactly as before.
         */
        removalRecordReadable: Boolean = true,
        isTombstoned: (BackupSong, ContentCategory) -> Boolean =
            { _, _ -> false },
    ): BackupMissingDownloadPlan {
        // Collapse duplicate rows first so every bucket
        // counts unique songs, matching the summary.
        val unique = linkedMapOf<String, BackupSong>()
        for (song in missing) {
            val key = backupSongKey(
                song.category ?: "", song.videoId.trim(),
            )
            val prior = unique[key]
            unique[key] = if (prior == null) {
                song
            } else {
                prior.copy(
                    title = prior.title.ifBlank { song.title },
                    uploader = prior.uploader
                        .ifBlank { song.uploader },
                    durationSec = if (prior.durationSec > 0L) {
                        prior.durationSec
                    } else {
                        song.durationSec
                    },
                    isAiDownload = prior.isAiDownload ||
                        song.isAiDownload,
                )
            }
        }
        val items = mutableListOf<BackupMissingDownloadItem>()
        var notDownloadable = 0
        var tombstoned = 0
        var unknownCategory = 0
        var heldUnreadable = 0
        for (song in unique.values) {
            val videoId = song.videoId.trim()
            if (!isCleanYouTubeVideoId(videoId)) {
                notDownloadable++
                continue
            }
            val category = ContentCategory
                .parseStrict(song.category)
            if (category == null) {
                unknownCategory++
                continue
            }
            if (!removalRecordReadable) {
                // Fail closed (v4.42): without the
                // removed-AI record we cannot prove this
                // row was not removed here, so it is
                // held, never offered.
                heldUnreadable++
                continue
            }
            if (isTombstoned(song, category)) {
                tombstoned++
                continue
            }
            items += BackupMissingDownloadItem(
                videoId = videoId,
                category = category,
                title = song.title,
                uploader = song.uploader,
                durationSec = song.durationSec,
                isAiDownload = song.isAiDownload,
            )
        }
        return BackupMissingDownloadPlan(
            items = items,
            notDownloadableCount = notDownloadable,
            tombstonedCount = tombstoned,
            unknownCategoryCount = unknownCategory,
            heldUnreadableCount = heldUnreadable,
        )
    }
}

/**
 * What the engine honestly did with the offered items
 * (v4.34), counted for the outcome dialog. Gates are
 * never bypassed for a bulk restore, so held is a
 * normal, reported result — not a failure hidden
 * inside "queued".
 */
data class BackupMissingDownloadOutcomes(
    /** Accepted: in the queue or duplicate-checking. */
    val queued: Int,
    /** Held by the Wi-Fi / budget / schedule gates. */
    val held: Int,
    /** The exact pair was already queued. */
    val already: Int,
    /** Nothing was started for these. */
    val notStarted: Int,
) {
    val total: Int
        get() = queued + held + already + notStarted

    companion object {
        fun count(
            outcomes: List<ShareDownloadOutcome>,
        ): BackupMissingDownloadOutcomes {
            var queued = 0
            var held = 0
            var already = 0
            var notStarted = 0
            for (outcome in outcomes) {
                when (outcome) {
                    ShareDownloadOutcome.QUEUED,
                    ShareDownloadOutcome.CHECKING_DUPLICATE ->
                        queued++
                    ShareDownloadOutcome.WAITING_WIFI,
                    ShareDownloadOutcome.WAITING_BUDGET,
                    ShareDownloadOutcome.WAITING_SCHEDULE,
                    ShareDownloadOutcome.HELD_SAVED ->
                        held++
                    ShareDownloadOutcome.ALREADY_QUEUED ->
                        already++
                    ShareDownloadOutcome.PAUSED_NOT_SAVED,
                    ShareDownloadOutcome.HELD_REFUSED_FULL,
                    ShareDownloadOutcome.NOT_STARTED ->
                        notStarted++
                }
            }
            return BackupMissingDownloadOutcomes(
                queued = queued,
                held = held,
                already = already,
                notStarted = notStarted,
            )
        }

        /**
         * True when the engine took the item into its
         * pipeline, so a pending AI-tag mark may wait
         * for its landing. A not-started item earns no
         * mark: nothing is on its way.
         */
        fun accepted(outcome: ShareDownloadOutcome): Boolean =
            outcome != ShareDownloadOutcome.NOT_STARTED &&
                outcome != ShareDownloadOutcome.PAUSED_NOT_SAVED &&
                outcome != ShareDownloadOutcome.HELD_REFUSED_FULL
    }
}

/** How a backup category merges into the category already on the phone. */
enum class CategoryMerge { APPLY, KEEP_EXISTING, NO_CHANGE }

/**
 * Category merge policy (see file header): the backup may only lift a
 * track out of the default SONGS bucket; it never moves a track the
 * user has already categorised on this phone, and an absent category
 * (v1 backup) changes nothing.
 */
fun categoryMerge(existingCategory: String, backupCategory: String?): CategoryMerge =
    when {
        backupCategory == null -> CategoryMerge.NO_CHANGE
        backupCategory == existingCategory -> CategoryMerge.NO_CHANGE
        existingCategory == ContentCategory.SONGS.name -> CategoryMerge.APPLY
        else -> CategoryMerge.KEEP_EXISTING
    }

/**
 * May a backup playlist member key claim this phone copy
 * (v4.14)? Only an exact-category copy, a legacy key, or a
 * SONGS copy whose category lift really succeeded. A
 * KEEP_EXISTING copy (backup NAAT, phone QAWWALI) or a
 * failed lift must never be linked into the backup
 * category's playlist — that mixes sections. Preview
 * passes liftSucceeded=null (lift not attempted yet, an
 * APPLY merge is assumed to land).
 */
fun backupPlaylistKeyClaimable(
    existingCategory: String,
    backupCategory: String?,
    liftSucceeded: Boolean?,
): Boolean = when {
    backupCategory == null -> true
    backupCategory == existingCategory -> true
    existingCategory == ContentCategory.SONGS.name ->
        liftSucceeded != false
    else -> false
}

/** Outcome of merging backup lyrics into lyrics already on the phone. */
data class LyricsMerge(
    val syncedLrc: String?,
    val plainLyrics: String?,
    /** True when the merged result differs from what is on the phone. */
    val changed: Boolean,
    /** True when a differing on-phone half was kept over the backup's. */
    val keptExistingConflict: Boolean,
    val isCustom: Boolean = false,
    val offsetMs: Long = 0L,
    val hasOffsetProfile: Boolean = false,
    /** Merged translation/transliteration (v2.83), already stripped
     * when stale against the merged original. */
    val alternate: LyricsAlternate? = null,
)

/**
 * Lyrics merge policy: fill only the missing half, never replace a
 * half that is already there — with one exception that protects the
 * user's own words across phones: custom (pasted) lyrics in the
 * backup replace merely-fetched lyrics on the phone, while fetched
 * lyrics in a backup never replace custom lyrics on the phone. The
 * timing offset follows whichever side's lyrics win, or fills in
 * when the phone has none set.
 */
fun mergeLyrics(existing: BackupLyrics?, backup: BackupLyrics?): LyricsMerge {
    // Alternate (translation/transliteration) merge: the phone's own
    // alternate always wins; the backup's only fills a gap, and only
    // while its checksum still matches the merged original — a stale
    // alternate is stripped, never shown against different words.
    fun pickAlternate(
        mergedSynced: String?,
        mergedPlain: String?,
        preferred: LyricsAlternate?,
        fallback: LyricsAlternate?,
    ): LyricsAlternate? {
        val original = LyricsTranslation.originalText(mergedSynced, mergedPlain)
        return LyricsTranslation.currentOrNull(preferred, original)
            ?: LyricsTranslation.currentOrNull(fallback, original)
    }
    if (backup == null) {
        return LyricsMerge(
            existing?.syncedLrc, existing?.plainLyrics, false, false,
            existing?.isCustom ?: false, existing?.offsetMs ?: 0L,
            existing?.hasOffsetProfile ?: false,
            alternate = existing?.alternate(),
        )
    }
    if (existing == null) {
        return LyricsMerge(
            backup.syncedLrc, backup.plainLyrics, true, false,
            backup.isCustom, LyricsOffset.clamp(backup.offsetMs),
            backup.hasOffsetProfile,
            alternate = pickAlternate(
                backup.syncedLrc, backup.plainLyrics,
                backup.alternate(), null,
            ),
        )
    }
    if (existing.isCustom && !backup.isCustom) {
        val differs = backup.syncedLrc != null &&
            backup.syncedLrc != existing.syncedLrc ||
            backup.plainLyrics != null &&
            backup.plainLyrics != existing.plainLyrics
        // Still fill a half the custom lyrics do not have.
        val synced = existing.syncedLrc ?: backup.syncedLrc
        val plain = existing.plainLyrics ?: backup.plainLyrics
        val alternate = pickAlternate(
            synced, plain, existing.alternate(), backup.alternate(),
        )
        return LyricsMerge(
            synced, plain,
            changed = synced != existing.syncedLrc ||
                plain != existing.plainLyrics ||
                alternate != existing.alternate(),
            keptExistingConflict = differs,
            isCustom = true,
            offsetMs = existing.offsetMs,
            hasOffsetProfile = existing.hasOffsetProfile,
            alternate = alternate,
        )
    }
    if (backup.isCustom && !existing.isCustom) {
        val synced = backup.syncedLrc ?: existing.syncedLrc
        val plain = backup.plainLyrics ?: existing.plainLyrics
        // The backup's custom original wins, so its alternate is
        // preferred; the phone's alternate survives only if it still
        // matches the merged original.
        val alternate = pickAlternate(
            synced, plain, backup.alternate(), existing.alternate(),
        )
        return LyricsMerge(
            synced, plain,
            changed = synced != existing.syncedLrc ||
                plain != existing.plainLyrics || !existing.isCustom ||
                LyricsOffset.clamp(backup.offsetMs) != existing.offsetMs ||
                backup.hasOffsetProfile != existing.hasOffsetProfile ||
                alternate != existing.alternate(),
            keptExistingConflict = false,
            isCustom = true,
            offsetMs = LyricsOffset.clamp(backup.offsetMs),
            hasOffsetProfile = backup.hasOffsetProfile,
            alternate = alternate,
        )
    }
    var changed = false
    var conflict = false
    val synced = when {
        existing.syncedLrc != null -> {
            if (backup.syncedLrc != null && backup.syncedLrc != existing.syncedLrc) {
                conflict = true
            }
            existing.syncedLrc
        }
        backup.syncedLrc != null -> {
            changed = true
            backup.syncedLrc
        }
        else -> null
    }
    val plain = when {
        existing.plainLyrics != null -> {
            if (backup.plainLyrics != null && backup.plainLyrics != existing.plainLyrics) {
                conflict = true
            }
            existing.plainLyrics
        }
        backup.plainLyrics != null -> {
            changed = true
            backup.plainLyrics
        }
        else -> null
    }
    // A saved per-song profile on the phone wins as-is (explicit 0
    // included); only a track still following the default adopts
    // the backup's profile.
    val offsetMs: Long
    val hasOffsetProfile: Boolean
    if (existing.hasOffsetProfile) {
        offsetMs = existing.offsetMs
        hasOffsetProfile = true
    } else {
        offsetMs = LyricsOffset.clamp(backup.offsetMs)
        hasOffsetProfile = backup.hasOffsetProfile
    }
    if (offsetMs != existing.offsetMs ||
        hasOffsetProfile != existing.hasOffsetProfile
    ) {
        changed = true
    }
    val isCustom = existing.isCustom || backup.isCustom
    if (isCustom != existing.isCustom) changed = true
    val alternate = pickAlternate(
        synced, plain, existing.alternate(), backup.alternate(),
    )
    if (alternate != existing.alternate()) changed = true
    return LyricsMerge(
        synced, plain, changed, conflict, isCustom, offsetMs,
        hasOffsetProfile, alternate,
    )
}

/**
 * Import bounds (v3.74): a hand-edited or hostile backup cannot
 * make import walk unbounded rows/text or smuggle wrong-typed
 * values through org.json coercion ("true" the string is not a
 * boolean, 123 the number is not a title). Caps sit far above
 * any real library this app exports, so old backups parse
 * exactly as before; only impossible rows drop, never fatal
 * except a document past the total size cap.
 */
object BackupImportPolicy {
    const val MAX_JSON_CHARS = 32 * 1024 * 1024
    const val MAX_SONGS = 20_000
    const val MAX_LIBRARIES = 2_000
    const val MAX_IDS_PER_LIBRARY = 20_000
    const val MAX_ID_CHARS = 128
    const val MAX_TITLE_CHARS = 512
    const val MAX_NAME_CHARS = 200
    /** 2100-01-01: timestamps past this are hand-edited nonsense. */
    const val MAX_TIMESTAMP_MS = 4_102_444_800_000L
    const val MAX_LYRICS_CHARS = 200_000
    const val MAX_BOOKMARK_SCAN = 5_000
    /** Encrypted envelope cap: base64 of a max plain backup. */
    const val MAX_FILE_BYTES = 48L * 1024 * 1024

    /**
     * Export byte-cap truth (v4.49 Core 8): chars are
     * not bytes — Urdu/Arabic text is 2 UTF-8 bytes
     * per char, so a document inside MAX_JSON_CHARS
     * could still pass MAX_FILE_BYTES and produce a
     * file our own bounded importer/read-back refuses.
     * Plain export and the encrypted envelope alike
     * must fit the file cap in UTF-8 bytes before any
     * write; exactly at the cap fits.
     */
    fun fitsFileByteCap(
        text: String,
        maxBytes: Long = MAX_FILE_BYTES,
    ): Boolean =
        BoundedTextReader.utf8Length(text) <= maxBytes

    /** Typed TOO_LARGE when [text] passes the byte cap. */
    fun requireFitsFileByteCap(
        text: String,
        maxBytes: Long = MAX_FILE_BYTES,
    ) {
        if (!fitsFileByteCap(text, maxBytes)) {
            throw BackupException(
                BackupErrorCode.TOO_LARGE,
                "Backup is too large to restore safely",
            )
        }
    }

    fun strictString(value: Any?, maxChars: Int): String =
        (value as? String)?.trim()
            ?.takeIf { it.length <= maxChars && '\u0000' !in it }
            ?: ""

    fun strictBoolean(value: Any?, default: Boolean): Boolean =
        value as? Boolean ?: default

    fun strictLong(value: Any?, default: Long = 0L): Long =
        (value as? Number)?.let {
            val d = it.toDouble()
            when {
                !d.isFinite() -> default
                // BigDecimal.longValue() wraps on overflow
                // (1e308 went negative); saturate instead.
                d >= Long.MAX_VALUE.toDouble() -> Long.MAX_VALUE
                d <= Long.MIN_VALUE.toDouble() -> Long.MIN_VALUE
                it is Long || it is Int -> it.toLong()
                else -> d.toLong()
            }
        } ?: default

    fun boundedTimestamp(value: Any?): Long =
        strictLong(value).coerceIn(0L, MAX_TIMESTAMP_MS)

    fun boundedPositiveTimestamp(value: Any?): Long? =
        boundedTimestamp(value).takeIf { it > 0L }
}

/**
 * Restore privacy merge (v3.80): a backup can only make the
 * phone MORE restrictive, never less. An old/hand-edited backup
 * cannot re-enable AI/network switches the user turned off on
 * this phone, nor drop a Wi-Fi-only guard. On a fresh phone the
 * defaults are permissive, so the backup's OFF still wins.
 * Radio favourites union-merge so restore never erases the
 * phone's own stations (zero deletion).
 */
object BackupPrivacyMerge {
    private val ENABLED_FIELDS = setOf(
        "aiDailySongsEnabled", "aiPodcastAutoNetworkEnabled",
        "aiIndexAutoNetworkEnabled",
        // v4.45 (Core 6): the backlog-prefetch opt-in
        // is restrictive AND-merge like the AI
        // switches — a backup can turn it OFF, never
        // ON. It is opt-in (default off), so its
        // missing-value default below is false, not
        // the AI switches' true.
        "podcastBacklogPrefetchEnabled",
    )
    private val WIFI_ONLY_FIELDS = setOf(
        "aiDailyWifiOnly", "aiAutoNetworkWifiOnly",
        "wifiOnlyDownloads", "discoverWifiOnlyRefresh",
        "scheduleRequireWifi",
    )

    /**
     * v4.26 fold key: Urdu/Arabic spelling and Roman-Urdu
     * aliases dedupe saved searches / smart playlists
     * ("Dil" == دل), category still part of identity.
     */
    private fun backupFoldKey(text: String): String =
        com.offerpk.musicdownloader.ui.LibrarySearchText
            .normalize(text)
            .split(' ')
            .filter { it.isNotEmpty() }
            .joinToString(" ") {
                RomanUrduAliases.canonicalToken(it)
            }

    fun effective(name: String, current: Any?, backup: Any?): Any? {
        if (backup == null) return null
        return when {
            name in ENABLED_FIELDS -> {
                // Opt-in fields default OFF when the
                // phone carries no value: backup true
                // + current missing/false stays false,
                // so restore can never switch the
                // prefetch opt-in on by itself.
                val missingDefault =
                    name != "podcastBacklogPrefetchEnabled"
                (current as? Boolean ?: missingDefault) &&
                    (backup as? Boolean ?: missingDefault)
            }
            name in WIFI_ONLY_FIELDS ->
                (current as? Boolean ?: false) ||
                    (backup as? Boolean ?: false)
            name == "radioFavourites" -> {
                val cur = com.offerpk.musicdownloader.playback
                    .RadioBrowser.decodeStations(
                        current as? String ?: "",
                    )
                val inc = com.offerpk.musicdownloader.playback
                    .RadioBrowser.decodeStations(
                        backup as? String ?: "",
                    )
                com.offerpk.musicdownloader.playback.RadioBrowser
                    .encodeStations(
                        com.offerpk.musicdownloader.playback
                            .RadioBrowser.mergeStations(cur, inc)
                            .take(
                                com.offerpk.musicdownloader.playback
                                    .RadioBrowser.MAX_FAVOURITES,
                            ),
                    )
            }
            // v4.11 union merge: restoring an older backup
            // must never erase smart playlists / saved
            // searches / goals made on this phone since
            // (zero deletion). Phone wins a clash.
            name == "savedSearches" -> {
                val planner = com.offerpk.musicdownloader
                    .search.SavedSearchPlanner
                val cur = planner.decode(current as? String)
                val inc = planner.decode(backup as? String)
                val seen = mutableSetOf<String>()
                planner.encode(
                    (cur + inc).filter { row ->
                        seen.add(
                            row.kind.name + "|" +
                                (row.category?.name ?: "") +
                                "|" + backupFoldKey(row.query),
                        )
                    }.take(planner.MAX_SAVED),
                )
            }
            name == "smartPlaylists" -> {
                val cur = SmartPlaylistRules
                    .decode(current as? String)
                val inc = SmartPlaylistRules
                    .decode(backup as? String)
                val seen = mutableSetOf<String>()
                SmartPlaylistRules.encode(
                    (cur + inc).filter { row ->
                        seen.add(
                            row.rules.category.name + "|" +
                                backupFoldKey(row.name),
                        )
                    }.take(SmartPlaylistRules.MAX_PLAYLISTS),
                )
            }
            name == "listeningGoals" -> {
                val cur = ListeningGoals
                    .decodeConfigs(current as? String)
                val inc = ListeningGoals
                    .decodeConfigs(backup as? String)
                val byCategory = inc.associateBy { it.category }
                    .toMutableMap()
                cur.forEach { row ->
                    val existing = byCategory[row.category]
                    // A live phone goal wins; a default/off
                    // phone row lets the backup goal restore.
                    if (existing == null || row.isGoalOn ||
                        row.reminderEnabled
                    ) {
                        byCategory[row.category] = row
                    }
                }
                ListeningGoals.encodeConfigs(
                    byCategory.values.toList(),
                )
            }
            // v4.26 union merge: an older backup must
            // not un-hide Default 100 entries hidden on
            // this phone, nor erase ambient volumes set
            // here. Phone wins an ambient clash.
            name == "default100HiddenIds" -> {
                Default100Policy.encodeHidden(
                    Default100Policy.decodeHidden(
                        current as? String,
                    ) + Default100Policy.decodeHidden(
                        backup as? String,
                    ),
                )
            }
            name == "ambientVolumes" -> {
                fun volumes(raw: Any?): Map<String, Int> =
                    (raw as? String).orEmpty()
                        .split(",")
                        .mapNotNull { part ->
                            val kv = part.split("=")
                            if (kv.size != 2) {
                                null
                            } else {
                                val sound = runCatching {
                                    com.offerpk.musicdownloader
                                        .playback.AmbientSound
                                        .valueOf(kv[0].trim())
                                }.getOrNull()
                                val value = kv[1].trim()
                                    .toIntOrNull()
                                if (sound == null ||
                                    value == null
                                ) {
                                    null
                                } else {
                                    sound.name to
                                        value.coerceIn(0, 100)
                                }
                            }
                        }.toMap()
                val merged = volumes(backup) +
                    volumes(current)
                merged.entries
                    .filter { it.value > 0 }
                    .sortedBy { it.key }
                    .joinToString(",") {
                        "${it.key}=${it.value}"
                    }
            }
            name == "listeningHistory" -> {
                val now = java.util.Calendar.getInstance()
                ListeningGoals.mergeEncodedHistory(
                    current as? String,
                    backup as? String,
                    ListeningGoals.epochDay(
                        now.get(java.util.Calendar.YEAR),
                        now.get(java.util.Calendar.MONTH) + 1,
                        now.get(java.util.Calendar.DAY_OF_MONTH),
                    ),
                )
            }
            else -> backup
        }
    }
}


/**
 * Export snapshot hifazat (v4.10): one odd row — a duplicate
 * (videoId, category), a playlist name twice, a title past
 * the import cap — must never block the whole backup. The
 * snapshot is deduped (richest row wins, favourite/play
 * count merged) and every field clamped to exactly what
 * [BackupFormat.parse] accepts, so the round-trip verifier
 * still proves the file restores. Nothing is invented:
 * a present-but-unknown category song is dropped and
 * counted (v4.44), never rewritten as absent (legacy)
 * and never as Songs — absent is only a backup that
 * truly predates categories.
 */
object BackupExportSnapshot {

    private fun clean(value: String?, max: Int): String =
        value.orEmpty().replace("\u0000", "").trim().take(max)

    private fun cleanOrNull(value: String?, max: Int): String? =
        clean(value, max).takeIf { it.isNotEmpty() }

    private fun richness(song: BackupSong): Int =
        (if (song.isFavourite) 4 else 0) +
            (if (song.lyrics != null) 4 else 0) +
            song.bookmarks.size.coerceAtMost(4) +
            (if (song.album.isNullOrBlank()) 0 else 1) +
            (if (song.genre.isNullOrBlank()) 0 else 1) +
            (if (song.qualityLabel.isNullOrBlank()) 0 else 1) +
            (if (song.durationSec > 0L) 1 else 0) +
            (if (song.customArtworkFileName.isNullOrBlank()) 0 else 1)

    private fun sanitizeSong(song: BackupSong): BackupSong? {
        val videoId = clean(
            song.videoId, BackupImportPolicy.MAX_ID_CHARS,
        )
        if (videoId.isEmpty()) return null
        // Present-but-unknown section (v4.44): drop the
        // row. Rewriting it to null made the exported
        // file read as a legacy pre-category backup,
        // whose rows claim any copy on import — a
        // section mix. Null stays legacy only when the
        // row truly carried no category.
        if (song.category != null &&
            ContentCategory.parseStrict(
                song.category.trim(),
            ) == null
        ) {
            return null
        }
        val durationSec = song.durationSec
            .coerceIn(0L, 7L * 24 * 3600)
        val durationMs = durationSec * 1000L
        val lyrics = song.lyrics?.let { raw ->
            fun text(value: String?): String? = value
                ?.replace("\u0000", "")
                ?.take(BackupImportPolicy.MAX_LYRICS_CHARS)
                ?.takeIf { it.isNotBlank() }
            val synced = text(raw.syncedLrc)
            val plain = text(raw.plainLyrics)
            if (synced == null && plain == null) {
                null
            } else {
                val alternate = raw.alternate()
                BackupLyrics(
                    syncedLrc = synced,
                    plainLyrics = plain,
                    isCustom = raw.isCustom,
                    offsetMs = LyricsOffset.clamp(raw.offsetMs),
                    hasOffsetProfile = raw.hasOffsetProfile ||
                        raw.offsetMs != 0L,
                    alternateLyrics = alternate?.text
                        ?.take(BackupImportPolicy.MAX_LYRICS_CHARS),
                    alternateKind = alternate?.kind?.name,
                    alternateLanguage = alternate?.language?.tag,
                    alternateOriginalChecksum =
                        alternate?.originalChecksum,
                )
            }
        }
        val bookmarks = mutableListOf<BackupBookmark>()
        for (mark in song.bookmarks) {
            if (bookmarks.size >= BookmarkPolicy.MAX_PER_TRACK) break
            if (mark.positionMs < 0L) continue
            val markCategory = ContentCategory.parseStrict(
                mark.category.trim(),
            ) ?: continue
            val position = BookmarkPolicy.clampPosition(
                mark.positionMs, durationMs,
            )
            val candidate = BackupBookmark(
                positionMs = position,
                endPositionMs = BookmarkPolicy.sanitizeEnd(
                    position, mark.endPositionMs, durationMs,
                ),
                title = BookmarkPolicy.sanitizeTitle(mark.title),
                note = BookmarkPolicy.sanitizeNote(mark.note),
                kind = BookmarkKind.fromName(
                    mark.kind.trim(),
                ).name,
                category = markCategory.name,
                createdAt = mark.createdAt.coerceIn(
                    0L, BackupImportPolicy.MAX_TIMESTAMP_MS,
                ),
                updatedAt = mark.updatedAt.coerceIn(
                    0L, BackupImportPolicy.MAX_TIMESTAMP_MS,
                ),
            )
            val duplicate = bookmarks.any { existing ->
                existing.kind == candidate.kind &&
                    existing.title.equals(
                        candidate.title, ignoreCase = true,
                    ) &&
                    kotlin.math.abs(
                        existing.positionMs - candidate.positionMs,
                    ) <= BookmarkPolicy.DUPLICATE_WINDOW_MS
            }
            if (!duplicate) bookmarks += candidate
        }
        return song.copy(
            videoId = videoId,
            title = clean(
                song.title, BackupImportPolicy.MAX_TITLE_CHARS,
            ),
            uploader = clean(song.uploader, 256),
            category = song.category?.trim()
                ?.let { ContentCategory.parseStrict(it)?.name },
            favoritedAt = song.favoritedAt?.takeIf {
                it in 1..BackupImportPolicy.MAX_TIMESTAMP_MS
            },
            durationSec = durationSec,
            qualityLabel = cleanOrNull(song.qualityLabel, 64),
            lyrics = lyrics,
            playCount = song.playCount.coerceIn(0, 1_000_000),
            lastPlayedAt = song.lastPlayedAt?.takeIf {
                it in 1..BackupImportPolicy.MAX_TIMESTAMP_MS
            },
            customArtworkFileName = CustomArtwork
                .sanitizedBackupFileName(
                    song.customArtworkFileName.orEmpty(),
                    CustomArtwork.Owner.SONG,
                ),
            album = cleanOrNull(
                song.album, MetadataEditor.MAX_TEXT_LENGTH,
            ),
            releaseYear = song.releaseYear?.takeIf {
                it in MetadataEditor.MIN_YEAR..MetadataEditor.MAX_YEAR
            },
            genre = cleanOrNull(
                song.genre, MetadataEditor.MAX_TEXT_LENGTH,
            ),
            bookmarks = bookmarks.sortedBy { it.positionMs },
            skipStartMs = song.skipStartMs?.takeIf { it >= 0L }
                ?.let {
                    if (durationMs > 0L) it.coerceAtMost(durationMs)
                    else it
                },
            skipEndMs = song.skipEndMs?.takeIf { it > 0L }
                ?.let {
                    if (durationMs > 0L) it.coerceAtMost(durationMs)
                    else it
                },
            skipUpdatedAt = song.skipUpdatedAt?.takeIf {
                it in 1..BackupImportPolicy.MAX_TIMESTAMP_MS
            },
            boostSpeakerDb = song.boostSpeakerDb
                ?.takeIf { it.isFinite() }?.coerceIn(0f, 6f),
            boostHeadphoneDb = song.boostHeadphoneDb
                ?.takeIf { it.isFinite() }?.coerceIn(0f, 10f),
            boostCarDb = song.boostCarDb
                ?.takeIf { it.isFinite() }?.coerceIn(0f, 10f),
            djBpm = song.djBpm
                ?.takeIf { it.isFinite() && it in 60f..180f },
            djEnergy = song.djEnergy
                ?.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
            djConfidence = song.djConfidence
                ?.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
            djAnalyzedAt = song.djAnalyzedAt?.takeIf {
                it in 1..BackupImportPolicy.MAX_TIMESTAMP_MS
            },
            dateAddedMs = song.dateAddedMs?.takeIf {
                it in 1..BackupImportPolicy.MAX_TIMESTAMP_MS
            },
        )
    }

    /**
     * v4.22: duplicate copies merge field-wise — the
     * loser's earlier dateAdded, DJ measurement,
     * bookmarks, lyrics and stats must not vanish from
     * the backup just because the other copy was richer.
     */
    private fun mergeDuplicateRows(
        winner: BackupSong,
        loser: BackupSong,
    ): BackupSong {
        // v4.23: DJ measurement is one unit — the latest
        // analysed copy wins whole, missing fields fill
        // from the other; a BPM-only winner must not drop
        // the loser's energy/confidence (restore then
        // rejects the measurement as invented).
        val djFromWinner = (winner.djAnalyzedAt ?: 0L) >=
            (loser.djAnalyzedAt ?: 0L)
        val djPrimary = if (djFromWinner) winner else loser
        val djOther = if (djFromWinner) loser else winner
        // Skip start/end are one pair from one copy —
        // never a Franken-pair joined across copies.
        val skipFromWinner = (winner.skipUpdatedAt ?: 0L) >=
            (loser.skipUpdatedAt ?: 0L)
        val skipPrimary = if (skipFromWinner) winner else loser
        val mergedLyrics = mergeLyrics(
            winner.lyrics, loser.lyrics,
        ).let { merged ->
            if (merged.syncedLrc == null &&
                merged.plainLyrics == null
            ) {
                null
            } else {
                BackupLyrics(
                    syncedLrc = merged.syncedLrc,
                    plainLyrics = merged.plainLyrics,
                    isCustom = merged.isCustom,
                    offsetMs = merged.offsetMs,
                    hasOffsetProfile = merged.hasOffsetProfile,
                    alternateLyrics = merged.alternate?.text,
                    alternateKind = merged.alternate?.kind?.name,
                    alternateLanguage =
                        merged.alternate?.language?.tag,
                    alternateOriginalChecksum =
                        merged.alternate?.originalChecksum,
                )
            }
        }
        return winner.copy(
            // v4.24: a richer copy with a blank title or
            // uploader must not erase the other copy's.
            title = winner.title.ifBlank { loser.title },
            uploader = winner.uploader.ifBlank {
                loser.uploader
            },
            isFavourite = winner.isFavourite ||
                loser.isFavourite,
            isAiDownload = winner.isAiDownload ||
                loser.isAiDownload,
            favoritedAt = listOfNotNull(
                winner.favoritedAt, loser.favoritedAt,
            ).maxOrNull(),
            playCount = maxOf(winner.playCount, loser.playCount),
            lastPlayedAt = listOfNotNull(
                winner.lastPlayedAt, loser.lastPlayedAt,
            ).maxOrNull(),
            dateAddedMs = listOfNotNull(
                winner.dateAddedMs, loser.dateAddedMs,
            ).minOrNull(),
            lyrics = mergedLyrics,
            album = winner.album ?: loser.album,
            genre = winner.genre ?: loser.genre,
            releaseYear = winner.releaseYear ?: loser.releaseYear,
            qualityLabel = winner.qualityLabel
                ?: loser.qualityLabel,
            durationSec = maxOf(
                winner.durationSec, loser.durationSec,
            ),
            // Cap after merge (v4.23): 150+150 bookmarks
            // past the parse cap failed export verify.
            bookmarks = run {
                // Field-wise union (v4.24): same kind/title
                // within duplicate window is one mark;
                // note/end/timestamps fill from either.
                val mergedMarks = mutableListOf<BackupBookmark>()
                for (mark in winner.bookmarks + loser.bookmarks) {
                    val idx = mergedMarks.indexOfFirst {
                        it.kind == mark.kind &&
                            it.category == mark.category &&
                            it.title.equals(
                                mark.title, ignoreCase = true,
                            ) &&
                            kotlin.math.abs(
                                it.positionMs - mark.positionMs,
                            ) <= BookmarkPolicy
                                .DUPLICATE_WINDOW_MS
                    }
                    if (idx < 0) {
                        mergedMarks += mark
                    } else {
                        val old = mergedMarks[idx]
                        mergedMarks[idx] = old.copy(
                            endPositionMs = old.endPositionMs
                                ?: mark.endPositionMs,
                            note = old.note.ifBlank { mark.note },
                            createdAt = listOf(
                                old.createdAt, mark.createdAt,
                            ).filter { it > 0L }.minOrNull() ?: 0L,
                            updatedAt = maxOf(
                                old.updatedAt, mark.updatedAt,
                            ),
                        )
                    }
                }
                mergedMarks.sortedBy { it.positionMs }
                    .take(BookmarkPolicy.MAX_PER_TRACK)
            },
            customArtworkFileName =
                winner.customArtworkFileName
                    ?: loser.customArtworkFileName,
            skipStartMs = skipPrimary.skipStartMs,
            skipEndMs = skipPrimary.skipEndMs,
            skipUpdatedAt = skipPrimary.skipUpdatedAt,
            boostSpeakerDb = winner.boostSpeakerDb
                ?: loser.boostSpeakerDb,
            boostHeadphoneDb = winner.boostHeadphoneDb
                ?: loser.boostHeadphoneDb,
            boostCarDb = winner.boostCarDb ?: loser.boostCarDb,
            djBpm = djPrimary.djBpm ?: djOther.djBpm,
            djEnergy = djPrimary.djEnergy ?: djOther.djEnergy,
            djConfidence = djPrimary.djConfidence
                ?: djOther.djConfidence,
            djAnalyzedAt = djPrimary.djAnalyzedAt
                ?: djOther.djAnalyzedAt,
        )
    }

    fun sanitize(data: BackupData): BackupData {
        val byKey = LinkedHashMap<String, BackupSong>()
        for (raw in data.songs) {
            val song = sanitizeSong(raw) ?: continue
            val key = song.videoId + "|" + (song.category ?: "")
            val existing = byKey[key]
            byKey[key] = when {
                existing == null -> song
                richness(song) > richness(existing) ->
                    mergeDuplicateRows(song, existing)
                else -> mergeDuplicateRows(existing, song)
            }
        }
        val librariesByName =
            LinkedHashMap<String, BackupLibrary>()
        // Present-but-unknown member keys per playlist
        // (v4.44): those ids are stripped from the
        // legacy ids list too, across duplicate-copy
        // merges, so they can never claim any copy.
        // An id with a valid key in any copy stays.
        val unknownKeyIdsByName =
            mutableMapOf<String, MutableSet<String>>()
        for (raw in data.libraries) {
            val name = clean(
                raw.name, BackupImportPolicy.MAX_NAME_CHARS,
            )
            if (name.isEmpty()) continue
            val cleanedKeys = raw.songKeys.map {
                clean(
                    it,
                    BackupImportPolicy.MAX_ID_CHARS + 16,
                )
            }
            unknownKeyIdsByName
                .getOrPut(name.lowercase()) { mutableSetOf() }
                .addAll(
                    backupLibraryUnknownKeyIds(cleanedKeys),
                )
            val keys = cleanedKeys
                .filter { parseBackupSongKey(it) != null }
                .distinct()
                .take(BackupImportPolicy.MAX_IDS_PER_LIBRARY)
            val keyedIds = keys.mapNotNull {
                parseBackupSongKey(it)?.second
            }.toSet()
            val unknownIds =
                unknownKeyIdsByName[name.lowercase()]
                    .orEmpty()
            val ids = raw.songVideoIds
                .map {
                    clean(it, BackupImportPolicy.MAX_ID_CHARS)
                }
                .filter {
                    it.isNotEmpty() &&
                        (it !in unknownIds || it in keyedIds)
                }
                .distinct()
                .take(BackupImportPolicy.MAX_IDS_PER_LIBRARY)
            val library = BackupLibrary(
                name = name,
                songVideoIds = ids,
                customArtworkFileName = CustomArtwork
                    .sanitizedBackupFileName(
                        raw.customArtworkFileName.orEmpty(),
                        CustomArtwork.Owner.PLAYLIST,
                    ),
                songKeys = keys,
            )
            val existing = librariesByName[name.lowercase()]
            librariesByName[name.lowercase()] =
                if (existing == null) {
                    library
                } else {
                    existing.copy(
                        songVideoIds = (
                            existing.songVideoIds +
                                library.songVideoIds
                            ).distinct().take(
                            BackupImportPolicy.MAX_IDS_PER_LIBRARY,
                        ),
                        songKeys = (
                            existing.songKeys + library.songKeys
                            ).distinct().take(
                            BackupImportPolicy.MAX_IDS_PER_LIBRARY,
                        ),
                        customArtworkFileName =
                            existing.customArtworkFileName
                                ?: library.customArtworkFileName,
                    )
                }
        }
        val outSongs = byKey.values.toList()
            .take(BackupImportPolicy.MAX_SONGS)
        val outLibraries = librariesByName.values.toList()
            .take(BackupImportPolicy.MAX_LIBRARIES)
            .map { library ->
                // A duplicate copy's unknown key (v4.44)
                // also strips the ids-only copy's legacy
                // claim for that member.
                val unknownIds = unknownKeyIdsByName[
                    library.name.lowercase(),
                ].orEmpty()
                if (unknownIds.isEmpty()) {
                    library
                } else {
                    val keyedIds = library.songKeys
                        .mapNotNull {
                            parseBackupSongKey(it)?.second
                        }.toSet()
                    library.copy(
                        songVideoIds = library.songVideoIds
                            .filter {
                                it !in unknownIds ||
                                    it in keyedIds
                            },
                    )
                }
            }
        // Duplicate counts (v4.24): valid input rows
        // minus merged output rows. Bookmarks over cap:
        // merged marks kept at cap while input carried
        // more distinct-window marks than the cap.
        // Present-but-unknown rows dropped + counted
        // (v4.44), never merged into the duplicate
        // count and never rewritten as legacy-absent.
        fun hasUnknownCategory(song: BackupSong): Boolean =
            song.category != null &&
                ContentCategory.parseStrict(
                    song.category.trim(),
                ) == null
        val droppedUnknownSongs = data.songs.count {
            clean(it.videoId, BackupImportPolicy.MAX_ID_CHARS)
                .isNotEmpty() && hasUnknownCategory(it)
        }
        val droppedUnknownBookmarks = data.songs
            .filter { !hasUnknownCategory(it) }
            .sumOf { song ->
                song.bookmarks.count { mark ->
                    ContentCategory.parseStrict(
                        mark.category.trim(),
                    ) == null
                }
            }
        val validSongRows = data.songs.count {
            clean(it.videoId, BackupImportPolicy.MAX_ID_CHARS)
                .isNotEmpty() && !hasUnknownCategory(it)
        }
        val validLibraryRows = data.libraries.count {
            clean(it.name, BackupImportPolicy.MAX_NAME_CHARS)
                .isNotEmpty()
        }
        val bookmarksOverCap = outSongs.sumOf { song ->
            if (song.bookmarks.size >=
                BookmarkPolicy.MAX_PER_TRACK
            ) {
                val inputMarks = data.songs.filter {
                    clean(
                        it.videoId,
                        BackupImportPolicy.MAX_ID_CHARS,
                    ) == song.videoId &&
                        (it.category?.trim()?.let { c ->
                            ContentCategory.parseStrict(c)?.name
                        }) == song.category
                }.sumOf { it.bookmarks.size }
                (inputMarks - song.bookmarks.size)
                    .coerceAtLeast(0)
            } else {
                0
            }
        }
        return data.copy(
            exportedAt = data.exportedAt.coerceIn(
                0L, BackupImportPolicy.MAX_TIMESTAMP_MS,
            ),
            songs = outSongs,
            libraries = outLibraries,
            // Duplicate subscriptions merge restrictive
            // (v4.44), never first-row-wins.
            podcastSubscriptions = data.podcastSubscriptions
                ?.let {
                    restrictiveBackupByUrl(it).values.toList()
                },
            droppedUnknownCategorySongs = droppedUnknownSongs,
            droppedUnknownCategoryBookmarks =
                droppedUnknownBookmarks,
            duplicateSongRowsMerged =
                (validSongRows - outSongs.size)
                    .coerceAtLeast(0),
            duplicateLibraryRowsMerged =
                (validLibraryRows - outLibraries.size)
                    .coerceAtLeast(0),
            duplicateBookmarksOverCap = bookmarksOverCap,
        )
    }
}

/**
 * The canonical form of [settings] (v4.36): exactly the
 * validation/clamping `parseSettings` applies, applied to
 * values instead of JSON. The export verifier compares
 * canonical expected against canonical parsed for EVERY
 * [backupSettingsFields] entry, so a field dropped or
 * altered anywhere in toJson/parse fails the export
 * instead of silently vanishing from the backup — while a
 * legacy odd value that parse would normalise anyway does
 * not block the whole backup. Keep in step with
 * parseSettings; the round-trip test pins the pair.
 */
internal fun canonicalBackupSettings(
    settings: BackupSettings,
): BackupSettings {
    fun string(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }
    fun speed(value: Float?): Float? =
        value?.takeIf { it.isFinite() }?.coerceIn(0.25f, 3f)
    fun eqPreset(value: String?): String? =
        string(value)?.takeIf {
            com.offerpk.musicdownloader.playback.EqOutputPolicy
                .normalizeCategoryPreset(it) != null
        }
    fun encoded(
        value: String?,
        maxChars: Int,
        reencode: (String) -> String,
    ): String? = value?.takeIf { it.length <= maxChars }
        ?.let(reencode)
    return settings.copy(
        downloadQuality = string(settings.downloadQuality)
            ?.takeIf {
                it == SettingsStore.QUALITY_MP3_128 ||
                    it == SettingsStore.QUALITY_MP3_320 ||
                    it == SettingsStore.QUALITY_M4A_BEST
            },
        songsDownloadQuality =
            string(settings.songsDownloadQuality)?.takeIf {
                it == SettingsStore.QUALITY_MP3_128 ||
                    it == SettingsStore.QUALITY_MP3_320 ||
                    it == SettingsStore.QUALITY_M4A_BEST
            },
        naatDownloadQuality =
            string(settings.naatDownloadQuality)?.takeIf {
                it == SettingsStore.QUALITY_MP3_128 ||
                    it == SettingsStore.QUALITY_MP3_320 ||
                    it == SettingsStore.QUALITY_M4A_BEST
            },
        qawwaliDownloadQuality =
            string(settings.qawwaliDownloadQuality)?.takeIf {
                it == SettingsStore.QUALITY_MP3_128 ||
                    it == SettingsStore.QUALITY_MP3_320 ||
                    it == SettingsStore.QUALITY_M4A_BEST
            },
        maxConcurrentDownloads =
            settings.maxConcurrentDownloads?.coerceIn(1, 3),
        downloadGlobalSpeedLimitKbPerSec =
            settings.downloadGlobalSpeedLimitKbPerSec?.let {
                com.offerpk.musicdownloader.download
                    .DownloadDataSaver.sanitizeSpeedKbPerSec(it)
            },
        downloadPerDownloadSpeedLimitKbPerSec =
            settings.downloadPerDownloadSpeedLimitKbPerSec?.let {
                com.offerpk.musicdownloader.download
                    .DownloadDataSaver.sanitizeSpeedKbPerSec(it)
            },
        mobileDailyBudgetMb = settings.mobileDailyBudgetMb?.let {
            com.offerpk.musicdownloader.download
                .DownloadDataSaver.sanitizeBudgetMb(it)
        },
        mobileMonthlyBudgetMb =
            settings.mobileMonthlyBudgetMb?.let {
                com.offerpk.musicdownloader.download
                    .DownloadDataSaver.sanitizeBudgetMb(it)
            },
        budgetAction = string(settings.budgetAction)?.takeIf {
            it == "WARN_ONLY" || it == "PAUSE_AT_LIMIT"
        },
        eqPreset = string(settings.eqPreset)?.take(64),
        eqCustomBands = string(settings.eqCustomBands)?.takeIf {
            it.matches(Regex("-?\\d+(,-?\\d+){0,9}"))
        },
        bassBoost = settings.bassBoost?.coerceIn(0, 1000),
        musicSpeed = speed(settings.musicSpeed),
        naatSpeed = speed(settings.naatSpeed),
        qawwaliSpeed = speed(settings.qawwaliSpeed),
        lyricsGlobalOffsetMs = settings.lyricsGlobalOffsetMs
            ?.let { LyricsOffset.clamp(it) },
        lyricsAlternateLanguageTag =
            string(settings.lyricsAlternateLanguageTag)?.takeIf {
                it == "en" || it == "ur-Latn"
            },
        eqSpeakerPreset = eqPreset(settings.eqSpeakerPreset),
        eqWiredPreset = eqPreset(settings.eqWiredPreset),
        eqBluetoothPreset = eqPreset(settings.eqBluetoothPreset),
        eqSongsPreset = eqPreset(settings.eqSongsPreset),
        eqNaatPreset = eqPreset(settings.eqNaatPreset),
        eqQawwaliPreset = eqPreset(settings.eqQawwaliPreset),
        transitionMode = string(settings.transitionMode)
            ?.takeIf {
                it == "OFF" || it == "GAPLESS" || it == "CROSSFADE"
            },
        focusDuckMode = string(settings.focusDuckMode)?.takeIf {
            it == "DUCK" || it == "PAUSE"
        },
        crossfadeSeconds = settings.crossfadeSeconds?.let {
            com.offerpk.musicdownloader.playback.CrossfadePolicy
                .sanitizeSeconds(it)
        },
        playbackRepeatMode = settings.playbackRepeatMode
            ?.takeIf { it == 0 || it == 1 || it == 2 },
        scheduleWindowStartMinute =
            settings.scheduleWindowStartMinute?.let {
                com.offerpk.musicdownloader.download
                    .DownloadScheduler.sanitizeMinute(it)
            },
        scheduleWindowEndMinute =
            settings.scheduleWindowEndMinute?.let {
                com.offerpk.musicdownloader.download
                    .DownloadScheduler.sanitizeMinute(it)
            },
        scheduleQuietStartMinute =
            settings.scheduleQuietStartMinute?.let {
                com.offerpk.musicdownloader.download
                    .DownloadScheduler.sanitizeMinute(it)
            },
        scheduleQuietEndMinute =
            settings.scheduleQuietEndMinute?.let {
                com.offerpk.musicdownloader.download
                    .DownloadScheduler.sanitizeMinute(it)
            },
        scheduleScope = string(settings.scheduleScope)?.takeIf {
            it == "SONGS" || it == "PODCASTS" || it == "BOTH"
        },
        themeStudio = settings.themeStudio?.takeIf {
            it.length <= 200 && it.all { c ->
                c.isLetterOrDigit() || c == '|' ||
                    c == '_' || c == '-'
            }
        },
        radioFavourites = encoded(
            settings.radioFavourites, 262_144,
        ) {
            com.offerpk.musicdownloader.playback.RadioBrowser
                .encodeStations(
                    com.offerpk.musicdownloader.playback
                        .RadioBrowser.decodeStations(it),
                )
        },
        default100HiddenIds = encoded(
            settings.default100HiddenIds, 10_000,
        ) {
            Default100Policy.encodeHidden(
                Default100Policy.decodeHidden(it),
            )
        },
        ambientVolumes = settings.ambientVolumes?.takeIf {
            it.length <= 200 && it.all { c ->
                c.isLetterOrDigit() || c == '=' ||
                    c == ',' || c == '_'
            }
        },
        boostSpeakerDb = settings.boostSpeakerDb
            ?.takeIf { it.isFinite() }?.coerceIn(0f, 6f),
        boostHeadphoneDb = settings.boostHeadphoneDb
            ?.takeIf { it.isFinite() }?.coerceIn(0f, 10f),
        boostCarDb = settings.boostCarDb
            ?.takeIf { it.isFinite() }?.coerceIn(0f, 10f),
        carAutoSource = settings.carAutoSource?.takeIf {
            it in setOf(
                "LAST", "FAVOURITES", "SONGS", "NAAT",
                "QAWWALI", "PLAYLIST",
            )
        },
        carAutoPlaylistName = BackupImportPolicy.strictString(
            settings.carAutoPlaylistName,
            BackupImportPolicy.MAX_NAME_CHARS,
        ).takeIf { it.isNotEmpty() },
        carAutoWindowStartMinute =
            settings.carAutoWindowStartMinute?.coerceIn(0, 1439),
        carAutoWindowEndMinute =
            settings.carAutoWindowEndMinute?.coerceIn(0, 1439),
        autoDjMode = settings.autoDjMode?.takeIf {
            it in setOf(
                "LONG_DRIVE", "HIGH_ENERGY", "LATE_NIGHT",
                "MATCH_CURRENT",
            )
        },
        autoDjSource = settings.autoDjSource?.takeIf {
            it in setOf(
                "SONGS", "NAAT", "QAWWALI", "FAVOURITES",
                "PLAYLIST",
            )
        },
        autoDjCrossfadeSeconds =
            settings.autoDjCrossfadeSeconds?.takeIf {
                it in setOf(3, 5, 8)
            },
        podcastLanguage = settings.podcastLanguage?.takeIf {
            it == "original" || it == "urdu"
        },
        podcastUrduOriginalVolume =
            settings.podcastUrduOriginalVolume?.takeIf {
                it == "muted" || it == "low"
            },
        autoBackupFrequency =
            string(settings.autoBackupFrequency)?.takeIf {
                it == "OFF" || it == "DAILY" || it == "WEEKLY"
            },
        autoBackupKeep = settings.autoBackupKeep?.let {
            AutoBackupPlan.sanitizeKeep(it)
        },
        savedSearches = encoded(settings.savedSearches, 100_000) {
            com.offerpk.musicdownloader.search.SavedSearchPlanner
                .encode(
                    com.offerpk.musicdownloader.search
                        .SavedSearchPlanner.decode(it),
                )
        },
        smartPlaylists = encoded(
            settings.smartPlaylists, 100_000,
        ) {
            SmartPlaylistRules.encode(
                SmartPlaylistRules.decode(it),
            )
        },
        listeningGoals = encoded(
            settings.listeningGoals, 100_000,
        ) {
            ListeningGoals.encodeConfigs(
                ListeningGoals.decodeConfigs(it),
            )
        },
        appLanguage = string(settings.appLanguage)?.takeIf {
            value ->
            AppLanguage.entries.any { it.stored == value }
        },
        librarySortName = string(settings.librarySortName)
            ?.takeIf { value ->
                com.offerpk.musicdownloader.ui.LibrarySort
                    .entries.any { it.name == value }
            },
        listeningHistory = encoded(
            settings.listeningHistory, 100_000,
        ) {
            val now = java.util.Calendar.getInstance()
            ListeningGoals.mergeEncodedHistory(
                null, it,
                ListeningGoals.epochDay(
                    now.get(java.util.Calendar.YEAR),
                    now.get(java.util.Calendar.MONTH) + 1,
                    now.get(java.util.Calendar.DAY_OF_MONTH),
                ),
            )
        },
        lyricsFontSizeSp = settings.lyricsFontSizeSp
            ?.takeIf { it in intArrayOf(14, 16, 20, 24) },
        podcastSpeed = settings.podcastSpeed?.takeIf {
            it in com.offerpk.musicdownloader.download
                .SavedPodcast.SPEEDS
        },
        // v4.53 Core 4: strict enum names only,
        // exactly as parseSettings reads them.
        facebookMode = string(settings.facebookMode)
            ?.takeIf { value ->
                com.offerpk.musicdownloader.download
                    .FacebookDownloadOptions.Mode.entries
                    .any { it.name == value }
            },
        facebookVideoQuality =
            string(settings.facebookVideoQuality)
                ?.takeIf { value ->
                    com.offerpk.musicdownloader.download
                        .FacebookDownloadOptions
                        .VideoQuality.entries
                        .any { it.name == value }
                },
    )
}

/** Field-level export round-trip truth (v4.09). */
object BackupExportVerifier {
    fun mismatchSection(
        expected: BackupData,
        parsed: BackupData,
    ): String? {
        if (parsed.droppedUnknownCategorySongs > 0) {
            return "songs.category"
        }
        val parsedSongs = parsed.songs.associateBy {
            it.videoId + "|" + (it.category ?: "")
        }
        if (parsedSongs.size != expected.songs.size) {
            return "songs"
        }
        for (song in expected.songs) {
            val other = parsedSongs[
                song.videoId + "|" + (song.category ?: "")
            ] ?: return "songs.identity"
            if (other.title != song.title ||
                other.uploader != song.uploader ||
                other.category != song.category
            ) return "songs.fields"
            if ((song.lyrics?.syncedLrc.isNullOrBlank() !=
                    other.lyrics?.syncedLrc.isNullOrBlank()) ||
                (song.lyrics?.plainLyrics.isNullOrBlank() !=
                    other.lyrics?.plainLyrics.isNullOrBlank()) ||
                song.lyrics?.syncedLrc !=
                other.lyrics?.syncedLrc ||
                song.lyrics?.plainLyrics !=
                other.lyrics?.plainLyrics
            ) return "lyrics"
            if (other.bookmarks.size != song.bookmarks.size) {
                return "bookmarks"
            }
            if ((song.album.isNullOrBlank() !=
                    other.album.isNullOrBlank()) ||
                (song.genre.isNullOrBlank() !=
                    other.genre.isNullOrBlank())
            ) return "metadata"
            // v4.36: EVERY canonical song field compares,
            // not a hand-picked few — a dropped favourite,
            // play count, AI tag, date-added, DJ value,
            // skip/boost, cover name or bookmark detail
            // fails the export here instead of vanishing
            // from the backup silently. Canonical on both
            // sides (the export snapshot sanitiser), so a
            // legacy odd value parse would normalise anyway
            // never blocks the whole backup.
            val canonicalExpected = BackupExportSnapshot
                .sanitize(
                    BackupData(
                        version = expected.version,
                        exportedAt = expected.exportedAt,
                        songs = listOf(song),
                        libraries = emptyList(),
                    ),
                ).songs.firstOrNull()
            val canonicalParsed = BackupExportSnapshot
                .sanitize(
                    BackupData(
                        version = parsed.version,
                        exportedAt = parsed.exportedAt,
                        songs = listOf(other),
                        libraries = emptyList(),
                    ),
                ).songs.firstOrNull()
            if (canonicalExpected != null &&
                canonicalParsed != null
            ) {
                fun fields(s: BackupSong): List<Pair<String, Any?>> =
                    listOf(
                        "isFavourite" to s.isFavourite,
                        "favoritedAt" to s.favoritedAt,
                        "durationSec" to s.durationSec,
                        "qualityLabel" to s.qualityLabel,
                        "playCount" to s.playCount,
                        "lastPlayedAt" to s.lastPlayedAt,
                        "customArtworkFileName" to
                            s.customArtworkFileName,
                        "album" to s.album,
                        "releaseYear" to s.releaseYear,
                        "genre" to s.genre,
                        "skipStartMs" to s.skipStartMs,
                        "skipEndMs" to s.skipEndMs,
                        "skipUpdatedAt" to s.skipUpdatedAt,
                        "boostSpeakerDb" to s.boostSpeakerDb,
                        "boostHeadphoneDb" to s.boostHeadphoneDb,
                        "boostCarDb" to s.boostCarDb,
                        "djBpm" to s.djBpm,
                        "djEnergy" to s.djEnergy,
                        "djConfidence" to s.djConfidence,
                        "djAnalyzedAt" to s.djAnalyzedAt,
                        "dateAddedMs" to s.dateAddedMs,
                        "isAiDownload" to s.isAiDownload,
                        "lyrics" to s.lyrics,
                        "bookmarks" to s.bookmarks,
                    )
                val parsedByName =
                    fields(canonicalParsed).toMap()
                for ((name, value) in fields(canonicalExpected)) {
                    if (value != parsedByName[name]) {
                        return "songs.$name"
                    }
                }
            }
        }
        val parsedLibraries = parsed.libraries
            .associateBy { it.name.lowercase() }
        if (parsedLibraries.size != expected.libraries.size) {
            return "libraries"
        }
        for (library in expected.libraries) {
            val other = parsedLibraries[
                library.name.lowercase()
            ] ?: return "libraries.identity"
            if (other.songVideoIds !=
                library.songVideoIds.distinct() ||
                other.songKeys !=
                library.songKeys.distinct()
                    .filter { parseBackupSongKey(it) != null }
            ) return "libraries.memberships"
            // v4.36: the playlist cover name travels too;
            // compare its canonical form like the songs'.
            if (CustomArtwork.sanitizedBackupFileName(
                    library.customArtworkFileName,
                    CustomArtwork.Owner.PLAYLIST,
                ) != CustomArtwork.sanitizedBackupFileName(
                    other.customArtworkFileName,
                    CustomArtwork.Owner.PLAYLIST,
                )
            ) return "libraries.artwork"
        }
        // v4.29: full subscription rows, not URL set
        // alone — an autoDownload/autoWifiOnly/addedAtMs
        // loss is a real backup loss. Canonical distinct
        // by URL, addedAtMs clamped like the importer.
        fun canonicalSubs(
            subs: List<BackupPodcastSubscription>?,
        ): Map<String, BackupPodcastSubscription>? =
            // Duplicates canonicalise through the same
            // restrictive merge as export/import
            // (v4.44), never last-row-wins.
            subs?.let { rows ->
                // Rows the restrictive merge cannot
                // normalise still compare by raw URL, so
                // a toggle loss on them is caught too.
                val merged = restrictiveBackupByUrl(rows)
                merged + rows.filter {
                    com.offerpk.musicdownloader.download
                        .PodcastSubscriptionPlanner
                        .normalizeSubscriptionUrl(it.url) ==
                        null
                }.associateBy { it.url }
            }?.mapValues {
                    it.value.copy(
                        addedAtMs = it.value.addedAtMs
                            .coerceAtLeast(0L),
                    )
                }
        val expectedSubs = canonicalSubs(
            expected.podcastSubscriptions,
        )
        val parsedSubs = canonicalSubs(
            parsed.podcastSubscriptions,
        )
        if (expectedSubs != null &&
            expectedSubs != parsedSubs
        ) return "podcastSubscriptions"
        // v4.29: AI/podcast switches that travel in the
        // backup must round-trip. Only fields the export
        // actually carried are compared; the Gemini key,
        // taste, tombstones and names never enter backup.
        val expectedSettings = expected.settings
        if (expectedSettings != null) {
            val parsedSettings = parsed.settings
            fun <T> lost(
                expectedValue: T?,
                parsedValue: T?,
            ): Boolean = expectedValue != null &&
                expectedValue != parsedValue
            if (lost(
                    expectedSettings.podcastLanguage,
                    parsedSettings?.podcastLanguage,
                ) || lost(
                    expectedSettings.podcastUrduOriginalVolume,
                    parsedSettings?.podcastUrduOriginalVolume,
                ) || lost(
                    expectedSettings.podcastBacklogPrefetchEnabled,
                    parsedSettings?.podcastBacklogPrefetchEnabled,
                )
            ) return "podcastSettings"
            // v4.33: language/sort that travel in the
            // backup must round-trip like the switches.
            if (lost(
                    expectedSettings.appLanguage,
                    parsedSettings?.appLanguage,
                ) || lost(
                    expectedSettings.librarySortName,
                    parsedSettings?.librarySortName,
                )
            ) return "appSettings"
            if (lost(
                    expectedSettings.aiDailySongsEnabled,
                    parsedSettings?.aiDailySongsEnabled,
                ) || lost(
                    expectedSettings.aiDailyWifiOnly,
                    parsedSettings?.aiDailyWifiOnly,
                ) || lost(
                    expectedSettings.aiPodcastAutoNetworkEnabled,
                    parsedSettings?.aiPodcastAutoNetworkEnabled,
                ) || lost(
                    expectedSettings.aiIndexAutoNetworkEnabled,
                    parsedSettings?.aiIndexAutoNetworkEnabled,
                ) || lost(
                    expectedSettings.aiAutoNetworkWifiOnly,
                    parsedSettings?.aiAutoNetworkWifiOnly,
                )
            ) return "aiSettings"
            // v4.36: EVERY settings field compares in
            // canonical form — a field dropped anywhere in
            // settingsToJson/parseSettings fails the export
            // by name instead of silently not travelling.
            // Canonical on both sides, so values parse would
            // normalise anyway never block the backup.
            val canonicalExpected =
                canonicalBackupSettings(expectedSettings)
            val canonicalParsed = parsedSettings?.let {
                canonicalBackupSettings(it)
            }
            val parsedByName = canonicalParsed
                ?.let { backupSettingsFields(it).toMap() }
                ?: emptyMap()
            for ((name, value) in
                backupSettingsFields(canonicalExpected)
            ) {
                if (value != parsedByName[name]) {
                    return "settings.$name"
                }
            }
        }
        // v4.13: compare decoded stations, not raw text.
        // Empty/legacy favourites canonicalize to "[]"
        // on parse; raw identity made every backup fail
        // for a phone with no radio favourites.
        if (expected.settings?.radioFavourites != null &&
            com.offerpk.musicdownloader.playback.RadioBrowser
                .decodeStations(
                    expected.settings.radioFavourites,
                ) !=
            com.offerpk.musicdownloader.playback.RadioBrowser
                .decodeStations(
                    parsed.settings?.radioFavourites.orEmpty(),
                )
        ) return "radioFavourites"
        return null
    }
}

object BackupExportReadBackPolicy {
    fun verify(
        expected: String,
        actual: String?,
        parseable: Boolean,
    ): Boolean = actual != null &&
        actual == expected && parseable
}

object BackupFormat {
    /** Current format. v1 documents remain readable (see file header). */
    const val VERSION = 2

    private const val KEY_VERSION = "version"
    private const val KEY_INTEGRITY = "integritySha256"
    private const val KEY_EXPORTED_AT = "exportedAt"
    private const val KEY_SONGS = "songs"
    private const val KEY_LIBRARIES = "libraries"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_PODCAST_SUBSCRIPTIONS =
        "podcastSubscriptions"
    private const val KEY_AUTO_DOWNLOAD = "autoDownload"
    private const val KEY_AUTO_WIFI_ONLY = "autoWifiOnly"
    private const val KEY_AUTO_CHARGING_ONLY =
        "autoChargingOnly"
    private const val KEY_AUTO_MAX_QUEUE = "autoMaxQueue"
    private const val KEY_ADDED_AT_MS = "addedAtMs"
    private const val KEY_URL = "url"
    private const val KEY_VIDEO_ID = "videoId"
    private const val KEY_TITLE = "title"
    private const val KEY_UPLOADER = "uploader"
    private const val KEY_FAVOURITE = "favourite"
    private const val KEY_CATEGORY = "category"
    private const val KEY_FAVORITED_AT = "favoritedAt"
    private const val KEY_DURATION_SEC = "durationSec"
    private const val KEY_QUALITY_LABEL = "qualityLabel"
    private const val KEY_LYRICS = "lyrics"
    private const val KEY_PLAY_COUNT = "playCount"
    private const val KEY_LAST_PLAYED_AT = "lastPlayedAt"
    private const val KEY_DATE_ADDED_MS = "dateAddedMs"
    private const val KEY_IS_AI_DOWNLOAD = "isAiDownload"
    private const val KEY_SYNCED_LRC = "syncedLrc"
    private const val KEY_PLAIN_LYRICS = "plainLyrics"
    private const val KEY_LYRICS_CUSTOM = "isCustom"
    private const val KEY_LYRICS_OFFSET_MS = "offsetMs"
    private const val KEY_LYRICS_OFFSET_PROFILE = "hasOffsetProfile"
    private const val KEY_ALTERNATE_LYRICS = "alternateLyrics"
    private const val KEY_ALTERNATE_KIND = "alternateKind"
    private const val KEY_ALTERNATE_LANGUAGE = "alternateLanguage"
    private const val KEY_ALTERNATE_CHECKSUM = "alternateOriginalChecksum"
    private const val KEY_NAME = "name"
    private const val KEY_SONG_VIDEO_IDS = "songVideoIds"
    private const val KEY_SONG_KEYS = "songKeys"
    private const val KEY_CUSTOM_ARTWORK_FILE = "customArtworkFileName"
    private const val KEY_ALBUM = "album"
    private const val KEY_RELEASE_YEAR = "releaseYear"
    private const val KEY_GENRE = "genre"
    private const val KEY_BOOKMARKS = "bookmarks"
    private const val KEY_POSITION_MS = "positionMs"
    private const val KEY_END_POSITION_MS = "endPositionMs"
    private const val KEY_NOTE = "note"
    private const val KEY_KIND = "kind"
    private const val KEY_CREATED_AT = "createdAt"
    private const val KEY_UPDATED_AT = "updatedAt"

    /** Serializes [data] to pretty-printed JSON, safe to save/share. */
    fun toJson(data: BackupData): String {
        val songs = JSONArray()
        data.songs.forEach { song ->
            val obj = JSONObject()
                .put(KEY_VIDEO_ID, song.videoId)
                .put(KEY_TITLE, song.title)
                .put(KEY_UPLOADER, song.uploader)
                .put(KEY_FAVOURITE, song.isFavourite)
            // Optional fields are omitted, never written as null/default,
            // so "absent" keeps its meaning on the importing phone.
            song.category?.let { obj.put(KEY_CATEGORY, it) }
            song.favoritedAt?.let { obj.put(KEY_FAVORITED_AT, it) }
            if (song.durationSec > 0) obj.put(KEY_DURATION_SEC, song.durationSec)
            if (song.playCount > 0) obj.put(KEY_PLAY_COUNT, song.playCount)
            if (song.isAiDownload) {
                obj.put(KEY_IS_AI_DOWNLOAD, true)
            }
            song.lastPlayedAt?.takeIf { it > 0L }
                ?.let { obj.put(KEY_LAST_PLAYED_AT, it) }
            song.dateAddedMs?.takeIf { it > 0L }
                ?.let { obj.put(KEY_DATE_ADDED_MS, it) }
            song.qualityLabel?.takeIf { it.isNotBlank() }
                ?.let { obj.put(KEY_QUALITY_LABEL, it) }
            song.album?.takeIf { it.isNotBlank() }
                ?.let { obj.put(KEY_ALBUM, it) }
            song.releaseYear?.takeIf {
                it in MetadataEditor.MIN_YEAR..MetadataEditor.MAX_YEAR
            }?.let { obj.put(KEY_RELEASE_YEAR, it) }
            song.genre?.takeIf { it.isNotBlank() }
                ?.let { obj.put(KEY_GENRE, it) }
            CustomArtwork.sanitizedBackupFileName(
                song.customArtworkFileName, CustomArtwork.Owner.SONG,
            )?.let { obj.put(KEY_CUSTOM_ARTWORK_FILE, it) }
            song.lyrics?.let { lyrics ->
                val lyricsObj = JSONObject()
                lyrics.syncedLrc?.takeIf { it.isNotBlank() }
                    ?.let { lyricsObj.put(KEY_SYNCED_LRC, it) }
                lyrics.plainLyrics?.takeIf { it.isNotBlank() }
                    ?.let { lyricsObj.put(KEY_PLAIN_LYRICS, it) }
                // Custom flag / offset only when set, so older app
                // versions reading this backup simply ignore them.
                if (lyrics.isCustom) lyricsObj.put(KEY_LYRICS_CUSTOM, true)
                if (lyrics.offsetMs != 0L) {
                    lyricsObj.put(
                        KEY_LYRICS_OFFSET_MS, LyricsOffset.clamp(lyrics.offsetMs),
                    )
                }
                if (lyrics.hasOffsetProfile) {
                    lyricsObj.put(KEY_LYRICS_OFFSET_PROFILE, true)
                }
                // Alternate only as a complete set (text + checksum):
                // a partial alternate could never be trusted against
                // an original, so it is not written at all.
                lyrics.alternate()?.let { alternate ->
                    lyricsObj.put(KEY_ALTERNATE_LYRICS, alternate.text)
                    lyricsObj.put(KEY_ALTERNATE_KIND, alternate.kind.name)
                    lyricsObj.put(
                        KEY_ALTERNATE_LANGUAGE, alternate.language.tag,
                    )
                    lyricsObj.put(
                        KEY_ALTERNATE_CHECKSUM,
                        alternate.originalChecksum,
                    )
                }
                if (lyricsObj.length() > 0) obj.put(KEY_LYRICS, lyricsObj)
            }
            // Bookmarks (v2.79): sanitised on the way out too, so a
            // hand-built BackupData cannot write an impossible row.
            val bookmarks = JSONArray()
            BookmarkPolicy.sorted(
                // v4.04: unknown bookmark section is dropped
                // from export, never rewritten as Songs.
                song.bookmarks.mapNotNull { mark ->
                    val strictCategory = ContentCategory
                        .parseStrict(mark.category)
                        ?: return@mapNotNull null
                    TrackBookmark(
                        songId = 0,
                        positionMs = mark.positionMs,
                        endPositionMs = mark.endPositionMs,
                        title = mark.title,
                        note = mark.note,
                        kind = mark.kind,
                        category = strictCategory.name,
                        createdAt = mark.createdAt,
                        updatedAt = mark.updatedAt,
                    )
                },
            ).take(BookmarkPolicy.MAX_PER_TRACK).forEach { mark ->
                val position = BookmarkPolicy.clampPosition(
                    mark.positionMs, song.durationSec * 1000L,
                )
                val markObj = JSONObject()
                    .put(KEY_POSITION_MS, position)
                    .put(KEY_KIND, mark.bookmarkKind.name)
                    .put(KEY_CATEGORY, mark.category)
                BookmarkPolicy.sanitizeEnd(
                    position, mark.endPositionMs,
                    song.durationSec * 1000L,
                )?.let { markObj.put(KEY_END_POSITION_MS, it) }
                BookmarkPolicy.sanitizeTitle(mark.title)
                    .takeIf { it.isNotEmpty() }
                    ?.let { markObj.put(KEY_TITLE, it) }
                BookmarkPolicy.sanitizeNote(mark.note)
                    .takeIf { it.isNotEmpty() }
                    ?.let { markObj.put(KEY_NOTE, it) }
                if (mark.createdAt > 0L) {
                    markObj.put(KEY_CREATED_AT, mark.createdAt)
                }
                if (mark.updatedAt > 0L) {
                    markObj.put(KEY_UPDATED_AT, mark.updatedAt)
                }
                bookmarks.put(markObj)
            }
            if (bookmarks.length() > 0) obj.put(KEY_BOOKMARKS, bookmarks)
            song.skipStartMs?.let { obj.put("skipStartMs", it) }
            song.skipEndMs?.let { obj.put("skipEndMs", it) }
            song.skipUpdatedAt?.let { obj.put("skipUpdatedAt", it) }
            song.boostSpeakerDb?.let { obj.put("boostSpeakerDb", it.toDouble()) }
            song.boostHeadphoneDb?.let { obj.put("boostHeadphoneDb", it.toDouble()) }
            song.boostCarDb?.let { obj.put("boostCarDb", it.toDouble()) }
            song.djBpm?.let { obj.put("djBpm", it.toDouble()) }
            song.djEnergy?.let { obj.put("djEnergy", it.toDouble()) }
            song.djConfidence?.let { obj.put("djConfidence", it.toDouble()) }
            song.djAnalyzedAt?.let { obj.put("djAnalyzedAt", it) }
            songs.put(obj)
        }
        val libraries = JSONArray()
        data.libraries.forEach { library ->
            val obj = JSONObject()
                .put(KEY_NAME, library.name)
                .put(KEY_SONG_VIDEO_IDS, JSONArray(library.songVideoIds))
            val keys = library.songKeys
                .filter { parseBackupSongKey(it) != null }
            if (keys.isNotEmpty()) {
                obj.put(KEY_SONG_KEYS, JSONArray(keys))
            }
            CustomArtwork.sanitizedBackupFileName(
                library.customArtworkFileName, CustomArtwork.Owner.PLAYLIST,
            )?.let { obj.put(KEY_CUSTOM_ARTWORK_FILE, it) }
            libraries.put(obj)
        }
        val root = JSONObject()
            .put(KEY_VERSION, data.version)
            .put(KEY_EXPORTED_AT, data.exportedAt)
            .put(KEY_SONGS, songs)
            .put(KEY_LIBRARIES, libraries)
        data.settings?.let { root.put(KEY_SETTINGS, settingsToJson(it)) }
        // Podcast subscriptions (v3.72): omitted entirely when
        // the exporter had none to report (null), so an older
        // app reading this file simply ignores the key and a
        // newer one can tell "not carried" from "carried none".
        // Only canonical URLs + toggles are written — a
        // hand-built BackupData cannot smuggle a title, an
        // episode id or a token-bearing URL into the file.
        data.podcastSubscriptions?.let { subscriptions ->
            val array = JSONArray()
            podcastSubscriptionsToAdd(emptySet(), subscriptions)
                .forEach { sub ->
                    val obj = JSONObject()
                        .put(KEY_URL, sub.url)
                        .put(KEY_AUTO_DOWNLOAD, sub.autoDownload)
                        .put(KEY_AUTO_WIFI_ONLY, sub.autoWifiOnly)
                        .put(
                            KEY_AUTO_CHARGING_ONLY,
                            sub.autoChargingOnly,
                        )
                        .put(
                            KEY_AUTO_MAX_QUEUE,
                            com.offerpk.musicdownloader
                                .download
                                .PodcastSubscriptionPlanner
                                .normalizedAutoMaxQueue(
                                    sub.autoMaxQueue,
                                ),
                        )
                    if (sub.addedAtMs > 0L) {
                        obj.put(KEY_ADDED_AT_MS, sub.addedAtMs)
                    }
                    array.put(obj)
                }
            root.put(KEY_PODCAST_SUBSCRIPTIONS, array)
        }
        // Integrity (v3.95): plain/auto backup carries a
        // SHA-256 over canonical JSON (sorted keys, this
        // field excluded). Corruption detection only —
        // tamper-proof remains the encrypted backup.
        root.put(KEY_INTEGRITY, integrityHash(root))
        return root.toString(2)
    }

    internal fun integrityHash(root: JSONObject): String {
        val copy = JSONObject(root.toString())
        copy.remove(KEY_INTEGRITY)
        val canonical = canonicalJson(copy)
        return java.security.MessageDigest
            .getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun canonicalJson(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> value.keys().asSequence().toList()
            .sorted().joinToString(",", "{", "}") { key ->
                JSONObject.quote(key) + ":" +
                    canonicalJson(value.opt(key))
            }
        is JSONArray -> (0 until value.length())
            .joinToString(",", "[", "]") {
                canonicalJson(value.opt(it))
            }
        is String -> JSONObject.quote(value)
        is Boolean -> value.toString()
        is Number -> {
            val d = value.toDouble()
            if (d.isFinite() && d == d.toLong().toDouble()) {
                d.toLong().toString()
            } else {
                d.toString()
            }
        }
        else -> JSONObject.quote(value.toString())
    }

    internal fun settingsToJson(settings: BackupSettings): JSONObject {
        val obj = JSONObject()
        settings.bluetoothAutoplay?.let { obj.put("bluetoothAutoplay", it) }
        settings.carModeOpenOnBluetooth?.let {
            obj.put("carModeOpenOnBluetooth", it)
        }
        settings.autoResume?.let { obj.put("autoResume", it) }
        settings.hindiUrduOnly?.let { obj.put("hindiUrduOnly", it) }
        settings.autoStartShareDownloads?.let { obj.put("autoStartShareDownloads", it) }
        settings.downloadQuality?.let { obj.put("downloadQuality", it) }
        settings.songsDownloadQuality?.let {
            obj.put("songsDownloadQuality", it)
        }
        settings.naatDownloadQuality?.let {
            obj.put("naatDownloadQuality", it)
        }
        settings.qawwaliDownloadQuality?.let {
            obj.put("qawwaliDownloadQuality", it)
        }
        settings.wifiOnlyDownloads?.let { obj.put("wifiOnlyDownloads", it) }
        settings.maxConcurrentDownloads?.let { obj.put("maxConcurrentDownloads", it) }
        settings.autoRetryDownloads?.let { obj.put("autoRetryDownloads", it) }
        settings.downloadGlobalSpeedLimitKbPerSec?.let {
            obj.put("downloadGlobalSpeedLimitKbPerSec", it)
        }
        settings.downloadPerDownloadSpeedLimitKbPerSec?.let {
            obj.put("downloadPerDownloadSpeedLimitKbPerSec", it)
        }
        settings.mobileDailyBudgetMb?.let {
            obj.put("mobileDailyBudgetMb", it)
        }
        settings.mobileMonthlyBudgetMb?.let {
            obj.put("mobileMonthlyBudgetMb", it)
        }
        settings.budgetAction?.let { obj.put("budgetAction", it) }
        settings.wifiUnlimitedDataSaver?.let {
            obj.put("wifiUnlimitedDataSaver", it)
        }
        settings.eqEnabled?.let { obj.put("eqEnabled", it) }
        settings.eqPreset?.let { obj.put("eqPreset", it) }
        settings.eqCustomBands?.let { obj.put("eqCustomBands", it) }
        settings.bassBoost?.let { obj.put("bassBoost", it) }
        settings.surround8dEnabled?.let {
            obj.put("surround8dEnabled", it)
        }
        settings.aiDailySongsEnabled?.let {
            obj.put("aiDailySongsEnabled", it)
        }
        settings.aiDailyWifiOnly?.let {
            obj.put("aiDailyWifiOnly", it)
        }
        settings.aiPodcastAutoNetworkEnabled?.let {
            obj.put("aiPodcastAutoNetworkEnabled", it)
        }
        settings.aiIndexAutoNetworkEnabled?.let {
            obj.put("aiIndexAutoNetworkEnabled", it)
        }
        settings.aiAutoNetworkWifiOnly?.let {
            obj.put("aiAutoNetworkWifiOnly", it)
        }
        settings.musicSpeed?.let { obj.put("musicSpeed", it.toDouble()) }
        settings.naatSpeed?.let { obj.put("naatSpeed", it.toDouble()) }
        settings.qawwaliSpeed?.let { obj.put("qawwaliSpeed", it.toDouble()) }
        settings.lyricsGlobalOffsetMs?.let {
            obj.put("lyricsGlobalOffsetMs", LyricsOffset.clamp(it))
        }
        // v3.08 missing-settings audit fields.
        settings.discoverWifiOnlyRefresh?.let {
            obj.put("discoverWifiOnlyRefresh", it)
        }
        settings.lyricsAlternateLanguageTag?.let {
            obj.put("lyricsAlternateLanguageTag", it)
        }
        settings.lyricsAlternateVisible?.let {
            obj.put("lyricsAlternateVisible", it)
        }
        settings.eqAutoOutput?.let { obj.put("eqAutoOutput", it) }
        settings.eqSpeakerPreset?.let { obj.put("eqSpeakerPreset", it) }
        settings.eqWiredPreset?.let { obj.put("eqWiredPreset", it) }
        settings.eqBluetoothPreset?.let {
            obj.put("eqBluetoothPreset", it)
        }
        settings.eqSongsPreset?.let { obj.put("eqSongsPreset", it) }
        settings.eqNaatPreset?.let { obj.put("eqNaatPreset", it) }
        settings.eqQawwaliPreset?.let { obj.put("eqQawwaliPreset", it) }
        settings.transitionMode?.let { obj.put("transitionMode", it) }
        settings.focusDuckMode?.let { obj.put("focusDuckMode", it) }
        settings.crossfadeSeconds?.let { obj.put("crossfadeSeconds", it) }
        settings.crossfadeAllowNaatQawwali?.let {
            obj.put("crossfadeAllowNaatQawwali", it)
        }
        settings.loudnessEnabled?.let { obj.put("loudnessEnabled", it) }
        settings.loudnessSongs?.let { obj.put("loudnessSongs", it) }
        settings.loudnessNaat?.let { obj.put("loudnessNaat", it) }
        settings.loudnessQawwali?.let { obj.put("loudnessQawwali", it) }
        settings.shuffleEnabled?.let { obj.put("shuffleEnabled", it) }
        settings.smartShuffleEnabled?.let {
            obj.put("smartShuffleEnabled", it)
        }
        settings.smartShuffleFixedSeedEnabled?.let {
            obj.put("smartShuffleFixedSeedEnabled", it)
        }
        settings.smartShuffleSeed?.let { obj.put("smartShuffleSeed", it) }
        settings.playbackRepeatMode?.let {
            obj.put("playbackRepeatMode", it)
        }
        settings.scheduleEnabled?.let { obj.put("scheduleEnabled", it) }
        settings.scheduleWindowStartMinute?.let {
            obj.put("scheduleWindowStartMinute", it)
        }
        settings.scheduleWindowEndMinute?.let {
            obj.put("scheduleWindowEndMinute", it)
        }
        settings.scheduleQuietEnabled?.let {
            obj.put("scheduleQuietEnabled", it)
        }
        settings.scheduleQuietStartMinute?.let {
            obj.put("scheduleQuietStartMinute", it)
        }
        settings.scheduleQuietEndMinute?.let {
            obj.put("scheduleQuietEndMinute", it)
        }
        settings.scheduleRequireWifi?.let {
            obj.put("scheduleRequireWifi", it)
        }
        settings.scheduleRequireCharging?.let {
            obj.put("scheduleRequireCharging", it)
        }
        settings.scheduleScope?.let { obj.put("scheduleScope", it) }
        settings.themeStudio?.let { obj.put("themeStudio", it) }
        settings.radioFavourites?.let { obj.put("radioFavourites", it) }
        settings.ambientVolumes?.let { obj.put("ambientVolumes", it) }
        settings.default100HiddenIds?.let {
            obj.put(
                "default100HiddenIds",
                Default100Policy.encodeHidden(
                    Default100Policy.decodeHidden(it),
                ),
            )
        }
        settings.boostSpeakerDb?.let { obj.put("boostSpeakerDb", it.toDouble()) }
        settings.boostHeadphoneDb?.let { obj.put("boostHeadphoneDb", it.toDouble()) }
        settings.boostCarDb?.let { obj.put("boostCarDb", it.toDouble()) }
        settings.carAutoSource?.let { obj.put("carAutoSource", it) }
        settings.carAutoPlaylistName?.let { obj.put("carAutoPlaylistName", it) }
        settings.carAutoIdleOnly?.let { obj.put("carAutoIdleOnly", it) }
        settings.carAutoWindowEnabled?.let { obj.put("carAutoWindowEnabled", it) }
        settings.carAutoWindowStartMinute?.let { obj.put("carAutoWindowStartMinute", it) }
        settings.carAutoWindowEndMinute?.let { obj.put("carAutoWindowEndMinute", it) }
        settings.autoDjMode?.let { obj.put("autoDjMode", it) }
        settings.autoDjSource?.let { obj.put("autoDjSource", it) }
        settings.autoDjCrossfadeSeconds?.let {
            obj.put("autoDjCrossfadeSeconds", it)
        }
        settings.podcastLanguage?.let { obj.put("podcastLanguage", it) }
        settings.podcastUrduOriginalVolume?.let {
            obj.put("podcastUrduOriginalVolume", it)
        }
        // v4.38: absent stays absent, never a default.
        settings.podcastBacklogPrefetchEnabled?.let {
            obj.put("podcastBacklogPrefetchEnabled", it)
        }
        settings.autoBackupFrequency?.let {
            obj.put("autoBackupFrequency", it)
        }
        settings.autoBackupKeep?.let { obj.put("autoBackupKeep", it) }
        settings.savedSearches?.let { obj.put("savedSearches", it) }
        settings.smartPlaylists?.let { obj.put("smartPlaylists", it) }
        settings.listeningGoals?.let { obj.put("listeningGoals", it) }
        settings.listeningHistory?.let {
            obj.put("listeningHistory", it)
        }
        settings.appLanguage?.let { obj.put("appLanguage", it) }
        settings.librarySortName?.let {
            obj.put("librarySortName", it)
        }
        // v4.36: lyrics size/TalkBack, sleep dim, podcast
        // speed. Absent stays absent — never written as a
        // default an older backup did not carry.
        settings.lyricsFontSizeSp?.let {
            obj.put("lyricsFontSizeSp", it)
        }
        settings.lyricsTalkBackAnnounce?.let {
            obj.put("lyricsTalkBackAnnounce", it)
        }
        settings.sleepDimEnabled?.let {
            obj.put("sleepDimEnabled", it)
        }
        settings.podcastSpeed?.let {
            obj.put("podcastSpeed", it.toDouble())
        }
        // v4.53 Core 4: absent stays absent.
        settings.facebookMode?.let {
            obj.put("facebookMode", it)
        }
        settings.facebookVideoQuality?.let {
            obj.put("facebookVideoQuality", it)
        }
        settings.sleepTimerFinishTrack?.let {
            obj.put("sleepTimerFinishTrack", it)
        }
        return obj
    }

    /**
     * Parses a backup document (v1 or v2). Lenient about missing
     * optional fields; duplicate song/library entries merge
     * field-wise (v4.24, never first-wins), strict
     * about the document being a backup this app understands. Values
     * are validated/clamped here so a hand-edited backup cannot push
     * the app into an impossible state.
     *
     * @throws IllegalArgumentException if [json] is not a valid backup or
     * was written by a newer format version.
     */
    fun parse(json: String): BackupData {
        if (json.length > BackupImportPolicy.MAX_JSON_CHARS) {
            throw BackupException(
                BackupErrorCode.TOO_LARGE,
                "Backup file is too large",
            )
        }
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw BackupException(
                BackupErrorCode.INVALID_FILE,
                "Not a valid backup file",
                e,
            )
        }
        val version = BackupImportPolicy.strictLong(
            root.opt(KEY_VERSION), 0L,
        ).toInt()
        if (version <= 0) {
            throw BackupException(
                BackupErrorCode.INVALID_FILE,
                "Not a valid backup file",
            )
        }
        if (version > VERSION) {
            throw BackupException(
                BackupErrorCode.NEWER_VERSION,
                "Backup was made by a newer app version " +
                    "(format $version)",
            )
        }
        // Integrity (v3.95): present-but-wrong/malformed
        // checksum rejects the whole file before preview
        // or import; absent = legacy backup, accepted.
        if (root.has(KEY_INTEGRITY)) {
            val claimed = root.optString(KEY_INTEGRITY)
            if (!claimed.matches(Regex("[0-9a-f]{64}")) ||
                claimed != integrityHash(root)
            ) {
                throw BackupCorruptException()
            }
        }

        val songs = mutableListOf<BackupSong>()
        var droppedUnknownCategorySongs = 0
        var droppedUnknownCategoryBookmarks = 0
        val songsArray = root.optJSONArray(KEY_SONGS) ?: JSONArray()
        for (i in 0 until minOf(
            songsArray.length(), BackupImportPolicy.MAX_SONGS,
        )) {
            val obj = songsArray.optJSONObject(i) ?: continue
            val videoId = BackupImportPolicy.strictString(
                obj.opt(KEY_VIDEO_ID),
                BackupImportPolicy.MAX_ID_CHARS,
            )
            // Identity is (videoId, category) (v3.81): the
            // same videoId in Songs and Naat is two songs.
            val rawCategory = BackupImportPolicy.strictString(
                obj.opt(KEY_CATEGORY), 32,
            )
            val categoryName = rawCategory.takeIf { name ->
                ContentCategory.entries.any { it.name == name }
            }
            if (obj.has(KEY_CATEGORY) &&
                categoryName == null
            ) {
                // Present-but-unknown is not v1-absent:
                // drop + count, never file as Songs.
                droppedUnknownCategorySongs++
                continue
            }
            if (videoId.isEmpty()) continue
            songs += BackupSong(
                videoId = videoId,
                title = BackupImportPolicy.strictString(
                    obj.opt(KEY_TITLE),
                    BackupImportPolicy.MAX_TITLE_CHARS,
                ),
                uploader = BackupImportPolicy.strictString(
                    obj.opt(KEY_UPLOADER), 256,
                ),
                isFavourite = BackupImportPolicy.strictBoolean(
                    obj.opt(KEY_FAVOURITE), false,
                ),
                // Unknown category names are ignored, not fatal: the
                // rest of the backup is still worth restoring.
                category = categoryName,
                favoritedAt = BackupImportPolicy
                    .boundedPositiveTimestamp(
                        obj.opt(KEY_FAVORITED_AT),
                    ),
                durationSec = BackupImportPolicy.strictLong(
                    obj.opt(KEY_DURATION_SEC),
                ).coerceIn(0L, 7L * 24 * 3600),
                qualityLabel = BackupImportPolicy.strictString(
                    obj.opt(KEY_QUALITY_LABEL), 64,
                )
                    .takeIf { it.isNotEmpty() },
                lyrics = parseLyrics(obj.optJSONObject(KEY_LYRICS)),
                playCount = BackupImportPolicy.strictLong(
                    obj.opt(KEY_PLAY_COUNT),
                ).coerceIn(0L, 1_000_000L).toInt(),
                lastPlayedAt = BackupImportPolicy
                    .boundedPositiveTimestamp(
                        obj.opt(KEY_LAST_PLAYED_AT),
                    ),
                customArtworkFileName = CustomArtwork.sanitizedBackupFileName(
                    obj.optString(KEY_CUSTOM_ARTWORK_FILE),
                    CustomArtwork.Owner.SONG,
                ),
                // Hand-edited values are validated like editor
                // input: over-long/control-char text and impossible
                // years are dropped, never stored.
                album = BackupImportPolicy.strictString(
                    obj.opt(KEY_ALBUM),
                    MetadataEditor.MAX_TEXT_LENGTH,
                )
                    .takeIf {
                        it.isNotEmpty() &&
                            it.length <= MetadataEditor.MAX_TEXT_LENGTH
                    },
                releaseYear = obj.optInt(KEY_RELEASE_YEAR, 0)
                    .takeIf {
                        it in MetadataEditor.MIN_YEAR..MetadataEditor.MAX_YEAR
                    },
                genre = BackupImportPolicy.strictString(
                    obj.opt(KEY_GENRE),
                    MetadataEditor.MAX_TEXT_LENGTH,
                )
                    .takeIf {
                        it.isNotEmpty() &&
                            it.length <= MetadataEditor.MAX_TEXT_LENGTH
                    },
                bookmarks = parseBookmarks(
                    obj.optJSONArray(KEY_BOOKMARKS),
                    obj.optLong(KEY_DURATION_SEC, 0L)
                        .coerceAtLeast(0L) * 1000L,
                    categoryName,
                ).also { (_, dropped) ->
                    droppedUnknownCategoryBookmarks += dropped
                }.first,
                // Strict tails (v3.75): finite, bounded and
                // clamped to the track like every other field.
                skipStartMs = BackupImportPolicy.strictLong(
                    obj.opt("skipStartMs"), -1L,
                ).takeIf { it >= 0 }?.let { start ->
                    val dur = BackupImportPolicy.strictLong(
                        obj.opt(KEY_DURATION_SEC),
                    ).coerceAtLeast(0L) * 1000L
                    if (dur > 0L) start.coerceAtMost(dur) else start
                },
                skipEndMs = BackupImportPolicy.strictLong(
                    obj.opt("skipEndMs"), -1L,
                ).takeIf { it > 0 }?.let { end ->
                    val dur = BackupImportPolicy.strictLong(
                        obj.opt(KEY_DURATION_SEC),
                    ).coerceAtLeast(0L) * 1000L
                    if (dur > 0L) end.coerceAtMost(dur) else end
                },
                skipUpdatedAt = BackupImportPolicy
                    .boundedPositiveTimestamp(obj.opt("skipUpdatedAt")),
                boostSpeakerDb = (obj.opt("boostSpeakerDb") as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(0f, 6f),
                boostHeadphoneDb = (obj.opt("boostHeadphoneDb") as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(0f, 10f),
                boostCarDb = (obj.opt("boostCarDb") as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(0f, 10f),
                djBpm = (obj.opt("djBpm") as? Number)?.toFloat()?.takeIf { it.isFinite() && it in 60f..180f },
                djEnergy = (obj.opt("djEnergy") as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
                djConfidence = (obj.opt("djConfidence") as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
                djAnalyzedAt = BackupImportPolicy
                    .boundedPositiveTimestamp(obj.opt("djAnalyzedAt")),
                dateAddedMs = BackupImportPolicy
                    .boundedPositiveTimestamp(
                        obj.opt(KEY_DATE_ADDED_MS),
                    ),
                isAiDownload = BackupImportPolicy
                    .strictBoolean(
                        obj.opt(KEY_IS_AI_DOWNLOAD), false,
                    ),
            )
        }

        val libraries = mutableListOf<BackupLibrary>()
        val librariesArray = root.optJSONArray(KEY_LIBRARIES) ?: JSONArray()
        for (i in 0 until minOf(
            librariesArray.length(),
            BackupImportPolicy.MAX_LIBRARIES,
        )) {
            val obj = librariesArray.optJSONObject(i) ?: continue
            val name = BackupImportPolicy.strictString(
                obj.opt(KEY_NAME),
                BackupImportPolicy.MAX_NAME_CHARS,
            )
            if (name.isEmpty()) continue
            val idsArray = obj.optJSONArray(KEY_SONG_VIDEO_IDS) ?: JSONArray()
            val ids = mutableListOf<String>()
            val seenIds = mutableSetOf<String>()
            for (j in 0 until minOf(
                idsArray.length(),
                BackupImportPolicy.MAX_IDS_PER_LIBRARY,
            )) {
                val videoId = BackupImportPolicy.strictString(
                    idsArray.opt(j),
                    BackupImportPolicy.MAX_ID_CHARS,
                )
                if (videoId.isNotEmpty() && seenIds.add(videoId)) ids += videoId
            }
            val keysArray = obj.optJSONArray(KEY_SONG_KEYS)
                ?: JSONArray()
            val keys = mutableListOf<String>()
            val rawKeys = mutableListOf<String>()
            val seenKeys = mutableSetOf<String>()
            for (j in 0 until minOf(
                keysArray.length(),
                BackupImportPolicy.MAX_IDS_PER_LIBRARY,
            )) {
                val key = BackupImportPolicy.strictString(
                    keysArray.opt(j),
                    BackupImportPolicy.MAX_ID_CHARS + 16,
                )
                rawKeys += key
                if (parseBackupSongKey(key) != null &&
                    seenKeys.add(key)
                ) {
                    keys += key
                }
            }
            // Present-but-unknown member key (v4.44):
            // strip its legacy id too — only a truly
            // absent key reads as legacy ids-only.
            val unknownKeyIds =
                backupLibraryUnknownKeyIds(rawKeys)
            val keyedIds = keys.mapNotNull {
                parseBackupSongKey(it)?.second
            }.toSet()
            libraries += BackupLibrary(
                name = name,
                songVideoIds = ids.filter {
                    it !in unknownKeyIds || it in keyedIds
                },
                songKeys = keys,
                customArtworkFileName = CustomArtwork.sanitizedBackupFileName(
                    obj.optString(KEY_CUSTOM_ARTWORK_FILE),
                    CustomArtwork.Owner.PLAYLIST,
                ),
            )
        }

        // v4.24: duplicate rows merge field-wise through
        // the same snapshot merge export uses, so preview
        // counts and import both see the merged truth —
        // lyrics/bookmarks/favourite/skip pair/title/
        // uploader and library members all survive.
        val merged = BackupExportSnapshot.sanitize(
            BackupData(
                version = version,
                exportedAt = BackupImportPolicy
                    .boundedTimestamp(root.opt(KEY_EXPORTED_AT)),
                songs = songs,
                libraries = libraries,
                settings = root.optJSONObject(KEY_SETTINGS)
                    ?.let { parseSettings(it) },
                podcastSubscriptions =
                    parsePodcastSubscriptions(
                        root.optJSONArray(
                            KEY_PODCAST_SUBSCRIPTIONS,
                        ),
                    ),
                integrityVerified = root.has(KEY_INTEGRITY),
            ),
        )
        return merged.copy(
            droppedUnknownCategorySongs =
                droppedUnknownCategorySongs,
            droppedUnknownCategoryBookmarks =
                droppedUnknownCategoryBookmarks,
        )
    }

    /**
     * Podcast subscriptions from a backup (v3.72). Null array =
     * older backup, says nothing. Each row must canonicalise to
     * a channel/playlist URL or it is dropped, never fatal;
     * duplicates collapse and the cap holds. Any title/seen-id
     * keys a hand-edited file carries are ignored by design.
     */
    private fun parsePodcastSubscriptions(
        array: JSONArray?,
    ): List<BackupPodcastSubscription>? {
        if (array == null) return null
        val rows = mutableListOf<BackupPodcastSubscription>()
        // Bounded scan (v3.73): a hand-edited mega-array
        // cannot make import walk unbounded rows.
        for (i in 0 until minOf(array.length(), 5000)) {
            val obj = array.optJSONObject(i) ?: continue
            rows += BackupPodcastSubscription(
                url = BackupImportPolicy.strictString(
                    obj.opt(KEY_URL), 2048,
                ),
                autoDownload = BackupImportPolicy.strictBoolean(
                    obj.opt(KEY_AUTO_DOWNLOAD), false,
                ),
                autoWifiOnly = BackupImportPolicy.strictBoolean(
                    obj.opt(KEY_AUTO_WIFI_ONLY), true,
                ),
                // v4.58 slice C: older backups carry
                // neither key — charging reads off,
                // queue choice the shipped default;
                // a hand-edited choice outside 1/3/5
                // normalises to the default.
                autoChargingOnly =
                    BackupImportPolicy.strictBoolean(
                        obj.opt(KEY_AUTO_CHARGING_ONLY),
                        false,
                    ),
                autoMaxQueue = com.offerpk.musicdownloader
                    .download.PodcastSubscriptionPlanner
                    .normalizedAutoMaxQueue(
                        BackupImportPolicy.strictLong(
                            obj.opt(KEY_AUTO_MAX_QUEUE), 3L,
                        ).toInt(),
                    ),
                addedAtMs = BackupImportPolicy.boundedTimestamp(
                    obj.opt(KEY_ADDED_AT_MS),
                ),
            )
        }
        return podcastSubscriptionsToAdd(emptySet(), rows)
    }

    /**
     * Bookmarks from a backup (v2.79), validated like editor input:
     * positions clamp into the track, titles/notes are sanitised and
     * capped, unknown kinds/sections normalise, duplicates inside
     * the document collapse, and the per-track cap holds. A bad row
     * is dropped, never fatal to the rest of the backup.
     */
    private fun parseBookmarks(
        array: JSONArray?,
        durationMs: Long,
        songCategory: String? = null,
    ): Pair<List<BackupBookmark>, Int> {
        if (array == null) return emptyList<BackupBookmark>() to 0
        var droppedUnknownCategory = 0
        val parsed = mutableListOf<BackupBookmark>()
        // Bounded scan (v3.75) like podcast rows.
        for (i in 0 until minOf(
            array.length(),
            BackupImportPolicy.MAX_BOOKMARK_SCAN,
        )) {
            if (parsed.size >= BookmarkPolicy.MAX_PER_TRACK) break
            val obj = array.optJSONObject(i) ?: continue
            val position = BookmarkPolicy.clampPosition(
                obj.optLong(KEY_POSITION_MS, -1L), durationMs,
            )
            if (obj.optLong(KEY_POSITION_MS, -1L) < 0L) continue
            // Unknown category never becomes Songs (v3.81).
            // v4.11: absent inherits the song's own section;
            // present-but-unknown drops AND counts, so the
            // preview never hides the loss.
            val rawBookmarkCategory =
                obj.optString(KEY_CATEGORY).trim()
            val bookmarkCategory = if (
                rawBookmarkCategory.isEmpty()
            ) {
                ContentCategory.parseStrict(songCategory)
            } else {
                ContentCategory.parseStrict(rawBookmarkCategory)
            }
            if (bookmarkCategory == null) {
                if (rawBookmarkCategory.isNotEmpty()) {
                    droppedUnknownCategory++
                }
                continue
            }
            val candidate = BackupBookmark(
                positionMs = position,
                endPositionMs = BookmarkPolicy.sanitizeEnd(
                    position,
                    obj.optLong(KEY_END_POSITION_MS, -1L)
                        .takeIf { it >= 0L },
                    durationMs,
                ),
                title = BookmarkPolicy.sanitizeTitle(
                    obj.optString(KEY_TITLE),
                ),
                note = BookmarkPolicy.sanitizeNote(
                    obj.optString(KEY_NOTE),
                ),
                kind = BookmarkKind.fromName(
                    obj.optString(KEY_KIND).trim(),
                ).name,
                category = bookmarkCategory.name,
                createdAt = BackupImportPolicy.boundedTimestamp(
                    obj.opt(KEY_CREATED_AT),
                ),
                updatedAt = BackupImportPolicy.boundedTimestamp(
                    obj.opt(KEY_UPDATED_AT),
                ),
            )
            val duplicate = parsed.any { existing ->
                existing.kind == candidate.kind &&
                    existing.title.equals(
                        candidate.title, ignoreCase = true,
                    ) &&
                    kotlin.math.abs(
                        existing.positionMs - candidate.positionMs,
                    ) <= BookmarkPolicy.DUPLICATE_WINDOW_MS
            }
            if (!duplicate) parsed += candidate
        }
        return parsed.sortedBy { it.positionMs } to
            droppedUnknownCategory
    }

    private fun parseLyrics(obj: JSONObject?): BackupLyrics? {
        if (obj == null) return null
        // Lyrics text is kept verbatim (only blank counts as absent):
        // trimming would eat intentional leading blank lines in LRC.
        // Strict type + cap (v3.75), text itself verbatim:
        // a number is not lyrics, and a mega-string drops.
        fun strictLyrics(key: String): String? =
            (obj.opt(key) as? String)?.takeIf {
                it.isNotBlank() &&
                    it.length <=
                    BackupImportPolicy.MAX_LYRICS_CHARS &&
                    '\u0000' !in it
            }
        val synced = strictLyrics(KEY_SYNCED_LRC)
        val plain = strictLyrics(KEY_PLAIN_LYRICS)
        return if (synced == null && plain == null) {
            null
        } else {
            BackupLyrics(
                syncedLrc = synced,
                plainLyrics = plain,
                // Absent in older backups = fetched lyrics; a
                // non-zero offset there was user-set, so it counts
                // as a saved profile even without the newer flag.
                isCustom = obj.optBoolean(KEY_LYRICS_CUSTOM, false),
                offsetMs = LyricsOffset.clamp(
                    obj.optLong(KEY_LYRICS_OFFSET_MS, 0L),
                ),
                hasOffsetProfile = obj.optBoolean(
                    KEY_LYRICS_OFFSET_PROFILE, false,
                ) || obj.optLong(KEY_LYRICS_OFFSET_MS, 0L) != 0L,
                // Alternate (v2.83): absent in older backups. A
                // hand-edited partial set is dropped by alternate()
                // rather than trusted without its checksum.
                alternateLyrics = strictLyrics(KEY_ALTERNATE_LYRICS),
                alternateKind = obj.optString(KEY_ALTERNATE_KIND)
                    .takeIf { it.isNotBlank() },
                alternateLanguage = obj.optString(KEY_ALTERNATE_LANGUAGE)
                    .takeIf { it.isNotBlank() },
                alternateOriginalChecksum =
                    obj.optString(KEY_ALTERNATE_CHECKSUM)
                        .takeIf { it.isNotBlank() },
            )
        }
    }

    internal fun parseSettings(obj: JSONObject): BackupSettings {
        fun bool(key: String): Boolean? = obj.opt(key) as? Boolean
        fun int(key: String): Int? = (obj.opt(key) as? Number)?.toInt()
        fun string(key: String): String? =
            (obj.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        return BackupSettings(
            bluetoothAutoplay = bool("bluetoothAutoplay"),
            carModeOpenOnBluetooth = bool("carModeOpenOnBluetooth"),
            autoResume = bool("autoResume"),
            hindiUrduOnly = bool("hindiUrduOnly"),
            autoStartShareDownloads = bool("autoStartShareDownloads"),
            downloadQuality = string("downloadQuality")?.takeIf {
                it == SettingsStore.QUALITY_MP3_128 ||
                    it == SettingsStore.QUALITY_MP3_320 ||
                    it == SettingsStore.QUALITY_M4A_BEST
            },
            songsDownloadQuality =
                string("songsDownloadQuality")?.takeIf {
                    it == SettingsStore.QUALITY_MP3_128 ||
                        it == SettingsStore.QUALITY_MP3_320 ||
                        it == SettingsStore.QUALITY_M4A_BEST
                },
            naatDownloadQuality =
                string("naatDownloadQuality")?.takeIf {
                    it == SettingsStore.QUALITY_MP3_128 ||
                        it == SettingsStore.QUALITY_MP3_320 ||
                        it == SettingsStore.QUALITY_M4A_BEST
                },
            qawwaliDownloadQuality =
                string("qawwaliDownloadQuality")?.takeIf {
                    it == SettingsStore.QUALITY_MP3_128 ||
                        it == SettingsStore.QUALITY_MP3_320 ||
                        it == SettingsStore.QUALITY_M4A_BEST
                },
            wifiOnlyDownloads = bool("wifiOnlyDownloads"),
            maxConcurrentDownloads = int("maxConcurrentDownloads")
                ?.coerceIn(1, 3),
            autoRetryDownloads = bool("autoRetryDownloads"),
            downloadGlobalSpeedLimitKbPerSec =
                int("downloadGlobalSpeedLimitKbPerSec")?.let {
                    com.offerpk.musicdownloader.download
                        .DownloadDataSaver.sanitizeSpeedKbPerSec(it)
                },
            downloadPerDownloadSpeedLimitKbPerSec =
                int("downloadPerDownloadSpeedLimitKbPerSec")?.let {
                    com.offerpk.musicdownloader.download
                        .DownloadDataSaver.sanitizeSpeedKbPerSec(it)
                },
            mobileDailyBudgetMb = int("mobileDailyBudgetMb")?.let {
                com.offerpk.musicdownloader.download
                    .DownloadDataSaver.sanitizeBudgetMb(it)
            },
            mobileMonthlyBudgetMb = int("mobileMonthlyBudgetMb")?.let {
                com.offerpk.musicdownloader.download
                    .DownloadDataSaver.sanitizeBudgetMb(it)
            },
            budgetAction = string("budgetAction")?.takeIf {
                it == "WARN_ONLY" || it == "PAUSE_AT_LIMIT"
            },
            wifiUnlimitedDataSaver = bool("wifiUnlimitedDataSaver"),
            eqEnabled = bool("eqEnabled"),
            eqPreset = string("eqPreset")?.take(64),
            eqCustomBands = string("eqCustomBands")?.takeIf {
                it.matches(Regex("-?\\d+(,-?\\d+){0,9}"))
            },
            bassBoost = int("bassBoost")?.coerceIn(0, 1000),
            surround8dEnabled = bool("surround8dEnabled"),
            aiDailySongsEnabled = bool("aiDailySongsEnabled"),
            aiDailyWifiOnly = bool("aiDailyWifiOnly"),
            aiPodcastAutoNetworkEnabled =
                bool("aiPodcastAutoNetworkEnabled"),
            aiIndexAutoNetworkEnabled =
                bool("aiIndexAutoNetworkEnabled"),
            aiAutoNetworkWifiOnly = bool("aiAutoNetworkWifiOnly"),
            musicSpeed = (obj.opt("musicSpeed") as? Number)?.toFloat()
                ?.takeIf { it.isFinite() }?.coerceIn(0.25f, 3f),
            naatSpeed = (obj.opt("naatSpeed") as? Number)?.toFloat()
                ?.takeIf { it.isFinite() }?.coerceIn(0.25f, 3f),
            qawwaliSpeed = (obj.opt("qawwaliSpeed") as? Number)?.toFloat()
                ?.takeIf { it.isFinite() }?.coerceIn(0.25f, 3f),
            lyricsGlobalOffsetMs = (obj.opt("lyricsGlobalOffsetMs")
                as? Number)?.toLong()?.let { LyricsOffset.clamp(it) },
            // v3.08 fields, each validated/clamped like editor
            // input so a hand-edited backup cannot push the app
            // into an impossible state. Unknown enum names are
            // dropped (null = leave the phone's value alone).
            discoverWifiOnlyRefresh = bool("discoverWifiOnlyRefresh"),
            lyricsAlternateLanguageTag =
                string("lyricsAlternateLanguageTag")?.takeIf {
                    it == "en" || it == "ur-Latn"
                },
            lyricsAlternateVisible = bool("lyricsAlternateVisible"),
            eqAutoOutput = bool("eqAutoOutput"),
            eqSpeakerPreset = string("eqSpeakerPreset")?.takeIf {
                com.offerpk.musicdownloader.playback.EqOutputPolicy
                    .normalizeCategoryPreset(it) != null
            },
            eqWiredPreset = string("eqWiredPreset")?.takeIf {
                com.offerpk.musicdownloader.playback.EqOutputPolicy
                    .normalizeCategoryPreset(it) != null
            },
            eqBluetoothPreset = string("eqBluetoothPreset")?.takeIf {
                com.offerpk.musicdownloader.playback.EqOutputPolicy
                    .normalizeCategoryPreset(it) != null
            },
            eqSongsPreset = string("eqSongsPreset")?.takeIf {
                com.offerpk.musicdownloader.playback.EqOutputPolicy
                    .normalizeCategoryPreset(it) != null
            },
            eqNaatPreset = string("eqNaatPreset")?.takeIf {
                com.offerpk.musicdownloader.playback.EqOutputPolicy
                    .normalizeCategoryPreset(it) != null
            },
            eqQawwaliPreset = string("eqQawwaliPreset")?.takeIf {
                com.offerpk.musicdownloader.playback.EqOutputPolicy
                    .normalizeCategoryPreset(it) != null
            },
            transitionMode = string("transitionMode")?.takeIf {
                it == "OFF" || it == "GAPLESS" || it == "CROSSFADE"
            },
            focusDuckMode = string("focusDuckMode")?.takeIf {
                it == "DUCK" || it == "PAUSE"
            },
            crossfadeSeconds = int("crossfadeSeconds")?.let {
                com.offerpk.musicdownloader.playback.CrossfadePolicy
                    .sanitizeSeconds(it)
            },
            crossfadeAllowNaatQawwali =
                bool("crossfadeAllowNaatQawwali"),
            loudnessEnabled = bool("loudnessEnabled"),
            loudnessSongs = bool("loudnessSongs"),
            loudnessNaat = bool("loudnessNaat"),
            loudnessQawwali = bool("loudnessQawwali"),
            shuffleEnabled = bool("shuffleEnabled"),
            smartShuffleEnabled = bool("smartShuffleEnabled"),
            smartShuffleFixedSeedEnabled =
                bool("smartShuffleFixedSeedEnabled"),
            smartShuffleSeed = (obj.opt("smartShuffleSeed")
                as? Number)?.toLong(),
            playbackRepeatMode = int("playbackRepeatMode")?.takeIf {
                it == 0 || it == 1 || it == 2
            },
            scheduleEnabled = bool("scheduleEnabled"),
            scheduleWindowStartMinute =
                int("scheduleWindowStartMinute")?.let {
                    com.offerpk.musicdownloader.download
                        .DownloadScheduler.sanitizeMinute(it)
                },
            scheduleWindowEndMinute =
                int("scheduleWindowEndMinute")?.let {
                    com.offerpk.musicdownloader.download
                        .DownloadScheduler.sanitizeMinute(it)
                },
            scheduleQuietEnabled = bool("scheduleQuietEnabled"),
            scheduleQuietStartMinute =
                int("scheduleQuietStartMinute")?.let {
                    com.offerpk.musicdownloader.download
                        .DownloadScheduler.sanitizeMinute(it)
                },
            scheduleQuietEndMinute =
                int("scheduleQuietEndMinute")?.let {
                    com.offerpk.musicdownloader.download
                        .DownloadScheduler.sanitizeMinute(it)
                },
            scheduleRequireWifi = bool("scheduleRequireWifi"),
            scheduleRequireCharging = bool("scheduleRequireCharging"),
            scheduleScope = string("scheduleScope")?.takeIf {
                it == "SONGS" || it == "PODCASTS" || it == "BOTH"
            },
            // Theme line is re-validated field-by-field on read
            // (ThemeStudioConfig.decode); here only shape is kept.
            themeStudio = (obj.opt("themeStudio") as? String)
                ?.takeIf {
                    it.length <= 200 &&
                        it.all { c ->
                            c.isLetterOrDigit() || c == '|' ||
                                c == '_' || c == '-'
                        }
                },
            // v4.05: 200 favourites encode to far more than
            // 20k chars; the old cap silently dropped the
            // whole list on restore. Decode + re-encode
            // through the owning policy instead.
            radioFavourites = (obj.opt("radioFavourites") as? String)
                ?.takeIf { it.length <= 262_144 }?.let {
                    com.offerpk.musicdownloader.playback
                        .RadioBrowser.encodeStations(
                            com.offerpk.musicdownloader.playback
                                .RadioBrowser.decodeStations(it),
                        )
                },
            // Re-encoded through the owning policy: only known
            // catalog ids can ever be restored as hidden.
            default100HiddenIds =
                (obj.opt("default100HiddenIds") as? String)
                    ?.takeIf { it.length <= 10000 }?.let {
                        Default100Policy.encodeHidden(
                            Default100Policy.decodeHidden(it),
                        )
                    },
            ambientVolumes = (obj.opt("ambientVolumes") as? String)
                ?.takeIf {
                    it.length <= 200 &&
                        it.all { c ->
                            c.isLetterOrDigit() || c == '=' ||
                                c == ',' || c == '_'
                        }
                },
            boostSpeakerDb = (obj.opt("boostSpeakerDb") as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(0f, 6f),
            boostHeadphoneDb = (obj.opt("boostHeadphoneDb") as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(0f, 10f),
            boostCarDb = (obj.opt("boostCarDb") as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(0f, 10f),
            carAutoSource = (obj.opt("carAutoSource") as? String)?.takeIf { it in setOf("LAST","FAVOURITES","SONGS","NAAT","QAWWALI","PLAYLIST") },
            carAutoPlaylistName = BackupImportPolicy.strictString(
                obj.opt("carAutoPlaylistName"),
                BackupImportPolicy.MAX_NAME_CHARS,
            ).takeIf { it.isNotEmpty() },
            carAutoIdleOnly = obj.opt("carAutoIdleOnly") as? Boolean,
            carAutoWindowEnabled = obj.opt("carAutoWindowEnabled") as? Boolean,
            carAutoWindowStartMinute = (obj.opt("carAutoWindowStartMinute") as? Number)?.toInt()?.coerceIn(0,1439),
            carAutoWindowEndMinute = (obj.opt("carAutoWindowEndMinute") as? Number)?.toInt()?.coerceIn(0,1439),
            autoDjMode = (obj.opt("autoDjMode") as? String)?.takeIf { it in setOf("LONG_DRIVE","HIGH_ENERGY","LATE_NIGHT","MATCH_CURRENT") },
            autoDjSource = (obj.opt("autoDjSource") as? String)?.takeIf { it in setOf("SONGS","NAAT","QAWWALI","FAVOURITES","PLAYLIST") },
            autoDjCrossfadeSeconds = (obj.opt("autoDjCrossfadeSeconds") as? Number)?.toInt()?.takeIf { it in setOf(3,5,8) },
            podcastLanguage = (obj.opt("podcastLanguage") as? String)
                ?.takeIf { it == "original" || it == "urdu" },
            podcastUrduOriginalVolume =
                (obj.opt("podcastUrduOriginalVolume") as? String)
                    ?.takeIf { it == "muted" || it == "low" },
            // v4.38: strict Boolean only; anything else
            // (absent, hand-edited) leaves the phone alone.
            podcastBacklogPrefetchEnabled =
                bool("podcastBacklogPrefetchEnabled"),
            autoBackupFrequency = string("autoBackupFrequency")
                ?.takeIf {
                    it == "OFF" || it == "DAILY" || it == "WEEKLY"
                },
            autoBackupKeep = int("autoBackupKeep")?.let {
                AutoBackupPlan.sanitizeKeep(it)
            },
            // Encoded user data is decoded and re-encoded, so only
            // rows the owning policy accepts can ever be restored.
            savedSearches = (obj.opt("savedSearches") as? String)
                ?.takeIf { it.length <= 100_000 }?.let {
                    com.offerpk.musicdownloader.search
                        .SavedSearchPlanner.encode(
                            com.offerpk.musicdownloader.search
                                .SavedSearchPlanner.decode(it),
                        )
                },
            smartPlaylists = (obj.opt("smartPlaylists") as? String)
                ?.takeIf { it.length <= 100_000 }?.let {
                    SmartPlaylistRules.encode(
                        SmartPlaylistRules.decode(it),
                    )
                },
            listeningGoals = (obj.opt("listeningGoals") as? String)
                ?.takeIf { it.length <= 100_000 }?.let {
                    ListeningGoals.encodeConfigs(
                        ListeningGoals.decodeConfigs(it),
                    )
                },
            // v4.33: unknown language/sort names drop to
            // null, so a hand-edited or future backup can
            // never reset the phone's language or sort.
            appLanguage = string("appLanguage")?.takeIf { value ->
                AppLanguage.entries.any { it.stored == value }
            },
            librarySortName = string("librarySortName")
                ?.takeIf { value ->
                    com.offerpk.musicdownloader.ui.LibrarySort
                        .entries.any { it.name == value }
                },
            listeningHistory =
                (obj.opt("listeningHistory") as? String)
                    ?.takeIf { it.length <= 100_000 }?.let {
                        val now = java.util.Calendar.getInstance()
                        ListeningGoals.mergeEncodedHistory(
                            null, it,
                            ListeningGoals.epochDay(
                                now.get(java.util.Calendar.YEAR),
                                now.get(java.util.Calendar.MONTH) + 1,
                                now.get(
                                    java.util.Calendar.DAY_OF_MONTH,
                                ),
                            ),
                        )
                    },
            // v4.36: absent/invalid = null, so an older or
            // hand-edited backup never resets this phone's
            // lyrics size, TalkBack, sleep dim or podcast
            // speed. Only offered values may travel.
            lyricsFontSizeSp = int("lyricsFontSizeSp")
                ?.takeIf { it in intArrayOf(14, 16, 20, 24) },
            lyricsTalkBackAnnounce =
                bool("lyricsTalkBackAnnounce"),
            sleepDimEnabled = bool("sleepDimEnabled"),
            podcastSpeed = (obj.opt("podcastSpeed") as? Number)
                ?.toFloat()?.takeIf {
                    it in com.offerpk.musicdownloader.download
                        .SavedPodcast.SPEEDS
                },
            // v4.53 Core 4: strict enum names; an
            // unknown/hand-edited value reads null
            // and leaves this phone's choice alone.
            facebookMode = string("facebookMode")
                ?.takeIf { value ->
                    com.offerpk.musicdownloader.download
                        .FacebookDownloadOptions.Mode
                        .entries.any { it.name == value }
                },
            facebookVideoQuality =
                string("facebookVideoQuality")
                    ?.takeIf { value ->
                        com.offerpk.musicdownloader
                            .download
                            .FacebookDownloadOptions
                            .VideoQuality.entries
                            .any { it.name == value }
                    },
            sleepTimerFinishTrack =
                bool("sleepTimerFinishTrack"),
        )
    }
}

/**
 * One export's document plus what was honestly left
 * out of it (v4.44): present-but-unknown section
 * songs/bookmarks are dropped and counted, never
 * carried as legacy-absent. Counts only — no title,
 * id or section name rides along.
 */
data class BackupExportResult(
    val json: String,
    val droppedUnknownCategorySongs: Int = 0,
    val droppedUnknownCategoryBookmarks: Int = 0,
)

/**
 * Reads/writes backups against the real repositories. The UI only has to
 * hand [exportJson]'s result to a file/share sheet and feed a picked
 * file's text to [importJson], then show the [ImportResult].
 * [lyricsRepository] / [settings] are optional so older call sites keep
 * working; when absent, that part is simply not exported/restored.
 */
class BackupManager(
    private val songRepository: SongRepository,
    private val libraryRepository: LibraryRepository,
    private val lyricsRepository: LyricsRepository? = null,
    private val settings: SettingsStore? = null,
    /** App-private custom_artwork folder, for same-phone relink only. */
    private val artworkDir: java.io.File? = null,
    /** Bookmarks/chapters/notes (v2.79); absent = not exported/restored. */
    private val bookmarkRepository: TrackBookmarkRepository? = null,
    /**
     * Podcast subscriptions (v3.72), supplied by their owner so
     * this file never reaches into podcast storage itself.
     * Absent provider = not exported; absent restorer = a
     * backup's subscriptions are reported as not restored
     * rather than silently dropped into the wrong place.
     */
    private val podcastSubscriptionsProvider:
        (() -> List<BackupPodcastSubscription>)? = null,
    private val podcastSubscriptionsRestorer:
        ((List<BackupPodcastSubscription>) -> Int)? = null,
    /**
     * Podcast toggle put-back owner (v4.43): applies
     * one show's toggles for undo-restore. Returns
     * false when the show is no longer subscribed —
     * undo must never re-subscribe or unsubscribe.
     * Absent = toggle undo is counted kept, honestly.
     */
    private val podcastToggleRestorer:
        ((url: String, autoDownload: Boolean,
            autoWifiOnly: Boolean,
            autoChargingOnly: Boolean,
            autoMaxQueue: Int) -> Boolean)? = null,
    /**
     * Category move owner (v3.85), wired by MainActivity to
     * the same move the Library uses (audio file into the
     * target section folder + label/path update). Signature:
     * `(songId, fromCategory, toCategory) -> Boolean` —
     * return true only when the track really is in
     * [toCategory] afterwards; on false/throw leave it
     * exactly as it was. Used by restore's category lift and
     * by undo-restore's category put-back. Absent = the old
     * label-only `setCategory` behaviour, unchanged.
     */
    private val categoryMoveHook: (suspend (
        songId: Long,
        fromCategory: String,
        toCategory: String,
    ) -> Boolean)? = null,
    /**
     * Journal/marker file store (v3.85). Absent = taken from
     * [settings] (noBackupFilesDir); tests may inject one
     * rooted in a temp folder.
     */
    private val restoreJournalStore: RestoreJournalStore? = null,
    /**
     * Podcast playback speed (v4.36), supplied by its owner
     * (the podcast-resume preferences) so this file never
     * reaches into podcast storage itself — the same
     * pattern as the subscriptions above. Absent provider
     * = the speed does not travel in the export; absent
     * restorer = a carried speed is reported as not
     * applied, never counted as restored.
     */
    private val podcastSpeedProvider: (() -> Float?)? = null,
    private val podcastSpeedRestorer: ((Float) -> Unit)? = null,
    /**
     * Facebook tab choice (v4.53 Core 4), supplied
     * by its owner (the Facebook engine's prefs)
     * exactly like podcast speed: provider returns
     * (mode name, quality name), either may be
     * null; restorer applies one field at a time
     * (the other argument null) and returns false
     * when nothing was written. Absent provider =
     * the choice does not travel; absent restorer
     * = a carried choice is reported as not
     * applied, never counted as restored.
     */
    private val facebookOptionsProvider:
        (() -> Pair<String?, String?>)? = null,
    private val facebookOptionsRestorer:
        ((mode: String?, quality: String?) -> Boolean)? =
        null,
) {
    companion object {
        /**
         * Process-wide backup operation lock (v4.42):
         * import, undo and export serialise across every
         * BackupManager instance — the UI manager and
         * AutoBackupWorker's separate instance included.
         * Two concurrent imports can no longer create
         * the same-name playlist twice, undo cannot run
         * mid-import against a half-written journal
         * state, and an export cannot capture a
         * half-restored library. Companion-level on
         * purpose: an instance lock would not see the
         * worker. Encrypted export/import reach it
         * through exportJson/importJson, so the lock is
         * taken exactly once per operation.
         */
        internal val operationMutex = Mutex()
    }

    private val journalStore: RestoreJournalStore?
        get() = restoreJournalStore ?: settings?.restoreJournalStore

    /** Move one track's category, hook first (see above). */
    private suspend fun moveCategory(
        songId: Long,
        fromCategory: String,
        toCategory: String,
    ): Boolean = applyCategoryMove(
        hook = categoryMoveHook,
        songId = songId,
        fromCategory = fromCategory,
        toCategory = toCategory,
        fallbackSetCategory = {
            songRepository.setCategory(songId, toCategory)
        },
        verifyCategory = {
            songRepository.getSongById(songId)?.category
        },
    )

    /** Builds the backup JSON for everything currently in the database. */
    suspend fun exportJson(): String =
        exportJsonWithResult().json

    /**
     * Export plus the honest dropped counts (v4.44):
     * present-but-unknown section rows are left out
     * of the file and counted here so the caller can
     * say so, instead of the file silently carrying
     * them as legacy-absent.
     */
    suspend fun exportJsonWithResult(): BackupExportResult =
        operationMutex.withLock { exportJsonLocked() }

    private suspend fun exportJsonLocked(): BackupExportResult {
        val lyricsBySongId = lyricsRepository?.all()
            ?.associateBy { it.songId } ?: emptyMap()
        val bookmarksBySongId = bookmarkRepository?.all()
            ?.groupBy { it.songId } ?: emptyMap()
        val songs = songRepository.getAllSongsOnce().map { song ->
            val lyrics = lyricsBySongId[song.id]?.let { row ->
                val synced = row.syncedLrc?.takeIf { it.isNotBlank() }
                val plain = row.plainLyrics?.takeIf { it.isNotBlank() }
                if (synced == null && plain == null) {
                    null
                } else {
                    BackupLyrics(
                        syncedLrc = synced,
                        plainLyrics = plain,
                        isCustom = row.isCustom,
                        offsetMs = row.offsetMs,
                        hasOffsetProfile = row.hasOffsetProfile,
                        // Only a current alternate is exported; a
                        // stale one is stripped here, not carried
                        // into a backup to mislabel lyrics later.
                        alternateLyrics =
                            row.currentAlternate()?.text,
                        alternateKind =
                            row.currentAlternate()?.kind?.name,
                        alternateLanguage =
                            row.currentAlternate()?.language?.tag,
                        alternateOriginalChecksum =
                            row.currentAlternate()?.originalChecksum,
                    )
                }
            }
            BackupSong(
                videoId = song.videoId,
                title = song.title,
                uploader = song.uploader,
                isFavourite = song.isFavourite,
                category = ContentCategory
                    .parseStrict(song.category)?.name
                    ?: song.category,
                favoritedAt = song.favoritedAt,
                durationSec = song.durationSec,
                qualityLabel = song.qualityLabel,
                lyrics = lyrics,
                playCount = song.playCount,
                lastPlayedAt = song.lastPlayedAt,
                customArtworkFileName = CustomArtwork.backupFileName(
                    song.customArtworkPath, CustomArtwork.Owner.SONG,
                ),
                album = song.album,
                releaseYear = song.releaseYear,
                genre = song.genre,
                skipStartMs = song.skipStartMs,
                skipEndMs = song.skipEndMs,
                skipUpdatedAt = song.skipUpdatedAt,
                boostSpeakerDb = song.boostSpeakerDb,
                boostHeadphoneDb = song.boostHeadphoneDb,
                boostCarDb = song.boostCarDb,
                djBpm = song.djBpm,
                djEnergy = song.djEnergy,
                djConfidence = song.djConfidence,
                djAnalyzedAt = song.djAnalyzedAt,
                dateAddedMs = song.dateAdded.takeIf { it > 0L },
                isAiDownload = song.isAiDownload,
                bookmarks = bookmarksBySongId[song.id]
                    .orEmpty().mapNotNull { mark ->
                    val strictCategory = ContentCategory
                        .parseStrict(mark.category)
                        ?: return@mapNotNull null
                    BackupBookmark(
                        positionMs = mark.positionMs,
                        endPositionMs = mark.endPositionMs,
                        title = mark.title,
                        note = mark.note,
                        kind = mark.bookmarkKind.name,
                        category = strictCategory.name,
                        createdAt = mark.createdAt,
                        updatedAt = mark.updatedAt,
                    )
                },
            )
        }
        val libraries = libraryRepository.getLibrariesOnce().map { library ->
            BackupLibrary(
                name = library.name,
                songVideoIds = libraryRepository
                    .getLibrarySongsOnce(library.id)
                    .map { it.videoId },
                songKeys = libraryRepository
                    .getLibrarySongsOnce(library.id)
                    .map { backupSongKey(it.category, it.videoId) },
                customArtworkFileName = CustomArtwork.backupFileName(
                    library.customArtworkPath, CustomArtwork.Owner.PLAYLIST,
                ),
            )
        }
        // v4.36: a legacy list over the 500 cap refuses
        // export with the exact count and reason, instead
        // of a generic verification failure after a silent
        // cap-trim. Nothing is deleted or trimmed here —
        // the user unsubscribes, then exports whole.
        val carriedSubscriptions =
            podcastSubscriptionsProvider?.invoke()
        if (carriedSubscriptions != null) {
            val overflow = podcastSubscriptionsOverflow(
                emptySet(), carriedSubscriptions,
            )
            if (overflow > 0) {
                val total = MAX_BACKUP_PODCAST_SUBSCRIPTIONS +
                    overflow
                throw BackupException(
                    BackupErrorCode
                        .PODCAST_SUBSCRIPTIONS_OVER_CAP,
                    "Podcast subscriptions are $total, over " +
                        "the $MAX_BACKUP_PODCAST_SUBSCRIPTIONS " +
                        "limit; unsubscribe some shows, then " +
                        "export again. Nothing was deleted.",
                    detailCount = total,
                )
            }
        }
        // v4.10: odd rows deduped/clamped at snapshot, so
        // one duplicate or long title never blocks backup.
        val data = BackupExportSnapshot.sanitize(
            BackupData(
                version = BackupFormat.VERSION,
                exportedAt = System.currentTimeMillis(),
                songs = songs,
                libraries = libraries,
                settings = settings?.let { snapshotSettings(it) },
                podcastSubscriptions = carriedSubscriptions,
            ),
        )
        val json = BackupFormat.toJson(data)
        verifyExport(json, data)
        return BackupExportResult(
            json = json,
            droppedUnknownCategorySongs =
                data.droppedUnknownCategorySongs,
            droppedUnknownCategoryBookmarks =
                data.droppedUnknownCategoryBookmarks,
        )
    }

    /**
     * v4.08: never hand out a backup our own importer would
     * reject or silently truncate. Counts must round-trip.
     */
    private fun verifyExport(
        json: String,
        expected: BackupData,
    ) {
        // v4.49 Core 8: UTF-8 bytes too, not chars
        // alone — an Urdu-heavy document inside the
        // char cap can pass the file byte cap our
        // importer enforces, and must refuse here
        // with TOO_LARGE instead of writing a backup
        // that cannot be read back.
        if (json.length > BackupImportPolicy.MAX_JSON_CHARS ||
            !BackupImportPolicy.fitsFileByteCap(json) ||
            expected.songs.size > BackupImportPolicy.MAX_SONGS ||
            expected.libraries.size >
            BackupImportPolicy.MAX_LIBRARIES
        ) {
            throw BackupException(
                BackupErrorCode.TOO_LARGE,
                "Backup is too large to restore safely",
            )
        }
        val parsed = BackupFormat.parse(json)
        val mismatch = BackupExportVerifier
            .mismatchSection(expected, parsed)
        if (!parsed.integrityVerified || mismatch != null) {
            throw BackupException(
                BackupErrorCode.VERIFICATION_FAILED,
                "Backup verification failed: " +
                    (mismatch ?: "integrity"),
            )
        }
    }

    private fun todayEpochDay(): Long {
        val now = java.util.Calendar.getInstance()
        return ListeningGoals.epochDay(
            now.get(java.util.Calendar.YEAR),
            now.get(java.util.Calendar.MONTH) + 1,
            now.get(java.util.Calendar.DAY_OF_MONTH),
        )
    }

    private fun snapshotSettings(store: SettingsStore): BackupSettings {
        // One Facebook snapshot for both fields
        // (v4.53): invoking the provider twice could
        // pair a mode from before a tab change with
        // a quality from after it.
        val facebookOptions =
            facebookOptionsProvider?.invoke()
        return BackupSettings(
            bluetoothAutoplay = store.bluetoothAutoplay,
            carModeOpenOnBluetooth = store.carModeOpenOnBluetooth,
            autoResume = store.autoResume,
            hindiUrduOnly = store.hindiUrduOnly,
            autoStartShareDownloads = store.autoStartShareDownloads,
            downloadQuality = store.downloadQuality,
            songsDownloadQuality =
                store.rawQualityForCategory(ContentCategory.SONGS),
            naatDownloadQuality =
                store.rawQualityForCategory(ContentCategory.NAAT),
            qawwaliDownloadQuality =
                store.rawQualityForCategory(
                    ContentCategory.QAWWALI,
                ),
            wifiOnlyDownloads = store.wifiOnlyDownloads,
            maxConcurrentDownloads = store.maxConcurrentDownloads,
            autoRetryDownloads = store.autoRetryDownloads,
            downloadGlobalSpeedLimitKbPerSec =
                store.downloadGlobalSpeedLimitKbPerSec,
            downloadPerDownloadSpeedLimitKbPerSec =
                store.downloadPerDownloadSpeedLimitKbPerSec,
            mobileDailyBudgetMb = store.mobileDailyBudgetMb,
            mobileMonthlyBudgetMb = store.mobileMonthlyBudgetMb,
            budgetAction = store.budgetAction,
            wifiUnlimitedDataSaver = store.wifiUnlimitedDataSaver,
            eqEnabled = store.eqEnabled,
            eqPreset = store.eqPreset,
            eqCustomBands = store.eqCustomBands,
            bassBoost = store.bassBoost,
            surround8dEnabled = store.surround8dEnabled,
            aiDailySongsEnabled = store.aiDailySongsEnabled,
            aiDailyWifiOnly = store.aiDailyWifiOnly,
            aiPodcastAutoNetworkEnabled =
                store.aiPodcastAutoNetworkEnabled,
            aiIndexAutoNetworkEnabled =
                store.aiIndexAutoNetworkEnabled,
            aiAutoNetworkWifiOnly = store.aiAutoNetworkWifiOnly,
            musicSpeed = store.speedForCategory(ContentCategory.SONGS),
            naatSpeed = store.speedForCategory(ContentCategory.NAAT),
            qawwaliSpeed = store.speedForCategory(ContentCategory.QAWWALI),
            lyricsGlobalOffsetMs = store.lyricsGlobalOffsetMs,
            discoverWifiOnlyRefresh = store.discoverWifiOnlyRefresh,
            lyricsAlternateLanguageTag = store.lyricsAlternateLanguageTag,
            lyricsAlternateVisible = store.lyricsAlternateVisible,
            eqAutoOutput = store.eqAutoOutput,
            eqSpeakerPreset = store.eqRoutePreset(
                com.offerpk.musicdownloader.playback.EqOutputRoute.SPEAKER,
            ),
            eqWiredPreset = store.eqRoutePreset(
                com.offerpk.musicdownloader.playback.EqOutputRoute.WIRED,
            ),
            eqBluetoothPreset = store.eqRoutePreset(
                com.offerpk.musicdownloader.playback
                    .EqOutputRoute.BLUETOOTH_CAR,
            ),
            eqSongsPreset = store.eqCategoryPreset(ContentCategory.SONGS),
            eqNaatPreset = store.eqCategoryPreset(ContentCategory.NAAT),
            eqQawwaliPreset =
                store.eqCategoryPreset(ContentCategory.QAWWALI),
            transitionMode = store.transitionMode.name,
            focusDuckMode = store.focusDuckMode.name,
            crossfadeSeconds = store.crossfadeSeconds,
            crossfadeAllowNaatQawwali = store.crossfadeAllowNaatQawwali,
            loudnessEnabled = store.loudnessNormalizationEnabled,
            loudnessSongs =
                store.loudnessEnabledForCategory(ContentCategory.SONGS),
            loudnessNaat =
                store.loudnessEnabledForCategory(ContentCategory.NAAT),
            loudnessQawwali =
                store.loudnessEnabledForCategory(ContentCategory.QAWWALI),
            shuffleEnabled = store.shuffleEnabled,
            smartShuffleEnabled = store.smartShuffleEnabled,
            smartShuffleFixedSeedEnabled =
                store.smartShuffleFixedSeedEnabled,
            smartShuffleSeed = store.smartShuffleSeed,
            playbackRepeatMode = store.playbackRepeatMode,
            scheduleEnabled = store.downloadScheduleConfig().enabled,
            scheduleWindowStartMinute =
                store.downloadScheduleConfig().windowStartMinute,
            scheduleWindowEndMinute =
                store.downloadScheduleConfig().windowEndMinute,
            scheduleQuietEnabled =
                store.downloadScheduleConfig().quietEnabled,
            scheduleQuietStartMinute =
                store.downloadScheduleConfig().quietStartMinute,
            scheduleQuietEndMinute =
                store.downloadScheduleConfig().quietEndMinute,
            scheduleRequireWifi =
                store.downloadScheduleConfig().requireWifi,
            scheduleRequireCharging =
                store.downloadScheduleConfig().requireCharging,
            scheduleScope = store.downloadScheduleConfig().scope.name,
            themeStudio = store.themeStudioRaw,
            // v4.13: canonicalize like parse does, so an
            // empty or legacy list cannot block export.
            radioFavourites =
                com.offerpk.musicdownloader.playback.RadioBrowser
                    .encodeStations(
                        com.offerpk.musicdownloader.playback
                            .RadioBrowser.decodeStations(
                                store.radioFavouritesRaw,
                            ),
                    ),
            ambientVolumes = store.ambientVolumesRaw,
            default100HiddenIds = store.default100HiddenIdsRaw,
            boostSpeakerDb = store.boostSpeakerDb,
            boostHeadphoneDb = store.boostHeadphoneDb,
            boostCarDb = store.boostCarDb,
            carAutoSource = store.carAutoSource,
            carAutoPlaylistName = store.carAutoPlaylistName,
            carAutoIdleOnly = store.carAutoIdleOnly,
            carAutoWindowEnabled = store.carAutoWindowEnabled,
            carAutoWindowStartMinute = store.carAutoWindowStartMinute,
            carAutoWindowEndMinute = store.carAutoWindowEndMinute,
            autoDjMode = store.autoDjMode.name,
            autoDjSource = store.autoDjSource.name,
            autoDjCrossfadeSeconds = store.autoDjCrossfadeSeconds,
            podcastLanguage = store.podcastLanguage.stored,
            podcastUrduOriginalVolume =
                store.podcastUrduOriginalVolume.stored,
            podcastBacklogPrefetchEnabled =
                store.podcastBacklogPrefetchEnabled,
            autoBackupFrequency = store.autoBackupFrequency,
            autoBackupKeep = store.autoBackupKeep,
            // Re-encoded through the owning policies, exactly as
            // parse does, so preview change-counting compares
            // like with like (no phantom "will change").
            savedSearches = com.offerpk.musicdownloader.search
                .SavedSearchPlanner.encode(
                    com.offerpk.musicdownloader.search
                        .SavedSearchPlanner.decode(store.savedSearches),
                ),
            smartPlaylists = SmartPlaylistRules.encode(
                SmartPlaylistRules.decode(store.smartPlaylists),
            ),
            listeningHistory = ListeningGoals.mergeEncodedHistory(
                store.listeningHistory, null, todayEpochDay(),
            ),
            listeningGoals = ListeningGoals.encodeConfigs(
                ListeningGoals.decodeConfigs(store.listeningGoals),
            ),
            // v4.33: language always travels (its stored
            // form, "phone" included); sort travels only
            // once the user has actually chosen one, so an
            // untouched phone never overwrites a chosen sort.
            appLanguage = store.appLanguage.stored,
            // Canonicalised like parse, so a legacy/odd
            // stored name can never block the whole export
            // at verification; it simply does not travel.
            librarySortName = store.librarySortName
                ?.takeIf { value ->
                    com.offerpk.musicdownloader.ui.LibrarySort
                        .entries.any { it.name == value }
                },
            // v4.36: lyrics size/TalkBack and sleep dim
            // always travel (their stored choices); podcast
            // speed travels only through its owner and only
            // as an offered speed, so a corrupt saved value
            // can never block the whole export.
            lyricsFontSizeSp = store.lyricsFontSizeSp,
            lyricsTalkBackAnnounce = store.lyricsTalkBackAnnounce,
            sleepDimEnabled = store.sleepDimEnabled,
            podcastSpeed = podcastSpeedProvider?.invoke()
                ?.takeIf {
                    it in com.offerpk.musicdownloader.download
                        .SavedPodcast.SPEEDS
                },
            // v4.53 Core 4: Facebook choice through
            // its owner, strict names only so a
            // corrupt saved value can never block
            // the whole export; sleep finish-track
            // flag from the store (deadline/total
            // never travel).
            facebookMode = facebookOptions
                ?.first?.takeIf { value ->
                    com.offerpk.musicdownloader.download
                        .FacebookDownloadOptions.Mode
                        .entries.any { it.name == value }
                },
            facebookVideoQuality = facebookOptions
                ?.second?.takeIf { value ->
                    com.offerpk.musicdownloader.download
                        .FacebookDownloadOptions
                        .VideoQuality.entries
                        .any { it.name == value }
                },
            sleepTimerFinishTrack =
                store.sleepTimerFinishTrack,
        )
    }

    /**
     * The same backup document as [exportJson], wrapped in the
     * password-encrypted envelope (v2.71, see EncryptedBackup.kt).
     * Manual export only: the password is used for this one
     * derivation and never stored, so automatic backup — which runs
     * with nobody present to type it — stays plain by design.
     * CPU-heavy (PBKDF2); call off the main thread. The caller owns
     * [password] and wipes it after the call.
     */
    suspend fun exportEncryptedJson(password: CharArray): String =
        exportEncryptedJsonWithResult(password).json

    /** Encrypted export with the same dropped counts. */
    suspend fun exportEncryptedJsonWithResult(
        password: CharArray,
    ): BackupExportResult {
        val result = exportJsonWithResult()
        val envelope = EncryptedBackupCrypto.encrypt(
            result.json, password,
        )
        // v4.49 Core 8: base64 inflates the plain
        // document by a third, so a plain backup near
        // the caps can wrap into an envelope past
        // MAX_FILE_BYTES — the very cap the bounded
        // import read enforces. Refuse typed TOO_LARGE
        // here, before the caller writes anything;
        // nothing is written, trimmed or deleted.
        BackupImportPolicy.requireFitsFileByteCap(envelope)
        return result.copy(json = envelope)
    }

    /**
     * Decrypts an encrypted envelope and merges it exactly like
     * [importJson]. A wrong password or a tampered file throws
     * [EncryptedBackupException] before anything is merged.
     * CPU-heavy (PBKDF2); call off the main thread. The caller owns
     * [password] and wipes it after the call.
     */
    suspend fun importEncryptedJson(
        envelopeText: String,
        password: CharArray,
    ): ImportResult =
        importJson(EncryptedBackupCrypto.decrypt(envelopeText, password))

    /**
     * Merges a backup into the current database (see file header).
     * Idempotent: importing the same backup twice changes nothing the
     * second time, apart from re-reporting still-missing songs and
     * conflicts it kept.
     */
    /**
     * Preview of what [importJson] would do with [json], without
     * changing anything (v3.08). [fileSizeBytes] is the picked
     * file's size, shown so the user can sanity-check the file
     * before confirming. Uses the same merge policies as the
     * import, so the counts match what confirming will do.
     */
    /**
     * Resolve one backup song to the phone copy it may claim
     * (v3.83 identity, see [backupSongResolution]). Null means
     * that (videoId, category) copy is missing here.
     */
    private suspend fun resolveBackupSong(
        backupSong: BackupSong,
        backupCategoriesById: Map<String, Set<String?>>,
    ): Song? {
        val copies = songRepository
            .getSongsByVideoId(backupSong.videoId)
        val resolution = backupSongResolution(
            backupSong.category,
            backupCategoriesById[backupSong.videoId].orEmpty(),
            copies.map { it.category }.toSet(),
        )
        return when (resolution) {
            BackupSongResolution.MISSING -> null
            BackupSongResolution.EXACT ->
                copies.firstOrNull {
                    it.category == backupSong.category
                } ?: copies.firstOrNull()
            BackupSongResolution.LIFT_FROM_SONGS ->
                copies.firstOrNull {
                    it.category == ContentCategory.SONGS.name
                }
            BackupSongResolution.KEEP_EXISTING -> {
                val backupCats = backupCategoriesById[
                    backupSong.videoId,
                ].orEmpty().filterNotNull().toSet()
                copies.firstOrNull { it.category !in backupCats }
                    ?: copies.firstOrNull()
            }
        }
    }

    /** Exact playlist-key lookup; legacy ids claim any copy. */
    private suspend fun resolvePlaylistKey(
        key: String,
    ): Song? {
        val (category, videoId) = parseBackupSongKey(key)
            ?: return null
        return songRepository.getSongsByVideoId(videoId)
            .firstOrNull { it.category == category }
    }

    /**
     * Read-only twin of the import's cover relink check
     * (v4.36): the managed copy still exists on this phone
     * at a sane size, so confirming would relink it. The
     * preview itself copies nothing.
     */
    private fun managedArtworkRelinkable(
        backupFileName: String?,
        owner: CustomArtwork.Owner,
    ): Boolean {
        val dir = artworkDir ?: return false
        val clean = CustomArtwork.sanitizedBackupFileName(
            backupFileName, owner,
        ) ?: return false
        val source = java.io.File(dir, clean)
        return source.isFile &&
            source.length() in 1..CustomArtwork.MAX_OUTPUT_BYTES
    }

    suspend fun previewJson(
        json: String,
        fileSizeBytes: Long,
    ): BackupPreview {
        val backup = BackupFormat.parse(json)
        val backupCategoriesById = backup.songs
            .groupBy { it.videoId }
            .mapValues { (_, rows) ->
                rows.map { it.category }.toSet()
            }
        val presentByKey = mutableMapOf<String, Song>()
        val missingIds = linkedSetOf<String>()
        var favourites = 0
        var categories = 0
        var categoryConflicts = 0
        var lyrics = 0
        var lyricsKept = 0
        var bookmarks = 0
        // v4.36: present = backup rows that resolve to a
        // copy on this phone (claimable or kept-existing —
        // both are here, neither is missing); metadata and
        // the missing songs' waiting lyrics/bookmarks are
        // counted with the import's own policies.
        var resolvedSongs = 0
        var metadata = 0
        var lyricsForMissing = 0
        var bookmarksForMissing = 0
        backup.songs.forEach { backupSong ->
            val existing = resolveBackupSong(
                backupSong, backupCategoriesById,
            )
            if (existing == null) {
                missingIds += backupSongKey(
                    backupSong.category ?: "", backupSong.videoId,
                )
                if (backupSong.lyrics != null) {
                    lyricsForMissing++
                }
                if (backupSong.bookmarks.isNotEmpty()) {
                    bookmarksForMissing++
                }
                return@forEach
            }
            resolvedSongs++
            metadata += metadataRestoreCount(
                existing = existing,
                backup = backupSong,
                artworkRelinkable = managedArtworkRelinkable(
                    backupSong.customArtworkFileName,
                    CustomArtwork.Owner.SONG,
                ),
            )
            if (backupPlaylistKeyClaimable(
                    existing.category, backupSong.category, null,
                )
            ) {
                presentByKey[backupSongKey(
                    backupSong.category ?: "", backupSong.videoId,
                )] = existing
            }
            if (backupSong.isFavourite && !existing.isFavourite) {
                favourites++
            }
            when (categoryMerge(existing.category, backupSong.category)) {
                CategoryMerge.APPLY -> categories++
                CategoryMerge.KEEP_EXISTING -> categoryConflicts++
                CategoryMerge.NO_CHANGE -> Unit
            }
            if (backupSong.lyrics != null) {
                val repo = lyricsRepository
                if (repo == null) {
                    lyricsKept++
                } else {
                    val row = repo.cached(existing.id)
                    val existingLyrics = row?.let {
                        val synced =
                            it.syncedLrc?.takeIf { s -> s.isNotBlank() }
                        val plain =
                            it.plainLyrics?.takeIf { s -> s.isNotBlank() }
                        if (synced == null && plain == null) {
                            null
                        } else {
                            BackupLyrics(
                                synced, plain,
                                isCustom = it.isCustom,
                                offsetMs = it.offsetMs,
                                hasOffsetProfile = it.hasOffsetProfile,
                                alternateLyrics = it.alternateLyrics,
                                alternateKind = it.alternateKind,
                                alternateLanguage = it.alternateLanguage,
                                alternateOriginalChecksum =
                                    it.alternateOriginalChecksum,
                            )
                        }
                    }
                    val merged =
                        mergeLyrics(existingLyrics, backupSong.lyrics)
                    if (merged.changed) lyrics++
                    if (merged.keptExistingConflict) lyricsKept++
                }
            }
            if (backupSong.bookmarks.isNotEmpty()) {
                val repo = bookmarkRepository
                if (repo != null) {
                    val effectiveCategory = if (
                        categoryMerge(
                            existing.category, backupSong.category,
                        ) == CategoryMerge.APPLY
                    ) {
                        backupSong.category!!
                    } else {
                        existing.category
                    }
                    bookmarks += BookmarkPolicy.mergeIncoming(
                        existing = repo.forSong(existing.id),
                        incoming = backupSong.bookmarks.map { mark ->
                            TrackBookmark(
                                songId = existing.id,
                                positionMs = mark.positionMs,
                                endPositionMs = mark.endPositionMs,
                                title = mark.title,
                                note = mark.note,
                                kind = mark.kind,
                                category = mark.category,
                                createdAt = mark.createdAt,
                                updatedAt = mark.updatedAt,
                            )
                        },
                        songId = existing.id,
                        category = effectiveCategory,
                        durationMs = maxOf(
                            existing.durationSec,
                            backupSong.durationSec,
                        ) * 1000L,
                    ).size
                }
            }
        }
        val existingLibraries = libraryRepository.getLibrariesOnce()
            .associateBy { it.name.trim().lowercase() }
        var librariesToCreate = 0
        var links = 0
        backup.libraries.forEach { backupLibrary ->
            val existingLibrary =
                existingLibraries[backupLibrary.name.lowercase()]
            if (existingLibrary == null) librariesToCreate++
            // Playlist cover relink counts as metadata in
            // the import; count it here the same way.
            if (existingLibrary?.customArtworkPath
                    .isNullOrBlank() &&
                backupLibrary.customArtworkFileName != null &&
                managedArtworkRelinkable(
                    backupLibrary.customArtworkFileName,
                    CustomArtwork.Owner.PLAYLIST,
                )
            ) {
                metadata++
            }
            val memberKeys =
                backupLibraryMemberKeys(backupLibrary)
            memberKeys.forEach { key ->
                val song = if (key.startsWith(":")) {
                    songRepository.getSongByVideoId(
                        key.drop(1),
                    )
                } else {
                    presentByKey[key] ?: resolvePlaylistKey(key)
                        ?.also { presentByKey[key] = it }
                }
                if (song == null) {
                    missingIds += key
                } else if (
                    existingLibrary == null ||
                    existingLibrary.id !in
                    libraryRepository.getLibraryIdsForSong(song.id)
                ) {
                    links++
                }
            }
        }
        val backupSettings = backup.settings
        // One podcast snapshot for every podcast count
        // (v4.42): the provider used to be invoked three
        // times, so a subscription change between calls
        // could make add/auto/overflow disagree with
        // each other — and the restrictive merge on
        // existing subscriptions was counted nowhere.
        val carriedSubscriptions = backup.podcastSubscriptions
        val existingSubscriptions =
            if (carriedSubscriptions != null) {
                podcastSubscriptionsProvider?.invoke()
                    .orEmpty()
            } else {
                emptyList()
            }
        val existingSubscriptionUrls =
            existingSubscriptions.map { it.url }.toSet()
        val subscriptionsToAdd = carriedSubscriptions?.let {
            podcastSubscriptionsToAdd(
                existingSubscriptionUrls, it,
            )
        }.orEmpty()
        return BackupPreview(
            formatVersion = backup.version,
            exportedAt = backup.exportedAt,
            fileSizeBytes = fileSizeBytes.coerceAtLeast(0L),
            // v4.36: present = resolved copies, missing =
            // the exact missing keys the import summary
            // will report (backup rows + playlist-only
            // members), total = present + missing — the
            // three numbers always add up.
            totalSongs = resolvedSongs + missingIds.size,
            presentSongs = resolvedSongs,
            missingSongs = missingIds.size,
            metadataToRestore = metadata,
            lyricsForMissingSongs = lyricsForMissing,
            bookmarksForMissingSongs = bookmarksForMissing,
            autoBackupOnAfterRestore =
                (backup.settings?.autoBackupFrequency
                    ?: settings?.autoBackupFrequency)
                    ?.let {
                        it == AutoBackupFrequency.DAILY.name ||
                            it == AutoBackupFrequency.WEEKLY.name
                    } == true,
            favouritesToRestore = favourites,
            categoriesToApply = categories,
            categoryConflictsKept = categoryConflicts,
            lyricsToRestore = lyrics,
            lyricsKeptExisting = lyricsKept,
            bookmarksToAdd = bookmarks,
            totalLibraries = backup.libraries.size,
            librariesToCreate = librariesToCreate,
            linksToAdd = links,
            settingsPresent = backupSettings?.let {
                countSettingsPresent(it)
            } ?: 0,
            settingsThatWillChange = if (
                backupSettings != null && settings != null
            ) {
                // Count what will really land (v3.99), not
                // the raw backup values the privacy merge
                // may refuse to apply. A carried podcast
                // speed with no restorer wired cannot land,
                // so it never counts as a promised change.
                snapshotSettings(settings).let { current ->
                    countSettingsChanges(
                        effectiveBackupSettings(
                            current,
                            // A carried value whose owner
                            // is not wired cannot land:
                            // podcast speed (v4.36) and
                            // the Facebook choice (v4.53)
                            // never count as a promised
                            // change without a restorer.
                            backupSettings.copy(
                                podcastSpeed =
                                    if (podcastSpeedRestorer ==
                                        null
                                    ) {
                                        null
                                    } else {
                                        backupSettings
                                            .podcastSpeed
                                    },
                                facebookMode =
                                    if (facebookOptionsRestorer ==
                                        null
                                    ) {
                                        null
                                    } else {
                                        backupSettings
                                            .facebookMode
                                    },
                                facebookVideoQuality =
                                    if (facebookOptionsRestorer ==
                                        null
                                    ) {
                                        null
                                    } else {
                                        backupSettings
                                            .facebookVideoQuality
                                    },
                            ),
                        ),
                        current,
                    )
                }
            } else {
                0
            },
            podcastSubscriptionsToAdd = subscriptionsToAdd.size,
            // Restrictive merge truth (v4.42): existing
            // subscriptions this restore would tighten.
            // Counted only when a restorer is wired —
            // without one nothing lands, and the preview
            // must not promise a restriction either.
            podcastSubscriptionsToRestrict =
                if (carriedSubscriptions != null &&
                    podcastSubscriptionsRestorer != null
                ) {
                    podcastSubscriptionsToRestrict(
                        existingSubscriptions,
                        carriedSubscriptions,
                    )
                } else {
                    0
                },
            // Disclosure (v3.74): how many of those would
            // auto-download new episodes after restore, so the
            // preview never hides a download the user did not
            // ask for on this phone.
            integrityVerified = backup.integrityVerified,
            droppedUnknownCategorySongs =
                backup.droppedUnknownCategorySongs,
            droppedUnknownCategoryBookmarks =
                backup.droppedUnknownCategoryBookmarks,
            podcastAutoDownloadToAdd =
                subscriptionsToAdd.count { it.autoDownload },
            podcastSubscriptionsOverflow =
                carriedSubscriptions?.let { carried ->
                    podcastSubscriptionsOverflow(
                        existingSubscriptionUrls, carried,
                    )
                } ?: 0,
            radioFavouritesOverflow = radioFavouritesOverflow(
                settings?.radioFavouritesRaw,
                backupSettings?.radioFavourites,
            ),
            duplicateSongRowsMerged =
                backup.duplicateSongRowsMerged,
            duplicateLibraryRowsMerged =
                backup.duplicateLibraryRowsMerged,
            duplicateBookmarksOverCap =
                backup.duplicateBookmarksOverCap,
            smartPlaylistsOverflow = smartPlaylistsOverflow(
                settings?.smartPlaylists,
                backupSettings?.smartPlaylists,
            ),
        )
    }

    suspend fun importJson(json: String): ImportResult =
        operationMutex.withLock { importJsonLocked(json) }

    private suspend fun importJsonLocked(
        json: String,
    ): ImportResult {
        val backup = BackupFormat.parse(json)
        // Write-ahead snapshot (v3.86): resolve every backup
        // song first (read-only), plan the category lifts,
        // and persist marker + planned entries before any
        // mutation. If the snapshot cannot land, restore
        // stops before touching anything — a restore we
        // cannot account for after a crash must not start.
        val backupCategoriesById = backup.songs
            .groupBy { it.videoId }
            .mapValues { (_, rows) ->
                rows.map { it.category }.toSet()
            }
        val preResolved = backup.songs.map { backupSong ->
            backupSong to resolveBackupSong(
                backupSong, backupCategoriesById,
            )
        }
        val startedAtMs = System.currentTimeMillis()
        val storeAtStart = journalStore
        if (storeAtStart != null) {
            val planned = preResolved.mapNotNull {
                    (backupSong, existing) ->
                if (existing == null) return@mapNotNull null
                if (categoryMerge(
                        existing.category, backupSong.category,
                    ) != CategoryMerge.APPLY
                ) {
                    return@mapNotNull null
                }
                val from = ContentCategory.parseStrict(
                    existing.category,
                ) ?: return@mapNotNull null
                val to = ContentCategory.parseStrict(
                    backupSong.category,
                ) ?: return@mapNotNull null
                JournalSnapshotPolicy.entryFor(existing, from, to)
            }.distinctBy { it.songId }
            if (!storeAtStart.writeRestoreSnapshot(
                    planned, startedAtMs,
                )
            ) {
                throw BackupException(
                    BackupErrorCode.GENERIC,
                    "restore snapshot could not be saved",
                )
            }
            storeAtStart.markInProgress(
                startedAtMs, backup.songs.size,
            )
        }
        // Undo journal (v3.08): record the before-state of every
        // song this restore touches, plus each added bookmark,
        // playlist, link and the settings snapshot, so the whole
        // restore can be put back with guarded inverses.
        val journalBefore = linkedMapOf<Long, SongRestoreState>()
        val journalLyrics = mutableListOf<LyricsUndoEntry>()
        val journalBookmarks = mutableListOf<TrackBookmark>()
        val journalLibraries = mutableListOf<Pair<Long, String>>()
        val journalLinks = mutableListOf<Pair<Long, Long>>()
        val journalArtwork =
            mutableListOf<Triple<Long, String?, String?>>()
        val settingsBefore = if (backup.settings != null) {
            settings?.let { snapshotSettings(it) }
        } else {
            null
        }

        val presentByKey = mutableMapOf<String, Song>()
        val missingByKey = linkedMapOf<String, BackupSong>()
        var favouritesRestored = 0
        var categoriesRestored = 0
        var categoryMoveFailures = 0
        var categoryConflictsKept = 0
        var lyricsRestored = 0
        var lyricsKeptExisting = 0
        var lyricsForMissingSongs = 0
        var metadataRestored = 0
        var bookmarksRestored = 0
        var bookmarksForMissingSongs = 0
        var librariesCreated = 0
        var songsLinked = 0
        var settingsRestored = 0
        var podcastSubscriptionsRestored = 0
        var podcastSubscriptionsRestricted = 0
        // Settings count as applied in the journal only
        // once their phase actually started (v4.41): a
        // failure before it must never journal an
        // "applied" set the phone never received, or
        // guarded undo could revert a value that merely
        // coincides with the backup's.
        var settingsPhaseStarted = false
        // Podcast toggle restrictions (v4.43): journalled
        // only once the subscription phase starts, like
        // settings — a failure before it must never
        // journal a restriction that never landed.
        var journalPodcastToggles:
            List<PodcastToggleUndoEntry> = emptyList()
        var podcastPhaseStarted = false

        // Assemble + persist the undo journal of what has
        // landed SO FAR (v4.41). Used at phase checkpoints
        // (a crash mid-import still leaves an undo record
        // for the landed phases), on failure (landed
        // changes are journalled, then the failure
        // rethrows), and at the end. Only songs whose
        // touched fields actually differ are recorded.
        // The in-progress marker + snapshot clear only
        // after the journal really lands (truth gate
        // v3.86) and only when [clearMarker] — a
        // checkpoint keeps both, the import is still
        // running. [replaceEmpty] is the completed-import
        // rule (v3.75: every import replaces the journal,
        // even a no-change one); a failed import that
        // landed nothing undoable keeps the previous
        // restore's journal instead of erasing its undo.
        // Nothing here deletes anything, and the journal
        // carries no key, taste or tombstone — those
        // never enter a backup or its undo record.
        suspend fun persistJournal(
            clearMarker: Boolean,
            replaceEmpty: Boolean,
        ): UndoJournalPersistOutcome {
            val journalSongs = mutableListOf<SongUndoEntry>()
            journalBefore.forEach { (songId, before) ->
                val now = songRepository.getSongById(songId)
                if (now != null) {
                    val after = SongRestoreState.of(now)
                    if (after != before) {
                        journalSongs += SongUndoEntry(before, after)
                    }
                }
            }
            val journal = RestoreUndoJournal(
                restoredAt = System.currentTimeMillis(),
                songs = journalSongs,
                lyrics = journalLyrics.toList(),
                bookmarksAdded = journalBookmarks.toList(),
                librariesCreated = journalLibraries.toList(),
                linksAdded = journalLinks.toList(),
                libraryArtwork = journalArtwork.toList(),
                podcastToggles = if (podcastPhaseStarted) {
                    journalPodcastToggles
                } else {
                    emptyList()
                },
                settingsBefore = settingsBefore,
                // Journal what really landed (v3.99):
                // effective privacy-merged values + radio
                // union, so undo matching compares against
                // the true applied set — and only once the
                // settings phase started (v4.41).
                settingsApplied = if (settingsPhaseStarted) {
                    backup.settings?.let { raw ->
                        settingsBefore?.let { before ->
                            effectiveBackupSettings(before, raw)
                        } ?: raw
                    }
                } else {
                    null
                },
            ).takeIf { !it.isEmpty }
            if (journal == null && !replaceEmpty) {
                // Nothing undoable landed: keep any
                // previous journal; the marker still
                // clears when asked, this import is over.
                if (clearMarker) {
                    journalStore?.clearInProgress()
                    journalStore?.completeRestoreSnapshot()
                }
                return UndoJournalPersistOutcome(
                    journal = null, persisted = true,
                )
            }
            // Persist truth (v4.44): the outcome says
            // whether the journal (or the previous
            // journal's clear) really landed. The
            // marker clears only on a landed write;
            // on failure it stays, and the summary
            // discloses that this restore's undo was
            // not saved instead of presenting the
            // older on-disk journal as this restore's.
            val store = journalStore
            val persisted = if (store != null) {
                val landed = store.writeJournal(journal)
                if (landed && clearMarker) {
                    store.clearInProgress()
                    store.completeRestoreSnapshot()
                }
                landed
            } else if (settings != null) {
                val written = if (journal != null) {
                    RestoreUndoJournalCodec.encode(journal)
                } else {
                    ""
                }
                settings.restoreUndoJournalRaw = written
                settings.restoreUndoJournalRaw == written
            } else {
                // Nowhere to save: a real journal is
                // not persisted; an empty replace has
                // nothing anywhere to clear.
                journal == null
            }
            return UndoJournalPersistOutcome(
                journal = journal, persisted = persisted,
            )
        }

        // Checkpoint (v4.41): journal the landed phases
        // without ending the import. A checkpoint that
        // cannot land never aborts the restore — the
        // marker stays and the final/failure persist
        // retries; cancellation still propagates.
        suspend fun checkpointJournal() {
            try {
                persistJournal(
                    clearMarker = false,
                    replaceEmpty = false,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Marker + snapshot keep telling the truth.
            }
        }

        val journalOutcome = try {
        preResolved.forEach { (backupSong, resolved) ->
            // Re-read the row: an earlier backup row for the
            // same song may already have merged into it.
            val existing = resolved?.let {
                songRepository.getSongById(it.id) ?: it
            }
            if (existing == null) {
                missingByKey[backupSongKey(
                    backupSong.category ?: "", backupSong.videoId,
                )] = backupSong
                if (backupSong.lyrics != null) lyricsForMissingSongs++
                if (backupSong.bookmarks.isNotEmpty()) {
                    bookmarksForMissingSongs++
                }
                return@forEach
            }
            presentByKey[backupSongKey(
                existing.category, backupSong.videoId,
            )] = existing
            if (existing.id !in journalBefore) {
                journalBefore[existing.id] = SongRestoreState.of(existing)
            }

            if (backupSong.isFavourite && !existing.isFavourite) {
                songRepository.setFavourite(
                    existing.id, true,
                    backupSong.favoritedAt ?: System.currentTimeMillis(),
                )
                favouritesRestored++
            } else if (
                existing.isFavourite && existing.favoritedAt == null &&
                backupSong.favoritedAt != null
            ) {
                songRepository.setFavourite(existing.id, true, backupSong.favoritedAt)
                metadataRestored++
            }

            // Category lift (v3.85): through the move hook when
            // wired (file + label together), else label-only as
            // before. A failed move leaves the label untouched
            // and is counted as a failure, never as restored.
            var categoryLifted = false
            when (categoryMerge(existing.category, backupSong.category)) {
                CategoryMerge.APPLY -> {
                    categoryLifted = moveCategory(
                        existing.id,
                        existing.category,
                        backupSong.category!!,
                    )
                    if (categoryLifted) {
                        categoriesRestored++
                    } else {
                        categoryMoveFailures++
                    }
                }
                CategoryMerge.KEEP_EXISTING -> categoryConflictsKept++
                CategoryMerge.NO_CHANGE -> Unit
            }
            // Playlist claim (v4.14): the backup-category key
            // only claims this copy when exact or the lift
            // really landed; otherwise the member reports
            // missing instead of linking another section.
            if (backupPlaylistKeyClaimable(
                    existing.category, backupSong.category,
                    categoryLifted,
                )
            ) {
                presentByKey[backupSongKey(
                    backupSong.category ?: "", backupSong.videoId,
                )] = existing
            }

            // Fill-only metadata: an on-phone value is never replaced.
            if (existing.durationSec <= 0L && backupSong.durationSec > 0L) {
                songRepository.setDurationSec(existing.id, backupSong.durationSec)
                metadataRestored++
            }
            if (existing.qualityLabel.isNullOrBlank() &&
                !backupSong.qualityLabel.isNullOrBlank()
            ) {
                songRepository.setQualityLabel(existing.id, backupSong.qualityLabel)
                metadataRestored++
            }
            // Album/year/genre (v2.69), fill-only like the rest:
            // a value edited on this phone is never replaced by a
            // backup, and title/artist stay as they are here.
            val filledAlbum = existing.album ?: backupSong.album
            val filledYear = existing.releaseYear ?: backupSong.releaseYear
            val filledGenre = existing.genre ?: backupSong.genre
            // v4.24: blank on-phone title/uploader fills
            // from backup; non-blank phone values never
            // replaced. Journal before/after captures it.
            val filledTitle = existing.title.ifBlank {
                backupSong.title
            }
            val filledUploader = existing.uploader.ifBlank {
                backupSong.uploader
            }
            if (filledAlbum != existing.album ||
                filledYear != existing.releaseYear ||
                filledGenre != existing.genre ||
                filledTitle != existing.title ||
                filledUploader != existing.uploader
            ) {
                songRepository.setMetadata(
                    existing.id,
                    TrackMetadata(
                        title = filledTitle,
                        artist = filledUploader,
                        album = filledAlbum,
                        year = filledYear,
                        genre = filledGenre,
                    ),
                )
                metadataRestored++
            }

            // Custom cover metadata: relink only when this phone
            // has no custom cover and the managed copy still exists
            // here. Never overwrite a cover chosen on this phone,
            // and image bytes never travel in the backup.
            if (existing.customArtworkPath.isNullOrBlank() &&
                backupSong.customArtworkFileName != null
            ) {
                val relinked = CustomArtworkStore.copyManagedForBackup(
                    artworkDir, backupSong.customArtworkFileName,
                    CustomArtwork.Owner.SONG, existing.id,
                )
                if (relinked != null) {
                    songRepository.setCustomArtworkPath(existing.id, relinked)
                    metadataRestored++
                }
            }

            // Listening stats merge upward only (see mergePlayStats).
            val (mergedCount, mergedLast) = mergePlayStats(
                existing.playCount,
                existing.lastPlayedAt,
                backupSong.playCount,
                backupSong.lastPlayedAt,
            )
            if (mergedCount != existing.playCount ||
                mergedLast != existing.lastPlayedAt
            ) {
                songRepository.setPlayStats(existing.id, mergedCount, mergedLast)
                metadataRestored++
            }

            // v4.32 AI tag: backup true marks the exact
            // existing row; never clears an on-phone tag.
            if (backupSong.isAiDownload &&
                !existing.isAiDownload
            ) {
                songRepository.markAiDownloads(
                    setOf(
                        existing.videoId to existing.category,
                    ),
                )
                metadataRestored++
            }

            // Skip range: newer updatedAt wins; boost: fill-only per output.
            val backupSkipNewer = (backupSong.skipUpdatedAt ?: 0L) >
                (existing.skipUpdatedAt ?: 0L)
            if (backupSkipNewer &&
                (backupSong.skipStartMs != existing.skipStartMs ||
                    backupSong.skipEndMs != existing.skipEndMs)
            ) {
                songRepository.setSkipRange(
                    existing.id, backupSong.skipStartMs,
                    backupSong.skipEndMs, backupSong.skipUpdatedAt,
                )
                metadataRestored++
            }
            val filledBoostSpeaker = existing.boostSpeakerDb ?: backupSong.boostSpeakerDb
            val filledBoostHeadphone = existing.boostHeadphoneDb ?: backupSong.boostHeadphoneDb
            val filledBoostCar = existing.boostCarDb ?: backupSong.boostCarDb
            if (filledBoostSpeaker != existing.boostSpeakerDb ||
                filledBoostHeadphone != existing.boostHeadphoneDb ||
                filledBoostCar != existing.boostCarDb
            ) {
                songRepository.setBoost(
                    existing.id, filledBoostSpeaker,
                    filledBoostHeadphone, filledBoostCar,
                )
                metadataRestored++
            }

            // v4.21: earlier original add time wins, so
            // restore keeps library order instead of making
            // every restored song look newly added.
            val mergedDateAdded = BackupRestorePolicy
                .mergedDateAddedMs(
                    existing.dateAdded, backupSong.dateAddedMs,
                )
            if (mergedDateAdded != existing.dateAdded) {
                songRepository.setDateAddedEarlier(
                    existing.id, mergedDateAdded,
                )
                metadataRestored++
            }

            // Auto-DJ measurement: fill-only, an on-phone
            // measurement for this exact file always wins.
            // v4.21: only when duration proves same recording
            // and energy/confidence are real, never invented.
            if (existing.djBpm == null && backupSong.djBpm != null &&
                BackupRestorePolicy.djMeasurementRestorable(
                    backupSong.durationSec,
                    existing.durationSec,
                    backupSong.djEnergy,
                    backupSong.djConfidence,
                )
            ) {
                val file = java.io.File(existing.filePath)
                songRepository.setDjMeasurement(
                    existing.id, existing.filePath,
                    backupSong.djBpm,
                    backupSong.djEnergy!!,
                    backupSong.djConfidence!!,
                    backupSong.djAnalyzedAt ?: 0L,
                    if (file.isFile) file.length() else 0L,
                    if (file.isFile) file.lastModified() else 0L,
                )
                metadataRestored++
            }

            if (backupSong.lyrics != null) {
                val repo = lyricsRepository
                if (repo == null) {
                    lyricsKeptExisting++
                } else {
                    val row = repo.cached(existing.id)
                    val existingLyrics = row?.let {
                        val synced = it.syncedLrc?.takeIf { s -> s.isNotBlank() }
                        val plain = it.plainLyrics?.takeIf { s -> s.isNotBlank() }
                        if (synced == null && plain == null) {
                            null
                        } else {
                            BackupLyrics(
                                synced, plain,
                                isCustom = it.isCustom,
                                offsetMs = it.offsetMs,
                                hasOffsetProfile = it.hasOffsetProfile,
                                alternateLyrics = it.alternateLyrics,
                                alternateKind = it.alternateKind,
                                alternateLanguage = it.alternateLanguage,
                                alternateOriginalChecksum =
                                    it.alternateOriginalChecksum,
                            )
                        }
                    }
                    val merged = mergeLyrics(existingLyrics, backupSong.lyrics)
                    if (merged.changed) {
                        val savedRow = TrackLyrics(
                                songId = existing.id,
                                syncedLrc = merged.syncedLrc,
                                plainLyrics = merged.plainLyrics,
                                fetchedAt = row?.fetchedAt
                                    ?: System.currentTimeMillis(),
                                isCustom = merged.isCustom,
                                offsetMs = merged.offsetMs,
                                hasOffsetProfile = merged.hasOffsetProfile,
                                alternateLyrics = merged.alternate?.text,
                                alternateKind =
                                    merged.alternate?.kind?.name,
                                alternateLanguage =
                                    merged.alternate?.language?.tag,
                                alternateOriginalChecksum =
                                    merged.alternate?.originalChecksum,
                        )
                        repo.save(savedRow)
                        journalLyrics += LyricsUndoEntry(
                            songId = existing.id,
                            before = row,
                            after = repo.cached(existing.id) ?: savedRow,
                        )
                        lyricsRestored++
                    }
                    if (merged.keptExistingConflict) lyricsKeptExisting++
                }
            }

            // Bookmarks/chapters/notes (v2.79): add-only merge. The
            // repository skips duplicates and any bookmark whose
            // section snapshot does not match this track's section,
            // so a backup can never drag marks across sections and
            // re-importing adds zero. Nothing is deleted.
            if (backupSong.bookmarks.isNotEmpty()) {
                val repo = bookmarkRepository
                if (repo != null) {
                    // A category this same import just restored counts:
                    // the in-memory row still says SONGS, but the
                    // track's section is now the backup's. Only when
                    // the move actually landed (v3.85): a failed
                    // hook move keeps the old section, so its
                    // bookmarks are judged against that section.
                    val effectiveSong = if (categoryLifted) {
                        existing.copy(category = backupSong.category!!)
                    } else {
                        existing
                    }
                    val addedBookmarks =
                        repo.importForSongReturningIds(
                        song = effectiveSong,
                        incoming = backupSong.bookmarks.map { mark ->
                            TrackBookmark(
                                songId = existing.id,
                                positionMs = mark.positionMs,
                                endPositionMs = mark.endPositionMs,
                                title = mark.title,
                                note = mark.note,
                                kind = mark.kind,
                                category = mark.category,
                                createdAt = mark.createdAt
                                    .takeIf { it > 0L }
                                    ?: System.currentTimeMillis(),
                                updatedAt = mark.updatedAt
                                    .takeIf { it > 0L }
                                    ?: System.currentTimeMillis(),
                            )
                        },
                        durationMs = maxOf(
                            existing.durationSec,
                            backupSong.durationSec,
                        ) * 1000L,
                    )
                    journalBookmarks += addedBookmarks
                    bookmarksRestored += addedBookmarks.size
                }
            }
        }

        checkpointJournal()

        // Re-link libraries, matching existing ones by name. New links
        // are appended after existing tracks, in backup order, so a
        // restored playlist keeps its order without disturbing tracks
        // already in an on-phone playlist of the same name.
        val existingLibraries = libraryRepository.getLibrariesOnce()
            .associateBy { it.name.trim().lowercase() }
        backup.libraries.forEach { backupLibrary ->
            val existingLibrary = existingLibraries[backupLibrary.name.lowercase()]
            val libraryId = existingLibrary?.id
                ?: libraryRepository.createLibrary(backupLibrary.name)
                    .also {
                        librariesCreated++
                        journalLibraries += it to backupLibrary.name
                    }
            if (existingLibrary?.customArtworkPath.isNullOrBlank() &&
                backupLibrary.customArtworkFileName != null
            ) {
                val relinked = CustomArtworkStore.copyManagedForBackup(
                    artworkDir, backupLibrary.customArtworkFileName,
                    CustomArtwork.Owner.PLAYLIST, libraryId,
                )
                if (relinked != null) {
                    journalArtwork += Triple(
                        libraryId,
                        existingLibrary?.customArtworkPath,
                        relinked,
                    )
                    libraryRepository.setCustomArtworkPath(libraryId, relinked)
                    metadataRestored++
                }
            }
            var nextSortOrder = if (existingLibrary == null) {
                0L
            } else {
                (libraryRepository.maxSortOrder(libraryId) ?: -1L) + 1L
            }
            val memberKeys =
                backupLibraryMemberKeys(backupLibrary)
            memberKeys.forEach { key ->
                val song = if (key.startsWith(":")) {
                    songRepository.getSongByVideoId(key.drop(1))
                } else {
                    presentByKey[key] ?: resolvePlaylistKey(key)
                        ?.also { presentByKey[key] = it }
                }
                if (song == null) {
                    // Referenced by a library but absent on the phone (and
                    // possibly absent from the songs list too) — report it
                    // as missing rather than silently dropping the link.
                    val parsed = parseBackupSongKey(key)
                    missingByKey.getOrPut(key) {
                        BackupSong(
                            parsed?.second ?: key.drop(1),
                            title = "", uploader = "",
                            isFavourite = false,
                            category = parsed?.first,
                        )
                    }
                } else if (
                    libraryId !in libraryRepository.getLibraryIdsForSong(song.id)
                ) {
                    // INSERT OR IGNORE underneath, but only count new links
                    // so re-importing the same backup reports zero changes.
                    libraryRepository.addSongToLibrary(
                        libraryId, song.id, nextSortOrder,
                    )
                    journalLinks += libraryId to song.id
                    songsLinked++
                }
                nextSortOrder++
            }
        }

        checkpointJournal()

        settingsPhaseStarted = backup.settings != null
        settingsRestored =
            backup.settings?.let { applySettings(it) } ?: 0
        // Podcast subscriptions (v3.72), add-only through their
        // owner. Added subscriptions are never in the undo
        // journal: undoing a restore must never unsubscribe
        // the user from a show (zero deletion); an added
        // subscription is removed only by the user's own
        // Unsubscribe tap. The toggle restrictions the merge
        // applies to shows already here ARE journalled
        // (v4.43), so a restrict-only restore still offers
        // a real undo that puts the toggles back guarded.
        podcastSubscriptionsRestored =
            backup.podcastSubscriptions?.let { carried ->
                val restorer = podcastSubscriptionsRestorer
                    ?: return@let 0
                // Count + journal restrictions against the
                // snapshot just before the merge (v4.42),
                // with the preview's own policy. No provider
                // wired means no honest count or journal,
                // never a guess.
                val existing =
                    podcastSubscriptionsProvider?.invoke()
                podcastSubscriptionsRestricted =
                    existing?.let {
                        podcastSubscriptionsToRestrict(
                            it, carried,
                        )
                    } ?: 0
                journalPodcastToggles = existing?.let {
                    podcastToggleUndoEntries(it, carried)
                } ?: emptyList()
                podcastPhaseStarted = true
                restorer.invoke(carried)
            } ?: 0
        if (backup.settings?.carAutoPlaylistName != null) {
            resolveCarAutoPlaylistId()
        }

        // Final journal (v3.08/v4.41): every completed
        // import replaces the journal, and the marker
        // clears only after it really lands.
        persistJournal(clearMarker = true, replaceEmpty = true)
        } catch (e: Throwable) {
            // Partial failure (v4.41): whatever phases
            // landed are journalled for guarded undo,
            // the marker survives until that journal
            // lands, and the original failure rethrows
            // untouched — never swallowed, never turned
            // into a fake success, and nothing is rolled
            // back or deleted here. NonCancellable so a
            // cancelled import still records what it did.
            try {
                withContext(NonCancellable) {
                    persistJournal(
                        clearMarker = true,
                        replaceEmpty = false,
                    )
                }
            } catch (journalError: Throwable) {
                if (journalError !== e) {
                    e.addSuppressed(journalError)
                }
            }
            throw e
        }

        return ImportResult(
            favouritesRestored = favouritesRestored,
            librariesCreated = librariesCreated,
            songsLinkedToLibraries = songsLinked,
            missingSongs = missingByKey.values.toList(),
            categoriesRestored = categoriesRestored,
            categoryMoveFailures = categoryMoveFailures,
            categoryConflictsKept = categoryConflictsKept,
            lyricsRestored = lyricsRestored,
            lyricsKeptExisting = lyricsKeptExisting,
            lyricsForMissingSongs = lyricsForMissingSongs,
            settingsRestored = settingsRestored,
            podcastSubscriptionsRestored =
                podcastSubscriptionsRestored,
            podcastSubscriptionsRestricted =
                podcastSubscriptionsRestricted,
            metadataRestored = metadataRestored,
            bookmarksRestored = bookmarksRestored,
            bookmarksForMissingSongs = bookmarksForMissingSongs,
            undoJournal = journalOutcome.journal,
            undoJournalPersisted =
                journalOutcome.persisted,
        )
    }

    /**
     * The persisted undo journal of the last restore, if any.
     * Decode-valid only (v3.85): a corrupt journal file/pref
     * yields null, so Undo is never offered for a journal we
     * cannot read. First read migrates the legacy pref.
     */
    fun pendingUndoJournal(): RestoreUndoJournal? =
        journalStore?.readJournal()
            ?: settings?.let {
                RestoreUndoJournalCodec.decode(it.restoreUndoJournalRaw)
            }

    /**
     * Journal + interrupted-restore marker in one read, for
     * the Backup section banner/undo button (v3.85).
     */
    fun restoreJournalState(): RestoreJournalStore.State? =
        journalStore?.state()

    /**
     * User acknowledged the interrupted-restore banner: only
     * the marker goes. Nothing is rolled back or deleted.
     */
    /**
     * Snapshot recovery counts (v3.86): classify the
     * write-ahead planned entries against the library as
     * it is now. Classification only — no rollback, no
     * category change, no delete.
     */
    suspend fun restoreSnapshotRecovery():
        JournalSnapshotRecovery? {
        val snapshot = journalStore?.restoreSnapshot()
            ?: return null
        if (snapshot.state !=
            JournalSnapshotState.IN_PROGRESS
        ) {
            return null
        }
        val songs = songRepository.getAllSongsOnce()
        return JournalSnapshotPolicy.classify(
            snapshot,
            songs,
            // Missing-file probe (v3.89): a row whose file
            // vanished counts changed, not already-target.
            JournalSnapshotPolicy.probesFor(snapshot, songs),
        )
    }

    fun clearInterruptedRestore() {
        journalStore?.clearInProgress()
        // Acknowledgement metadata only (v3.86): snapshot
        // stays for the 7-day cleanup, nothing rolls back.
        journalStore?.acknowledgeRestoreSnapshot()
    }

    // Interrupted export marker (v3.89): kind + start time
    // only; URI/password/content never enter the marker.
    fun markExportInProgress(
        encrypted: Boolean,
        startedAtMs: Long = System.currentTimeMillis(),
    ): Boolean = journalStore?.markExportInProgress(
        if (encrypted) {
            RestoreJournalStore.ExportKind.ENCRYPTED
        } else {
            RestoreJournalStore.ExportKind.PLAIN
        },
        startedAtMs,
    ) ?: false

    fun exportInProgress():
        RestoreJournalStore.ExportInProgress? =
        journalStore?.exportInProgress()

    fun clearExportInProgress(operationId: Long? = null) {
        journalStore?.clearExportInProgress(operationId)
    }

    /**
     * Put back the last restore (v3.08), guarded field by field:
     * anything the user changed after the restore is left alone
     * and counted in [UndoResult.keptNewerChanges]. Never deletes
     * audio; a created playlist is deleted only while it holds
     * nothing beyond what the restore added. Clears the journal.
     */
    suspend fun undoRestore(
        journal: RestoreUndoJournal,
    ): UndoResult = operationMutex.withLock {
        undoRestoreLocked(journal)
    }

    private suspend fun undoRestoreLocked(
        journal: RestoreUndoJournal,
    ): UndoResult {
        var songsRestored = 0
        var lyricsRestored = 0
        var bookmarksRemoved = 0
        var librariesRemoved = 0
        var linksRemoved = 0
        var settingsRestored = 0
        var kept = 0
        var artworkRestored = 0

        journal.songs.forEach { entry ->
            val current = songRepository.getSongById(entry.before.songId)
            if (current == null) {
                kept++
                return@forEach
            }
            val now = SongRestoreState.of(current)
            val before = entry.before
            val after = entry.after
            var restored = false
            fun guard(changed: Boolean, stillApplied: Boolean): Boolean {
                if (changed && !stillApplied) kept++
                return changed && stillApplied
            }
            if (guard(
                    before.isFavourite != after.isFavourite ||
                        before.favoritedAt != after.favoritedAt,
                    now.isFavourite == after.isFavourite &&
                        now.favoritedAt == after.favoritedAt,
                )
            ) {
                songRepository.setFavouriteExact(
                    before.songId, before.isFavourite, before.favoritedAt,
                )
                restored = true
            }
            if (guard(
                    before.category != after.category,
                    now.category == after.category,
                )
            ) {
                // Put-back through the same move hook as the
                // restore lift (v3.85), so file and label travel
                // together. A failed move is counted as kept,
                // never as restored.
                if (moveCategory(
                        before.songId, after.category, before.category,
                    )
                ) {
                    restored = true
                } else {
                    kept++
                }
            }
            if (guard(
                    before.durationSec != after.durationSec,
                    now.durationSec == after.durationSec,
                )
            ) {
                songRepository.setDurationSec(
                    before.songId, before.durationSec,
                )
                restored = true
            }
            if (guard(
                    before.qualityLabel != after.qualityLabel,
                    now.qualityLabel == after.qualityLabel,
                )
            ) {
                songRepository.setQualityLabel(
                    before.songId, before.qualityLabel,
                )
                restored = true
            }
            if (guard(
                    before.title != after.title ||
                        before.uploader != after.uploader ||
                        before.album != after.album ||
                        before.releaseYear != after.releaseYear ||
                        before.genre != after.genre,
                    now.title == after.title &&
                        now.uploader == after.uploader &&
                        now.album == after.album &&
                        now.releaseYear == after.releaseYear &&
                        now.genre == after.genre,
                )
            ) {
                songRepository.setMetadata(
                    before.songId,
                    TrackMetadata(
                        title = before.title,
                        artist = before.uploader,
                        album = before.album,
                        year = before.releaseYear,
                        genre = before.genre,
                    ),
                )
                restored = true
            }
            if (guard(
                    before.customArtworkPath != after.customArtworkPath,
                    now.customArtworkPath == after.customArtworkPath,
                )
            ) {
                // Unlink only: the managed copy file stays.
                songRepository.setCustomArtworkPath(
                    before.songId, before.customArtworkPath,
                )
                artworkRestored++
                restored = true
            }
            if (guard(
                    before.playCount != after.playCount ||
                        before.lastPlayedAt != after.lastPlayedAt,
                    now.playCount == after.playCount &&
                        now.lastPlayedAt == after.lastPlayedAt,
                )
            ) {
                songRepository.setPlayStats(
                    before.songId, before.playCount, before.lastPlayedAt,
                )
                restored = true
            }
            if (guard(
                    before.skipStartMs != after.skipStartMs ||
                        before.skipEndMs != after.skipEndMs ||
                        before.skipUpdatedAt != after.skipUpdatedAt,
                    now.skipStartMs == after.skipStartMs &&
                        now.skipEndMs == after.skipEndMs &&
                        now.skipUpdatedAt == after.skipUpdatedAt,
                )
            ) {
                songRepository.setSkipRange(
                    before.songId, before.skipStartMs,
                    before.skipEndMs, before.skipUpdatedAt,
                )
                restored = true
            }
            if (guard(
                    before.boostSpeakerDb != after.boostSpeakerDb ||
                        before.boostHeadphoneDb != after.boostHeadphoneDb ||
                        before.boostCarDb != after.boostCarDb,
                    now.boostSpeakerDb == after.boostSpeakerDb &&
                        now.boostHeadphoneDb == after.boostHeadphoneDb &&
                        now.boostCarDb == after.boostCarDb,
                )
            ) {
                songRepository.setBoost(
                    before.songId, before.boostSpeakerDb,
                    before.boostHeadphoneDb, before.boostCarDb,
                )
                restored = true
            }
            // v4.36: AI tag, date-added and the DJ unit
            // put back under the same guard — only while
            // the row still holds what the restore applied.
            // A tag/date/measurement the user changed since
            // (re-measured DJ, another restore's earlier
            // date) stays theirs and counts kept. There is
            // no column setter for these three, so the
            // put-back copies only these fields onto a
            // freshly re-read row and re-checks the guards
            // against it; nothing else on the row moves.
            val aiPutBack = aiTagPutBack(before, after, now)
            val datePutBack = dateAddedPutBack(before, after, now)
            val djPutBack = djPutBack(before, after, now)
            if (aiPutBack.kept) kept++
            if (datePutBack.kept) kept++
            if (djPutBack.kept) kept++
            if (aiPutBack.apply || datePutBack.apply ||
                djPutBack.apply
            ) {
                val fresh = songRepository
                    .getSongById(before.songId)
                if (fresh == null) {
                    kept++
                } else {
                    val freshNow = SongRestoreState.of(fresh)
                    var updated = fresh
                    if (aiTagPutBack(
                            before, after, freshNow,
                        ).apply
                    ) {
                        updated = updated.copy(
                            isAiDownload = before.isAiDownload,
                        )
                    }
                    if (dateAddedPutBack(
                            before, after, freshNow,
                        ).apply
                    ) {
                        updated = updated.copy(
                            dateAdded = before.dateAdded,
                        )
                    }
                    if (djPutBack(before, after, freshNow).apply) {
                        updated = updated.copy(
                            djBpm = before.djBpm,
                            djEnergy = before.djEnergy,
                            djConfidence = before.djConfidence,
                            djAnalyzedAt = before.djAnalyzedAt,
                            djFileSize = before.djFileSize,
                            djFileModifiedAt =
                                before.djFileModifiedAt,
                        )
                    }
                    if (updated != fresh) {
                        songRepository.updateSong(updated)
                        restored = true
                    }
                }
            }
            if (restored) songsRestored++
        }

        val lyricsRepo = lyricsRepository
        journal.lyrics.forEach { entry ->
            if (lyricsRepo == null) {
                kept++
                return@forEach
            }
            val current = lyricsRepo.cached(entry.songId)
            if (current == entry.after) {
                val before = entry.before
                if (before == null) {
                    lyricsRepo.delete(entry.songId)
                } else {
                    lyricsRepo.save(
                        before,
                        clearAlternate = before.alternateLyrics == null,
                    )
                }
                lyricsRestored++
            } else if (current != entry.before) {
                kept++
            }
        }

        val bookmarkRepo = bookmarkRepository
        journal.bookmarksAdded.forEach { added ->
            if (bookmarkRepo == null) {
                kept++
                return@forEach
            }
            val current = bookmarkRepo.forSong(added.songId)
                .firstOrNull { it.id == added.id }
            when {
                current == null -> Unit // already gone
                current == added -> {
                    bookmarkRepo.delete(current)
                    bookmarksRemoved++
                }
                else -> kept++ // edited since the restore
            }
        }

        journal.linksAdded.forEach { (libraryId, songId) ->
            if (libraryId in libraryRepository
                    .getLibraryIdsForSong(songId)
            ) {
                libraryRepository.removeSongFromLibrary(libraryId, songId)
                linksRemoved++
            }
        }

        journal.libraryArtwork.forEach { (libraryId, before, after) ->
            val library = libraryRepository.getLibraryById(libraryId)
            if (library != null && before != after) {
                when {
                    library.customArtworkPath == after -> {
                        // Unlink only, and counted (v4.36):
                        // this put-back used to happen
                        // silently, in no summary at all.
                        libraryRepository.setCustomArtworkPath(
                            libraryId, before,
                        )
                        artworkRestored++
                    }
                    library.customArtworkPath == before -> Unit
                    // The user chose another cover since the
                    // restore: theirs stays, counted kept.
                    else -> kept++
                }
            }
        }

        journal.librariesCreated.forEach { (libraryId, name) ->
            val library = libraryRepository.getLibraryById(libraryId)
                ?: return@forEach
            val songsNow =
                libraryRepository.getLibrarySongsOnce(libraryId)
            val artworkEntry = journal.libraryArtwork
                .firstOrNull { it.first == libraryId }
            // The artwork put-back above already restored
            // the before cover (v4.42): accept before or
            // after for a journal-created playlist, so a
            // relinked cover no longer keeps it forever.
            // A cover the user chose since still keeps it.
            if (undoCreatedLibraryDeletable(
                    nameMatches = library.name == name,
                    songsEmpty = songsNow.isEmpty(),
                    currentArtworkPath =
                        library.customArtworkPath,
                    artworkBefore = artworkEntry?.second,
                    artworkAfter = artworkEntry?.third,
                )
            ) {
                // The restore created it and nothing of the user's
                // has been added since: removing it is the undo.
                // Songs/files themselves are never touched.
                libraryRepository.deleteLibrary(library)
                librariesRemoved++
            } else {
                kept++
            }
        }

        // Podcast toggle put-back (v4.43): guarded per
        // toggle against the owner's current snapshot.
        // A show the user unsubscribed since stays gone
        // (counted kept, never re-subscribed); a toggle
        // the user changed since stays theirs. Added
        // subscriptions are not in the journal, so undo
        // can never unsubscribe anyone.
        var podcastTogglesRestored = 0
        if (journal.podcastToggles.isNotEmpty()) {
            val currentByUrl =
                podcastSubscriptionsProvider?.invoke()
                    ?.associateBy { it.url }
            val toggleRestorer = podcastToggleRestorer
            journal.podcastToggles.forEach { entry ->
                val current = currentByUrl?.get(entry.url)
                if (current == null ||
                    toggleRestorer == null
                ) {
                    kept++
                    return@forEach
                }
                val putBack = podcastTogglePutBack(
                    entry,
                    current.autoDownload,
                    current.autoWifiOnly,
                    current.autoChargingOnly,
                    com.offerpk.musicdownloader.download
                        .PodcastSubscriptionPlanner
                        .normalizedAutoMaxQueue(
                            current.autoMaxQueue,
                        ),
                )
                kept += putBack.kept
                if (!putBack.applies) return@forEach
                val applied = runCatching {
                    toggleRestorer.invoke(
                        entry.url,
                        putBack.autoDownload
                            ?: current.autoDownload,
                        putBack.autoWifiOnly
                            ?: current.autoWifiOnly,
                        putBack.autoChargingOnly
                            ?: current.autoChargingOnly,
                        putBack.autoMaxQueue
                            ?: current.autoMaxQueue,
                    )
                }.getOrDefault(false)
                if (applied) {
                    podcastTogglesRestored++
                } else {
                    kept++
                }
            }
        }

        val settingsBefore = journal.settingsBefore
        val settingsApplied = journal.settingsApplied
        if (settingsBefore != null && settingsApplied != null &&
            settings != null
        ) {
            val current = snapshotSettings(settings)
            val currentByName = backupSettingsFields(current).toMap()
            val beforeByName =
                backupSettingsFields(settingsBefore).toMap()
            backupSettingsFields(settingsApplied)
                .forEach { (name, applied) ->
                    if (applied == null) return@forEach
                    val before = beforeByName[name]
                    if (before == applied) return@forEach
                    if (currentByName[name] == applied) {
                        if (writeSetting(name, before)) {
                            settingsRestored++
                        } else {
                            kept++
                        }
                    } else if (currentByName[name] != before) {
                        kept++
                    }
                }
        }

        if (settingsApplied?.carAutoPlaylistName != null) {
            resolveCarAutoPlaylistId()
        }
        val store = journalStore
        if (store != null) {
            store.clearJournal()
        } else {
            settings?.restoreUndoJournalRaw = ""
        }
        return UndoResult(
            songsRestored = songsRestored,
            lyricsRestored = lyricsRestored,
            bookmarksRemoved = bookmarksRemoved,
            librariesRemoved = librariesRemoved,
            linksRemoved = linksRemoved,
            settingsRestored = settingsRestored,
            keptNewerChanges = kept,
            artworkRestored = artworkRestored,
            podcastTogglesRestored =
                podcastTogglesRestored,
        )
    }

    /** Playlist IDs are device-local; restore/undo resolves by name. */
    private suspend fun resolveCarAutoPlaylistId() {
        val store = settings ?: return
        val name = store.carAutoPlaylistName.trim()
        store.carAutoPlaylistId = if (name.isEmpty()) {
            -1L
        } else {
            libraryRepository.getLibrariesOnce()
                .firstOrNull { it.name.trim().equals(name, ignoreCase = true) }
                ?.id ?: -1L
        }
    }

    /**
     * Applies backup preferences, counting only values that actually
     * change so the summary can say exactly what the restore did and a
     * re-import reports zero. Absent (null) fields are left alone.
     */
    private fun applySettings(backup: BackupSettings): Int {
        val store = settings ?: return 0
        val currentByName =
            backupSettingsFields(snapshotSettings(store)).toMap()
        var changed = 0
        backupSettingsFields(backup).forEach { (name, raw) ->
            // v3.80: privacy/network switches merge most-
            // restrictive; radio favourites union (see
            // BackupPrivacyMerge). Undo writes exact values
            // through writeSetting directly, unaffected.
            val value = BackupPrivacyMerge.effective(
                name, currentByName[name], raw,
            )
            if (value != null && value != currentByName[name]) {
                // Count only what really landed (v4.36):
                // a refused write (invalid name, unwired
                // podcast-speed owner) is not a restore.
                if (writeSetting(name, value)) changed++
            }
        }
        return changed
    }

    /**
     * Write one settings field by its [backupSettingsFields] name.
     * Used by restore (non-null values only) and by undo (which may
     * write a null back for the nullable fields). Grouped settings
     * (EQ presets, transition, loudness, scheduler) merge with the
     * phone's current group, so writing one field never resets
     * its siblings. Unknown names are ignored.
     */
    /**
     * Returns false only when nothing was written (an
     * invalid/absent language or sort name), so undo never
     * counts a put-back that did not happen.
     */
    private fun writeSetting(name: String, value: Any?): Boolean {
        val store = settings ?: return false
        fun bool(): Boolean = value as Boolean
        fun int(): Int = (value as Number).toInt()
        fun long(): Long = (value as Number).toLong()
        fun float(): Float = (value as Number).toFloat()
        fun string(): String = value as String
        fun eqRoutes(): MutableMap<
            com.offerpk.musicdownloader.playback.EqOutputRoute, String?,
            > = com.offerpk.musicdownloader.playback.EqOutputRoute.entries
            .associateWith { store.eqRoutePreset(it) }
            .toMutableMap()
        fun eqCategories(): MutableMap<ContentCategory, String?> =
            ContentCategory.entries
                .associateWith { store.eqCategoryPreset(it) }
                .toMutableMap()
        when (name) {
            "bluetoothAutoplay" -> store.bluetoothAutoplay = bool()
            "carModeOpenOnBluetooth" ->
                store.carModeOpenOnBluetooth = bool()
            "autoResume" -> store.autoResume = bool()
            "hindiUrduOnly" -> store.hindiUrduOnly = bool()
            "autoStartShareDownloads" ->
                store.autoStartShareDownloads = bool()
            // downloadQuality's setter also keeps audioFormat in step.
            "downloadQuality" -> store.downloadQuality = string()
            // Per-section quality (v4.58): each writes
            // only its own key; null (undo of a section
            // that was never set) removes the key, back
            // to the global seed. Sections never mix.
            "songsDownloadQuality" ->
                store.setQualityForCategory(
                    ContentCategory.SONGS, value as String?,
                )
            "naatDownloadQuality" ->
                store.setQualityForCategory(
                    ContentCategory.NAAT, value as String?,
                )
            "qawwaliDownloadQuality" ->
                store.setQualityForCategory(
                    ContentCategory.QAWWALI, value as String?,
                )
            "wifiOnlyDownloads" -> store.wifiOnlyDownloads = bool()
            "maxConcurrentDownloads" ->
                store.maxConcurrentDownloads = int()
            "autoRetryDownloads" -> store.autoRetryDownloads = bool()
            "downloadGlobalSpeedLimitKbPerSec" ->
                store.downloadGlobalSpeedLimitKbPerSec = int()
            "downloadPerDownloadSpeedLimitKbPerSec" ->
                store.downloadPerDownloadSpeedLimitKbPerSec = int()
            "mobileDailyBudgetMb" -> store.mobileDailyBudgetMb = int()
            "mobileMonthlyBudgetMb" ->
                store.mobileMonthlyBudgetMb = int()
            "budgetAction" -> store.budgetAction = string()
            "wifiUnlimitedDataSaver" ->
                store.wifiUnlimitedDataSaver = bool()
            "eqEnabled" -> store.eqEnabled = bool()
            "eqPreset" -> store.eqPreset = string()
            "eqCustomBands" -> store.eqCustomBands = string()
            "bassBoost" -> store.bassBoost = int()
            "surround8dEnabled" -> store.surround8dEnabled = bool()
            "aiDailySongsEnabled" ->
                store.aiDailySongsEnabled = bool()
            "aiDailyWifiOnly" -> store.aiDailyWifiOnly = bool()
            "aiPodcastAutoNetworkEnabled" ->
                store.aiPodcastAutoNetworkEnabled = bool()
            "aiIndexAutoNetworkEnabled" ->
                store.aiIndexAutoNetworkEnabled = bool()
            "aiAutoNetworkWifiOnly" ->
                store.aiAutoNetworkWifiOnly = bool()
            // Old backups carry only musicSpeed: that is the Songs
            // speed, and must not be spread into Naat/Qawwali.
            "musicSpeed" -> store.setSpeedForCategory(
                ContentCategory.SONGS, float(),
            )
            "naatSpeed" -> store.setSpeedForCategory(
                ContentCategory.NAAT, float(),
            )
            "qawwaliSpeed" -> store.setSpeedForCategory(
                ContentCategory.QAWWALI, float(),
            )
            "lyricsGlobalOffsetMs" ->
                store.lyricsGlobalOffsetMs = long()
            "discoverWifiOnlyRefresh" ->
                store.discoverWifiOnlyRefresh = bool()
            "lyricsAlternateLanguageTag" ->
                store.lyricsAlternateLanguageTag = value as String?
            "lyricsAlternateVisible" ->
                store.lyricsAlternateVisible = bool()
            "eqAutoOutput" -> store.saveEqOutputPresets(
                bool(), eqRoutes(), eqCategories(),
            )
            "eqSpeakerPreset" -> store.saveEqOutputPresets(
                store.eqAutoOutput,
                eqRoutes().apply {
                    put(
                        com.offerpk.musicdownloader.playback
                            .EqOutputRoute.SPEAKER,
                        value as String?,
                    )
                },
                eqCategories(),
            )
            "eqWiredPreset" -> store.saveEqOutputPresets(
                store.eqAutoOutput,
                eqRoutes().apply {
                    put(
                        com.offerpk.musicdownloader.playback
                            .EqOutputRoute.WIRED,
                        value as String?,
                    )
                },
                eqCategories(),
            )
            "eqBluetoothPreset" -> store.saveEqOutputPresets(
                store.eqAutoOutput,
                eqRoutes().apply {
                    put(
                        com.offerpk.musicdownloader.playback
                            .EqOutputRoute.BLUETOOTH_CAR,
                        value as String?,
                    )
                },
                eqCategories(),
            )
            "eqSongsPreset" -> store.saveEqOutputPresets(
                store.eqAutoOutput, eqRoutes(),
                eqCategories().apply {
                    put(ContentCategory.SONGS, value as String?)
                },
            )
            "eqNaatPreset" -> store.saveEqOutputPresets(
                store.eqAutoOutput, eqRoutes(),
                eqCategories().apply {
                    put(ContentCategory.NAAT, value as String?)
                },
            )
            "eqQawwaliPreset" -> store.saveEqOutputPresets(
                store.eqAutoOutput, eqRoutes(),
                eqCategories().apply {
                    put(ContentCategory.QAWWALI, value as String?)
                },
            )
            "transitionMode" -> store.saveTransitionSettings(
                com.offerpk.musicdownloader.playback.TransitionMode
                    .fromName(string()),
                store.crossfadeSeconds,
                store.crossfadeAllowNaatQawwali,
            )
            "focusDuckMode" -> store.saveFocusDuckMode(
                com.offerpk.musicdownloader.playback.FocusDuckMode
                    .fromName(string()),
            )
            "crossfadeSeconds" -> store.saveTransitionSettings(
                store.transitionMode, int(),
                store.crossfadeAllowNaatQawwali,
            )
            "crossfadeAllowNaatQawwali" ->
                store.saveTransitionSettings(
                    store.transitionMode, store.crossfadeSeconds,
                    bool(),
                )
            "loudnessEnabled" -> store.saveLoudnessSettings(
                bool(),
                ContentCategory.entries.associateWith {
                    store.loudnessEnabledForCategory(it)
                },
            )
            "loudnessSongs" -> store.saveLoudnessSettings(
                store.loudnessNormalizationEnabled,
                ContentCategory.entries.associateWith {
                    if (it == ContentCategory.SONGS) {
                        bool()
                    } else {
                        store.loudnessEnabledForCategory(it)
                    }
                },
            )
            "loudnessNaat" -> store.saveLoudnessSettings(
                store.loudnessNormalizationEnabled,
                ContentCategory.entries.associateWith {
                    if (it == ContentCategory.NAAT) {
                        bool()
                    } else {
                        store.loudnessEnabledForCategory(it)
                    }
                },
            )
            "loudnessQawwali" -> store.saveLoudnessSettings(
                store.loudnessNormalizationEnabled,
                ContentCategory.entries.associateWith {
                    if (it == ContentCategory.QAWWALI) {
                        bool()
                    } else {
                        store.loudnessEnabledForCategory(it)
                    }
                },
            )
            "shuffleEnabled" -> store.shuffleEnabled = bool()
            "smartShuffleEnabled" -> store.smartShuffleEnabled = bool()
            "smartShuffleFixedSeedEnabled" ->
                store.smartShuffleFixedSeedEnabled = bool()
            "smartShuffleSeed" -> store.smartShuffleSeed = long()
            "playbackRepeatMode" -> store.playbackRepeatMode = int()
            "scheduleEnabled" -> store.saveDownloadScheduleConfig(
                store.downloadScheduleConfig().copy(enabled = bool()),
            )
            "scheduleWindowStartMinute" ->
                store.saveDownloadScheduleConfig(
                    store.downloadScheduleConfig()
                        .copy(windowStartMinute = int()),
                )
            "scheduleWindowEndMinute" ->
                store.saveDownloadScheduleConfig(
                    store.downloadScheduleConfig()
                        .copy(windowEndMinute = int()),
                )
            "scheduleQuietEnabled" ->
                store.saveDownloadScheduleConfig(
                    store.downloadScheduleConfig()
                        .copy(quietEnabled = bool()),
                )
            "scheduleQuietStartMinute" ->
                store.saveDownloadScheduleConfig(
                    store.downloadScheduleConfig()
                        .copy(quietStartMinute = int()),
                )
            "scheduleQuietEndMinute" ->
                store.saveDownloadScheduleConfig(
                    store.downloadScheduleConfig()
                        .copy(quietEndMinute = int()),
                )
            "scheduleRequireWifi" ->
                store.saveDownloadScheduleConfig(
                    store.downloadScheduleConfig()
                        .copy(requireWifi = bool()),
                )
            "scheduleRequireCharging" ->
                store.saveDownloadScheduleConfig(
                    store.downloadScheduleConfig()
                        .copy(requireCharging = bool()),
                )
            "scheduleScope" -> store.saveDownloadScheduleConfig(
                store.downloadScheduleConfig().copy(
                    scope = com.offerpk.musicdownloader.download
                        .DownloadScheduler.parseScope(string()),
                ),
            )
            "themeStudio" -> store.themeStudioRaw = string()
            "radioFavourites" -> store.radioFavouritesRaw = string()
            "ambientVolumes" -> store.ambientVolumesRaw = string()
            // Undo may write null back: that means nothing hidden.
            "default100HiddenIds" -> store.default100HiddenIdsRaw =
                (value as? String).orEmpty()
            "boostSpeakerDb" -> store.boostSpeakerDb = float().coerceIn(0f, 6f)
            "boostHeadphoneDb" -> store.boostHeadphoneDb = float().coerceIn(0f, 10f)
            "boostCarDb" -> store.boostCarDb = float().coerceIn(0f, 10f)
            "carAutoSource" -> store.carAutoSource = string()
            "carAutoPlaylistName" -> store.carAutoPlaylistName = string()
            "carAutoIdleOnly" -> store.carAutoIdleOnly = bool()
            "carAutoWindowEnabled" -> store.carAutoWindowEnabled = bool()
            "carAutoWindowStartMinute" -> store.carAutoWindowStartMinute = int().coerceIn(0, 1439)
            "carAutoWindowEndMinute" -> store.carAutoWindowEndMinute = int().coerceIn(0, 1439)
            "autoDjMode" -> store.autoDjMode =
                com.offerpk.musicdownloader.playback.AutoDjMode
                    .fromName(string())
            "autoDjSource" -> store.autoDjSource =
                com.offerpk.musicdownloader.playback.AutoDjSource
                    .fromName(string())
            "autoDjCrossfadeSeconds" -> store.autoDjCrossfadeSeconds = int()
            "podcastLanguage" -> store.podcastLanguage =
                com.offerpk.musicdownloader.podcast.PodcastLanguage
                    .fromStored(string())
            "podcastUrduOriginalVolume" ->
                store.podcastUrduOriginalVolume =
                    com.offerpk.musicdownloader.podcast
                        .PodcastOriginalVolume.fromStored(string())
            "podcastBacklogPrefetchEnabled" ->
                store.podcastBacklogPrefetchEnabled = bool()
            "autoBackupFrequency" ->
                store.autoBackupFrequency = string()
            "autoBackupKeep" -> store.autoBackupKeep = int()
            "savedSearches" -> store.savedSearches = string()
            "smartPlaylists" -> store.smartPlaylists = string()
            "listeningGoals" -> store.listeningGoals = string()
            "listeningHistory" -> store.listeningHistory = string()
            // v4.33: only a known stored form may change the
            // language; null/invalid leaves the phone's
            // language exactly as it is.
            "appLanguage" -> {
                val parsed = (value as? String)?.let { stored ->
                    AppLanguage.entries
                        .firstOrNull { it.stored == stored }
                } ?: return false
                store.appLanguage = parsed
            }
            // Null is a real put-back here (undo to "never
            // chosen"); an unknown name writes nothing.
            "librarySortName" -> {
                if (value == null) {
                    store.librarySortName = null
                } else {
                    val sortName = value as? String
                    if (sortName == null ||
                        com.offerpk.musicdownloader.ui.LibrarySort
                            .entries.none { it.name == sortName }
                    ) {
                        return false
                    }
                    store.librarySortName = sortName
                }
            }
            // v4.36: only offered values write; anything
            // else leaves this phone's choice untouched
            // and reports not-written, so neither restore
            // nor undo counts a change that did not land.
            "lyricsFontSizeSp" -> {
                val size = (value as? Number)?.toInt()
                if (size == null ||
                    size !in intArrayOf(14, 16, 20, 24)
                ) {
                    return false
                }
                store.lyricsFontSizeSp = size
            }
            "lyricsTalkBackAnnounce" ->
                store.lyricsTalkBackAnnounce = bool()
            "sleepDimEnabled" -> store.sleepDimEnabled = bool()
            "podcastSpeed" -> {
                val restorer = podcastSpeedRestorer
                    ?: return false
                val speed = (value as? Number)?.toFloat()
                if (speed == null || speed !in
                    com.offerpk.musicdownloader.download
                        .SavedPodcast.SPEEDS
                ) {
                    return false
                }
                restorer(speed)
            }
            // v4.53 Core 4: strict enum names through
            // the Facebook owner; unknown name or an
            // unwired restorer writes nothing and
            // reports not-written, so restore/undo
            // never count a change that did not land.
            "facebookMode" -> {
                val restorer = facebookOptionsRestorer
                    ?: return false
                val mode = value as? String
                if (mode == null ||
                    com.offerpk.musicdownloader.download
                        .FacebookDownloadOptions.Mode
                        .entries.none { it.name == mode }
                ) {
                    return false
                }
                if (!restorer(mode, null)) return false
            }
            "facebookVideoQuality" -> {
                val restorer = facebookOptionsRestorer
                    ?: return false
                val quality = value as? String
                if (quality == null ||
                    com.offerpk.musicdownloader.download
                        .FacebookDownloadOptions
                        .VideoQuality.entries
                        .none { it.name == quality }
                ) {
                    return false
                }
                if (!restorer(null, quality)) {
                    return false
                }
            }
            // Flag only: deadline/total untouched, so
            // restore/undo can never arm a timer.
            "sleepTimerFinishTrack" ->
                store.saveSleepTimerFinishTrack(bool())
            else -> Unit
        }
        return true
    }

}
