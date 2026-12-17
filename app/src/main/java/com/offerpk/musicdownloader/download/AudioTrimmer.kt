package com.offerpk.musicdownloader.download

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Trims a segment by decoding to 16-bit PCM, then encoding AAC in an
 * M4A (MPEG-4) container: a fraction of the WAV size, and every
 * Android ringtone picker accepts it. WAV stays as a fallback for the
 * rare device whose AAC encoder refuses. The original file is only
 * read, never modified; clips always go to a fresh file name (see
 * [uniqueClipFile]) and an existing output file is never overwritten,
 * so an earlier clip survives a second trim too.
 */
object AudioTrimmer {

    private class DecodedPcm(
        val sampleRate: Int,
        val channels: Int,
        val chunks: List<ByteArray>,
        val totalBytes: Long,
    )

    /**
     * Primary export: AAC/M4A clip. Returns false (leaving no partial
     * file behind) if decoding or encoding fails, so the caller can
     * fall back to [trimToWav].
     */
    fun trimToM4a(source: File, startMs: Long, endMs: Long, output: File): Boolean {
        if (output.exists()) return false
        val pcm = decodePcm(source, startMs, endMs) ?: return false
        return encodeAacM4a(pcm, output)
    }

    /** Fallback export: uncompressed 16-bit PCM WAV clip. */
    fun trimToWav(source: File, startMs: Long, endMs: Long, output: File): Boolean {
        if (output.exists()) return false
        val pcm = decodePcm(source, startMs, endMs) ?: return false
        return try {
            output.parentFile?.mkdirs()
            FileOutputStream(output).use { out ->
                out.write(wavHeader(pcm.sampleRate, pcm.channels, pcm.totalBytes))
                pcm.chunks.forEach { out.write(it) }
            }
            output.exists() && output.length() > 44
        } catch (_: Exception) {
            // Only the fresh clip file this call created is removed.
            runCatching { output.delete() }
            false
        }
    }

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

    private fun decodePcm(source: File, startMs: Long, endMs: Long): DecodedPcm? {
        if (!source.exists() || endMs <= startMs) return null
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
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
            val pcm = mutableListOf<ByteArray>()
            var pcmBytes = 0L
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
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
                            info.presentationTimeUs in startMs * 1000..endMs * 1000
                        ) {
                            val buffer = codec.getOutputBuffer(outIndex)!!
                            val chunk = ByteArray(info.size)
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            buffer.get(chunk)
                            pcm.add(chunk)
                            pcmBytes += chunk.size
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // The decoder's real output rate/channels win over
                        // the container's claim (e.g. a downmix).
                        val outFormat = codec.outputFormat
                        if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFormat.getInteger(
                                MediaFormat.KEY_SAMPLE_RATE,
                            )
                        }
                        if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFormat.getInteger(
                                MediaFormat.KEY_CHANNEL_COUNT,
                            )
                        }
                    }
                }
            }
            if (pcmBytes == 0L || sampleRate <= 0 || channels <= 0) return null
            return DecodedPcm(sampleRate, channels, pcm, pcmBytes)
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { codec?.stop(); codec?.release() }
            extractor.release()
        }
    }

    private fun encodeAacM4a(pcm: DecodedPcm, output: File): Boolean {
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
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

            val frameBytes = pcm.channels * 2 // 16-bit PCM
            // Drop a trailing partial frame; the encoder needs whole ones.
            val usableBytes = pcm.totalBytes - (pcm.totalBytes % frameBytes)
            if (usableBytes == 0L) return false
            var chunkIndex = 0
            var chunkOffset = 0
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
                        var written = 0
                        while (written < buffer.capacity() &&
                            bytesFed + written < usableBytes &&
                            chunkIndex < pcm.chunks.size
                        ) {
                            val chunk = pcm.chunks[chunkIndex]
                            val take = minOf(
                                chunk.size - chunkOffset,
                                buffer.capacity() - written,
                                (usableBytes - bytesFed - written).toInt(),
                            )
                            // Keep every input buffer frame-aligned.
                            val aligned = take - (take % frameBytes)
                            if (aligned == 0) break
                            buffer.put(chunk, chunkOffset, aligned)
                            chunkOffset += aligned
                            written += aligned
                            if (chunkOffset >= chunk.size) {
                                chunkIndex++
                                chunkOffset = 0
                            }
                        }
                        val ptsUs = (bytesFed / frameBytes) * 1_000_000L /
                            pcm.sampleRate
                        bytesFed += written
                        val last = bytesFed >= usableBytes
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
            return output.exists() && output.length() > 0
        } catch (_: Exception) {
            return false
        } finally {
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { encoder?.stop(); encoder?.release() }
            if (!output.exists() || output.length() == 0L) {
                // Remove only the empty/partial clip this call created;
                // the caller then falls back to WAV under a fresh name.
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
}
