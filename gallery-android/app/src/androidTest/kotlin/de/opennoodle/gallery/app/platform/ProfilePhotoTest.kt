package de.opennoodle.gallery.app.platform

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.app.BuildConfig
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ProfilePhotoTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val made = mutableListOf<Uri>()

  @After
  fun remove() = made.forEach { context.contentResolver.delete(it, null, null) }

  /** One of this app's own in the media store, deleted afterwards. */
  private fun photo(width: Int, height: Int, orientation: Int = ExifInterface.ORIENTATION_NORMAL): Uri {
    val file = File(context.cacheDir, "photo.jpg")
    file.outputStream().use { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }
    ExifInterface(file).apply {
      setAttribute(ExifInterface.TAG_ORIENTATION, "$orientation")
      setAttribute(ExifInterface.TAG_GPS_LATITUDE, "52/1,0/1,0/1")
      saveAttributes()
    }
    val values = ContentValues().apply {
      put(MediaStore.Images.Media.DISPLAY_NAME, "gna-profile-photo-test.jpg")
      put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/gna-s12")
    }
    val uri = checkNotNull(context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)).also(made::add)
    context.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
    file.delete()
    return uri
  }

  private fun size(jpeg: ByteArray): Pair<Int, Int> =
    BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, it) }.let { it.outWidth to it.outHeight }

  @Test
  fun aLargePhotoIsMadeSmallAndASmallOneStays() {
    assertEquals(1024 to 512, size(checkNotNull(profilePhoto(context, photo(3000, 1500)))))
    assertEquals(300 to 200, size(checkNotNull(profilePhoto(context, photo(300, 200)))))
  }

  @Test
  fun itIsUprightAndSaysNothingAboutItself() {
    val jpeg = checkNotNull(profilePhoto(context, photo(300, 200, ExifInterface.ORIENTATION_ROTATE_90)))
    assertEquals(200 to 300, size(jpeg))
    val exif = ExifInterface(jpeg.inputStream())
    assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
    assertEquals(0, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
  }

  @Test
  fun whatIsNoPhotoOrNotAnothersIsRefused() {
    assertNotNull(profilePhoto(context, photo(10, 10)))
    assertNull(profilePhoto(context, Uri.fromFile(File(context.cacheDir, "photo.jpg"))))
    assertNull(profilePhoto(context, Uri.parse("content://${BuildConfig.APPLICATION_ID}.files/shared/photo.jpg")))
    assertNull(profilePhoto(context, Uri.parse("content://media/external/images/media/999999999")))
    assertNull(profilePhoto(context, Uri.parse("https://example.org/a.jpg")))
  }
}
