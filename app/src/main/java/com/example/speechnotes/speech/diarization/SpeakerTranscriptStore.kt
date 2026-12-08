package com.example.speechnotes.speech.diarization

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Versioned sidecar for note-local speaker labels, names, edits and the optional audio source. */
class SpeakerTranscriptStore(private val directory: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "speaker-transcripts"))

    @Synchronized fun save(noteId: Long, transcript: SpeakerTranscript) {
        require(noteId > 0)
        require(transcript.blocks.size <= MAX_BLOCKS)
        check(directory.exists() || directory.mkdirs()) { "Could not create speaker metadata directory" }
        val target = file(noteId)
        val temporary = File(directory, "${target.name}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                DataOutputStream(output).use { data ->
                    data.writeInt(MAGIC)
                    data.writeInt(VERSION)
                    data.writeString(transcript.text)
                    data.writeString(transcript.audioPath.orEmpty())
                    data.writeInt(transcript.names.size)
                    transcript.names.toSortedMap().forEach { (id, name) ->
                        data.writeInt(id)
                        data.writeString(name)
                    }
                    data.writeInt(transcript.blocks.size)
                    transcript.blocks.forEach { block ->
                        data.writeInt(block.startOffset)
                        data.writeInt(block.endOffset)
                        data.writeLong(block.startMs)
                        data.writeLong(block.endMs)
                        data.writeInt(block.speakerId ?: -1)
                        data.writeBoolean(block.manual)
                    }
                    data.writeInt(transcript.utterances.size)
                    transcript.utterances.forEach { item ->
                        data.writeInt(item.startOffset)
                        data.writeInt(item.endOffset)
                        data.writeLong(item.startMs)
                        data.writeLong(item.endMs)
                    }
                    data.flush()
                    output.fd.sync()
                }
            }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally { temporary.delete() }
    }

    @Synchronized fun load(noteId: Long): SpeakerTranscript? {
        val source = file(noteId)
        if (!source.isFile) return null
        require(source.length() in 1..MAX_FILE_BYTES) { "Speaker metadata size is invalid" }
        DataInputStream(FileInputStream(source)).use { data ->
            require(data.readInt() == MAGIC && data.readInt() == VERSION) { "Speaker metadata version is invalid" }
            val text = data.readString()
            val audioPath = data.readString().ifBlank { null }
            val namesCount = data.readInt()
            require(namesCount in 0..MAX_NAMES)
            val names = buildMap {
                repeat(namesCount) {
                    val id = data.readInt()
                    val name = data.readString()
                    require(id >= 0 && name.isNotBlank())
                    put(id, name)
                }
            }
            val count = data.readInt()
            require(count in 0..MAX_BLOCKS)
            val blocks = List(count) {
                val start = data.readInt()
                val end = data.readInt()
                val startMs = data.readLong()
                val endMs = data.readLong()
                val speaker = data.readInt()
                val manual = data.readBoolean()
                require(start in 0..text.length && end in 0..text.length && end > start)
                require(startMs >= 0 && endMs > startMs && speaker >= -1)
                SpeakerBlock(start, end, startMs, endMs, speaker.takeIf { it >= 0 }, manual)
            }
            val utteranceCount = data.readInt()
            require(utteranceCount in 0..MAX_BLOCKS)
            val utterances = List(utteranceCount) {
                val start = data.readInt()
                val end = data.readInt()
                val startMs = data.readLong()
                val endMs = data.readLong()
                require(start in 0..text.length && end in 0..text.length && end > start)
                require(startMs >= 0 && endMs > startMs)
                TimedUtterance(start, end, startMs, endMs)
            }
            require(data.read() == -1) { "Speaker metadata has trailing bytes" }
            return SpeakerTranscript(text, blocks, names, audioPath, utterances)
        }
    }

    @Synchronized fun delete(noteId: Long) {
        val target = file(noteId)
        if (target.exists()) check(target.delete()) { "Could not delete speaker metadata" }
    }

    private fun file(noteId: Long): File {
        require(noteId > 0)
        return File(directory, "$noteId.bin")
    }

    private fun DataOutputStream.writeString(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_STRING_BYTES)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readString(): String {
        val count = readInt()
        require(count in 0..MAX_STRING_BYTES)
        return ByteArray(count).also { readFully(it) }.toString(Charsets.UTF_8)
    }

    private companion object {
        const val MAGIC = 0x53504b52
        const val VERSION = 2
        const val MAX_STRING_BYTES = 2_000_000
        const val MAX_FILE_BYTES = 10_000_000L
        const val MAX_BLOCKS = 100_000
        const val MAX_NAMES = 1_000
    }
}
