package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.playback.MediaSearchPolicy
import com.offerpk.musicdownloader.playback.QueueDragHeightPolicy
import com.offerpk.musicdownloader.playback.VoiceCommand
import com.offerpk.musicdownloader.playback.VoiceCommandParser
import com.offerpk.musicdownloader.playback.VoiceNamedPlayPolicy
import com.offerpk.musicdownloader.playback.VoiceParseResult
import com.offerpk.musicdownloader.playback.VoicePlaybackPolicy
import com.offerpk.musicdownloader.playback.VoiceRefusal
import com.offerpk.musicdownloader.playback.VoiceRepeatMode
import com.offerpk.musicdownloader.playback.searchCarSongGroups
import com.offerpk.musicdownloader.playback.searchCarSongs
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import com.offerpk.musicdownloader.widget.WidgetPreviousLabel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.53 Slice C asal gaps: Car/Assistant auto-play
 * exact-title ambiguity queues nothing (Core 9);
 * voice transport hijack exact-checks the title
 * first with the original command as fallback
 * (Core 10); Search offline badge + relevance
 * ranking (Enh3); widget empty-face previous
 * truth + decorative artwork (Enh4); Format
 * rounding boundaries (Enh5); queue-drag captured
 * height (Extra). Pure policies + source truth.
 */
class AsalGapsV453SliceCTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun resSource(rel: String): String {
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
        title: String = "Title $id",
        category: String = "SONGS",
        uploader: String = "Artist",
        isFavourite: Boolean = false,
        dateAdded: Long = id * 1_000L,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = uploader,
        durationSec = 180L,
        filePath = "/music/$id.mp3",
        thumbnailPath = null,
        isFavourite = isFavourite,
        dateAdded = dateAdded,
        category = category,
    )

    private fun command(raw: String): VoiceCommand {
        val result = VoiceCommandParser.parse(raw)
        assertTrue("$raw -> $result", result is VoiceParseResult.Command)
        return (result as VoiceParseResult.Command).command
    }

    private fun named(raw: String): VoiceCommand.PlayNamed {
        val parsed = command(raw)
        assertTrue("$raw -> $parsed", parsed is VoiceCommand.PlayNamed)
        return parsed as VoiceCommand.PlayNamed
    }

    // ---- Core 9: exact-title ambiguity ----

    @Test fun crossSectionExactTieQueuesNothing() {
        val songs = listOf(
            song(1, "Ya Nabi", "SONGS"),
            song(2, "Ya Nabi", "NAAT"),
            song(3, "Other Song", "SONGS"),
        )
        assertTrue(
            MediaSearchPolicy.queueForSearch(
                songs, "play Ya Nabi", seed = 7L,
            ).isEmpty(),
        )
        // Browse order is unchanged: the visible
        // list still groups Songs first on the tie
        // for a driver who can see and pick.
        val groups = searchCarSongGroups(songs, "Ya Nabi")
        assertEquals(
            listOf(
                ContentCategory.SONGS,
                ContentCategory.NAAT,
            ),
            groups.map { it.category },
        )
        assertEquals(
            listOf(1L, 2L),
            searchCarSongs(songs, "Ya Nabi").map { it.id },
        )
    }

    @Test fun sameSectionExactTieQueuesNothing() {
        val songs = listOf(
            song(1, "Dil Se", "SONGS"),
            song(2, "Dil Se", "SONGS"),
        )
        assertTrue(
            MediaSearchPolicy.queueForSearch(
                songs, "Dil Se", seed = 7L,
            ).isEmpty(),
        )
        // A section hint does not rescue a tie
        // inside that very section.
        val naats = listOf(
            song(1, "Ya Nabi", "NAAT"),
            song(2, "Ya Nabi", "NAAT"),
        )
        assertTrue(
            MediaSearchPolicy.queueForSearch(
                naats, "play naat Ya Nabi", seed = 7L,
            ).isEmpty(),
        )
    }

    @Test fun favouriteNeverBreaksExactTie() {
        // Decision (v4.53 Core 9): a favourite flag
        // orders the browse list but never breaks
        // an exact-title tie for auto-play — the
        // driver did not name a section, so picking
        // the favourite's section is still a guess.
        // Only a spoken section hint resolves it.
        val songs = listOf(
            song(1, "Ya Nabi", "SONGS"),
            song(2, "Ya Nabi", "NAAT", isFavourite = true),
        )
        assertTrue(
            MediaSearchPolicy.queueForSearch(
                songs, "play Ya Nabi", seed = 7L,
            ).isEmpty(),
        )
        // Browse still puts the favourite group
        // first, exactly as before.
        assertEquals(
            2L,
            searchCarSongs(songs, "Ya Nabi").first().id,
        )
        // Same section: favourite vs plain exact
        // is still ambiguous.
        val sameSection = listOf(
            song(1, "Dil Se", "SONGS"),
            song(2, "Dil Se", "SONGS", isFavourite = true),
        )
        assertTrue(
            MediaSearchPolicy.queueForSearch(
                sameSection, "Dil Se", seed = 7L,
            ).isEmpty(),
        )
    }

    @Test fun sectionHintUniqueExactPlays() {
        val songs = listOf(
            song(1, "Ya Nabi", "SONGS"),
            song(2, "Ya Nabi", "NAAT"),
            song(3, "Mustafa", "NAAT"),
        )
        val queue = MediaSearchPolicy.queueForSearch(
            songs, "play naat Ya Nabi", seed = 7L,
        )
        assertEquals(2L, queue.first().id)
        assertEquals(
            setOf("NAAT"),
            queue.map { it.category }.toSet(),
        )
        // Unique exact with no hint plays its own
        // section only.
        val unique = MediaSearchPolicy.queueForSearch(
            listOf(
                song(1, "Dil Diyan", "SONGS"),
                song(2, "Ya Nabi", "NAAT"),
            ),
            "play Dil Diyan", seed = 7L,
        )
        assertEquals(1L, unique.first().id)
        assertEquals(
            setOf("SONGS"),
            unique.map { it.category }.toSet(),
        )
    }

    @Test fun unknownExactIsNeverCandidate() {
        // Unknown row with the exact title does not
        // create ambiguity and never plays as Songs.
        val songs = listOf(
            song(1, "Ya Nabi", "WHATEVER"),
            song(2, "Ya Nabi", "NAAT"),
        )
        val queue = MediaSearchPolicy.queueForSearch(
            songs, "play Ya Nabi", seed = 7L,
        )
        assertEquals(2L, queue.first().id)
        assertTrue(
            MediaSearchPolicy.queueForSearch(
                listOf(song(1, "Ya Nabi", "WHATEVER")),
                "play Ya Nabi", seed = 7L,
            ).isEmpty(),
        )
    }

    @Test fun nonExactTopAndSectionOnlyStillPlay() {
        // No exact title: the old top-hit behaviour
        // stands (prefix match, favourite first).
        val songs = listOf(
            song(1, "Dilbar Janiya", "SONGS"),
            song(2, "Dil Se Dil Tak", "SONGS"),
        )
        val queue = MediaSearchPolicy.queueForSearch(
            songs, "play dil", seed = 7L,
        )
        assertTrue(queue.isNotEmpty())
        assertEquals(
            setOf("SONGS"),
            queue.map { it.category }.toSet(),
        )
        // Section-only request queues that section.
        val naatQueue = MediaSearchPolicy.queueForSearch(
            listOf(
                song(1, "Dil", "SONGS"),
                song(2, "Ya Nabi", "NAAT"),
            ),
            "play naat", seed = 7L,
        )
        assertEquals(2L, naatQueue.first().id)
        // Exact beats a favourite prefix rival.
        val exactWins = MediaSearchPolicy.queueForSearch(
            listOf(
                song(1, "Dil", "SONGS"),
                song(
                    2, "Dilbar", "NAAT",
                    isFavourite = true,
                ),
            ),
            "play dil", seed = 7L,
        )
        assertEquals(1L, exactWins.first().id)
    }

    @Test fun exactTitleWithArtistAmbiguity() {
        // Structured extras join title + artist:
        // the same exact title by the same artist
        // in two sections is still ambiguous.
        val songs = listOf(
            song(
                1, "Ya Nabi", "SONGS",
                uploader = "Owais Raza",
            ),
            song(
                2, "Ya Nabi", "NAAT",
                uploader = "Owais Raza",
                dateAdded = 9_000L,
            ),
        )
        assertTrue(
            MediaSearchPolicy.queueForSearch(
                songs, "Ya Nabi Owais Raza", seed = 7L,
            ).isEmpty(),
        )
        // A different artist names one exact
        // candidate, and it starts the queue even
        // though the rival is newer.
        val named = MediaSearchPolicy.queueForSearch(
            listOf(
                song(
                    1, "Ya Nabi", "SONGS",
                    uploader = "Owais Raza",
                    dateAdded = 1_000L,
                ),
                song(
                    2, "Owais Ya Nabi", "NAAT",
                    uploader = "Raza",
                    isFavourite = true,
                    dateAdded = 9_000L,
                ),
            ),
            "Ya Nabi Owais Raza", seed = 7L,
        )
        assertEquals(1L, named.first().id)
    }

    @Test fun crossScriptExactTieQueuesNothing() {
        // دل and Dil are both exact for "dil"
        // through the alias reading.
        val songs = listOf(
            song(1, "دل", "SONGS"),
            song(2, "Dil", "NAAT"),
        )
        assertTrue(
            MediaSearchPolicy.queueForSearch(
                songs, "play dil", seed = 7L,
            ).isEmpty(),
        )
    }

    // ---- Core 10: voice hijack ----

    @Test fun hijackTitlesCarryExactCandidate() {
        val rukJa = named("Ruk Ja chalao")
        assertEquals("ruk ja", rukJa.query)
        assertEquals(
            VoiceParseResult.Command(VoiceCommand.Pause),
            rukJa.fallback,
        )
        val nextLevel = named("Next Level chalao")
        assertEquals("next level", nextLevel.query)
        assertEquals(
            VoiceParseResult.Command(VoiceCommand.Next),
            nextLevel.fallback,
        )
        val radio = named("Radio Ga Ga chalao")
        assertEquals("radio ga ga", radio.query)
        assertEquals(
            VoiceParseResult.Command(VoiceCommand.OpenRadio),
            radio.fallback,
        )
        val neend = named("Neend chalao")
        assertEquals("neend", neend.query)
        assertEquals(
            VoiceParseResult.Refused(VoiceRefusal.UNSUPPORTED),
            neend.fallback,
        )
        val pasandeeda = named("Pasandeeda chalao")
        assertEquals("pasandeeda", pasandeeda.query)
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.OpenFavourites,
            ),
            pasandeeda.fallback,
        )
        // Urdu script kinare.
        assertEquals(
            VoiceParseResult.Command(VoiceCommand.Pause),
            named("رک جا چلاؤ").fallback,
        )
        assertEquals(
            VoiceParseResult.Refused(VoiceRefusal.UNSUPPORTED),
            named("نیند چلاؤ").fallback,
        )
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.OpenFavourites,
            ),
            named("پسندیدہ چلاؤ").fallback,
        )
        assertEquals(
            VoiceParseResult.Command(VoiceCommand.OpenRadio),
            named("ریڈیو گا گا چلاؤ").fallback,
        )
    }

    @Test fun everyHijackBranchCarriesFallback() {
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.OpenPodcast,
            ),
            named("Podcast Nights chalao").fallback,
        )
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.SetShuffle(true),
            ),
            named("Shuffle Mix chalao").fallback,
        )
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.SetRepeat(VoiceRepeatMode.ALL),
            ),
            named("Repeat Mode chalao").fallback,
        )
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.Previous,
            ),
            named("Pichla Safar chalao").fallback,
        )
        assertEquals(
            VoiceParseResult.Refused(VoiceRefusal.UNSUPPORTED),
            named("Neend Bhari chalao").fallback,
        )
        // Section-scoped favourite candidate: the
        // named section scopes the exact check and
        // the fallback keeps it.
        val scoped = named("naat Pasandeeda chalao")
        assertEquals(ContentCategory.NAAT, scoped.category)
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.OpenSectionFavourites(
                    ContentCategory.NAAT,
                ),
            ),
            scoped.fallback,
        )
    }

    @Test fun bareCommandsUnchanged() {
        assertEquals(
            VoiceCommand.OpenPodcast,
            command("podcast chalao"),
        )
        assertEquals(
            VoiceCommand.OpenRadio,
            command("radio chalao"),
        )
        assertEquals(
            VoiceCommand.SetShuffle(true),
            command("shuffle chalao"),
        )
        assertEquals(
            VoiceCommand.SetRepeat(VoiceRepeatMode.ONE),
            command("repeat one chalao"),
        )
        assertEquals(
            VoiceParseResult.Refused(VoiceRefusal.UNSUPPORTED),
            VoiceCommandParser.parse("sleep chalao"),
        )
        assertEquals(
            VoiceCommand.Next,
            command("agla gana chalao"),
        )
        assertEquals(
            VoiceCommand.Previous,
            command("pichla gana chalao"),
        )
        assertEquals(VoiceCommand.Pause, command("ruk"))
        assertEquals(
            VoiceCommand.Pause,
            command("band karo"),
        )
        assertEquals(
            VoiceCommand.OpenFavourites,
            command("pasandeeda"),
        )
        assertEquals(
            VoiceCommand.OpenFavourites,
            command("favourites chalao"),
        )
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.NAAT),
            command("naat chalao"),
        )
        assertEquals(VoiceCommand.Play, command("chalao"))
        assertEquals(
            VoiceCommand.Play,
            command("gana chalao"),
        )
        // Ordinary named play carries no fallback.
        assertEquals(
            null,
            named("Dil Dil Pakistan chalao").fallback,
        )
    }

    @Test fun destructiveNegationExplicitUnitFirst() {
        assertEquals(
            VoiceParseResult.Refused(VoiceRefusal.DESTRUCTIVE),
            VoiceCommandParser.parse(
                "Next Level delete chalao",
            ),
        )
        assertEquals(
            VoiceParseResult.Refused(VoiceRefusal.NEGATED),
            VoiceCommandParser.parse("mat chalao"),
        )
        assertEquals(
            VoiceParseResult.Refused(VoiceRefusal.NEGATED),
            VoiceCommandParser.parse("podcast mat chalao"),
        )
        // Explicit unit: seek / volume / timed /
        // named-length sleep / mute never become
        // title candidates.
        assertEquals(
            VoiceCommand.SeekBy(-10_000L),
            command("Next Level das second peeche chalao"),
        )
        assertEquals(
            VoiceCommand.Volume(true),
            command("Radio Ga Ga awaz tez chalao"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 15),
            command("Neend 15 minute chalao"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 10),
            command("Ruk Ja 10 minute baad band chalao"),
        )
        assertEquals(
            VoiceCommand.Mute(true),
            command("Next Level awaz band karo"),
        )
    }

    @Test fun exactOnlyResolutionSemantics() {
        val songs = listOf(
            song(1, "Next Level", "SONGS"),
            song(2, "Next Level Live", "SONGS"),
            song(3, "Ruk Ja", "NAAT"),
        )
        // Unique exact plays.
        val found = VoiceNamedPlayPolicy.resolve(
            songs, "next level",
            ContentCategory.SONGS, exactOnly = true,
        )
        assertTrue(found is VoiceNamedPlayPolicy.Result.Found)
        assertEquals(
            1L,
            (found as VoiceNamedPlayPolicy.Result.Found)
                .song.id,
        )
        // Contained-only is no exact: the handler
        // runs the fallback command instead.
        assertEquals(
            VoiceNamedPlayPolicy.Result.NotFound,
            VoiceNamedPlayPolicy.resolve(
                listOf(song(2, "Next Level Live")),
                "next level",
                ContentCategory.SONGS, exactOnly = true,
            ),
        )
        // Ambiguous exact: denial, no fallback.
        val ambiguous = VoiceNamedPlayPolicy.resolve(
            listOf(
                song(1, "Next Level", "SONGS"),
                song(4, "Next Level", "SONGS"),
            ),
            "next level",
            ContentCategory.SONGS, exactOnly = true,
        )
        assertTrue(
            ambiguous is
                VoiceNamedPlayPolicy.Result.Ambiguous,
        )
        // Scoped: the same title in another section
        // is not a candidate here.
        assertEquals(
            VoiceNamedPlayPolicy.Result.NotFound,
            VoiceNamedPlayPolicy.resolve(
                songs, "ruk ja",
                ContentCategory.SONGS, exactOnly = true,
            ),
        )
        // Unknown rows never candidates.
        assertEquals(
            VoiceNamedPlayPolicy.Result.NotFound,
            VoiceNamedPlayPolicy.resolve(
                listOf(song(9, "Next Level", "WHATEVER")),
                "next level", null, exactOnly = true,
            ),
        )
    }

    @Test fun duckedResumeOutcomeTruth() {
        val next = VoiceParseResult.Command(VoiceCommand.Next)
        val pause =
            VoiceParseResult.Command(VoiceCommand.Pause)
        val radio =
            VoiceParseResult.Command(VoiceCommand.OpenRadio)
        // Found: its own track starts, no resume.
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDuckedAfterNamed(
                found = true, ambiguous = false,
                fallback = next, negated = false,
                wasPlayingBeforeListening = true,
            ),
        )
        // Ambiguous denial: ducked track stays
        // paused, fallback or not.
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDuckedAfterNamed(
                found = false, ambiguous = true,
                fallback = next, negated = false,
                wasPlayingBeforeListening = true,
            ),
        )
        // No exact: fallback truth, as the bare
        // command would have read.
        assertTrue(
            VoicePlaybackPolicy.shouldResumeDuckedAfterNamed(
                found = false, ambiguous = false,
                fallback = next, negated = false,
                wasPlayingBeforeListening = true,
            ),
        )
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDuckedAfterNamed(
                found = false, ambiguous = false,
                fallback = pause, negated = false,
                wasPlayingBeforeListening = true,
            ),
        )
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDuckedAfterNamed(
                found = false, ambiguous = false,
                fallback = radio, negated = false,
                wasPlayingBeforeListening = true,
            ),
        )
        // Plain denial no resume; negated resume;
        // not playing before never resumes.
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDuckedAfterNamed(
                found = false, ambiguous = false,
                fallback = null, negated = false,
                wasPlayingBeforeListening = true,
            ),
        )
        assertTrue(
            VoicePlaybackPolicy.shouldResumeDuckedAfterNamed(
                found = false, ambiguous = false,
                fallback = null, negated = true,
                wasPlayingBeforeListening = true,
            ),
        )
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDuckedAfterNamed(
                found = false, ambiguous = false,
                fallback = next, negated = false,
                wasPlayingBeforeListening = false,
            ),
        )
    }

    @Test fun handlersWireFallbackExactOnly() {
        val main = source("MainActivity.kt")
        val car = source("ui/CarModeScreen.kt")
        // Both handlers resolve exact-only when a
        // fallback rides along and run the original
        // command on no-exact; ambiguous denies.
        assertTrue(main.contains("command.fallback != null"))
        assertTrue(car.contains("command.fallback"))
        assertTrue(main.contains("handleVoiceResult("))
        assertTrue(car.contains("onVoiceResult("))
        assertTrue(
            main.contains("shouldResumeDuckedAfterNamed"),
        )
        assertTrue(
            car.contains("shouldResumeDuckedAfterNamed"),
        )
        assertTrue(main.contains("voiceDuckedResumeOverride"))
    }

    // ---- Enh3: offline badge + relevance ----

    @Test fun offlineBadgeMatchOnTop() {
        val songs = listOf(
            song(1, "Dil Diyan", dateAdded = 1_000L),
            song(2, "Dil Se", dateAdded = 2_000L),
            song(3, "5", dateAdded = 3_000L),
            song(4, "Love 5", dateAdded = 4_000L),
        )
        val numbers = LibraryListLogic.numbersBySongId(songs)
        // Badge 2 is song 2; a numeric query puts
        // it above the exact-title text match "5"
        // is not this query — badge row first,
        // then relevance, then newest.
        val matches = SearchResultsPolicy
            .offlineDownloadedMatches(
                songs, "2", 20, null, numbers,
            )
        assertEquals(2L, matches.first().id)
        // Without numbers the badge union is off
        // and only text matches list.
        val textOnly = SearchResultsPolicy
            .offlineDownloadedMatches(songs, "2")
        assertTrue(textOnly.none { it.id == 2L })
        // Urdu digit folds to the same badge.
        val urduDigit = SearchResultsPolicy
            .offlineDownloadedMatches(
                songs, "۲", 20, null, numbers,
            )
        assertEquals(2L, urduDigit.first().id)
    }

    @Test fun offlineRelevanceThenNewest() {
        val songs = listOf(
            // Newest but only an artist match.
            song(
                1, "Gallan", uploader = "Dil",
                dateAdded = 9_000L,
            ),
            // Exact title, oldest.
            song(2, "Dil", dateAdded = 1_000L),
            // Title prefix.
            song(3, "Dilbar", dateAdded = 5_000L),
            // Word prefix, newer than the prefix row
            // is not: relevance outranks date.
            song(4, "Mera Dil", dateAdded = 8_000L),
        )
        val matches = SearchResultsPolicy
            .offlineDownloadedMatches(songs, "dil")
        assertEquals(
            listOf(2L, 3L, 4L, 1L),
            matches.map { it.id },
        )
        // Same relevance: newest first.
        val sameRank = SearchResultsPolicy
            .offlineDownloadedMatches(
                listOf(
                    song(1, "Dil A", dateAdded = 1_000L),
                    song(2, "Dil B", dateAdded = 3_000L),
                    song(3, "Dil C", dateAdded = 2_000L),
                ),
                "dil",
            )
        assertEquals(
            listOf(2L, 3L, 1L),
            sameRank.map { it.id },
        )
    }

    @Test fun offlineBadgeScopeAndUnknown() {
        val songs = listOf(
            song(1, "Songs One", "SONGS", dateAdded = 1_000L),
            song(2, "Naat One", "NAAT", dateAdded = 2_000L),
            song(3, "Mystery", "WHATEVER", dateAdded = 3_000L),
        )
        val numbers = LibraryListLogic.numbersBySongId(songs)
        // No filter: badge 1 matches once per known
        // section, each row keeping its own section;
        // the unknown row never lists.
        val all = SearchResultsPolicy
            .offlineDownloadedMatches(
                songs, "1", 20, null, numbers,
            )
        assertEquals(
            setOf(1L, 2L),
            all.map { it.id }.toSet(),
        )
        assertEquals(
            setOf("SONGS", "NAAT"),
            all.map { it.category }.toSet(),
        )
        // Filter scopes the badge match too.
        val naatOnly = SearchResultsPolicy
            .offlineDownloadedMatches(
                songs, "1", 20,
                ContentCategory.NAAT, numbers,
            )
        assertEquals(listOf(2L), naatOnly.map { it.id })
        // Multi-token numeric is text search, no
        // badge union.
        val multi = SearchResultsPolicy
            .offlineDownloadedMatches(
                songs, "one 1", 20, null, numbers,
            )
        assertTrue(multi.none { it.id == 3L })
    }

    @Test fun searchScreenPassesBadgeNumbers() {
        val screen = source("ui/SearchScreen.kt")
        assertTrue(screen.contains("numbersBySongId"))
        assertTrue(screen.contains("offlineNumbersBySongId"))
        // Section label truth on offline rows: the
        // stored section badge is already rendered.
        assertTrue(screen.contains("exact.labelRes"))
    }

    // ---- Enh4: widget previous truth ----

    @Test fun widgetPreviousLabelTruth() {
        assertEquals(
            WidgetPreviousLabel.PREVIOUS,
            NowPlayingWidgetPolicy.previousLabel(
                hasPrevious = true, hasTrack = true,
            ),
        )
        assertEquals(
            WidgetPreviousLabel.RESTART,
            NowPlayingWidgetPolicy.previousLabel(
                hasPrevious = false, hasTrack = true,
            ),
        )
        assertEquals(
            WidgetPreviousLabel.NO_PREVIOUS,
            NowPlayingWidgetPolicy.previousLabel(
                hasPrevious = false, hasTrack = false,
            ),
        )
        val provider = source(
            "widget/NowPlayingWidgetProvider.kt",
        )
        assertTrue(provider.contains("hasTrack = false"))
        assertTrue(
            provider.contains("v453c_widget_no_previous"),
        )
        // API 26-30 limit is noted, not hidden.
        assertTrue(provider.contains("API 26-30"))
        val en = resSource("values/strings.xml")
        val ur = resSource("values-ur/strings.xml")
        assertTrue(
            en.contains(
                "v453c_widget_no_previous\">" +
                    "No previous track",
            ),
        )
        assertTrue(
            ur.contains(
                "v453c_widget_no_previous\">" +
                    "پچھلا ٹریک نہیں ہے",
            ),
        )
    }

    @Test fun widgetArtworkDecorativeBothLayouts() {
        for (layout in listOf(
            "layout/widget_now_playing.xml",
            "layout/widget_now_playing_compact.xml",
        )) {
            val xml = resSource(layout)
            val artwork = xml.substringAfter(
                "@+id/widget_artwork",
            ).substringBefore("/>")
            assertTrue(
                layout,
                artwork.contains(
                    "android:contentDescription=\"@null\"",
                ),
            )
            assertTrue(
                layout,
                artwork.contains(
                    "importantForAccessibility=\"no\"",
                ),
            )
        }
    }

    // ---- Enh5: format rounding ----

    @Test fun formatViewsRoundingBoundaries() {
        assertEquals("999", formatViews(999, urdu = false))
        assertEquals("1K", formatViews(1_000, urdu = false))
        assertEquals("9.9K", formatViews(9_949, urdu = false))
        assertEquals("10K", formatViews(9_999, urdu = false))
        assertEquals("100K", formatViews(99_999, urdu = false))
        assertEquals("999K", formatViews(999_499, urdu = false))
        assertEquals("1M", formatViews(999_500, urdu = false))
        assertEquals("1M", formatViews(999_999, urdu = false))
        assertEquals("1.4M", formatViews(1_400_000, urdu = false))
        assertEquals(
            "350M",
            formatViews(350_000_000, urdu = false),
        )
        assertEquals(
            "1B",
            formatViews(999_999_999, urdu = false),
        )
        assertEquals("0", formatViews(-5, urdu = false))
    }

    @Test fun formatViewsUrduLakhBoundaries() {
        assertEquals("999", formatViews(999, urdu = true))
        assertEquals(
            "1 ہزار",
            formatViews(1_000, urdu = true),
        )
        assertEquals(
            "99 ہزار",
            formatViews(98_999, urdu = true),
        )
        assertEquals(
            "1 لاکھ",
            formatViews(99_999, urdu = true),
        )
        assertEquals(
            "8.5 لاکھ",
            formatViews(850_000, urdu = true),
        )
        assertEquals(
            "10 لاکھ",
            formatViews(999_999, urdu = true),
        )
        assertEquals(
            "99 لاکھ",
            formatViews(9_899_999, urdu = true),
        )
        assertEquals(
            "1 کروڑ",
            formatViews(9_999_999, urdu = true),
        )
        assertEquals(
            "35 کروڑ",
            formatViews(350_000_000, urdu = true),
        )
        assertEquals("0", formatViews(-1, urdu = true))
    }

    @Test fun formatFileSizePromotionAndClamp() {
        assertEquals("0 B", formatFileSize(0, urdu = false))
        assertEquals("0 B", formatFileSize(-5, urdu = false))
        assertEquals(
            "512 B",
            formatFileSize(512, urdu = false),
        )
        assertEquals(
            "1.0 KB",
            formatFileSize(1_024, urdu = false),
        )
        // Just under 1 MB rounds to 1024.0 KB in
        // the old form; it is 1.0 MB.
        assertEquals(
            "1.0 MB",
            formatFileSize(1_048_575, urdu = false),
        )
        assertEquals(
            "1023.9 KB",
            formatFileSize(1_048_474, urdu = false),
        )
        assertEquals(
            "12.4 MB",
            formatFileSize(13_000_000, urdu = false),
        )
        // Just under 1 GB promotes the same way.
        assertEquals(
            "1.00 GB",
            formatFileSize(1_073_741_823, urdu = false),
        )
        assertEquals(
            "1.0 ایم بی",
            formatFileSize(1_048_575, urdu = true),
        )
        assertEquals(
            "0 بائٹ",
            formatFileSize(-1, urdu = true),
        )
    }

    // ---- Extra: queue drag captured height ----

    @Test fun dragHeightCapturedOnce() {
        // Captured wins over a neighbour's height
        // at the new index, all drag long.
        assertEquals(
            180,
            QueueDragHeightPolicy.heightFor(180, 96),
        )
        assertEquals(
            180,
            QueueDragHeightPolicy.capture(180, 96),
        )
        // Unmeasured capture falls back once, then
        // that measurement is the capture.
        assertEquals(
            96,
            QueueDragHeightPolicy.heightFor(null, 96),
        )
        assertEquals(
            96,
            QueueDragHeightPolicy.capture(null, 96),
        )
        assertEquals(
            96,
            QueueDragHeightPolicy.capture(0, 96),
        )
        assertEquals(
            null,
            QueueDragHeightPolicy.heightFor(null, null),
        )
        assertEquals(
            null,
            QueueDragHeightPolicy.heightFor(0, -3),
        )
        val screen = source("ui/NowPlayingScreen.kt")
        assertTrue(screen.contains("capturedDragRowHeightPx"))
        assertTrue(screen.contains("QueueDragHeightPolicy"))
        // No index-keyed height read feeds a step
        // directly any more.
        assertFalse(
            screen.contains(
                "rowHeightPx = queueRowHeightsPx[dragging]",
            ),
        )
        assertFalse(
            screen.contains(
                "val draggedRowHeightPx = " +
                    "queueRowHeightsPx[dragging]",
            ),
        )
    }
}
