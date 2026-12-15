package com.offerpk.musicdownloader.download

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Trims a segment by decoding to 16-bit PCM WAV. The original file
 * is only read, never modified. WAV keeps this dependency-free and
 * every Android ringtone picker accepts it.
 */
object AudioTrimmer {

    fun trimToWav(source: File, startMs: Long, endMs: Long, output: File): Boolean {
        if (!source.exists() || endMs <= startMs) return false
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
            if (trackIndex < 0 || format == null) return false
            extractor.selectTrack(trackIndex)
            extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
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
                        // Format already known from the track.
                    }
                }
            }
            if (pcmBytes == 0L) return false
            output.parentFile?.mkdirs()
            FileOutputStream(output).use { out ->
                out.write(wavHeader(sampleRate, channels, pcmBytes))
                pcm.forEach { out.write(it) }
            }
            return output.exists() && output.length() > 44
        } catch (_: Exception) {
            return false
        } finally {
            runCatching { codec?.stop(); codec?.release() }
            extractor.release()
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
