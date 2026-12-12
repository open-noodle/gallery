package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.Checkpoint
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceFile
import de.opennoodle.gallery.core.api.DeviceIndexStore
import de.opennoodle.gallery.core.api.HashJob
import de.opennoodle.gallery.core.api.HashResult
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.Pass
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.DeviceStore
import de.opennoodle.gallery.core.db.openTestDatabase
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.security.MessageDigest
import java.time.ZoneId
import kotlin.coroutines.CoroutineContext
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** A row of the index, by what it says. */
data class Indexed(
  val row: Long, val volume: String, val version: String, val id: Long, val folder: String, val name: String, val state: String,
  val checksum: String?, val previous: String?, val available: Boolean, val size: Long, val modified: Long, val favorite: Boolean,
)

class Died : RuntimeException("the process died")

/** The process dies at one write: before it, or after it was committed and before anyone heard of it. */
class Mortal(private val store: DeviceIndexStore) : DeviceIndexStore by store {
  var writes = 0
  var dieAt = -1
  var committed = false

  private suspend fun write(block: suspend () -> Unit) {
    val die = writes++ == dieAt
    if (die && !committed) throw Died()
    block()
    if (die) throw Died()
  }

  override suspend fun put(volume: String, version: String, files: List<DeviceFile>, pass: Pass?) =
    write { store.put(volume, version, files, pass) }

  override suspend fun finish(volume: String, checkpoint: Checkpoint, visible: LongArray, access: MediaAccess) =
    write { store.finish(volume, checkpoint, visible, access) }

  override suspend fun storeHashes(results: List<Pair<HashJob, HashResult>>) = write { store.storeHashes(results) }
}

class Rig(private val path: String, private val context: CoroutineContext = Dispatchers.IO) {
  val phone = Phone()
  lateinit var db: CoreDatabase
  lateinit var store: DeviceStore
  lateinit var mortal: Mortal
  val account = AccountKey(RemoteId(1, 1), "here")
  var page = 3
  var zone: ZoneId = ZoneId.of("UTC")
  val progress = ArrayList<Pair<String, Int>>()

  suspend fun open() {
    db = openTestDatabase(path, context)
    store = DeviceStore(db) { zone }
    mortal = Mortal(store)
  }

  /** Everything in memory is lost. */
  suspend fun restart() {
    db.close()
    open()
  }

  private var scanner: DeviceScanner? = null
  private var scannerOf: Mortal? = null

  fun scanner(): DeviceScanner {
    if (scannerOf !== mortal) scanner = null
    scannerOf = mortal
    return scanner ?: DeviceScanner(phone, mortal, page) { volume, seen -> progress += volume to seen }.also { scanner = it }
  }

  suspend fun scan(): ScanResult = scanner().scan()

  suspend fun scanned(): ScanResult = scan().also { check(it.isComplete) { "$it" } }

  suspend fun index(): List<Indexed> = db.read {
    query(
      "SELECT d.row_key, d.volume, d.store_version, d.media_id, a.name, d.name, d.state, hex(d.checksum), hex(d.previous_checksum), " +
        "d.available, d.size, d.modified_at, d.is_favorite, a.volume FROM device_asset d JOIN device_album a USING (album_key) ORDER BY d.row_key",
    ) {
      check(it.text(1) == it.text(13)) { "a file in an album of another volume" }
      Indexed(
        it.long(0), it.text(1), it.text(2), it.long(3), it.text(4), it.text(5), it.text(6), it.textOrNull(7)?.ifEmpty { null },
        it.textOrNull(8)?.ifEmpty { null }, it.boolean(9), it.long(10), it.long(11), it.boolean(12),
      )
    }
  }

  suspend fun row(name: String) = index().single { it.name == name }
  suspend fun names() = index().filter { it.available }.map { it.name }.sorted()
  suspend fun unavailable() = index().filterNot { it.available }.map { it.name }.sorted()

  /** As the hasher does, without its rules. */
  suspend fun hashAll() {
    for (job in store.hashQueue(account, 0, 10_000, emptySet())) {
      val file = phone.volumes.getValue(job.key.volume).files.single { it.id == job.key.id }
      store.storeHashes(listOf(job to HashResult.Hashed(sha1(file.content))))
    }
  }

  suspend fun choose(folder: String, selection: AlbumSelection, volume: String = Phone.PRIMARY) =
    store.choose(account, mapOf(DeviceAlbumId(volume, Phone.bucket(folder)) to selection))

  companion object {
    fun sha1(text: String): ByteArray = MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
    fun hex(text: String) = sha1(text).joinToString("") { "%02X".format(it) }
  }
}

/** Longer than anything takes, however busy the machine is: to be at its end is to have failed. In milliseconds. */
const val LONG = 120_000L
const val LONGEST = 5 * LONG

/** On one thread and a clock of its own. Nothing may be hashed: that has threads of its own, too. */
@OptIn(ExperimentalPathApi::class, ExperimentalCoroutinesApi::class)
fun timed(block: suspend TestScope.(Rig) -> Unit) {
  val dir = Files.createTempDirectory("core-device")
  try {
    runTest {
      val rig = Rig(dir.resolve("core.sqlite").toString(), StandardTestDispatcher(testScheduler))
      rig.open()
      block(rig)
      rig.db.close()
    }
  } finally {
    dir.deleteRecursively()
  }
}

@OptIn(ExperimentalPathApi::class)
fun rig(block: suspend Rig.() -> Unit) = runBlocking {
  val dir = Files.createTempDirectory("core-device")
  try {
    val rig = Rig(dir.resolve("core.sqlite").toString())
    rig.open()
    try {
      withTimeout(LONGEST) { rig.block() }
    } finally {
      rig.db.close()
    }
  } finally {
    dir.deleteRecursively()
  }
}
