package de.opennoodle.gallery.core.model.create

import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Writes an animated GIF, which Android cannot. The same arithmetic as the web's `create/gif.ts` and the iPhone app's `Gif.swift`
 * (`fixtures/creations`), so a saved flipbook is the same file wherever it is made.
 */
object Gif {
  /** [pixels] are packed as Android's bitmaps give them (alpha, red, green, blue). The alpha is not looked at. */
  class Image(val width: Int, val height: Int, val pixels: IntArray)

  /** Colours a GIF can have. */
  private const val MOST_COLORS = 256

  /** Colours are counted and looked up with five bits of each channel. */
  private const val BINS = 1 shl 15

  /** Added before a colour is looked up, so an even sky becomes a fine pattern instead of stripes. The same in every frame: what does not move does not flicker. */
  private val PATTERN = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5).map { it - 7 }.toIntArray()

  private fun binOf(red: Int, green: Int, blue: Int) = (red shr 3 shl 10) or (green shr 3 shl 5) or (blue shr 3)

  private class Bin(val index: Int, val count: Long, val color: IntArray)

  private class Box(val bins: List<Bin>) {
    val total = bins.sumOf { it.count }
    val channel: Int

    /** How far it is from being one colour. */
    val weight: Long

    init {
      var widest = 0
      var range = 0
      for (candidate in intArrayOf(1, 0, 2)) {
        var low = 255
        var high = 0
        for (bin in bins) {
          low = min(low, bin.color[candidate])
          high = max(high, bin.color[candidate])
        }
        if (high - low > range) {
          widest = candidate
          range = high - low
        }
      }
      channel = widest
      weight = total * range * range
    }
  }

  private fun mean(sum: Long, count: Long) = ((2 * sum + count) / (2 * count)).toInt()

  /** At most [MOST_COLORS] for all frames together, by splitting the group of colours that is furthest from being one. */
  private fun paletteOf(frames: List<Image>): IntArray {
    val counts = LongArray(BINS)
    val sums = Array(3) { LongArray(BINS) }
    for (frame in frames) {
      for (pixel in frame.pixels) {
        val red = pixel shr 16 and 0xFF
        val green = pixel shr 8 and 0xFF
        val blue = pixel and 0xFF
        val bin = binOf(red, green, blue)
        counts[bin]++
        sums[0][bin] += red.toLong()
        sums[1][bin] += green.toLong()
        sums[2][bin] += blue.toLong()
      }
    }
    val all = counts.indices.filter { counts[it] > 0 }.map { bin -> Bin(bin, counts[bin], IntArray(3) { mean(sums[it][bin], counts[bin]) }) }
    val boxes = mutableListOf(Box(all))
    while (boxes.size < MOST_COLORS) {
      // The first of those that are as wide.
      val at = boxes.indices.maxBy { boxes[it].weight }
      val box = boxes[at]
      if (box.weight == 0L) break
      val sorted = box.bins.sortedWith(compareBy({ it.color[box.channel] }, { it.index }))
      var split = 0
      var before = 0L
      do {
        before += sorted[split++].count
      } while (split < sorted.size - 1 && 2 * (before + sorted[split].count) <= box.total)
      boxes[at] = Box(sorted.subList(0, split))
      boxes += Box(sorted.subList(split, sorted.size))
    }
    return boxes.flatMap { box -> (0..2).map { channel -> mean(box.bins.sumOf { it.count * it.color[channel] }, box.total) } }.toIntArray()
  }

  private fun nearest(bin: Int, palette: IntArray): Int {
    val red = (bin shr 10 shl 3) + 4
    val green = (bin shr 5 and 31 shl 3) + 4
    val blue = (bin and 31 shl 3) + 4
    var best = 0
    var least = Int.MAX_VALUE
    for (color in 0 until palette.size / 3) {
      val r = red - palette[color * 3]
      val g = green - palette[color * 3 + 1]
      val b = blue - palette[color * 3 + 2]
      val distance = 3 * r * r + 6 * g * g + b * b
      if (distance < least) {
        best = color
        least = distance
      }
    }
    return best
  }

  /** For every pixel the place of its colour in [palette]. [known] are those looked up before, -1 where none was. */
  private fun indexed(image: Image, palette: IntArray, known: IntArray): ByteArray = ByteArray(image.width * image.height) { index ->
    val step = PATTERN[index / image.width % 4 * 4 + index % image.width % 4]
    val pixel = image.pixels[index]
    fun shifted(shift: Int) = ((pixel shr shift and 0xFF) + step).coerceIn(0, 255)
    val bin = binOf(shifted(16), shifted(8), shifted(0))
    if (known[bin] < 0) known[bin] = nearest(bin, palette)
    known[bin].toByte()
  }

  /** The compression of GIF: codes of 9 to 12 bits for runs of colours seen before, in blocks of up to 255 bytes. */
  private class Compression {
    private val out = ByteArrayOutputStream()
    private val block = ByteArray(255)
    private var size = 0
    private var bits = 0
    private var held = 0
    private var width = 9
    private var free = END + 1

    private fun push(byte: Int) {
      block[size++] = byte.toByte()
      if (size == block.size) flush()
    }

    private fun flush() {
      out.write(size)
      out.write(block, 0, size)
      size = 0
    }

    private fun put(code: Int) {
      bits = bits or (code shl held)
      held += width
      while (held >= 8) {
        push(bits and 0xFF)
        bits = bits ushr 8
        held -= 8
      }
    }

    fun of(indices: ByteArray): ByteArray {
      // The code of a run with one more colour, or 0.
      val longer = ShortArray(4096 * 256)
      put(CLEAR)
      var run = indices[0].toInt() and 0xFF
      for (at in 1 until indices.size) {
        val color = indices[at].toInt() and 0xFF
        val key = run * 256 + color
        val known = longer[key].toInt()
        if (known > 0) {
          run = known
          continue
        }
        put(run)
        if (free == 4096) {
          put(CLEAR)
          longer.fill(0)
          width = 9
          free = END + 1
        } else {
          longer[key] = free.toShort()
          if (free == 1 shl width) width++
          free++
        }
        run = color
      }
      put(run)
      if (free == 1 shl width && width < 12) width++
      put(END)
      if (held > 0) push(bits and 0xFF)
      if (size > 0) flush()
      // An empty block is the end.
      out.write(0)
      return out.toByteArray()
    }

    private companion object {
      const val CLEAR = 256
      const val END = 257
    }
  }

  /** The file: [order] says which of [frames] is shown when, each for [delay] hundredths of a second, over and over. */
  fun file(frames: List<Image>, order: List<Int>, delay: Int): ByteArray {
    val palette = paletteOf(frames)
    val known = IntArray(BINS) { -1 }
    // A frame that is shown twice is compressed once.
    val images = frames.map { Compression().of(indexed(it, palette, known)) }
    val out = ByteArrayOutputStream()
    fun bytes(vararg values: Int) = values.forEach(out::write)
    fun short(value: Int) = bytes(value and 0xFF, value shr 8)
    fun text(value: String) = out.write(value.toByteArray(Charsets.US_ASCII))
    fun size() {
      short(frames[0].width)
      short(frames[0].height)
    }
    text("GIF89a")
    size()
    bytes(0xF7, 0, 0)
    bytes(*palette.copyOf(MOST_COLORS * 3))
    bytes(0x21, 0xFF, 11)
    text("NETSCAPE2.0")
    bytes(3, 1, 0, 0, 0)
    for (frame in order) {
      bytes(0x21, 0xF9, 4, 4)
      short(delay)
      bytes(0, 0, 0x2C, 0, 0, 0, 0)
      size()
      bytes(0, 8)
      out.write(images[frame])
    }
    bytes(0x3B)
    return out.toByteArray()
  }
}
