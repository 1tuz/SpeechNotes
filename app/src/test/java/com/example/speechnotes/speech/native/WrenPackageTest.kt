package com.example.speechnotes.speech.native

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WrenPackageTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun failedInstallLeavesNoFiles() {
        for (name in listOf("wren/../bad", "wren/model.bin", "unknown", "wren/config.json")) {
            val archive = ByteArrayOutputStream()
            ZipOutputStream(archive).use {
                it.putNextEntry(ZipEntry(name))
                it.write(ByteArray(292))
            }
            assertTrue(runCatching {
                WrenPackage.install(folder.root, archive.toByteArray().inputStream()) {}
            }.isFailure)
            assertFalse(WrenPackage.installed(folder.root))
            assertTrue(folder.root.listFiles()!!.isEmpty())
        }
    }

    @Test fun downloadPublicPackageWhenRequested() {
        org.junit.Assume.assumeTrue(System.getenv("SPEECHNOTES_TEST_DOWNLOAD") == "1")
        var percent = 0
        WrenPackage.download(folder.root) { assertTrue(it >= percent); percent = it }
        assertEquals(100, percent)
        assertTrue(WrenPackage.installed(folder.root))
    }

    @Test fun installRealPackageWhenPresent() {
        val zip = File("build/outputs/SpeechNotes-Translate-INT8-v1.zip")
        org.junit.Assume.assumeTrue(zip.isFile)
        var percent = 0
        zip.inputStream().use { input ->
            WrenPackage.install(folder.root, input) { assertTrue(it >= percent); percent = it }
        }
        assertEquals(100, percent)
        assertTrue(WrenPackage.installed(folder.root))
        assertEquals(353721313L, WrenPackage.installedBytes)
        assertTrue(WrenPackage.directory(folder.root).deleteRecursively())
        assertFalse(WrenPackage.installed(folder.root))
    }
}
