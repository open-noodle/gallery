package de.opennoodle.gallery.core.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Gainmap
import android.graphics.Paint
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

internal val assets = InstrumentationRegistry.getInstrumentation().context.assets

internal fun fixture(name: String): ByteArray = assets.open(name).use { it.readBytes() }

/** Red, green above blue, white: the corners of every fixture, seen upright. */
internal fun assertQuad(bitmap: Bitmap, what: String) {
  val corners = listOf(2 to 2, bitmap.width - 3 to 2, 2 to bitmap.height - 3, bitmap.width - 3 to bitmap.height - 3)
  val expected = listOf(0xff0000, 0x00ff00, 0x0000ff, 0xffffff)
  for ((i, corner) in corners.withIndex()) {
    val pixel = bitmap.getPixel(corner.first, corner.second)
    val off = listOf(16, 8, 0).maxOf { Math.abs((pixel shr it and 255) - (expected[i] shr it and 255)) }
    assertTrue("$what, corner $i is ${Integer.toHexString(pixel)}", off < 40)
  }
}

/** What this phone's system decodes, and what it does not: the list in AndroidDecode. */
@RunWith(AndroidJUnit4::class)
class FormatsTest {
  /** [width] is the picture's own; all are three by two. */
  private fun check(name: String, width: Int = 120) {
    val whole = AndroidDecode.decode(fixture(name), 40, isSquare = false)
    assertEquals(name, 60 to 40, whole.width to whole.height)
    assertQuad(whole, name)
    val square = AndroidDecode.decode(fixture(name), 40, isSquare = true)
    assertEquals(name, 40 to 40, square.width to square.height)
    assertQuad(square, "$name, the middle of it")
    assertEquals("never larger than it is", width, AndroidDecode.decode(fixture(name), 4_000, isSquare = false).width)
  }

  private fun undecodable(name: String, format: String?) =
    assertEquals(format, assertThrows(ImageError.Undecodable::class.java) { AndroidDecode.decode(fixture(name), 40, false) }.format)

  @Test fun jpeg() = check("quad.jpg")
  @Test fun jpegTurnedByItsExif() = check("turned.jpg")
  @Test fun png() = check("quad.png")
  @Test fun webp() = check("quad.webp")
  @Test fun heic() = check("quad.heic")
  @Test fun theFirstFrameOfAGif() = check("animated.gif")
  @Test fun theFirstFrameOfAnAnimatedWebp() = check("animated.webp")

  /** An Ultra HDR JPEG as Android writes it, brighter in its right half. */
  private fun ultraHdr(): ByteArray {
    val picture = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
    val gains = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
    Canvas(gains).drawRect(150f, 0f, 300f, 200f, Paint().apply { color = Color.WHITE })
    picture.gainmap = Gainmap(gains).apply { setRatioMax(4f, 4f, 4f) }
    return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
  }

  @Test
  fun whatMakesAPhotoHdrIsKeptAtEverySize() {
    assumeTrue("gain maps are read from Android 14 on", Build.VERSION.SDK_INT >= 34)
    val bytes = ultraHdr()
    for ((side, isSquare) in listOf(4_000 to false, 400 to false, 400 to true)) {
      val gains = AndroidDecode.decode(bytes, side, isSquare).gainmap?.gainmapContents
      assertTrue("$side, square $isSquare: no gain map", gains != null)
      val soft = gains!!.copy(Bitmap.Config.ARGB_8888, false)
      val (dark, bright) = listOf(soft.width / 8, soft.width * 7 / 8).map { soft.getPixel(it, soft.height / 2) shr 8 and 255 }
      assertTrue("$side, square $isSquare: $dark on the left, $bright on the right", bright - dark > 150)
    }
    assertTrue("an SDR photo has none", !AndroidDecode.decode(fixture("quad.jpg"), 40, false).hasGainmap())
  }

  @Test
  fun avifFromAndroid12() = if (Build.VERSION.SDK_INT >= 31) check("quad.avif") else undecodable("quad.avif", "image/avif")

  @Test
  fun jpegXlOnNoVersion() = undecodable("quad.jxl", "image/jxl")

  @Test
  fun aRawFilesPreviewIsTurnedByTheRawFile() = check("turned.dng", width = 960)

  @Test
  fun noPictureAtAll() {
    assertNull(assertThrows(ImageError.Undecodable::class.java) { AndroidDecode.decode(ByteArray(100) { 3 }, 40, false) }.format)
    val half = fixture("quad.png").let { it.copyOf(it.size / 2) }
    assertThrows(ImageError.Undecodable::class.java) { AndroidDecode.decode(half, 40, false) }
  }

  /** A PNG of one color, small as a file whatever its size is. */
  private fun bomb(width: Int, height: Int, interlaced: Boolean, depth: Int = 1): ByteArray {
    fun chunk(type: String, data: ByteArray): ByteArray {
      val body = type.toByteArray() + data
      return ByteBuffer.allocate(8 + body.size).putInt(data.size).put(body).putInt(CRC32().apply { update(body) }.value.toInt()).array()
    }
    val header = ByteBuffer.allocate(13).putInt(width).putInt(height).put(depth.toByte()).put(0).put(0).put(0).put(if (interlaced) 1 else 0).array()
    val packed = ByteArrayOutputStream()
    DeflaterOutputStream(packed, Deflater(9)).use { out ->
      val row = ByteArray(64 * 1024)
      // The passes of an interlaced one have a little more than the rows of another.
      var left = (width.toLong() * depth / 8 + 2) * height + if (interlaced) height * 8L + width else 0
      while (left > 0) {
        out.write(row, 0, minOf(left, row.size.toLong()).toInt())
        left -= row.size
      }
    }
    return byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 13, 10, 26, 10) + chunk("IHDR", header) + chunk("IDAT", packed.toByteArray()) + chunk("IEND", ByteArray(0))
  }

  @Test
  fun aSmallFileOfAnImmensePictureEndsNothing() {
    for ((width, height) in listOf(60_000 to 60_000, 1_000_000 to 1_000, 100 to 1_000_000)) for (interlaced in listOf(false, true)) {
      val file = bomb(width, height, interlaced)
      for (square in listOf(true, false)) {
        val started = System.nanoTime()
        val error = runCatching { AndroidDecode.decode(file, 300, square) }.exceptionOrNull()
        val took = (System.nanoTime() - started) / 1_000_000
        android.util.Log.i("GalleryBomb", "$width x $height $interlaced $square, ${file.size} bytes: $error after $took ms")
        // It fits, sampled, but 3.6 billion pixels of an interlaced one kept a thread busy for 21 s.
        assertEquals("$width x $height $interlaced $square: $error", width == 60_000 || width == 1_000_000, error is ImageError.Undecodable)
      }
    }
  }

  @Test
  fun aLargePhotoIsOne() {
    // 200 megapixels, as a phone of today takes them.
    val whole = AndroidDecode.decode(bomb(16_320, 12_240, interlaced = false), 300, isSquare = true)
    assertEquals(300 to 300, whole.width to whole.height)
  }

  @Test
  fun aPanoramaFitsIntoATexture() {
    val wide = Bitmap.createBitmap(12_000, 60, Bitmap.Config.ARGB_8888)
    val png = ByteArrayOutputStream().also { wide.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    assertEquals(8_192, AndroidDecode.decode(png, 60, isSquare = false).width)
    val cell = AndroidDecode.decode(png, 60, isSquare = true)
    assertEquals(60 to 60, cell.width to cell.height)
  }
}

@RunWith(AndroidJUnit4::class)
class BitmapGraphicsTest {
  private val graphics = BitmapGraphics
  private fun color(argb: Int, width: Int = 8, height: Int = 8) = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(argb) }
  private fun pixels(picture: Bitmap): Bitmap = picture.copy(Bitmap.Config.ARGB_8888, false)

  @Test
  fun aPageIsItsCells() {
    val canvas = graphics.canvas(64, 32)
    canvas.photo(0f, 0f, 30f, 30f, color(0xffff0000.toInt(), 40, 20))
    canvas.fill(32f, 0f, 30f, 30f, 0xff00ff00.toInt())
    val page = canvas.snapshot()!!
    assertEquals(Bitmap.Config.HARDWARE, page.config)
    val seen = pixels(page)
    assertEquals(listOf(0xffff0000.toInt(), 0xff00ff00.toInt(), 0), listOf(seen.getPixel(15, 15), seen.getPixel(45, 15), seen.getPixel(31, 31)))
    canvas.recycle()
    assertEquals("a page outlives its canvas", 0xffff0000.toInt(), pixels(page).getPixel(15, 15))
  }

  @Test
  fun manyThreadsDrawOnePage() {
    val canvas = graphics.canvas(640, 640)
    val picture = color(0xff123456.toInt())
    List(8) { worker ->
      Thread { for (i in 0 until 400 step 8) canvas.photo((i + worker) % 20 * 32f, (i + worker) / 20 * 32f, 32f, 32f, picture) }.apply { start() }
    }.forEach { it.join() }
    val seen = pixels(canvas.snapshot()!!)
    for (i in 0 until 400) assertEquals("cell $i", 0xff123456.toInt(), seen.getPixel(i % 20 * 32 + 16, i / 20 * 32 + 16))
  }

  @Test
  fun aSquareIsTheMiddleAtTwoBytesAPixel() {
    val wide = color(0xff0000ff.toInt(), 300, 100)
    for (x in 0 until 100) for (y in 0 until 100) wide.setPixel(x, y, 0xffff0000.toInt())
    val square = graphics.square(wide, 64)
    assertEquals(64 to 64, square.width to square.height)
    assertEquals(64L * 64 * 2, graphics.bytes(square))
    assertEquals(0xff0000ff.toInt(), square.getPixel(1, 32))
    assertEquals("no larger than it is", 8, graphics.square(color(0), 64).width)
  }

  @Test
  fun whatGoesToTheScreenIsTakenOver() {
    val picture = color(0xff00ff00.toInt())
    val screen = graphics.toScreen(picture)
    assertTrue(picture.isRecycled)
    assertEquals(Bitmap.Config.HARDWARE, screen.config)
    assertEquals(8L * 8 * 4, graphics.bytes(screen))
  }

  @Test
  fun aHashIsAPicture() {
    val pixels = decodeThumbHash(Base64Text.decode("1QcSHQRnh493V4dIh4eXh1h4kJUI")!!, 16)!!
    assertEquals(pixels.argb[0], graphics.hash(pixels).getPixel(0, 0))
    assertEquals(0xffff0000.toInt(), graphics.tiny(intArrayOf(0xffff0000.toInt(), 0), 2, 1).getPixel(0, 0))
  }
}
