package com.offerpk.musicdownloader.podcast

import android.content.Context
import android.content.SharedPreferences
import com.offerpk.musicdownloader.download.SavedPodcast
import com.offerpk.musicdownloader.playback.EqOutputRoute
import com.offerpk.musicdownloader.playback.SkipRange
import com.offerpk.musicdownloader.playback.SkipRangePolicy
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import com.offerpk.musicdownloader.playback.VolumeBoostPolicy
import java.security.MessageDigest
import java.util.Locale

/**
 * Per-show podcast playback preferences (v4.59 slice A):
 * speed, intro skip, outro skip and volume gain remembered
 * per show instead of one global podcast speed.
 *
 * Phone-only by design: its own SharedPreferences file,
 * deliberately unknown to backup export, cloud backup
 * (sharedpref is excluded there) and Gemini/AI. Nothing
 * here ever leaves the phone, and no episode, file or
 * library row is ever touched by these settings — they
 * only shape how a podcast item plays.
 *
 * [speed] null means "use the global podcast speed"
 * (the saved-podcast speed chip value). Intro/outro are
 * seconds; outro is duration-relative (seconds before
 * the end), so one choice fits every episode length.
 */
data class PodcastShowPref(
    val speed: Float? = null,
    val introSec: Int = 0,
    val outroSec: Int = 0,
    val gainDb: Float = 0f,
) {
    val isDefault: Boolean
        get() = speed == null && introSec == 0 &&
            outroSec == 0 && gainDb == 0f
}

object PodcastShowPrefPolicy {

    /** Intro/outro choices offered on the show card. */
    val SKIP_SEC_CHOICES = listOf(0, 15, 30, 45, 60, 90, 120)

    /** Hard cap whatever a stored/corrupt value claims. */
    const val MAX_SKIP_SEC = 300

    /** Gain choices reuse the volume-boost presets. */
    val GAIN_CHOICES: List<Float> = VolumeBoostPolicy.PRESETS

    /**
     * Show-name normalisation for keying: bidi marks off,
     * case folded, whitespace collapsed. Blank and the
     * resolver's "Unknown artist" placeholder are not a
     * show, so they key nothing (global fallback).
     */
    fun normalizeShow(show: String?): String? {
        val clean = show.orEmpty()
            .replace("\u2068", "").replace("\u2069", "")
            .trim().lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")
        return clean.takeIf {
            it.isNotBlank() && it != "unknown artist"
        }
    }

    /**
     * Stable key for one show: the subscription URL when
     * the episode came from a subscription (exact identity,
     * case preserved — playlist ids are case-sensitive),
     * else the normalised show name, else null (no known
     * show: global fallback, nothing stored).
     */
    fun keyFor(subscriptionUrl: String?, show: String?): String? {
        val url = subscriptionUrl?.trim()?.trimEnd('/')
            ?.takeIf { it.isNotBlank() }
        if (url != null) return "url:$url"
        return normalizeShow(show)?.let { "show:$it" }
    }

    /** Every stored value re-capped through the shared policies. */
    fun sanitize(pref: PodcastShowPref): PodcastShowPref =
        PodcastShowPref(
            speed = pref.speed?.takeIf { it.isFinite() && it > 0f }
                ?.let {
                    StreamRecoveryPolicy.sanitizeSpeed(
                        it, SavedPodcast.SPEEDS,
                    )
                },
            introSec = pref.introSec.coerceIn(0, MAX_SKIP_SEC),
            outroSec = pref.outroSec.coerceIn(0, MAX_SKIP_SEC),
            gainDb = VolumeBoostPolicy.sanitize(pref.gainDb),
        )

    /** Per-show speed wins; otherwise the global podcast speed. */
    fun effectiveSpeed(
        pref: PodcastShowPref?,
        globalSpeed: Float,
    ): Float = sanitize(pref ?: PodcastShowPref()).speed
        ?: StreamRecoveryPolicy.sanitizeSpeed(
            globalSpeed, SavedPodcast.SPEEDS,
        )

    /**
     * Intro/outro as a [SkipRange] for one episode length,
     * sanitised by [SkipRangePolicy] exactly like a library
     * song's range: an intro at/past the end, an outro that
     * would leave under a second, or intro+outro swallowing
     * a short episode all degrade to the safe side instead
     * of making the episode unplayable. Unknown duration
     * keeps the intro (entry still lands after it once the
     * player knows the length) and drops the outro, which
     * is meaningless without an end.
     */
    fun skipRange(
        pref: PodcastShowPref?,
        durationMs: Long,
    ): SkipRange {
        val clean = sanitize(pref ?: PodcastShowPref())
        val startMs = clean.introSec.takeIf { it > 0 }
            ?.let { it * 1_000L }
        val endMs = clean.outroSec.takeIf { it > 0 }
            ?.takeIf { durationMs > 0L }
            ?.let { durationMs - it * 1_000L }
        if (durationMs <= 0L) {
            // SkipRangePolicy would coerce a start into a
            // zero duration and drop it; keep the raw intro
            // so entry/monitor can apply it when the real
            // duration lands. Outro stays off until then.
            return SkipRange(startMs = startMs, endMs = null)
        }
        return SkipRangePolicy.sanitize(startMs, endMs, durationMs)
    }

    /**
     * Where playback enters: a resume/seek point inside the
     * episode wins over the intro skip (the same rule as
     * library songs); only an entry at/before the intro is
     * moved to the intro end.
     */
    fun entryPosition(
        pref: PodcastShowPref?,
        requestedMs: Long,
        durationMs: Long,
    ): Long = SkipRangePolicy.entryPosition(
        skipRange(pref, durationMs), requestedMs, durationMs,
    )

    /** True when [positionMs] reached this show's outro end. */
    fun outroReached(
        pref: PodcastShowPref?,
        positionMs: Long,
        durationMs: Long,
    ): Boolean {
        if (durationMs <= 0L) return false
        return SkipRangePolicy.shouldAdvance(
            skipRange(pref, durationMs), positionMs, durationMs,
        )
    }

    /**
     * Linear gain for the loudness stage: per-show dB capped
     * by route (speaker gentler) and by the shared combined
     * cap for an unmeasured stream, limiter downstream as
     * always. 0 dB is exactly 1 — no change.
     */
    fun gainLinear(
        pref: PodcastShowPref?,
        route: EqOutputRoute,
    ): Float {
        val clean = sanitize(pref ?: PodcastShowPref())
        val db = VolumeBoostPolicy.effectiveDb(
            perSongDb = clean.gainDb,
            routeDefaultDb = 0f,
            route = route,
        )
        return VolumeBoostPolicy.linear(
            VolumeBoostPolicy.combinedGainDb(0.0, db, null),
        )
    }
}

/** Tolerant one-line codec: `speed|introSec|outroSec|gainDb`. */
object PodcastShowPrefCodec {

    fun encode(pref: PodcastShowPref): String {
        val clean = PodcastShowPrefPolicy.sanitize(pref)
        return listOf(
            clean.speed?.toString().orEmpty(),
            clean.introSec.toString(),
            clean.outroSec.toString(),
            clean.gainDb.toString(),
        ).joinToString("|")
    }

    fun decode(raw: String?): PodcastShowPref? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split("|")
        if (parts.size < 4) return null
        return PodcastShowPrefPolicy.sanitize(
            PodcastShowPref(
                speed = parts[0].toFloatOrNull(),
                introSec = parts[1].toIntOrNull() ?: 0,
                outroSec = parts[2].toIntOrNull() ?: 0,
                gainDb = parts[3].toFloatOrNull() ?: 0f,
            ),
        )
    }
}

/**
 * Phone-only per-show store. Keys are SHA-256 of the show
 * key, so no show name or subscription URL sits in the
 * prefs file as a readable key and key length is bounded.
 * A pref back at every default removes its entry — no
 * husk, and the show simply follows the global speed
 * again. Read-modify-write under one lock.
 */
class PodcastShowPrefsStore(private val prefs: SharedPreferences) {

    /** Stored pref for this show, or null (global fallback). */
    fun read(
        subscriptionUrl: String?,
        show: String?,
    ): PodcastShowPref? {
        val key = PodcastShowPrefPolicy
            .keyFor(subscriptionUrl, show) ?: return null
        return synchronized(LOCK) {
            PodcastShowPrefCodec.decode(
                prefs.getString(storageKey(key), null),
            )
        }
    }

    /**
     * Save [pref] for this show. Returns false when there
     * is no known show to key it to (nothing stored — the
     * caller keeps the global behaviour instead).
     */
    fun write(
        subscriptionUrl: String?,
        show: String?,
        pref: PodcastShowPref,
    ): Boolean {
        val key = PodcastShowPrefPolicy
            .keyFor(subscriptionUrl, show) ?: return false
        val clean = PodcastShowPrefPolicy.sanitize(pref)
        synchronized(LOCK) {
            val editor = prefs.edit()
            if (clean.isDefault) {
                editor.remove(storageKey(key))
            } else {
                editor.putString(
                    storageKey(key),
                    PodcastShowPrefCodec.encode(clean),
                )
            }
            editor.apply()
        }
        return true
    }

    companion object {
        /** Own prefs file: never a backup/AI source. */
        const val PREFS = "podcast_show_prefs"
        private const val KEY_PREFIX = "show_"
        private val LOCK = Any()

        fun storageKey(showKey: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(showKey.toByteArray(Charsets.UTF_8))
            return KEY_PREFIX + digest.joinToString("") {
                "%02x".format(it)
            }
        }

        fun fromContext(context: Context): PodcastShowPrefsStore =
            PodcastShowPrefsStore(
                context.getSharedPreferences(
                    PREFS, Context.MODE_PRIVATE,
                ),
            )
    }
}
