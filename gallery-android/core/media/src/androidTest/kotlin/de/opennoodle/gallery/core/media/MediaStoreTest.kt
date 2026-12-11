package de.opennoodle.gallery.core.media

import android.content.ContentValues
import android.media.ExifInterface
import android.os.Build
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.DeviceSignals
import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.device.DeviceHasher
import de.opennoodle.gallery.core.device.DeviceIndex
import de.opennoodle.gallery.core.media.Device.Companion.jpeg
import de.opennoodle.gallery.core.media.Device.Companion.sha1
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException

/** The media store as it really is, with everything granted (tools/device-index.sh). */
@RunWith(AndroidJUnit4::class)
class MediaStoreTest {
  private fun phone(block: suspend Device.() -> Unit) = device {
    assumeTrue("needs full access", source.access().let { it.media == MediaAccess.Full && it.originals })
    clean()
    block()
  }

  @Test
  fun everyKindOfChangeIsFoundAndNothingElse() = phone {
    val names = listOf("edited.jpg", "renamed.jpg", "moved.jpg", "favorite.jpg", "trashed.jpg", "deleted.jpg", "same.jpg")
    val uris = names.associateWith { add(it, jpeg(it)) }
    val pending = add("pending.jpg", jpeg("pending"), pending = true)
    add("video.mp4", ByteArray(100), mime = "video/mp4")
    note()
    assertTrue(scan().isComplete)
    assertEquals((names + "video.mp4").sorted(), names())
    hash()
    val before = rows().associateBy { it.id }
    Thread.sleep(1_100)
    write(uris.getValue("edited.jpg"), jpeg("other bytes"))
    set(uris.getValue("renamed.jpg"), MediaColumns.DISPLAY_NAME to "new name.jpg")
    set(uris.getValue("moved.jpg"), MediaColumns.RELATIVE_PATH to "Pictures/Other/")
    set(uris.getValue("favorite.jpg"), MediaColumns.IS_FAVORITE to 1)
    set(uris.getValue("trashed.jpg"), MediaColumns.IS_TRASHED to 1)
    delete(uris.getValue("deleted.jpg"))
    set(pending, MediaColumns.IS_PENDING to 0)
    assertTrue(scan().isComplete)
    assertEquals(listOf("edited.jpg", "favorite.jpg", "moved.jpg", "new name.jpg", "pending.jpg", "same.jpg", "video.mp4"), names())
    for (row in rows().filter { it.id in before }) {
      val was = before.getValue(row.id)
      assertEquals(row.name, was.row, row.row)
      assertEquals(row.name, if (row.name == "edited.jpg") null else was.checksum, row.checksum)
    }
    assertEquals("Other", row("moved.jpg").album)
    assertEquals("pending", row("edited.jpg").state)
    set(uris.getValue("trashed.jpg"), MediaColumns.IS_TRASHED to 0)
    assertTrue(scan().isComplete)
    assertTrue("trashed.jpg" in names())
    hash()
    assertEquals(sha1(jpeg("other bytes")), row("edited.jpg").checksum)
  }

  @Test
  fun filesOfOtherAppsAreFound() = phone {
    place(jpeg("from the shell"), "DCIM/Camera/shell.jpg")
    until("the copied file is indexed") { scan().isComplete && names() == listOf("shell.jpg") }
    script("mkdir -p /sdcard/Pictures/Moved; mv /sdcard/DCIM/Camera/shell.jpg /sdcard/Pictures/Moved/shell.jpg")
    val row = row("shell.jpg")
    until("the move is seen") { scan().isComplete && rows().singleOrNull()?.album == "Moved" }
    // Where the store keeps the row, so do we.
    if (row("shell.jpg").id == row.id) assertEquals(row.row, row("shell.jpg").row)
    script("rm /sdcard/Pictures/Moved/shell.jpg")
    until("the deletion is seen") { scan().isComplete && names().isEmpty() }
  }

  @Test
  fun aHashIsOfTheBytesOnTheDiskLocationIncluded() = phone {
    val staged = File(shared, "gps").apply { writeBytes(jpeg("gps", 64)) }
    ExifInterface(staged.path).apply {
      setAttribute(ExifInterface.TAG_GPS_LATITUDE, "52/1,31/1,12/1")
      setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
      setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "13/1,24/1,18/1")
      setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
      saveAttributes()
    }
    val bytes = staged.readBytes()
    place(bytes, "DCIM/Camera/gps.jpg")
    until("indexed") { scan().isComplete && names() == listOf("gps.jpg") && row("gps.jpg").size == bytes.size.toLong() }
    val key = key("gps.jpg")
    originals.open(key, DeviceFileType.Image).use { assertArrayEquals(bytes, it.input.readBytes()) }
    // That it makes a difference here: what everyone else gets is not the file.
    val plain = context.contentResolver.openInputStream(
      android.content.ContentUris.withAppendedId(android.provider.MediaStore.Images.Media.getContentUri(PRIMARY), key.id),
    )!!.use { it.readBytes() }
    Device.log("redacted without setRequireOriginal: ${!plain.contentEquals(bytes)}")
    hash()
    assertEquals(sha1(bytes), row("gps.jpg").checksum)
  }

  @Test
  fun aVideoIsReadAsItIsAndAMissingFileIsMissing() = phone {
    val bytes = ByteArray(200_000) { (it * 31).toByte() }
    val video = add("video.mp4", bytes, mime = "video/mp4")
    assertTrue(scan().isComplete)
    val key = key("video.mp4")
    originals.open(key, DeviceFileType.Video).use { assertArrayEquals(bytes, it.input.readBytes()) }
    delete(video)
    assertTrue(runCatching { originals.open(key, DeviceFileType.Video).close() }.exceptionOrNull() is FileNotFoundException)
    assertTrue(runCatching { originals.open(key.copy(volume = "dead-beef"), DeviceFileType.Video).close() }.exceptionOrNull() is FileNotFoundException)
  }

  @Test
  fun anEditWithinTheSecondWhileItIsReadShowsInTheFilesOwnTimes() = phone {
    val uri = add("a.jpg", jpeg("aaaa"))
    assertTrue(scan().isComplete)
    var before: FileStat? = null
    var after: FileStat? = null
    originals.open(key("a.jpg"), DeviceFileType.Image).use {
      before = it.stat()
      it.input.readBytes()
      write(uri, jpeg("bbbb"))
      after = it.stat()
    }
    assertEquals(before!!.size, after!!.size)
    assertNotEquals(before, after)
  }

  @Test
  fun aFailedHashSaysWhy() = phone {
    add("a.jpg", jpeg("a"))
    assertTrue(scan().isComplete)
    // The row of a file that is not there: the index is made to believe it.
    script("rm /sdcard/DCIM/Camera/a.jpg")
    coroutineScope {
      val job = launch(Dispatchers.Default) { DeviceHasher(store, originals, MutableStateFlow(4)).run(account) }
      until("it failed") { store.hashCounts(account).first().failed.isNotEmpty() }
      job.cancelAndJoin()
    }
    assertEquals(mapOf(de.opennoodle.gallery.core.api.HashFailure.NotOnDevice to 1), store.hashCounts(account).first().failed)
  }

  @Test
  fun stylesAreWhatTheStoreOrTheBytesSay() = phone {
    val gif = android.util.Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", 0)
    add("a.gif", gif, mime = "image/gif")
    add("a.jpg", jpeg("a"))
    val vp8x = "RIFF".toByteArray() + byteArrayOf(30, 0, 0, 0) + "WEBPVP8X".toByteArray() + byteArrayOf(10, 0, 0, 0, 2) + ByteArray(15)
    add("a.webp", vp8x, mime = "image/webp")
    add("a.mp4", ByteArray(50), mime = "video/mp4")
    assertTrue(scan().isComplete)
    val styles = rows().associate { it.name to it.style }
    assertEquals(listOf("imageAnimated", "image", "video"), listOf(styles["a.gif"], styles["a.jpg"], styles["a.mp4"]))
    assertTrue("${styles["a.webp"]}", styles["a.webp"] in setOf("image", "imageAnimated"))
    Device.log("styles on ${Build.VERSION.SDK_INT}: $styles")
  }

  private class Signals(events: AndroidMediaEvents) : DeviceSignals {
    override val foreground = MutableStateFlow(false)
    override val resumes = MutableSharedFlow<Unit>()
    override val changes = events.changes
    override val screenOn = events.screenOn
  }

  private fun running(block: suspend Device.(DeviceIndex, Signals) -> Unit) = phone {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val signals = Signals(events)
    val index = DeviceIndex(scope, source, store, originals, MutableStateFlow(SessionState.Active(Session(account, 1))), signals, onProblem = { what, e -> Device.log("$what $e") })
    index.start()
    signals.foreground.value = true
    until("the first look") { index.index.value.phase == IndexPhase.UpToDate }
    try {
      block(index, signals)
    } finally {
      scope.coroutineContext.job.cancelAndJoin()
    }
  }

  @Test
  fun aPhotoTakenWithTheAppOpenIsThereWithinTwoSeconds() = running { index, signals ->
    val taken = ArrayList<Long>()
    for (i in 1..10) {
      add("$i.jpg", jpeg("$i"))
      taken += until("photo $i", 2_000) { "$i.jpg" in names() }
    }
    for (i in 11..15) {
      place(jpeg("$i"), "DCIM/Camera/$i.jpg")
      taken += until("photo $i of another app", 2_000) { "$i.jpg" in names() }
    }
    Device.log("new photo indexed after ms: ${taken.sorted()}")
    until("hashed") { rows().all { it.state == "hashed" } }
    signals.foreground.value = false
    Thread.sleep(300)
    add("away.jpg", jpeg("away"))
    Thread.sleep(1_000)
    assertTrue("away.jpg" !in names())
    signals.foreground.value = true
    Device.log("after returning: ${until("the photo taken while away", 2_000) { "away.jpg" in names() }} ms")
    assertEquals(16, index.albums(account).first().single { it.isCamera }.count)
  }

  @Test
  fun aPhotoIsDeletedAndEditedElsewhereWhileTheAppIsOpen() = running { _, _ ->
    val uri = add("a.jpg", jpeg("a"))
    until("hashed") { rows().singleOrNull()?.checksum == sha1(jpeg("a")) }
    Thread.sleep(1_100)
    write(uri, jpeg("b"))
    until("the edit is hashed") { rows().single().checksum == sha1(jpeg("b")) }
    script("rm /sdcard/DCIM/Camera/a.jpg")
    until("it is gone") { rows().isEmpty() }
  }

  @Test
  fun aCardThatIsTakenOutKeepsItsFiles() = running { index, _ ->
    val card = source.volumes().firstOrNull { it != PRIMARY }
    assumeTrue("no card: sm set-virtual-disk true", card != null)
    add("phone.jpg", jpeg("phone"))
    add("card.jpg", jpeg("card"), volume = card!!)
    until("both are hashed") { rows().size == 2 && rows().all { it.state == "hashed" } }
    val before = rows()
    val disk = shell("sm list-volumes public").lineSequence().first { it.startsWith("public:") }.substringBefore(' ')
    shell("sm unmount $disk")
    until("it is missing") { index.index.value.missingVolumes == setOf(card) }
    assertEquals(before, rows())
    assertEquals(listOf(false), index.albums(account).first().filter { it.id.volume == card }.map { it.mounted })
    shell("sm mount $disk")
    until("it is back", 60_000) { index.index.value.let { it.missingVolumes.isEmpty() && it.phase == IndexPhase.UpToDate } }
    until("nothing has changed") { rows() == before }
  }

  /** Neither a photo nor a video, and visible: it is this app's. */
  private fun Device.note() = context.contentResolver.insert(
    MediaStore.Files.getContentUri(PRIMARY),
    ContentValues().apply {
      put(MediaColumns.DISPLAY_NAME, "note ${System.nanoTime()}.txt")
      put(MediaColumns.RELATIVE_PATH, "Documents/")
      put(MediaColumns.MIME_TYPE, "text/plain")
    },
  )!!.let { uri -> context.contentResolver.openOutputStream(uri)!!.use { it.write(1) } }

  private suspend fun Device.key(name: String) = db.read {
    single("SELECT volume, store_version, media_id FROM device_asset WHERE name = ?1", name) { DeviceKey(it.text(0), it.text(1), it.long(2)) }!!
  }

  private suspend fun Device.hash() = coroutineScope {
    val job = launch(Dispatchers.Default) { DeviceHasher(store, originals, MutableStateFlow(4)).run(account) }
    until("all are hashed") { store.hashCounts(account).first().let { it.waiting == 0 && it.rechecking == 0 } }
    job.cancelAndJoin()
  }
}
