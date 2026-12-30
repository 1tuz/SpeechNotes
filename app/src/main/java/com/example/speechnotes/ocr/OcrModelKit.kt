package com.example.speechnotes.ocr

import com.example.speechnotes.BuildConfig
import com.example.speechnotes.speech.native.AiModelDownloadManager
import com.example.speechnotes.speech.native.AiModelDownloadManager.Model

/**
 * The files of the downloadable text-recognition kit as [AiModelDownloadManager] stores them: the
 * PP-OCRv5 mobile detector, the East-Slavic recognizer (Russian, Ukrainian, English) and its
 * dictionary. The models screen shows them as one card.
 */
internal object OcrModelKit {
    val models: List<Model> = listOf(
        Model.OCR_DET_PARAM,
        Model.OCR_DET_BIN,
        Model.OCR_REC_PARAM,
        Model.OCR_REC_BIN,
        Model.OCR_DICT,
    )

    fun downloadBytes(downloads: AiModelDownloadManager): Long {
        val missing = models.filterNot(downloads::isInstalled)
        if (missing.isEmpty()) return 0L
        return missing.sumOf { downloads.weightBytes(it) } + downloads.engineBytes(missing.first())
    }

    /** Whether this build can read text at all, models aside. */
    fun isSupported(): Boolean = BuildConfig.OCR_ENABLED

    fun isInstalled(downloads: AiModelDownloadManager): Boolean = models.all(downloads::isInstalled)

    /** Bytes occupied by a complete kit; null while any file is missing. */
    fun installedSizeBytes(downloads: AiModelDownloadManager): Long? =
        models.sumOf { downloads.installedSizeBytes(it) ?: 0L }.takeIf { it > 0L && isInstalled(downloads) }

    /** The next file "Скачать" has to fetch, or null for a complete kit. */
    fun nextMissing(downloads: AiModelDownloadManager): Model? = models.firstOrNull { !downloads.isInstalled(it) }

    /** Removes every file of the kit; true when nothing is left. */
    fun delete(downloads: AiModelDownloadManager): Boolean = models.all(downloads::delete)
}
