package com.example.speechnotes.ocr

import android.graphics.Bitmap

/**
 * Small JNI surface over the PP-OCRv5 pipeline (ncnn + OpenCV Mobile, CPU only). Every function
 * must be called from one thread at a time; [OcrEngine] is that owner.
 */
internal object OcrNative {
    external fun nativeIsAvailable(): Boolean

    /**
     * Loads the detection network (param + weights), the recognition network and its dictionary.
     * Returns the engine handle, or 0 when something could not be read (see [lastError]).
     */
    external fun nativeCreate(
        detParamPath: String,
        detModelPath: String,
        recParamPath: String,
        recModelPath: String,
        dictionaryPath: String,
    ): Long

    /** Diagnostic of the last failed call, in English for the log. */
    fun lastError(): String = nativeLastError()

    private external fun nativeLastError(): String

    /** Text in reading order with paragraphs separated by a blank line; null on failure. */
    external fun nativeRecognize(handle: Long, bitmap: Bitmap): String?

    external fun nativeDestroy(handle: Long)

    /** Debug builds only: the detected boxes with their text, as JSON, to draw what was found. */
    external fun nativeDebugBoxes(handle: Long, bitmap: Bitmap): String
}
