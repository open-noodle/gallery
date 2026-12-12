package de.opennoodle.gallery.buildlogic

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** Android 15+ devices may use 16 KB pages: 64-bit libraries need 16 KB segments and, stored, a 16 KB zip offset. */
object NativeAlignment {
  const val PAGE = 16_384L
  private val abis64 = setOf("arm64-v8a", "x86_64")

  fun check(apk: File): List<String> = ZipFile(apk).use { zip ->
    val offsets by lazy { dataOffsets(apk) }
    zip.entries().asSequence()
      .filter { it.name.endsWith(".so") && it.name.split('/').getOrNull(1) in abis64 }
      .flatMap { entry ->
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        buildList {
          val align = minLoadAlignment(bytes)
          if (align == null) add("${entry.name}: not a 64-bit ELF file with loadable segments")
          else if (align < PAGE) add("${entry.name}: segments aligned to $align, need $PAGE")
          if (entry.method == ZipEntry.STORED) {
            val offset = offsets.getValue(entry.name)
            if (offset % PAGE != 0L) add("${entry.name}: stored at offset $offset, not a multiple of $PAGE")
          }
        }
      }.toList()
  }

  fun libraries(apk: File): List<String> =
    ZipFile(apk).use { zip -> zip.entries().asSequence().map { it.name }.filter { it.endsWith(".so") }.toList() }

  internal fun minLoadAlignment(elf: ByteArray): Long? {
    if (elf.size < 64 || elf[0] != 0x7f.toByte() || elf[1] != 'E'.code.toByte() || elf[4] != 2.toByte()) return null
    val b = ByteBuffer.wrap(elf).order(ByteOrder.LITTLE_ENDIAN)
    val tableOffset = b.getLong(32).toInt()
    val entrySize = b.getShort(54).toInt()
    return (0 until b.getShort(56).toInt())
      .map { tableOffset + it * entrySize }
      .filter { b.getInt(it) == 1 }
      .minOfOrNull { b.getLong(it + 48) }
  }

  /** java.util.zip hides where an entry's bytes start, so the central directory and local headers are read here. */
  private fun dataOffsets(apk: File): Map<String, Long> = RandomAccessFile(apk, "r").use { f ->
    fun le(offset: Long, size: Int): Long {
      f.seek(offset)
      return (0 until size).fold(0L) { acc, i -> acc or (f.read().toLong() shl (8 * i)) }
    }
    var end = f.length() - 22
    while (le(end, 4) != 0x06054b50L) end--
    var at = le(end + 16, 4)
    buildMap {
      repeat(le(end + 10, 2).toInt()) {
        val nameLength = le(at + 28, 2).toInt()
        val local = le(at + 42, 4)
        f.seek(at + 46)
        val name = ByteArray(nameLength).also { bytes -> f.readFully(bytes) }.decodeToString()
        put(name, local + 30 + le(local + 26, 2) + le(local + 28, 2))
        at += 46 + nameLength + le(at + 30, 2) + le(at + 32, 2)
      }
    }
  }
}
