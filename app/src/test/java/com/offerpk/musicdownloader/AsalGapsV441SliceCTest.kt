package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.playback.AmbientSleepFadePolicy
import com.offerpk.musicdownloader.playback.AudioFocusPolicy
import com.offerpk.musicdownloader.playback.CarControlSizes
import com.offerpk.musicdownloader.playback.CarLabels
import com.offerpk.musicdownloader.playback.CarLayoutPolicy
import com.offerpk.musicdownloader.playback.CarTrackAction
import com.offerpk.musicdownloader.playback.CarTrackActionPolicy
import com.offerpk.musicdownloader.playback.FocusDuckMode
import com.offerpk.musicdownloader.playback.SleepFade
import com.offerpk.musicdownloader.search.RecentSearches
import com.offerpk.musicdownloader.search.SearchQuery
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import com.offerpk.musicdownloader.ui.LibrarySearchSuggestions
import com.offerpk.musicdownloader.ui.LibrarySearchText
import com.offerpk.musicdownloader.ui.RowMergedLabel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.41 slice C asal gaps + enhancements:
 * (1) sleep fade x duck composition with unducked
 * base capture/restore, (2) Car current-track
 * Pause/Resume/Play truth + landscape/short-height
 * transport first at >=72dp, portrait 360 unchanged,
 * (3) search re-entry loading guard incl. keyboard +
 * one normalize/cap-120 for engine/label/error/
 * recent, (4) offline matches/suggestions over a
 * once-built normalized index + debounced query,
 * ranking/category golden, (5) SongRow/
 * SearchResultRow merged TalkBack main stop with
 * separate buttons and bidi labels; ambient sleep
 * fade one trigger with extend/cancel restore.
 * EN/UR parity for the one new string.
 */
class AsalGapsV441SliceCTest {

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
        title: String,
        uploader: String = "Artist $id",
        category: String = "SONGS",
        dateAdded: Long = id * 1000,
        playCount: Int = 0,
        videoId: String = "video$id",
    ) = Song(
        id = id,
        videoId = videoId,
        title = title,
        uploader = uploader,
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        dateAdded = dateAdded,
        category = category,
        playCount = playCount,
    )

    // ---- (1) Sleep fade x duck ----

    @Test fun sleepFadeVolumeIsBaseTimesSleepTimesDuck() {
        val ducked = AudioFocusPolicy.State(
            duckedVolume = 0.16f,
            volumeBeforeDuck = 0.8f,
        )
        // 0.8 base x 0.5 sleep x 0.2 duck.
        assertEquals(
            0.08f,
            AudioFocusPolicy.sleepFadeVolume(0.8f, 0.5f, ducked),
            0.0001f,
        )
        // No duck: base x sleep only.
        assertEquals(
            0.4f,
            AudioFocusPolicy.sleepFadeVolume(
                0.8f, 0.5f, AudioFocusPolicy.State(),
            ),
            0.0001f,
        )
        // NaN never poisons the player volume.
        assertEquals(
            0f,
            AudioFocusPolicy.sleepFadeVolume(
                Float.NaN, 0.5f, AudioFocusPolicy.State(),
            ),
            0.0001f,
        )
    }

    @Test fun sleepBaseCaptureIsUnducked() {
        // Duck already in force: player sits at 0.16,
        // the captured base must be the pre-duck 0.8.
        val ducked = AudioFocusPolicy.State(
            duckedVolume = 0.16f,
            volumeBeforeDuck = 0.8f,
        )
        assertEquals(
            0.8f,
            AudioFocusPolicy.sleepBaseVolume(ducked, 0.16f),
            0.0001f,
        )
        // No duck: the player volume itself.
        assertEquals(
            0.8f,
            AudioFocusPolicy.sleepBaseVolume(
                AudioFocusPolicy.State(), 0.8f,
            ),
            0.0001f,
        )
    }

    @Test fun duckDuringSleepFadeAndGainRestoreCompose() {
        // Fade running at base 0.8, factor 0.5: the
        // focus logic reasons about the base, so the
        // duck remembers 0.8 (not the faded 0.4).
        val base = 0.8f
        val effective = AudioFocusPolicy.sleepEffectiveVolume(
            AudioFocusPolicy.State(), base,
        )
        assertEquals(0.8f, effective, 0.0001f)
        val duck = AudioFocusPolicy.onChange(
            state = AudioFocusPolicy.State(),
            change = AudioFocusPolicy.Change
                .LOSS_TRANSIENT_CAN_DUCK,
            mode = FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = effective,
        )
        assertEquals(0.8f, duck.state.volumeBeforeDuck!!, 0.0001f)
        // Composed write under the prompt: 0.8x0.5x0.2.
        assertEquals(
            0.08f,
            AudioFocusPolicy.sleepFadeVolume(
                base, 0.5f, duck.state,
            ),
            0.0001f,
        )
        // Gain mid-fade: effective is the ducked level,
        // restore matches and returns the base; the
        // composed write is base x sleep again.
        val gain = AudioFocusPolicy.onChange(
            state = duck.state,
            change = AudioFocusPolicy.Change.GAIN,
            mode = FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = AudioFocusPolicy
                .sleepEffectiveVolume(duck.state, base),
        )
        assertEquals(0.8f, gain.setVolume!!, 0.0001f)
        assertEquals(
            0.4f,
            AudioFocusPolicy.sleepFadeVolume(
                base, 0.5f, gain.state,
            ),
            0.0001f,
        )
    }

    @Test fun sleepRestoreUnderDuckStaysDucked() {
        // Cancel/extend while ducked hands back
        // base x duck, so the later gain restores base.
        val ducked = AudioFocusPolicy.State(
            duckedVolume = 0.16f,
            volumeBeforeDuck = 0.8f,
        )
        assertEquals(
            0.16f,
            AudioFocusPolicy.volumeAfterSleepFade(ducked, 0.8f),
            0.0001f,
        )
        assertEquals(
            0.8f,
            AudioFocusPolicy.restoreVolumeFor(
                ducked,
                AudioFocusPolicy.sleepEffectiveVolume(
                    ducked, 0.8f,
                ),
            )!!,
            0.0001f,
        )
        // SleepFade factor itself is unchanged.
        assertEquals(
            1f, SleepFade.volumeFactor(30_000L, 30_000L), 0f,
        )
        assertEquals(0f, SleepFade.volumeFactor(0L, 30_000L), 0f)
    }

    @Test fun sleepFadeWiringServiceOwnsComposition() {
        val vm = source("ui/PlayerViewModel.kt")
        assertTrue(vm.contains("applySleepFadeFactor("))
        assertTrue(vm.contains("resetSleepFadeVolume()"))
        assertFalse(vm.contains("sleepBaseVolume"))
        val service = source("playback/PlaybackService.kt")
        assertTrue(service.contains("COMMAND_SLEEP_FADE"))
        assertTrue(service.contains("sleepFadeBaseVolume"))
        assertTrue(
            service.contains(
                "AudioFocusPolicy.sleepFadeVolume(",
            ),
        )
        assertTrue(
            service.contains(
                "AudioFocusPolicy.sleepEffectiveVolume(",
            ),
        )
        val controller = source("playback/PlayerController.kt")
        assertTrue(controller.contains("fun applySleepFadeFactor"))
        assertTrue(controller.contains("pendingSleepFadeFactor"))
    }

    // ---- (2) Car truth + layout ----

    @Test fun carCurrentTrackActionTruth() {
        assertEquals(
            CarTrackAction.PAUSE,
            CarTrackActionPolicy.action(
                isCurrent = true, isPlaying = true,
            ),
        )
        assertEquals(
            CarTrackAction.RESUME,
            CarTrackActionPolicy.action(
                isCurrent = true, isPlaying = false,
            ),
        )
        assertEquals(
            CarTrackAction.PLAY,
            CarTrackActionPolicy.action(
                isCurrent = false, isPlaying = true,
            ),
        )
        assertEquals(
            CarTrackAction.RESUME,
            CarTrackActionPolicy.transportAction(
                hasCurrent = true, isPlaying = false,
            ),
        )
        assertEquals(
            "Pause Naat: Dil",
            CarTrackActionPolicy.label(
                CarTrackAction.PAUSE,
                ContentCategory.NAAT, "Dil",
            ).english,
        )
        assertEquals(
            "Resume Naat: Dil",
            CarTrackActionPolicy.label(
                CarTrackAction.RESUME,
                ContentCategory.NAAT, "Dil",
            ).english,
        )
        // Urdu script aap-form, never Roman in speech.
        assertEquals(
            "نعت وہیں سے چلائیں: Dil",
            CarLabels.resumeTrack(
                ContentCategory.NAAT, "Dil",
            ).urduScript,
        )
        assertEquals("وہیں سے چلائیں", CarLabels.resume.urduScript)
    }

    @Test fun carTransportFirstOnlyShortOrLandscape() {
        // Portrait 360dp: exact old order.
        assertFalse(CarLayoutPolicy.transportFirst(360, 740))
        assertFalse(CarLayoutPolicy.transportFirst(412, 915))
        // Landscape phone + short-height window.
        assertTrue(CarLayoutPolicy.transportFirst(740, 360))
        assertTrue(CarLayoutPolicy.transportFirst(800, 480))
        assertTrue(CarLayoutPolicy.transportFirst(360, 420))
        // Targets never shrink below 72dp.
        assertTrue(CarControlSizes.MIN_TOUCH_DP >= 72)
        assertTrue(CarControlSizes.TRANSPORT_BUTTON_DP >= 72)
        assertTrue(CarControlSizes.PLAY_BUTTON_DP >= 72)
        assertTrue(CarControlSizes.TRACK_ROW_MIN_HEIGHT_DP >= 72)
        val screen = source("ui/CarModeScreen.kt")
        assertTrue(screen.contains("CarLayoutPolicy.transportFirst("))
        assertTrue(screen.contains("if (transportFirst)"))
        assertTrue(screen.contains("if (!transportFirst)"))
        assertTrue(screen.contains("onTogglePlayPause()"))
        assertTrue(screen.contains("R.string.car_resume"))
    }

    // ---- (3) Search guard + one normalization ----

    @Test fun searchQueryNormalizeCap120OnePlace() {
        assertEquals(
            "dil se",
            SearchQuery.normalize("  dil \n\t se  "),
        )
        val long = "a".repeat(200)
        assertEquals(120, SearchQuery.normalize(long).length)
        assertTrue(SearchQuery.isBlank("  \n "))
        // Recents delegate to the same normalization.
        assertEquals(
            SearchQuery.normalize("  dil   se "),
            RecentSearches.normalize("  dil   se "),
        )
        val recent = RecentSearches.addEntry(
            emptyList(), "  " + long + "  ", null,
        )
        assertEquals(120, recent.single().query.length)
        // Stale-label comparison normalizes both sides.
        assertFalse(
            SearchResultsPolicy.isStaleResults(
                "dil se", "  dil   se ",
            ),
        )
        assertTrue(
            SearchResultsPolicy.isStaleResults(
                "dil se", "dilbar",
            ),
        )
    }

    @Test fun searchReentryGuardWiring() {
        val vm = source("search/SearchViewModel.kt")
        assertTrue(
            vm.contains(
                "if (_state.value is SearchUiState.Loading) " +
                    "return false",
            ),
        )
        assertTrue(vm.contains("SearchQuery.normalize(query)"))
        // Engine, label and error carry the clean query.
        assertTrue(vm.contains("engine.search(query, MAX_RESULTS)"))
        assertTrue(
            vm.contains("SearchUiState.Results(results, query)"),
        )
        assertTrue(
            vm.contains("R.string.err_search_no_results, query"),
        )
        val engine = source("search/SearchEngine.kt")
        assertTrue(engine.contains("SearchQuery.normalize(query)"))
        val screen = source("ui/SearchScreen.kt")
        // Keyboard Search shares runSearch's guard.
        assertTrue(
            screen.contains(
                "KeyboardActions(onSearch = { runSearch() })",
            ),
        )
        assertTrue(
            screen.contains(
                "if (state is SearchUiState.Loading) return",
            ),
        )
        assertTrue(screen.contains("query = normalizedQuery"))
    }

    // ---- (4) Offline index + debounce, golden ----

    @Test fun offlineIndexMatchesGoldenRankingCategory() {
        val songs = listOf(
            song(1, "Dil Se", dateAdded = 100),
            song(2, "Dil", dateAdded = 50),
            song(3, "Dilbar", dateAdded = 300),
            song(
                4, "Dil", category = "NAAT",
                dateAdded = 400,
            ),
            song(
                5, "Dil", category = "BOGUS",
                dateAdded = 500,
            ),
            song(
                6, "Dil", dateAdded = 600,
                videoId = "video2",
            ),
        )
        val index = LibrarySearchText.indexSongs(songs)
        val viaIndex = SearchResultsPolicy
            .offlineDownloadedMatches(index, "dil", 20, null)
        val viaSongs = SearchResultsPolicy
            .offlineDownloadedMatches(songs, "dil", 20, null)
        // Golden: exact title first (newest exact
        // first, duplicate videoId+category dropped),
        // then newest; unknown category never lists.
        assertEquals(
            viaSongs.map { it.id }, viaIndex.map { it.id },
        )
        assertEquals(listOf(6L, 4L, 3L, 1L), viaIndex.map {
            it.id
        })
        // Category filter: Naat only, never mixed.
        val naat = SearchResultsPolicy
            .offlineDownloadedMatches(
                index, "dil", 20, ContentCategory.NAAT,
            )
        assertEquals(listOf(4L), naat.map { it.id })
        // Page total honest over the index.
        val page = SearchResultsPolicy
            .offlineDownloadedMatchesPage(index, "dil", 2, null)
        assertEquals(2, page.first.size)
        assertEquals(4, page.second)
        // Indexed matching equals per-song matching.
        val tokens = LibrarySearchText.tokens("dil se")
        songs.forEach { s ->
            assertEquals(
                LibrarySearchText.matches(s, tokens),
                LibrarySearchText.matches(
                    LibrarySearchText.indexSong(s), tokens,
                ),
            )
            assertEquals(
                LibrarySearchText.relevance(s, tokens),
                LibrarySearchText.relevance(
                    LibrarySearchText.indexSong(s), tokens,
                ),
            )
        }
    }

    @Test fun suggestionsIndexGoldenAndSectionLock() {
        val base = listOf(
            song(
                1, "Dil Se Re", uploader = "Atif Aslam",
                playCount = 10,
            ),
            song(
                2, "Dilbar Janiya", uploader = "Atif Aslam",
                playCount = 5,
            ),
            song(
                3, "Noor E Dil", uploader = "Other",
                category = "NAAT", playCount = 99,
            ),
        )
        val index = LibrarySearchSuggestions.index(base)
        assertEquals(
            LibrarySearchSuggestions.suggest(base, "dil"),
            LibrarySearchSuggestions.suggest(index, "dil"),
        )
        assertEquals(
            LibrarySearchSuggestions.suggest(base, ""),
            LibrarySearchSuggestions.suggest(index, ""),
        )
        // The Naat row never leaks into Songs chips.
        assertFalse(
            LibrarySearchSuggestions.suggest(index, "")
                .any { it.contains("Noor") },
        )
        val screen = source("ui/SearchScreen.kt")
        assertTrue(screen.contains("remember(downloadedSongs)"))
        assertTrue(screen.contains("indexSongs(downloadedSongs)"))
        assertTrue(screen.contains("debouncedQuery"))
        val library = source("ui/LibraryScreen.kt")
        assertTrue(
            library.contains(
                "LibrarySearchSuggestions.index(base)",
            ),
        )
        assertTrue(
            library.contains(
                "suggestionIndex, debouncedQuery",
            ),
        )
    }

    // ---- (5) Merged rows + ambient ----

    @Test fun rowMergedLabelBidiAndBlanks() {
        val label = RowMergedLabel.join(
            listOf(
                RowMergedLabel.userText("دل سے"),
                RowMergedLabel.userText("Atif Aslam"),
                "3:15",
                null,
                "  ",
                RowMergedLabel.userText(""),
            ),
        )
        assertEquals(
            "\u2066دل سے\u2069. \u2066Atif Aslam\u2069. 3:15",
            label,
        )
        val components = source("ui/Components.kt")
        // Both rows merge the main stop; buttons after
        // it stay separate stops with their own labels.
        assertTrue(
            Regex("semantics\\(mergeDescendants = true\\)")
                .findAll(components).count() >= 2,
        )
        assertTrue(components.contains("mergedMainLabel"))
        assertTrue(
            components.contains("onToggleFavourite"),
        )
        assertTrue(components.contains("onPreview"))
        assertTrue(components.contains("onDownload"))
    }

    @Test fun ambientSleepFadeOneTriggerRestore() {
        val start = AmbientSleepFadePolicy.decide(
            previousRemainingMs = 4_000L,
            remainingMs = 3_500L,
            triggered = false,
        )
        assertEquals(
            AmbientSleepFadePolicy.Action.START_FADE,
            start.action,
        )
        assertTrue(start.triggered)
        // Next ticks: no restart.
        val tick = AmbientSleepFadePolicy.decide(
            previousRemainingMs = 3_500L,
            remainingMs = 3_250L,
            triggered = true,
        )
        assertEquals(
            AmbientSleepFadePolicy.Action.NONE, tick.action,
        )
        assertTrue(tick.triggered)
        // Extend: remaining jumps back out -> restore.
        val extend = AmbientSleepFadePolicy.decide(
            previousRemainingMs = 3_000L,
            remainingMs = 603_000L,
            triggered = true,
        )
        assertEquals(
            AmbientSleepFadePolicy.Action.RESTORE,
            extend.action,
        )
        assertFalse(extend.triggered)
        // Cancel before the end -> restore.
        val cancel = AmbientSleepFadePolicy.decide(
            previousRemainingMs = 2_000L,
            remainingMs = null,
            triggered = true,
        )
        assertEquals(
            AmbientSleepFadePolicy.Action.RESTORE,
            cancel.action,
        )
        // Expiry -> no restore, trigger resets.
        val expiry = AmbientSleepFadePolicy.decide(
            previousRemainingMs = 250L,
            remainingMs = null,
            triggered = true,
        )
        assertEquals(
            AmbientSleepFadePolicy.Action.NONE, expiry.action,
        )
        assertFalse(expiry.triggered)
        val main = source("MainActivity.kt")
        assertTrue(main.contains("AmbientSleepFadePolicy.decide("))
        assertTrue(main.contains("cancelSleepFadeAndRestore()"))
        val mixer = source("playback/AmbientMixer.kt")
        assertTrue(mixer.contains("sleepFadeVolumes"))
        assertTrue(mixer.contains("fun cancelSleepFadeAndRestore()"))
    }

    // ---- EN/UR parity ----

    @Test fun enUrParityAndNewString() {
        fun keys(xml: String) =
            Regex("""<string name="([^"]+)"""")
                .findAll(xml).map { it.groupValues[1] }.toList()
        val en = res("values/strings.xml")
        val ur = res("values-ur/strings.xml")
        // Exact set + count parity (file order of a
        // few older keys already differed).
        assertEquals(keys(en).size, keys(ur).size)
        assertEquals(keys(en).toSet(), keys(ur).toSet())
        assertTrue(en.contains("""<string name="car_resume">Resume</string>"""))
        assertTrue(
            ur.contains(
                """<string name="car_resume">وہیں سے چلائیں</string>""",
            ),
        )
    }
}
