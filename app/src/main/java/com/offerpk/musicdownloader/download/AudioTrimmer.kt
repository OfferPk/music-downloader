package com.offerpk.musicdownloader.download

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import com.offerpk.musicdownloader.playback.SilenceTrimPolicy
import com.offerpk.musicdownloader.playback.SkipRange
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Trims a segment by decoding to 16-bit PCM, then encoding AAC in an
 * M4A (MPEG-4) container: a fraction of the WAV size, and every
 * Android ringtone picker accepts it. WAV stays as a fallback for the
 * rare device whose AAC encoder refuses. The original file is only
 * read, never modified; clips always go to a fresh file name (see
 * [uniqueClipFile]) and an existing output file is never overwritten,
 * so an earlier clip survives a second trim too.
 *
 * Two decoder realities are handled here:
 *  - Some decoders output float PCM (or 8/24/32-bit), not 16-bit.
 *    Copying those bytes as if they were 16-bit would produce a
 *    garbled clip, so every decoded buffer is converted to 16-bit
 *    based on the decoder's reported PCM encoding.
 *  - A long selection decoded into RAM can exhaust memory (a
 *    10-minute stereo clip is over 100 MB of PCM). Decoded PCM is
 *    therefore streamed to a temporary file next to the output and
 *    read back in bounded chunks for encoding / WAV writing, so
 *    memory use stays flat whatever the clip length. The temp file
 *    is always deleted afterwards; only the finished clip remains.
 */
object AudioTrimmer {

    // AudioFormat PCM encoding values. Literals (not the AudioFormat
    // constants) because the 24/32-bit constants only exist from
    // API 31 while minSdk is 26; the values themselves are stable.
    internal const val PCM_ENCODING_16BIT = 2
    internal const val PCM_ENCODING_8BIT = 3
    internal const val PCM_ENCODING_FLOAT = 4
    internal const val PCM_ENCODING_24BIT_PACKED = 21
    internal const val PCM_ENCODING_32BIT = 22

    /** Decoded 16-bit PCM spilled to [tempFile]; caller deletes it. */
    private class DecodedPcm(
        val sampleRate: Int,
        val channels: Int,
        val tempFile: File,
        val totalBytes: Long,
    )

    /**
     * Primary export: AAC/M4A clip. Returns false (leaving no partial
     * file behind) if decoding or encoding fails, so the caller can
     * fall back to [trimToWav].
     */
    fun trimToM4a(source: File, startMs: Long, endMs: Long, output: File): Boolean {
        if (output.exists()) return false
        val pcm = decodePcm(source, startMs, endMs, workDirOf(output))
            ?: return false
        return try {
            encodeAacM4a(pcm, output)
        } finally {
            runCatching { pcm.tempFile.delete() }
        }
    }

    /** Fallback export: uncompressed 16-bit PCM WAV clip. */
    fun trimToWav(source: File, startMs: Long, endMs: Long, output: File): Boolean {
        if (output.exists()) return false
        val pcm = decodePcm(source, startMs, endMs, workDirOf(output))
            ?: return false
        return try {
            output.parentFile?.mkdirs()
            FileOutputStream(output).use { out ->
                out.write(wavHeader(pcm.sampleRate, pcm.channels, pcm.totalBytes))
                BufferedInputStream(FileInputStream(pcm.tempFile)).use { input ->
                    input.copyTo(out, COPY_BUFFER_BYTES)
                }
            }
            val ok = output.exists() && output.length() > 44
            if (!ok) runCatching { output.delete() }
            ok
        } catch (_: Exception) {
            // Only the fresh clip file this call created is removed.
            runCatching { output.delete() }
            false
        } finally {
            runCatching { pcm.tempFile.delete() }
        }
    }


    /**
     * Detect leading/trailing silence (v3.59) by decoding to spilled
     * PCM and scanning 20 ms peak windows. Original is only read.
     * Returns the range worth keeping, or null when no meaningful
     * silence / decode fails. Caller makes a NEW copy with trimToM4a.
     */
    fun detectSilenceRange(source: File, workDir: File): SkipRange? {
        val pcm = decodePcm(source, 0, Long.MAX_VALUE / 2_000, workDir)
            ?: return null
        return try {
            val frameBytes = pcm.channels.coerceAtLeast(1) * 2
            val framesPerWindow = (pcm.sampleRate * SilenceTrimPolicy.WINDOW_MS / 1000)
                .toInt().coerceAtLeast(1)
            val silent = mutableListOf<Boolean>()
            var peak = 0.0
            var framesInWindow = 0
            BufferedInputStream(FileInputStream(pcm.tempFile)).use { input ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                var carry = -1
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    var i = 0
                    if (carry >= 0 && read > 0) {
                        val sample = ((buffer[0].toInt() shl 8) or carry).toShort()
                        peak = maxOf(peak, kotlin.math.abs(sample.toInt()) / 32768.0)
                        i = 1; carry = -1
                        framesInWindow++
                        if (framesInWindow >= framesPerWindow * pcm.channels) {
                            silent += SilenceTrimPolicy.isSilentPeak(peak)
                            peak = 0.0; framesInWindow = 0
                        }
                    }
                    while (i + 1 < read) {
                        val sample = ((buffer[i + 1].toInt() shl 8) or
                            (buffer[i].toInt() and 0xFF)).toShort()
                        peak = maxOf(peak, kotlin.math.abs(sample.toInt()) / 32768.0)
                        i += 2; framesInWindow++
                        if (framesInWindow >= framesPerWindow * pcm.channels) {
                            silent += SilenceTrimPolicy.isSilentPeak(peak)
                            peak = 0.0; framesInWindow = 0
                        }
                    }
                    if (i < read) carry = buffer[i].toInt() and 0xFF
                }
            }
            if (framesInWindow > 0) silent += SilenceTrimPolicy.isSilentPeak(peak)
            val durationMs = if (pcm.sampleRate > 0) {
                (pcm.totalBytes / frameBytes) * 1000L / pcm.sampleRate
            } else 0L
            SilenceTrimPolicy.range(silent, durationMs)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { pcm.tempFile.delete() }
        }
    }

    /**
     * Remix export: decode the whole song (or only the first [limitMs]
     * for a short preview, e.g. 15_000), stream it through [RemixDsp]
     * in bounded chunks so memory stays flat, then encode AAC/M4A
     * exactly like [trimToM4a]. The original is only read and an
     * existing [output] is never overwritten. [onProgress] receives
     * 0..100 (decode/transform/encode phases); if [cancelled] turns
     * true the export stops and leaves no partial output behind.
     * Returns false on any failure so the caller can fall back to
     * [remixToWav] under a fresh file name.
     */
    fun remixToM4a(
        source: File,
        output: File,
        params: RemixParams,
        limitMs: Long? = null,
        onProgress: (Int) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Boolean {
        val transformed = decodeAndRemix(
            source, output, params, limitMs, onProgress, cancelled,
        ) ?: return false
        return try {
            if (cancelled()) {
                false
            } else {
                reportProgress(onProgress, 95)
                val ok = encodeAacM4a(transformed, output)
                if (ok && cancelled()) {
                    // Cancel landed during encoding: the finished
                    // file is still ours to remove, nothing partial
                    // (or unwanted) stays behind.
                    runCatching { output.delete() }
                    false
                } else {
                    if (ok) reportProgress(onProgress, 100)
                    ok
                }
            }
        } finally {
            runCatching { transformed.tempFile.delete() }
        }
    }

    /** Fallback remix export: uncompressed 16-bit PCM WAV. */
    fun remixToWav(
        source: File,
        output: File,
        params: RemixParams,
        limitMs: Long? = null,
        onProgress: (Int) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Boolean {
        val transformed = decodeAndRemix(
            source, output, params, limitMs, onProgress, cancelled,
        ) ?: return false
        return try {
            if (cancelled()) return false
            reportProgress(onProgress, 95)
            output.parentFile?.mkdirs()
            var aborted = false
            FileOutputStream(output).use { out ->
                out.write(
                    wavHeader(
                        transformed.sampleRate,
                        transformed.channels,
                        transformed.totalBytes,
                    ),
                )
                BufferedInputStream(FileInputStream(transformed.tempFile))
                    .use { input ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            if (cancelled()) {
                                aborted = true
                                break
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                        }
                    }
            }
            val ok = !aborted && !cancelled() &&
                output.exists() && output.length() > 44
            if (!ok) runCatching { output.delete() }
            if (ok) reportProgress(onProgress, 100)
            ok
        } catch (_: Exception) {
            // Only the fresh file this call created is removed.
            runCatching { output.delete() }
            false
        } finally {
            runCatching { transformed.tempFile.delete() }
        }
    }

    /**
     * Shared remix front half: decode (first [limitMs] when given,
     * otherwise the whole song) to spilled PCM, then stream-transform
     * it chunk by chunk into a second spill file. Returns the
     * transformed PCM (caller deletes its temp file) or null on
     * failure/cancel, with every temp file cleaned up.
     */
    private fun decodeAndRemix(
        source: File,
        output: File,
        params: RemixParams,
        limitMs: Long?,
        onProgress: (Int) -> Unit,
        cancelled: () -> Boolean,
    ): DecodedPcm? {
        if (output.exists()) return null
        if (limitMs != null && limitMs <= 0) return null
        if (cancelled()) return null
        reportProgress(onProgress, 0)
        // decodePcm multiplies endMs by 1000; this "whole song" end
        // stays far from overflow while covering any real track.
        val endMs = limitMs ?: (Long.MAX_VALUE / 2_000)
        val decoded = decodePcm(source, 0, endMs, workDirOf(output))
            ?: return null
        return try {
            if (cancelled()) {
                null
            } else {
                reportProgress(onProgress, 10)
                transformPcm(
                    decoded, params.sanitized(), workDirOf(output),
                    onProgress, cancelled,
                )
            }
        } finally {
            runCatching { decoded.tempFile.delete() }
        }
    }

    /**
     * Stream [pcm] through [RemixDsp] into a fresh spill file in
     * fixed-size frame chunks (flat memory at any song length),
     * reporting transform progress as 10..90 percent. One
     * [RemixDspState] spans all chunks, so speed/reverb/pan are
     * continuous across chunk boundaries. Null on cancel/failure,
     * with the partial spill file deleted.
     */
    private fun transformPcm(
        pcm: DecodedPcm,
        params: RemixParams,
        workDir: File,
        onProgress: (Int) -> Unit,
        cancelled: () -> Boolean,
    ): DecodedPcm? {
        val frameBytes = pcm.channels * 2 // 16-bit PCM
        val totalFrames = pcm.totalBytes / frameBytes
        if (totalFrames == 0L) return null
        var spill: File? = null
        var success = false
        try {
            workDir.mkdirs()
            val file = File.createTempFile("remix-pcm-", ".tmp", workDir)
            spill = file
            val state = RemixDspState(pcm.sampleRate, pcm.channels)
            val chunkBytes = ByteArray(REMIX_CHUNK_FRAMES * frameBytes)
            val chunkSamples = ShortArray(REMIX_CHUNK_FRAMES * pcm.channels)
            var framesRead = 0L
            var outBytes = 0L
            var lastPercent = 10
            BufferedInputStream(FileInputStream(pcm.tempFile), COPY_BUFFER_BYTES)
                .use { input ->
                    BufferedOutputStream(FileOutputStream(file), COPY_BUFFER_BYTES)
                        .use { out ->
                            while (framesRead < totalFrames) {
                                if (cancelled()) return null
                                val wantFrames = minOf(
                                    REMIX_CHUNK_FRAMES.toLong(),
                                    totalFrames - framesRead,
                                ).toInt()
                                val wantBytes = wantFrames * frameBytes
                                var filled = 0
                                while (filled < wantBytes) {
                                    val read = input.read(
                                        chunkBytes, filled, wantBytes - filled,
                                    )
                                    if (read < 0) break
                                    filled += read
                                }
                                val gotFrames = filled / frameBytes
                                if (gotFrames == 0) break
                                for (i in 0 until gotFrames * pcm.channels) {
                                    chunkSamples[i] = (
                                        (chunkBytes[i * 2].toInt() and 0xFF) or
                                            (chunkBytes[i * 2 + 1].toInt() shl 8)
                                        ).toShort()
                                }
                                val transformed = RemixDsp.process(
                                    if (gotFrames == REMIX_CHUNK_FRAMES) {
                                        chunkSamples
                                    } else {
                                        chunkSamples.copyOf(
                                            gotFrames * pcm.channels,
                                        )
                                    },
                                    pcm.channels,
                                    pcm.sampleRate,
                                    params,
                                    state,
                                )
                                val outChunk = ByteArray(transformed.size * 2)
                                for (i in transformed.indices) {
                                    val value = transformed[i].toInt()
                                    outChunk[i * 2] = (value and 0xFF).toByte()
                                    outChunk[i * 2 + 1] =
                                        ((value shr 8) and 0xFF).toByte()
                                }
                                out.write(outChunk)
                                outBytes += outChunk.size
                                framesRead += gotFrames
                                val percent = 10 +
                                    (framesRead * 80 / totalFrames).toInt()
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    reportProgress(onProgress, percent)
                                }
                                if (gotFrames < wantFrames) break
                            }
                        }
                }
            if (outBytes == 0L || cancelled()) return null
            success = true
            return DecodedPcm(pcm.sampleRate, pcm.channels, file, outBytes)
        } catch (_: Exception) {
            return null
        } finally {
            if (!success) runCatching { spill?.delete() }
        }
    }

    /** Progress callbacks must never break an export. */
    private fun reportProgress(onProgress: (Int) -> Unit, percent: Int) {
        runCatching { onProgress(percent.coerceIn(0, 100)) }
    }

    private fun workDirOf(output: File): File =
        output.absoluteFile.parentFile ?: File(".")

    /** AAC bit rate by channel count: plenty for a ringtone/clip. */
    fun aacBitRate(channels: Int): Int = when {
        channels <= 1 -> 96_000
        channels == 2 -> 160_000
        else -> 192_000
    }

    /** MediaStore MIME type for a clip file name. */
    fun clipMimeType(fileName: String): String = when {
        fileName.endsWith(".m4a", ignoreCase = true) -> "audio/mp4"
        fileName.endsWith(".wav", ignoreCase = true) -> "audio/wav"
        else -> "audio/*"
    }

    /**
     * First free "<stem>.<extension>" in [dir], then "<stem> (2).",
     * "<stem> (3)." ... so saving a clip never overwrites an older one.
     */
    fun uniqueClipFile(dir: File, stem: String, extension: String): File {
        var candidate = File(dir, "$stem.$extension")
        var suffix = 2
        while (candidate.exists()) {
            candidate = File(dir, "$stem ($suffix).$extension")
            suffix++
        }
        return candidate
    }

    /** Bytes per sample for a PCM [encoding], or null if unknown. */
    internal fun pcmSampleBytes(encoding: Int): Int? = when (encoding) {
        PCM_ENCODING_8BIT -> 1
        PCM_ENCODING_16BIT -> 2
        PCM_ENCODING_24BIT_PACKED -> 3
        PCM_ENCODING_FLOAT, PCM_ENCODING_32BIT -> 4
        else -> null
    }

    /**
     * Convert little-endian PCM [input] in [encoding] to 16-bit
     * little-endian PCM. A trailing partial sample is dropped (the
     * caller carries it over to the next decoder buffer). Returns
     * null for an encoding we do not understand, so the trim fails
     * cleanly instead of saving a garbled clip. Float samples are
     * clamped to [-1, 1] and NaN becomes silence.
     */
    internal fun convertPcmTo16Bit(input: ByteArray, encoding: Int): ByteArray? {
        val sampleBytes = pcmSampleBytes(encoding) ?: return null
        val samples = input.size / sampleBytes
        if (encoding == PCM_ENCODING_16BIT) {
            return input.copyOf(samples * 2)
        }
        val out = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val offset = i * sampleBytes
            val value = when (encoding) {
                PCM_ENCODING_8BIT ->
                    // 8-bit PCM is unsigned, centred on 128.
                    ((input[offset].toInt() and 0xFF) - 128) shl 8
                PCM_ENCODING_24BIT_PACKED -> {
                    var v = (input[offset].toInt() and 0xFF) or
                        ((input[offset + 1].toInt() and 0xFF) shl 8) or
                        ((input[offset + 2].toInt() and 0xFF) shl 16)
                    if (v and 0x800000 != 0) v -= 0x1000000
                    v shr 8
                }
                PCM_ENCODING_32BIT -> readIntLe(input, offset) shr 16
                PCM_ENCODING_FLOAT -> {
                    val f = Float.fromBits(readIntLe(input, offset))
                    when {
                        f.isNaN() -> 0
                        else -> (f.coerceIn(-1f, 1f) * 32_767f).roundToInt()
                    }
                }
                else -> return null
            }
            out[i * 2] = (value and 0xFF).toByte()
            out[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun readIntLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun decodePcm(
        source: File,
        startMs: Long,
        endMs: Long,
        workDir: File,
    ): DecodedPcm? {
        if (!source.exists() || endMs <= startMs) return null
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var tempFile: File? = null
        var success = false
        try {
            extractor.setDataSource(source.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) return null
            extractor.selectTrack(trackIndex)
            extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            // Decoders that do not report an encoding output 16-bit.
            var encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                PCM_ENCODING_16BIT
            }
            workDir.mkdirs()
            val spill = File.createTempFile("trim-pcm-", ".tmp", workDir)
            tempFile = spill
            var pcmBytes = 0L
            // A decoder buffer could in principle split a sample;
            // carry the partial bytes into the next buffer.
            var leftover = ByteArray(0)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            BufferedOutputStream(FileOutputStream(spill), COPY_BUFFER_BYTES)
                .use { out ->
                    while (!outputDone) {
                        if (!inputDone) {
                            val inIndex = codec.dequeueInputBuffer(10_000)
                            if (inIndex >= 0) {
                                val buffer = codec.getInputBuffer(inIndex)!!
                                val size = extractor.readSampleData(buffer, 0)
                                val timeUs = extractor.sampleTime
                                if (size < 0 || timeUs > endMs * 1000) {
                                    codec.queueInputBuffer(
                                        inIndex, 0, 0, 0,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                    )
                                    inputDone = true
                                } else {
                                    codec.queueInputBuffer(inIndex, 0, size, timeUs, 0)
                                    extractor.advance()
                                }
                            }
                        }
                        val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                        when {
                            outIndex >= 0 -> {
                                if (info.size > 0 &&
                                    info.presentationTimeUs in
                                    startMs * 1000..endMs * 1000
                                ) {
                                    val buffer = codec.getOutputBuffer(outIndex)!!
                                    val chunk = ByteArray(info.size)
                                    buffer.position(info.offset)
                                    buffer.limit(info.offset + info.size)
                                    buffer.get(chunk)
                                    val combined = if (leftover.isEmpty()) {
                                        chunk
                                    } else {
                                        leftover + chunk
                                    }
                                    val sampleBytes = pcmSampleBytes(encoding)
                                        ?: throw IllegalStateException(
                                            "unknown PCM encoding $encoding",
                                        )
                                    val usable = combined.size -
                                        (combined.size % sampleBytes)
                                    leftover = combined.copyOfRange(
                                        usable, combined.size,
                                    )
                                    if (encoding == PCM_ENCODING_16BIT) {
                                        out.write(combined, 0, usable)
                                        pcmBytes += usable
                                    } else {
                                        val converted = convertPcmTo16Bit(
                                            combined.copyOf(usable), encoding,
                                        ) ?: throw IllegalStateException(
                                            "unknown PCM encoding $encoding",
                                        )
                                        out.write(converted)
                                        pcmBytes += converted.size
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
                                // The decoder's real output rate/channels/
                                // encoding win over the container's claim
                                // (e.g. a downmix, or float PCM output).
                                val outFormat = codec.outputFormat
                                val newRate = if (
                                    outFormat.containsKey(
                                        MediaFormat.KEY_SAMPLE_RATE,
                                    )
                                ) {
                                    outFormat.getInteger(
                                        MediaFormat.KEY_SAMPLE_RATE,
                                    )
                                } else {
                                    sampleRate
                                }
                                val newChannels = if (
                                    outFormat.containsKey(
                                        MediaFormat.KEY_CHANNEL_COUNT,
                                    )
                                ) {
                                    outFormat.getInteger(
                                        MediaFormat.KEY_CHANNEL_COUNT,
                                    )
                                } else {
                                    channels
                                }
                                val newEncoding = if (
                                    outFormat.containsKey(
                                        MediaFormat.KEY_PCM_ENCODING,
                                    )
                                ) {
                                    outFormat.getInteger(
                                        MediaFormat.KEY_PCM_ENCODING,
                                    )
                                } else {
                                    encoding
                                }
                                if (pcmBytes > 0 &&
                                    (newRate != sampleRate ||
                                        newChannels != channels ||
                                        newEncoding != encoding)
                                ) {
                                    // Format changed mid-clip: the PCM
                                    // already spilled no longer matches,
                                    // so fail rather than save garbage.
                                    throw IllegalStateException(
                                        "decoder format changed mid-clip",
                                    )
                                }
                                sampleRate = newRate
                                channels = newChannels
                                encoding = newEncoding
                                leftover = ByteArray(0)
                            }
                        }
                    }
                }
            if (pcmBytes == 0L || sampleRate <= 0 || channels <= 0) return null
            success = true
            return DecodedPcm(sampleRate, channels, spill, pcmBytes)
        } catch (_: Exception) {
            return null
        } finally {
            if (!success) runCatching { tempFile?.delete() }
            runCatching { codec?.stop(); codec?.release() }
            extractor.release()
        }
    }

    private fun encodeAacM4a(pcm: DecodedPcm, output: File): Boolean {
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var pcmInput: BufferedInputStream? = null
        var success = false
        try {
            val frameBytes = pcm.channels * 2 // 16-bit PCM
            // Drop a trailing partial frame; the encoder needs whole ones.
            val usableBytes = pcm.totalBytes - (pcm.totalBytes % frameBytes)
            if (usableBytes == 0L) return false
            output.parentFile?.mkdirs()
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, pcm.sampleRate, pcm.channels,
            ).apply {
                setInteger(
                    MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC,
                )
                setInteger(MediaFormat.KEY_BIT_RATE, aacBitRate(pcm.channels))
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            muxer = MediaMuxer(
                output.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            )
            // Stream the spilled PCM in bounded chunks instead of
            // holding the whole clip in memory.
            val input = BufferedInputStream(
                FileInputStream(pcm.tempFile), COPY_BUFFER_BYTES,
            )
            pcmInput = input
            val scratch = ByteArray(COPY_BUFFER_BYTES)

            var bytesFed = 0L
            var trackIndex = -1
            var lastPtsUs = -1L
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = encoder.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = encoder.getInputBuffer(inIndex)!!
                        buffer.clear()
                        var want = minOf(
                            buffer.capacity(),
                            scratch.size,
                            (usableBytes - bytesFed)
                                .coerceAtMost(Int.MAX_VALUE.toLong())
                                .toInt(),
                        )
                        // Keep every input buffer frame-aligned.
                        want -= want % frameBytes
                        var written = 0
                        while (written < want) {
                            val read = input.read(
                                scratch, written, want - written,
                            )
                            if (read < 0) break
                            written += read
                        }
                        if (written > 0) buffer.put(scratch, 0, written)
                        val ptsUs = (bytesFed / frameBytes) * 1_000_000L /
                            pcm.sampleRate
                        bytesFed += written
                        // written == 0 means the spill file ended early;
                        // signal EOS instead of queueing empty buffers
                        // forever.
                        val last = bytesFed >= usableBytes || written == 0
                        encoder.queueInputBuffer(
                            inIndex, 0, written, ptsUs,
                            if (last) {
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            } else {
                                0
                            },
                        )
                        if (last) inputDone = true
                    }
                }
                val outIndex = encoder.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!muxerStarted) { "encoder format changed twice" }
                        trackIndex = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outIndex >= 0 -> {
                        val buffer = encoder.getOutputBuffer(outIndex)!!
                        if (info.size > 0 && muxerStarted &&
                            info.flags and
                            MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                        ) {
                            // Some encoders report a negative first PTS
                            // (priming delay); MediaMuxer needs PTS >= 0
                            // and strictly increasing.
                            if (info.presentationTimeUs <= lastPtsUs) {
                                info.presentationTimeUs = lastPtsUs +
                                    1024L * 1_000_000L / pcm.sampleRate
                            }
                            lastPtsUs = info.presentationTimeUs
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIndex, buffer, info)
                        }
                        encoder.releaseOutputBuffer(outIndex, false)
                        if (info.flags and
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        ) {
                            outputDone = true
                        }
                    }
                }
            }
            if (!muxerStarted) return false
            muxer.stop()
            muxerStarted = false
            success = output.exists() && output.length() > 0
            return success
        } catch (_: Exception) {
            return false
        } finally {
            runCatching { pcmInput?.close() }
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { encoder?.stop(); encoder?.release() }
            if (!success) {
                // Remove only the partial clip this call created (the
                // caller checked the name was free); the caller then
                // falls back to WAV under a fresh name.
                runCatching { output.delete() }
            }
        }
    }

    internal fun wavHeader(sampleRate: Int, channels: Int, dataBytes: Long): ByteArray {
        val byteRate = sampleRate * channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt((36 + dataBytes).toInt())
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort((channels * 2).toShort())
        header.putShort(16)
        header.put("data".toByteArray())
        header.putInt(dataBytes.toInt())
        return header.array()
    }

    fun formatTimestamp(ms: Long): String {
        val totalSeconds = ms / 1000
        return "%02d:%02d.%03d".format(
            totalSeconds / 60, totalSeconds % 60, ms % 1000,
        )
    }

    private const val COPY_BUFFER_BYTES = 64 * 1024

    // Remix transform chunk: ~0.19 s of audio per DSP call, small
    // enough for responsive progress/cancel, large enough to be fast.
    private const val REMIX_CHUNK_FRAMES = 8_192
}
