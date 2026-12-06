package com.example.speechnotes.speech.native

/** Small pre-ASR audio is replayed on an ordinary stop, but discarded when the engine is released. */
internal object TinyAsrStartupPolicy {
    fun shouldFlushOnStop(bufferedSamples: Int, engineReleased: Boolean): Boolean =
        bufferedSamples > 0 && !engineReleased
}
