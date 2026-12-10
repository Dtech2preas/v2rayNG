package com.v2ray.ang

import com.v2ray.ang.util.ZipUtil
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZipUtilTest {
    @Test
    fun unzipRejectsEntriesOutsideDestination() {
        val root = Files.createTempDirectory("zip-util-test").toFile()
        try {
            val archive = File(root, "unsafe.zip")
            ZipOutputStream(FileOutputStream(archive)).use { zip ->
                zip.putNextEntry(ZipEntry("../escaped.txt"))
                zip.write("unsafe".toByteArray())
                zip.closeEntry()
            }

            val destination = File(root, "restore")

            assertFalse(ZipUtil.unzipToFolder(archive, destination.absolutePath))
            assertFalse(File(root, "escaped.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun unzipExtractsEntriesInsideDestination() {
        val root = Files.createTempDirectory("zip-util-test").toFile()
        try {
            val archive = File(root, "safe.zip")
            ZipOutputStream(FileOutputStream(archive)).use { zip ->
                zip.putNextEntry(ZipEntry("profile.dat"))
                zip.write("profile".toByteArray())
                zip.closeEntry()
            }

            val destination = File(root, "restore")

            assertTrue(ZipUtil.unzipToFolder(archive, destination.absolutePath))
            assertTrue(File(destination, "profile.dat").readText() == "profile")
        } finally {
            root.deleteRecursively()
        }
    }
}
