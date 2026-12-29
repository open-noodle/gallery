package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceIndexStore
import de.opennoodle.gallery.core.api.HashCounts
import de.opennoodle.gallery.core.api.HashFailure
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.device.Rig.Companion.hex
import de.opennoodle.gallery.core.model.AccountKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** 4.5, hash: which bytes, when, and what a failure does. Real database, real threads. */
@OptIn(ExperimentalCoroutinesApi::class)
class HasherTest {
  private class Hashing(val rig: Rig, val hasher: DeviceHasher, val parallel: MutableStateFlow<Int>, private val told: AtomicInteger) {
    @Volatile var now = 0L
    val outdated = CopyOnWriteArrayList<Long>()
    lateinit var job: Job

    /** And the hasher has heard of it. */
    suspend fun scanned() {
      val before = told.get()
      rig.scanned()
      withTimeout(LONG) { while (told.get() == before) delay(5) }
    }

    /** Nothing is being read and nothing waits. */
    suspend fun settled(counts: (HashCounts) -> Boolean) {
      withTimeout(LONG) { rig.store.hashCounts(rig.account).first(counts) }
    }
  }

  /** Counts what the hasher has been told of. */
  private class Told(private val store: DeviceIndexStore) : DeviceIndexStore by store {
    val times = AtomicInteger()

    override fun hashCounts(account: AccountKey) = flow {
      store.hashCounts(account).collect {
        emit(it)
        times.incrementAndGet()
      }
    }
  }

  private fun hashing(
    stall: kotlin.time.Duration = LONG.milliseconds, context: CoroutineContext = Dispatchers.Default,
    prepare: suspend Rig.() -> Unit, block: suspend Hashing.() -> Unit,
  ) = rig {
    prepare()
    scanned()
    val parallel = MutableStateFlow(4)
    val told = Told(store)
    lateinit var hashing: Hashing
    val hasher = DeviceHasher(told, phone, parallel, { hashing.now }, stall = stall, onOutdated = { hashing.outdated += it.key.id })
    hashing = Hashing(this, hasher, parallel, told.times)
    coroutineScope {
      hashing.job = launch(context) { hasher.run(account) }
      try {
        hashing.block()
      } finally {
        hashing.job.cancel()
        // On a clock that stands still nothing else would end it.
        withContext(NonCancellable) { (context as? TestDispatcher)?.scheduler?.until { hashing.job.isCompleted } }
      }
    }
  }

  /** Lets the hasher work, on [this] clock that stands still meanwhile, until [condition]. */
  private suspend fun TestCoroutineScheduler.until(condition: suspend () -> Boolean) = withTimeout(LONG) {
    while (!condition()) {
      runCurrent()
      delay(5)
    }
  }

  private suspend fun Hashing.checksum(name: String) = rig.row(name).checksum

  @Test
  fun `every file of an album that shows is hashed, and new ones as they come`() = hashing(prepare = {
    for (i in 1..100) phone.add("$i.jpg")
    phone.add("elsewhere.jpg", "Pictures/Other/")
  }) {
    settled { it.hashed == 100 }
    assertTrue(rig.index().filter { it.name != "elsewhere.jpg" }.all { it.checksum == hex("bytes of ${it.name}") })
    assertNull(checksum("elsewhere.jpg"))
    hasher.phase.first { it == HashPhase.UpToDate }
    rig.phone.add("new.jpg")
    rig.scanned()
    settled { it.hashed == 101 }
    rig.choose("Pictures/Other/", AlbumSelection.Selected)
    settled { it.hashed == 102 }
  }

  @Test
  fun `the newest come first, four at a time, one with the screen off`() {
    val running = AtomicInteger()
    val most = AtomicInteger()
    val order = java.util.Collections.synchronizedList(ArrayList<String>())
    val gate = CountDownLatch(1)
    hashing(prepare = {
      for (i in 10..50) {
        phone.now++
        phone.add("$i.jpg")
        phone.faults["$i.jpg"] = { file ->
          order += file.name
          most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
          gate.await()
          object : InputStream() {
            override fun read() = -1
            override fun read(b: ByteArray) = -1.also { running.decrementAndGet() }
          }
        }
      }
    }) {
      while (order.size < 4) delay(5)
      delay(50)
      assertEquals(4, order.size)
      assertEquals(setOf("50.jpg", "49.jpg", "48.jpg", "47.jpg"), order.toSet())
      // Taken now, with the first four still being read: they are hashed next.
      rig.phone.now++
      rig.phone.add("99.jpg")
      rig.phone.faults["99.jpg"] = { order += it.name; null }
      scanned()
      parallel.value = 1
      most.set(0)
      gate.countDown()
      while (order.size < 10) delay(5)
      assertEquals("99.jpg", order[4])
      assertEquals(1, most.get())
    }
  }

  @Test
  fun `a file that changes while it is read gets no checksum, and is read again`() = hashing(prepare = {
    val file = phone.add("a.jpg", content = "first")
    var changes = 1
    // Same second, same size: only the file's own times show it.
    phone.onHashed = { if (it === file && changes-- > 0) phone.editWithinSecond(file, "other") }
  }) {
    settled { it.failed == mapOf(HashFailure.Changing to 1) }
    assertNull(checksum("a.jpg"))
    while (outdated.isEmpty()) delay(5)
    assertEquals(listOf(100L), outdated)
    now = 5_000
    rig.store.retryFailed()
    settled { it.hashed == 1 }
    assertEquals(hex("other"), checksum("a.jpg"))
  }

  @Test
  fun `bytes that end early are not a file`() = hashing(prepare = {
    phone.add("a.jpg")
    phone.faults["a.jpg"] = { "bytes".byteInputStream() }
  }) {
    settled { it.failed == mapOf(HashFailure.Changing to 1) }
    assertNull(checksum("a.jpg"))
  }

  @Test
  fun `a checksum is not given to a version the index has not got`() = hashing(prepare = {
    phone.add("a.jpg")
  }) {
    settled { it.hashed == 1 }
    val file = rig.phone.files.single()
    rig.phone.edit(file, "second")
    rig.scanned()
    settled { it.hashed == 1 }
    assertEquals(hex("second"), checksum("a.jpg"))
    assertEquals(hex("bytes of a.jpg"), rig.row("a.jpg").previous)
    // Edited, hashed and only then seen by a scan.
    rig.phone.edit(file, "third")
    rig.store.put(Phone.PRIMARY, "${Phone.PRIMARY}-1", listOf(rig.phone.row(file).copy(size = 3, generation = 50).settle()!!))
    settled { it.failed == mapOf(HashFailure.Changing to 1) }
    rig.scanned()
    settled { it.hashed == 1 }
    assertEquals(hex("third"), checksum("a.jpg"))
  }

  @Test
  fun `a media store that never agrees with the file does not keep it unhashed`() = hashing(prepare = {
    phone.add("a.jpg").size = 3
  }) {
    for (attempt in 1..3) {
      rig.store.hashCounts(rig.account).first { rig.failure("a.jpg")?.first == attempt }
      rig.db.write { execute("UPDATE device_hash_failure SET retry_at = 0") }
    }
    settled { it.hashed == 1 }
    assertEquals(hex("bytes of a.jpg"), checksum("a.jpg"))
  }

  @Test
  fun `one that cannot be read does not stop the others, waits longer each time, and is given up`() = hashing(prepare = {
    for (i in 1..9) phone.add("$i.jpg")
    phone.faults["5.jpg"] = Phone.broken
    phone.faults["6.jpg"] = { throw IllegalStateException("not even an IOException") }
  }) {
    settled { it.hashed == 7 && it.failed == mapOf(HashFailure.Unreadable to 2) }
    val waits = ArrayList<Long>()
    for (attempt in 1..5) {
      rig.store.hashCounts(rig.account).first { rig.failure("5.jpg")?.first == attempt }
      val (_, retryAt) = rig.failure("5.jpg")!!
      waits += (retryAt - now) / 1000
      assertEquals(if (attempt < 5) "pending" else "unreadable", rig.row("5.jpg").state)
      if (attempt < 5) {
        now = retryAt
        rig.store.setMounted(setOf())
        rig.store.setMounted(setOf(Phone.PRIMARY))
      }
    }
    assertEquals(listOf(5L, 20L, 80L, 320L, 1280L), waits)
    rig.phone.faults.clear()
    rig.store.retryFailed()
    settled { it.hashed == 9 }
  }

  /** All empty files have one checksum, and the server takes none of them. */
  @Test
  fun `an empty file gets no checksum, and is hashed once it has bytes`() = hashing(prepare = {
    phone.add("empty.jpg", content = "")
    phone.add("good.jpg")
  }) {
    settled { it.hashed == 1 && it.failed == mapOf(HashFailure.Unreadable to 1) }
    assertNull(checksum("empty.jpg"))
    rig.phone.edit(rig.phone.files.single { it.name == "empty.jpg" }, "bytes at last")
    rig.scanned()
    settled { it.hashed == 2 }
    assertEquals(hex("bytes at last"), checksum("empty.jpg"))
  }

  @Test
  fun `a failed file is tried again when its time has come, with nothing else happening`() = hashing(prepare = {
    phone.add("a.jpg")
    phone.faults["a.jpg"] = Phone.broken
  }) {
    settled { it.failed == mapOf(HashFailure.Unreadable to 1) }
    rig.phone.faults.clear()
    // Whatever that failure woke has looked again.
    delay(500)
    now = 5_000
    settled { it.hashed == 1 }
  }

  private suspend fun Rig.failure(name: String): Pair<Int, Long>? = db.read {
    single("SELECT attempts, retry_at FROM device_hash_failure f JOIN device_asset d USING (row_key) WHERE d.name = ?1", name) { it.int(0) to it.long(1) }
  }

  @Test
  fun `a file that is in a cloud is told apart from one that cannot be read`() = hashing(prepare = {
    phone.add("cloud.jpg")
    phone.faults["cloud.jpg"] = { throw java.io.FileNotFoundException() }
  }) {
    settled { it.failed == mapOf(HashFailure.NotOnDevice to 1) }
  }

  @Test
  fun `one that gives no bytes is left behind, the others go on, and stopping does not wait for it`() {
    val gate = CountDownLatch(1)
    val clock = TestCoroutineScheduler()
    hashing(stall = 30.seconds, context = StandardTestDispatcher(clock), prepare = {
      for (i in 1..9) phone.add("$i.jpg")
      phone.faults["9.jpg"] = {
        object : InputStream() {
          override fun read() = throw IOException()
          override fun read(b: ByteArray): Int {
            gate.await()
            return -1
          }
        }
      }
    }) {
      suspend fun counts() = rig.store.hashCounts(rig.account).first()
      // Everything but that one is read without any time passing.
      clock.until { rig.phone.opened == 9 }
      // They are written down together, and not at once.
      var passed = 0
      clock.until {
        if (counts().hashed < 8 && passed < 25_000) clock.advanceTimeBy(500).also { passed += 500 }
        counts().hashed == 8
      }
      assertEquals(emptyMap<HashFailure, Int>(), counts().failed)
      clock.advanceTimeBy(60_000)
      clock.until { counts().failed == mapOf(HashFailure.Stalled to 1) }
      job.cancel()
      clock.until { job.isCompleted }
      gate.countDown()
    }
  }

  @Test
  fun `a slow file is not a stuck one`() {
    val clock = TestCoroutineScheduler()
    val bytes = Semaphore(0)
    val asked = AtomicInteger()
    hashing(stall = 30.seconds, context = StandardTestDispatcher(clock), prepare = {
      phone.add("a.jpg", content = "slow!")
      phone.faults["a.jpg"] = { file ->
        val content = file.content.toByteArray().iterator()
        object : InputStream() {
          override fun read() = throw IOException()
          override fun read(b: ByteArray): Int {
            asked.incrementAndGet()
            bytes.acquire()
            if (!content.hasNext()) return -1
            b[0] = content.next()
            return 1
          }
        }
      }
    }) {
      for (i in 1..5) {
        clock.until { asked.get() == i }
        bytes.release()
        clock.until { asked.get() == i + 1 }
        // Two minutes and a half in all, and a byte in every half minute.
        clock.advanceTimeBy(30_000)
        clock.runCurrent()
      }
      bytes.release()
      clock.until { rig.store.hashCounts(rig.account).first().hashed == 1 }
      assertEquals(hex("slow!"), checksum("a.jpg"))
    }
  }

  @Test
  fun `when many are stuck nothing more is tried until one gives way`() {
    val gate = CountDownLatch(1)
    val opened = AtomicInteger()
    hashing(stall = 100.milliseconds, prepare = {
      for (i in 10..40) {
        phone.add("$i.jpg")
        phone.faults["$i.jpg"] = {
          opened.incrementAndGet()
          object : InputStream() {
            override fun read() = -1
            override fun read(b: ByteArray): Int = -1.also { gate.await() }
          }
        }
      }
    }) {
      settled { it.failed.values.sum() >= 8 }
      delay(500)
      assertTrue("$opened", opened.get() <= 12)
      gate.countDown()
      while (opened.get() < 31) delay(5)
    }
  }

  @Test
  fun `without the permission for originals it stops, and no file is blamed`() = hashing(prepare = {
    for (i in 1..9) phone.add("$i.jpg")
    phone.location = false
  }) {
    withTimeout(LONG) { job.join() }
    assertEquals(HashPhase.NeedsMediaLocation, hasher.phase.value)
    assertEquals(HashCounts(0, 9, 0, emptyMap()), rig.store.hashCounts(rig.account).first())
  }

  @Test
  fun `what was hashed is stored in batches, and little is lost when the process dies`() = rig {
    for (i in 1..400) phone.add("$i.jpg")
    scanned()
    for (committed in listOf(false, true)) for (dieAt in 0..2) {
      mortal.writes = 0
      mortal.dieAt = dieAt
      mortal.committed = committed
      val hasher = DeviceHasher(mortal, phone, MutableStateFlow(4))
      val failure = runCatching { withTimeout(LONG) { hasher.run(account) } }.exceptionOrNull()
      assertTrue("$failure", failure is Died)
      restart()
      assertTrue(index().all { it.checksum == null || it.checksum == hex("bytes of ${it.name}") })
    }
    // On a clock that stands still, so that what is written down now and then is not counted.
    val clock = TestCoroutineScheduler()
    coroutineScope {
      val job = launch(StandardTestDispatcher(clock)) { DeviceHasher(mortal, phone, MutableStateFlow(4)).run(account) }
      clock.until { store.hashCounts(account).first().hashed == 400 }
      job.cancel()
      clock.until { job.isCompleted }
    }
    assertTrue("${mortal.writes}", mortal.writes < 40)
  }
}
