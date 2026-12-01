package de.opennoodle.gallery.core.image

/** The format by its first bytes: to say what it was that could not be shown, and to tell raw files from others. */
internal fun formatOf(bytes: ByteArray): String? {
  fun at(offset: Int, text: String) = bytes.size >= offset + text.length && text.indices.all { bytes[offset + it] == text[it].code.toByte() }
  return when {
    bytes.size > 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() -> "image/jpeg"
    bytes.size > 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0x0a.toByte() -> "image/jxl"
    at(4, "JXL ") -> "image/jxl"
    at(1, "PNG") -> "image/png"
    at(0, "GIF8") -> "image/gif"
    at(0, "RIFF") && at(8, "WEBP") -> "image/webp"
    at(4, "ftypavif") || at(4, "ftypavis") -> "image/avif"
    at(4, "ftypcrx") -> "image/x-canon-cr3"
    at(4, "ftyp") -> "image/heic"
    at(0, "FUJIFILM") -> "image/x-fuji-raf"
    at(0, "IIU\u0000") -> "image/x-panasonic-rw2"
    at(0, "IIRO") || at(0, "IIRS") || at(0, "MMOR") -> "image/x-olympus-orf"
    // DNG, NEF, CR2, ARW and more are all TIFF, and a plain TIFF the system decodes nowhere.
    at(0, "II*\u0000") || at(0, "MM\u0000*") -> "image/x-tiff"
    at(0, "BM") -> "image/bmp"
    else -> null
  }
}

internal fun isRaw(bytes: ByteArray) = formatOf(bytes)?.startsWith("image/x-") == true

/**
 * The orientation (1 to 8) a raw file of the TIFF kind names for itself, in its first directory; null where it names none or is
 * of another kind. The preview inside lies as the sensor had it, and Android's own reader looks at the preview's directory.
 */
internal fun tiffOrientation(bytes: ByteArray): Int? {
  if (bytes.size < 8) return null
  val little = when {
    bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte() -> true
    bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte() -> false
    else -> return null
  }
  fun short(at: Long): Int? {
    if (at < 0 || at + 2 > bytes.size) return null
    val (a, b) = (bytes[at.toInt()].toInt() and 255) to (bytes[at.toInt() + 1].toInt() and 255)
    return if (little) a or (b shl 8) else (a shl 8) or b
  }

  fun int(at: Long): Long? {
    val (first, second) = (short(at) ?: return null) to (short(at + 2) ?: return null)
    return if (little) first.toLong() or (second.toLong() shl 16) else (first.toLong() shl 16) or second.toLong()
  }

  val start = int(4) ?: return null
  val count = short(start)?.takeIf { it in 1..512 } ?: return null
  for (i in 0 until count) {
    val entry = start + 2 + i * 12
    if (short(entry) == 0x0112) return short(entry + 8)?.takeIf { it in 1..8 }
  }
  return null
}
