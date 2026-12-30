package com.offerpk.musicdownloader.playback

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * Measures one downloaded file by decoding it read-only with
 * MediaExtractor + MediaCodec and feeding every PCM frame to
 * [LoudnessAccumulator]. The audio file is never written,
 * renamed, or deleted; nothing is stored here — the caller
 * decides whether the result may be saved. Any failure
 * (unreadable file, unsupported layout, decoder surprise,
 * deadline) returns null, which means "unknown": no gain is
 * invented for it.
 */
object LoudnessFileAnalyzer {

    // AudioFormat PCM encoding values, as literals so the
    // 24/32-bit ones work below the API level that named them
    // (same approach as AudioTrimmer).
    private const val PCM_8BIT: Int = 3
    private const val PCM_16BIT: Int = 2
    private const val PCM_FLOAT: Int = 4
    private const val PCM_24BIT_PACKED: Int = 21
    private const val PCM_32BIT: Int = 22

    private fun sampleBytes(encoding: Int): Int? = when (encoding) {
        PCM_8BIT -> 1
        PCM_16BIT -> 2
        PCM_24BIT_PACKED -> 3
        PCM_FLOAT, PCM_32BIT -> 4
        else -> null
    }

    /**
     * Decode and measure [file]. [deadlineMs] is a wall-clock
     * budget; a decoder that cannot finish inside it is abandoned
     * (null) rather than allowed to chew battery forever.
     */
    fun analyze(file: File, deadlineMs: Long): LoudnessMeasurement? {
        if (!file.isFile || file.length() <= 0L) return null
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                if (candidate.getString(MediaFormat.KEY_MIME)
                        ?.startsWith("audio/") == true
                ) {
                    trackIndex = i
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) return null
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: return null
            var sampleRate = format.intOrNull(
                MediaFormat.KEY_SAMPLE_RATE,
            ) ?: return null
            var channels = format.intOrNull(
                MediaFormat.KEY_CHANNEL_COUNT,
            ) ?: return null
            var encoding = format.intOrNull(
                MediaFormat.KEY_PCM_ENCODING,
            ) ?: PCM_16BIT
            if (channels !in 1..2 ||
                sampleRate !in 8_000..192_000 ||
                sampleBytes(encoding) == null
            ) {
                return null
            }
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var accumulator = LoudnessAccumulator(sampleRate, channels)
            var framesFed = 0L
            var leftover = ByteArray(0)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (System.currentTimeMillis() > deadlineMs) return null
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)
                            ?: return null
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(
                                inIndex, 0, size,
                                extractor.sampleTime.coerceAtLeast(0L), 0,
                            )
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex >= 0 -> {
                        if (info.size > 0) {
                            val buffer = codec.getOutputBuffer(outIndex)
                                ?: return null
                            val chunk = ByteArray(info.size)
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            buffer.get(chunk)
                            val combined = if (leftover.isEmpty()) {
                                chunk
                            } else {
                                leftover + chunk
                            }
                            val frameBytes =
                                (sampleBytes(encoding) ?: return null) *
                                    channels
                            val usable = combined.size -
                                (combined.size % frameBytes)
                            leftover = combined.copyOfRange(
                                usable, combined.size,
                            )
                            if (usable > 0) {
                                val frames = decodeFrames(
                                    combined, usable, encoding, channels,
                                ) ?: return null
                                accumulator.addFrames(
                                    frames, 0, usable / frameBytes,
                                )
                                framesFed += usable / frameBytes
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        ) {
                            outputDone = true
                        }
                    }
                    outIndex ==
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // The decoder's real output layout wins
                        // over the container's claim — but only
                        // before any audio was fed; a mid-stream
                        // change would mix two layouts into one
                        // measurement, so that file stays unknown.
                        val outFormat = codec.outputFormat
                        val newRate = outFormat.intOrNull(
                            MediaFormat.KEY_SAMPLE_RATE,
                        ) ?: sampleRate
                        val newChannels = outFormat.intOrNull(
                            MediaFormat.KEY_CHANNEL_COUNT,
                        ) ?: channels
                        val newEncoding = outFormat.intOrNull(
                            MediaFormat.KEY_PCM_ENCODING,
                        ) ?: encoding
                        if (newRate != sampleRate ||
                            newChannels != channels ||
                            newEncoding != encoding
                        ) {
                            if (framesFed > 0L) return null
                            if (newChannels !in 1..2 ||
                                newRate !in 8_000..192_000 ||
                                sampleBytes(newEncoding) == null
                            ) {
                                return null
                            }
                            sampleRate = newRate
                            channels = newChannels
                            encoding = newEncoding
                            accumulator = LoudnessAccumulator(
                                sampleRate, channels,
                            )
                            leftover = ByteArray(0)
                        }
                    }
                }
            }
            return accumulator.finish()
        } catch (e: Exception) {
            // Unreadable/corrupt/unsupported: unknown, never a
            // crash and never a guessed gain.
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun MediaFormat.intOrNull(key: String): Int? =
        if (containsKey(key)) {
            runCatching { getInteger(key) }.getOrNull()
        } else {
            null
        }

    /**
     * Little-endian PCM bytes to interleaved float frames in
     * [-1, 1] (float PCM keeps its true value, including peaks
     * above full scale — the clipping guard needs the real peak,
     * so nothing is clamped here). Null on an unknown encoding.
     */
    private fun decodeFrames(
        bytes: ByteArray,
        usableBytes: Int,
        encoding: Int,
        channels: Int,
    ): FloatArray? {
        val bytesPerSample = sampleBytes(encoding) ?: return null
        val samples = usableBytes / bytesPerSample
        val out = FloatArray(samples)
        for (i in 0 until samples) {
            val offset = i * bytesPerSample
            out[i] = when (encoding) {
                PCM_8BIT ->
                    ((bytes[offset].toInt() and 0xFF) - 128) / 128f
                PCM_16BIT -> {
                    val value = (bytes[offset].toInt() and 0xFF) or
                        ((bytes[offset + 1].toInt() and 0xFF) shl 8)
                    val signed = if (value >= 0x8000) {
                        value - 0x10000
                    } else {
                        value
                    }
                    signed / 32_768f
                }
                PCM_24BIT_PACKED -> {
                    var value = (bytes[offset].toInt() and 0xFF) or
                        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                        ((bytes[offset + 2].toInt() and 0xFF) shl 16)
                    if (value and 0x800000 != 0) value -= 0x1000000
                    value / 8_388_608f
                }
                PCM_32BIT -> readIntLe(bytes, offset) / 2_147_483_648f
                PCM_FLOAT ->
                    Float.fromBits(readIntLe(bytes, offset))
                else -> return null
            }
        }
        // channels only documents the interleave; frame grouping
        // is the accumulator's job.
        require(channels in 1..2)
        return out
    }

    private fun readIntLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}

/**
 * Background loudness analysis for the downloaded library
 * (v2.72). One track at a time on IO, only while normalisation
 * is enabled for that track's section, current/next track first
 * and then the rest of the library oldest-first, with a pause
 * between tracks so playback and downloads keep the phone.
 *
 * Safety rules:
 *  - audio files are only read, never modified or deleted;
 *  - a result is saved only if the file's size + modification
 *    time still match what was measured (a replaced file is
 *    re-measured, never given the old file's gain);
 *  - only the loudness columns move, via a targeted DAO update
 *    that also re-checks the file path;
 *  - a file that fails (corrupt, unsupported, too slow) is
 *    remembered for this process and not retried in a loop; it
 *    simply stays unmeasured, so it plays at gain 1;
 *  - turning the feature (or a section) off stops new analysis
 *    at the next track boundary.
 */
class LoudnessAnalysisManager(
    private val repository: SongRepository,
    private val settings: SettingsStore,
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO,
    )
    private val scanMutex = Mutex()

    @Volatile
    private var priorityIds: List<Long> = emptyList()

    /** "songId:size:modified" fingerprints that failed here. */
    private val failedFingerprints = mutableSetOf<String>()

    /**
     * Ask for a scan, optionally putting [priorityIds] (the
     * playing and next track) at the front. Safe to call often:
     * a scan already running picks the new priorities up, and a
     * scan with nothing to do ends at once.
     */
    fun requestScan(priorityIds: List<Long> = emptyList()) {
        if (priorityIds.isNotEmpty()) {
            this.priorityIds = priorityIds
        }
        if (!settings.loudnessNormalizationEnabled) return
        scope.launch {
            if (!scanMutex.tryLock()) return@launch
            try {
                scanLoop()
            } finally {
                scanMutex.unlock()
            }
        }
    }

    private suspend fun scanLoop() {
        while (settings.loudnessNormalizationEnabled) {
            val candidate = nextCandidate() ?: return
            analyzeAndStore(candidate)
            // Breathe between tracks: this is background work
            // and must never compete with playback.
            delay(BETWEEN_TRACKS_MS)
        }
    }

    private suspend fun nextCandidate(): Song? {
        val priorities = priorityIds
        val songs = repository.getAllSongsOnce()
        return songs
            .filter { song -> isCandidate(song) }
            .minWithOrNull(
                compareBy<Song> { song ->
                    val rank = priorities.indexOf(song.id)
                    if (rank >= 0) rank else Int.MAX_VALUE
                }.thenBy { it.dateAdded },
            )
    }

    private fun isCandidate(song: Song): Boolean {
        // Unknown section (v4.51 Core 8): skipped,
        // never measured under Songs' switch. The
        // playback gain already reads unknown as
        // neutral; analysis now agrees instead of
        // borrowing the Songs setting by default.
        if (!LoudnessCandidatePolicy.isEligible(
                song.category,
            ) { settings.loudnessEnabledForCategory(it) }
        ) {
            return false
        }
        val file = File(song.filePath)
        if (!file.isFile || file.length() <= 0L) return false
        if (LoudnessPolicy.isMeasurementCurrent(
                song.loudnessFileSize,
                song.loudnessFileModifiedAt,
                file.length(),
                file.lastModified(),
            ) && song.loudnessLufs != null &&
            song.loudnessPeakDbfs != null
        ) {
            return false
        }
        val fingerprint = fingerprint(song, file)
        return synchronized(failedFingerprints) {
            fingerprint !in failedFingerprints
        }
    }

    private suspend fun analyzeAndStore(song: Song) {
        val file = File(song.filePath)
        val sizeBefore = file.length()
        val modifiedBefore = file.lastModified()
        val budgetMs = (BASE_BUDGET_MS +
            song.durationSec.coerceIn(0L, MAX_TRACK_SECONDS) * 500L)
            .coerceAtMost(MAX_BUDGET_MS)
        val measurement = LoudnessFileAnalyzer.analyze(
            file,
            System.currentTimeMillis() + budgetMs,
        )
        // The file (or the row's path) may have changed while the
        // decoder ran; only an unchanged file may keep the gain.
        val unchanged = file.isFile &&
            file.length() == sizeBefore &&
            file.lastModified() == modifiedBefore
        if (measurement == null || !unchanged) {
            synchronized(failedFingerprints) {
                failedFingerprints.add(
                    "${song.id}:$sizeBefore:$modifiedBefore",
                )
            }
            return
        }
        repository.setLoudness(
            songId = song.id,
            filePath = song.filePath,
            integratedLufs = measurement.integratedLufs,
            peakDbfs = measurement.peakDbfs,
            measuredAt = System.currentTimeMillis(),
            fileSize = sizeBefore,
            fileModifiedAt = modifiedBefore,
        )
    }

    private fun fingerprint(song: Song, file: File): String =
        "${song.id}:${file.length()}:${file.lastModified()}"

    companion object {
        private const val BETWEEN_TRACKS_MS: Long = 250L
        private const val BASE_BUDGET_MS: Long = 60_000L
        private const val MAX_BUDGET_MS: Long = 300_000L
        private const val MAX_TRACK_SECONDS: Long = 3_600L
    }
}

/**
 * Loudness-analysis eligibility (v4.51 Core 8):
 * only a known section whose own switch is on may
 * be measured. An unknown stored category is
 * skipped outright — it never borrows the Songs
 * switch through a lenient parse.
 */
object LoudnessCandidatePolicy {

    fun isEligible(
        categoryName: String?,
        enabledFor: (ContentCategory) -> Boolean,
    ): Boolean {
        val category =
            ContentCategory.parseStrict(categoryName)
                ?: return false
        return enabledFor(category)
    }
}
