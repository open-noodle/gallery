package de.opennoodle.gallery.core.image

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.SplittableRandom
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class DiskCacheTest {
  @get:Rule val temp = TemporaryFolder()

  private var time = 1_700_000_000_000L
  private val folder get() = File(temp.root, "cache")
  private fun cache(limit: Long = 1_000) = DiskCache(folder, limit) { time }
  private fun bytes(size: Int, value: Int = 1) = ByteArray(size) { value.toByte() }
  private fun files() = folder.walk().filter { it.isFile }.toList()

  @Test
  fun `what was put is there, also for the next process`() {
    cache().put("a", bytes(10, 7))
    assertArrayEquals(bytes(10, 7), cache().get("a"))
    assertNull(cache().get("b"))
    assertTrue("a" in cache() && "b" !in cache())
    assertEquals(10L, cache().size)
  }

  @Test
  fun `the least recently used go first, and no more than have to`() {
    val cache = cache(100)
    for (name in listOf("a", "b", "c")) {
      cache.put(name, bytes(30))
      time += 1_000
    }
    cache.get("a")
    cache.put("d", bytes(30))
    assertEquals(listOf(true, false, true, true), listOf("a", "b", "c", "d").map { it in cache })
    assertEquals(90L, cache.size)
    assertEquals(3, files().size)
  }

  @Test
  fun `the order survives the process, as far as an hour matters`() {
    val first = cache(100)
    for (name in listOf("a", "b", "c")) {
      first.put(name, bytes(30))
      time += 7_200_000
    }
    first.get("a")
    val second = cache(100)
    second.put("d", bytes(30))
    assertEquals(listOf(true, false, true, true), listOf("a", "b", "c", "d").map { it in second })
  }

  @Test
  fun `a smaller limit holds from the next write, a new process holds it at once`() {
    val cache = cache(100)
    repeat(3) { cache.put("$it", bytes(30)) }
    cache.limit = 40
    assertEquals(90L, cache.size)
    cache.put("new", bytes(30))
    assertEquals(30L, cache.size)
    cache.limit = 100
    cache.put("more", bytes(30))
    assertEquals(30L, cache(40).size)
    cache.put("larger than everything", bytes(101))
    assertFalse("larger than everything" in cache)
  }

  @Test
  fun `reading does not list the folder, so a start does not wait for that`() {
    cache().put("a", bytes(10))
    var lists = 0
    val again = DiskCache(folder, 1_000, { lists++; it.listFiles() }) { time }
    assertArrayEquals(bytes(10), again.get("a"))
    assertTrue("a" in again)
    assertNull(again.get("b"))
    assertFalse("b" in again)
    assertEquals(0, lists)
    assertEquals(10L, again.size)
    assertTrue(lists > 0)
  }

  @Test
  fun `what was read before the folder was counts as used`() {
    val first = cache(100)
    for (name in listOf("a", "b", "c")) {
      first.put(name, bytes(30))
      time += 7_200_000
    }
    val second = cache(100)
    second.get("a")
    second.prepare()
    second.put("d", bytes(30))
    assertEquals(listOf(true, false, true, true), listOf("a", "b", "c", "d").map { it in second })
  }

  @Test
  fun `the system may take files, or all of it, at any time`() {
    val cache = cache()
    cache.put("a", bytes(10))
    cache.put("b", bytes(10))
    files().first().delete()
    assertEquals(1, listOf("a", "b").count { cache.get(it) != null })
    assertEquals(10L, cache.size)
    folder.deleteRecursively()
    assertNull(cache.get("a"))
    assertNull(cache.get("b"))
    cache.put("c", bytes(10))
    assertArrayEquals(bytes(10), cache.get("c"))
  }

  @Test
  fun `half a file is no file`() {
    val cache = cache()
    cache.put("a", bytes(10))
    files().single().writeBytes(bytes(4))
    assertNull(cache.get("a"))
    assertEquals(0L, cache.size)
    // What a crash left beside.
    File(folder, "0123.part").writeBytes(bytes(5))
    assertEquals(0L, cache().size)
    assertEquals(emptyList<File>(), files())
  }

  @Test
  fun `a folder that cannot be written to is an empty cache`() {
    folder.writeText("not a folder")
    val cache = cache()
    cache.put("a", bytes(10))
    assertNull(cache.get("a"))
    assertEquals(0L, cache.size)
  }

  @Test
  fun `put again, removed, cleared`() {
    val cache = cache()
    cache.put("a", bytes(10))
    cache.put("a", bytes(20, 2))
    assertEquals(20L, cache.size)
    assertArrayEquals(bytes(20, 2), cache.get("a"))
    cache.remove("a")
    cache.remove("a")
    assertEquals(0L, cache.size)
    cache.put("b", bytes(10))
    cache.clear()
    assertNull(cache.get("b"))
    assertEquals(emptyList<File>(), files())
  }

  @Test
  fun `many threads agree on what is there`() {
    val cache = cache(5_000)
    val wrong = AtomicInteger()
    List(8) { worker ->
      thread {
        val random = SplittableRandom(worker.toLong())
        repeat(400) {
          val i = random.nextInt(40)
          if (random.nextBoolean()) cache.put("$i", bytes(100 + i, i)) else cache.get("$i")?.let { if (!it.contentEquals(bytes(100 + i, i))) wrong.incrementAndGet() }
        }
      }
    }.forEach { it.join() }
    assertEquals(0, wrong.get())
    assertEquals(files().sumOf { it.length() }, cache.size)
    assertTrue("${cache.size}", cache.size <= 5_000)
  }
}

class MemoryCacheTest {
  private class Value(val bytes: Long) {
    var disposed = 0
  }

  private fun cache(budget: Long = 100) = MemoryCache<String, Value>(budget, { it.bytes }, { it.disposed++ })

  @Test
  fun `the least recently used go first, and are disposed of`() {
    val cache = cache()
    val values = listOf("a", "b", "c").associateWith { Value(40) }
    cache.put("a", values["a"]!!)
    cache.put("b", values["b"]!!)
    cache["a"]
    cache.put("c", values["c"]!!)
    assertEquals(listOf(0, 1, 0), values.values.map { it.disposed })
    assertEquals(80L, cache.used)
  }

  @Test
  fun `what is in use goes when the use ends, once`() {
    val cache = cache()
    val value = Value(40)
    cache.put("a", value)
    cache.use("a") {
      cache.use("a") { cache.clear() }
      assertEquals(0, value.disposed)
      assertNull(cache.use("a") { true })
    }
    assertEquals(1, value.disposed)
    cache.put("b", Value(40).also { b -> cache.put("b", b).also { cache.remove("b") }.also { assertEquals(1, b.disposed) } })
  }

  @Test
  fun `a second value for a key, or one that is too large, is not taken`() {
    val cache = cache()
    assertTrue(cache.put("a", Value(10)))
    assertFalse(cache.put("a", Value(10)))
    assertFalse(cache.put("b", Value(101)))
    assertEquals(10L, cache.used)
  }

  @Test
  fun `trimmed for now, or for good`() {
    val cache = cache()
    repeat(5) { cache.put("$it", Value(20)) }
    cache.trim(50)
    assertEquals(2, cache.size)
    cache.put("more", Value(20))
    assertEquals(3, cache.size)
    cache.budget = 20
    assertEquals(1, cache.size)
  }
}

class LongMapTest {
  @Test
  fun `agrees with a plain map`() {
    val random = SplittableRandom(3)
    val map = LongMap<String>()
    val plain = HashMap<Long, String>()
    repeat(20_000) {
      val key = random.nextInt(500) * 64L * (if (random.nextBoolean()) 1 else -1)
      when (random.nextInt(3)) {
        0 -> assertEquals(plain.remove(key), map.remove(key))
        else -> {
          map[key] = "$it"
          plain[key] = "$it"
        }
      }
      assertEquals(plain[key], map[key])
    }
    assertEquals(plain.size, map.size)
    val all = HashMap<Long, String>()
    map.forEach { key, value -> all[key] = value }
    assertEquals(plain, all)
    map.clear()
    assertNull(map[64])
  }
}

class RetriesTest {
  private var time = 0L
  private val retries = Retries<String>({ time })

  @Test
  fun `what may work later waits longer each time`() {
    assertEquals(0L, retries.wait("a"))
    val waits = List(7) {
      retries.failed("a", ImageError.Unavailable(null))
      retries.wait("a").also { time += it }
    }
    assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L), waits)
    assertEquals(0L, retries.wait("a"))
    retries.succeeded("a")
    retries.failed("a", ImageError.Unavailable(null))
    assertEquals(2_000L, retries.wait("a"))
  }

  @Test
  fun `a server that is back is asked at once, for what it may have`() {
    retries.failed("later", ImageError.Unavailable(null))
    retries.failed("gone", ImageError.Missing())
    retries.failed("odd", ImageError.Undecodable("image/jxl"))
    retries.recovered()
    assertEquals(listOf(0L, Retries.NEVER, Retries.NEVER), listOf("later", "gone", "odd").map(retries::wait))
    retries.clear()
    assertEquals(0L, retries.wait("gone"))
  }
}

class ThumbHashTest {
  /** Pixels of the reference decoder (npm thumbhash 0.1.1), which cuts where this one rounds. */
  @Test
  fun `agrees with the reference`() {
    val expected = mapOf(
      "1QcSHQRnh493V4dIh4eXh1h4kJUI" to listOf(listOf(23, 32), listOf(64, 77, 113), listOf(84, 109, 139), listOf(0, 12, 42), listOf(140, 109, 88)),
      "3OcRJYB4d3h/iIeHeEh3eIhw+j3A" to listOf(listOf(32, 23), listOf(124, 136, 159), listOf(124, 136, 159), listOf(90, 103, 39), listOf(112, 124, 139)),
      "YJqGPQw7sFlslqhFafSE+Q6oJ1h2iHB2Rw==" to listOf(listOf(32, 32), listOf(228, 75, 51), listOf(192, 167, 23), listOf(255, 33, 9), listOf(107, 102, 109)),
    )
    for ((hash, pixels) in expected) {
      val decoded = decodeThumbHash(Base64Text.decode(hash)!!, 32)!!
      val (w, h) = decoded.width to decoded.height
      assertEquals(pixels[0], listOf(w, h))
      for ((i, at) in listOf(0 to 0, w - 1 to 0, 0 to h - 1, w / 2 to h / 2).withIndex()) {
        val argb = decoded.argb[at.second * w + at.first]
        val got = listOf(argb shr 16 and 255, argb shr 8 and 255, argb and 255)
        assertTrue("$hash $at $got", got.zip(pixels[i + 1]).all { (a, b) -> a - b in 0..1 })
        assertEquals(255, argb ushr 24)
      }
    }
  }

  @Test
  fun `nonsense is no picture`() {
    val real = Base64Text.decode("1QcSHQRnh493V4dIh4eXh1h4kJUI")!!
    assertNull(decodeThumbHash(ByteArray(0)))
    for (length in 0 until real.size - 4) assertNull("$length", decodeThumbHash(real.copyOf(length)))
    val random = SplittableRandom(1)
    repeat(2_000) { decodeThumbHash(ByteArray(random.nextInt(30)).also(random::nextBytes)) }
    assertNull(Base64Text.decode("not base64!"))
  }
}

class ImageFormatTest {
  private fun bytes(text: String) = text.map { it.code.toByte() }.toByteArray()

  private fun tiff(orientation: Int, little: Boolean = true, tag: Int = 0x0112): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    fun short(value: Int) = if (little) out.write(byteArrayOf(value.toByte(), (value shr 8).toByte())) else out.write(byteArrayOf((value shr 8).toByte(), value.toByte()))
    out.write(bytes(if (little) "II" else "MM"))
    short(42)
    for (part in if (little) listOf(8, 0) else listOf(0, 8)) short(part)
    short(2)
    for ((name, value) in listOf(0x0100 to 100, tag to orientation)) {
      short(name)
      short(3)
      for (part in if (little) listOf(1, 0) else listOf(0, 1)) short(part)
      short(value)
      short(0)
    }
    out.write(ByteArray(4))
    return out.toByteArray()
  }

  @Test
  fun `formats by their first bytes`() {
    val known = mapOf(
      "\u0000\u0000\u0000\u0020ftypavif" to "image/avif", "\u0000\u0000\u0000\u0020ftypheic" to "image/heic", "\u0000\u0000\u0000\u0018ftypmif1" to "image/heic",
      "\u0000\u0000\u0000\u0018ftypcrx " to "image/x-canon-cr3", "RIFF1234WEBPVP8 " to "image/webp", "GIF89a" to "image/gif",
      "\u0000\u0000\u0000\u000cJXL " to "image/jxl", "FUJIFILMCCD-RAW" to "image/x-fuji-raf", "IIU\u0000" to "image/x-panasonic-rw2", "IIRO" to "image/x-olympus-orf",
      "MM\u0000*" to "image/x-tiff", "BM66" to "image/bmp", "text" to null, "" to null,
    )
    for ((text, format) in known) assertEquals(text, format, formatOf(bytes(text)))
    assertEquals("image/jpeg", formatOf(byteArrayOf(-1, -40, -1)))
    assertEquals("image/jxl", formatOf(byteArrayOf(-1, 10, 0)))
    assertTrue(isRaw(tiff(1)) && !isRaw(bytes("GIF89a")) && !isRaw(ByteArray(0)))
  }

  @Test
  fun `a raw file says how it lies, in either byte order`() {
    for (orientation in 1..8) for (little in listOf(true, false)) assertEquals(orientation, tiffOrientation(tiff(orientation, little)))
    assertNull("none of the eight", tiffOrientation(tiff(9)))
    assertNull("not said", tiffOrientation(tiff(6, tag = 0x0111)))
    assertNull(tiffOrientation(bytes("not a tiff at all")))
  }

  @Test
  fun `a damaged one says nothing`() {
    val whole = tiff(6)
    for (length in 0 until whole.size - 8) tiffOrientation(whole.copyOf(length))
    val random = SplittableRandom(2)
    repeat(5_000) {
      tiffOrientation(ByteArray(random.nextInt(200)).also(random::nextBytes).also { if (it.size > 1) bytes("II").copyInto(it) })
    }
    // A directory far outside the file.
    assertNull(tiffOrientation(bytes("II*\u0000") + byteArrayOf(-1, -1, -1, -1)))
  }

  /** A file of [size] bytes of which only [parts] are not zero, and which is nowhere whole. It counts what is read of it. */
  private class Sparse(private val size: Long, private val parts: Map<Long, ByteArray>, private val skips: Boolean = true) : java.io.InputStream() {
    private var at = 0L
    var read = 0L

    override fun read(): Int {
      if (at >= size) return -1
      val part = parts.entries.firstOrNull { (start, bytes) -> at >= start && at < start + bytes.size }
      read++
      return (part?.let { it.value[(at - it.key).toInt()].toInt() and 255 } ?: 0).also { at++ }
    }

    override fun skip(n: Long) = if (skips) minOf(n, size - at).also { at += it } else 0
  }

  private fun directoryAt(offset: Long, size: Long, skips: Boolean = true): Sparse {
    val whole = tiff(6)
    val head = whole.copyOf(8)
    for (i in 0 until 4) head[4 + i] = (offset shr (8 * i)).toByte()
    return Sparse(size, mapOf(0L to head, offset to whole.copyOfRange(8, whole.size)), skips)
  }

  @Test
  fun `a directory behind the pixels costs no more than one before them`() {
    for (size in listOf(100_000L, 100_000_000L, 3_000_000_000L)) {
      val file = directoryAt(size - 64, size)
      assertEquals(6, rawOrientation(file))
      assertTrue("read ${file.read} of $size", file.read < 1_000)
    }
    assertEquals("a stream that does not skip", 6, rawOrientation(directoryAt(200_000, 200_064, skips = false)))
    assertNull("cut off before it", rawOrientation(directoryAt(200_000, 150_000)))
    assertNull("one inside the head", rawOrientation(directoryAt(4, 100)))
  }

  private fun fuji(vararg segments: Pair<Int, ByteArray>): Sparse {
    val jpeg = java.io.ByteArrayOutputStream()
    jpeg.write(byteArrayOf(-1, 0xd8.toByte()))
    for ((marker, body) in segments) {
      val length = body.size + 2
      jpeg.write(byteArrayOf(-1, marker.toByte(), (length shr 8).toByte(), length.toByte()))
      jpeg.write(body)
    }
    // The preview is at 148.
    return Sparse(50_000_000, mapOf(0L to bytes("FUJIFILMCCD-RAW "), 84L to byteArrayOf(0, 0, 0, 148.toByte()), 148L to jpeg.toByteArray()))
  }

  @Test
  fun `one of Fuji's lies as its preview says`() {
    val exif = bytes("Exif\u0000\u0000")
    for (little in listOf(true, false)) assertEquals(8, rawOrientation(fuji(0xe1 to exif + tiff(8, little))))
    assertEquals("behind others", 3, rawOrientation(fuji(0xe0 to ByteArray(14), 0xe1 to bytes("http://ns.adobe.com/xap/1.0/"), 0xe1 to exif + tiff(3))))
    assertNull("not after the pixels start", rawOrientation(fuji(0xda to ByteArray(10), 0xe1 to exif + tiff(3))))
    assertNull("no Exif", rawOrientation(fuji(0xe0 to ByteArray(14))))
    val endless = fuji(*Array(10_000) { 0xe1 to ByteArray(0) }, 0xe1 to exif + tiff(3))
    assertNull("too many", rawOrientation(endless))
    assertTrue("read ${endless.read}", endless.read < 1_000)
    assertNull("no preview", rawOrientation(Sparse(1_000, mapOf(0L to bytes("FUJIFILM")))))
    assertNull("cut off", rawOrientation(java.io.ByteArrayInputStream(bytes("FUJIFILM"))))
  }
}
