package de.opennoodle.gallery.feature.incoming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BatchStoreTest {
  @get:Rule
  val folder = TemporaryFolder()

  private var now = 1_000_000_000L
  private val store by lazy { BatchStore(folder.root.resolve("incoming")) { now } }

  @Test
  fun `a batch and its copies come back after the process`() {
    val batch = store.create(Purpose.Upload)
    store.fileOf(batch.id, 0)!!.writeText("bytes")
    store.save(batch.copy(files = listOf(IncomingFile(0, "a.jpg", "image/jpeg", 5)), ready = true))
    val again = BatchStore(folder.root.resolve("incoming")) { now }
    assertEquals(listOf(IncomingFile(0, "a.jpg", "image/jpeg", 5)), again.read(batch.id)!!.files)
    assertTrue(again.read(batch.id)!!.ready)
    assertEquals("bytes", again.fileOf(batch.id, 0)!!.readText())
  }

  @Test
  fun `a name that is no batch of this store reads nothing and reaches no other file`() {
    folder.root.resolve("secret").writeText("x")
    for (id in listOf("", "..", "../secret", "/etc", "a/b", "ABC", "x".repeat(65))) {
      assertNull(id, store.read(id))
      assertNull(id, store.fileOf(id, 0))
    }
    val batch = store.create(Purpose.Upload)
    assertNull(store.fileOf(batch.id, -1))
    assertTrue(store.fileOf(batch.id, 3)!!.canonicalPath.startsWith(folder.root.resolve("incoming").canonicalPath))
  }

  @Test
  fun `what was left a day ago goes at the next start, and what is newer stays`() {
    val old = store.create(Purpose.Upload)
    store.fileOf(old.id, 0)!!.writeText("old")
    now += IncomingRules.KEPT_MILLIS / 2
    val young = store.create(Purpose.View)
    folder.root.resolve("incoming/stray").mkdirs()
    now += IncomingRules.KEPT_MILLIS / 2 + 1
    store.sweep()
    assertNull(store.read(old.id))
    assertFalse(folder.root.resolve("incoming/${old.id}").exists())
    assertFalse(folder.root.resolve("incoming/stray").exists())
    assertEquals(Purpose.View, store.read(young.id)!!.purpose)
  }

  @Test
  fun `a batch that is done goes with its copies`() {
    val batch = store.create(Purpose.View)
    store.fileOf(batch.id, 0)!!.writeText("x")
    store.delete(batch.id)
    assertNull(store.read(batch.id))
    assertEquals(emptyList<File>(), folder.root.resolve("incoming").listFiles()!!.toList())
    store.delete("../secret")
  }

  @Test
  fun `a copy that is uploaded is not kept, and the batch knows it`() {
    val batch = store.create(Purpose.Upload)
    store.fileOf(batch.id, 0)!!.writeText("x")
    store.save(batch.copy(files = listOf(IncomingFile(0, "a.jpg", "image/jpeg", 1))))
    store.release(batch.id, 0)
    assertFalse(store.fileOf(batch.id, 0)!!.exists())
    assertEquals(1, store.read(batch.id)!!.files.size)
  }
}
