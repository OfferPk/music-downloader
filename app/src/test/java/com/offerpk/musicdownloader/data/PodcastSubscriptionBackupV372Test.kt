package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Podcast subscription backup (v3.72): subscriptions finally
 * travel in the backup (only podcast language settings did
 * before), as canonical URL + toggles only — no show title, no
 * seen episode id, no token-bearing URL — and older backups
 * parse exactly as before with the phone's list untouched.
 */
class PodcastSubscriptionBackupV372Test {

    private fun data(
        subs: List<BackupPodcastSubscription>?,
    ) = BackupData(
        version = BackupFormat.VERSION,
        exportedAt = 7L,
        songs = emptyList(),
        libraries = emptyList(),
        podcastSubscriptions = subs,
    )

    @Test fun roundTripKeepsUrlAndToggles() {
        val subs = listOf(
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@someshow/videos",
                autoDownload = true,
                autoWifiOnly = false,
                addedAtMs = 123L,
            ),
            BackupPodcastSubscription(
                url = "https://www.youtube.com/playlist?list=PLabc1234567",
            ),
        )
        val parsed = BackupFormat.parse(
            BackupFormat.toJson(data(subs)),
        )
        assertEquals(subs, parsed.podcastSubscriptions)
    }

    @Test fun absentInOldBackupParsesAsNull() {
        val old = """{"version":2,"exportedAt":1,"songs":[],""" +
            """"libraries":[]}"""
        assertNull(BackupFormat.parse(old).podcastSubscriptions)
        // And a new export with nothing to report omits the key,
        // so "not carried" stays distinct from "carried none".
        val json = BackupFormat.toJson(data(null))
        assertFalse(json.contains("podcastSubscriptions"))
        val empty = BackupFormat.parse(
            BackupFormat.toJson(data(emptyList())),
        )
        assertEquals(
            emptyList<BackupPodcastSubscription>(),
            empty.podcastSubscriptions,
        )
    }

    @Test fun exportNeverCarriesTitleSeenIdsOrTokens() {
        // Even a hand-built row with a tracking/token query is
        // canonicalised on the way out; only url/toggles remain.
        val json = BackupFormat.toJson(
            data(
                listOf(
                    BackupPodcastSubscription(
                        url = "https://www.youtube.com/@SomeShow" +
                            "?si=SECRETTOKEN",
                        autoDownload = true,
                    ),
                ),
            ),
        )
        assertFalse(json.contains("SECRETTOKEN"))
        assertFalse(json.contains("title"))
        assertFalse(json.contains("seen"))
        assertTrue(
            json.contains(
                "https://www.youtube.com/@someshow/videos",
            ),
        )
    }

    @Test fun parseDropsInvalidDuplicatesAndForeignKeys() {
        val json = """
            {"version":2,"exportedAt":1,"songs":[],"libraries":[],
             "podcastSubscriptions":[
               {"url":"https://www.youtube.com/@SomeShow",
                "autoDownload":true,"title":"Private Show",
                "seenIds":["ep1","ep2"]},
               {"url":"https://www.youtube.com/@someshow/videos"},
               {"url":"https://example.com/feed.xml"},
               {"url":"not a url"},
               {"autoDownload":true}
             ]}
        """.trimIndent()
        val parsed = BackupFormat.parse(json)
        assertEquals(1, parsed.podcastSubscriptions?.size)
        val only = parsed.podcastSubscriptions!!.single()
        assertEquals(
            "https://www.youtube.com/@someshow/videos",
            only.url,
        )
        assertFalse(only.autoDownload) // v4.44 restrictive duplicate merge: auto AND
        assertTrue(only.autoWifiOnly)
    }

    @Test fun mergeIsAddOnlyAndIdempotent() {
        val existing = setOf(
            "https://www.youtube.com/@someshow/videos",
        )
        val backup = listOf(
            // Already on the phone: never overwritten.
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@SomeShow",
                autoDownload = true,
            ),
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@OtherShow",
            ),
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@othershow/videos",
            ),
        )
        val toAdd = podcastSubscriptionsToAdd(existing, backup)
        assertEquals(1, toAdd.size)
        assertEquals(
            "https://www.youtube.com/@othershow/videos",
            toAdd.single().url,
        )
        // Re-importing the same backup adds zero.
        assertTrue(
            podcastSubscriptionsToAdd(
                existing + toAdd.map { it.url },
                backup,
            ).isEmpty(),
        )
    }

    @Test fun capHoldsAgainstHandEditedFlood() {
        val flood = (1..600).map { index ->
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@Show$index",
            )
        }
        assertEquals(
            MAX_BACKUP_PODCAST_SUBSCRIPTIONS,
            podcastSubscriptionsToAdd(emptySet(), flood).size,
        )
    }
}
