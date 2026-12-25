package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.image.PhotoFile
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustPixels
import de.opennoodle.gallery.core.rest.editor.CropBox
import de.opennoodle.gallery.core.rest.editor.EditDraft
import de.opennoodle.gallery.core.rest.editor.Look
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.PhotoSize
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.time.ZoneId
import kotlin.math.abs

private const val RED = Color.RED
private const val GREEN = Color.GREEN
private const val BLUE = Color.BLUE
private const val WHITE = Color.WHITE

/** Red and green above blue and white. */
internal fun quarters(width: Int = 80, height: Int = 40): Bitmap = createBitmap(width, height).apply {
  val pixels = IntArray(width * height) {
    val left = it % width < width / 2
    if (it / width < height / 2) (if (left) RED else GREEN) else (if (left) BLUE else WHITE)
  }
  setPixels(pixels, 0, width, 0, 0, width, height)
}

/** The file a photo of this phone becomes: every tool in the server's order, and what its file says of itself. */
@RunWith(AndroidJUnit4::class)
class PhoneCopyTest {
  @get:Rule val folder = TemporaryFolder()

  private fun file(photo: Bitmap, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG, facts: Map<String, String> = emptyMap()): File {
    val made = folder.newFile()
    made.outputStream().use { photo.compress(format, 100, it) }
    if (facts.isNotEmpty()) ExifInterface(made).apply { facts.forEach { (tag, value) -> setAttribute(tag, value) } }.saveAttributes()
    return made
  }

  /** The colours in the middle of the four quarters, by rows. */
  private fun Bitmap.corners() = listOf(1 to 1, 3 to 1, 1 to 3, 3 to 3).map { (x, y) -> this[x * width / 4, y * height / 4] }

  private fun assertNear(expected: Int, actual: Int) =
    assertTrue("${Integer.toHexString(actual)} for ${Integer.toHexString(expected)}", listOf(0, 8, 16).all { abs((expected ushr it and 255) - (actual ushr it and 255)) < 12 })

  private fun drawn(draft: EditDraft, photo: Bitmap = quarters()) = runBlocking { PhoneCopy.drawn(photo, draft) }

  @Test
  fun `it is mirrored, then turned clockwise`() {
    var draft = EditDraft()
    assertEquals(listOf(RED, GREEN, BLUE, WHITE), drawn(draft).corners())
    draft = draft.turned(1)
    val turned = drawn(draft)
    assertEquals(40 to 80, turned.width to turned.height)
    assertEquals(listOf(BLUE, RED, WHITE, GREEN), turned.corners())
    draft = draft.flippedHorizontally()
    assertEquals("mirrored as it is seen", listOf(RED, BLUE, GREEN, WHITE), drawn(draft).corners())
    draft = draft.turned(1)
    assertEquals(listOf(GREEN, RED, WHITE, BLUE), drawn(draft).corners())
  }

  @Test
  fun `the crop is cut from the unturned photo`() {
    val draft = EditDraft().cropped(CropBox(.5, 0.0, 1.0, .5))
    val made = drawn(draft)
    assertEquals(40 to 20, made.width to made.height)
    assertEquals(setOf(GREEN), made.corners().toSet())
    // The same part of a photo that was too large to be read whole.
    val small = drawn(draft, quarters(40, 20))
    assertEquals(20 to 10, small.width to small.height)
    assertEquals(setOf(GREEN), small.corners().toSet())
  }

  /** What is saved is what the editor showed, and the seams between the strips it is drawn in show nowhere. */
  @Test
  fun `the colours are the preview's, a vignette too`() {
    val width = 60
    val height = 300
    val pixels = IntArray(width * height) { Color.rgb(it % width * 4, it / width * 255 / height, 90) }
    val photo = createBitmap(width, height).apply { setPixels(pixels, 0, width, 0, 0, width, height) }
    val adjust = Look.Golden.adjust(100.0).copy(vignette = 70.0)
    val crop = CropBox(0.0, .1, 1.0, .9)
    val expected = pixels.copyOf().also { AdjustPixels(adjust, width, height, crop).apply(it) }
    val made = drawn(EditDraft(adjust = adjust).cropped(crop), photo)
    assertEquals(240, made.height)
    val actual = IntArray(width * 240).also { made.getPixels(it, 0, width, 0, 0, width, 240) }
    assertArrayEquals(expected.copyOfRange(30 * width, 270 * width), actual)
  }

  @Test
  fun `straightening turns it clockwise and leaves no empty corner`() {
    val made = drawn(EditDraft(adjust = Adjust(straighten = 10.0)))
    assertEquals(80 to 40, made.width to made.height)
    for ((x, y) in listOf(0 to 0, 79 to 0, 0 to 39, 79 to 39)) assertEquals(255, made[x, y] ushr 24)
    // Clockwise: red on the left has come up over the middle, green on the right has gone down.
    assertEquals(RED, made[40, 2])
    assertEquals(GREEN, made[72, 22])
  }

  /** In the photo's own places, whatever was cropped or turned after it. */
  @Test
  fun `a drawing is on it, under the crop and the turns`() {
    val dot = MarkupMark(MarkupKind.Pen, listOf(.75, .25), "#000000", width = 200.0)
    val black = Color.BLACK
    assertEquals(listOf(RED, black, BLUE, WHITE), drawn(EditDraft(marks = listOf(dot))).corners())
    assertEquals(listOf(BLUE, RED, WHITE, black), drawn(EditDraft(marks = listOf(dot)).turned(1)).corners())
    assertEquals(listOf(black, RED, WHITE, BLUE), drawn(EditDraft(marks = listOf(dot)).flippedHorizontally()).corners())
    assertEquals(black, drawn(EditDraft(marks = listOf(dot)).cropped(CropBox(.5, 0.0, 1.0, .5)))[20, 10])
    assertEquals("over the colours", black, drawn(EditDraft(adjust = Adjust(invert = true), marks = listOf(dot)))[60, 10])
  }

  @Test
  fun `when, where and how it was taken stays`() = runBlocking {
    val original = file(
      quarters(), Bitmap.CompressFormat.JPEG,
      mapOf(
        ExifInterface.TAG_ORIENTATION to "6", ExifInterface.TAG_MODEL to "Pixel", ExifInterface.TAG_DATETIME_ORIGINAL to "2024:06:01 10:20:30",
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL to "+02:00", ExifInterface.TAG_F_NUMBER to "1.8", ExifInterface.TAG_GPS_LATITUDE to "64/1,30/1,0/1",
        ExifInterface.TAG_GPS_LATITUDE_REF to "N", ExifInterface.TAG_GPS_LONGITUDE to "21/1,15/1,0/1", ExifInterface.TAG_GPS_LONGITUDE_REF to "W",
        ExifInterface.TAG_XMP to "<x:xmpmeta xmlns:x='adobe:ns:meta/'>MotionPhoto</x:xmpmeta>",
      ),
    )
    val read = PhotoFile.open(original, 1_000)
    assertEquals("as it is shown", 40 to 80, read.width to read.height)
    val into = folder.newFile()
    PhoneCopy.write(original, EditDraft(), into, 0)
    val made = PhotoFile.open(into, 1_000)
    assertEquals("the pixels are turned", 40 to 80, made.width to made.height)
    listOf(BLUE, RED, WHITE, GREEN).zip(made.picture.corners()).forEach { (expected, actual) -> assertNear(expected, actual) }
    val facts = ExifInterface(into)
    assertEquals("so the file says no turn", 1, facts.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1))
    assertEquals("Pixel", facts.getAttribute(ExifInterface.TAG_MODEL))
    assertEquals("2024:06:01 10:20:30", facts.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
    assertEquals("+02:00", facts.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
    assertEquals(1.8, facts.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0), .001)
    assertArrayEquals(doubleArrayOf(64.5, -21.25), facts.latLong!!, .0001)
    assertEquals("the copy has no moving part", null, facts.getAttribute(ExifInterface.TAG_XMP))
  }

  /** A screenshot's file has no date: without one it would be a photo of today. */
  @Test
  fun `a file without a date gets the phone's`() = runBlocking {
    val into = folder.newFile()
    PhoneCopy.write(file(quarters()), EditDraft(adjust = Adjust(exposure = 20.0)), into, 1_700_000_000_000, ZoneId.of("-05:00"))
    val facts = ExifInterface(into)
    assertEquals("2023:11:14 17:13:20", facts.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
    assertEquals("-05:00", facts.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
  }

  private class Photos(override val folder: File, var original: File?) : PhonePhotos {
    val added = mutableListOf<String>()
    var reads = 0
    override suspend fun read(photo: DeviceKey, into: File) {
      reads++
      (original ?: throw FileNotFoundException("gone")).copyTo(into, overwrite = true)
    }
    override suspend fun add(name: String, photo: File) {
      added += "$name ${photo.length() > 0}"
    }
  }

  private val here = PhotoHere(DeviceKey("external_primary", "1", 1), "IMG_1.HEIC", 0)

  @Test
  fun `the file is read once, one photo is added, and nothing is left behind`() = runBlocking {
    val photos = Photos(folder.newFolder("editor"), file(quarters()))
    val copy = PhoneCopy(here, photos)
    assertEquals(PhotoSize(80, 40), copy.size())
    assertEquals(40, copy.picture(40).width)
    copy.save(EditDraft().turned(1))
    assertEquals(listOf("IMG_1_edited.jpg true"), photos.added)
    assertEquals(1, photos.reads)
    assertEquals("the file that was read", 1, photos.folder.list()!!.size)
    copy.close()
    assertEquals(0, photos.folder.list()!!.size)
  }

  @Test
  fun `what is no picture is refused, and a file that was gone is read again`() = runBlocking {
    val photos = Photos(folder.newFolder("editor"), null)
    val copy = PhoneCopy(here, photos)
    try {
      copy.size()
      fail("no file")
    } catch (_: FileNotFoundException) {
    }
    assertEquals(0, photos.folder.list()!!.size)
    photos.original = file(quarters())
    assertEquals(PhotoSize(80, 40), copy.size())
    try {
      PhoneCopy(here, Photos(photos.folder, folder.newFile().apply { writeText("no picture") })).size()
      fail("no picture")
    } catch (e: AppException) {
      assertEquals(AppError.Unsupported, e.error)
    }
  }

  @Test
  fun `the name says it is edited`() {
    fun name(of: String) = here.copy(name = of).editedName
    assertEquals("IMG_1234_edited.jpg", name("IMG_1234.HEIC"))
    assertEquals("IMG_1234_edited.jpg", name("IMG_1234_edited.jpg"))
    assertEquals("holiday.2024_edited.jpg", name("holiday.2024.png"))
    assertEquals("photo.jpg", name(""))
  }
}
