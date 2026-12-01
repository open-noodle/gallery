package de.opennoodle.gallery.buildlogic

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NativeAlignmentTest {
  @get:Rule val folder = TemporaryFolder()

  private fun elf(vararg loadAlignments: Long): ByteArray {
    val b = ByteBuffer.allocate(64 + 56 * (loadAlignments.size + 1)).order(ByteOrder.LITTLE_ENDIAN)
    b.put(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1))
    b.putLong(32, 64).putShort(54, 56).putShort(56, (loadAlignments.size + 1).toShort())
    b.putInt(64, 4).putLong(64 + 48, 4) // a PT_NOTE, whose alignment does not matter
    loadAlignments.forEachIndexed { i, align -> b.putInt(64 + 56 * (i + 1), 1).putLong(64 + 56 * (i + 1) + 48, align) }
    return b.array()
  }

  private fun apk(vararg entries: Triple<String, ByteArray, Int?>): File {
    val file = folder.newFile()
    var written = 0L
    ZipOutputStream(file.outputStream()).use { zip ->
      for ((name, bytes, storedAt) in entries) {
        val entry = ZipEntry(name)
        if (storedAt != null) {
          entry.method = ZipEntry.STORED
          entry.size = bytes.size.toLong()
          entry.crc = CRC32().apply { update(bytes) }.value
          // The extra field pads the data to the wanted offset: 2 bytes id, 2 bytes length, then zeros.
          val padding = storedAt - (written + 30 + name.length).toInt()
          entry.extra = ByteBuffer.allocate(padding).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x7777).putShort((padding - 4).toShort()).array()
          written = storedAt + bytes.size.toLong()
        }
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
      }
    }
    return file
  }

  @Test
  fun `16 KB segments at a 16 KB offset pass`() {
    assertEquals(
      emptyList<String>(),
      NativeAlignment.check(apk(Triple("lib/arm64-v8a/a.so", elf(16_384, 65_536), 16_384))),
    )
  }

  @Test
  fun `a 4 KB segment fails, compressed or not`() {
    assertEquals(
      listOf("lib/x86_64/a.so: segments aligned to 4096, need 16384"),
      NativeAlignment.check(apk(Triple("lib/x86_64/a.so", elf(16_384, 4_096), null))),
    )
  }

  @Test
  fun `a stored library at a 4 KB offset fails`() {
    assertEquals(
      listOf("lib/arm64-v8a/a.so: stored at offset 4096, not a multiple of 16384"),
      NativeAlignment.check(apk(Triple("lib/arm64-v8a/a.so", elf(16_384), 4_096))),
    )
  }

  @Test
  fun `32-bit libraries are not checked, and something that is no ELF file is reported`() {
    assertEquals(emptyList<String>(), NativeAlignment.check(apk(Triple("lib/armeabi-v7a/a.so", elf(4_096), null))))
    assertEquals(1, NativeAlignment.check(apk(Triple("lib/arm64-v8a/a.so", ByteArray(100), null))).size)
  }
}
