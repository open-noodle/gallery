package de.opennoodle.gallery.core.media

import android.content.ContentUris
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.db.RemoteAssetRow
import de.opennoodle.gallery.core.db.upsertAssets
import de.opennoodle.gallery.core.media.Device.Companion.jpeg
import de.opennoodle.gallery.core.media.Device.Companion.sha1
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest

/** Downloads into the real media store (tools/device-index.sh). */
@RunWith(AndroidJUnit4::class)
class DeviceLibraryTest {
  private fun phone(block: suspend Device.(AndroidDeviceLibrary) -> Unit) = device {
    assumeTrue("needs full access", source.access().let { it.media == MediaAccess.Full && it.originals })
    clean()
    block(AndroidDeviceLibrary(context))
  }

  private suspend fun AndroidDeviceLibrary.save(name: String, bytes: ByteArray, isVideo: Boolean = false): DeviceKey =
    create(name, null, isVideo).let { file ->
      file.open().use { it.write(bytes) }
      file.publish()
    }

  private fun Device.column(key: DeviceKey, name: String): String? = context.contentResolver.query(
    ContentUris.withAppendedId(MediaStore.Files.getContentUri(PRIMARY), key.id), arrayOf(name), null, null, null,
  )!!.use { if (it.moveToFirst()) it.getString(0) else null }

  @Test
  fun aDownloadIsThePhotoByteForByteInItsFolder() = phone { library ->
    val bytes = jpeg("a")
    val key = library.save("a.jpg", bytes)
    assertEquals("DCIM/Immich/", column(key, MediaColumns.RELATIVE_PATH))
    assertEquals("a.jpg", column(key, MediaColumns.DISPLAY_NAME))
    assertEquals(sha1(bytes), originals.open(key, DeviceFileType.Image).use { sha1(it.input.readBytes()) })
    val movie = library.save("b.mp4", ByteArray(500), isVideo = true)
    assertEquals("video/mp4", column(movie, MediaColumns.MIME_TYPE))
  }

  @Test
  fun nothingShowsBeforeItIsWholeAndNothingStaysOfWhatIsDropped() = phone { library ->
    val file = library.create("a.jpg", null, false)
    file.open().use { it.write(jpeg("a")) }
    scan()
    assertEquals(emptyList<String>(), names())
    file.discard()
    file.discard()
    scan()
    assertEquals(emptyList<String>(), names())
    assertEquals("0", script("ls /sdcard/DCIM/Immich | wc -l"))
  }

  @Test
  fun aTakenNameGetsANumberAndNothingIsOverwritten() = phone { library ->
    val (first, second) = listOf("one", "two").map { library.save("a.jpg", jpeg(it)) }
    assertTrue(first != second)
    assertEquals(sha1(jpeg("one")), originals.open(first, DeviceFileType.Image).use { sha1(it.input.readBytes()) })
    assertEquals(sha1(jpeg("two")), originals.open(second, DeviceFileType.Image).use { sha1(it.input.readBytes()) })
  }

  @Test
  fun endingsTheStoreDoesNotKnowAreSavedToo() = phone { library ->
    for (name in listOf("raw.insp", "no ending", "photo.dng", "photo.avif", "photo.heic", "photo.jxl", "photo.JPG")) {
      val bytes = jpeg(name)
      val key = library.save(name, bytes)
      assertEquals(name, sha1(bytes), originals.open(key, DeviceFileType.Image).use { sha1(it.input.readBytes()) })
      Device.log("$name is ${column(key, MediaColumns.DISPLAY_NAME)}, ${column(key, MediaColumns.MIME_TYPE)}")
    }
    for (name in listOf("movie.mov", "movie.mkv", "movie.xyz")) library.save(name, ByteArray(100), isVideo = true)
  }

  @Test
  fun whatWasDownloadedIsNotBackedUpAgain() = phone { library ->
    val bytes = jpeg("a")
    val sha = MessageDigest.getInstance("SHA-1").digest(bytes)
    val viewer = account.userId
    db.write {
      upsertAssets(listOf(RemoteAssetRow(RemoteId(5, 5), viewer, sha, "a.jpg", "image", "timeline", 1, 1, 1, 1)), viewer, 1, java.time.ZoneOffset.UTC)
    }
    val key = library.save("a.jpg", bytes)
    scan()
    val version = FileVersion(column(key, MediaColumns.SIZE)!!.toLong(), column(key, MediaColumns.DATE_MODIFIED)!!.toLong() * 1000, 1)
    assertEquals(bytes.size.toLong(), version.size)
    assertTrue(store.storeChecksum(key, version, sha))
    assertEquals(listOf("hashed"), rows().map { it.state })
    assertEquals(sha1(bytes), row("a.jpg").checksum)
  }
}
