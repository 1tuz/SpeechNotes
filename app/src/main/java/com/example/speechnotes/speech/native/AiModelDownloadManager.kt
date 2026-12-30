package com.example.speechnotes.speech.native

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** The PP-OCRv5 ncnn conversions DroidOCR ships, pinned to one commit of its repository. */
private const val DROIDOCR_ASSETS =
    "https://raw.githubusercontent.com/Tenshi18/DroidOCR/3e29dfcb183345a8761bb97be67c35dec077e66c/app/src/main/assets"

/** Downloads optional on-device AI weights into private app storage, outside the APK. */
class AiModelDownloadManager(context: Context) {
    enum class Model(
        internal val fileName: String,
        internal val url: String,
        internal val sha256: String,
        internal val sizeBytes: Long,
        val expectedSizeLabel: String,
    ) {
        TRANSLATION_COMPACT(
            "HY-MT1.5-1.8B-Q4_K_M.gguf",
            "https://huggingface.co/tencent/HY-MT1.5-1.8B-GGUF/resolve/265b2e615a7dc9b06c435dc878829ad99a512ba2/HY-MT1.5-1.8B-Q4_K_M.gguf",
            "4383ac0c3c8e476de98ff979c2a3f069f8c4fb385e7860cf2d28da896cc477c7",
            1_133_080_512L,
            "1.13 GB",
        ),
        TRANSLATION(
            "Hy-MT3-1.8B.f16.gguf",
            "https://huggingface.co/mradermacher/Hy-MT3-1.8B-GGUF/resolve/6b6982b3dedf8f2c44dd77459dac2b2c40d225b7/Hy-MT3-1.8B.f16.gguf",
            "0b8788407658364062891000ed7e57f6918384a3bf79abf1ecd90d55f077f84a",
            3_587_535_424L,
            "3.59 GB",
        ),
        QWEN_CORRECTION(
            "Qwen3.5-0.8B_mixed48_h1024.litertlm",
            "https://huggingface.co/litert-community/Qwen3.5-0.8B/resolve/7c656dc9e84b135df6b702e54fbe14a05c67abb8/Qwen3.5-0.8B_mixed48_h1024.litertlm",
            "61c65dbcaa86461184df1b60a82941c5d3e65fb535411d1b2192ccf222e98b35",
            486_539_264L,
            "464 MiB",
        ),
        EMBEDDING_SEARCH(
            "embeddinggemma-2-text-270m.litertlm",
            "https://huggingface.co/litert-community/embeddinggemma-2-text-270m-litert-lm/resolve/8c9f652/embeddinggemma-2-text-270m.litertlm",
            "2d079ee2f6f066b1f368e8d7c819f55214eaef1d0513b312321901f30ab286fb",
            164_626_432L,
            "165 MB",
        ),
        // The text-recognition kit (PP-OCRv5 mobile + East-Slavic recognizer) is one card on the
        // models screen but five files here; see ocr/OcrModelKit.kt.
        OCR_DET_PARAM(
            "ocr-PP_OCRv5_mobile_det.ncnn.param",
            "$DROIDOCR_ASSETS/PP_OCRv5_mobile_det.ncnn.param",
            "358f459680ae0e7a73e477469e529ce116f68c629019ec7a0b6457d2d9117934",
            24_821L,
            "25 KB",
        ),
        OCR_DET_BIN(
            "ocr-PP_OCRv5_mobile_det.ncnn.bin",
            "$DROIDOCR_ASSETS/PP_OCRv5_mobile_det.ncnn.bin",
            "857a96bc963725105b78a178dfcc3c0c3db1a7b9eef32244367b2cb105ccf60b",
            2_357_216L,
            "2.4 MB",
        ),
        OCR_REC_PARAM(
            "ocr-eslav_ppocrv5_rec.ncnn.param",
            "$DROIDOCR_ASSETS/eslav_ppocrv5_rec.ncnn.param",
            "b97bcb996eeb27971bad8c7e7fcfc142cb3b50e6623fc522a41fe81cd2ab04fe",
            19_226L,
            "19 KB",
        ),
        OCR_REC_BIN(
            "ocr-eslav_ppocrv5_rec.ncnn.bin",
            "$DROIDOCR_ASSETS/eslav_ppocrv5_rec.ncnn.bin",
            "b530de10b75d051a688e160f09b209a968a59352fa2dd9d21133abeb4689edf9",
            3_918_704L,
            "3.9 MB",
        ),
        OCR_DICT(
            "ocr-ppocrv5_eslav_dict.txt",
            "$DROIDOCR_ASSETS/ppocrv5_eslav_dict.txt",
            "3e95f1581557162870cacdba5af91a4c6be2890710d395b0c3c7578e7ee5e6eb",
            1_663L,
            "2 KB",
        ),
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val downloading = AtomicBoolean(false)
    private val directory get() = File(appContext.noBackupFilesDir, DIRECTORY)

    private val parent = appContext.noBackupFilesDir

    private val Model.engine: NativeEngine
        get() = when (this) {
            Model.TRANSLATION, Model.TRANSLATION_COMPACT -> NativeEngine.LLAMA
            Model.QWEN_CORRECTION, Model.EMBEDDING_SEARCH -> NativeEngine.LITERT
            else -> NativeEngine.OCR
        }

    fun isInstalled(model: Model): Boolean = hasWeights(model) && model.engine.installed(parent)

    fun weightBytes(model: Model) = if (hasWeights(model)) 0L else model.sizeBytes
    fun engineBytes(model: Model) = model.engine.missingBytes(parent)
    fun downloadBytes(model: Model) = weightBytes(model) + engineBytes(model)

    // Each shared library contributes to just one installed card in the storage chart.
    private fun ownsEngine(model: Model) = Model.entries.firstOrNull {
        it.engine == model.engine && hasWeights(it)
    } == model

    private fun hasWeights(model: Model): Boolean {
        val file = File(directory, model.fileName)
        val marker = markerFile(model)
        return file.isFile && file.length() == model.sizeBytes &&
            marker.isFile && runCatching { marker.readText() == installId(model) }.getOrDefault(false)
    }

    /** Exact bytes occupied by the verified model file. */
    fun installedSizeBytes(model: Model): Long? {
        if (!isInstalled(model)) return null
        return model.sizeBytes + if (ownsEngine(model)) model.engine.installedBytes else 0L
    }

    /** Download on a worker; progress and result callbacks are delivered on the main thread. */
    fun download(model: Model, onProgress: (Int) -> Unit, onResult: (Result<Unit>) -> Unit) {
        if (!downloading.compareAndSet(false, true)) {
            main.post { onResult(Result.failure(IllegalStateException("An AI model download is already running"))) }
            return
        }
        executor.execute {
            val result = runCatching { downloadAndInstall(model, onProgress) }
                .onFailure { Log.w(LOG_TAG, "Download of ${model.fileName} failed", it) }
            downloading.set(false)
            main.post { onResult(result) }
        }
    }

    /** True when a complete-looking model file is on disk but has not been marked as installed. */
    fun hasRecoverableFile(model: Model): Boolean = synchronized(installLock) {
        if (!model.engine.installed(parent) || hasWeights(model)) return@synchronized false
        val complete = File(directory, model.fileName)
        complete.isFile && complete.length() == model.sizeBytes || directory.listFiles().orEmpty().any {
            it.isFile && it.name.startsWith("${model.fileName}.part-") && it.length() == model.sizeBytes
        }
    }

    /** Deletes what no code path installs any more: archives of rejected files and incomplete interrupted downloads. Runs once per process, before any download can be in flight. */
    fun purgeLeftovers() {
        if (!leftoversPurged.compareAndSet(false, true)) return
        synchronized(installLock) {
            directory.listFiles().orEmpty().forEach { file ->
                val name = file.name
                val obsolete = name.contains(".invalid-") || name.contains(".deleted-")
                val incompletePart = Model.entries.any { model ->
                    name.startsWith("${model.fileName}.part-") && file.length() != model.sizeBytes
                }
                val wrongSizedTarget = Model.entries.any { model -> name == model.fileName && file.length() != model.sizeBytes }
                if (file.isFile && (obsolete || incompletePart || wrongSizedTarget)) discard(file)
            }
        }
    }

    /**
     * Verify a complete model file whose install marker is missing or stale, then restore the
     * marker atomically. Hashing runs on the model worker; callers should keep showing a checking
     * state until [onResult] arrives.
     */
    fun recoverExisting(model: Model, onResult: (Result<Boolean>) -> Unit) {
        executor.execute {
            val result = runCatching {
                synchronized(installLock) {
                    if (isInstalled(model)) true else restoreExistingModel(model)
                }
            }
            main.post { onResult(result) }
        }
    }

    fun delete(model: Model): Boolean = synchronized(installLock) {
        val file = File(directory, model.fileName)
        val marker = markerFile(model)
        if (!file.exists()) {
            marker.delete()
            return@synchronized true
        }
        val retired = File(directory, "${model.fileName}.deleted-${System.nanoTime()}")
        if (!file.renameTo(retired)) return@synchronized false
        marker.delete()
        executor.execute { retired.delete() }
        if (Model.entries.none { it.engine == model.engine && hasWeights(it) }) {
            return@synchronized model.engine.remove(parent)
        }
        true
    }

    /** Returns the installed file only after checking its pinned digest. */
    internal fun modelFile(model: Model): File {
        val file = File(directory, model.fileName)
        val verified = synchronized(installLock) {
            isInstalled(model) || restoreExistingModel(model)
        }
        check(verified && file.isFile && sha256(file) == model.sha256) {
            "${model.fileName} is missing or damaged. Download it again in Settings."
        }
        model.engine.load(parent)
        return file
    }

    private fun downloadAndInstall(model: Model, onProgress: (Int) -> Unit) = synchronized(installLock) {
        val engineShare = (100 * model.engine.missingBytes(parent) / downloadBytes(model).coerceAtLeast(1)).toInt()
        model.engine.ensure(parent) { n -> main.post { onProgress(n * engineShare / 100) } }
        if (isInstalled(model)) {
            main.post { onProgress(100) }
            return@synchronized
        }
        if (restoreExistingModel(model)) {
            main.post { onProgress(100) }
            return@synchronized
        }
        val parent = directory.parentFile ?: error("Unable to resolve AI model directory")
        check(parent.exists() || parent.mkdirs()) { "Unable to create local AI model directory" }
        check(directory.exists() || directory.mkdirs()) { "Unable to create local AI model directory" }
        val target = File(directory, model.fileName)
        val temporary = File(directory, "${model.fileName}.part-${System.nanoTime()}")
        try {
            val connection = (URL(model.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
                requestMethod = "GET"
                instanceFollowRedirects = true
            }
            try {
                val status = connection.responseCode
                check(status in 200..299) { "Model server returned HTTP $status for ${model.fileName}" }
                val length = connection.contentLengthLong
                var received = 0L
                var lastProgress = -1
                connection.inputStream.use { input -> FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        received += count
                        if (length > 0) {
                            val progress = (received * 100 / length).toInt().coerceIn(0, 99)
                            if (progress != lastProgress) {
                                lastProgress = progress
                                main.post { onProgress(engineShare + progress * (100 - engineShare) / 100) }
                            }
                        }
                    }
                    output.fd.sync()
                } }
            } finally {
                connection.disconnect()
            }
            check(temporary.length() == model.sizeBytes) {
                "Downloaded ${model.fileName} has the wrong size (${temporary.length()} bytes)"
            }
            check(sha256(temporary) == model.sha256) { "Downloaded ${model.fileName} failed SHA-256 verification" }
            Files.move(temporary.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            writeInstallMarker(model)
            Log.i(LOG_TAG, "Installed ${model.fileName}")
            main.post { onProgress(100) }
            Unit
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    /** Caller holds installLock. Restores a marker or a complete interrupted download after SHA verification. */
    private fun restoreExistingModel(model: Model): Boolean {
        val file = File(directory, model.fileName)
        if (file.isFile && file.length() == model.sizeBytes) {
            if (isValidModelCandidate(file.length(), sha256(file), model.sizeBytes, model.sha256)) {
                writeInstallMarker(model)
                Log.i(LOG_TAG, "Restored install receipt for ${model.fileName}")
                return isInstalled(model)
            }
            discard(file)
        }

        val parts = directory.listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.startsWith("${model.fileName}.part-") && it.length() == model.sizeBytes }
        for (part in parts) {
            if (isValidModelCandidate(part.length(), sha256(part), model.sizeBytes, model.sha256)) {
                Files.move(part.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                writeInstallMarker(model)
                Log.i(LOG_TAG, "Installed ${model.fileName} from a finished interrupted download")
                return isInstalled(model)
            }
            discard(part)
        }
        return false
    }

    /** A file that looks complete but fails verification is never useful: drop it instead of re-hashing it. */
    private fun discard(file: File) {
        Log.i(LOG_TAG, "Discarded ${file.name}: checksum or size does not match")
        if (!file.delete()) Log.w(LOG_TAG, "Could not delete ${file.name}")
    }

    private fun writeInstallMarker(model: Model) {
        val marker = markerFile(model)
        if (marker.isFile && runCatching { marker.readText() == installId(model) }.getOrDefault(false)) return
        val markerTemporary = File(directory, "${model.fileName}.install-${System.nanoTime()}")
        try {
            FileOutputStream(markerTemporary).use { output ->
                output.write(installId(model).toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(markerTemporary.toPath(), marker.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            if (markerTemporary.exists()) markerTemporary.delete()
        }
    }

    private fun markerFile(model: Model) = File(directory, "${model.fileName}.install.ok")

    private fun installId(model: Model) = "${model.fileName}\n${model.sizeBytes}\n${model.sha256}\n"

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    companion object {
        private const val DIRECTORY = "ai-models"
        private const val LOG_TAG = "SpeechNotesModels"
        private val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "ai-model-download") }
        private val installLock = Any()
        private val leftoversPurged = AtomicBoolean(false)
    }
}

/** Small pure predicate shared by recovery logic and unit tests. */
internal fun isValidModelCandidate(
    actualSize: Long,
    actualSha256: String,
    expectedSize: Long,
    expectedSha256: String,
): Boolean = actualSize == expectedSize && actualSha256.equals(expectedSha256, ignoreCase = true)
