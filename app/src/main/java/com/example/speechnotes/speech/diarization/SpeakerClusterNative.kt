package com.example.speechnotes.speech.diarization

/** JNI adapter; speaker_cluster.h is pure C ABI and can be reused by other platform hosts. */
internal object SpeakerClusterNative {
    init { System.loadLibrary("speaker_cluster_jni") }

    /**
     * [threshold] gates live matching; [clusterDistanceThreshold] cuts the final average-linkage
     * agglomeration; lighter clusters than [minClusterWeight] merge into the nearest heavier
     * centroid when at least [minClusterSimilarity] close.
     */
    external fun create(
        dimension: Int,
        threshold: Float,
        minDurationMs: Int,
        minQuality: Float,
        learningRate: Float,
        clusterDistanceThreshold: Float,
        minClusterWeight: Float,
        minClusterSimilarity: Float,
    ): Long
    external fun destroy(handle: Long)
    /** Returns [speaker ID, observation index], or null on invalid/capacity input. */
    external fun assign(
        handle: Long,
        embedding: FloatArray,
        startMs: Long,
        endMs: Long,
        quality: Float,
        overlap: Boolean,
    ): LongArray?
    /** Two observations decoded as speaking simultaneously must never merge. */
    external fun constrain(handle: Long, observationA: Long, observationB: Long): Int
    external fun finalizeClusters(handle: Long)
    external fun observationSpeaker(handle: Long, index: Long): Int
}
