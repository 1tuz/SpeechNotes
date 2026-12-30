package com.example.speechnotes.speech.native

import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Files are streamed into a private staging directory. Only a verified directory is published. */
internal object WrenPackage {
    const val DOWNLOAD = "https://github.com/1tuz/SpeechNotes/releases/download/translate-int8-v1/SpeechNotes-Translate-INT8-v1.zip"
    const val DOWNLOAD_BYTES = 300_018_656L
    private val files = mapOf(
        "model.bin" to (346294656L to "9b77e4ef78fc34332aa793f06fc624f4fc99f4f0d920843d9ec4ff21eca9e584"),
        "shared_vocabulary.json" to (3224596L to "51655e2e1d2229c9330334d98e1ff988cf0a228936741ee2d3ca5c2d573d9b51"),
        "merges.bin" to (4183248L to "7b2462a1f6f72aeb56f53e7fd89c948b4538c1ff62a48bc257752715ee950178"),
        "config.json" to (292L to "3d6ea7d44a24c31d01f60176e23b1d3b9560017f850bf2bad9af634e73bd47a3"),
        "LICENSE" to (3836L to "b77ea6fedf151f7f524588f9633cd3ff36e2904e5e323b659af62769b3396adf"),
        "LICENSE_NOTICE.md" to (2247L to "e90871e0e0775b99cd9fdedbfd508ec31ce1f967200c1292c30babd44781d373"),
        "NOTICE" to (1377L to "379bd23d503e397c51ff2237847cc7effcdab035dd63b8bc06b8cea7252b10f2"),
        "NOTICE.txt" to (899L to "2b9d0c76776be5b74864e100805fdd6644d73f85029680129b312a752cfc5ab2"),
        "Gemma-Terms.md" to (10162L to "62ecf72b0b40271d6ef66d49368be0cfafe66ecb3b98a39ef0e9746af5983ba3"),
    )
    val installedBytes = files.values.sumOf { it.first }
    fun directory(parent: File) = File(parent, "wren-int8-v1")
    fun installed(parent: File): Boolean {
        val dir = directory(parent)
        return dir.isDirectory && files.all { (key, spec) -> File(dir, key).length() == spec.first }
    }

    fun download(parent: File, onProgress: (Int) -> Unit) {
        val connection = URL(DOWNLOAD).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.useCaches = false
            connection.setRequestProperty("Accept-Encoding", "identity")
            check(connection.responseCode == HttpURLConnection.HTTP_OK)
            check(connection.contentLengthLong.let { it < 0 || it == DOWNLOAD_BYTES })
            connection.inputStream.use { install(parent, it, onProgress) }
        } finally {
            connection.disconnect()
        }
    }

    @Synchronized
    fun install(parent: File, source: InputStream, onProgress: (Int) -> Unit) {
        val dest = directory(parent)
        val stage = File(parent, "wren-int8-v1.partial")
        stage.deleteRecursively()
        check(stage.mkdirs())
        try {
            var written = 0L
            var previous = -1
            val pending = files.toMutableMap()
            val buffer = ByteArray(128 * 1024)
            ZipInputStream(source.buffered(buffer.size)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(entry.name.startsWith("wren/"))
                    val name = entry.name.removePrefix("wren/")
                    val (size, expected) = requireNotNull(pending.remove(name))
                    val hash = MessageDigest.getInstance("SHA-256")
                    var bytes = 0L
                    File(stage, name).outputStream().use { out ->
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            bytes += n
                            require(bytes <= size)
                            out.write(buffer, 0, n)
                            hash.update(buffer, 0, n)
                            written += n
                            val percent = (written * 99 / installedBytes).toInt()
                            if (percent != previous) {
                                previous = percent
                                onProgress(percent)
                            }
                        }
                        out.fd.sync()
                    }
                    require(bytes == size && hash.digest().joinToString("") { "%02x".format(it) } == expected)
                }
            }
            require(pending.isEmpty())
            if (installed(parent)) return
            if (dest.exists()) check(dest.deleteRecursively())
            Files.move(stage.toPath(), dest.toPath(), ATOMIC_MOVE)
            onProgress(100)
        } finally {
            stage.deleteRecursively()
        }
    }
}
