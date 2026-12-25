// The NDK predefines _GNU_SOURCE for Android targets; define it for other hosts.
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include <jni.h>
#include <tinyasr.h>
#include <tinylid.h>

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include <fcntl.h>
#include <sched.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace {

struct ModelHandle {
    tinyasr_models *models = nullptr;
};

struct SessionHandle {
    ModelHandle *owner = nullptr;
    tinyasr_session *session = nullptr;
};

struct TinylidHandle {
    TinylidModel *model = nullptr;
};

class MappedFile {
public:
    explicit MappedFile(const char *path) {
        fd_ = open(path, O_RDONLY | O_CLOEXEC);
        if (fd_ < 0) return;
        struct stat st {};
        if (fstat(fd_, &st) != 0 || st.st_size <= 0) return;
        size_ = static_cast<size_t>(st.st_size);
        const void *mapped = mmap(nullptr, size_, PROT_READ, MAP_PRIVATE, fd_, 0);
        if (mapped != MAP_FAILED) data_ = static_cast<const uint8_t *>(mapped);
    }

    ~MappedFile() {
        if (data_ != nullptr) munmap(const_cast<uint8_t *>(data_), size_);
        if (fd_ >= 0) close(fd_);
    }

    MappedFile(const MappedFile &) = delete;
    MappedFile &operator=(const MappedFile &) = delete;

    bool valid() const { return data_ != nullptr; }
    const uint8_t *data() const { return data_; }
    size_t size() const { return size_; }

private:
    int fd_ = -1;
    const uint8_t *data_ = nullptr;
    size_t size_ = 0;
};

jstring toJavaString(JNIEnv *env, const char *utf8) {
    if (utf8 == nullptr) return nullptr;
    std::vector<jchar> utf16;
    const auto *p = reinterpret_cast<const uint8_t *>(utf8);
    while (*p != 0) {
        uint32_t cp;
        if (*p < 0x80) {
            cp = *p++;
        } else if ((*p & 0xE0) == 0xC0 && p[1] != 0) {
            cp = (static_cast<uint32_t>(p[0] & 0x1F) << 6) | (p[1] & 0x3F);
            p += 2;
        } else if ((*p & 0xF0) == 0xE0 && p[1] != 0 && p[2] != 0) {
            cp = (static_cast<uint32_t>(p[0] & 0x0F) << 12) |
                 (static_cast<uint32_t>(p[1] & 0x3F) << 6) | (p[2] & 0x3F);
            p += 3;
        } else if ((*p & 0xF8) == 0xF0 && p[1] != 0 && p[2] != 0 && p[3] != 0) {
            cp = (static_cast<uint32_t>(p[0] & 0x07) << 18) |
                 (static_cast<uint32_t>(p[1] & 0x3F) << 12) |
                 (static_cast<uint32_t>(p[2] & 0x3F) << 6) | (p[3] & 0x3F);
            p += 4;
        } else {
            // tinyasr emits valid UTF-8. Replace malformed sequences defensively.
            utf16.push_back(0xFFFD);
            ++p;
            continue;
        }
        if (cp <= 0xFFFF) {
            utf16.push_back(static_cast<jchar>(cp));
        } else if (cp <= 0x10FFFF) {
            cp -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        } else {
            utf16.push_back(0xFFFD);
        }
    }
    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

void setError(JNIEnv *env, jbyteArray output, const char *message) {
    if (output == nullptr || message == nullptr) return;
    const jsize capacity = env->GetArrayLength(output);
    const jsize count = static_cast<jsize>(std::min<size_t>(strlen(message), static_cast<size_t>(capacity)));
    if (count > 0) env->SetByteArrayRegion(output, 0, count, reinterpret_cast<const jbyte *>(message));
}

template <typename T>
T *fromHandle(jlong handle) {
    return reinterpret_cast<T *>(static_cast<uintptr_t>(handle));
}

jlong toHandle(void *handle) {
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(handle));
}

// Pin the calling thread to the fastest CPU cluster (cpu_capacity within 90% of the
// maximum, the tinyasr.h recipe) and return that cluster's core count. The library's
// own worker threads inherit the caller's affinity, and a parallel step waits for its
// slowest task, so one fast cluster beats mixed big/little cores. Returns 0 when the
// sysfs capacities are unavailable: nothing is pinned, the caller decides the count.
int pinToBigCores() {
    int capacity[CPU_SETSIZE];
    int count = 0, maxCapacity = 0;
    for (; count < CPU_SETSIZE; count++) {
        char path[64];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", count);
        FILE *file = fopen(path, "r");
        if (file == nullptr) break;
        if (fscanf(file, "%d", &capacity[count]) != 1) capacity[count] = 0;
        fclose(file);
        if (capacity[count] > maxCapacity) maxCapacity = capacity[count];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    int big = 0;
    for (int i = 0; i < count; i++) {
        if (maxCapacity > 0 && capacity[i] * 10 >= maxCapacity * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) sched_setaffinity(0, sizeof(set), &set);
    return big;
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeIsAvailable(JNIEnv *, jobject) {
    return JNI_TRUE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeCreate(
    JNIEnv *env, jobject, jstring asrPath, jstring vadPath, jbyteArray error) {
    if (asrPath == nullptr || vadPath == nullptr) {
        setError(env, error, "Model file path is missing");
        return 0;
    }
    const char *asr = env->GetStringUTFChars(asrPath, nullptr);
    const char *vad = env->GetStringUTFChars(vadPath, nullptr);
    if (asr == nullptr || vad == nullptr) {
        if (asr != nullptr) env->ReleaseStringUTFChars(asrPath, asr);
        if (vad != nullptr) env->ReleaseStringUTFChars(vadPath, vad);
        return 0;
    }

    MappedFile asrFile(asr);
    MappedFile vadFile(vad);
    env->ReleaseStringUTFChars(asrPath, asr);
    env->ReleaseStringUTFChars(vadPath, vad);
    if (!asrFile.valid() || !vadFile.valid()) {
        setError(env, error, "Unable to read tinyasr model or Silero VAD file");
        return 0;
    }

    char reason[512] = {};
    auto *handle = new ModelHandle();
    handle->models = tinyasr_load(asrFile.data(), asrFile.size(), vadFile.data(), vadFile.size(),
                                  reason, sizeof(reason));
    if (handle->models == nullptr) {
        setError(env, error, reason[0] == '\0' ? "tinyasr model load failed" : reason);
        delete handle;
        return 0;
    }
    // Threads: pin this worker thread to the big cores right after the load (before
    // the first session/file call, as tinyasr.h requires) and let the library spread
    // its parallel steps over that many threads. The big-core count never exceeds
    // the physical cores of the fastest cluster; unknown capacities keep one thread.
    const int bigCores = pinToBigCores();
    tinyasr_set_threads(handle->models, static_cast<uint32_t>(bigCores > 0 ? bigCores : 1));
    return toHandle(handle);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeLidCreate(
    JNIEnv *env, jobject, jstring modelPath, jbyteArray error) {
    if (modelPath == nullptr) {
        setError(env, error, "tinylid model path is missing");
        return 0;
    }
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    if (path == nullptr) return 0;
    MappedFile file(path);
    env->ReleaseStringUTFChars(modelPath, path);
    if (!file.valid()) {
        setError(env, error, "Unable to read tinylid model file");
        return 0;
    }
    auto *handle = new TinylidHandle();
    handle->model = tinylid_load(file.data(), file.size());
    if (handle->model == nullptr) {
        setError(env, error, "tinylid rejected the model file");
        delete handle;
        return 0;
    }
    return toHandle(handle);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeLidLanguages(
    JNIEnv *env, jobject, jlong modelHandle) {
    const auto *handle = fromHandle<TinylidHandle>(modelHandle);
    if (handle == nullptr || handle->model == nullptr) return nullptr;
    std::string result;
    const uint32_t count = tinylid_num_languages(handle->model);
    for (uint32_t i = 0; i < count; ++i) {
        const char *language = reinterpret_cast<const char *>(tinylid_language(handle->model, i));
        if (language == nullptr) continue;
        if (!result.empty()) result.push_back(',');
        result += language;
    }
    return toJavaString(env, result.c_str());
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeLidPredict(
    JNIEnv *env, jobject, jlong modelHandle, jfloatArray samples, jint sampleRate, jboolean exact) {
    const auto *handle = fromHandle<TinylidHandle>(modelHandle);
    if (handle == nullptr || handle->model == nullptr || samples == nullptr || sampleRate <= 0) return nullptr;
    const jsize count = env->GetArrayLength(samples);
    if (count <= 0) return nullptr;
    jfloat *audio = env->GetFloatArrayElements(samples, nullptr);
    if (audio == nullptr) return nullptr;
    std::vector<float> probabilities(tinylid_num_languages(handle->model));
    const int32_t status = tinylid_predict(
        handle->model, audio, static_cast<size_t>(count), static_cast<uint32_t>(sampleRate),
        exact == JNI_TRUE ? 1 : 0, probabilities.data());
    env->ReleaseFloatArrayElements(samples, audio, JNI_ABORT);
    if (status != 0) return nullptr;
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(probabilities.size()));
    if (result != nullptr) {
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(probabilities.size()), probabilities.data());
    }
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeLidDestroy(
    JNIEnv *, jobject, jlong modelHandle) {
    auto *handle = fromHandle<TinylidHandle>(modelHandle);
    if (handle == nullptr) return;
    tinylid_free(handle->model);
    delete handle;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeChunkMs(JNIEnv *, jobject, jlong model) {
    const auto *handle = fromHandle<ModelHandle>(model);
    return handle == nullptr ? 0 : static_cast<jint>(tinyasr_chunk_ms(handle->models));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeLanguages(JNIEnv *env, jobject, jlong model) {
    const auto *handle = fromHandle<ModelHandle>(model);
    if (handle == nullptr) return nullptr;
    std::string result;
    const uint32_t count = tinyasr_lang_count(handle->models);
    for (uint32_t i = 0; i < count; ++i) {
        const char *language = tinyasr_lang(handle->models, i);
        if (language == nullptr) continue;
        if (!result.empty()) result.push_back(',');
        result += language;
    }
    return toJavaString(env, result.c_str());
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeCreateSession(
    JNIEnv *env, jobject, jlong model, jstring languages, jstring startLanguage, jint beam, jboolean lowCpu) {
    auto *owner = fromHandle<ModelHandle>(model);
    if (owner == nullptr || owner->models == nullptr) return 0;
    const char *langs = languages == nullptr ? nullptr : env->GetStringUTFChars(languages, nullptr);
    const char *start = startLanguage == nullptr ? nullptr : env->GetStringUTFChars(startLanguage, nullptr);
    auto *session = new SessionHandle();
    session->owner = owner;
    session->session = tinyasr_session_new(owner->models, langs, start, nullptr,
                                          static_cast<uint32_t>(beam), lowCpu == JNI_TRUE ? 1 : 0);
    if (languages != nullptr && langs != nullptr) env->ReleaseStringUTFChars(languages, langs);
    if (startLanguage != nullptr && start != nullptr) env->ReleaseStringUTFChars(startLanguage, start);
    if (session->session == nullptr) {
        delete session;
        return 0;
    }
    return toHandle(session);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativePush(
    JNIEnv *env, jobject, jlong sessionHandle, jfloatArray samples) {
    auto *handle = fromHandle<SessionHandle>(sessionHandle);
    if (handle == nullptr || handle->session == nullptr || samples == nullptr) return nullptr;
    const jsize count = env->GetArrayLength(samples);
    if (count == 0) return toJavaString(env, "[]");
    jfloat *pcm = env->GetFloatArrayElements(samples, nullptr);
    if (pcm == nullptr) return nullptr;
    const char *json = tinyasr_session_push(handle->session, pcm, static_cast<size_t>(count));
    env->ReleaseFloatArrayElements(samples, pcm, JNI_ABORT);
    return toJavaString(env, json == nullptr ? "[]" : json);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeFinish(JNIEnv *env, jobject, jlong sessionHandle) {
    auto *handle = fromHandle<SessionHandle>(sessionHandle);
    if (handle == nullptr || handle->session == nullptr) return nullptr;
    const char *json = tinyasr_session_finish(handle->session);
    return toJavaString(env, json == nullptr ? "[]" : json);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeSessionLang(JNIEnv *env, jobject, jlong sessionHandle) {
    const auto *handle = fromHandle<SessionHandle>(sessionHandle);
    if (handle == nullptr || handle->session == nullptr) return nullptr;
    return toJavaString(env, tinyasr_session_lang(handle->session));
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeDestroySession(JNIEnv *, jobject, jlong sessionHandle) {
    auto *handle = fromHandle<SessionHandle>(sessionHandle);
    if (handle == nullptr) return;
    tinyasr_session_free(handle->session);
    delete handle;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_speechnotes_speech_native_TinyAsrNative_nativeDestroy(JNIEnv *, jobject, jlong modelHandle) {
    auto *handle = fromHandle<ModelHandle>(modelHandle);
    if (handle == nullptr) return;
    tinyasr_free(handle->models);
    delete handle;
}
