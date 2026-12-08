package com.example.speechnotes.speech.diarization

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

class PcmAudioArchiveTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun streamsPcmAndWritesValidWaveHeaderOnFinish() {
        val archive = PcmAudioArchive(temp.root)
        archive.open("note-1", "run-1")
        archive.append(shortArrayOf(0x1234, -2), 2)
        archive.append(shortArrayOf(7, 8, 9), 1)
        val wav = archive.finish("note-1")
        RandomAccessFile(wav, "r").use { input ->
            val header = ByteArray(44)
            input.readFully(header)
            assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
            assertEquals(42L, le32(header, 4))
            assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
            assertEquals(16000L, le32(header, 24))
            assertEquals(32000L, le32(header, 28))
            assertEquals(1, le16(header, 22))
            assertEquals(16, le16(header, 34))
            assertEquals(6L, le32(header, 40))
            val pcm = ByteArray(6)
            input.readFully(pcm)
            assertArrayEquals(byteArrayOf(0x34, 0x12, 0xfe.toByte(), 0xff.toByte(), 7, 0), pcm)
        }
        assertEquals(1, wav.parentFile!!.listFiles()!!.size)
    }

    @Test fun cancelDeletesPartialArchive() {
        val archive = PcmAudioArchive(temp.root)
        archive.open("note", "run")
        archive.append(shortArrayOf(1, 2), 2)
        archive.cancel()
        assertEquals(0, temp.root.walkTopDown().filter { it.isFile }.count())
    }

    @Test fun rejectsInvalidAppendCountWithoutLeavingPartialFile() {
        val archive = PcmAudioArchive(temp.root)
        archive.open("../note", "run")
        try {
            archive.append(shortArrayOf(1), 2)
            fail("count beyond input must fail")
        } catch (_: IllegalArgumentException) { }
        archive.cancel()
        assertEquals(0, temp.root.walkTopDown().filter { it.isFile }.count())
    }

    private fun le16(bytes: ByteArray, offset: Int) =
        (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
    private fun le32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xff) or ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or ((bytes[offset + 3].toLong() and 0xff) shl 24)
}
