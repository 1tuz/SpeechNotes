package com.example.speechnotes.speech.native

import com.example.speechnotes.BuildConfig
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Files are listed in linker dependency order. Only these pinned arm64 binaries can be loaded. */
internal enum class NativeEngine(val downloadBytes: Long, private vararg val libraries: Library) {
    LITERT(7319917L,
        Library("libLiteRt.so", 5935696L, "5ec8af1570c2e9e150e0489f3bcdd15e1398ffa73999c3daa2eb5959dd5e5e88"),
        Library("liblitertlm_jni.so", 10858072L, "b23a2fc24e247fceca0029fcb245e5e1241ceeb14eaf57d31260723be4051ad2"),
    ),
    LLAMA(2664576L,
        Library("libmtllama.so", 7086112L, "4f8b056171884e714a1d7759617260d4588e1349d5fcdd83d2e9552df01a5778"),
    ),
    OCR(3003538L,
        Library("libocr_jni.so", 6781304L, "88ed40dda734f8e7bc9c9914bb5025cb46281e2b4a71fc88adcfd87d01e772d3"),
    ),
    SPEAKERS(6672614L,
        Library("libonnxruntime.so", 18214224L, "3fc3e79539f06f67360a810e60eb5c513db5febc16f7bc71e5d9e8ce39e3d775"),
        Library("libonnxruntime4j_jni.so", 75720L, "adcaf5e11ff65ad7b54725b2869118568b14ce2f3596d1b6f082ed0c774f2539"),
        Library("libspeaker_cluster_jni.so", 300664L, "978ec8ddf3a29ddc3b3b6b84562b25877c428e31c0e95012bba6110dfdccccbb"),
    ),
    WREN(1403870L,
        Library("libwren.so", 4587656L, "0f09d2c6758d30b3720e30d1ded8290964f2db6f6902d6a0030d5c84b7db95d1"),
    );

    private data class Library(val file: String, val size: Long, val sha: String)

    private val id = "${name.lowercase()}-arm64-v1"
    private fun directory(parent: File) = File(parent, "engines/$id")
    val installedBytes get() = if (BuildConfig.BUNDLED_ENGINES) 0L else libraries.sumOf { it.size }
    @Volatile private var loaded = false

    fun installed(parent: File) = BuildConfig.BUNDLED_ENGINES || libraries.all {
        File(directory(parent), it.file).length() == it.size
    }

    fun missingBytes(parent: File) = if (installed(parent)) 0L else downloadBytes

    @Synchronized
    fun ensure(
        parent: File,
        connectionChanged: (HttpURLConnection?) -> Unit = {},
        checkCancelled: () -> Unit = {},
        progress: (Int) -> Unit = {},
    ) {
        if (installed(parent)) return
        // A release redirect or a stalled CDN connection can time out. Retry once
        // from an empty staging directory, keeping the visible progress monotonic.
        var last = -1
        for (attempt in 0..1) {
            try {
                fetch(parent, connectionChanged, checkCancelled) { percent ->
                    if (percent > last) {
                        last = percent
                        progress(percent)
                    }
                }
                return
            } catch (e: SocketTimeoutException) {
                checkCancelled()
                if (attempt != 0) throw e
            }
        }
    }

    private fun fetch(
        parent: File,
        connectionChanged: (HttpURLConnection?) -> Unit,
        checkCancelled: () -> Unit,
        progress: (Int) -> Unit,
    ) {
        val url = URL("https://github.com/1tuz/SpeechNotes/releases/download/engines-arm64-v1/$id.zip")
        val connection = url.openConnection() as HttpURLConnection
        try {
            connectionChanged(connection)
            checkCancelled()
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.useCaches = false
            connection.setRequestProperty("Accept-Encoding", "identity")
            check(connection.responseCode == 200)
            check(connection.contentLengthLong.let { it < 0 || it == downloadBytes })
            connection.inputStream.use { input -> install(parent, input) { checkCancelled(); progress(it) } }
        } finally {
            connectionChanged(null)
            connection.disconnect()
        }
    }

    @Synchronized
    internal fun install(parent: File, input: InputStream, progress: (Int) -> Unit) {
        val dest = directory(parent)
        val stage = File(dest.parentFile, "$id.partial")
        stage.deleteRecursively()
        check(stage.mkdirs())
        try {
            val buffer = ByteArray(128 * 1024)
            var written = 0L
            ZipInputStream(input.buffered(buffer.size)).use { zip ->
                for (lib in libraries) {
                    require(zip.nextEntry?.name == lib.file)
                    val target = File(stage, lib.file)
                    val digest = MessageDigest.getInstance("SHA-256")
                    target.outputStream().use { out ->
                        check(target.setReadOnly())
                        var bytes = 0L
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            bytes += count
                            require(bytes <= lib.size)
                            digest.update(buffer, 0, count)
                            out.write(buffer, 0, count)
                            written += count
                            progress((written * 99 / installedBytes).toInt())
                        }
                        check(bytes == lib.size && digest.hex() == lib.sha)
                        out.fd.sync()
                    }
                }
                check(zip.nextEntry == null)
            }
            if (dest.exists()) check(dest.deleteRecursively())
            Files.move(stage.toPath(), dest.toPath(), ATOMIC_MOVE)
        } finally {
            stage.deleteRecursively()
        }
    }

    @Synchronized
    fun remove(parent: File): Boolean = directory(parent).deleteRecursively()

    /** Called only by inference workers. Check every file before loading even the first dependency. */
    @Synchronized
    fun load(parent: File) {
        if (loaded) return
        if (BuildConfig.BUNDLED_ENGINES) {
            for (lib in libraries) System.loadLibrary(lib.file.removePrefix("lib").removeSuffix(".so"))
        } else {
            val files = libraries.map { lib ->
                val file = File(directory(parent), lib.file)
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { stream ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                if (digest.hex() != lib.sha) {
                    remove(parent)
                    error("Engine checksum mismatch: $id")
                }
                file.absolutePath
            }
            files.forEach(System::load)
        }
        loaded = true
    }

    companion object {
        private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

        // ONNX's Android binding calls loadLibrary even after its JNI libraries have been loaded.
        @JvmStatic fun loadOnnx(name: String) {
            if (name !in setOf("onnxruntime", "onnxruntime4j_jni") || !SPEAKERS.loaded) {
                throw UnsatisfiedLinkError("ONNX runtime is not loaded: $name")
            }
        }
    }
}
