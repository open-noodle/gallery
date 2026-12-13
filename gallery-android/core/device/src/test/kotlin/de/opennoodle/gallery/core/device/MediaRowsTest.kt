package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.MediaRow
import de.opennoodle.gallery.core.api.PlaybackStyle
import org.junit.Assert.assertEquals
import org.junit.Test

/** getAssets of mobile/android/…/sync/MessagesImplBase.kt, which had no tests. */
class MediaRowsTest {
  private val row = MediaRow(
    1, "/storage/emulated/0/DCIM/Camera/A.JPG", "A.JPG", "DCIM/Camera/", "7", "Camera", false, PlaybackStyle.Image, 100, 5_000_123, 4_000,
    3_000, 9, 400, 300, null, 0, false, true,
  )

  @Test
  fun `a row with a blank or missing name, folder or path is not usable`() {
    for (broken in listOf(
      row.copy(name = null), row.copy(name = " "), row.copy(bucketId = null), row.copy(bucketId = ""), row.copy(path = null), row.copy(path = ""),
    )) assertEquals(null, broken.settle())
  }

  @Test
  fun `when it was taken, else the earlier of added and changed, else whichever there is`() {
    fun created(taken: Long?, added: Long?, modified: Long?) = row.copy(dateTaken = taken, dateAdded = added, dateModified = modified).settle()!!.createdAt
    assertEquals(5_000_123, created(5_000_123, 4_000, 3_000))
    for (none in listOf(null, 0L, -1L)) assertEquals(3_000_000, created(none, 4_000, 3_000))
    assertEquals(2_000_000, created(null, 2_000, 3_000))
    for (none in listOf(null, 0L, -1L)) assertEquals(4_000_000, created(null, 4_000, none))
    assertEquals(3_000_000, created(null, null, 3_000))
    assertEquals(0, created(null, null, null))
  }

  @Test
  fun `a version is size and time, and the time is in milliseconds`() {
    assertEquals(Triple(100L, 3_000_000L, 9L), row.settle()!!.version.let { Triple(it.size, it.modifiedAt, it.generation) })
    assertEquals(0L to 0L, row.copy(size = null, dateModified = null).settle()!!.version.let { it.size to it.modifiedAt })
  }

  @Test
  fun `a photo turned by a quarter is as wide as it is shown`() {
    for ((orientation, size) in listOf(null to (400 to 300), 0 to (400 to 300), 90 to (300 to 400), 180 to (400 to 300), 270 to (300 to 400))) {
      val file = row.copy(orientation = orientation).settle()!!
      assertEquals("$orientation", size, file.width to file.height)
      assertEquals(orientation ?: 0, file.orientation)
    }
    assertEquals(null to null, row.copy(width = 0, height = null).settle()!!.let { it.width to it.height })
  }

  @Test
  fun `only videos have a length`() {
    assertEquals(null, row.copy(durationMs = 5).settle()!!.durationMs)
    val video = row.copy(isVideo = true, durationMs = 5).settle()!!
    assertEquals(DeviceFileType.Video to 5L, video.type to video.durationMs)
    assertEquals(null, row.copy(isVideo = true, durationMs = 0).settle()!!.durationMs)
  }

  @Test
  fun `the extension is the name's, in lower case, else the path's`() {
    for ((name, extension) in listOf(
      "A.JPG" to ".jpg", "a.b.HeIc" to ".heic", "DJI_0001" to ".jpg", ".hidden" to ".jpg", "ends." to ".jpg",
    )) assertEquals(name, extension, row.copy(name = name).settle()!!.extension)
    assertEquals("", row.copy(name = "DJI_0001", path = "/a.b/DJI_0001").settle()!!.extension)
  }

  @Test
  fun `the camera folder is the camera's own and nothing beside or below it`() {
    for ((folder, camera) in listOf(
      "DCIM/Camera/" to true, "dcim/camera/" to true, "DCIM/100ANDRO/" to true, "DCIM/101MEDIA/" to true, "DCIM/999_PANA/" to true,
      "DCIM/" to false, "DCIM/Camera/Burst/" to false, "DCIM/Screenshots/" to false, "DCIM/Immich/" to false, "DCIM/000ANDRO/" to false,
      "Pictures/Camera/" to false, "DCIM/Camera2/" to false, "" to false, null to false,
    )) assertEquals("$folder", camera, row.copy(relativePath = folder).settle()!!.isCamera)
  }

  @Test
  fun `a file in no folder has an album without a name`() {
    for (none in listOf(null, "", " ")) assertEquals(null, row.copy(bucketName = none).settle()!!.bucketName)
    assertEquals("Camera", row.settle()!!.bucketName)
  }

  @Test
  fun `the rest is as the store has it`() {
    val file = row.copy(isFavorite = true, exists = false, style = PlaybackStyle.LivePhoto).settle()!!
    assertEquals(listOf(true, false, PlaybackStyle.LivePhoto, "A.JPG", "7"), listOf(file.isFavorite, file.isPresent, file.style, file.name, file.bucketId))
  }
}
