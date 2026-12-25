package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.image.PhotoFile
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustPixels
import de.opennoodle.gallery.core.rest.editor.CropBox
import de.opennoodle.gallery.core.rest.editor.EditAction
import de.opennoodle.gallery.core.rest.editor.EditDraft
import de.opennoodle.gallery.core.rest.editor.Orientation
import de.opennoodle.gallery.core.rest.editor.PhotoSize
import de.opennoodle.gallery.core.rest.editor.Straighten
import de.opennoodle.gallery.ui.editing.MarkupDrawing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A photo of this phone that is edited here, on its own file. */
@Serializable
data class PhotoHere(
  val key: DeviceKey,
  val name: String,
  /** Milliseconds, for a file that does not say so itself. */
  val takenAt: Long,
  /** The server has it too, and cannot be reached. */
  val isOnServer: Boolean = false,
  val isMotion: Boolean = false,
) {
  /** `IMG_1234.HEIC` gives `IMG_1234_edited.jpg`, however often it is edited. */
  val editedName: String
    get() {
      val stem = name.substringBeforeLast('.')
      return (if (stem.isEmpty()) "photo" else if (stem.endsWith(EDITED)) stem else stem + EDITED) + ".jpg"
    }

  companion object {
    private const val EDITED = "_edited"

    /** Null for a photo that is not on this phone. */
    fun of(photo: AssetDetails): PhotoHere? = photo.ref.device?.let {
      PhotoHere(it, photo.name, photo.createdAt, photo.ref.remote != null, photo.isMotion || photo.motionVideo != null)
    }
  }
}

/** The phone's photos, for what is edited here: a file is read, and another photo is added. None is changed. */
interface PhonePhotos {
  /** For files that go when the editor closes. */
  val folder: File

  /** The whole file, with where it was taken as far as the app may read that. */
  suspend fun read(photo: DeviceKey, into: File)

  suspend fun add(name: String, photo: File)
}

/**
 * One photo of the phone while it is edited: its file, which is read once, and the copy that is drawn of it at full size, as the server
 * draws it (straightened, coloured, drawn on, cropped, then mirrored and turned), with what its file says of when, where and how it was taken.
 */
internal class PhoneCopy(private val here: PhotoHere, private val phone: PhonePhotos) {
  private val reading = Mutex()
  private var file: File? = null

  @Volatile private var isClosed = false

  suspend fun size(): PhotoSize = onFile { PhotoFile.open(it, GLANCE).let { photo -> PhotoSize(photo.width, photo.height).also { photo.picture.recycle() } } }

  suspend fun picture(longest: Int): Bitmap = onFile { PhotoFile.open(it, longest).picture }

  suspend fun save(draft: EditDraft) = onFile { from ->
    val made = temporary()
    try {
      write(from, draft, made, here.takenAt)
      phone.add(here.editedName, made)
    } finally {
      made.delete()
    }
  }

  /** The editor is closed: what was copied goes. */
  fun close() {
    isClosed = true
    file?.delete()
  }

  private fun temporary() = File(phone.folder.apply { mkdirs() }, "${UUID.randomUUID()}")

  private suspend fun <T> onFile(work: suspend (File) -> T): T = withContext(Dispatchers.IO) {
    try {
      work(read())
    } catch (_: ImageDecoder.DecodeException) {
      throw AppException(AppError.Unsupported)
    } catch (e: OutOfMemoryError) {
      throw IOException("no room for a photo", e)
    }
  }

  private suspend fun read(): File = reading.withLock {
    file ?: temporary().also { into ->
      try {
        phone.read(here.key, into)
        // Whoever closed it meanwhile did not see this one.
        if (isClosed) throw CancellationException("the editor is closed")
      } catch (e: Throwable) {
        into.delete()
        throw e
      }
      file = into
    }
  }

  companion object {
    /** Drawn no larger: two of these are in memory at once, 400 MB. Every pixel of a 48 megapixel photo. */
    const val MOST_PIXELS = 50_000_000
    private const val QUALITY = 92
    private const val GLANCE = 64
    private const val ROWS = 128

    suspend fun write(from: File, draft: EditDraft, into: File, takenAt: Long, zone: ZoneId = ZoneId.systemDefault()) {
      MarkupDrawing.requirePictures(draft.seenMarks)
      val glance = PhotoFile.open(from, GLANCE)
      glance.picture.recycle()
      val fits = min(1.0, sqrt(MOST_PIXELS / (glance.width.toDouble() * glance.height)))
      val made = drawn(PhotoFile.open(from, max(1, (max(glance.width, glance.height) * fits).toInt())).picture, draft)
      try {
        if (!into.outputStream().use { made.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }) throw IOException("the photo could not be written")
        keepFacts(from, into, made.width, made.height, takenAt, zone)
      } finally {
        made.recycle()
      }
    }

    /** [photo] is drawn on, and no longer there when something else comes out. */
    suspend fun drawn(photo: Bitmap, draft: EditDraft): Bitmap {
      val straight = straightened(photo, draft.adjust.straighten)
      if (!draft.adjust.hasNeutralColours) colour(straight, draft.adjust, draft.transform.crop)
      draft.seenMarks.takeIf { it.isNotEmpty() }?.let { MarkupDrawing.lay(it, straight, draft.adjust.straighten, draft.transform.orientation) }
      // The same part of the photo, also where it was too large to be read whole.
      val crop = draft.transform.actions(PhotoSize(straight.width, straight.height)).filterIsInstance<EditAction.Crop>().firstOrNull()
      val turn = draft.transform.orientation
      if (crop == null && turn == Orientation.None) return straight
      val matrix = Matrix().apply {
        if (turn.mirrored) postScale(-1f, 1f)
        postRotate(90f * turn.quarterTurns)
      }
      val made = Bitmap.createBitmap(straight, crop?.x ?: 0, crop?.y ?: 0, crop?.width ?: straight.width, crop?.height ?: straight.height, matrix, false)
      if (made !== straight) straight.recycle()
      return made
    }

    private fun straightened(photo: Bitmap, degrees: Double): Bitmap {
      if (degrees == 0.0) return photo
      val made = createBitmap(photo.width, photo.height)
      val zoom = Straighten.zoom(photo.width.toDouble(), photo.height.toDouble(), degrees).toFloat()
      Canvas(made).apply {
        translate(photo.width / 2f, photo.height / 2f)
        rotate(degrees.toFloat())
        scale(zoom, zoom)
        drawBitmap(photo, -photo.width / 2f, -photo.height / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
      }
      photo.recycle()
      return made
    }

    /** A few rows at a time on every core, so that the numbers of the whole photo are never in memory beside it. */
    private suspend fun colour(photo: Bitmap, adjust: Adjust, region: CropBox) = coroutineScope {
      val width = photo.width
      val height = photo.height
      val drawer = AdjustPixels(adjust, width, height, region)
      val next = AtomicInteger()
      repeat(Runtime.getRuntime().availableProcessors().coerceIn(1, 4)) {
        launch(Dispatchers.Default) {
          val strip = IntArray(width * ROWS)
          while (true) {
            ensureActive()
            val top = next.getAndAdd(ROWS)
            if (top >= height) break
            val rows = min(ROWS, height - top)
            photo.getPixels(strip, 0, width, 0, top, width, rows)
            drawer.apply(strip, until = width * rows, row = top)
            photo.setPixels(strip, 0, width, 0, top, width, rows)
          }
        }
      }
    }

    /**
     * The photo's own, except what is no longer true of it. The camera's private notes and its XMP are left out: they name the burst
     * the original belongs to, and the moving part it has.
     */
    private fun keepFacts(from: File, into: File, width: Int, height: Int, takenAt: Long, zone: ZoneId) {
      val own = try {
        ExifInterface(from)
      } catch (_: IOException) {
        null
      }
      val out = ExifInterface(into)
      for (tag in KEPT) own?.getAttribute(tag)?.let { out.setAttribute(tag, it) }
      if (own?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) == null) {
        val taken = Instant.ofEpochMilli(takenAt).atZone(zone)
        out.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT).format(taken))
        out.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, DateTimeFormatter.ofPattern("xxx", Locale.ROOT).format(taken))
      }
      out.setAttribute(ExifInterface.TAG_ORIENTATION, "${ExifInterface.ORIENTATION_NORMAL}")
      out.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, "$width")
      out.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, "$height")
      out.saveAttributes()
    }

    private val KEPT = listOf(
      ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
      ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
      ExifInterface.TAG_SUBSEC_TIME, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
      ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_LENS_MAKE, ExifInterface.TAG_LENS_MODEL, ExifInterface.TAG_LENS_SPECIFICATION,
      ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_APERTURE_VALUE, ExifInterface.TAG_MAX_APERTURE_VALUE, ExifInterface.TAG_EXPOSURE_TIME,
      ExifInterface.TAG_SHUTTER_SPEED_VALUE, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_SENSITIVITY_TYPE, ExifInterface.TAG_FOCAL_LENGTH,
      ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_EXPOSURE_PROGRAM, ExifInterface.TAG_EXPOSURE_MODE,
      ExifInterface.TAG_BRIGHTNESS_VALUE, ExifInterface.TAG_METERING_MODE, ExifInterface.TAG_LIGHT_SOURCE, ExifInterface.TAG_FLASH, ExifInterface.TAG_WHITE_BALANCE,
      ExifInterface.TAG_SCENE_CAPTURE_TYPE, ExifInterface.TAG_SUBJECT_DISTANCE, ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
      ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT, ExifInterface.TAG_IMAGE_DESCRIPTION, ExifInterface.TAG_USER_COMMENT,
      ExifInterface.TAG_GPS_VERSION_ID, ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
      ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF, ExifInterface.TAG_GPS_TIMESTAMP,
      ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_GPS_IMG_DIRECTION, ExifInterface.TAG_GPS_IMG_DIRECTION_REF, ExifInterface.TAG_GPS_SPEED,
      ExifInterface.TAG_GPS_SPEED_REF, ExifInterface.TAG_GPS_H_POSITIONING_ERROR,
    )
  }
}
