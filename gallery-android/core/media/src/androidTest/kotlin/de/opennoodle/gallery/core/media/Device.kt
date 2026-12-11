package de.opennoodle.gallery.core.media

import android.app.UiAutomation
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.MediaSource
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.DeviceStore
import de.opennoodle.gallery.core.device.DeviceScanner
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId

const val TAG = "GalleryDevice"

/** Everything the tests make lies here. The camera folder, so that it is hashed without being chosen. */
const val FOLDER = "DCIM/Camera/"
const val PRIMARY = "external_primary"

data class Row(val row: Long, val volume: String, val id: Long, val album: String, val name: String, val state: String, val checksum: String?, val available: Boolean, val size: Long, val style: String)

/** A real phone: its media store, the real database, files of this app and of the shell, which is another app's. */
class Device(val dir: File = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "index")) {
  val context = InstrumentationRegistry.getInstrumentation().targetContext!!
  private val automation: UiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
  val source = AndroidMediaSource(context)
  val originals = AndroidOriginals(context)
  val events = AndroidMediaEvents(context)
  lateinit var db: CoreDatabase
  lateinit var store: DeviceStore
  val account = AccountKey(RemoteId(1, 1), "here")

  suspend fun open(fresh: Boolean = true) {
    if (fresh) dir.deleteRecursively()
    dir.mkdirs()
    db = CoreDatabase.open(BundledSQLiteDriver(), File(dir, "core.sqlite").path)
    store = DeviceStore(db) { ZoneId.systemDefault() }
  }

  /** Where the shell of every version of Android can read. Not there while the media provider starts again. */
  @Suppress("DEPRECATION")
  val shared: File by lazy { context.externalMediaDirs.first() }

  fun shell(command: String): String =
    ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes().decodeToString().trim() }

  /** With pipes, quotes and redirections, which [shell] does not know. */
  fun script(text: String): String {
    val file = File(shared, "script.sh").apply { writeText(text) }
    return shell("sh ${file.path}")
  }

  // This app's files

  fun add(name: String, bytes: ByteArray, folder: String = FOLDER, volume: String = PRIMARY, mime: String = "image/jpeg", pending: Boolean = false): Uri {
    val collection = if (mime.startsWith("video")) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
    val uri = context.contentResolver.insert(
      collection,
      ContentValues().apply {
        put(MediaColumns.DISPLAY_NAME, name)
        put(MediaColumns.RELATIVE_PATH, folder)
        put(MediaColumns.MIME_TYPE, mime)
        put(MediaColumns.IS_PENDING, 1)
      },
    )!!
    context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
    if (!pending) set(uri, MediaColumns.IS_PENDING to 0)
    return uri
  }

  /** As another app does it: the file, then a scan of it. */
  fun place(bytes: ByteArray, path: String) {
    val staged = File(shared, "staged").apply { writeBytes(bytes) }
    script("mkdir -p /sdcard/${path.substringBeforeLast('/')}; cp ${staged.path} /sdcard/$path; ${scanned(path)}")
  }

  fun scanned(path: String) = "content call --uri content://media --method scan_file --arg /storage/emulated/0/$path"

  fun set(uri: Uri, vararg values: Pair<String, Any>) {
    val set = ContentValues().apply { values.forEach { (key, value) -> if (value is Int) put(key, value) else put(key, value as String) } }
    check(context.contentResolver.update(uri, set, null, null) == 1) { "$uri $set" }
  }

  fun write(uri: Uri, bytes: ByteArray) = context.contentResolver.openFileDescriptor(uri, "rwt")!!.use { file ->
    java.io.FileOutputStream(file.fileDescriptor).use { it.write(bytes) }
  }

  fun delete(uri: Uri) = check(context.contentResolver.delete(uri, null, null) == 1)
  fun id(uri: Uri) = ContentUris.parseId(uri)

  /** Removes what the tests made, whoever owns it. */
  fun clean() {
    script("rm -rf /sdcard/DCIM/* /sdcard/Pictures/* /sdcard/Download/*; for v in /storage/*-*; do rm -rf \$v/DCIM; done; content delete --uri content://media/external/file --where \"media_type IN (1,3)\"")
  }

  // The index

  private var scanners = HashMap<MediaSource, DeviceScanner>()

  suspend fun scan(source: MediaSource = this.source) = scanners.getOrPut(source) { DeviceScanner(source, store) }.scan()

  suspend fun rows(): List<Row> = db.read {
    query(
      "SELECT d.row_key, d.volume, d.media_id, a.name, d.name, d.state, lower(hex(d.checksum)), d.available, d.size, d.playback_style " +
        "FROM device_asset d JOIN device_album a USING (album_key) ORDER BY d.name",
    ) { Row(it.long(0), it.text(1), it.long(2), it.text(3), it.text(4), it.text(5), it.textOrNull(6)?.ifEmpty { null }, it.boolean(7), it.long(8), it.text(9)) }
  }

  suspend fun names() = rows().filter { it.available }.map { it.name }
  suspend fun row(name: String) = rows().single { it.name == name }

  suspend fun until(what: String, limit: Long = 30_000, condition: suspend () -> Boolean): Long {
    val from = System.nanoTime()
    try {
      withTimeout(limit) { while (!condition()) delay(20) }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
      throw AssertionError("not within $limit ms: $what", e)
    }
    return (System.nanoTime() - from) / 1_000_000
  }

  companion object {
    fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

    fun log(text: String) = Log.i(TAG, text)

    /** A JPEG that decodes, with [marker] behind its end. */
    fun jpeg(marker: String, size: Int = 8): ByteArray {
      val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
      bitmap.eraseColor(marker.hashCode() or (0xff shl 24))
      val out = java.io.ByteArrayOutputStream()
      bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
      bitmap.recycle()
      return out.toByteArray() + marker.toByteArray()
    }
  }
}

fun device(fresh: Boolean = true, block: suspend Device.() -> Unit) = runBlocking {
  val device = Device()
  device.open(fresh)
  try {
    device.block()
  } finally {
    device.db.close()
  }
}
