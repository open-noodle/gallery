package de.opennoodle.gallery.core.image

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Files this test puts into a folder of its own, seen through the media store. */
@RunWith(AndroidJUnit4::class)
class DeviceImagesTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val resolver = context.contentResolver
  private val images = AndroidDeviceImages(context, Dispatchers.IO, 2)
  private val added = ArrayList<Uri>()

  @After
  fun remove() {
    added.forEach { resolver.delete(it, null, null) }
  }

  private fun add(name: String, mime: String) = add(name, mime) { it.write(fixture(name)) }

  private fun add(name: String, mime: String, write: (OutputStream) -> Unit): DeviceKey {
    val isVideo = mime.startsWith("video/")
    val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    val collection = if (isVideo) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
    val values = ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, "${System.nanoTime()}-$name")
      put(MediaStore.MediaColumns.MIME_TYPE, mime)
      put(MediaStore.MediaColumns.RELATIVE_PATH, if (isVideo) "Movies/gna_13a" else "Pictures/gna_13a")
      put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(collection, values)!!
    added += uri
    resolver.openOutputStream(uri)!!.use(write)
    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    return DeviceKey(volume, MediaStore.getVersion(context, volume), ContentUris.parseId(uri))
  }

  private fun load(key: DeviceKey, side: Int = 40, video: Boolean = false, raw: Boolean = false): Bitmap = runBlocking {
    images.load(ImageLocation.Device(key, video, null, raw), side, isSquare = false)
  }

  private fun fails(key: DeviceKey, side: Int = 40): Throwable = runCatching { load(key, side) }.exceptionOrNull()!!

  private fun soft(bitmap: Bitmap) = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap

  @Test
  fun aPhotoFromItsThumbnailAndFromItsFile() {
    val key = add("quad.jpg", "image/jpeg")
    assertQuad(soft(load(key)), "thumbnail")
    val whole = load(key, side = 2_000)
    assertEquals(120 to 80, whole.width to whole.height)
    assertQuad(soft(whole), "file")
  }

  @Test
  fun aPhotoTurnedByItsExif() {
    val key = add("turned.jpg", "image/jpeg")
    for (side in listOf(40, 2_000)) load(key, side).let {
      assertTrue("${it.width} by ${it.height}", it.width > it.height)
      assertQuad(soft(it), "$side")
    }
  }

  @Test
  fun aRawFileStandsUpright() {
    val key = add("turned.dng", "image/x-adobe-dng")
    for (side in listOf(40, 2_000)) load(key, side, raw = true).let {
      assertTrue("$side: ${it.width} by ${it.height}", it.width > it.height)
      assertQuad(soft(it), "$side")
    }
  }

  /** Some write the directory last. A reader that keeps what lies before it needs more memory than an app is given. */
  @Test
  fun aLargeRawFileWithItsDirectoryAtTheEnd() {
    val file = fixture("turned.dng")
    val header = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
    val start = header.getInt(4)
    val directory = file.copyOfRange(start, start + 2 + header.getShort(start) * 12 + 4)
    val gap = 150 * 1024 * 1024
    val key = add("turned.dng", "image/x-adobe-dng") { out ->
      header.putInt(4, file.size + gap)
      out.write(file)
      val zeros = ByteArray(1024 * 1024)
      repeat(gap / zeros.size) { out.write(zeros) }
      out.write(directory)
    }
    for (side in listOf(40, 2_000)) load(key, side, raw = true).let {
      assertTrue("$side: ${it.width} by ${it.height}", it.width > it.height)
      assertQuad(soft(it), "$side")
    }
  }

  @Test
  fun theFirstFrameOfAVideo() {
    val bitmap = soft(load(add("red.mp4", "video/mp4"), video = true))
    val pixel = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
    assertTrue(Integer.toHexString(pixel), pixel shr 16 and 255 > 200 && pixel and 255 < 60)
  }

  @Test
  fun anIdOfAnotherStoreIsAnotherPhoto() {
    val key = add("quad.jpg", "image/jpeg")
    val error = fails(key.copy(storeVersion = "another"))
    assertTrue("$error", error is ImageError.Missing)
  }

  @Test
  fun aFileThatIsGone() {
    val key = add("quad.jpg", "image/jpeg")
    resolver.delete(added.removeAt(0), null, null)
    for (side in listOf(40, 2_000)) fails(key, side).let { assertTrue("$side $it", it is ImageError.Missing) }
  }

  @Test
  fun aVolumeThatIsNotThere() {
    val error = fails(DeviceKey("1234-5678", "v", 1))
    assertTrue("$error", error is ImageError.Unavailable)
  }

  @Test
  fun aJxlPhotoFromItsThumbnailAndFromItsFile() {
    val key = try {
      add("quad.jxl", "image/jxl")
    } catch (e: IllegalArgumentException) {
      if (e.message?.contains("Unsupported MIME type") == true && e.message?.contains("image/jxl") == true) {
        assumeTrue("MediaStore does not support image/jxl on API ${Build.VERSION.SDK_INT}", false)
      }
      throw e
    }
    assertQuad(soft(load(key)), "thumbnail")
    val whole = load(key, side = 2_000)
    assertEquals(120 to 80, whole.width to whole.height)
    assertQuad(soft(whole), "file")
  }

  @Test
  fun bytesNobodyCanDecode() {
    val key = add("garbage.bin", "image/jpeg") { it.write(ByteArray(100) { 3 }) }
    for (side in listOf(40, 2_000)) fails(key, side).let { assertTrue("$side $it", it is ImageError.Undecodable) }
  }

  @Test
  fun cancelledInTheMiddleOfIt() = runBlocking {
    val key = add("quad.png", "image/png")
    repeat(40) { i ->
      val job = launch(Dispatchers.Default) { runCatching { images.load(ImageLocation.Device(key, false, null), 40 + i, false) } }
      delay((i % 8).toLong())
      job.cancelAndJoin()
    }
    coroutineScope { List(20) { async { images.load(ImageLocation.Device(key, false, null), 40, false) } }.awaitAll() }
    Unit
  }
}
