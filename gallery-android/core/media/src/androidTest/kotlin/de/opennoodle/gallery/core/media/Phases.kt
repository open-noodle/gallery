package de.opennoodle.gallery.core.media

import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.OriginalsNotAllowedException
import de.opennoodle.gallery.core.device.DeviceHasher
import de.opennoodle.gallery.core.device.DeviceScanner
import de.opennoodle.gallery.core.media.Device.Companion.jpeg
import de.opennoodle.gallery.core.media.Device.Companion.sha1
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicInteger

/**
 * One story in several processes: between the phases tools/device-index.sh takes permissions away (which kills the process),
 * reboots, or the process kills itself. Each phase goes on with the database of the one before. Run by the script only.
 */
@RunWith(AndroidJUnit4::class)
class Phases {
  private val phase = InstrumentationRegistry.getArguments().getString("phase")

  private fun phase(name: String, fresh: Boolean = false, block: suspend Device.() -> Unit) {
    assumeTrue("not phase $name", phase == name)
    Device.log("phase $name begins")
    device(fresh, block)
  }

  private suspend fun Device.hashed(originals: DeviceOriginals = this.originals) = coroutineScope {
    val job = launch(Dispatchers.Default) { DeviceHasher(store, originals, MutableStateFlow(4)).run(account) }
    until("all are hashed", 600_000) { store.hashCounts(account).first().let { it.waiting == 0 && it.rechecking == 0 } }
    job.cancelAndJoin()
  }

  // Permission

  private val others = listOf("a.jpg", "b.jpg", "c.jpg")

  @Test
  fun access1Full() = phase("full", fresh = true) {
    clean()
    for (name in others) place(jpeg(name), "DCIM/Camera/$name")
    add("own.jpg", jpeg("own"))
    until("all are indexed") { scan().isComplete && names() == others + "own.jpg" }
    hashed()
  }

  @Test
  fun access2Partial() = phase("partial") {
    assertEquals(MediaAccess.Partial, source.access().media)
    val before = rows()
    assertTrue(scan().isComplete)
    // Nothing was picked. What this app made itself is always visible to it.
    assertEquals(listOf("own.jpg"), names())
    assertEquals(before, rows().map { it.copy(available = true) })
    add("new.jpg", jpeg("new"))
    place(jpeg("invisible"), "DCIM/Camera/invisible.jpg")
    assertTrue(scan().isComplete)
    assertEquals(listOf("new.jpg", "own.jpg"), names())
  }

  @Test
  fun access3None() = phase("none") {
    assertEquals(MediaAccess.None, source.access().media)
    val before = rows()
    assertTrue(!scan().isComplete)
    assertEquals(before, rows())
  }

  @Test
  fun access4FullAgain() = phase("again") {
    val before = rows()
    assertTrue(scan().isComplete)
    assertEquals((others + "own.jpg" + "new.jpg" + "invisible.jpg").sorted(), names())
    assertEquals(before.map { it.copy(available = true) }, rows().filter { it.name != "invisible.jpg" })
    hashed()
    for (row in rows()) assertEquals(row.name, sha1(jpeg(if (row.name in others) row.name else row.name.removeSuffix(".jpg"))), row.checksum)
  }

  @Test
  fun access5NoLocation() = phase("nolocation") {
    assertEquals(false, source.access().originals)
    place(jpeg("located"), "DCIM/Camera/located.jpg")
    until("it is indexed") { scan().isComplete && "located.jpg" in names() }
    val key = key("located.jpg")
    val refused = runCatching { originals.open(key, DeviceFileType.Image).close() }.exceptionOrNull()
    assertTrue("$refused", refused is OriginalsNotAllowedException)
    val hasher = DeviceHasher(store, originals, MutableStateFlow(4))
    withTimeout(10_000) { hasher.run(account) }
    assertEquals(HashPhase.NeedsMediaLocation, hasher.phase.value)
    assertEquals(emptyMap<Any, Int>(), store.hashCounts(account).first().failed)
    assertEquals(null, row("located.jpg").checksum)
  }

  // Death

  private fun die() {
    Process.killProcess(Process.myPid())
    Thread.sleep(10_000)
  }

  private val count get() = InstrumentationRegistry.getArguments().getString("count", "2000").toInt()

  @Test
  fun death1Make() = phase("make", fresh = true) {
    clean()
    make(count)
  }

  @Test
  fun death2MidScan() = phase("midscan", fresh = true) {
    val scans = AtomicInteger()
    DeviceScanner(source, store, page = 200, onProgress = { _, seen -> if (seen >= 800 && scans.getAndIncrement() == 0) die() }).scan()
    throw AssertionError("it lives")
  }

  @Test
  fun death3MidHash() = phase("midhash") {
    val indexed = rows().size
    Device.log("rows after a death in the scan: $indexed")
    assertTrue("$indexed", indexed in 600..1_000)
    assertEquals(null, store.checkpoint(PRIMARY))
    assertNotEquals(null, store.pass(PRIMARY))
    val seen = ArrayList<Int>()
    assertTrue(DeviceScanner(source, store, page = 200, onProgress = { _, it -> seen += it }).scan().isComplete)
    assertEquals(count, names().size)
    // It went on and did not start over.
    assertTrue("$seen", seen.max() <= count - indexed)
    val read = AtomicInteger()
    hashed { key, type -> originals.open(key, type).also { if (read.incrementAndGet() == 500) die() } }
    throw AssertionError("it lives")
  }

  @Test
  fun death4Rest() = phase("rest") {
    val done = rows().count { it.state == "hashed" }
    Device.log("hashed before a death in the hasher: $done of 500")
    assertTrue("$done", done in 400..500)
    val read = AtomicInteger()
    hashed { key, type -> originals.open(key, type).also { read.incrementAndGet() } }
    assertEquals(count - done, read.get())
    check()
  }

  /** After a reboot. */
  @Test
  fun death5Reboot() = phase("reboot") {
    val before = rows()
    val read = AtomicInteger()
    assertTrue(scan().isComplete)
    assertEquals(before, rows())
    hashed { key, type -> originals.open(key, type).also { read.incrementAndGet() } }
    assertEquals(0, read.get())
    check()
  }

  /** The store was rebuilt (`pm clear` of the media provider). Nothing is hashed again. */
  @Test
  fun death6Rebuilt() = phase("rebuilt") {
    val before = rows()
    val version = store.checkpoint(PRIMARY)!!.version
    until("the store has everything again", 300_000) { runCatching { source.ids(PRIMARY).size }.getOrNull() == count }
    assertNotEquals(version, source.head(PRIMARY).version)
    // An id of before is another file now, or none. It is never read as the one it was.
    for (row in before.take(50)) {
      val read = runCatching { originals.open(DeviceKey(PRIMARY, version, row.id), DeviceFileType.Image).close() }
      assertTrue("${row.name} $read", read.exceptionOrNull() is FileNotFoundException)
    }
    assertTrue(scan().isComplete)
    // Android 16 may give them back their ids, which nothing here relies on.
    Device.log("ids after the rebuild: ${rows().count { row -> before.none { it.id == row.id && it.name == row.name } }} of $count are new")
    assertEquals(before.map { it.copy(id = 0) }, rows().map { it.copy(id = 0) })
  }

  private suspend fun Device.check() {
    val rows = rows()
    assertEquals(count, rows.size)
    for (row in rows.filterIndexed { i, _ -> i % 50 == 0 }) assertEquals(row.name, sha1(content(row.name)), row.checksum)
  }

  // Numbers

  @Test
  fun numbers() = phase("numbers", fresh = true) {
    assertEquals(count, source.ids(PRIMARY).size)
    lap("first scan of $count") { assertTrue(scan().isComplete) }
    lap("nothing changed") { assertTrue(scan().isComplete) }
    lap("nothing changed, a new process") { assertTrue(DeviceScanner(source, store).scan().isComplete) }
    val uri = add("new.jpg", jpeg("new"))
    lap("one new photo") { assertTrue(scan().isComplete) }
    delete(uri)
    lap("one deleted") { assertTrue(scan().isComplete) }
    lap("hash all, ${count * SIZE / 1_000_000} MB") { hashed() }
    val runtime = Runtime.getRuntime()
    Device.log("java heap used: ${(runtime.totalMemory() - runtime.freeMemory()) / 1_048_576} MB of ${runtime.maxMemory() / 1_048_576}")
  }

  private suspend fun lap(what: String, block: suspend () -> Unit) {
    val from = System.nanoTime()
    block()
    Device.log("$what: ${(System.nanoTime() - from) / 1_000_000} ms")
  }

  private fun content(name: String): ByteArray = jpeg.copyOf(SIZE).also { name.padEnd(40).toByteArray().copyInto(it, SIZE - 40) }
  private val jpeg by lazy { jpeg("", 16) }

  /** Through the shell and one scan: inserting them one by one takes a quarter of an hour. */
  private suspend fun Device.make(count: Int) {
    val base = File(shared, "base").apply { writeBytes(jpeg.copyOf(SIZE - 40)) }
    val camera = "/sdcard/DCIM/Camera"
    script(
      "mkdir -p $camera; i=0; while [ \$i -lt $count ]; do n=IMG_\$i.jpg; cp ${base.path} $camera/\$n; printf '%-40s' \$n >> $camera/\$n; i=\$((i+1)); done; " +
        "content call --uri content://media --method scan_volume --arg external_primary",
    )
    until("the store has them", 900_000) { source.ids(PRIMARY).size == count }
  }

  private suspend fun Device.key(name: String) = db.read {
    single("SELECT volume, store_version, media_id FROM device_asset WHERE name = ?1", name) { DeviceKey(it.text(0), it.text(1), it.long(2)) }!!
  }

  private companion object {
    const val SIZE = 20_000
  }
}
