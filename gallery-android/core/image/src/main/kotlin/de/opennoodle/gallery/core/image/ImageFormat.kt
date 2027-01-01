package de.opennoodle.gallery.core.image

import java.io.ByteArrayInputStream
import java.io.InputStream

/** The format by its first bytes: to say what it was that could not be shown, and to tell raw files from others. */
fun formatOf(bytes: ByteArray): String? {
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

fun formatOf(input: InputStream): String? {
  val head = ByteArray(12)
  var read = 0
  while (read < head.size) {
    val more = input.read(head, read, head.size - read)
    if (more < 0) break
    read += more
  }
  return formatOf(if (read == head.size) head else head.copyOf(read))
}

internal fun isRaw(bytes: ByteArray) = formatOf(bytes)?.startsWith("image/x-") == true

/**
 * The orientation a raw file names for itself: one of the TIFF kind in its first directory, one of Fuji's in the preview it holds.
 * Null where it names none or is of another kind. The preview inside lies as the sensor had it, and Android's own reader looks at
 * the preview's directory.
 *
 * It only ever goes forward and keeps what it asks for: some write the directory behind the pixels, and a reader that wants to come
 * back (ExifInterface with a stream) keeps all of the file up to there, which ended the app.
 */
internal fun rawOrientation(input: InputStream): Int? {
  val file = Forward(input)
  val head = file.read(0, 8)
  return if (formatOf(head) == "image/x-fuji-raf") fujiOrientation(file) else tiffOrientation(file, head)
}

internal fun tiffOrientation(bytes: ByteArray): Int? = Forward(ByteArrayInputStream(bytes)).let { tiffOrientation(it, it.read(0, 8)) }

private const val MOST_ENTRIES = 512

/** The Exif is among the first; a damaged file may have millions, and each is a read of its own. */
private const val MOST_SEGMENTS = 64

private fun tiffOrientation(file: Forward, head: ByteArray): Int? {
  if (head.size < 8) return null
  val little = when {
    head[0] == 'I'.code.toByte() && head[1] == 'I'.code.toByte() -> true
    head[0] == 'M'.code.toByte() && head[1] == 'M'.code.toByte() -> false
    else -> return null
  }
  val start = head.long(4, little) ?: return null
  if (start < head.size) return null
  val count = file.read(start, 2).short(0, little)?.takeIf { it in 1..MOST_ENTRIES } ?: return null
  val entries = file.read(start + 2, count * 12)
  for (entry in 0 until count * 12 step 12) {
    if (entries.short(entry, little) == 0x0112) return entries.short(entry + 8, little)?.takeIf { it in 1..8 }
  }
  return null
}

/** The preview is a whole JPEG, and its Exif is a TIFF of its own. */
private fun fujiOrientation(file: Forward): Int? {
  var at = file.read(84, 4).long(0, little = false) ?: return null
  if (at < 88 || file.read(at, 2).short(0, little = false) != 0xffd8) return null
  at += 2
  repeat(MOST_SEGMENTS) {
    val segment = file.read(at, 4)
    val marker = segment.short(0, little = false) ?: return null
    val length = segment.short(2, little = false)?.takeIf { it >= 2 } ?: return null
    // The pixels start, or it is none.
    if (marker == 0xffda || marker shr 8 != 0xff) return null
    if (marker == 0xffe1) {
      val body = file.read(at + 4, length - 2)
      if (body.size > EXIF.length && EXIF.indices.all { body[it] == EXIF[it].code.toByte() }) return tiffOrientation(body.copyOfRange(EXIF.length, body.size))
    }
    at += 2 + length
  }
  return null
}

private const val EXIF = "Exif\u0000\u0000"

private fun ByteArray.short(at: Int, little: Boolean): Int? {
  if (at + 2 > size) return null
  val (a, b) = (this[at].toInt() and 255) to (this[at + 1].toInt() and 255)
  return if (little) a or (b shl 8) else (a shl 8) or b
}

private fun ByteArray.long(at: Int, little: Boolean): Long? {
  val (first, second) = (short(at, little) ?: return null) to (short(at + 2, little) ?: return null)
  return if (little) first.toLong() or (second.toLong() shl 16) else (first.toLong() shl 16) or second.toLong()
}

/** Reads parts of a stream in the order they lie in it. */
private class Forward(private val input: InputStream) {
  private var position = 0L

  /** Fewer than [length] bytes where it ends before. */
  fun read(from: Long, length: Int): ByteArray {
    check(from >= position) { "$from is behind $position" }
    while (position < from) {
      val skipped = input.skip(from - position)
      // Nothing skipped says nothing about the end; reading does.
      if (skipped <= 0 && input.read() < 0) return ByteArray(0)
      position += maxOf(1, skipped)
    }
    val bytes = ByteArray(length)
    var read = 0
    while (read < length) {
      val more = input.read(bytes, read, length - read)
      if (more < 0) break
      read += more
    }
    position += read
    return if (read == length) bytes else bytes.copyOf(read)
  }
}
