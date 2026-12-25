package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.SplittableRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class SquareStoreTest {
  private val folder = Files.createTempDirectory("squares").toFile()
  private fun store(slots: Int = 8) = SquareStore(folder, BYTES, slots)
  private fun id(i: Int) = SquareId(7, i.toLong())
  private fun square(i: Int) = ByteArray(BYTES) { (i * 31 + it).toByte() }
  private fun SquareStore.read(id: SquareId): ByteArray? = ByteArray(BYTES).let { if (get(id, it)) it else null }

  @After fun clean() {
    folder.deleteRecursively()
  }

  @Test fun `what was put is there, also after a restart`() {
    store().apply {
      assertNull(read(id(1)))
      put(id(1), square(1))
      put(id(2), square(2))
      assertArrayEquals(square(1), read(id(1)))
    }
    val again = store()
    assertTrue(id(2) in again)
    assertArrayEquals(square(1), again.read(id(1)))
    assertArrayEquals(square(2), again.read(id(2)))
    assertFalse(id(3) in again)
  }

  @Test fun `it never grows beyond its slots, and what was seen lately stays`() {
    val store = store(4)
    for (i in 1..4) store.put(id(i), square(i))
    store.read(id(1))
    store.put(id(5), square(5))
    assertTrue(id(1) in store)
    assertTrue(id(5) in store)
    assertEquals(4, (1..5).count { id(it) in store })
    for (i in 6..40) store.put(id(i), square(i))
    assertEquals(4, (1..40).count { id(it) in store })
    assertTrue(folder.listFiles()!!.sumOf { it.length() } <= 4L * (BYTES + 24))
    assertEquals(4, store(4).let { again -> (1..40).count { again.read(id(it))?.contentEquals(square(it)) == true } })
  }

  @Test fun `a square that was cut short is a miss, and can be put again`() {
    store().apply {
      put(id(1), square(1))
      put(id(2), square(2))
    }
    RandomAccessFile(folder.resolve("squares"), "rw").use {
      it.seek(10)
      it.write(99)
    }
    val store = store()
    assertNull(store.read(id(1)))
    assertFalse(id(1) in store)
    assertArrayEquals(square(2), store.read(id(2)))
    store.put(id(1), square(1))
    assertArrayEquals(square(1), store.read(id(1)))
  }

  @Test fun `a data file that is shorter than its list is a miss`() {
    store().apply { for (i in 1..3) put(id(i), square(i)) }
    RandomAccessFile(folder.resolve("squares"), "rw").use { it.setLength(BYTES.toLong() + 5) }
    val store = store()
    assertArrayEquals(square(1), store.read(id(1)))
    assertNull(store.read(id(2)))
    assertNull(store.read(id(3)))
  }

  @Test fun `a list of nonsense is an empty store`() {
    folder.mkdirs()
    folder.resolve("squares.index").writeBytes(ByteArray(1000) { (it * 7).toByte() })
    val store = store()
    store.put(id(1), square(1))
    assertArrayEquals(square(1), store.read(id(1)))
  }

  /** Those of version 1 may hold the detail of a much smaller picture (#1545). */
  @Test fun `a square of an earlier version is a miss, and is made again`() {
    store().put(id(1), square(1))
    RandomAccessFile(folder.resolve("squares.index"), "rw").use {
      it.seek(20)
      it.writeInt(0x51750001)
    }
    val store = store()
    assertFalse(id(1) in store)
    assertNull(store.read(id(1)))
    store.put(id(1), square(2))
    assertArrayEquals(square(2), store().read(id(1)))
  }

  @Test fun `the system may take the files away`() {
    val store = store()
    store.put(id(1), square(1))
    folder.deleteRecursively()
    store.read(id(1))
    store.put(id(2), square(2))
    val again = store()
    assertNull(again.read(id(1)))
    again.put(id(3), square(3))
    assertArrayEquals(square(3), again.read(id(3)))
  }

  @Test fun `a folder that cannot be made is an empty store`() {
    folder.deleteRecursively()
    folder.writeText("a file")
    val store = store()
    store.put(id(1), square(1))
    assertNull(store.read(id(1)))
    folder.delete()
  }

  @Test fun `one that is removed is gone from the disk, and its bytes with it, the others stay`() {
    store().apply {
      put(id(1), square(1))
      put(id(2), square(2))
      remove(id(1))
      remove(id(9))
      assertNull(read(id(1)))
    }
    val again = store()
    assertFalse(id(1) in again)
    assertArrayEquals(square(2), again.read(id(2)))
    val bytes = folder.resolve("squares").readBytes()
    assertTrue("nothing of its picture is left", bytes.toList().windowed(BYTES, BYTES).none { it.toByteArray().contentEquals(square(1)) })
  }

  @Test fun `cleared, nothing of it is left on the disk`() {
    val store = store()
    store.put(id(1), square(1))
    store.clear()
    assertNull(store.read(id(1)))
    store.put(id(2), square(2))
    assertArrayEquals(square(2), store.read(id(2)))
    assertNull(store().read(id(1)))
  }

  @Test fun `whoever reads while it is written gets the photo or nothing, never another`() {
    val store = store(6)
    val stop = CountDownLatch(4)
    val wrong = AtomicInteger()
    val right = AtomicInteger()
    repeat(4) { t ->
      thread {
        val random = SplittableRandom(t.toLong())
        val into = ByteArray(BYTES)
        repeat(4000) {
          val i = random.nextInt(20)
          if (t == 0) store.put(id(i), square(i)) else if (store.get(id(i), into)) if (into.contentEquals(square(i))) right.incrementAndGet() else wrong.incrementAndGet()
        }
        stop.countDown()
      }
    }
    stop.await()
    assertEquals(0, wrong.get())
    assertTrue(right.get() > 0)
  }

  // ---- whose it is

  private fun photo(remote: Long? = 1, device: Long? = null, version: Long = 1, locked: Boolean = false) = ImageSubject.Photo(
    AssetRef(RowKey(0, 1), remote?.let { RemoteId(5, it) }, device?.let { DeviceKey("external", "v", it) }), version, isLocked = locked,
  )

  @Test fun `another photo, another version and another place are other squares`() {
    val ids = listOf(photo(1), photo(2), photo(1, version = 2), photo(null, 1), photo(null, 2), photo(null, 1, version = 2)).map { SquareId.of(it) }
    assertEquals(ids.size, ids.toSet().size)
    assertEquals(SquareId.of(photo(1)), SquareId.of(photo(1, device = 9)))
    assertNotEquals(SquareId.of(photo(null, 1)), SquareId.of(photo(1)))
  }

  @Test fun `a locked photo is kept nowhere`() = assertNull(SquareId.of(photo(locked = true)))

  // ---- with memory above it

  private class Packing : PageGraphics<FakePicture> by FakeGraphics() {
    override fun pack(square: FakePicture) = ByteArray(Squares.BYTES) { i -> if (i < square.text.length) square.text[i].code.toByte() else 0 }
    override fun unpack(pixels: ByteArray) = FakePicture(String(pixels).trimEnd('\u0000'), 64)
  }

  private val packing = Packing()
  private fun squares(budget: Long = 64L shl 20, write: (() -> Unit) -> Unit = { it() }) =
    Squares(packing, budget, SquareStore(folder, Squares.BYTES, 32), write)

  @Test fun `after a restart a square comes from the disk, and then from memory`() {
    squares().put(photo(1), FakePicture("one", 64))
    val again = squares()
    assertFalse(photo(1).key in again)
    assertTrue(again.has(photo(1)))
    assertEquals("one", again.use(photo(1)) { it.text })
    assertTrue(photo(1).key in again)
    assertNull(again.use(photo(1, version = 2)) { it.text })
  }

  @Test fun `nothing of a locked photo reaches the disk`() {
    squares().put(photo(1, locked = true), FakePicture("secret", 64))
    assertEquals(0L, folder.listFiles().orEmpty().sumOf { it.length() })
  }

  @Test fun `what was still to be written when all was wiped is not`() {
    val waiting = ArrayList<() -> Unit>()
    val squares = squares { waiting += it }
    squares.put(photo(1), FakePicture("theirs", 64))
    squares.wipe()
    waiting.forEach { it() }
    assertNull(squares().use(photo(1)) { it.text })
  }

  @Test fun `a fast scroll does not pile up writes`() {
    val waiting = ArrayList<() -> Unit>()
    val squares = squares { waiting += it }
    repeat(2000) { squares.put(photo(it.toLong()), FakePicture("p", 64)) }
    assertTrue(waiting.size <= 256)
  }

  @Test fun `letting memory go keeps the disk`() {
    val squares = squares()
    squares.put(photo(1), FakePicture("one", 64))
    squares.clear()
    assertEquals("one", squares.use(photo(1)) { it.text })
  }

  private companion object {
    const val BYTES = 64
  }
}
