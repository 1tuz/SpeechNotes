package com.example.speechnotes.speech.native

/** Small JNI surface over the pinned tinyasr C API. */
internal object TinyAsrNative {
    private val loaded: Boolean = try {
        System.loadLibrary("tinyasr_jni")
        nativeIsAvailable()
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun isAvailable(): Boolean = loaded

    external fun nativeIsAvailable(): Boolean
    external fun nativeCreate(asrPath: String, vadPath: String, error: ByteArray): Long
    external fun nativeLidCreate(modelPath: String, error: ByteArray): Long
    external fun nativeLidLanguages(model: Long): String?
    external fun nativeLidPredict(model: Long, samples: FloatArray, sampleRate: Int, exact: Boolean): FloatArray?
    external fun nativeLidDestroy(model: Long)
    external fun nativeChunkMs(model: Long): Int
    external fun nativeLanguages(model: Long): String?
    external fun nativeCreateSession(
        model: Long,
        languages: String?,
        startLanguage: String?,
        beam: Int,
        lowCpu: Boolean,
    ): Long
    external fun nativePush(session: Long, samples: FloatArray): String?
    external fun nativeFinish(session: Long): String?

    /** The decoder's current session language (tinyasr_session_lang), or null when unavailable. */
    external fun nativeSessionLang(session: Long): String?
    external fun nativeDestroySession(session: Long)
    external fun nativeDestroy(model: Long)
}
