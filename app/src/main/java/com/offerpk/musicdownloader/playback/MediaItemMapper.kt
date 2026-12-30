package com.offerpk.musicdownloader.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.offerpk.musicdownloader.data.LibraryImportPlanner
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.effectiveArtworkPath
import java.io.File

/**
 * A downloaded song as a Media3 item. The uri is a LOCAL file — playback
 * is fully offline, nothing is ever streamed.
 */
/**
 * [queueSource] tags browse-tree items with the node they came
 * from (a section node, a section-favourites node, or
 * "library:<id>" for a custom library) so PlaybackService can tell
 * an intentional playlist queue from a section queue when a car
 * controller sends items back. Null for in-app queues.
 */
/**
 * AI-tag subtitle truth (v4.50 Core 9), pure so it is
 * unit-tested: the subtitle parts in order — section
 * (when the caller labels it), the AI mark (only for
 * a proven AI download), then the artist. No section
 * and no AI mark means no subtitle, exactly as
 * before; a non-AI track never gains the mark, and
 * the mark never invents a section (unknown stays
 * whatever label the caller passed, never Songs).
 */
object AiMediaLabelPolicy {

    const val AI_MARK = "AI"

    fun isAiDownload(
        song: Song,
        aiTaggedKeys: Set<Pair<String, String>>,
    ): Boolean =
        // The one shared answer (AiTagPolicy): the
        // durable row column, or the exact
        // (videoId, category) entry key — a tag can
        // never cross Songs/Naat/Qawwali.
        com.offerpk.musicdownloader.ai.AiTagPolicy
            .isAiDownload(song, aiTaggedKeys)

    fun subtitleParts(
        sectionLabel: String?,
        isAiDownload: Boolean,
        artist: String,
    ): List<String> {
        val section = sectionLabel
            ?.takeIf { it.isNotBlank() }
        if (section == null && !isAiDownload) {
            return emptyList()
        }
        return listOfNotNull(
            section,
            AI_MARK.takeIf { isAiDownload },
            artist.takeIf { it.isNotBlank() },
        )
    }

    fun subtitle(
        sectionLabel: String?,
        isAiDownload: Boolean,
        artist: String,
    ): String? = subtitleParts(
        sectionLabel, isAiDownload, artist,
    ).takeIf { it.isNotEmpty() }
        ?.joinToString(" • ")
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
fun Song.toMediaItem(
    queueSource: String? = null,
    // v4.43 car search: the section label shown as the
    // item subtitle ("Naat • Artist") so grouped results
    // are labelled on the head unit, never a mixed list
    // the driver has to guess at. Null elsewhere: the
    // subtitle stays absent and artist/album are as before.
    sectionLabel: String? = null,
    // v4.50 Core 9: AI entry keys, the shared
    // AiTagPolicy answer beside the durable column,
    // so the AI mark reaches the subtitle, the
    // extras stamp, the widget and Android Auto —
    // not only the in-app lists. Empty keeps the
    // column as the only signal, as before.
    aiTaggedKeys: Set<Pair<String, String>> = emptySet(),
): MediaItem {
    val aiDownload = AiMediaLabelPolicy.isAiDownload(
        this, aiTaggedKeys,
    )
    // Custom cover first, original thumbnail fallback. This is
    // the artwork Android Auto, the media notification and the
    // home-screen Now Playing widget show (the widget reads it
    // from the session metadata; PlaybackService also refreshes
    // it live when the playing track's cover changes).
    val artwork = effectiveArtworkPath()?.let { path ->
        File(path).takeIf { it.isFile }?.let { Uri.fromFile(it) }
    }
    return MediaItem.Builder()
        .setMediaId(id.toString())
        // Imported-by-reference tracks (v2.76) store a SAF
        // content:// uri instead of a file path; both play offline.
        .setUri(
            if (LibraryImportPlanner.isReferencePath(filePath)) {
                Uri.parse(filePath)
            } else {
                Uri.fromFile(File(filePath))
            },
        )
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(BidiTitle.wrap(title))
                .setArtist(BidiTitle.wrap(uploader))
                .setSubtitle(
                    // "Naat • AI • Artist" (v4.50 Core 9):
                    // section, AI mark, artist — each
                    // only when proven; artist bidi-wrapped
                    // as before.
                    AiMediaLabelPolicy.subtitle(
                        sectionLabel = sectionLabel,
                        isAiDownload = aiDownload,
                        artist = if (uploader.isBlank()) {
                            ""
                        } else {
                            BidiTitle.wrap(uploader)
                        },
                    ),
                )
                // v4.12: real album, never artist repeated;
                // absent album stays absent.
                .setAlbumTitle(
                    album?.takeIf { it.isNotBlank() }
                        ?.let { BidiTitle.wrap(it) },
                )
                .setDurationMs(durationSec * 1000)
                .setArtworkUri(artwork)
                .setIsPlayable(true)
                .setExtras(Bundle().apply {
                    // Section label for the home-screen widget (and
                    // any other controller): the track's real
                    // category, stamped here so nobody has to guess
                    // or look it up. Queues stay one-section as
                    // before; this only labels the item.
                    putString(
                        EXTRA_CATEGORY,
                        MediaContentKind
                            .forLibraryCategory(category).name,
                    )
                    if (queueSource != null) {
                        putString(EXTRA_QUEUE_SOURCE, queueSource)
                    }
                    // AI stamp (v4.50 Core 9): present
                    // only on a proven AI download, so
                    // the widget pill/summary and any
                    // controller can mark it; absent
                    // reads as not AI, never a guess.
                    if (aiDownload) {
                        putBoolean(EXTRA_AI_DOWNLOAD, true)
                    }
                    // Favourite stamp (v4.51 Extra):
                    // present only when the row is a
                    // favourite, for the widget's
                    // set-only button face. The service
                    // also reads the live row, so a
                    // toggle while playing stays true.
                    if (isFavourite) {
                        putBoolean(EXTRA_FAVOURITE, true)
                    }
                })
                .build(),
        )
        .build()
}

/** MediaMetadata extras key carrying the browse node id. */
const val EXTRA_QUEUE_SOURCE = "queue_source"

/**
 * MediaMetadata extras key carrying the item's category label:
 * SONGS / NAAT / QAWWALI for library tracks, PODCAST / PREVIEW
 * for streams. Read by the home-screen widget for its section
 * label; it never changes which queue a track belongs to.
 */
const val EXTRA_CATEGORY = "category"

/**
 * MediaMetadata extras key carrying the AI-download
 * stamp (v4.50 Core 9): true only on a proven AI
 * download (durable column or exact entry key),
 * absent otherwise. Read by the home-screen widget
 * for its "section • AI" pill/summary; it never
 * changes which queue a track belongs to, and
 * streams (podcast/radio/preview) never carry it.
 */
const val EXTRA_AI_DOWNLOAD = "ai_download"

/**
 * MediaMetadata extras key carrying the favourite
 * stamp (v4.51 Extra): true only on a favourite
 * library row, absent otherwise. Read by the
 * home-screen widget's set-only favourite button;
 * streams never carry it.
 */
const val EXTRA_FAVOURITE = "favourite"

/**
 * A preview as a Media3 item. The uri is a REMOTE stream URL — this is
 * the one place in the app where audio is streamed instead of played
 * from a local file, and the UI labels it "Preview — uses internet".
 * The media id is prefixed so the resume logic (which expects a numeric
 * song id) ignores it.
 */
fun PreviewTrack.toPreviewMediaItem(): MediaItem {
    val artwork = thumbnailUrl?.let { Uri.parse(it) }
    return MediaItem.Builder()
        .setMediaId("${StreamRecoveryPolicy.PREVIEW_PREFIX}$videoId")
        .setUri(streamUrl)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(BidiTitle.wrap(title))
                .setArtist(BidiTitle.wrap(artist))
                .setArtworkUri(artwork)
                .setIsPlayable(true)
                .setExtras(Bundle().apply {
                    putString(EXTRA_CATEGORY, MediaContentKind.PREVIEW.name)
                })
                .build(),
        )
        .build()
}

/**
 * MediaMetadata extras key carrying the podcast-INTERNAL
 * category (v4.47 Core 8): MUSIC / PODCAST / ISP /
 * BUSINESS / NEWS / OTHERS, the field an episode was
 * sorted into. This is deliberately a SEPARATE key from
 * [EXTRA_CATEGORY]: the playback category stays PODCAST
 * whatever the field is, so a podcast sorted as ISP can
 * never be read as a library section, and Songs / Naat /
 * Qawwali isolation never depends on this label. Read by
 * the widget for its "Podcast • field" pill; absent or
 * unknown reads as plain Podcast, never as Songs.
 */
const val EXTRA_PODCAST_CATEGORY = "podcast_category"

/**
 * Strict guard for [EXTRA_PODCAST_CATEGORY] values
 * (v4.47 Core 8), pure so it is unit-testable: only the
 * six known podcast fields pass, trimmed and upper-cased.
 * Anything else — blank, a library section name like
 * SONGS, a corrupt or future value — reads null, so an
 * unknown podcast is labelled plain Podcast and can
 * never surface as Songs.
 */
object PodcastCategoryExtra {
    val KNOWN: Set<String> = setOf(
        "MUSIC", "PODCAST", "ISP", "BUSINESS", "NEWS",
        "OTHERS",
    )

    fun sanitize(raw: String?): String? =
        raw?.trim()?.uppercase()?.takeIf { it in KNOWN }
}

/**
 * A podcast as a Media3 item. Same shape as a preview (remote stream
 * URL, never a file), but the media id is prefixed "podcast:" so the
 * service can tell it apart — it puts a Stop button in the
 * notification for podcasts, and the resume logic ignores it like any
 * non-numeric id.
 *
 * [podcastCategory] is the episode's podcast-internal
 * field name (v4.47 Core 8), stamped under
 * [EXTRA_PODCAST_CATEGORY] only when [PodcastCategoryExtra]
 * accepts it. Null (a pasted link with no episode row)
 * stamps nothing: the widget then says plain Podcast.
 * PlayerController.playPodcast passes
 * the playing episode's category name here (slice B owns
 * that call site); until then the extra is simply absent
 * and every reader falls back truthfully.
 */
fun PreviewTrack.toPodcastMediaItem(
    podcastCategory: String? = null,
): MediaItem {
    val artwork = thumbnailUrl?.let { Uri.parse(it) }
    return MediaItem.Builder()
        .setMediaId("${StreamRecoveryPolicy.PODCAST_PREFIX}$videoId")
        .setUri(streamUrl)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(BidiTitle.wrap(title))
                .setArtist(BidiTitle.wrap(artist))
                .setArtworkUri(artwork)
                .setIsPlayable(true)
                .setExtras(Bundle().apply {
                    putString(EXTRA_CATEGORY, MediaContentKind.PODCAST.name)
                    PodcastCategoryExtra.sanitize(podcastCategory)
                        ?.let { field ->
                            putString(EXTRA_PODCAST_CATEGORY, field)
                        }
                })
                .build(),
        )
        .build()
}

/** Live radio station as a Media3 item (v3.58): remote stream,
 *  category RADIO so it never mixes with Songs/Naat/Qawwali. */
fun RadioStation.radioMediaId(): String =
    StreamRecoveryPolicy.RADIO_PREFIX +
        uuid.ifBlank { "url-" + streamUrl.hashCode() }

fun RadioStation.toRadioMediaItem(): MediaItem {
    return MediaItem.Builder()
        // Blank uuid must never collide (v3.82): FM93 city
        // variants with no uuid shared one mediaId, so a
        // switch looked like the same item and never moved.
        .setMediaId(radioMediaId())
        .setUri(streamUrl)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(BidiTitle.wrap(name))
                .setArtist(BidiTitle.wrap(country))
                .setArtworkUri(favicon?.let { Uri.parse(it) })
                .setIsPlayable(true)
                .setExtras(Bundle().apply {
                    putString(EXTRA_CATEGORY, MediaContentKind.RADIO.name)
                })
                .build(),
        )
        .build()
}
