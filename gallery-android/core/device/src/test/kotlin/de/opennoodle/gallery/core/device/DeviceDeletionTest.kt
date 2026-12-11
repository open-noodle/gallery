package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.CopyCheck
import de.opennoodle.gallery.core.api.CopyRefusal
import de.opennoodle.gallery.core.api.DeletedOnServer
import de.opennoodle.gallery.core.api.DeviceDeletionSwitch
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.OriginalFile
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds

/** Device deletion and the photos deleted on the server: what reaches the system's question, and what stays. */
class DeviceDeletionTest {
  private class Device : DeviceOriginals, DeviceFileTypes, PhotoRemover, DeletedOnServerRemover {
    val bytes = LinkedHashMap<DeviceKey, String>()
    val times = HashMap<DeviceKey, Long>()
    val asked = ArrayList<Pair<List<DeviceKey>, Boolean>>()
    var declines = false

    /** What the system takes of what it was asked for; null: all of it. */
    var takes: ((List<DeviceKey>) -> List<DeviceKey>)? = null

    /** The system's own failure, not the user's answer. */
    var fails: Exception? = null


    fun file(name: String, content: String = "bytes of $name"): DeviceKey = DeviceKey("external_primary", "v1", name.hashCode().toLong()).also {
      bytes[it] = content
      times[it] = 1
    }

    override suspend fun typeOf(key: DeviceKey) = if (key in bytes) DeviceFileType.Image else null

    val openedOn = ArrayList<String>()

    override fun open(key: DeviceKey, type: DeviceFileType): OriginalFile {
      synchronized(openedOn) { openedOn += Thread.currentThread().name.substringBefore(" @") }
      val data = (bytes[key] ?: throw FileNotFoundException()).toByteArray()
      val time = times.getValue(key)
      return object : OriginalFile {
        override val input = ByteArrayInputStream(data)
        override fun stat() = FileStat(data.size.toLong(), time, time)
        override fun close() = Unit
      }
    }

    override suspend fun remove(files: List<DeviceKey>, trash: Boolean): Set<DeviceKey> {
      asked += files to trash
      fails?.let { throw it }
      if (declines) return emptySet()
      val gone = takes?.invoke(files) ?: files
      gone.forEach { bytes.remove(it) }
      return gone.toSet()
    }

    override suspend fun remove(allowance: DeletedOnServerAllowance): Set<DeviceKey> = remove(allowance.photos, true)
  }

  private fun sha1(text: String) = MessageDigest.getInstance("SHA-1").digest(text.toByteArray())

  /** The server has these bytes untrashed, as it says now. */
  private class Server(vararg has: String) : CopyCheck {
    val has = has.map { MessageDigest.getInstance("SHA-1").digest(it.toByteArray()).toList() }.toMutableSet()
    var asked = 0

    override suspend fun refusals(copies: Map<DeviceKey, ByteArray>) =
      copies.filter { it.value.toList() !in has }.mapValues { CopyRefusal.NotOnServer }.also { asked++ }
  }

  private fun deletion(device: Device, server: Server, allowed: Boolean) =
    CheckedDeletion(device, device, server, device, allowed, Dispatchers.IO, 5.seconds)

  @Test
  fun `the switch is one constant, on, and what the app makes of the deleter follows it`() {
    assertTrue(DeviceDeletionSwitch.isOn)
    val device = Device()
    assertEquals(DeviceDeletionSwitch.isOn, CheckedDeletion(device, device, Server(), device).isAllowed)
  }

  @Test
  fun `switched off, nothing reaches the system, whichever way is asked`() = runBlocking {
    val device = Device()
    val a = device.file("a")
    val off = deletion(device, Server("bytes of a"), allowed = false)
    assertFalse(off.isAllowed)
    assertEquals(emptySet<DeviceKey>(), off.deleteEverywhere(listOf(a)).deleted)
    val checked = off.check(listOf(a))
    assertEquals(emptySet<DeviceKey>(), off.remove(checked).deleted)
    assertEquals(emptyList<Any>(), device.asked)
    assertTrue(a in device.bytes)
  }

  @Test
  fun `delete everywhere goes to the system's question at once, into the phone's trash`() = runBlocking {
    val device = Device()
    val a = device.file("a")
    val b = device.file("only here")
    val done = deletion(device, Server(), allowed = true).deleteEverywhere(listOf(a, b))
    assertEquals(setOf(a, b), done.deleted)
    assertEquals(listOf(listOf(a, b) to true), device.asked)
  }

  @Test
  fun `a copy goes only when its bytes, read now, are what the server says it has now`() = runBlocking {
    val device = Device()
    val backedUp = device.file("backed up")
    val notThere = device.file("not on the server")
    val gone = device.file("gone")
    device.bytes.remove(gone)
    val server = Server("bytes of backed up")
    val deletion = deletion(device, server, allowed = true)
    val checked = deletion.check(listOf(backedUp, notThere, gone))
    assertEquals(1, server.asked)
    assertEquals(setOf(backedUp), checked.sure.keys)
    assertEquals(mapOf(notThere to CopyRefusal.NotOnServer, gone to CopyRefusal.Gone), checked.kept)
    val done = deletion.remove(checked)
    assertEquals(setOf(backedUp), done.deleted)
    assertEquals(listOf(listOf(backedUp) to true), device.asked)
    assertEquals(setOf(notThere, gone), done.kept.keys)
  }

  @Test
  fun `a copy edited between the check and the question stays, and is said to`() = runBlocking {
    val device = Device()
    val a = device.file("a")
    val deletion = deletion(device, Server("bytes of a"), allowed = true)
    val checked = deletion.check(listOf(a))
    device.times[a] = 2
    val done = deletion.remove(checked)
    assertEquals(emptyList<Any>(), device.asked)
    assertEquals(mapOf(a to CopyRefusal.Differs), done.kept)
  }

  @Test
  fun `declining the system's question deletes nothing and says so`() = runBlocking {
    val device = Device().apply { declines = true }
    val a = device.file("a")
    val done = deletion(device, Server(), allowed = true).deleteEverywhere(listOf(a))
    assertTrue(done.declined)
    assertEquals(emptySet<DeviceKey>(), done.deleted)
    assertTrue(a in device.bytes)
  }

  @Test
  fun `the system taking only some of them keeps the rest, and says so`() = runBlocking {
    val device = Device()
    val a = device.file("a")
    val b = device.file("b")
    device.takes = { listOf(a) }
    val deletion = deletion(device, Server("bytes of a", "bytes of b"), allowed = true)
    val done = deletion.remove(deletion.check(listOf(a, b)))
    assertEquals(setOf(a), done.deleted)
    assertEquals(setOf(b), done.kept.keys)
    assertFalse(done.declined)
    assertEquals(null, done.failure)
  }

  /** A refusal of the system (a permission taken away meanwhile) is no answer of the user's. */
  @Test
  fun `the system failing is a failure, not a decline`() = runBlocking {
    val device = Device().apply { fails = SecurityException("not allowed") }
    val a = device.file("a")
    val deletion = deletion(device, Server("bytes of a"), allowed = true)
    for (done in listOf(deletion.deleteEverywhere(listOf(a)), deletion.remove(deletion.check(listOf(a))))) {
      assertFalse(done.declined)
      assertTrue(done.failure is SecurityException)
      assertEquals(setOf(a), done.kept.keys)
      assertTrue(a in device.bytes)
    }
  }

  /** Opening a file blocks: every open, also the last look before the question, is on the reading threads. */
  @Test
  fun `files are opened only on the reading threads`() = runBlocking {
    val device = Device()
    val a = device.file("a")
    val reading = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "reading") }
    try {
      val deletion = CheckedDeletion(device, device, Server("bytes of a"), device, true, reading.asCoroutineDispatcher(), 5.seconds)
      assertEquals(setOf(a), deletion.remove(deletion.check(listOf(a))).deleted)
      assertEquals(listOf("reading", "reading"), device.openedOn)
    } finally {
      reading.shutdown()
    }
  }

  // Deleted on the server, still on this phone

  private fun offer(key: DeviceKey, uploaded: String, trash: Boolean = false) =
    DeletedOnServer(key, RowKey(0, key.id), "a.jpg", 0, sha1(uploaded), false, trash)

  private fun copies(device: Device) = DeletedOnServerCopies(device, device, device, Dispatchers.IO, 5.seconds)

  @Test
  fun `what the server deleted goes, read again first, into the phone's trash, both in its trash and for good`() = runBlocking {
    val device = Device()
    val a = device.file("a")
    val b = device.file("b")
    val done = copies(device).remove(listOf(offer(a, "bytes of a", trash = true), offer(b, "bytes of b")))
    assertEquals(setOf(a, b), done.deleted)
    assertEquals(listOf(listOf(a, b) to true), device.asked)
  }

  @Test
  fun `a photo whose bytes changed since the server had them stays, and is said to`() = runBlocking {
    val device = Device()
    val edited = device.file("edited", "bytes after an edit")
    val same = device.file("same")
    val done = copies(device).remove(listOf(offer(edited, "bytes of edited"), offer(same, "bytes of same")))
    assertEquals(listOf(listOf(same) to true), device.asked)
    assertEquals(mapOf(edited to CopyRefusal.Differs), done.kept)
  }

  @Test
  fun `of what the server deleted, those the system did not take stay, and are said to`() = runBlocking {
    val device = Device()
    val a = device.file("a")
    val b = device.file("b")
    device.takes = { listOf(a) }
    val done = copies(device).remove(listOf(offer(a, "bytes of a"), offer(b, "bytes of b")))
    assertEquals(setOf(a), done.deleted)
    assertEquals(setOf(b), done.kept.keys)
  }

  @Test
  fun `of what the server deleted, a failing system is a failure, not a decline`() = runBlocking {
    val device = Device().apply { fails = SecurityException("not allowed") }
    val a = device.file("a")
    val done = copies(device).remove(listOf(offer(a, "bytes of a")))
    assertFalse(done.declined)
    assertTrue(done.failure is SecurityException)
    assertEquals(setOf(a), done.kept.keys)
  }

  @Test
  fun `declined, everything stays`() = runBlocking {
    val device = Device().apply { declines = true }
    val a = device.file("a")
    val done = copies(device).remove(listOf(offer(a, "bytes of a")))
    assertTrue(done.declined)
    assertTrue(a in device.bytes)
  }

  @Test
  fun `a photo that is gone is not asked about`() = runBlocking {
    val device = Device()
    val a = device.file("a")
    device.bytes.remove(a)
    val done = copies(device).remove(listOf(offer(a, "bytes of a")))
    assertEquals(emptyList<Any>(), device.asked)
    assertEquals(mapOf(a to CopyRefusal.Gone), done.kept)
  }
}
