package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Pro Auto-DJ (v3.60): pure planning + analysis math. No player,
 * no files, no Android — every safety rule is unit-testable.
 *
 * Hard rules baked in here:
 *  - A mix is ALWAYS one category. Songs / Naat / Qawwali never
 *    mix, not even from Favourites or a playlist the user built
 *    mixed: the planner keeps the pool's dominant category and
 *    reports how many tracks were left out, never silently
 *    blending sections.
 *  - Unknown tempo is never guessed. A track with no measured
 *    BPM still plays (at the end of the mix, labelled unknown in
 *    the UI) instead of being given an invented number.
 *  - Planning is deterministic: same pool + mode + seed track =
 *    same mix, so the preview the user sees is the mix that
 *    plays, and saving it as a playlist saves that exact order.
 *  - Crossfade length is only 3 / 5 / 8 seconds (default 5),
 *    carried as a per-queue session tag; the user's saved
 *    transition setting is never rewritten by Auto-DJ, so
 *    stopping the DJ restores the old behaviour by itself.
 */

enum class AutoDjMode {
    LONG_DRIVE, HIGH_ENERGY, LATE_NIGHT, MATCH_CURRENT;

    companion object {
        fun fromName(name: String?): AutoDjMode =
            entries.firstOrNull { it.name == name } ?: LONG_DRIVE
    }
}

/** Where the mix pool comes from. Category is chosen first. */
enum class AutoDjSource {
    SONGS, NAAT, QAWWALI, FAVOURITES, PLAYLIST;

    /** The fixed category for section sources, else null. */
    val category: ContentCategory?
        get() = when (this) {
            SONGS -> ContentCategory.SONGS
            NAAT -> ContentCategory.NAAT
            QAWWALI -> ContentCategory.QAWWALI
            FAVOURITES, PLAYLIST -> null
        }

    companion object {
        fun fromName(name: String?): AutoDjSource =
            entries.firstOrNull { it.name == name } ?: SONGS
    }
}

/** One pool track as the planner sees it; plain values only. */
data class AutoDjTrack(
    val id: Long,
    val category: ContentCategory,
    /** Measured tempo 60-180, or null = not measured / unknown. */
    val bpm: Float? = null,
    /** Measured energy 0..1, or null = unknown. */
    val energy: Float? = null,
    val confidence: Float? = null,
    val isFavourite: Boolean = false,
    /**
     * Artist/uploader as the library holds it (v3.72
     * diversity safeguard). Blank = unknown, and unknown
     * artists never block each other. On-device only: it
     * orders the mix and is never saved or sent anywhere.
     */
    val artist: String = "",
    /** Phone-only taste signal, bounded -1..1 (v3.95). */
    val tasteScore: Float = 0f,
) {
    val known: Boolean
        get() = bpm != null && bpm.isFinite() &&
            bpm in AutoDjPolicy.MIN_BPM..AutoDjPolicy.MAX_BPM
}

/** A planned mix: exact play order plus honest leftovers. */
data class AutoDjPlan(
    val tracks: List<AutoDjTrack>,
    /** The one category every track in [tracks] belongs to. */
    val category: ContentCategory?,
    /** Pool tracks left out because they were another category. */
    val excludedOtherCategory: Int,
    /** Tracks in the mix whose tempo is still unknown. */
    val unknownTempo: Int,
    /** Tracks in the mix with a real measured tempo. */
    val knownTempo: Int = 0,
)

object AutoDjPolicy {

    const val MIN_BPM: Float = 60f
    const val MAX_BPM: Float = 180f
    const val MAX_MIX_TRACKS: Int = 50
    const val DEFAULT_CROSSFADE_SECONDS: Int = 5
    val CROSSFADE_CHOICES: List<Int> = listOf(3, 5, 8)

    /** Only 3 / 5 / 8; anything else reads as the default 5. */
    fun sanitizeCrossfadeSeconds(seconds: Int): Int =
        if (seconds in CROSSFADE_CHOICES) seconds
        else DEFAULT_CROSSFADE_SECONDS

    /**
     * Session tag stamped on every Auto-DJ queue item. The
     * playback service reads it to run the crossfade engine for
     * this queue only; a normal queue has no tag and the saved
     * transition setting rules exactly as before.
     */
    fun queueTag(crossfadeSeconds: Int): String =
        "autodj:" + sanitizeCrossfadeSeconds(crossfadeSeconds)

    /** Crossfade seconds from a queue tag, or null = not Auto-DJ. */
    fun crossfadeSecondsFromTag(tag: String?): Int? {
        if (tag == null || !tag.startsWith("autodj:")) return null
        val seconds = tag.removePrefix("autodj:").toIntOrNull()
            ?: return null
        return if (seconds in CROSSFADE_CHOICES) seconds else null
    }

    /** Energy label bucket: 0 calm, 1 medium, 2 high; -1 unknown. */
    fun energyBucket(energy: Float?): Int = when {
        energy == null || !energy.isFinite() -> -1
        energy < 0.38f -> 0
        energy < 0.68f -> 1
        else -> 2
    }

    /**
     * One track with only honest measurements (v3.70
     * Boundary): NaN / Infinity BPM or energy, an
     * out-of-range BPM and a non-finite confidence all read
     * as unknown (null), finite energy/confidence clamp to
     * 0..1. A poisoned measurement row can no longer make
     * the planner's scores NaN (which silently scrambles
     * every comparison) or count as "known" in the UI.
     */
    fun sanitizeTrack(track: AutoDjTrack): AutoDjTrack =
        track.copy(
            bpm = track.bpm?.takeIf {
                it.isFinite() && it in MIN_BPM..MAX_BPM
            },
            energy = track.energy?.takeIf { it.isFinite() }
                ?.coerceIn(0f, 1f),
            confidence = track.confidence
                ?.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
            tasteScore = track.tasteScore
                .takeIf { it.isFinite() }
                ?.coerceIn(-1f, 1f) ?: 0f,
        )

    /** Tracks with a real measured tempo, honestly counted. */
    fun knownCount(pool: List<AutoDjTrack>): Int =
        pool.count { sanitizeTrack(it).known }

    /**
     * Build the mix. [pool] is whatever the chosen source holds;
     * [seedId] is the currently playing track for MATCH_CURRENT
     * (and the preferred opener when it is in the pool).
     *
     * Seed outside the pool (v4.47 Enh5): the current
     * track is often not in the chosen pool (a Naat
     * playing, Favourites chosen). [seedCategory],
     * [seedBpm] and [seedEnergy] carry what is honestly
     * known about it, strictly parsed by the caller —
     * an unknown-category seed passes nulls, never a
     * guessed Songs. Category precedence is strict:
     * a section source (Songs/Naat/Qawwali chip) always
     * wins, then the seed (in-pool first, then
     * [seedCategory]), then the pool's dominant
     * category. MATCH_CURRENT remembers the seed tempo
     * even when the seed itself cannot open the mix:
     * the opener is the pool track closest to it.
     */
    fun plan(
        pool: List<AutoDjTrack>,
        source: AutoDjSource,
        mode: AutoDjMode,
        seedId: Long? = null,
        limit: Int = MAX_MIX_TRACKS,
        history: Map<ContentCategory, AutoDjHistory> = emptyMap(),
        seedCategory: ContentCategory? = null,
        seedBpm: Float? = null,
        seedEnergy: Float? = null,
    ): AutoDjPlan {
        val distinct = pool.map { sanitizeTrack(it) }
            .distinctBy { it.id }
        if (distinct.isEmpty()) {
            return AutoDjPlan(emptyList(), source.category, 0, 0)
        }
        // One category, always. A section source names it; a
        // favourites/playlist pool keeps its dominant category
        // (ties break SONGS, then NAAT, then QAWWALI — a fixed
        // order, never the order tracks happened to arrive in).
        // v3.97: a seed track in the pool names the
        // section; dominant only decides without a seed,
        // so a Naat seed never opens a Songs mix.
        val inPoolSeedCategory = seedId?.let { id ->
            distinct.firstOrNull { it.id == id }?.category
        }
        // Section source on top (v4.47 Enh5): an explicit
        // Songs/Naat/Qawwali source is never overridden
        // by whatever happens to be playing.
        val category = source.category ?: inPoolSeedCategory
            ?: seedCategory ?: dominantCategory(distinct)
        val inCategory = distinct.filter { it.category == category }
        val excluded = distinct.size - inCategory.size
        val known = inCategory.filter { it.known }
        val unknown = inCategory.filter { !it.known }
            .sortedWith(
                compareByDescending<AutoDjTrack> { it.tasteScore }
                    .thenBy { it.id },
            )
        val orderedKnown = orderKnown(
            known, mode, seedId, seedBpm, seedEnergy,
        )
        // Artist diversity (v3.72): no artist more than
        // twice in a row while another artist is still
        // waiting in the same segment. The limit takes
        // first, so selection and the known/unknown counts
        // are exactly as before; only the order inside the
        // taken mix is repaired. Known and unknown segments
        // repair separately (an unknown-tempo track is
        // never pulled into the measured ramp), with the
        // known segment's closing run carried across the
        // seam so the join cannot make three in a row.
        val taken = (orderedKnown + unknown)
            .take(limit.coerceIn(1, MAX_MIX_TRACKS))
        val takenKnown = taken.filter { it.known }
        val takenUnknown = taken.filter { !it.known }
        // Cold-start memory (v3.73): the last session's
        // trailing run for THIS category seeds the repair,
        // so the mix cannot open with a third track by
        // that artist while another artist waits. History
        // from another category never speaks here.
        val seedHistory = history[category]?.takeIf {
            it.runCount > 0
        }
        val diverseKnown = applyArtistDiversity(
            takenKnown,
            initialRunArtist = seedHistory?.artistKey,
            initialRunCount = seedHistory?.runCount ?: 0,
        )
        val seamArtist = if (diverseKnown.isEmpty()) {
            seedHistory?.artistKey
        } else {
            trailingRunArtist(diverseKnown)
        }
        val seamCount = if (diverseKnown.isEmpty()) {
            seedHistory?.runCount ?: 0
        } else {
            trailingRunCount(diverseKnown)
        }
        val diverseUnknown = applyArtistDiversity(
            takenUnknown,
            initialRunArtist = seamArtist,
            initialRunCount = seamCount,
        )
        val tracks = diverseKnown + diverseUnknown
        return AutoDjPlan(
            tracks = tracks,
            category = category,
            excludedOtherCategory = excluded,
            unknownTempo = tracks.count { !it.known },
            knownTempo = tracks.count { it.known },
        )
    }

    private fun dominantCategory(pool: List<AutoDjTrack>): ContentCategory {
        val counts = pool.groupingBy { it.category }.eachCount()
        return listOf(
            ContentCategory.SONGS,
            ContentCategory.NAAT,
            ContentCategory.QAWWALI,
        ).maxByOrNull { counts[it] ?: 0 } ?: ContentCategory.SONGS
    }

    /** Most same-artist tracks allowed back to back. */
    const val MAX_CONSECUTIVE_SAME_ARTIST: Int = 2

    /**
     * Artist identity for diversity: case/space-insensitive,
     * blank = unknown (null) and never blocks another track,
     * matching Smart Shuffle's rule.
     */
    private fun artistKey(track: AutoDjTrack): String? =
        track.artist.trim().lowercase()
            .replace(Regex("\\s+"), " ")
            .ifEmpty { null }

    private fun trailingRunArtist(
        tracks: List<AutoDjTrack>,
    ): String? = tracks.lastOrNull()?.let { artistKey(it) }

    private fun trailingRunCount(tracks: List<AutoDjTrack>): Int {
        val artist = trailingRunArtist(tracks) ?: return 0
        return tracks.takeLastWhile { artistKey(it) == artist }
            .size
    }

    /**
     * Repair [ordered] so no artist plays more than
     * [MAX_CONSECUTIVE_SAME_ARTIST] times in a row while a
     * different artist is still waiting later in the list:
     * the track that would make three waits, and the first
     * later different-artist track takes its place. Every
     * other relative order is preserved, the opener never
     * moves, and when only one artist remains the run is
     * allowed — a track is never dropped for diversity.
     * [initialRunArtist]/[initialRunCount] carry a run in
     * from the segment before this one (the known/unknown
     * seam). Deterministic: same input, same output.
     */
    fun applyArtistDiversity(
        ordered: List<AutoDjTrack>,
        initialRunArtist: String? = null,
        initialRunCount: Int = 0,
    ): List<AutoDjTrack> {
        if (ordered.size <= 1) return ordered
        val waiting = ordered.toMutableList()
        val out = ArrayList<AutoDjTrack>(ordered.size)
        var runArtist = initialRunArtist
        var runCount = if (initialRunArtist == null) {
            0
        } else {
            initialRunCount.coerceAtLeast(0)
        }
        while (waiting.isNotEmpty()) {
            var pick = 0
            val headArtist = artistKey(waiting[0])
            if (headArtist != null && headArtist == runArtist &&
                runCount >= MAX_CONSECUTIVE_SAME_ARTIST
            ) {
                val alternative = waiting.indexOfFirst {
                    artistKey(it) != headArtist
                }
                if (alternative > 0) pick = alternative
            }
            val next = waiting.removeAt(pick)
            out += next
            val nextArtist = artistKey(next)
            if (nextArtist != null && nextArtist == runArtist) {
                runCount++
            } else {
                runArtist = nextArtist
                runCount = if (nextArtist == null) 0 else 1
            }
        }
        return out
    }

    private fun orderKnown(
        known: List<AutoDjTrack>,
        mode: AutoDjMode,
        seedId: Long?,
        seedBpm: Float? = null,
        seedEnergy: Float? = null,
    ): List<AutoDjTrack> {
        if (known.size <= 1) return known
        val seed = known.firstOrNull { it.id == seedId }
        return when (mode) {
            AutoDjMode.LONG_DRIVE -> ramp(known, ascending = true, seed)
            AutoDjMode.LATE_NIGHT -> ramp(known, ascending = false, seed)
            AutoDjMode.HIGH_ENERGY -> greedy(
                known,
                start = seed ?: known.maxWithOrNull(
                    compareBy<AutoDjTrack> { score(it) }
                        .thenBy { -it.id },
                ),
            ) { from, candidate ->
                // Stay hot and close in tempo.
                abs((candidate.bpm ?: 0f) - (from.bpm ?: 0f)) / 60f +
                    (1f - (candidate.energy ?: 0.5f)) * 1.5f
            }
            AutoDjMode.MATCH_CURRENT -> greedy(
                known,
                // Seed tempo remembered (v4.47 Enh5): a
                // seed outside the pool still chooses the
                // opener closest to its measured tempo
                // and energy. An unmeasured seed tempo
                // (null / out of range) is never guessed:
                // the old deterministic opener stands.
                start = seed ?: closestToSeed(
                    known, seedBpm, seedEnergy,
                ) ?: known.minByOrNull { it.id },
            ) { from, candidate ->
                abs((candidate.bpm ?: 0f) - (from.bpm ?: 0f)) / 60f +
                    abs(
                        (candidate.energy ?: 0.5f) -
                            (from.energy ?: 0.5f),
                    )
            }
        }
    }

    /**
     * Pool track closest to an outside-pool seed's
     * measured tempo/energy (v4.47 Enh5), same cost
     * shape as the MATCH_CURRENT chain. Null when the
     * seed tempo is unknown or out of range — unknown
     * is never guessed, and ties break by id so the
     * plan stays deterministic.
     */
    fun closestToSeed(
        known: List<AutoDjTrack>,
        seedBpm: Float?,
        seedEnergy: Float?,
    ): AutoDjTrack? {
        val bpm = seedBpm?.takeIf {
            it.isFinite() && it in MIN_BPM..MAX_BPM
        } ?: return null
        val energy = seedEnergy?.takeIf { it.isFinite() }
            ?.coerceIn(0f, 1f)
        return known.filter { it.known }.minWithOrNull(
            compareBy<AutoDjTrack> { candidate ->
                abs((candidate.bpm ?: 0f) - bpm) / 60f +
                    if (energy == null) {
                        0f
                    } else {
                        abs(
                            (candidate.energy ?: 0.5f) - energy,
                        )
                    } - candidate.tasteScore * 0.05f
            }.thenBy { it.id },
        )
    }

    /** Energy score for ordering; unknown energy counts medium. */
    private fun score(track: AutoDjTrack): Float =
        (track.energy ?: 0.5f) * 2f + ((track.bpm ?: 90f) - 60f) / 120f

    /**
     * Long Drive (ascending) / Late-Night (descending): walk the
     * energy ramp, always taking the smoothest next step near
     * the ramp target so tempo never jumps violently.
     */
    private fun ramp(
        known: List<AutoDjTrack>,
        ascending: Boolean,
        seed: AutoDjTrack?,
    ): List<AutoDjTrack> {
        val sorted = known.sortedWith(
            compareBy<AutoDjTrack> { score(it) }.thenBy { it.id },
        )
        val start = seed ?: if (ascending) sorted.first() else sorted.last()
        val remaining = sorted.filter { it.id != start.id }.toMutableList()
        val out = mutableListOf(start)
        while (remaining.isNotEmpty()) {
            val progress = out.size.toFloat() / known.size
            val target = if (ascending) progress else 1f - progress
            val from = out.last()
            val next = remaining.minWithOrNull(
                compareBy<AutoDjTrack> { candidate ->
                    val energyGap = abs(
                        (candidate.energy ?: 0.5f) - target,
                    )
                    val tempoGap = abs(
                        (candidate.bpm ?: 0f) - (from.bpm ?: 0f),
                    ) / 120f
                    energyGap + tempoGap -
                        candidate.tasteScore * 0.05f
                }.thenBy { it.id },
            ) ?: break
            out += next
            remaining.remove(next)
        }
        return out
    }

    /** Nearest-neighbour chain from [start] by [cost]. */
    private fun greedy(
        known: List<AutoDjTrack>,
        start: AutoDjTrack?,
        cost: (AutoDjTrack, AutoDjTrack) -> Float,
    ): List<AutoDjTrack> {
        val first = start ?: return known.sortedBy { it.id }
        val remaining = known.filter { it.id != first.id }.toMutableList()
        val out = mutableListOf(first)
        while (remaining.isNotEmpty()) {
            val from = out.last()
            val next = remaining.minWithOrNull(
                compareBy<AutoDjTrack> {
                    cost(from, it) - it.tasteScore * 0.05f
                }
                    .thenBy { it.id },
            ) ?: break
            out += next
            remaining.remove(next)
        }
        return out
    }
}

/** One measured track: tempo + energy + how sure the math is. */
data class AutoDjMeasurement(
    val bpm: Float,
    val energy: Float,
    val confidence: Float,
)

/**
 * Tempo/energy math over a mono PCM window (the middle of the
 * track, decoded read-only by the analyzer). Onset envelope ->
 * autocorrelation over the 60-180 BPM lag range -> octave
 * correction -> split-half agreement for confidence. Silence,
 * a too-short window or a weak peak returns null: unknown is
 * honest, a guessed BPM would poison every mix after it.
 */
object AutoDjAnalysisMath {

    /** Envelope hop: ~23 ms at 44.1 kHz, scaled by sample rate. */
    private const val HOP_MS: Double = 23.2
    private const val MIN_SECONDS: Double = 12.0
    private const val MIN_CONFIDENCE: Float = 0.18f

    fun measure(
        mono: FloatArray,
        sampleRate: Int,
    ): AutoDjMeasurement? {
        if (sampleRate !in 8_000..192_000) return null
        val seconds = mono.size.toDouble() / sampleRate
        if (seconds < MIN_SECONDS) return null
        var sumSquares = 0.0
        var peak = 0f
        for (sample in mono) {
            if (!sample.isFinite()) return null
            sumSquares += sample.toDouble() * sample
            val magnitude = abs(sample)
            if (magnitude > peak) peak = magnitude
        }
        val rms = sqrt(sumSquares / mono.size)
        if (rms < 0.004 || peak < 0.02f) return null

        val envelope = onsetEnvelope(mono, sampleRate)
        if (envelope.size < 200) return null
        val hopSeconds = HOP_MS / 1000.0
        val whole = bestTempo(envelope, hopSeconds) ?: return null
        // Split-half agreement: both halves hearing the same
        // tempo (within 4%, octave-folded) raises confidence;
        // disagreement lowers it instead of hiding it.
        val half = envelope.size / 2
        val first = bestTempo(envelope.copyOfRange(0, half), hopSeconds)
        val second = bestTempo(
            envelope.copyOfRange(half, envelope.size), hopSeconds,
        )
        var confidence = whole.second
        if (first != null && second != null) {
            val agree = tempoAgreement(first.first, second.first)
            confidence = (confidence * 0.6f + agree * 0.4f)
        } else {
            confidence *= 0.75f
        }
        if (confidence < MIN_CONFIDENCE) return null
        val bpm = foldOctave(whole.first)
            .coerceIn(AutoDjPolicy.MIN_BPM, AutoDjPolicy.MAX_BPM)
        // Energy: loudness (log RMS) blended with onset density,
        // so a loud slow track and a quiet busy track both read
        // honestly instead of one number lying for both.
        val loudness = ((ln(rms) + 4.6) / 3.4).coerceIn(0.0, 1.0)
        val onsetMean = envelope.average()
        val density = (onsetMean * 6.0).coerceIn(0.0, 1.0)
        val energy = (loudness * 0.65 + density * 0.35)
            .toFloat().coerceIn(0f, 1f)
        return AutoDjMeasurement(
            bpm = bpm,
            energy = energy,
            confidence = confidence.coerceIn(0f, 1f),
        )
    }

    /** Positive energy flux per hop, mean-removed. */
    private fun onsetEnvelope(
        mono: FloatArray,
        sampleRate: Int,
    ): FloatArray {
        val hop = (sampleRate * HOP_MS / 1000.0).toInt()
            .coerceAtLeast(64)
        val frames = mono.size / hop
        val energy = FloatArray(frames)
        for (frame in 0 until frames) {
            var sum = 0.0
            val base = frame * hop
            for (i in 0 until hop) {
                val sample = mono[base + i].toDouble()
                sum += sample * sample
            }
            energy[frame] = sqrt(sum / hop).toFloat()
        }
        val flux = FloatArray(frames)
        for (frame in 1 until frames) {
            val rise = energy[frame] - energy[frame - 1]
            flux[frame] = if (rise > 0f) rise else 0f
        }
        val mean = flux.average().toFloat()
        for (frame in flux.indices) flux[frame] -= mean
        return flux
    }

    /**
     * Best (bpm, peakStrength) by autocorrelation over lags for
     * 40-240 BPM (folded into 60-180 afterwards), or null when
     * no lag stands out from the noise floor.
     */
    private fun bestTempo(
        envelope: FloatArray,
        hopSeconds: Double,
    ): Pair<Float, Float>? {
        val minLag = (60.0 / 240.0 / hopSeconds).toInt()
            .coerceAtLeast(2)
        val maxLag = (60.0 / 40.0 / hopSeconds).toInt()
        if (envelope.size <= maxLag + 10) return null
        var zeroLag = 0.0
        for (value in envelope) zeroLag += value.toDouble() * value
        if (zeroLag <= 0.0) return null
        var bestLag = -1
        var bestValue = 0.0
        var bestScore = 0.0
        val values = DoubleArray(maxLag + 1)
        for (lag in minLag..maxLag) {
            var sum = 0.0
            val count = envelope.size - lag
            for (i in 0 until count) {
                sum += envelope[i].toDouble() * envelope[i + lag]
            }
            // Normalise by overlap so long lags are not punished
            // just for having fewer pairs.
            val value = sum / count * envelope.size / zeroLag
            values[lag] = value
            // Tempo prior: autocorrelation at double the beat
            // period is always strong, so a raw peak reads half
            // tempo. Weight by a log-normal prior centred near
            // 115 BPM (the range DJs actually mix in); a true
            // 60 BPM ballad and its 120 double are the same beat
            // grid for a mix, and the prior picks the usable one.
            val bpmAtLag = 60.0 / (lag * hopSeconds)
            val octaves = kotlin.math.log2(bpmAtLag / 115.0)
            val prior = kotlin.math.exp(
                -octaves * octaves / (2 * 0.55 * 0.55),
            )
            val score = value * prior
            if (score > bestScore) {
                bestScore = score
                bestValue = value
                bestLag = lag
            }
        }
        if (bestLag < 0 || bestValue < 0.05) return null
        // Octave correction: if half the lag (double tempo)
        // explains nearly as much, the faster reading is the
        // beat people tap to — but only inside 60-180.
        var lag = bestLag
        while (lag / 2 >= minLag) {
            val halfValue = values[lag / 2]
            val bpmHalf = 60.0 / (lag / 2 * hopSeconds)
            if (halfValue >= bestValue * 0.82 && bpmHalf <= 180.0) {
                lag /= 2
            } else {
                break
            }
        }
        // Parabolic interpolation around the peak for a tempo
        // that is not stuck on whole hops.
        val refined = if (lag in (minLag + 1) until maxLag) {
            val left = values[lag - 1]
            val centre = values[lag]
            val right = values[lag + 1]
            val denominator = left - 2 * centre + right
            val shift = if (denominator != 0.0) {
                0.5 * (left - right) / denominator
            } else {
                0.0
            }
            lag + shift.coerceIn(-0.5, 0.5)
        } else {
            lag.toDouble()
        }
        val bpm = (60.0 / (refined * hopSeconds)).toFloat()
        val strength = (bestValue * 2.2).toFloat().coerceIn(0f, 1f)
        return bpm to strength
    }

    /** Fold a tempo into 60-180 by halving/doubling. */
    private fun foldOctave(bpm: Float): Float {
        var folded = bpm
        while (folded > AutoDjPolicy.MAX_BPM) folded /= 2f
        while (folded < AutoDjPolicy.MIN_BPM && folded > 0f) folded *= 2f
        return folded
    }

    /** 1 = same tempo (octave-folded), 0 = unrelated. */
    private fun tempoAgreement(first: Float, second: Float): Float {
        val a = foldOctave(first)
        val b = foldOctave(second)
        if (a <= 0f || b <= 0f) return 0f
        val ratio = maxOf(a, b) / minOf(a, b)
        return when {
            ratio <= 1.04f -> 1f
            ratio <= 1.10f -> 0.6f
            ratio <= 1.25f -> 0.3f
            else -> 0f
        }
    }
}
