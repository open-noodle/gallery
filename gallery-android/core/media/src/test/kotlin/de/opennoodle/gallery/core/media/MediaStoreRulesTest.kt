package de.opennoodle.gallery.core.media

import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.api.PlaybackStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** What needs no Android: the styles and permissions of mobile/android/…/sync/MessagesImplBase.kt, which had no tests. */
class MediaStoreRulesTest {
  private fun style(video: Boolean = false, special: Int? = null, mime: String? = "image/jpeg", xmp: String? = null, header: ByteArray? = null) =
    playbackStyle(video, special, mime, { xmp?.toByteArray() }, { header })

  @Test
  fun `a video is a video, whatever else is said of it`() {
    assertEquals(PlaybackStyle.Video, style(video = true, special = 1, mime = "image/gif"))
  }

  @Test
  fun `where the store knows special formats, only they count`() {
    for ((special, expected) in listOf(
      0 to PlaybackStyle.Image, 1 to PlaybackStyle.ImageAnimated, 2 to PlaybackStyle.LivePhoto, 3 to PlaybackStyle.ImageAnimated, 9 to PlaybackStyle.Image,
    )) assertEquals("$special", expected, style(special = special, mime = "image/gif", xmp = "GCamera:MotionPhoto=\"1\""))
  }

  @Test
  fun `elsewhere a GIF is animated, and a WebP when its header says so`() {
    assertEquals(PlaybackStyle.ImageAnimated, style(mime = "image/gif"))
    fun webp(chunk: String, flags: Int) = "RIFF".toByteArray() + ByteArray(4) + "WEBP$chunk".toByteArray() + ByteArray(4) + byteArrayOf(flags.toByte())
    for ((header, expected) in listOf(
      webp("VP8X", 0x02) to PlaybackStyle.ImageAnimated, webp("VP8X", 0x12) to PlaybackStyle.ImageAnimated, webp("VP8X", 0x10) to PlaybackStyle.Image,
      webp("VP8 ", 0x02) to PlaybackStyle.Image, webp("VP8L", 0x02) to PlaybackStyle.Image, webp("VP8X", 0x02).copyOf(20) to PlaybackStyle.Image,
      "GIF89a".toByteArray() to PlaybackStyle.ImageAnimated, ByteArray(0) to PlaybackStyle.Image, null to PlaybackStyle.Image,
    )) assertEquals(header?.decodeToString(), expected, style(mime = "image/webp", header = header))
    // No motion photo is a WebP, and nothing but a WebP is opened.
    assertEquals(PlaybackStyle.Image, style(mime = "image/webp", xmp = "GCamera:MotionPhoto=\"1\""))
    assertEquals(PlaybackStyle.Image, style(mime = "image/jpeg", header = "GIF89a".toByteArray()))
  }

  @Test
  fun `a motion photo says so in its XMP, as an attribute or an element`() {
    for ((xmp, expected) in listOf(
      "<x GCamera:MotionPhoto=\"1\"/>" to PlaybackStyle.LivePhoto, "<x Camera:MotionPhoto='1'/>" to PlaybackStyle.LivePhoto,
      "<GCamera:MotionPhoto>1</GCamera:MotionPhoto>" to PlaybackStyle.LivePhoto, "<x GCamera:MotionPhoto=\"0\"/>" to PlaybackStyle.Image,
      "<x GCamera:MotionPhotoVersion=\"1\"/>" to PlaybackStyle.Image, "<x/>" to PlaybackStyle.Image, null to PlaybackStyle.Image,
    )) assertEquals("$xmp", expected, style(xmp = xmp))
  }

  private val images = "android.permission.READ_MEDIA_IMAGES"
  private val video = "android.permission.READ_MEDIA_VIDEO"
  private val selected = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
  private val storage = "android.permission.READ_EXTERNAL_STORAGE"
  private val location = "android.permission.ACCESS_MEDIA_LOCATION"

  @Test
  fun `access by version of Android and what was granted`() {
    for ((sdk, granted, expected) in listOf(
      Triple(30, setOf(storage), MediaAccess.Full),
      Triple(32, emptySet(), MediaAccess.None),
      Triple(32, setOf(images, video, selected), MediaAccess.None),
      Triple(33, setOf(images, video), MediaAccess.Full),
      Triple(33, setOf(images), MediaAccess.Partial),
      Triple(33, setOf(video), MediaAccess.Partial),
      Triple(33, setOf(storage, selected), MediaAccess.None),
      Triple(34, setOf(images, video, selected), MediaAccess.Full),
      Triple(34, setOf(selected), MediaAccess.Partial),
      Triple(36, setOf(images, selected), MediaAccess.Partial),
      Triple(36, setOf(storage), MediaAccess.None),
      Triple(36, emptySet(), MediaAccess.None),
    )) for (originals in listOf(true, false)) {
      val all = if (originals) granted + location else granted
      assertEquals("$sdk $all", DeviceAccess(expected, originals), mediaAccess(sdk) { it in all })
    }
  }

  @Test
  fun `what is asked for is what access is decided by`() {
    for (sdk in listOf(30, 33, 34, 36)) assertEquals("$sdk", DeviceAccess(MediaAccess.Full, true), mediaAccess(sdk) { it in mediaPermissions(sdk) })
  }

  @Test
  fun `a cursor that ends early, or is longer than asked for, was not read`() {
    fun rows(count: Int, there: Int, limit: Int? = null): List<Int> {
      var at = 0
      return whole(count, limit, { at++ < there }, { at })
    }
    assertEquals(listOf(1, 2, 3), rows(3, 3))
    assertEquals(emptyList<Int>(), rows(0, 0))
    assertEquals(listOf(1, 2), rows(2, 2, limit = 2))
    assertThrows(MediaReadException::class.java) { rows(3, 2) }
    assertThrows(MediaReadException::class.java) { rows(3, 3, limit = 2) }
  }
}
