package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiIndexEntry
import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.data.BackupPrivacyMerge
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Default100Candidate
import com.offerpk.musicdownloader.data.Default100Catalog
import com.offerpk.musicdownloader.data.Default100Policy
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import com.offerpk.musicdownloader.playback.RadioBrowser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.80 asal gaps: privacy, identity, duration, flood, canonical. */
class AsalGapsV380Test {

    @Test
    fun restorePrivacyNeverLessRestrictive() {
        // Phone OFF + backup ON stays OFF (all AI switches).
        for (field in listOf(
            "aiDailySongsEnabled", "aiPodcastAutoNetworkEnabled",
            "aiIndexAutoNetworkEnabled",
        )) {
            assertEquals(
                false,
                BackupPrivacyMerge.effective(field, false, true),
            )
            assertEquals(
                true,
                BackupPrivacyMerge.effective(field, true, true),
            )
            // Fresh phone default ON, backup OFF wins.
            assertEquals(
                false,
                BackupPrivacyMerge.effective(field, true, false),
            )
        }
        // Wi-Fi guard: phone ON + backup OFF stays ON.
        assertEquals(
            true,
            BackupPrivacyMerge.effective(
                "aiDailyWifiOnly", true, false,
            ),
        )
        assertEquals(
            false,
            BackupPrivacyMerge.effective(
                "aiDailyWifiOnly", false, false,
            ),
        )
        // Absent backup field leaves phone alone.
        assertNull(
            BackupPrivacyMerge.effective(
                "aiDailySongsEnabled", false, null,
            ),
        )
    }

    @Test
    fun radioSanitizeAndUnionRestore() {
        val raw = """[
          {"uuid":"a","name":"Good","url":"https://example.com/s","bitrate":99999,"votes":-5},
          {"uuid":"b","name":"Creds","url":"https://user:pass@example.com/s"},
          {"uuid":"c","name":"NoHost","url":"https:///path"},
          {"uuid":"d","name":"Http","url":"http://example.com/s"}
        ]"""
        val decoded = RadioBrowser.decodeStations(raw)
        assertEquals(listOf("Good"), decoded.map { it.name })
        assertEquals(1000, decoded[0].bitrate)
        assertEquals(0, decoded[0].votes)
        // Union: phone station survives restore.
        val phone = RadioBrowser.encodeStations(decoded)
        val backup = RadioBrowser.encodeStations(
            RadioBrowser.decodeStations(
                """[{"uuid":"z","name":"Other","url":"https://example.org/s"}]""",
            ),
        )
        val merged = RadioBrowser.decodeStations(
            BackupPrivacyMerge.effective(
                "radioFavourites", phone, backup,
            ) as String,
        )
        assertEquals(
            setOf("Good", "Other"), merged.map { it.name }.toSet(),
        )
    }

    @Test
    fun aiIndexIdentityNormalizedAndLegacyHonoured() {
        val a = AiIndexEntry.keyOf(
            "Gehra  Hua!", "Arijit Singh feat. Someone",
            ContentCategory.SONGS,
        )
        val b = AiIndexEntry.keyOf(
            "gehra hua", "arijit singh", ContentCategory.SONGS,
        )
        assertEquals(a, b)
        // Category still separates identity.
        assertFalse(
            a == AiIndexEntry.keyOf(
                "gehra hua", "arijit singh", ContentCategory.NAAT,
            ),
        )
        val entry = AiIndexEntry(
            "Gehra Hua", "Arijit Singh", "gehra hua arijit",
            ContentCategory.SONGS, 10, "2026-12-26",
        )
        val legacy = AiIndexEntry.legacyKeyOf(
            entry.name, entry.artist, entry.category,
        )
        assertTrue(AiIndexPolicy.isDeleted(entry, setOf(legacy)))
        assertTrue(
            AiIndexPolicy.isDeleted(entry, setOf(entry.key)),
        )
        assertFalse(AiIndexPolicy.isDeleted(entry, emptySet()))
    }

    @Test
    fun aiIndexParseCap() {
        val rows = (1..5000).joinToString(",") {
            """{"name":"Song $it","artist":"Artist","source":"song $it","category":"SONGS","score":1,"date":"2026-01-01"}"""
        }
        val parsed = AiIndexPolicy.parse("""{"entries":[$rows]}""")
        assertTrue(parsed.size <= 2000)
    }

    @Test
    fun default100DurationGate() {
        val entry = Default100Catalog.entries.first()
        fun cand(id: String, dur: Long) = Default100Candidate(
            id, entry.title + " Official Audio", entry.artist, dur,
        )
        // Teaser and jukebox refused.
        assertNull(
            Default100Policy.pickBestMatch(
                entry, listOf(cand("teaser00001", 31)),
            ),
        )
        assertNull(
            Default100Policy.pickBestMatch(
                entry, listOf(cand("jukebox0001", 3600)),
            ),
        )
        // Known song length beats unknown.
        val picked = Default100Policy.pickBestMatch(
            entry,
            listOf(cand("unknown0001", 0), cand("known000001", 240)),
        )
        assertEquals("known000001", picked?.videoId)
        // Unknown only still picks (no sudden NO_MATCH).
        assertEquals(
            "unknown0001",
            Default100Policy.pickBestMatch(
                entry, listOf(cand("unknown0001", -5)),
            )?.videoId,
        )
        // Library clip does not claim; real song does.
        fun song(id: String, dur: Long) = Song(
            videoId = id, title = entry.title,
            uploader = entry.artist, durationSec = dur,
            filePath = "/tmp/$id.mp3", thumbnailPath = null,
        )
        assertNull(
            Default100Policy.libraryMatch(
                entry, listOf(song("clip0000001", 30)),
            ),
        )
        assertEquals(
            "real0000001",
            Default100Policy.libraryMatch(
                entry, listOf(song("real0000001", 240)),
            )?.videoId,
        )
    }

    @Test
    fun podcastAutoFloodCaps() {
        val ids = (1..20).map { "ep$it" }
        assertEquals(
            setOf("ep1", "ep2", "ep3"),
            PodcastSubscriptionPlanner.autoQueueIds(ids, 0),
        )
        // Global cap: 9 active -> only 1 more.
        assertEquals(
            setOf("ep1"),
            PodcastSubscriptionPlanner.autoQueueIds(ids, 9),
        )
        assertTrue(
            PodcastSubscriptionPlanner.autoQueueIds(ids, 10)
                .isEmpty(),
        )
    }

    @Test
    fun podcastCanonicalUrl() {
        val p = PodcastSubscriptionPlanner
        assertEquals(
            "https://www.youtube.com/@someshow/videos",
            p.normalizeSubscriptionUrl("@SomeShow"),
        )
        assertEquals(
            "https://www.youtube.com/@someshow/videos",
            p.normalizeSubscriptionUrl(
                "HTTPS://WWW.YOUTUBE.COM/@SOMESHOW/videos",
            ),
        )
        // Playlist id case preserved, fragment dropped.
        assertEquals(
            "https://www.youtube.com/playlist?list=PLabcDEF1234",
            p.normalizeSubscriptionUrl(
                "https://www.youtube.com/playlist" +
                    "?list=PLabcDEF1234#frag",
            ),
        )
        // Radio mix and non-videos tab refused.
        assertNull(
            p.normalizeSubscriptionUrl(
                "https://www.youtube.com/playlist?list=RDabc1234567",
            ),
        )
        assertNull(
            p.normalizeSubscriptionUrl(
                "https://www.youtube.com/@SomeShow/podcasts",
            ),
        )
        // Case variants are one subscription.
        val one = p.subscribe(emptyList(), "@SomeShow", 1L)
        val two = p.subscribe(one, "@someshow", 2L)
        assertEquals(1, two.size)
    }

    @Test
    fun cloudBackupRulesExcludeTaste() {
        fun find(relative: String): File {
            var dir: File? = File(".").absoluteFile
            repeat(10) {
                val base = dir ?: return@repeat
                for (c in listOf(
                    File(base, relative), File(base, "app/$relative"),
                )) {
                    if (c.isFile) return c
                }
                dir = base.parentFile
            }
            error("not found $relative")
        }
        val rules = find(
            "src/main/res/xml/data_extraction_rules.xml",
        ).readText()
        assertTrue(rules.contains("<cloud-backup>"))
        for (domain in listOf("database", "file", "sharedpref")) {
            assertTrue(
                domain,
                rules.contains(
                    "<exclude domain=\"$domain\"",
                ),
            )
        }
        // Device transfer still carries the library.
        assertTrue(rules.contains("<device-transfer>"))
        val manifest = find("src/main/AndroidManifest.xml")
            .readText()
        assertTrue(manifest.contains("dataExtractionRules"))
        assertTrue(manifest.contains("fullBackupContent"))
    }
}
