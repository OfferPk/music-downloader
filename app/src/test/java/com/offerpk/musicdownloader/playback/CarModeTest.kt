package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Car mode dashboard (v2.75): section tabs never mix, favourites
 * and recent stay inside their section, controls are big, labels
 * are voice-safe in English and Roman Urdu, and Bluetooth
 * connect opens / auto-plays only on explicit settings.
 */
class CarModeTest {

    private fun song(
        id: Long,
        category: String,
        title: String = "Track $id",
        favourite: Boolean = false,
        dateAdded: Long = id * 1000,
        favoritedAt: Long? = null,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = "Artist",
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        dateAdded = dateAdded,
        favoritedAt = favoritedAt,
        category = category,
    )

    private val mixed = listOf(
        song(1, "SONGS", favourite = true, favoritedAt = 100),
        song(2, "NAAT", favourite = true, favoritedAt = 900),
        song(3, "QAWWALI", favourite = true, favoritedAt = 800),
        song(4, "SONGS"),
        song(5, "NAAT"),
        song(6, "QAWWALI"),
        song(7, "NAAT", favourite = true, favoritedAt = 950),
    )

    @Test fun visibleListsAreOneSectionOnly() {
        for (section in ContentCategory.entries) {
            for (kind in CarListKind.entries) {
                val visible = carVisibleSongs(
                    mixed,
                    CarDashboardState(section, kind),
                )
                assertTrue(
                    "$section/$kind mixed: $visible",
                    visible.all { it.category == section.name },
                )
            }
        }
        assertEquals(
            listOf(7L, 2L),
            carVisibleSongs(
                mixed,
                CarDashboardState(
                    ContentCategory.NAAT,
                    CarListKind.FAVOURITES,
                ),
            ).map { it.id },
        )
        assertEquals(
            listOf(7L, 5L, 2L),
            carVisibleSongs(
                mixed,
                CarDashboardState(
                    ContentCategory.NAAT,
                    CarListKind.RECENT,
                ),
            ).map { it.id },
        )
        assertEquals(
            listOf(3L, 6L),
            carVisibleSongs(
                mixed,
                CarDashboardState(
                    ContentCategory.QAWWALI,
                    CarListKind.ALL,
                ),
            ).map { it.id },
        )
    }

    @Test fun switchingSectionKeepsListKind() {
        val state = CarDashboardState(
            ContentCategory.SONGS,
            CarListKind.RECENT,
        ).selectSection(ContentCategory.QAWWALI)
        assertEquals(ContentCategory.QAWWALI, state.section)
        assertEquals(CarListKind.RECENT, state.listKind)
        assertEquals(
            CarListKind.ALL,
            state.selectListKind(CarListKind.ALL).listKind,
        )
    }

    @Test fun countsArePerSection() {
        val naat = carSectionCounts(mixed, ContentCategory.NAAT)
        assertEquals(2, naat.favourites)
        assertEquals(3, naat.recent)
        assertEquals(3, naat.all)
        assertEquals(2, naat.countFor(CarListKind.FAVOURITES))
        val empty = carSectionCounts(emptyList(), ContentCategory.SONGS)
        assertEquals(CarSectionCounts(0, 0, 0), empty)
    }

    @Test fun initialStateFollowsPlayingSection() {
        // A Naat is playing: the dashboard opens on Naat
        // favourites, never suggesting Songs instead.
        assertEquals(
            CarDashboardState(
                ContentCategory.NAAT,
                CarListKind.FAVOURITES,
            ),
            initialCarState(mixed, "NAAT"),
        )
        // Nothing playing: first section with tracks.
        assertEquals(
            ContentCategory.SONGS,
            initialCarState(mixed, null).section,
        )
        // Unknown category falls back the same way.
        assertEquals(
            ContentCategory.SONGS,
            initialCarState(mixed, "PODCAST").section,
        )
        // Empty library still opens somewhere sane.
        assertEquals(
            CarDashboardState(
                ContentCategory.SONGS,
                CarListKind.ALL,
            ),
            initialCarState(emptyList(), null),
        )
    }

    @Test fun initialListNeverOpensEmptyWhileTracksExist() {
        val noFavourites = listOf(song(1, "NAAT"), song(2, "NAAT"))
        assertEquals(
            CarListKind.RECENT,
            initialCarState(noFavourites, "NAAT").listKind,
        )
    }

    @Test fun carQueueNeverCrossesSections() {
        val state = CarDashboardState(
            ContentCategory.NAAT,
            CarListKind.FAVOURITES,
        )
        val tapped = mixed.first { it.id == 2L }
        val queue = carQueueSongs(mixed, state, tapped)
        assertEquals(listOf(2L, 7L), queue.map { it.id })
        assertTrue(queue.all { it.category == "NAAT" })
        // A tapped track from another section builds no queue:
        // the dashboard only plays what it displays.
        val songsTrack = mixed.first { it.id == 1L }
        assertTrue(carQueueSongs(mixed, state, songsTrack).isEmpty())
    }

    @Test fun controlsAreBigEnoughForDriving() {
        // Well above the 48dp accessibility minimum.
        assertTrue(CarControlSizes.MIN_TOUCH_DP >= 72)
        assertTrue(
            CarControlSizes.SECTION_TAB_HEIGHT_DP >=
                CarControlSizes.MIN_TOUCH_DP,
        )
        assertTrue(
            CarControlSizes.LIST_TAB_HEIGHT_DP >=
                CarControlSizes.MIN_TOUCH_DP,
        )
        assertTrue(
            CarControlSizes.TRACK_ROW_MIN_HEIGHT_DP >=
                CarControlSizes.MIN_TOUCH_DP,
        )
        assertTrue(
            CarControlSizes.TRANSPORT_BUTTON_DP >
                CarControlSizes.MIN_TOUCH_DP,
        )
        assertTrue(
            CarControlSizes.PLAY_BUTTON_DP >
                CarControlSizes.TRANSPORT_BUTTON_DP,
        )
    }

    @Test fun bluetoothDefaultsAreExplicitOptInOnly() {
        val defaults = CarConnectSettings()
        assertFalse(defaults.openCarModeOnConnect)
        assertFalse(defaults.autoPlayOnConnect)
        assertEquals(
            CarConnectAction.NOTHING,
            carConnectAction(isCar = true, settings = defaults),
        )
    }

    @Test fun connectActionNeedsCarAndEachExplicitSetting() {
        val openOnly = CarConnectSettings(openCarModeOnConnect = true)
        val playOnly = CarConnectSettings(autoPlayOnConnect = true)
        val both = CarConnectSettings(
            openCarModeOnConnect = true,
            autoPlayOnConnect = true,
        )
        // Earbuds / speakers are not cars: nothing happens even
        // with both settings on.
        assertEquals(
            CarConnectAction.NOTHING,
            carConnectAction(isCar = false, settings = both),
        )
        assertEquals(
            CarConnectAction.OPEN_CAR_MODE,
            carConnectAction(isCar = true, settings = openOnly),
        )
        assertFalse(
            carConnectAction(isCar = true, settings = openOnly)
                .autoPlays,
        )
        assertEquals(
            CarConnectAction.AUTO_PLAY,
            carConnectAction(isCar = true, settings = playOnly),
        )
        assertFalse(
            carConnectAction(isCar = true, settings = playOnly)
                .opensCarMode,
        )
        val bothAction = carConnectAction(isCar = true, settings = both)
        assertEquals(CarConnectAction.OPEN_AND_AUTO_PLAY, bothAction)
        assertTrue(bothAction.opensCarMode)
        assertTrue(bothAction.autoPlays)
    }

    @Test fun openOnLaunchOnlyWithSettingCarAndOnce() {
        val on = CarConnectSettings(openCarModeOnConnect = true)
        assertTrue(
            carOpenOnLaunch(on, isCarConnected = true, false),
        )
        assertFalse(
            carOpenOnLaunch(on, isCarConnected = false, false),
        )
        assertFalse(
            carOpenOnLaunch(on, isCarConnected = true, true),
        )
        // Auto-play alone never opens the dashboard.
        assertFalse(
            carOpenOnLaunch(
                CarConnectSettings(autoPlayOnConnect = true),
                isCarConnected = true,
                alreadyOpenedThisLaunch = false,
            ),
        )
    }

    @Test fun labelsNameTheirSectionInEnglishAndRomanUrdu() {
        assertEquals(
            "Play Naat favourites",
            CarLabels.playList(
                ContentCategory.NAAT,
                CarListKind.FAVOURITES,
            ).english,
        )
        assertEquals(
            "Naat pasandeeda chalayein",
            CarLabels.playList(
                ContentCategory.NAAT,
                CarListKind.FAVOURITES,
            ).romanUrdu,
        )
        assertEquals(
            "Recent Qawwali",
            CarLabels.listName(
                ContentCategory.QAWWALI,
                CarListKind.RECENT,
            ).english,
        )
        assertEquals(
            "Haaliya Qawwali",
            CarLabels.listName(
                ContentCategory.QAWWALI,
                CarListKind.RECENT,
            ).romanUrdu,
        )
        assertEquals(
            "Play Songs: Dil Diyan Gallan",
            CarLabels.playTrack(
                ContentCategory.SONGS,
                "Dil Diyan Gallan",
            ).english,
        )
        assertEquals(
            "Songs chalayein: Dil Diyan Gallan",
            CarLabels.playTrack(
                ContentCategory.SONGS,
                "Dil Diyan Gallan",
            ).romanUrdu,
        )
        // Every section/list label is distinct, so a voice
        // command or TalkBack announcement is unambiguous.
        val english = ContentCategory.entries.flatMap { section ->
            CarListKind.entries.map { kind ->
                CarLabels.playList(section, kind).english
            }
        }
        assertEquals(english.size, english.toSet().size)
        val roman = ContentCategory.entries.flatMap { section ->
            CarListKind.entries.map { kind ->
                CarLabels.playList(section, kind).romanUrdu
            }
        }
        assertEquals(roman.size, roman.toSet().size)
    }

    @Test fun warningSaysNoTypingWhileDriving() {
        assertTrue(
            CarLabels.warning.english
                .contains("Do not type while driving"),
        )
        assertTrue(
            CarLabels.warning.romanUrdu
                .contains("Driving mein type na karein"),
        )
        assertEquals("Next track", CarLabels.next.english)
        assertEquals("Agla track", CarLabels.next.romanUrdu)
        assertEquals("Pichla track", CarLabels.previous.romanUrdu)
    }
}
