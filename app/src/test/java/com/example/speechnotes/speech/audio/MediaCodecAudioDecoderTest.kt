package com.example.speechnotes.speech.audio

import android.media.AudioFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MediaCodecAudioDecoderTest {
    @Test
    fun resamples48kTo16kAcrossInputBuffers() {
        val output = mutableListOf<Float>()
        val resampler = MediaCodecAudioDecoder.StreamingResampler("bad", 48_000, 16_000) { output.addAll(it.toList()) }
        resampler.updateFormat(48_000, 1, AudioFormat.ENCODING_PCM_16BIT)
        resampler.accept(pcm16(0, 1, 2))
        resampler.accept(pcm16(3, 4, 5))
        resampler.finish()

        assertArrayEquals(floatArrayOf(0f, 3f / 32768f), output.toFloatArray(), 0.00001f)
    }

    @Test
    fun resamples8kTo16kWithLinearInterpolationAcrossInputBuffers() {
        val output = mutableListOf<Float>()
        val resampler = MediaCodecAudioDecoder.StreamingResampler("bad", 8_000, 16_000) { output.addAll(it.toList()) }
        resampler.updateFormat(8_000, 1, AudioFormat.ENCODING_PCM_16BIT)
        resampler.accept(pcm16(0, 2))
        resampler.accept(pcm16(4))
        resampler.finish()

        assertArrayEquals(floatArrayOf(0f, 1f, 2f, 3f, 4f).map { it / 32768f }.toFloatArray(), output.toFloatArray(), 0.00001f)
    }

    private fun pcm16(vararg samples: Int): ByteBuffer = ByteBuffer.allocate(samples.size * 2)
        .order(ByteOrder.LITTLE_ENDIAN)
        .apply { samples.forEach { putShort(it.toShort()) }; flip() }
}
