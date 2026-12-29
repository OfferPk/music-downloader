package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.StorageAnalyzer
import com.offerpk.musicdownloader.data.StorageOverviewKind
import com.offerpk.musicdownloader.data.StorageTrackInput
import com.offerpk.musicdownloader.data.StorageTotal
import com.offerpk.musicdownloader.playback.CarControlSizes
import com.offerpk.musicdownloader.ui.PlaylistPolish
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.42 slice C asal gaps + enhancements:
 * (9) Car transport truth — hasNext / previousEnabled /
 * previousRestarts / buffering reach Car Mode, an
 * unavailable Next/Previous is disabled and named
 * truthfully, a restarting Previous is named a restart,
 * buffering keeps the Pause/Resume action name, targets
 * stay >=72dp; (10) an unknown stored category is never
 * presented or pooled as Songs — Car Auto-DJ pool +
 * current label, Add Songs picker, queue-history label,
 * Library Health labels, Storage assignment — unknown
 * wording, excluded from section pools/counts, stored
 * data untouched. Enh3 buffering Pause/Resume TalkBack
 * name + Mini Player one merged stop; Enh4 search submit
 * 56dp FilledIconButton + Trimmer scroll; Enh5 playlist
 * export text localized EN/UR + empty live-region host
 * collapses to 1dp. EN/UR parity exact, Urdu aap-form.
 */
class AsalGapsV442SliceCTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun res(rel: String): String {
        val candidates = listOf(
            File("src/main/res/$rel"),
            File("app/src/main/res/$rel"),
            File("../app/src/main/res/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing res $rel")
    }

    private fun song(
        id: Long,
        title: String = "Track $id",
        uploader: String = "Artist $id",
        durationSec: Long = 61,
        category: String = "SONGS",
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = uploader,
        durationSec = durationSec,
        filePath = "/music/private-$id.mp3",
        thumbnailPath = null,
        dateAdded = id * 1000,
        category = category,
    )

    // ---- 9: Car transport truth ----

    @Test fun carTransportTruthWiredAndTargetsBig() {
        val car = source("ui/CarModeScreen.kt")
        assertTrue(car.contains("hasNext: Boolean = true"))
        assertTrue(car.contains("previousEnabled: Boolean = true"))
        assertTrue(car.contains("previousRestarts: Boolean = false"))
        assertTrue(car.contains("isBuffering: Boolean = false"))
        assertTrue(car.contains("enabled = previousEnabled"))
        assertTrue(car.contains("enabled = hasNext"))
        assertTrue(car.contains("R.string.playback_no_previous"))
        assertTrue(car.contains(".playback_previous_restart"))
        assertTrue(car.contains("R.string.playback_no_next"))
        // Buffering: spinner + state, action name kept.
        assertTrue(car.contains("CircularProgressIndicator("))
        assertTrue(car.contains("contentDescription = playPauseLabel"))
        assertTrue(car.contains("stateDescription ="))
        assertTrue(car.contains("bufferingLabel"))
        // Caller passes the existing transport state.
        val main = source("MainActivity.kt")
        assertTrue(main.contains("hasNext = transportNow.hasNext"))
        assertTrue(
            main.contains(
                "previousEnabled = transportNow.previousEnabled",
            ),
        )
        assertTrue(
            main.contains(
                "previousRestarts = transportNow.previousRestarts",
            ),
        )
        assertTrue(main.contains(".isBuffering(playbackStateNow)"))
        // Targets stay >=72dp.
        assertTrue(CarControlSizes.TRANSPORT_BUTTON_DP >= 72)
        assertTrue(CarControlSizes.PLAY_BUTTON_DP >= 72)
        assertTrue(CarControlSizes.MIN_TOUCH_DP >= 72)
    }

    // ---- 10: unknown category never Songs ----

    @Test fun unknownCategoryPolicyPure() {
        for (unknown in listOf(null, "", " ", "PODCAST", "songs")) {
            assertEquals(
                R.string.song_info_category_unknown,
                ContentCategory.labelResOrUnknown(unknown),
            )
            for (section in ContentCategory.entries) {
                assertFalse(
                    ContentCategory.isInSection(unknown, section),
                )
            }
        }
        assertEquals(
            R.string.category_songs,
            ContentCategory.labelResOrUnknown("SONGS"),
        )
        assertEquals(
            R.string.category_naat,
            ContentCategory.labelResOrUnknown("NAAT"),
        )
        assertTrue(
            ContentCategory.isInSection(
                "QAWWALI", ContentCategory.QAWWALI,
            ),
        )
        assertFalse(
            ContentCategory.isInSection(
                "QAWWALI", ContentCategory.SONGS,
            ),
        )
    }

    @Test fun unknownCategoryUiPathsStrict() {
        val car = source("ui/CarModeScreen.kt")
        // v4.45: pool policy lives in CarMode.kt.
        assertTrue(car.contains("CarAutoDjPolicy"))
        assertTrue(
            source("playback/CarMode.kt")
                .contains("ContentCategory.isInSection("),
        )
        assertFalse(
            car.contains(".ContentCategory.fromName(it.category)"),
        )
        assertTrue(car.contains("song_info_category_unknown"))
        val detail = source("ui/LibraryDetailScreen.kt")
        assertTrue(detail.contains(".labelResOrUnknown("))
        assertFalse(detail.contains(".fromName(song.category)"))
        val now = source("ui/NowPlayingScreen.kt")
        assertTrue(now.contains(".labelResOrUnknown("))
        assertFalse(now.contains("ContentCategory.fromName("))
        val health = source("ui/LibraryHealthScreen.kt")
        assertFalse(health.contains("ContentCategory.fromName("))
        assertTrue(health.contains("labelResOrUnknown("))
        assertTrue(health.contains("unknownCategoryLabel"))
        val storage = source("ui/StorageAnalyzerScreen.kt")
        assertTrue(storage.contains("ContentCategory.parseStrict("))
        assertFalse(storage.contains("ContentCategory.fromName("))
    }

    @Test fun storageUnknownOutsideEverySection() {
        val report = StorageAnalyzer.analyze(
            listOf(
                StorageTrackInput(
                    1, "Song", ContentCategory.SONGS,
                    "/tmp/s.mp3", 100L, 1L,
                ),
                StorageTrackInput(
                    2, "Mystery", null,
                    "/tmp/m.mp3", 50L, 1L,
                ),
                StorageTrackInput(
                    3, "Naat", ContentCategory.NAAT,
                    "/tmp/n.mp3", 30L, 1L,
                ),
            ),
            nowMs = 2L,
        )
        // Unknown is in no section count/bytes.
        assertEquals(
            StorageTotal(1, 100L),
            report.categoryTotals[ContentCategory.SONGS],
        )
        assertEquals(
            StorageTotal(1, 30L),
            report.categoryTotals[ContentCategory.NAAT],
        )
        assertEquals(
            StorageTotal(0, 0L),
            report.categoryTotals[ContentCategory.QAWWALI],
        )
        assertEquals(
            StorageTotal(1, 50L),
            report.unknownCategoryTotal,
        )
        // Total truth kept: every track, every byte.
        assertEquals(3, report.totalTracks)
        assertEquals(180L, report.totalKnownBytes)
        val segments = StorageAnalyzer.overviewSegments(
            report, podcastBytes = 0L, cacheBytes = 0L,
        )
        val unknown = segments.first {
            it.kind == StorageOverviewKind.UNKNOWN
        }
        assertEquals(50L, unknown.bytes)
        assertEquals(
            1.0f,
            segments.sumOf { it.fraction.toDouble() }.toFloat(),
            0.001f,
        )
    }

    // ---- Enh3: buffering name + Mini merged stop ----

    @Test fun bufferingKeepsPauseResumeName() {
        for (rel in listOf(
            "ui/NowPlayingScreen.kt", "ui/Components.kt",
        )) {
            val src = source(rel)
            assertTrue(rel, src.contains("R.string.content_pause"))
            assertTrue(rel, src.contains("R.string.content_resume"))
            assertTrue(
                rel,
                src.contains("contentDescription = playPauseLabel"),
            )
            assertTrue(
                rel,
                src.contains("stateDescription = bufferingLabel"),
            )
        }
    }

    @Test fun miniMainAreaOneMergedStop() {
        val components = source("ui/Components.kt")
        assertTrue(components.contains("miniMergedLabel"))
        assertTrue(
            components.contains(
                ".semantics(mergeDescendants = true) {\n" +
                    "                        contentDescription = miniMergedLabel",
            ),
        )
        // Merged name carries artist/category/AI/sleep.
        assertTrue(components.contains("miniCategoryLabel"))
        assertTrue(components.contains("miniAiLabel"))
        assertTrue(components.contains("miniSleepLabel"))
        assertTrue(
            components.contains(
                "ContentCategory.labelResOrUnknown(song.category)",
            ),
        )
    }

    // ---- Enh4: search submit + trimmer scroll ----

    @Test fun searchSubmitIconButtonAndTrimmerScroll() {
        val search = source("ui/SearchScreen.kt")
        assertTrue(search.contains("FilledIconButton("))
        assertTrue(search.contains("Modifier.size(56.dp)"))
        assertTrue(
            search.contains("state !is SearchUiState.Loading"),
        )
        assertTrue(search.contains("R.string.search_button"))
        val trimmer = source("ui/TrimmerScreen.kt")
        assertTrue(
            trimmer.contains(".verticalScroll(rememberScrollState())"),
        )
        // RangeSlider stays LTR, title capped.
        assertTrue(trimmer.contains("MediaLtr {"))
        assertTrue(trimmer.contains("maxLines = 2"))
    }

    // ---- Enh5: export localized + live host collapse ----

    @Test fun exportTextEnglishAndUrduLabels() {
        val songs = listOf(
            song(1, title = "First", uploader = "Singer A",
                durationSec = 225),
            song(2, title = " ", uploader = " ",
                durationSec = 61),
        )
        val en = PlaylistPolish.exportText(
            " ",
            songs,
            PlaylistPolish.ExportLabels(
                defaultName = "Playlist",
                songsWord = "songs",
                unknownTitle = "Unknown title",
            ),
        )
        assertTrue(en.startsWith("Playlist\n2 songs • 4:46"))
        assertTrue(en.contains("1. First — Singer A (3:45)"))
        assertTrue(en.contains("2. Unknown title (1:01)"))
        assertFalse(en.contains("/music/"))
        assertFalse(en.contains("private-"))

        val ur = PlaylistPolish.exportText(
            " ",
            songs,
            PlaylistPolish.ExportLabels(
                defaultName = "پلے لسٹ",
                songsWord = "گانے",
                unknownTitle = "نامعلوم عنوان",
            ),
        )
        assertTrue(ur.startsWith("پلے لسٹ\n2 گانے • 4:46"))
        assertTrue(ur.contains("1. First — Singer A (3:45)"))
        assertTrue(ur.contains("2. نامعلوم عنوان (1:01)"))
        assertFalse(ur.contains("/music/"))

        // Order/count/duration preserved; empty list too.
        assertEquals(
            "پلے لسٹ\n0 گانے • 0:00",
            PlaylistPolish.exportText(
                " ",
                emptyList(),
                PlaylistPolish.ExportLabels(
                    "پلے لسٹ", "گانے", "نامعلوم عنوان",
                ),
            ),
        )
        // Caller passes the localized labels in.
        val detail = source("ui/LibraryDetailScreen.kt")
        assertTrue(detail.contains("R.string.playlist_export_songs_word"))
        assertTrue(detail.contains("exportLabels,"))
    }

    @Test fun emptyLiveStatusCollapsesKeepingNode() {
        val components = source("ui/Components.kt")
        val live = components.substringAfter("fun LiveStatusText(")
        assertTrue(live.contains("text.isEmpty()"))
        assertTrue(live.contains("Modifier.heightIn(max = 1.dp)"))
        assertTrue(live.contains("liveRegion ="))
    }

    // ---- EN/UR parity ----

    @Test fun enUrParityAndNewStrings() {
        fun keys(xml: String) =
            Regex("""<string name="([^"]+)"""")
                .findAll(xml).map { it.groupValues[1] }.toList()
        val en = res("values/strings.xml")
        val ur = res("values-ur/strings.xml")
        assertEquals(keys(en).size, keys(ur).size)
        assertEquals(keys(en).toSet(), keys(ur).toSet())
        assertTrue(
            en.contains(
                """<string name="content_resume">Resume</string>""",
            ),
        )
        assertTrue(
            ur.contains(
                """<string name="content_resume">وہیں سے چلائیں</string>""",
            ),
        )
        assertTrue(
            ur.contains(
                """<string name="playlist_export_songs_word">گانے</string>""",
            ),
        )
        assertTrue(
            ur.contains(
                """<string name="playlist_export_unknown_title">نامعلوم عنوان</string>""",
            ),
        )
    }
}
