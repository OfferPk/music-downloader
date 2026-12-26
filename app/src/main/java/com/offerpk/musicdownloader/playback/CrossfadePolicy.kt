package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** How one track hands over to the next (v2.70). */
enum class TransitionMode {
    /** Normal hand-over: no overlap, no fade. The default. */
    OFF,

    /**
     * Seamless hand-over with no overlap and no volume dip: the
     * player's own playlist transition (the next item is already
     * buffered by Media3) plays straight through.
     */
    GAPLESS,

    /** The next track fades in while this one fades out. */
    CROSSFADE,
    ;

    companion object {
        /** Unknown / missing saved value reads as [OFF], never a surprise. */
        fun fromName(name: String?): TransitionMode =
            entries.firstOrNull { it.name == name } ?: OFF
    }
}

/** What the planner decided for one hand-over. */
enum class TransitionAction { NONE, GAPLESS, CROSSFADE }

/** Why the planner decided that — shown in tests and logs, not UI. */
enum class TransitionReason {
    MODE_OFF,
    GAPLESS_OK,
    CROSSFADE_OK,
    NO_NEXT_TRACK,
    SAME_TRACK,
    REPEAT_ONE,
    SLEEP_TIMER_ARMED,
    NOT_PLAYING,
    SEEKING,
    CATEGORY_CHANGE,
    UNKNOWN_CATEGORY,
    NAAT_QAWWALI_NOT_ALLOWED,
    UNKNOWN_DURATION,
    TRACK_TOO_SHORT,
}

/**
 * One planned hand-over. [durationMs] is media time (the fade
 * starts when that much of the current track remains); it is 0
 * unless [action] is [TransitionAction.CROSSFADE].
 */
data class TransitionPlan(
    val action: TransitionAction,
    val reason: TransitionReason,
    val durationMs: Long = 0L,
) {
    val isCrossfade: Boolean get() = action == TransitionAction.CROSSFADE
}

/** Everything the planner needs; plain values, no player. */
data class TransitionInput(
    val mode: TransitionMode,
    val crossfadeSeconds: Int,
    val currentCategory: ContentCategory?,
    val nextCategory: ContentCategory?,
    /** User explicitly allowed crossfade inside Naat/Qawwali. */
    val allowNaatQawwaliCrossfade: Boolean,
    val hasNextTrack: Boolean,
    /** Next item is this same track (single-item repeat-all). */
    val sameTrack: Boolean,
    /**
     * Repeat-one is in force, including a counted repeat: the
     * crossfade completion seek would look like a manual Next to
     * the repeat counter and transfer its target, so any active
     * count blocks crossfade, even on its final play.
     */
    val repeatOne: Boolean,
    /**
     * A sleep timer is armed (duration or end-of-track). It owns
     * the player volume for its fade and, for end-of-track, must
     * pause at this track's end — a crossfade would fight both.
     */
    val sleepTimerArmed: Boolean,
    val isPlaying: Boolean,
    val isSeeking: Boolean = false,
    val currentDurationMs: Long = 0L,
    val nextDurationMs: Long = 0L,
    val playbackSpeed: Float = 1f,
)

/** Outgoing / incoming player volumes for one fade step. */
data class CrossfadeGains(val outgoing: Float, val incoming: Float)

/**
 * Pure transition planning for crossfade + gapless (v2.70).
 *
 * The service owns the players; this object only decides whether
 * a hand-over may overlap and what the two volumes are at each
 * step, so every safety rule is unit-testable without a device:
 *
 *  - Off is the default and always means a normal hand-over.
 *  - Crossfade never crosses a category boundary (a custom
 *    library may queue Songs next to Naat; they still never
 *    overlap), and inside Naat/Qawwali it stays off unless the
 *    user explicitly allows it — respectful by default.
 *  - Repeat-one (including a counted repeat) and an armed sleep
 *    timer block crossfade; pause/seek cancel it (the service
 *    also cancels a fade already running on either).
 *  - The fade is capped by both track lengths, so a short track
 *    is never swallowed by a 12-second fade.
 *  - Gains are equal-power (cos/sin) and only ever scale the
 *    listening volume: volume normalisation, when it supplies a
 *    gain, is attenuate-only here, so normalisation + crossfade
 *    can never push a player above the listening volume or clip.
 */
/**
 * The effective transition for one queue (v3.69 Pure Flow):
 * a tagged queue (Auto-DJ / Mini Arc) crossfades at its tag
 * length even when the global transition mode is OFF, and
 * the saved setting is never rewritten. Auto-DJ is the
 * user's explicit mix in one category, so its Naat/Qawwali
 * hand-overs may fade; a Mini Arc overlap inside
 * Naat/Qawwali only happens when the user's own setting
 * allows it. One shared decision for the monitor, the
 * planner and the running fade's stillSafe revalidation.
 */
data class EffectiveTransition(
    val mode: TransitionMode,
    val crossfadeSeconds: Int,
    val allowNaatQawwaliCrossfade: Boolean,
    /** Tag on the queue ("autodj:5" / "aiarc:3"), or null. */
    val tag: String?,
) {
    val tagged: Boolean get() = tag != null
}

object TaggedCrossfadePolicy {

    const val ARC_TAG_PREFIX = "aiarc:"
    const val ARC_CROSSFADE_SECONDS = 3

    fun arcTag(): String = ARC_TAG_PREFIX + ARC_CROSSFADE_SECONDS

    /**
     * Seconds from a STRICT tag, or null = untagged (v3.70
     * Boundary): Auto-DJ only ever stamps 3 / 5 / 8 and the
     * Mini Arc only 3, so "autodj:12", "aiarc:8", "autodj:05"
     * or "autodj:5 " are not tags at all — a forged or stale
     * tag can never widen a fade or claim the arc's overlap.
     */
    fun taggedSeconds(tag: String?): Int? = when (tag) {
        "autodj:3" -> 3
        "autodj:5" -> 5
        "autodj:8" -> 8
        ARC_TAG_PREFIX + ARC_CROSSFADE_SECONDS ->
            ARC_CROSSFADE_SECONDS
        else -> null
    }

    /** True only for a strict Auto-DJ tag (3 / 5 / 8). */
    fun isAutoDjTag(tag: String?): Boolean =
        tag != null && tag.startsWith("autodj:") &&
            taggedSeconds(tag) != null

    /** True only for the strict Mini Arc tag (aiarc:3). */
    fun isArcTag(tag: String?): Boolean =
        tag == ARC_TAG_PREFIX + ARC_CROSSFADE_SECONDS

    fun effective(
        tag: String?,
        globalMode: TransitionMode,
        globalSeconds: Int,
        globalAllowNaatQawwali: Boolean,
        /**
         * The NEXT item's tag (v3.70 Boundary): a tagged fade
         * only runs into an item carrying the exact same tag.
         * An untagged Play-Next insert, or another queue's
         * tag, falls back to the user's global setting — the
         * tagged queue never claims a hand-over it did not
         * plan. Defaults to [tag] for single-item callers
         * (the monitor's wake-up check); the planner in the
         * service always passes the real next tag.
         */
        nextTag: String? = tag,
    ): EffectiveTransition {
        val seconds = taggedSeconds(tag)
            ?.takeIf { nextTag == tag }
            ?: return EffectiveTransition(
                mode = globalMode,
                crossfadeSeconds = globalSeconds,
                allowNaatQawwaliCrossfade =
                globalAllowNaatQawwali,
                tag = null,
            )
        return EffectiveTransition(
            mode = TransitionMode.CROSSFADE,
            crossfadeSeconds = seconds,
            allowNaatQawwaliCrossfade =
            tag!!.startsWith("autodj:") || globalAllowNaatQawwali,
            tag = tag,
        )
    }

    /**
     * A running fade is still safe only while the exact
     * to-track, its category and the queue tag are unchanged
     * (v3.69): a shuffle rebuild, queue edit or category
     * change cancels the fade instead of fading into the
     * wrong song. The global mode being OFF never cancels a
     * tagged fade — that was the old stillSafe bug.
     */
    fun stillSafe(
        fadeTag: String?,
        fadeToId: String,
        fadeCategory: ContentCategory?,
        currentTag: String?,
        nextId: String?,
        nextCategory: ContentCategory?,
        globalMode: TransitionMode,
        globalAllowNaatQawwali: Boolean,
        /**
         * The CURRENT item's category now (v3.70 Boundary):
         * the fade was planned from a track of
         * [fadeCategory]; if the current track changed
         * section mid-fade the overlap would cross sections.
         * Defaults to [fadeCategory] for older callers; the
         * service always passes the real current category.
         */
        currentCategory: ContentCategory? = fadeCategory,
        /** The next item's tag now; must still match exactly. */
        nextTag: String? = fadeTag,
    ): Boolean {
        if (nextId == null || nextId != fadeToId) return false
        if (fadeCategory == null) return false
        if (currentCategory == null ||
            currentCategory != fadeCategory
        ) {
            return false
        }
        if (nextCategory == null || nextCategory != fadeCategory) {
            return false
        }
        if (currentTag != fadeTag || nextTag != fadeTag) {
            return false
        }
        val effective = effective(
            currentTag, globalMode,
            CrossfadePolicy.DEFAULT_CROSSFADE_SECONDS,
            globalAllowNaatQawwali,
            nextTag = nextTag,
        )
        if (effective.mode != TransitionMode.CROSSFADE) return false
        if (fadeCategory != ContentCategory.SONGS &&
            !effective.allowNaatQawwaliCrossfade
        ) {
            return false
        }
        return true
    }
}

object CrossfadePolicy {

    const val MIN_CROSSFADE_SECONDS: Int = 2
    const val MAX_CROSSFADE_SECONDS: Int = 12
    const val DEFAULT_CROSSFADE_SECONDS: Int = 5

    /** A fade shorter than this is not worth starting. */
    const val MIN_FADE_MS: Long = 1_000L

    fun sanitizeSeconds(seconds: Int): Int =
        seconds.coerceIn(MIN_CROSSFADE_SECONDS, MAX_CROSSFADE_SECONDS)

    fun plan(input: TransitionInput): TransitionPlan {
        if (input.mode == TransitionMode.OFF) {
            return TransitionPlan(TransitionAction.NONE, TransitionReason.MODE_OFF)
        }
        if (!input.hasNextTrack) {
            return TransitionPlan(
                TransitionAction.NONE, TransitionReason.NO_NEXT_TRACK,
            )
        }
        if (input.sleepTimerArmed) {
            // Sleep wins over both modes: its fade owns the volume
            // and end-of-track sleep must stop at this track.
            return TransitionPlan(
                TransitionAction.NONE, TransitionReason.SLEEP_TIMER_ARMED,
            )
        }
        if (!input.isPlaying) {
            return TransitionPlan(
                TransitionAction.NONE, TransitionReason.NOT_PLAYING,
            )
        }
        if (input.isSeeking) {
            return TransitionPlan(
                TransitionAction.NONE, TransitionReason.SEEKING,
            )
        }
        val current = input.currentCategory
        val next = input.nextCategory
        if (current == null || next == null) {
            // Preview/podcast stream or unlabelled item: never
            // overlap a stream, and never guess its category.
            return TransitionPlan(
                TransitionAction.NONE, TransitionReason.UNKNOWN_CATEGORY,
            )
        }
        if (current != next) {
            // Sections never mix — not even for a few faded seconds,
            // and gapless must not erase the pause between sections.
            return TransitionPlan(
                TransitionAction.NONE, TransitionReason.CATEGORY_CHANGE,
            )
        }
        if (input.mode == TransitionMode.GAPLESS) {
            // No overlap and no dip, so repeat-one looping and
            // Naat/Qawwali are fine exactly as the user chose them.
            return TransitionPlan(
                TransitionAction.GAPLESS, TransitionReason.GAPLESS_OK,
            )
        }
        // Crossfade from here.
        if (input.repeatOne) {
            return TransitionPlan(
                TransitionAction.NONE, TransitionReason.REPEAT_ONE,
            )
        }
        if (input.sameTrack) {
            return TransitionPlan(
                TransitionAction.NONE, TransitionReason.SAME_TRACK,
            )
        }
        if (current != ContentCategory.SONGS &&
            !input.allowNaatQawwaliCrossfade
        ) {
            return TransitionPlan(
                TransitionAction.NONE,
                TransitionReason.NAAT_QAWWALI_NOT_ALLOWED,
            )
        }
        if (input.currentDurationMs <= 0L || input.nextDurationMs <= 0L) {
            return TransitionPlan(
                TransitionAction.NONE, TransitionReason.UNKNOWN_DURATION,
            )
        }
        // Requested seconds are wall-clock listening time; at 2x
        // speed twice as much media passes in that time.
        val speed = sanitizeSpeed(input.playbackSpeed)
        val requestedMs =
            (sanitizeSeconds(input.crossfadeSeconds) * 1_000L * speed).toLong()
        // Never fade over more than half of either track: the
        // outgoing track keeps its first half at full volume and
        // the incoming track is not mostly fade-in.
        val durationMs = minOf(
            requestedMs,
            input.currentDurationMs / 2,
            input.nextDurationMs / 2,
        )
        if (durationMs < MIN_FADE_MS) {
            return TransitionPlan(
                TransitionAction.NONE, TransitionReason.TRACK_TOO_SHORT,
            )
        }
        return TransitionPlan(
            TransitionAction.CROSSFADE,
            TransitionReason.CROSSFADE_OK,
            durationMs,
        )
    }

    /**
     * Volumes at [progress] (0 = fade start, 1 = hand-over).
     * Equal-power curve: outgoing^2 + incoming^2 stays constant,
     * so the overlap neither dips nor booms in the middle.
     * [baseVolume] is the listening volume captured before the
     * fade; [currentNormalizationGain] / [nextNormalizationGain]
     * and [sleepFactor] only ever scale it down (see
     * [normalizationGain]), so the result is always within
     * 0..baseVolume and restoring is applying baseVolume again.
     */
    fun gains(
        progress: Float,
        baseVolume: Float,
        currentNormalizationGain: Float = 1f,
        nextNormalizationGain: Float = 1f,
        sleepFactor: Float = 1f,
        /**
         * Audio-focus duck factor (v3.74): scales BOTH
         * players on every tick while a duck is in force,
         * so a duck taken mid-fade survives the next tick
         * (the tick used to rewrite full-volume gains over
         * it within 50 ms, and the incoming player was
         * never ducked at all). The fade shape and the
         * outgoing/incoming ratio are untouched; restoring
         * is the same gains with factor 1.
         */
        duckFactor: Float = 1f,
    ): CrossfadeGains {
        val p = sanitizeUnit(progress)
        val base = sanitizeUnit(baseVolume)
        val sleep = sanitizeUnit(sleepFactor)
        val duck = sanitizeUnit(duckFactor)
        val angle = p * (Math.PI / 2.0)
        val outgoing = base * sleep * duck *
            sanitizeAttenuation(currentNormalizationGain) *
            cos(angle).toFloat()
        val incoming = base * sleep * duck *
            sanitizeAttenuation(nextNormalizationGain) *
            sin(angle).toFloat()
        return CrossfadeGains(
            outgoing = outgoing.coerceIn(0f, 1f),
            incoming = incoming.coerceIn(0f, 1f),
        )
    }

    /**
     * A volume-normalisation gain from a loudness adjustment in
     * dB. Attenuate-only by design: a quiet track is never
     * boosted (that would clip and fight the crossfade curve),
     * a loud track is pulled down at most to [MIN_GAIN]. When
     * normalisation is off, or no loudness is known (0 dB), the
     * gain is exactly 1 and playback is untouched.
     */
    fun normalizationGain(enabled: Boolean, gainDb: Float): Float {
        if (!enabled || gainDb.isNaN() || gainDb >= 0f) return 1f
        val linear = 10.0.pow(gainDb / 20.0).toFloat()
        return linear.coerceIn(MIN_NORMALIZATION_GAIN, 1f)
    }

    const val MIN_NORMALIZATION_GAIN: Float = 0.25f

    /**
     * Smoothed fade progress for one step (v3.72). The raw
     * progress is derived from the outgoing track's
     * remaining time, which can jump: the monitor polls at
     * 200 ms so a fade can start already part-way in, and
     * the overlap player may only become audible after
     * buffering, landing its first samples at a mid-fade
     * gain. Progress therefore never runs backwards and
     * advances at most [MAX_PROGRESS_STEP_FACTOR] steps'
     * worth per step, so the gains glide to the raw curve
     * over a few steps instead of clicking onto it. The
     * hand-over itself still happens on the raw remaining
     * time, so a smoothed lag can never stretch the fade
     * past the track's end.
     */
    const val MAX_PROGRESS_STEP_FACTOR: Float = 3f

    fun smoothedProgress(
        previous: Float,
        target: Float,
        durationMs: Long,
        stepMs: Long = 50L,
    ): Float {
        val goal = sanitizeUnit(target)
        val from = sanitizeUnit(previous)
        if (goal <= from) return from
        if (durationMs <= 0L || stepMs <= 0L) return goal
        val maxAdvance = stepMs.toFloat() / durationMs.toFloat() *
            MAX_PROGRESS_STEP_FACTOR
        return minOf(goal, from + maxAdvance)
    }

    /**
     * Speed the overlap (secondary) player must run at
     * (v3.74): an exact mirror of the main player's speed,
     * at fade start and on every mid-fade speed change —
     * the overlap used to keep the speed from fade start,
     * so a user speed change mid-fade left the incoming
     * track at the old speed and the hand-over seek landed
     * at a position played at the wrong rate. Mirrored
     * exactly (no clamp: whatever rate the main player
     * really runs at, the overlap must match it or the
     * two drift apart). Null = not a usable speed
     * (NaN / infinite / non-positive): leave the overlap
     * at its current speed rather than stopping it.
     */
    fun secondarySpeed(mainSpeed: Float): Float? =
        if (mainSpeed.isFinite() && mainSpeed > 0f) {
            mainSpeed
        } else {
            null
        }

    private fun sanitizeSpeed(speed: Float): Float =
        if (speed.isNaN() || speed <= 0f) 1f else speed.coerceIn(0.5f, 2f)

    private fun sanitizeUnit(value: Float): Float =
        if (value.isNaN()) 0f else value.coerceIn(0f, 1f)

    /** Normalisation may only attenuate: anything above 1 is 1. */
    private fun sanitizeAttenuation(gain: Float): Float =
        if (gain.isNaN()) 1f else gain.coerceIn(0f, 1f)
}

/**
 * Short volume ramps for the moments that used to jump in
 * one step (v3.72 ducking/cancel smoothing): an audio-focus
 * duck (listening volume to 20% and back) and a cancelled
 * crossfade restoring the listening volume from mid-fade.
 * Pure steps, smoothstep-eased so neither end clicks:
 * monotonic toward the target, every step inside 0..1,
 * and the last step is the target exactly, so the level
 * the rest of the system remembers (ducked volume, base
 * volume) is the level the player ends at.
 */
object VolumeRampPolicy {

    /** Duck/restore/cancel glide length. */
    const val RAMP_DURATION_MS: Long = 240L

    /** One volume write per step. */
    const val RAMP_STEP_MS: Long = 25L

    /**
     * Volumes to write, one per [RAMP_STEP_MS], from [from]
     * to [to]. Empty when already there (within a hair), so
     * callers write nothing and the remembered level stands.
     */
    /**
     * Interrupt target (v3.73): a manual pause / rapid skip
     * ends any glide deterministically at its target — the
     * crossfade base when a fade was running, else the
     * glide target — instead of leaving a stale ramp writing
     * volume into the next track or a paused player. Null =
     * nothing to snap (no fade, no glide) or not an
     * interrupt, where the smooth glide stands.
     */
    fun interruptTarget(
        crossfadeBaseVolume: Float?,
        rampTarget: Float?,
        snap: Boolean,
    ): Float? {
        if (!snap) return null
        val target = crossfadeBaseVolume ?: rampTarget
            ?: return null
        return if (target.isNaN()) 0f else target.coerceIn(0f, 1f)
    }

    fun steps(from: Float, to: Float): List<Float> {
        val start = if (from.isNaN()) 0f else from.coerceIn(0f, 1f)
        val end = if (to.isNaN()) 0f else to.coerceIn(0f, 1f)
        if (kotlin.math.abs(end - start) < 0.001f) return emptyList()
        val count = (RAMP_DURATION_MS / RAMP_STEP_MS)
            .toInt().coerceAtLeast(1)
        return (1..count).map { step ->
            if (step == count) {
                end
            } else {
                val t = step.toFloat() / count
                // Smoothstep: gentle at both ends, no click.
                val eased = t * t * (3f - 2f * t)
                (start + (end - start) * eased).coerceIn(0f, 1f)
            }
        }
    }
}

/**
 * Shuffle inside a tagged queue (v3.70 Boundary). The old
 * rebuild shuffled the WHOLE queue around the current song
 * and dropped the queue tag: an Auto-DJ mix silently lost
 * its crossfade (while the UI still claimed the DJ was
 * active) and a Mini Arc silently lost its exact order.
 *
 * Rules now, pure and testable:
 *  - Only the UPCOMING tracks (after the current index) are
 *    reordered; played history and the current track keep
 *    their exact places.
 *  - An Auto-DJ tag is preserved exactly, so the mix and
 *    its active state survive the shuffle truthfully.
 *  - A Mini Arc is an exact-order promise: shuffling is an
 *    EXPLICIT exit from the arc (tag cleared before the
 *    reorder is applied), never a silent order break
 *    still wearing the arc tag.
 *  - A reorder that is not an exact permutation of the
 *    upcoming tracks is refused (original order kept), so
 *    no track can be lost or duplicated by a shuffle bug.
 * An intentionally mixed user playlist is untouched by
 * this policy: it carries no tag and shuffles as before,
 * only upcoming-only.
 */
object TaggedQueueShufflePolicy {

    enum class TagAction {
        /** No tag: plain queue, shuffle as the user asked. */
        PLAIN,

        /** Auto-DJ: keep the exact tag and active state. */
        PRESERVE_AUTO_DJ,

        /** Mini Arc: clear the tag first, then shuffle. */
        EXIT_ARC,
    }

    fun tagAction(tag: String?): TagAction = when {
        TaggedCrossfadePolicy.isAutoDjTag(tag) ->
            TagAction.PRESERVE_AUTO_DJ
        TaggedCrossfadePolicy.isArcTag(tag) ->
            TagAction.EXIT_ARC
        else -> TagAction.PLAIN
    }

    /** Tag the rebuilt queue must carry after a shuffle. */
    fun tagAfterShuffle(tag: String?): String? =
        if (tagAction(tag) == TagAction.PRESERVE_AUTO_DJ) {
            tag
        } else {
            null
        }

    /**
     * [queue] with only its upcoming part replaced by
     * [reorderedUpcoming]. Returns the original queue when
     * the index is unusable or the reorder is not an exact
     * permutation (same ids, same counts) of the upcoming
     * tracks.
     */
    fun shuffledQueue(
        queue: List<Song>,
        currentIndex: Int,
        reorderedUpcoming: List<Song>,
    ): List<Song> {
        if (currentIndex !in queue.indices) return queue
        val upcoming = queue.drop(currentIndex + 1)
        if (upcoming.isEmpty()) return queue
        if (reorderedUpcoming.size != upcoming.size) return queue
        val want = upcoming.groupingBy { it.id }.eachCount()
        val got = reorderedUpcoming.groupingBy { it.id }
            .eachCount()
        if (want != got) return queue
        return queue.take(currentIndex + 1) + reorderedUpcoming
    }
}
