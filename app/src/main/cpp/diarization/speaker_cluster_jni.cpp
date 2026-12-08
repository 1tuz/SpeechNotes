#include "speaker_cluster.h"
#include <jni.h>
#include <cstdint>

namespace {
sc_clusterer* ptr(jlong handle) { return reinterpret_cast<sc_clusterer*>(static_cast<intptr_t>(handle)); }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_speechnotes_speech_diarization_SpeakerClusterNative_create(
    JNIEnv*, jobject, jint dimension, jfloat threshold, jint min_duration_ms,
    jfloat min_quality, jfloat learning_rate, jfloat cluster_distance_threshold,
    jfloat min_cluster_weight, jfloat min_cluster_similarity) {
    if (dimension <= 0 || min_duration_ms < 0) return 0;
    sc_config config{static_cast<uint32_t>(dimension), threshold,
                     static_cast<uint32_t>(min_duration_ms), min_quality, learning_rate,
                     cluster_distance_threshold, min_cluster_weight, min_cluster_similarity};
    return static_cast<jlong>(reinterpret_cast<intptr_t>(sc_create(&config)));
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_speechnotes_speech_diarization_SpeakerClusterNative_destroy(
    JNIEnv*, jobject, jlong handle) { sc_destroy(ptr(handle)); }

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_example_speechnotes_speech_diarization_SpeakerClusterNative_assign(
    JNIEnv* env, jobject, jlong handle, jfloatArray embedding, jlong start_ms,
    jlong end_ms, jfloat quality, jboolean overlap) {
    if (!embedding || !handle) return nullptr;
    jfloat* data = env->GetFloatArrayElements(embedding, nullptr);
    if (!data) return nullptr;
    int32_t id = -1;
    int64_t index = -1;
    const sc_status status = sc_assign(ptr(handle), data, start_ms, end_ms, quality, overlap,
                                       &id, &index);
    env->ReleaseFloatArrayElements(embedding, data, JNI_ABORT);
    if (status != SC_OK) return nullptr;
    const jlong values[2] = {id, index};
    jlongArray result = env->NewLongArray(2);
    if (result) env->SetLongArrayRegion(result, 0, 2, values);
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_speechnotes_speech_diarization_SpeakerClusterNative_constrain(
    JNIEnv*, jobject, jlong handle, jlong observation_a, jlong observation_b) {
    return static_cast<jint>(sc_constrain(ptr(handle), observation_a, observation_b));
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_speechnotes_speech_diarization_SpeakerClusterNative_finalizeClusters(
    JNIEnv*, jobject, jlong handle) { sc_finalize(ptr(handle)); }

extern "C" JNIEXPORT jint JNICALL
Java_com_example_speechnotes_speech_diarization_SpeakerClusterNative_observationSpeaker(
    JNIEnv*, jobject, jlong handle, jlong index) {
    int32_t id = -1;
    return sc_get_observation_speaker(ptr(handle), index, &id) == SC_OK ? id : -1;
}
