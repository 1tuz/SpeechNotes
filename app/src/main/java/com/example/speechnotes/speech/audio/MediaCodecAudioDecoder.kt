package com.example.speechnotes.speech.audio

import com.example.speechnotes.R
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/** Decodes supported platform audio formats (including Ogg/Vorbis and Ogg/Opus) to mono 16 kHz. */
class MediaCodecAudioDecoder(private val context: Context) {
    fun decode(uri: Uri, onPcm: (FloatArray) -> Unit, onProgress: (currentMs: Long, totalMs: Long?) -> Unit = { _, _ -> }) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error(context.getString(R.string.decoder_no_track))
            extractor.selectTrack(track)
            val inputFormat = extractor.getTrackFormat(track)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: error(context.getString(R.string.decoder_unknown_format))
            val sourceRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val sourceChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val durationMs = inputFormat.takeIf { it.containsKey(MediaFormat.KEY_DURATION) }
                ?.getLong(MediaFormat.KEY_DURATION)?.div(1_000L)
            require(sourceRate > 0 && sourceChannels > 0) { context.getString(R.string.decoder_invalid_params) }
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            val resampler = StreamingResampler(context.getString(R.string.decoder_bad_pcm), sourceRate, TARGET_RATE, onPcm)
            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var outputEnded = false
            var lastProgressMs = -1L
            while (!outputEnded) {
                if (!inputEnded) {
                    val inputIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val buffer = codec.getInputBuffer(inputIndex) ?: error(context.getString(R.string.decoder_buffer_failed))
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                when (val outputIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outputIndex >= 0) {
                        val buffer = codec.getOutputBuffer(outputIndex)
                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val outputFormat = codec.outputFormat
                            val rate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            val channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            val encoding = if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            } else AudioFormat.ENCODING_PCM_16BIT
                            resampler.updateFormat(rate, channels, encoding)
                            resampler.accept(buffer)
                            val currentMs = info.presentationTimeUs.coerceAtLeast(0L) / 1_000L
                            if (currentMs - lastProgressMs >= 500L) {
                                lastProgressMs = currentMs
                                onProgress(currentMs, durationMs)
                            }
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
            resampler.finish()
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }

    internal class StreamingResampler(
        private val invalidFormatMessage: String,
        private val initialRate: Int,
        private val targetRate: Int,
        private val onPcm: (FloatArray) -> Unit,
    ) {
        private var rate = initialRate
        private var channels = 1
        private var encoding = AudioFormat.ENCODING_PCM_16BIT
        private var sourceIndex = 0L
        private var previous: Float? = null
        private var nextOutputAt = 0.0
        private val pending = ArrayList<Float>(OUTPUT_BATCH)

        fun updateFormat(rate: Int, channels: Int, encoding: Int) {
            require(rate > 0 && channels > 0) { invalidFormatMessage }
            this.rate = rate
            this.channels = channels
            this.encoding = encoding
        }

        fun accept(buffer: java.nio.ByteBuffer) {
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            val bytesPerSample = when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> 1
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
                else -> 2
            }
            val frameBytes = bytesPerSample * channels
            val frames = buffer.remaining() / frameBytes
            repeat(frames) {
                var mono = 0f
                repeat(channels) { mono += readSample(buffer) }
                mono /= channels
                val old = previous
                if (old == null) {
                    previous = mono
                    emit(mono)
                    nextOutputAt = rate.toDouble() / targetRate
                } else {
                    val currentIndex = sourceIndex
                    val leftIndex = currentIndex - 1
                    while (nextOutputAt <= currentIndex) {
                        val fraction = (nextOutputAt - leftIndex).coerceIn(0.0, 1.0).toFloat()
                        emit(old + (mono - old) * fraction)
                        nextOutputAt += rate.toDouble() / targetRate
                    }
                    previous = mono
                }
                sourceIndex++
            }
        }

        fun finish() { flush() }

        private fun readSample(buffer: java.nio.ByteBuffer): Float = when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 0xff) - 128) / 128f
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                val value = (buffer.get().toInt() and 0xff) or
                    ((buffer.get().toInt() and 0xff) shl 8) or
                    (buffer.get().toInt() shl 16)
                val signed = if (value and 0x800000 != 0) value or -0x1000000 else value
                (signed / 8_388_608f).coerceIn(-1f, 1f)
            }
            AudioFormat.ENCODING_PCM_FLOAT -> buffer.float.coerceIn(-1f, 1f)
            AudioFormat.ENCODING_PCM_32BIT -> (buffer.int / 2_147_483_648.0).toFloat().coerceIn(-1f, 1f)
            else -> buffer.short / 32768f
        }

        private fun emit(sample: Float) {
            pending += sample.coerceIn(-1f, 1f)
            if (pending.size >= OUTPUT_BATCH) flush()
        }

        private fun flush() {
            if (pending.isEmpty()) return
            onPcm(pending.toFloatArray())
            pending.clear()
        }
    }

    companion object {
        private const val TARGET_RATE = 16_000
        private const val TIMEOUT_US = 10_000L
        private const val OUTPUT_BATCH = 4_096
    }
}
