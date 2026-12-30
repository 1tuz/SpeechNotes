package com.example.speechnotes.speech.diarization

import android.content.Context
import com.example.speechnotes.speech.native.NativeEngine
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One optional, offline-capable speaker diarization package. */
class SpeakerDiarizationModelKit(context: Context) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val directory get() = File(appContext.noBackupFilesDir, MODEL_DIRECTORY)

    data class ModelFiles(val segmentation: File, val embedding: File)

    /** A handle returned immediately by [download]; cancellation is safe from any thread. */
    class DownloadHandle internal constructor() {
        private val cancelled = AtomicBoolean(false)
        private val connection = AtomicReference<HttpURLConnection?>(null)

        fun cancel() {
            cancelled.set(true)
            connection.getAndSet(null)?.disconnect()
        }

        internal fun checkCancelled() {
            if (cancelled.get()) throw CancellationException("Speaker model download cancelled")
        }

        internal fun setConnection(value: HttpURLConnection?) {
            connection.set(value)
        }
    }

    private val engine = NativeEngine.SPEAKERS
    private val base = appContext.noBackupFilesDir
    private val weightsBytes = Artifact.entries.sumOf { it.sizeBytes }
    val expectedSizeBytes get() = engine.missingBytes(base) + if (hasWeights()) 0L else weightsBytes
    val expectedSizeLabel get() = "${(weightsBytes + engine.downloadBytes + 500_000) / 1_000_000} MB"

    /** Cheap offline availability check. A receipt is only written after both hashes are verified. */
    fun isInstalled(): Boolean = hasWeights() && engine.installed(base)

    private fun hasWeights(): Boolean = run {
        val marker = File(directory, INSTALL_MARKER)
        marker.isFile && runCatching { marker.readText() == INSTALL_ID }.getOrDefault(false) &&
            Artifact.entries.all { artifact ->
                val file = File(directory, artifact.fileName)
                file.isFile && file.length() == artifact.sizeBytes
            }
    }

    fun installedSizeBytes(): Long? = synchronized(installLock) {
        if (isInstalled()) weightsBytes + engine.installedBytes else null
    }

    /**
     * Downloads and installs both models as one package. Progress and completion callbacks run on
     * the main thread. The progress tops out at 99 until hashes pass and the directory is installed.
     */
    fun download(onProgress: (Int) -> Unit, onResult: (Result<Unit>) -> Unit): DownloadHandle {
        val handle = DownloadHandle()
        if (!activeDownload.compareAndSet(null, handle)) {
            main.post { onResult(Result.failure(IllegalStateException("A speaker model download is already running"))) }
            return handle
        }
        executor.execute {
            val result = runCatching { downloadAndInstall(handle, onProgress) }
                .onFailure { failure ->
                    if (failure !is CancellationException) Log.w(LOG_TAG, "Speaker model package download failed", failure)
                }
            activeDownload.compareAndSet(handle, null)
            main.post { onResult(result) }
        }
        return handle
    }

    /** Removes the package as one directory; any prior notes and speaker labels are untouched. */
    fun delete(): Boolean {
        activeDownload.get()?.cancel()
        return synchronized(installLock) {
            if (!directory.exists()) return@synchronized engine.remove(base)
            val retired = File(directory.parentFile, "$MODEL_DIRECTORY.deleted-${System.nanoTime()}")
            if (!directory.renameTo(retired)) return@synchronized false
            executor.execute { retired.deleteRecursively() }
            engine.remove(base)
        }
    }

    /** Returns model files only after checking both pinned SHA-256 digests. */
    fun verifiedModelFiles(): ModelFiles = synchronized(installLock) {
        check(isInstalled()) { "Speaker diarization models are unavailable. Download them in Settings first." }
        val segmentation = File(directory, Artifact.PYANNOTE.fileName)
        val embedding = File(directory, Artifact.REDIMNET.fileName)
        check(sha256(segmentation) == Artifact.PYANNOTE.sha256 && sha256(embedding) == Artifact.REDIMNET.sha256) {
            "Speaker diarization models are damaged. Download them again in Settings."
        }
        engine.load(base)
        ModelFiles(segmentation, embedding)
    }

    private fun downloadAndInstall(handle: DownloadHandle, onProgress: (Int) -> Unit) = synchronized(installLock) {
        handle.checkCancelled()
        val total = expectedSizeBytes
        val engineBytes = engine.missingBytes(base)
        engine.ensure(base, handle::setConnection, handle::checkCancelled) { percent ->
            val n = packageDownloadProgress(engineBytes * percent / 100, total)
            main.post { onProgress(n) }
        }
        handle.checkCancelled()
        if (isInstalled()) {
            main.post { onProgress(100) }
            return@synchronized
        }
        val parent = directory.parentFile ?: error("Unable to resolve speaker model directory")
        check(parent.exists() || parent.mkdirs()) { "Unable to create local model directory" }
        val staging = File(parent, "$MODEL_DIRECTORY.download-${System.nanoTime()}")
        check(staging.mkdir()) { "Unable to create temporary model directory" }
        try {
            var completedBytes = 0L
            Artifact.entries.forEach { artifact ->
                handle.checkCancelled()
                downloadArtifact(artifact, staging, handle) { received ->
                    val progress = packageDownloadProgress(engineBytes + completedBytes + received, total)
                    main.post { onProgress(progress) }
                }
                completedBytes += artifact.sizeBytes
            }
            handle.checkCancelled()
            FileOutputStream(File(staging, INSTALL_MARKER)).use { output ->
                output.write(INSTALL_ID.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }

            val backup = File(parent, "$MODEL_DIRECTORY.previous-${System.nanoTime()}")
            if (directory.exists()) check(directory.renameTo(backup)) { "Unable to replace speaker model package" }
            if (!staging.renameTo(directory)) {
                if (backup.exists()) backup.renameTo(directory)
                error("Unable to install speaker model package")
            }
            if (backup.exists()) backup.deleteRecursively()
            main.post { onProgress(100) }
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private fun downloadArtifact(
        artifact: Artifact,
        staging: File,
        handle: DownloadHandle,
        onBytes: (Long) -> Unit,
    ) {
        val temporary = File(staging, "${artifact.fileName}.part")
        val connection = (URL(artifact.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            requestMethod = "GET"
            instanceFollowRedirects = true
        }
        try {
            handle.setConnection(connection)
            handle.checkCancelled()
            val status = connection.responseCode
            check(status in 200..299) { "Model server returned HTTP $status for ${artifact.fileName}" }
            var received = 0L
            connection.inputStream.use { input -> FileOutputStream(temporary).use { output ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    handle.checkCancelled()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    received += count
                    onBytes(received)
                }
                output.fd.sync()
            } }
            handle.checkCancelled()
            check(isValidArtifactCandidate(temporary.length(), sha256(temporary), artifact.sizeBytes, artifact.sha256)) {
                "Downloaded ${artifact.fileName} failed size or SHA-256 verification"
            }
            check(temporary.renameTo(File(staging, artifact.fileName))) { "Unable to prepare ${artifact.fileName}" }
        } finally {
            handle.setConnection(null)
            connection.disconnect()
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private enum class Artifact(
        val fileName: String,
        val url: String,
        val sizeBytes: Long,
        val sha256: String,
    ) {
        PYANNOTE(
            "pyannote-segmentation-3.0.onnx",
            // Один общий артефакт с web/src/diarization/models.ts и SharedDiarization.SEGMENTATION_URL.
            // FP32 вместо INT8: INT8-граф не исполняется на Android ORT 1.22.0
            // (ORT_NOT_IMPLEMENTED ConvInteger); kit v3.
            "https://huggingface.co/s1lvrn0/whiscribe-diarization/resolve/ed1139a/pyannote-segmentation-3.0.onnx",
            5_992_913L,
            "220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079",
        ),
        REDIMNET(
            "redimnet2-b3-vox2-lm.onnx",
            "https://huggingface.co/s1lvrn0/whiscribe-diarization/resolve/ed1139aefe88107fad4a7dcaa0aadef526a2c529/redimnet2-b3-vox2-lm.onnx",
            18_041_088L,
            "4778b1e84c49d7e3dc0ee5caf6aef69a357f42a8f73d38b42cb39bf39024e452",
        ),
    }

    companion object {
        private const val LOG_TAG = "SpeakerModelKit"
        private const val MODEL_DIRECTORY = "speaker-diarization"
        private const val INSTALL_MARKER = "install.ok"
        // v3: общий с вебом FP32-экспорт pyannote из whiscribe-diarization (kit v2 с
        // INT8-графом не исполнялся на Android ORT 1.22.0). Смена ID инвалидирует
        // прежнюю установку; старые веса удаляются только после успешной установки
        // и верификации нового комплекта (downloadAndInstall).
        private const val INSTALL_ID =
            "speaker-diarization-kit-v3\n220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079\n4778b1e84c49d7e3dc0ee5caf6aef69a357f42a8f73d38b42cb39bf39024e452\n"
        private val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "speaker-model-download") }
        private val installLock = Any()
        private val activeDownload = AtomicReference<DownloadHandle?>(null)
    }
}

/** Aggregate byte progress for a multi-file download, reserving 100 for verified installation. */
internal fun packageDownloadProgress(receivedBytes: Long, totalBytes: Long): Int {
    if (totalBytes <= 0L) return 0
    val bounded = receivedBytes.coerceIn(0L, totalBytes)
    return (bounded.toDouble() * 100.0 / totalBytes.toDouble()).toInt().coerceIn(0, 99)
}

internal fun isValidArtifactCandidate(actualSize: Long, actualSha256: String, expectedSize: Long, expectedSha256: String): Boolean =
    actualSize == expectedSize && actualSha256.equals(expectedSha256, ignoreCase = true)
