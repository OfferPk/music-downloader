package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.playback.AmbientMixer
import com.offerpk.musicdownloader.playback.AmbientSound
import com.offerpk.musicdownloader.playback.AmbientSynth
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioChip
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * v3.58 Tools Studio: Radio-Browser search/parse and the
 * procedural ambient mixer. Pure logic only — no network, no
 * AudioTrack (positive volumes would need a real device).
 */
class RadioAmbientV358Test {

    // ---- RadioBrowser.searchUrl ----

    @Test
    fun pakistanUrlFiltersByCountryAndVotes() {
        val url = RadioBrowser.searchUrl(RadioChip.PAKISTAN, "")
        assertEquals(
            "https://de1.api.radio-browser.info/json/stations/search" +
                "?country=Pakistan&hidebroken=true&order=votes" +
                "&reverse=true&limit=60",
            url,
        )
    }

    @Test
    fun pakistanQueryAddsNameSearch() {
        val url = RadioBrowser.searchUrl(RadioChip.PAKISTAN, "FM 101")
        assertTrue(url.contains("country=Pakistan"))
        assertTrue(url.contains("name=FM+101"))
    }

    @Test
    fun tagChipsFilterByTag() {
        assertTrue(
            RadioBrowser.searchUrl(RadioChip.ISLAMIC, "")
                .contains("tag=islamic"),
        )
        assertTrue(
            RadioBrowser.searchUrl(RadioChip.PUNJABI, "")
                .contains("tag=punjabi"),
        )
        assertTrue(
            RadioBrowser.searchUrl(RadioChip.LOFI, "")
                .contains("tag=lofi"),
        )
    }

    @Test
    fun tagChipQuerySearchesInsideTheTag() {
        val url = RadioBrowser.searchUrl(RadioChip.ISLAMIC, "quran")
        assertTrue(url.contains("tag=islamic"))
        assertTrue(url.contains("name=quran"))
    }

    @Test
    fun globalBlankQueryIsTopVoted() {
        val url = RadioBrowser.searchUrl(RadioChip.GLOBAL, "   ")
        assertFalse(url.contains("name="))
        assertFalse(url.contains("country="))
        assertFalse(url.contains("tag="))
        assertTrue(url.contains("order=votes"))
        assertTrue(url.contains("reverse=true"))
    }

    @Test
    fun globalQuerySearchesByName() {
        val url = RadioBrowser.searchUrl(RadioChip.GLOBAL, "jazz")
        assertTrue(url.contains("name=jazz"))
    }

    @Test
    fun queryIsUrlEncoded() {
        val url = RadioBrowser.searchUrl(RadioChip.GLOBAL, "a&b=c d")
        assertTrue(url.contains("name=a%26b%3Dc+d"))
        // Urdu text must percent-encode, never go out raw.
        val urdu = RadioBrowser.searchUrl(RadioChip.PAKISTAN, "ریڈیو")
        assertFalse(urdu.contains("ریڈیو"))
        assertTrue(urdu.contains("name=%"))
    }

    @Test
    fun everyChipHidesBrokenAndCapsAtSixty() {
        for (chip in RadioChip.entries) {
            val url = RadioBrowser.searchUrl(chip, "")
            assertTrue(chip.name, url.contains("hidebroken=true"))
            assertTrue(chip.name, url.contains("limit=60"))
        }
    }

    // ---- RadioBrowser.parse ----

    @Test
    fun parseReadsFullStation() {
        val stations = RadioBrowser.parse(
            """
            [{
              "stationuuid": "abc-123",
              "name": " Radio Pakistan ",
              "country": "Pakistan",
              "tags": "news,talk",
              "language": "urdu",
              "url": "https://example.com/stream",
              "url_resolved": "https://cdn.example.com/live.mp3",
              "favicon": "https://example.com/icon.png",
              "bitrate": 128,
              "codec": "MP3",
              "votes": 4321
            }]
            """.trimIndent(),
        )
        assertEquals(1, stations.size)
        val station = stations.single()
        assertEquals("abc-123", station.uuid)
        assertEquals("Radio Pakistan", station.name)
        assertEquals("Pakistan", station.country)
        assertEquals("news,talk", station.tags)
        assertEquals("urdu", station.language)
        // Resolved URL wins over the listed one.
        assertEquals("https://cdn.example.com/live.mp3", station.streamUrl)
        assertEquals("https://example.com/icon.png", station.favicon)
        assertEquals(128, station.bitrate)
        assertEquals("MP3", station.codec)
        assertEquals(4321, station.votes)
    }

    @Test
    fun parseKeepsOnlyHttpsStreams() {
        val stations = RadioBrowser.parse(
            """
            [
              {"stationuuid":"1","name":"Http Only",
               "url":"http://example.com/a","url_resolved":"http://example.com/a"},
              {"stationuuid":"2","name":"Falls Back To Https",
               "url":"https://example.com/b","url_resolved":"http://cdn.example.com/b"},
              {"stationuuid":"3","name":"Resolved Blank",
               "url":"https://example.com/c","url_resolved":""},
              {"stationuuid":"4","name":"Uppercase Scheme",
               "url":"HTTPS://example.com/d"}
            ]
            """.trimIndent(),
        )
        assertEquals(
            listOf("Falls Back To Https", "Resolved Blank", "Uppercase Scheme"),
            stations.map { it.name },
        )
        assertEquals("https://example.com/b", stations[0].streamUrl)
        assertTrue(stations.all { it.streamUrl.startsWith("https://", true) })
    }

    @Test
    fun parseSkipsBlankNameAndBlankUrl() {
        val stations = RadioBrowser.parse(
            """
            [
              {"stationuuid":"1","name":"  ","url":"https://example.com/a"},
              {"stationuuid":"2","name":"No Url","url":"","url_resolved":""},
              {"stationuuid":"3","url":"https://example.com/c"},
              {"stationuuid":"4","name":"Good","url":"https://example.com/d"}
            ]
            """.trimIndent(),
        )
        assertEquals(listOf("Good"), stations.map { it.name })
    }

    @Test
    fun parseDedupesByUuidAndByStreamUrl() {
        val stations = RadioBrowser.parse(
            """
            [
              {"stationuuid":"same","name":"First","url":"https://example.com/a","votes":10},
              {"stationuuid":"same","name":"Same Uuid","url":"https://example.com/b","votes":9},
              {"stationuuid":"other","name":"Same Url","url":"https://example.com/a","votes":8},
              {"stationuuid":"","name":"No Uuid One","url":"https://example.com/c"},
              {"stationuuid":"","name":"No Uuid Two","url":"https://example.com/d"}
            ]
            """.trimIndent(),
        )
        // First (highest-voted) row wins; blank uuids still dedupe by URL only.
        assertEquals(
            listOf("First", "No Uuid One", "No Uuid Two"),
            stations.map { it.name },
        )
    }

    @Test
    fun parseDefaultsMissingFieldsAndDropsHttpFavicon() {
        val stations = RadioBrowser.parse(
            """
            [{"name":"Bare","url":"https://example.com/a",
              "favicon":"http://example.com/icon.png",
              "bitrate":-5,"votes":-1}]
            """.trimIndent(),
        )
        val station = stations.single()
        assertEquals("", station.uuid)
        assertEquals("", station.country)
        assertEquals("", station.tags)
        assertEquals("", station.language)
        assertEquals("", station.codec)
        assertNull(station.favicon)
        assertEquals(0, station.bitrate)
        assertEquals(0, station.votes)
    }

    @Test
    fun parseMalformedJsonIsEmptyNotCrash() {
        assertTrue(RadioBrowser.parse("").isEmpty())
        assertTrue(RadioBrowser.parse("not json").isEmpty())
        assertTrue(RadioBrowser.parse("{}").isEmpty())
        assertTrue(RadioBrowser.parse("[]").isEmpty())
        assertTrue(RadioBrowser.parse("[1, \"x\", null]").isEmpty())
    }

    // ---- AmbientMixer pure logic ----

    @Test
    fun clampVolumeBoundsAndNaN() {
        assertEquals(0f, AmbientSynth.clampVolume(-0.5f), 0f)
        assertEquals(0f, AmbientSynth.clampVolume(0f), 0f)
        assertEquals(0.4f, AmbientSynth.clampVolume(0.4f), 0f)
        assertEquals(1f, AmbientSynth.clampVolume(1f), 0f)
        assertEquals(1f, AmbientSynth.clampVolume(2.5f), 0f)
        assertEquals(0f, AmbientSynth.clampVolume(Float.NaN), 0f)
    }

    @Test
    fun mixerStartsSilentAndZeroVolumeStaysSilent() {
        val mixer = AmbientMixer()
        for (sound in AmbientSound.entries) {
            assertEquals(0f, mixer.volume(sound), 0f)
            assertFalse(mixer.isPlaying(sound))
        }
        mixer.setVolume(AmbientSound.RAIN, 0f)
        mixer.setVolume(AmbientSound.WIND, -3f)
        mixer.setVolume(AmbientSound.FIRE, Float.NaN)
        assertEquals(0f, mixer.volume(AmbientSound.RAIN), 0f)
        assertEquals(0f, mixer.volume(AmbientSound.WIND), 0f)
        assertEquals(0f, mixer.volume(AmbientSound.FIRE), 0f)
        assertFalse(mixer.isPlaying(AmbientSound.RAIN))
    }

    @Test
    fun stopAllAndIdleFadeAreSafe() {
        val mixer = AmbientMixer()
        mixer.stopAll()
        mixer.fadeOutAndStop(0)
        mixer.fadeOutAndStop()
        for (sound in AmbientSound.entries) {
            assertEquals(0f, mixer.volume(sound), 0f)
            assertFalse(mixer.isPlaying(sound))
        }
    }

    @Test
    fun fadeFactorEndpointsAndMonotonic() {
        assertEquals(1f, AmbientSynth.fadeFactor(0, 3000), 0f)
        assertEquals(0f, AmbientSynth.fadeFactor(3000, 3000), 0f)
        assertEquals(0f, AmbientSynth.fadeFactor(9000, 3000), 0f)
        assertEquals(0f, AmbientSynth.fadeFactor(100, 0), 0f)
        var previous = 1f
        for (elapsed in 0..3000 step 250) {
            val factor = AmbientSynth.fadeFactor(elapsed.toLong(), 3000)
            assertTrue(factor in 0f..1f)
            assertTrue(factor <= previous)
            previous = factor
        }
        // Smoothstep midpoint is exactly half.
        assertEquals(0.5f, AmbientSynth.fadeFactor(1500, 3000), 0.001f)
    }

    // ---- AmbientSynth loops ----

    @Test
    fun everyLoopIsFourSecondsAudibleAndBelowClipping() {
        for (sound in AmbientSound.entries) {
            val loop = AmbientSynth.generateLoop(sound)
            assertEquals(sound.name, AmbientSynth.LOOP_FRAMES, loop.size)
            assertEquals(22_050 * 4, loop.size)
            val peak = loop.maxOf { abs(it.toInt()) }
            assertTrue("$sound peak $peak", peak > Short.MAX_VALUE * 0.4)
            assertTrue("$sound peak $peak", peak <= Short.MAX_VALUE * 0.9)
            val rms = AmbientSynth.rms(loop)
            assertTrue("$sound rms $rms", rms > 0.03f)
            assertTrue("$sound rms $rms", rms < 0.6f)
        }
    }

    @Test
    fun loopsAreDeterministicAndDistinct() {
        assertArrayEquals(
            AmbientSynth.generateLoop(AmbientSound.RAIN),
            AmbientSynth.generateLoop(AmbientSound.RAIN),
        )
        val rain = AmbientSynth.generateLoop(AmbientSound.RAIN)
        val wind = AmbientSynth.generateLoop(AmbientSound.WIND)
        assertTrue(rain.indices.any { rain[it] != wind[it] })
    }

    @Test
    fun brownNoiseIsFarSmootherThanWhite() {
        fun meanStep(loop: ShortArray): Double {
            var sum = 0L
            for (i in 1 until loop.size) {
                sum += abs(loop[i].toInt() - loop[i - 1].toInt())
            }
            return sum.toDouble() / (loop.size - 1)
        }
        val white = meanStep(AmbientSynth.generateLoop(AmbientSound.WHITE_NOISE))
        val brown = meanStep(AmbientSynth.generateLoop(AmbientSound.BROWN_NOISE))
        assertTrue("white $white brown $brown", brown < white / 4)
    }

    @Test
    fun slowLoopsHaveNoSeamClick() {
        // Filtered, slow sounds must flow from last sample back
        // to first without a jump (the crossfaded seam).
        for (sound in listOf(
            AmbientSound.BROWN_NOISE,
            AmbientSound.THUNDER,
            AmbientSound.WIND,
        )) {
            val loop = AmbientSynth.generateLoop(sound)
            val jump = abs(loop.first().toInt() - loop.last().toInt())
            assertTrue("$sound seam jump $jump", jump < 3_000)
        }
    }
}
