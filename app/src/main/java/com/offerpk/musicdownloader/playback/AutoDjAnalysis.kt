package com.offerpk.musicdownloader.playback

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * Auto-DJ tempo/energy measurement (v3.60). Decodes only the
 * middle 30-45 seconds of a downloaded file, read-only, with
 * MediaExtractor + MediaCodec (the same approach as loudness),
 * mixes to mono and hands the window to [AutoDjAnalysisMath].
 * The audio file is never written, renamed or deleted; any
 * failure returns null = unknown, never a guessed tempo.
 */
object AutoDjFileAnalyzer {

    private const val PCM_8BIT: Int = 3
    private const val PCM_16BIT: Int = 2
    private const val PCM_FLOAT: Int = 4
    private const val PCM_24BIT_PACKED: Int = 21
    private const val PCM_32BIT: Int = 22

    /** Window taken from the middle of the track. */
    const val WINDOW_SECONDS: Long = 45L

    private fun sampleBytes(encoding: Int): Int? = when (encoding) {
        PCM_8BIT -> 1
        PCM_16BIT -> 2
        PCM_24BIT_PACKED -> 3
        PCM_FLOAT, PCM_32BIT -> 4
        else -> null
    }

    fun analyze(file: File, deadlineMs: Long): AutoDjMeasurement? {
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
            // Middle window: skip intro/outro, where tempo and
            // energy lie about the track. Short tracks decode
            // from the start; the math refuses too-short audio.
            val durationUs = format.longOrNull(
                MediaFormat.KEY_DURATION,
            ) ?: 0L
            val windowUs = WINDOW_SECONDS * 1_000_000L
            if (durationUs > windowUs) {
                extractor.seekTo(
                    (durationUs - windowUs) / 2,
                    MediaExtractor.SEEK_TO_CLOSEST_SYNC,
                )
            }
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val maxFrames = (sampleRate * WINDOW_SECONDS).toInt()
            var mono = FloatArray(maxFrames)
            var framesFed = 0
            var leftover = ByteArray(0)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone && framesFed < maxFrames) {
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
                                val frames = decodeMono(
                                    combined, usable, encoding, channels,
                                ) ?: return null
                                val take = minOf(
                                    frames.size, maxFrames - framesFed,
                                )
                                frames.copyInto(mono, framesFed, 0, take)
                                framesFed += take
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
                            // A layout change mid-window would mix
                            // two readings into one tempo.
                            if (framesFed > 0) return null
                            if (newChannels !in 1..2 ||
                                newRate !in 8_000..192_000 ||
                                sampleBytes(newEncoding) == null
                            ) {
                                return null
                            }
                            sampleRate = newRate
                            channels = newChannels
                            encoding = newEncoding
                            mono = FloatArray(
                                (sampleRate * WINDOW_SECONDS).toInt(),
                            )
                            leftover = ByteArray(0)
                        }
                    }
                }
            }
            if (framesFed <= 0) return null
            return AutoDjAnalysisMath.measure(
                mono.copyOf(framesFed), sampleRate,
            )
        } catch (e: Exception) {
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

    private fun MediaFormat.longOrNull(key: String): Long? =
        if (containsKey(key)) {
            runCatching { getLong(key) }.getOrNull()
        } else {
            null
        }

    /** Little-endian PCM bytes to mono float frames in [-1, 1]. */
    private fun decodeMono(
        bytes: ByteArray,
        usableBytes: Int,
        encoding: Int,
        channels: Int,
    ): FloatArray? {
        val bytesPerSample = sampleBytes(encoding) ?: return null
        val frames = usableBytes / (bytesPerSample * channels)
        val out = FloatArray(frames)
        for (frame in 0 until frames) {
            var sum = 0f
            for (channel in 0 until channels) {
                val offset =
                    (frame * channels + channel) * bytesPerSample
                sum += when (encoding) {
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
                    PCM_FLOAT -> Float.fromBits(readIntLe(bytes, offset))
                    else -> return null
                }
            }
            out[frame] = sum / channels
        }
        return out
    }

    private fun readIntLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}

/** Live scan progress for the Auto-DJ screen. */
data class AutoDjScanState(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val currentTitle: String? = null,
)

/**
 * Background Auto-DJ scan (v3.60): one track at a time on IO,
 * with a pause between tracks so playback/downloads keep the
 * phone. Progress is visible and the scan can be stopped; a
 * measured track is never re-measured while its file is the
 * same, and a failed file is remembered for this process
 * instead of being retried in a loop. Audio is only read.
 */
/**
 * Measurement fingerprint truth (v3.79): a stored
 * BPM/energy speaks only for the exact file it was
 * measured on. When the file on disk differs in size
 * or modified time, the measurement is unknown until
 * re-measured — never dressed as the new file's tempo.
 * Reference (content://) rows and rows with no stored
 * fingerprint keep their previous reading (zero
 * regression); nothing is deleted.
 */
object DjFingerprint {
    fun matches(song: Song): Boolean {
        val size = song.djFileSize ?: return true
        val modified = song.djFileModifiedAt ?: return true
        if (com.offerpk.musicdownloader.data
                .LibraryImportPlanner
                .isReferencePath(song.filePath)
        ) {
            return true
        }
        val file = File(song.filePath)
        if (!file.isFile) return false
        return size == file.length() &&
            modified == file.lastModified()
    }
}

class AutoDjAnalysisManager(
    private val repository: SongRepository,
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO,
    )
    private val scanMutex = Mutex()
    private var scanJob: Job? = null

    private val _state = MutableStateFlow(AutoDjScanState())
    val state: StateFlow<AutoDjScanState> = _state.asStateFlow()

    /** "songId:size:modified" fingerprints that failed here. */
    private val failedFingerprints = mutableSetOf<String>()

    /** True when [song] still needs measuring for its file. */
    fun needsAnalysis(song: Song): Boolean {
        val file = File(song.filePath)
        if (!file.isFile || file.length() <= 0L) return false
        // v3.72: a measurement for this exact file still goes
        // stale with age (or unknown age on a legacy row). It
        // is ignored and re-measured in place — the file and
        // the stored row are never deleted.
        val current = AutoDjFreshness.isFresh(
            song.djBpm, song.djAnalyzedAt,
            System.currentTimeMillis(),
        ) &&
            song.djFileSize == file.length() &&
            song.djFileModifiedAt == file.lastModified()
        if (current) return false
        val fingerprint = "${song.id}:${file.length()}:" +
            file.lastModified()
        return synchronized(failedFingerprints) {
            fingerprint !in failedFingerprints
        }
    }

    /**
     * Start (or keep) a scan over [songs] — the pool the user
     * is looking at first, so their mix becomes known first.
     * Safe to tap twice: a running scan is not duplicated.
     */
    fun requestScan(songs: List<Song>) {
        if (_state.value.running) return
        scanJob = scope.launch {
            if (!scanMutex.tryLock()) return@launch
            try {
                val candidates = songs.filter { needsAnalysis(it) }
                _state.value = AutoDjScanState(
                    running = true, done = 0, total = candidates.size,
                )
                var done = 0
                for (candidate in candidates) {
                    // Fresh row each turn: the file or category
                    // may have moved while earlier tracks ran.
                    val fresh = repository.getAllSongsOnce()
                        .firstOrNull { it.id == candidate.id }
                    if (fresh != null && needsAnalysis(fresh)) {
                        _state.value = _state.value.copy(
                            currentTitle = fresh.title,
                        )
                        analyzeAndStore(fresh)
                    }
                    done++
                    _state.value = _state.value.copy(done = done)
                    delay(BETWEEN_TRACKS_MS)
                }
            } finally {
                _state.value = _state.value.copy(
                    running = false, currentTitle = null,
                )
                scanMutex.unlock()
            }
        }
    }

    /** Stop at the next track boundary; measured tracks stay. */
    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        _state.value = _state.value.copy(
            running = false, currentTitle = null,
        )
    }

    private suspend fun analyzeAndStore(song: Song) {
        val file = File(song.filePath)
        val sizeBefore = file.length()
        val modifiedBefore = file.lastModified()
        val measurement = AutoDjFileAnalyzer.analyze(
            file,
            System.currentTimeMillis() + BUDGET_MS,
        )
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
        repository.setDjMeasurement(
            songId = song.id,
            filePath = song.filePath,
            bpm = measurement.bpm,
            energy = measurement.energy,
            confidence = measurement.confidence,
            analyzedAt = System.currentTimeMillis(),
            fileSize = sizeBefore,
            fileModifiedAt = modifiedBefore,
        )
    }

    companion object {
        private const val BETWEEN_TRACKS_MS: Long = 200L
        private const val BUDGET_MS: Long = 90_000L
    }
}
