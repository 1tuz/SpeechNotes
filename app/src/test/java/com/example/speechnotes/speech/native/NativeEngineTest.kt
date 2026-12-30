package com.example.speechnotes.speech.native

import com.example.speechnotes.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NativeEngineTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun rejectsWrongNamesAndInvalidBinaries() {
        assumeTrue(!BuildConfig.BUNDLED_ENGINES)
        val engine = NativeEngine.WREN
        for (name in listOf("../libwren.so", "libocr_jni.so", "libwren.so")) {
            val archive = ByteArrayOutputStream()
            ZipOutputStream(archive).use {
                it.putNextEntry(ZipEntry(name))
                it.write(ByteArray(engine.installedBytes.toInt()))
            }
            assertTrue(runCatching {
                engine.install(folder.root, archive.toByteArray().inputStream()) {}
            }.isFailure)
            assertFalse(engine.installed(folder.root))
            assertFalse(folder.root.walk().any { it.isFile })
        }
    }

    @Test fun installAllAndRejectTamperingBeforeLinking() {
        assumeTrue(!BuildConfig.BUNDLED_ENGINES)
        val packages = File("build/outputs/engines")
        assumeTrue(packages.isDirectory)
        for (engine in NativeEngine.entries) {
            val archive = File(packages, "${engine.name.lowercase()}-arm64-v1.zip")
            assertEquals(engine.downloadBytes, archive.length())
            val base = folder.newFolder()
            archive.inputStream().use { input -> engine.install(base, input) {} }
            assertTrue(engine.installed(base))
            assertEquals(0L, engine.missingBytes(base))
            assertEquals(engine.installedBytes, base.walk().filter { it.isFile }.sumOf { it.length() })
            val lib = base.walk().first { it.isFile }
            assertTrue(lib.setWritable(true))
            java.io.RandomAccessFile(lib, "rw").use { it.write(0) }
            val error = runCatching { engine.load(base) }.exceptionOrNull()
            assertTrue(error is IllegalStateException && error.message!!.contains("checksum"))
            assertFalse(engine.installed(base))
        }
    }

    @Test fun fetchAndReusePublishedEngines() {
        assumeTrue(!BuildConfig.BUNDLED_ENGINES && System.getenv("SPEECHNOTES_TEST_ENGINES") == "1")
        for (engine in NativeEngine.entries) {
            var previous = 0
            engine.ensure(folder.root) { assertTrue(it >= previous); previous = it }
            assertTrue(engine.installed(folder.root))
            engine.ensure(folder.root, connectionChanged = { fail("Unexpected second network request") })
            assertTrue(engine.remove(folder.root))
            assertFalse(engine.installed(folder.root))
        }
    }
}
