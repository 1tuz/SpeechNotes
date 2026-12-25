package com.example.speechnotes.speech.native

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/** Downloads pinned tinyasr, Silero VAD and tinylid models into private app storage. */
class ModelDownloadManager(context: Context) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val downloading = AtomicBoolean(false)
    private val directory get() = File(appContext.noBackupFilesDir, MODEL_DIRECTORY)

    fun isInstalled(): Boolean = synchronized(installLock) {
        val asr = File(directory, ASR_NAME)
        val vad = File(directory, VAD_NAME)
        val marker = File(directory, INSTALL_MARKER)
        // Full digests are checked on download and inference workers; keep this UI check cheap.
        asr.isFile && asr.length() == ASR_SIZE &&
            vad.isFile && vad.length() == VAD_SIZE &&
            marker.isFile && runCatching {
                val id = marker.readText()
                id == INSTALL_ID || id == LEGACY_INSTALL_ID || id == LEGACY_INSTALL_ID_V2
            }.getOrDefault(false)
    }

    /** Exact bytes occupied by the verified model files, excluding the install marker. */
    fun installedSizeBytes(): Long? = synchronized(installLock) {
        if (!isInstalled()) return@synchronized null
        File(directory, ASR_NAME).length() + File(directory, VAD_NAME).length() +
            (File(directory, LID_NAME).takeIf { it.isFile && it.length() == LID_SIZE }?.length() ?: 0L)
    }

    /** Bytes the model set occupies once installed, so the UI can state the price before downloading. */
    fun expectedSizeBytes(): Long = ASR_SIZE + VAD_SIZE + LID_SIZE

    /** Downloads off the calling thread. Progress and completion are always delivered on main. */
    fun download(onProgress: (Int) -> Unit, onResult: (Result<Unit>) -> Unit) {
        if (!downloading.compareAndSet(false, true)) {
            main.post { onResult(Result.failure(IllegalStateException("A model download is already running"))) }
            return
        }
        executor.execute {
            val result = runCatching { downloadAndInstall(onProgress) }
            downloading.set(false)
            main.post { onResult(result) }
        }
    }

    /** Starts a missing tinylid upgrade without delaying recognition of legacy installs. */
    internal fun downloadTinylidInBackground(onResult: (Result<Unit>) -> Unit = {}) {
        if (isTinylidInstalled()) {
            main.post { onResult(Result.success(Unit)) }
            return
        }
        download(onProgress = {}, onResult = onResult)
    }

    /** Removes the installed models. */
    fun delete(): Boolean = synchronized(installLock) {
        if (!directory.exists()) return@synchronized true
        val retired = File(directory.parentFile, "$MODEL_DIRECTORY.deleted-${System.nanoTime()}")
        if (!directory.renameTo(retired)) return@synchronized false
        executor.execute { retired.deleteRecursively() }
        true
    }

    internal fun asrFile(): File = installedFile(ASR_NAME, ASR_SHA256)
    internal fun vadFile(): File = installedFile(VAD_NAME, VAD_SHA256)
    internal fun tinylidFile(): File = installedFile(LID_NAME, LID_SHA256)

    private fun isTinylidInstalled(): Boolean {
        val file = File(directory, LID_NAME)
        return file.isFile && file.length() == LID_SIZE && runCatching { sha256(file) == LID_SHA256 }.getOrDefault(false)
    }

    private fun installedFile(name: String, checksum: String): File {
        val file = File(directory, name)
        if (!file.isFile || sha256(file) != checksum) {
            throw IllegalStateException("Local speech models are missing or damaged. Download the models in Settings first.")
        }
        return file
    }

    private fun downloadAndInstall(onProgress: (Int) -> Unit) = synchronized(installLock) {
        if (isInstalled() && isTinylidInstalled()) {
            main.post { onProgress(100) }
            return@synchronized
        }
        val parent = directory.parentFile ?: error("Unable to resolve model directory")
        check(parent.exists() || parent.mkdirs()) { "Unable to create local model directory" }
        val staging = File(parent, "$MODEL_DIRECTORY.download-${System.nanoTime()}")
        check(staging.mkdir()) { "Unable to create temporary model directory" }
        try {
            installModel(ASR_NAME, ASR_SIZE, ASR_SHA256, ASR_ARCHIVE_SHA256, ASR_URL, staging, 0, 33, onProgress)
            installModel(VAD_NAME, VAD_SIZE, VAD_SHA256, VAD_ARCHIVE_SHA256, ASR_URL, staging, 33, 33, onProgress)
            installModel(LID_NAME, LID_SIZE, LID_SHA256, LID_ARCHIVE_SHA256, LID_URL, staging, 66, 34, onProgress)
            FileOutputStream(File(staging, INSTALL_MARKER)).use { marker ->
                marker.write(INSTALL_ID.toByteArray(Charsets.UTF_8))
                marker.fd.sync()
            }
            val backup = File(parent, "$MODEL_DIRECTORY.previous")
            if (backup.exists()) check(backup.deleteRecursively()) { "Unable to clear old model backup" }
            if (directory.exists()) check(directory.renameTo(backup)) { "Unable to replace old models" }
            if (!staging.renameTo(directory)) {
                if (backup.exists()) backup.renameTo(directory)
                error("Unable to install downloaded models")
            }
            if (backup.exists()) backup.deleteRecursively()
            main.post { onProgress(100) }
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private fun installModel(
        name: String,
        modelSize: Long,
        modelSha: String,
        archiveSha: String,
        upstream: String,
        staging: File,
        progressStart: Int,
        progressSpan: Int,
        onProgress: (Int) -> Unit,
    ) {
        val installed = File(directory, name)
        val prepared = File(staging, name)
        if (installed.isFile && installed.length() == modelSize && sha256(installed) == modelSha) {
            installed.copyTo(prepared, overwrite = true)
            main.post { onProgress(progressStart + progressSpan) }
            return
        }
        val archive = File(staging, "$name.gz")
        val temporary = File(staging, "$name.part")
        val connection = (URL("$upstream/$name.gz").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            requestMethod = "GET"
            instanceFollowRedirects = true
        }
        try {
            val status = connection.responseCode
            check(status in 200..299) { "Model server returned HTTP $status for $name" }
            val length = connection.contentLengthLong
            var received = 0L
            connection.inputStream.use { input -> FileOutputStream(archive).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    received += count
                    if (length > 0) {
                        val fraction = (received * 100 / length).toInt().coerceIn(0, 99)
                        main.post { onProgress(progressStart + fraction * progressSpan / 100) }
                    }
                }
                output.fd.sync()
            } }
        } finally {
            connection.disconnect()
        }
        check(sha256(archive) == archiveSha) { "Downloaded $name archive failed SHA-256 verification" }
        GZIPInputStream(FileInputStream(archive)).use { input ->
            FileOutputStream(temporary).use { output ->
                input.copyTo(output)
                output.fd.sync()
            }
        }
        check(sha256(temporary) == modelSha) { "Downloaded $name model failed SHA-256 verification" }
        check(temporary.length() == modelSize) { "Downloaded $name model has an unexpected size" }
        check(temporary.renameTo(prepared)) { "Unable to prepare $name model" }
        archive.delete()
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

    companion object {
        private const val MODEL_DIRECTORY = "tinyasr"
        private const val ASR_NAME = "en-ru-uk.tzf"
        private const val VAD_NAME = "silero_vad.onnx"
        private const val LID_NAME = "tinylid.bin"
        private const val INSTALL_MARKER = "install.ok"
        private const val LEGACY_INSTALL_ID = "tinyasr-model-set-v1\n78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69\nf6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31\n"
        // v2 markers keep the set accepted as installed: the ASR and VAD bytes are unchanged,
        // so only the tinylid refresh actually re-downloads (installModel copies verified files).
        private const val LEGACY_INSTALL_ID_V2 = "tinyasr-model-set-v2\n78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69\nf6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31\n866dcbc28e0c02df2ef06bed564d0b94ccb7c680baa835fcc3f06ab01e7c123b\n"
        private const val INSTALL_ID = "tinyasr-model-set-v3\n78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69\nf6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31\nfd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc\n"
        private const val ASR_SIZE = 38_257_705L
        private const val VAD_SIZE = 2_204_103L
        private const val LID_SIZE = 4_443_098L
        private const val ASR_URL = "https://raw.githubusercontent.com/dkaraush/tinyasr/e20edf8ddb7e5b29e5565ad5bbf35b15285e59f0/models"
        private const val LID_URL = ASR_URL
        private const val ASR_ARCHIVE_SHA256 = "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53"
        private const val VAD_ARCHIVE_SHA256 = "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13"
        private const val LID_ARCHIVE_SHA256 = "3c5a84e8ef21c8245f07a9fe1f3ea2c0bf1366b2a2db7ecc26668d491ecf8e79"
        private const val ASR_SHA256 = "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"
        private const val VAD_SHA256 = "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"
        private const val LID_SHA256 = "fd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc"
        private val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "speech-model-download") }
        private val installLock = Any()
    }

}
