package com.example.speechnotes.ocr

import com.example.speechnotes.R
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.example.speechnotes.speech.native.AiModelDownloadManager
import java.util.concurrent.Executors

/** Text read from one image, in reading order, paragraphs separated by a blank line. */
data class OcrResult(val text: String, val durationMillis: Long)

/** A failure the import screen can show as it is. */
class OcrException(message: String) : IllegalStateException(message)

/**
 * Reads text from images with the local PP-OCRv5 kit. The native engine is loaded on first use on
 * a single worker thread and kept until [reset]; callbacks arrive on the main thread.
 */
class OcrEngine(context: Context, private val downloads: AiModelDownloadManager) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "ocr") }
    private var released = false

    // Native engine handle, used on the worker thread only.
    private var handle = 0L

    fun isSupported(): Boolean = OcrModelKit.isSupported()

    fun isReady(): Boolean = OcrModelKit.isInstalled(downloads)

    /** Reads [bitmap]; [onResult] gets the text or an [OcrException] with a Russian message. */
    fun recognize(bitmap: Bitmap, onResult: (Result<OcrResult>) -> Unit) {
        val problem = when {
            !OcrModelKit.isSupported() -> appContext.getString(R.string.ocr_unsupported_build)
            !OcrModelKit.isInstalled(downloads) -> appContext.getString(R.string.ocr_kit_missing)
            released -> appContext.getString(R.string.ocr_kit_title)
            else -> null
        }
        if (problem != null) {
            main.post { onResult(Result.failure(OcrException(problem))) }
            return
        }
        // The bitmap belongs to the caller: work on a copy that outlives the screen.
        val input = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        worker.execute {
            val result = runCatching {
                val started = SystemClock.elapsedRealtime()
                val rawText = OcrNative.nativeRecognize(ensureLoaded(), input)
                    ?: throw OcrException(appContext.getString(R.string.image_recognize_failed))
                val text = OcrTextQuality.removeDetectorNoise(rawText)
                OcrResult(text, SystemClock.elapsedRealtime() - started)
            }.onFailure { error ->
                Log.w(LOG_TAG, "Text recognition failed", error)
                // The kit may have changed on disk: the next attempt loads it again.
                destroyLoaded()
            }
            input.recycle()
            main.post { onResult(result.recoverCatching { throw OcrException(it.message ?: appContext.getString(R.string.image_recognize_failed)) }) }
        }
    }

    /** Debug builds only: blocks the calling thread, so never call it from the main thread. */
    internal fun debugBoxes(bitmap: Bitmap): String {
        val input = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val answer = java.util.concurrent.FutureTask { OcrNative.nativeDebugBoxes(ensureLoaded(), input) }
        worker.execute(answer)
        return answer.get()
    }

    /** Forgets the loaded engine, e.g. after the kit was downloaded again or removed. */
    fun reset() {
        if (released) return
        worker.execute { destroyLoaded() }
    }

    fun release() {
        if (released) return
        released = true
        worker.execute { destroyLoaded() }
        worker.shutdown()
    }

    /** Worker thread. Every file is verified by its SHA-256 before the native side sees a path. */
    private fun ensureLoaded(): Long {
        if (handle != 0L) return handle
        val files = OcrModelKit.models.map(downloads::modelFile)
        check(OcrNative.nativeIsAvailable())
        val created = OcrNative.nativeCreate(
            files[0].absolutePath,
            files[1].absolutePath,
            files[2].absolutePath,
            files[3].absolutePath,
            files[4].absolutePath,
        )
        if (created == 0L) {
            throw OcrException(
                appContext.getString(R.string.models_corrupted),
            ).also { Log.e(LOG_TAG, "nativeCreate failed: ${OcrNative.lastError()}") }
        }
        handle = created
        return handle
    }

    /** Worker thread. */
    private fun destroyLoaded() {
        if (handle == 0L) return
        runCatching { OcrNative.nativeDestroy(handle) }
        handle = 0L
    }

    private companion object {
        const val LOG_TAG = "SpeechNotesOcr"
    }
}
