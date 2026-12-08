package com.example.speechnotes.speech.diarization

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/** Streams 16 kHz, mono, signed PCM16 into a WAV in app-private storage. */
class PcmAudioArchive(private val filesDir: File) {
    private var active: ActiveArchive? = null

    @Synchronized
    fun open(noteId: String, runId: String) {
        check(active == null) { "An audio archive is already open" }
        require(noteId.isNotBlank()) { "noteId must not be blank" }
        require(runId.isNotBlank()) { "runId must not be blank" }
        val directory = File(filesDir, DIRECTORY_NAME)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create audio archive directory")
        }
        val target = File(directory, "${safeId(noteId)}-${safeId(runId)}-${UUID.randomUUID()}.wav")
        val temporary = File(directory, ".${UUID.randomUUID()}.tmp")
        val output = BufferedOutputStream(FileOutputStream(temporary), BUFFER_SIZE)
        try {
            output.write(ByteArray(WAV_HEADER_SIZE))
            active = ActiveArchive(noteId, target, temporary, output)
        } catch (failure: Throwable) {
            try { output.close() } catch (_: Throwable) { }
            temporary.delete()
            throw failure
        }
    }

    /** Appends [count] samples from [samples]. No audio is added when the caller pauses. */
    @Synchronized
    fun append(samples: ShortArray, count: Int) {
        require(count in 0..samples.size) { "count must be within the input array" }
        val archive = checkNotNull(active) { "No audio archive is open" }
        val byteCount = count.toLong() * BYTES_PER_SAMPLE
        check(archive.dataBytes + byteCount <= MAX_DATA_BYTES) { "WAV exceeds the RIFF size limit" }
        for (index in 0 until count) {
            val sample = samples[index].toInt()
            archive.output.write(sample and 0xff)
            archive.output.write((sample ushr 8) and 0xff)
        }
        archive.dataBytes += byteCount
    }

    @Synchronized
    fun finish(noteId: String): File {
        val archive = checkNotNull(active) { "No audio archive is open" }
        require(noteId == archive.noteId) { "noteId does not match the open archive" }
        try {
            archive.output.flush()
            archive.output.close()
            RandomAccessFile(archive.temporary, "rw").use { file ->
                writeHeader(file, archive.dataBytes)
                file.fd.sync()
            }
            if (!archive.temporary.renameTo(archive.target)) {
                throw IOException("Could not atomically finalize audio archive")
            }
            active = null
            return archive.target
        } catch (failure: Throwable) {
            active = null
            archive.temporary.delete()
            throw failure
        }
    }

    @Synchronized
    fun cancel() {
        val archive = active ?: return
        active = null
        try { archive.output.close() } finally { archive.temporary.delete() }
    }

    private fun safeId(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun writeHeader(file: RandomAccessFile, dataBytes: Long) {
        file.seek(0)
        file.writeAscii("RIFF")
        file.writeLe32(36L + dataBytes)
        file.writeAscii("WAVE")
        file.writeAscii("fmt ")
        file.writeLe32(16)
        file.writeLe16(1)
        file.writeLe16(1)
        file.writeLe32(SAMPLE_RATE.toLong())
        file.writeLe32(SAMPLE_RATE.toLong() * BYTES_PER_SAMPLE)
        file.writeLe16(BYTES_PER_SAMPLE)
        file.writeLe16(16)
        file.writeAscii("data")
        file.writeLe32(dataBytes)
    }

    private fun RandomAccessFile.writeAscii(value: String) = write(value.toByteArray(Charsets.US_ASCII))
    private fun RandomAccessFile.writeLe16(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
    }
    private fun RandomAccessFile.writeLe32(value: Long) {
        write((value and 0xff).toInt())
        write(((value ushr 8) and 0xff).toInt())
        write(((value ushr 16) and 0xff).toInt())
        write(((value ushr 24) and 0xff).toInt())
    }

    private data class ActiveArchive(
        val noteId: String,
        val target: File,
        val temporary: File,
        val output: BufferedOutputStream,
        var dataBytes: Long = 0
    )

    private companion object {
        const val DIRECTORY_NAME = "speech_audio_archives"
        const val SAMPLE_RATE = 16_000
        const val BYTES_PER_SAMPLE = 2
        const val WAV_HEADER_SIZE = 44
        const val BUFFER_SIZE = 32 * 1024
        const val MAX_DATA_BYTES = 0xffff_ffffL - 36
    }
}
