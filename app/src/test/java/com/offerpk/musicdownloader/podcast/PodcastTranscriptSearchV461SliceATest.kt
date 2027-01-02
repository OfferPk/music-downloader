package com.offerpk.musicdownloader.podcast

import com.offerpk.musicdownloader.data.BackupData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v4.61 slice A: podcast transcript search + jump.
 * Real captions only — the search runs on this phone
 * over the caption sentences Podcast Urdu already
 * fetches; no captions means no transcript, never an
 * invented one. Nothing reaches backup or Gemini, and
 * key/taste/history stay untouched.
 */
class PodcastTranscriptSearchV461SliceATest {

    private fun sentences() = listOf(
        CaptionSentence(
            0L, 4_000L,
            "Welcome back to the show, friends.",
        ),
        CaptionSentence(
            4_000L, 9_000L,
            "Today we talk about solar panels and " +
                "batteries.",
        ),
        CaptionSentence(
            9_000L, 15_000L,
            "The solar panel price fell again this " +
                "month.",
        ),
        CaptionSentence(
            15_000L, 20_000L,
            "That is all for today.",
        ),
    )

    @Test
    fun `phrase search finds real lines in time order`() {
        val result = PodcastTranscriptSearch.search(
            sentences(), "solar panel",
        )
        assertEquals(2, result.totalMatches)
        assertEquals(2, result.hits.size)
        assertFalse(result.truncated)
        assertEquals(
            listOf(1, 2),
            result.hits.map { it.sentenceIndex },
        )
        // Sentence starts are the real caption starts;
        // jump targets land inside each real span,
        // near the matched words.
        assertEquals(
            listOf(4_000L, 9_000L),
            result.hits.map { it.sentenceStartMs },
        )
        assertTrue(
            result.hits.all {
                it.startMs in it.sentenceStartMs..it.endMs
            },
        )
        assertTrue(result.hits.first().startMs > 4_000L)
        // Highlight span is the matched words themselves.
        val first = result.hits.first()
        assertEquals(
            "solar panel",
            first.text.substring(
                first.matchStart, first.matchEnd,
            ),
        )
    }

    @Test
    fun `case and punctuation do not hide a match`() {
        val result = PodcastTranscriptSearch.search(
            sentences(), "  SOLAR,   Panels! ",
        )
        assertEquals(1, result.totalMatches)
        val hit = result.hits.single()
        assertEquals(4_000L, hit.sentenceStartMs)
        assertTrue(hit.startMs in 4_000L..9_000L)
        assertEquals(
            "solar panels",
            hit.text.substring(hit.matchStart, hit.matchEnd),
        )
    }

    @Test
    fun `urdu letter variants meet across keyboards`() {
        // Caption typed with Arabic ي ك ه, query typed
        // with Urdu ی ک ہ — same words, must match.
        val caption = "يه كتاب هے"
        val query = "یہ کتاب ہے"
        val result = PodcastTranscriptSearch.search(
            listOf(CaptionSentence(60_000L, 64_000L, caption)),
            query,
        )
        assertEquals(1, result.totalMatches)
        val hit = result.hits.single()
        assertEquals(60_000L, hit.sentenceStartMs)
        assertEquals(60_000L, hit.startMs)
        assertEquals(
            caption,
            hit.text.substring(hit.matchStart, hit.matchEnd),
        )
    }

    @Test
    fun `diacritics and tatweel do not hide a match`() {
        val withMarks = "کِتــاب پڑھیں"
        val result = PodcastTranscriptSearch.search(
            listOf(
                CaptionSentence(1_000L, 3_000L, withMarks),
            ),
            "کتاب",
        )
        assertEquals(1, result.totalMatches)
        val hit = result.hits.single()
        assertEquals(
            "کِتــاب",
            hit.text.substring(hit.matchStart, hit.matchEnd),
        )
    }

    @Test
    fun `blank short and punctuation queries search nothing`() {
        for (query in listOf("", "   ", "a", "!", "۔")) {
            assertFalse(
                "query=$query",
                PodcastTranscriptSearch.searchable(query),
            )
            val result = PodcastTranscriptSearch.search(
                sentences(), query,
            )
            assertEquals(0, result.totalMatches)
            assertTrue(result.hits.isEmpty())
        }
        assertTrue(
            PodcastTranscriptSearch.searchable("ab"),
        )
    }

    @Test
    fun `no match is honest empty never invented`() {
        val result = PodcastTranscriptSearch.search(
            sentences(), "cricket match",
        )
        assertEquals(0, result.totalMatches)
        assertTrue(result.hits.isEmpty())
        // Words present but not as one spoken phrase
        // do not match either.
        val scattered = PodcastTranscriptSearch.search(
            sentences(), "panel solar",
        )
        assertEquals(0, scattered.totalMatches)
    }

    @Test
    fun `cap keeps honest total and earliest hits`() {
        val many = (0 until 150).map { i ->
            CaptionSentence(
                i * 1_000L, i * 1_000L + 900L,
                "line $i says hello world again",
            )
        }
        val result = PodcastTranscriptSearch.search(
            many, "hello world",
        )
        assertEquals(150, result.totalMatches)
        assertEquals(
            PodcastTranscriptSearch.MAX_RESULTS,
            result.hits.size,
        )
        assertTrue(result.truncated)
        assertEquals(
            0L, result.hits.first().sentenceStartMs,
        )
        assertEquals(
            99_000L, result.hits.last().sentenceStartMs,
        )
        assertTrue(
            result.hits.all {
                it.startMs in it.sentenceStartMs..it.endMs
            },
        )
    }

    @Test
    fun `one hit per sentence and broken lines skipped`() {
        val list = listOf(
            CaptionSentence(
                0L, 2_000L, "hello hello hello",
            ),
            CaptionSentence(2_000L, 3_000L, "   "),
            CaptionSentence(-5L, 3_000L, "hello there"),
            CaptionSentence(3_000L, 2_500L, "say hello"),
        )
        val result = PodcastTranscriptSearch.search(
            list, "hello",
        )
        assertEquals(2, result.totalMatches)
        assertEquals(
            listOf(0, 3),
            result.hits.map { it.sentenceIndex },
        )
        // A broken end never jumps backwards.
        assertTrue(
            result.hits.all { it.endMs >= it.startMs },
        )
    }

    @Test
    fun `clean query collapses and caps`() {
        assertEquals(
            "solar panel",
            PodcastTranscriptSearch.cleanQuery(
                "  solar \n  panel  ",
            ),
        )
        val long = "word ".repeat(40)
        assertTrue(
            PodcastTranscriptSearch.cleanQuery(long)
                .length <=
                PodcastTranscriptSearch.MAX_QUERY_CHARS,
        )
    }

    @Test
    fun `real vtt captions search to the spoken moment`() {
        // Rolling auto captions, as YouTube writes them:
        // dedupe first, then the found line must carry
        // the time the words were actually spoken.
        val vtt = """
            WEBVTT

            00:00:01.000 --> 00:00:04.000
            welcome back friends

            00:00:03.000 --> 00:00:07.000
            welcome back friends today we discuss
            the water tank

            00:00:07.000 --> 00:00:11.000
            the water tank needs a float switch
        """.trimIndent()
        val sentences = PodcastCaptions.sentencesFrom(vtt)
        assertTrue(sentences.isNotEmpty())
        val result = PodcastTranscriptSearch.search(
            sentences, "float switch",
        )
        assertEquals(1, result.totalMatches)
        val hit = result.hits.single()
        assertTrue(
            "hit at ${hit.startMs}",
            hit.startMs in 6_000L..11_000L,
        )
    }

    @Test
    fun `backup never carries transcript or captions`() {
        val fieldNames = BackupData::class.java
            .declaredFields.map { it.name.lowercase() }
        assertTrue(
            fieldNames.none {
                it.contains("transcript") ||
                    it.contains("caption")
            },
        )
    }

    @Test
    fun `search file knows no gemini backup or library`() {
        val source = listOf(
            File(
                "src/main/java/com/offerpk/" +
                    "musicdownloader/podcast/" +
                    "PodcastTranscriptSearch.kt",
            ),
            File(
                "app/src/main/java/com/offerpk/" +
                    "musicdownloader/podcast/" +
                    "PodcastTranscriptSearch.kt",
            ),
        ).firstOrNull { it.exists() }?.readText()
        assertTrue("source readable", source != null)
        val text = source!!
        // Pure logic: no imports at all, so no Gemini,
        // backup, download, library, key, taste or
        // listening-history type can be reached.
        assertFalse(
            text.lineSequence().any {
                it.startsWith("import ")
            },
        )
    }

    @Test
    fun `panel jumps to hit start with 48dp rows`() {
        val source = listOf(
            File(
                "src/main/java/com/offerpk/" +
                    "musicdownloader/ui/PodcastScreen.kt",
            ),
            File(
                "app/src/main/java/com/offerpk/" +
                    "musicdownloader/ui/PodcastScreen.kt",
            ),
        ).firstOrNull { it.exists() }?.readText()
        assertTrue("source readable", source != null)
        val text = source!!
        assertTrue(text.contains("episodeTranscript"))
        assertTrue(
            text.contains("jumpToFocusTime(hit.startMs)"),
        )
        assertTrue(
            text.contains(
                "jumpToFocusTime(chapter.startMs)",
            ),
        )
        val panel = text.substringAfter(
            "private fun PodcastTranscriptPanel",
        ).substringBefore(
            "private sealed interface " +
                "PodcastChaptersUiState",
        )
        assertTrue(panel.contains("heightIn(min = 48.dp)"))
        assertTrue(panel.contains("fillMaxWidth()"))
        // On-demand load only: the panel asks, the
        // screen fetches through the existing fetcher.
        assertTrue(
            text.contains(
                "transcriptCaptionFetcher.fetch(loadId)",
            ),
        )
    }

    @Test
    fun `en ur strings parity for transcript`() {
        fun entries(path: String): Map<String, String> {
            val file = listOf(
                File(path), File("app/$path"),
            ).firstOrNull { it.exists() }
            assertTrue("readable $path", file != null)
            val text = file!!.readText()
            return Regex(
                """<string name="(v461a_[^"]+)">(.*?)</string>""",
            ).findAll(text).associate {
                it.groupValues[1] to it.groupValues[2]
            }
        }
        val en = entries(
            "src/main/res/values/strings.xml",
        )
        val ur = entries(
            "src/main/res/values-ur/strings.xml",
        )
        assertTrue("en strings present", en.isNotEmpty())
        assertEquals(en.keys, ur.keys)
        val placeholder = Regex("""%\d+\$[ds]""")
        for ((name, value) in en) {
            assertEquals(
                name,
                placeholder.findAll(value)
                    .map { it.value }.toList(),
                placeholder.findAll(ur.getValue(name))
                    .map { it.value }.toList(),
            )
            assertTrue(
                "$name urdu not blank",
                ur.getValue(name).isNotBlank(),
            )
        }
    }
}
