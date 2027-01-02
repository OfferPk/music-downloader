package com.offerpk.musicdownloader.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.46 Slice A: podcast categories — enum, additive
 * codec, local classifier, add-path hook, interest
 * and show-inherit. Category is podcast-internal
 * only; playback stays PODCAST and Songs / Naat /
 * Qawwali never mix.
 */
class PodcastCategoryV446SliceATest {

    private fun episode(
        id: String = "abc12345678",
        title: String = "Episode $id",
        show: String = "Show A",
        durationMs: Long = 3_600_000L,
        positionMs: Long = 0L,
        played: Boolean = false,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        addedAtMs: Long = 1_000L,
        category: PodcastCategory? = null,
        source: PodcastCategorySource =
            PodcastCategorySource.NONE,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        show = show,
        durationMs = durationMs,
        positionMs = positionMs,
        played = played,
        status = status,
        addedAtMs = addedAtMs,
        category = category,
        categorySource = source,
    )

    // --- Core 1: enum contract ---

    @Test
    fun sixCategoriesAndFourSources() {
        assertEquals(
            listOf(
                "MUSIC", "PODCAST", "ISP",
                "BUSINESS", "NEWS", "OTHERS",
            ),
            PodcastCategory.entries.map { it.name },
        )
        assertEquals(
            listOf("NONE", "LOCAL", "GEMINI", "MANUAL"),
            PodcastCategorySource.entries.map { it.name },
        )
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategory.fromStored(" isp "),
        )
        assertNull(PodcastCategory.fromStored("SONGS"))
        assertNull(PodcastCategory.fromStored(null))
        assertEquals(
            PodcastCategorySource.NONE,
            PodcastCategorySource.fromStored("bogus"),
        )
    }

    // --- Core 2: codec fields 18/19 ---

    @Test
    fun codecRoundTripsCategoryAndSource() {
        for (category in PodcastCategory.entries) {
            for (source in PodcastCategorySource.entries) {
                val original = episode(
                    category = category,
                    source = source,
                )
                val decoded = PodcastEpisodeStoreCodec
                    .decode(
                        PodcastEpisodeStoreCodec
                            .encode(listOf(original)),
                    ).single()
                assertEquals(category, decoded.category)
                assertEquals(source, decoded.categorySource)
                assertEquals(original.id, decoded.id)
                assertEquals(original.title, decoded.title)
            }
        }
        val unclassified = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(
                listOf(episode()),
            ),
        ).single()
        assertNull(unclassified.category)
        assertEquals(
            PodcastCategorySource.NONE,
            unclassified.categorySource,
        )
    }

    @Test
    fun legacyRowsDecodeNullNoneAndSurvive() {
        // 11-field row (pre-v2.84) and 17-field row
        // (v4.45): neither has fields 18/19.
        val base = listOf(
            "abc12345678",
            "https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3Dabc12345678",
            "Old+episode", "Old+show", "3600000",
            "600000", "false", "NOT_DOWNLOADED", "",
            "0", "1000",
        )
        val v445 = base + listOf(
            "false", "", "false", "false", "false",
            "true",
        )
        for (row in listOf(base, v445)) {
            val decoded = PodcastEpisodeStoreCodec
                .decode(row.joinToString("\t")).single()
            assertEquals("abc12345678", decoded.id)
            assertEquals("Old episode", decoded.title)
            assertEquals(600_000L, decoded.positionMs)
            assertNull(decoded.category)
            assertEquals(
                PodcastCategorySource.NONE,
                decoded.categorySource,
            )
        }
        // The v4.45 forced-Wi-Fi field still reads.
        val decoded445 = PodcastEpisodeStoreCodec
            .decode(v445.joinToString("\t")).single()
        assertTrue(decoded445.forcedWifiOnly)
    }

    @Test
    fun unknownStoredCategoryDecodesNullNoneRowKept() {
        val encoded = PodcastEpisodeStoreCodec.encode(
            listOf(
                episode(
                    category = PodcastCategory.ISP,
                    source = PodcastCategorySource.MANUAL,
                ),
            ),
        )
        val fields = encoded.split("\t").toMutableList()
        // v4.50 Core 5: field 20 is userDeleted;
        // v4.61 slice C appended field 22 (cleaned
        // description) at the codec end only.
        assertEquals(22, fields.size)
        fields[17] = "SONGS"
        val decoded = PodcastEpisodeStoreCodec
            .decode(fields.joinToString("\t")).single()
        assertEquals("abc12345678", decoded.id)
        assertNull(decoded.category)
        assertEquals(
            PodcastCategorySource.NONE,
            decoded.categorySource,
        )

        // Unknown source, known category: category
        // kept, source falls back to NONE.
        fields[17] = "NEWS"
        fields[18] = "WHATEVER"
        val kept = PodcastEpisodeStoreCodec
            .decode(fields.joinToString("\t")).single()
        assertEquals(PodcastCategory.NEWS, kept.category)
        assertEquals(
            PodcastCategorySource.NONE,
            kept.categorySource,
        )

        // Blank category with a claimed MANUAL source
        // normalizes to null/NONE.
        fields[17] = ""
        fields[18] = "MANUAL"
        val blank = PodcastEpisodeStoreCodec
            .decode(fields.joinToString("\t")).single()
        assertNull(blank.category)
        assertEquals(
            PodcastCategorySource.NONE,
            blank.categorySource,
        )
    }

    // --- Core 3: local classifier ---

    @Test
    fun classifierIspFieldFirstEnglishRomanUrdu() {
        val isp = PodcastCategory.ISP
        assertEquals(
            isp,
            PodcastCategoryClassifier.classify(
                "Fiber internet billing aur router masla",
                "Tech Talk",
            ),
        )
        assertEquals(
            isp,
            PodcastCategoryClassifier.classify(
                "OLT aur MikroTik setup, net package upgrade",
                "",
            ),
        )
        assertEquals(
            isp,
            PodcastCategoryClassifier.classify(
                "Wifi masla, net band ho gaya",
                "",
            ),
        )
        assertEquals(
            isp,
            PodcastCategoryClassifier.classify(
                "انٹرنیٹ اور فائبر کی باتیں",
                "",
            ),
        )
        // ISP beats Business/News/Podcast words in the
        // same title — Chief's field is strongest.
        assertEquals(
            isp,
            PodcastCategoryClassifier.classify(
                "Business podcast: broadband billing news",
                "Business Show",
            ),
        )
        // Show name alone can classify.
        assertEquals(
            isp,
            PodcastCategoryClassifier.classify(
                "Episode 12",
                "ISP Wala Show",
            ),
        )
    }

    @Test
    fun classifierBusinessNewsMusicPodcastOthers() {
        assertEquals(
            PodcastCategory.BUSINESS,
            PodcastCategoryClassifier.classify(
                "Karobar mein paisa kaise lagayen",
                "",
            ),
        )
        assertEquals(
            PodcastCategory.BUSINESS,
            PodcastCategoryClassifier.classify(
                "کاروبار اور منافع کی گفتگو",
                "",
            ),
        )
        assertEquals(
            PodcastCategory.NEWS,
            PodcastCategoryClassifier.classify(
                "Aaj ki taza khabren, headlines",
                "",
            ),
        )
        assertEquals(
            PodcastCategory.NEWS,
            PodcastCategoryClassifier.classify(
                "آج کی تازہ خبریں",
                "",
            ),
        )
        assertEquals(
            PodcastCategory.MUSIC,
            PodcastCategoryClassifier.classify(
                "Purane gaane aur dhun ki kahani",
                "",
            ),
        )
        assertEquals(
            PodcastCategory.MUSIC,
            PodcastCategoryClassifier.classify(
                "موسیقی کی دنیا",
                "",
            ),
        )
        assertEquals(
            PodcastCategory.PODCAST,
            PodcastCategoryClassifier.classify(
                "Podcast interview, mehmaan se guftagu",
                "",
            ),
        )
        assertEquals(
            PodcastCategory.PODCAST,
            PodcastCategoryClassifier.classify(
                "مہمان سے گفتگو، قسط نمبر تین",
                "",
            ),
        )
        assertEquals(
            PodcastCategory.OTHERS,
            PodcastCategoryClassifier.classify(
                "Random vlog, gaon ki sair",
                "Daily Life",
            ),
        )
        assertEquals(
            PodcastCategory.OTHERS,
            PodcastCategoryClassifier.classify("", ""),
        )
    }

    @Test
    fun classifierWordBoundaryNoSubstringFalseFire() {
        // "song" inside "songwriter", "business"
        // inside "businessman", "net" inside
        // "networking" must not fire.
        assertEquals(
            PodcastCategory.OTHERS,
            PodcastCategoryClassifier.classify(
                "Songwriter ki kahani",
                "",
            ),
        )
        assertEquals(
            PodcastCategory.OTHERS,
            PodcastCategoryClassifier.classify(
                "Businessman of the year",
                "",
            ),
        )
        assertEquals(
            PodcastCategory.OTHERS,
            PodcastCategoryClassifier.classify(
                "Networking event highlights",
                "",
            ),
        )
    }

    // --- Core 4: add-path hook ---

    @Test
    fun withLocalCategoryOnlyWhenUnset() {
        val fresh = PodcastCategoryClassifier
            .withLocalCategory(
                episode(title = "Router aur fiber setup"),
            )
        assertEquals(PodcastCategory.ISP, fresh.category)
        assertEquals(
            PodcastCategorySource.LOCAL,
            fresh.categorySource,
        )

        for (source in listOf(
            PodcastCategorySource.MANUAL,
            PodcastCategorySource.GEMINI,
            PodcastCategorySource.LOCAL,
        )) {
            val kept = PodcastCategoryClassifier
                .withLocalCategory(
                    episode(
                        title = "Router aur fiber setup",
                        category = PodcastCategory.NEWS,
                        source = source,
                    ),
                )
            assertEquals(PodcastCategory.NEWS, kept.category)
            assertEquals(source, kept.categorySource)
        }

        // Blank link-only row stays unclassified, not
        // a guessed OTHERS.
        val blank = PodcastCategoryClassifier
            .withLocalCategory(
                episode(title = "", show = ""),
            )
        assertNull(blank.category)
        assertEquals(
            PodcastCategorySource.NONE,
            blank.categorySource,
        )
    }

    @Test
    fun upsertClassifiesNewAndRefreshNeverOverwrites() {
        // Subscription-style new entry.
        val added = PodcastEpisodePlanner.upsert(
            emptyList(),
            episode(
                title = "Naya net package, billing samjhaya",
                show = "Fiber Show",
            ),
        ).single()
        assertEquals(PodcastCategory.ISP, added.category)
        assertEquals(
            PodcastCategorySource.LOCAL,
            added.categorySource,
        )

        // Pasted link first (blank), title on refresh.
        val blankAdded = PodcastEpisodePlanner.upsert(
            emptyList(),
            episode(title = "", show = ""),
        ).single()
        assertNull(blankAdded.category)
        val refreshed = PodcastEpisodePlanner.upsert(
            listOf(blankAdded),
            episode(
                title = "Karobar ki baatein",
                show = "Business Adda",
            ),
        ).single()
        assertEquals(
            PodcastCategory.BUSINESS,
            refreshed.category,
        )
        assertEquals(
            PodcastCategorySource.LOCAL,
            refreshed.categorySource,
        )

        // Manual and Gemini survive a refresh whose
        // title screams another category.
        for (source in listOf(
            PodcastCategorySource.MANUAL,
            PodcastCategorySource.GEMINI,
        )) {
            val existing = episode(
                title = "Old title",
                category = PodcastCategory.NEWS,
                source = source,
                positionMs = 123_000L,
            )
            val after = PodcastEpisodePlanner.upsert(
                listOf(existing),
                episode(
                    title = "Fiber router billing special",
                    show = "ISP Show",
                ),
            ).single()
            assertEquals(PodcastCategory.NEWS, after.category)
            assertEquals(source, after.categorySource)
            assertEquals(123_000L, after.positionMs)
        }

        // Unclassified existing adopts an incoming
        // category instead of re-guessing.
        val adopted = PodcastEpisodePlanner.upsert(
            listOf(episode(title = "", show = "")),
            episode(
                title = "Fiber router billing special",
                category = PodcastCategory.MUSIC,
                source = PodcastCategorySource.MANUAL,
            ),
        ).single()
        assertEquals(PodcastCategory.MUSIC, adopted.category)
        assertEquals(
            PodcastCategorySource.MANUAL,
            adopted.categorySource,
        )
    }

    @Test
    fun markDownloadedClassifiesOnlyWhenUnset() {
        val downloading = episode(
            title = "",
            show = "",
            status = PodcastDownloadStatus.DOWNLOADING,
        )
        val landed = PodcastEpisodePlanner.markDownloaded(
            listOf(downloading),
            downloading.id,
            fileName = "podcast-abc12345678.mp3",
            sizeBytes = 1_000L,
            title = "Subah ki khabren",
            show = "News Room",
        ).single()
        assertEquals(PodcastCategory.NEWS, landed.category)
        assertEquals(
            PodcastCategorySource.LOCAL,
            landed.categorySource,
        )

        val manual = downloading.copy(
            category = PodcastCategory.OTHERS,
            categorySource = PodcastCategorySource.MANUAL,
        )
        val kept = PodcastEpisodePlanner.markDownloaded(
            listOf(manual),
            manual.id,
            fileName = "podcast-abc12345678.mp3",
            sizeBytes = 1_000L,
            title = "Subah ki khabren",
            show = "News Room",
        ).single()
        assertEquals(PodcastCategory.OTHERS, kept.category)
        assertEquals(
            PodcastCategorySource.MANUAL,
            kept.categorySource,
        )
    }

    // --- Core 9/10: interest ---

    @Test
    fun listenedMsAndCompletionBonus() {
        assertEquals(
            600_000L,
            PodcastCategoryInterest.listenedMs(
                episode(positionMs = 600_000L),
            ),
        )
        // Played: resume cleared, full duration counts.
        assertEquals(
            3_600_000L,
            PodcastCategoryInterest.listenedMs(
                episode(positionMs = 0L, played = true),
            ),
        )
        assertEquals(
            3_600_000L * 1.25,
            PodcastCategoryInterest.scoreMs(
                episode(played = true),
            ),
            0.001,
        )
        assertEquals(
            600_000L.toDouble(),
            PodcastCategoryInterest.scoreMs(
                episode(positionMs = 600_000L),
            ),
            0.001,
        )
    }

    @Test
    fun weightsPercentsTopAndNoListeningTruth() {
        val none = listOf(
            episode(category = PodcastCategory.ISP),
            episode(
                id = "def12345678",
                category = PodcastCategory.NEWS,
            ),
        )
        assertTrue(
            PodcastCategoryInterest.weights(none)
                .values.all { it == 0.0 },
        )
        assertTrue(
            PodcastCategoryInterest.percents(none)
                .values.all { it == 0 },
        )
        assertNull(PodcastCategoryInterest.topCategory(none))
        assertEquals(
            1.0,
            PodcastCategoryInterest
                .rankBoost(PodcastCategory.ISP, none),
            0.0001,
        )

        val listened = listOf(
            episode(
                category = PodcastCategory.ISP,
                played = true,
            ),
            episode(
                id = "def12345678",
                category = PodcastCategory.NEWS,
                positionMs = 600_000L,
            ),
            // Unclassified listening never inflates
            // OTHERS.
            episode(
                id = "ghi12345678",
                category = null,
                played = true,
            ),
        )
        val weights = PodcastCategoryInterest
            .weights(listened)
        assertEquals(1.0, weights.values.sum(), 0.0001)
        assertTrue(
            (weights[PodcastCategory.ISP] ?: 0.0) >
                (weights[PodcastCategory.NEWS] ?: 0.0),
        )
        assertEquals(0.0, weights[PodcastCategory.OTHERS])
        val percents = PodcastCategoryInterest
            .percents(listened)
        assertEquals(100, percents.values.sum())
        assertTrue(
            (percents[PodcastCategory.ISP] ?: 0) >
                (percents[PodcastCategory.NEWS] ?: 0),
        )
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategoryInterest.topCategory(listened),
        )
    }

    @Test
    fun interestEvolvesWithListening() {
        val ispHeavy = listOf(
            episode(
                category = PodcastCategory.ISP,
                played = true,
            ),
            episode(
                id = "def12345678",
                category = PodcastCategory.BUSINESS,
                positionMs = 300_000L,
            ),
        )
        val before = PodcastCategoryInterest
            .weights(ispHeavy)
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategoryInterest.topCategory(ispHeavy),
        )

        // Listening to Business more moves interest:
        // weight and boost rise, ISP's fall, and the
        // top category follows the listening.
        val businessHeavy = ispHeavy + listOf(
            episode(
                id = "ghi12345678",
                category = PodcastCategory.BUSINESS,
                played = true,
            ),
            episode(
                id = "jkl12345678",
                category = PodcastCategory.BUSINESS,
                played = true,
            ),
        )
        val after = PodcastCategoryInterest
            .weights(businessHeavy)
        assertTrue(
            (after[PodcastCategory.BUSINESS] ?: 0.0) >
                (before[PodcastCategory.BUSINESS] ?: 0.0),
        )
        assertTrue(
            (after[PodcastCategory.ISP] ?: 0.0) <
                (before[PodcastCategory.ISP] ?: 0.0),
        )
        assertEquals(
            PodcastCategory.BUSINESS,
            PodcastCategoryInterest
                .topCategory(businessHeavy),
        )
        assertTrue(
            PodcastCategoryInterest.rankBoost(
                PodcastCategory.BUSINESS,
                businessHeavy,
            ) > PodcastCategoryInterest.rankBoost(
                PodcastCategory.BUSINESS,
                ispHeavy,
            ),
        )
    }

    @Test
    fun rankBoostLogScaleNeverHides() {
        assertEquals(
            1.0,
            PodcastCategoryInterest.rankBoost(0.0),
            0.0001,
        )
        assertEquals(
            2.0,
            PodcastCategoryInterest.rankBoost(1.0),
            0.0001,
        )
        val small = PodcastCategoryInterest.rankBoost(0.05)
        val mid = PodcastCategoryInterest.rankBoost(0.5)
        val big = PodcastCategoryInterest.rankBoost(0.95)
        assertTrue(small > 1.0)
        assertTrue(small < mid && mid < big)
        // Log scale: the first slice of interest
        // lifts more than the last slice.
        assertTrue(
            (mid - PodcastCategoryInterest.rankBoost(0.0)) >
                (PodcastCategoryInterest.rankBoost(1.0) - mid),
        )
        // Out-of-range weights clamp, never explode.
        assertEquals(
            1.0,
            PodcastCategoryInterest.rankBoost(-3.0),
            0.0001,
        )
        assertEquals(
            2.0,
            PodcastCategoryInterest.rankBoost(7.0),
            0.0001,
        )
    }

    @Test
    fun allListSortInterestThenNewestNothingHidden() {
        val ispListened = episode(
            id = "isp12345678",
            category = PodcastCategory.ISP,
            played = true,
            addedAtMs = 100L,
        )
        val newsNewer = episode(
            id = "new12345678",
            category = PodcastCategory.NEWS,
            addedAtMs = 9_000L,
        )
        val ispNewer = episode(
            id = "isq12345678",
            category = PodcastCategory.ISP,
            addedAtMs = 5_000L,
        )
        val unclassified = episode(
            id = "unc12345678",
            category = null,
            addedAtMs = 8_000L,
        )
        val sorted = PodcastCategoryInterest.sortedForAll(
            listOf(newsNewer, unclassified, ispListened, ispNewer),
        )
        // Nothing hidden: same rows out as in.
        assertEquals(4, sorted.size)
        // Interest first (ISP), newest ISP first;
        // zero-interest rows after, newest first.
        assertEquals(
            listOf(
                "isq12345678", "isp12345678",
                "new12345678", "unc12345678",
            ),
            sorted.map { it.id },
        )
    }

    // --- Enhancement 1: show inherit ---

    @Test
    fun showInheritMajorityTieAndVotes() {
        val show = "Fiber Adda"
        val majority = listOf(
            episode(
                id = "aaa12345678", show = show,
                category = PodcastCategory.ISP,
                source = PodcastCategorySource.LOCAL,
            ),
            episode(
                id = "bbb12345678", show = " fiber adda ",
                category = PodcastCategory.ISP,
                source = PodcastCategorySource.MANUAL,
            ),
            episode(
                id = "ccc12345678", show = show,
                category = PodcastCategory.NEWS,
                source = PodcastCategorySource.GEMINI,
            ),
        )
        // Manual/Gemini votes count; show match is
        // case/space-insensitive.
        assertEquals(
            PodcastCategory.ISP,
            PodcastCategoryInherit
                .suggestedCategory(majority, show),
        )

        val tie = listOf(
            episode(
                id = "aaa12345678", show = show,
                category = PodcastCategory.ISP,
            ),
            episode(
                id = "bbb12345678", show = show,
                category = PodcastCategory.NEWS,
            ),
        )
        assertNull(
            PodcastCategoryInherit
                .suggestedCategory(tie, show),
        )

        // Plurality without strict majority: no guess.
        val plurality = tie + listOf(
            episode(
                id = "ccc12345678", show = show,
                category = PodcastCategory.ISP,
            ),
            episode(
                id = "ddd12345678", show = show,
                category = PodcastCategory.MUSIC,
            ),
        )
        assertNull(
            PodcastCategoryInherit
                .suggestedCategory(plurality, show),
        )

        // Blank show / unknown show / self excluded.
        assertNull(
            PodcastCategoryInherit
                .suggestedCategory(majority, "  "),
        )
        assertNull(
            PodcastCategoryInherit
                .suggestedCategory(majority, "Other Show"),
        )
        val self = episode(
            id = "aaa12345678", show = show,
            category = PodcastCategory.ISP,
        )
        assertNull(
            PodcastCategoryInherit
                .suggestedFor(self, listOf(self)),
        )
    }

    // --- Interest privacy: never in backup ---

    @Test
    fun interestNeverEntersBackupExport() {
        // Episodes themselves are not exported today
        // (only subscriptions/settings travel), and
        // interest/weights must never join them.
        for (name in listOf(
            "BackupExport.kt",
            "BackupRestore.kt",
            "AutoBackup.kt",
            "EncryptedBackup.kt",
        )) {
            val text = src(
                "src/main/java/com/offerpk/" +
                    "musicdownloader/data/$name",
            )
            assertTrue(
                "$name must not carry category interest",
                !text.contains("PodcastCategoryInterest") &&
                    !text.contains("rankBoost") &&
                    !text.contains("categorySource"),
            )
        }
    }

    private fun src(relative: String): String {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, relative),
                File(base, "app/$relative"),
            )) {
                if (candidate.isFile) {
                    return candidate.readText()
                }
            }
            dir = base.parentFile
        }
        error("not found $relative")
    }
}
