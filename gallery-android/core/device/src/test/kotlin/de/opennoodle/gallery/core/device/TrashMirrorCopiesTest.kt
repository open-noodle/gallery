package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.DeletedOnServer
import de.opennoodle.gallery.core.api.DeviceDeletionSwitch
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.MirroredTrash
import de.opennoodle.gallery.core.api.OriginalFile
import de.opennoodle.gallery.core.api.Untrashed
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds

/** The phone's half of device trash mirroring (slice 33): what reaches Android's requests, behind the switch, read again first. */
class TrashMirrorCopiesTest {
  private class Phone : DeviceOriginals, DeviceFileTypes, PhotoRemover, PhotoRestorer {
    val bytes = LinkedHashMap<DeviceKey, String>()
    val trash = LinkedHashMap<DeviceKey, String>()
    val removed = ArrayList<Pair<List<DeviceKey>, Boolean>>()
    val restored = ArrayList<List<DeviceKey>>()
    var onRead: () -> Unit = {}

    fun file(name: String) = DeviceKey("external_primary", "v1", name.hashCode().toLong()).also { bytes[it] = "bytes of $name" }

    override suspend fun typeOf(key: DeviceKey) = if (key in bytes) DeviceFileType.Image else null

    override fun open(key: DeviceKey, type: DeviceFileType): OriginalFile {
      if (key in bytes) onRead()
      val data = (bytes[key] ?: throw FileNotFoundException()).toByteArray()
      return object : OriginalFile {
        override val input = ByteArrayInputStream(data)
        override fun stat() = FileStat(data.size.toLong(), 1, 1)
        override fun close() = Unit
      }
    }

    override suspend fun remove(files: List<DeviceKey>, trash: Boolean): Set<DeviceKey> {
      removed += files to trash
      files.forEach { key -> bytes.remove(key)?.let { this.trash[key] = it } }
      return files.toSet()
    }

    override suspend fun restore(files: List<DeviceKey>): Untrashed {
      restored += files
      val (back, gone) = files.partition { it in trash }
      back.forEach { bytes[it] = trash.remove(it)!! }
      return Untrashed(back.toSet(), gone.toSet())
    }
  }

  private fun sha1(text: String) = MessageDigest.getInstance("SHA-1").digest(text.toByteArray())

  private fun offer(key: DeviceKey, bytes: String) = DeletedOnServer(key, RowKey(0, key.id), "x.jpg", 0, sha1(bytes), false, true)

  private fun mirror(phone: Phone, allowed: Boolean = true) = TrashMirrorCopies(phone, phone, phone, phone, allowed, Dispatchers.IO, 5.seconds)

  @Test
  fun `what the app makes of it follows the switch`() {
    val phone = Phone()
    assertEquals(DeviceDeletionSwitch.isOn, TrashMirrorCopies(phone, phone, phone, phone).isAllowed)
  }

  @Test
  fun `a file with the bytes the server trashed goes to the phone's trash, in one request`() = runBlocking {
    val phone = Phone()
    val a = phone.file("a")
    val b = phone.file("b")
    val gone = mirror(phone).trash(listOf(offer(a, "bytes of a"), offer(b, "bytes of b")))
    assertEquals(setOf(a, b), gone)
    assertEquals(listOf(listOf(a, b) to true), phone.removed)
  }

  @Test
  fun `a file whose bytes are no longer those the server trashed stays, and a file that is gone is not asked about`() = runBlocking {
    val phone = Phone()
    val edited = phone.file("edited")
    val gone = phone.file("gone")
    phone.bytes.remove(gone)
    assertEquals(emptySet<DeviceKey>(), mirror(phone).trash(listOf(offer(edited, "bytes before the edit"), offer(gone, "bytes of gone"))))
    assertTrue(phone.removed.isEmpty())
  }

  @Test
  fun `a file changed between reading it and the request stays`() = runBlocking {
    val phone = Phone()
    val a = phone.file("a")
    var reads = 0
    phone.onRead = { if (++reads == 2) phone.bytes[a] = "longer bytes of a, edited" }
    assertEquals(emptySet<DeviceKey>(), mirror(phone).trash(listOf(offer(a, "bytes of a"))))
    assertTrue(phone.removed.isEmpty())
  }

  @Test
  fun `what was moved comes back through the restore request, and what the phone's trash no longer has is said to be gone`() = runBlocking {
    val phone = Phone()
    val a = phone.file("a")
    val b = phone.file("b")
    mirror(phone).trash(listOf(offer(a, "bytes of a"), offer(b, "bytes of b")))
    phone.trash.remove(b)
    val back = mirror(phone).restore(listOf(MirroredTrash(a, sha1("bytes of a"), false), MirroredTrash(b, sha1("bytes of b"), false)))
    assertEquals(setOf(a), back.back)
    assertEquals(setOf(b), back.gone)
    assertEquals(listOf(listOf(a, b)), phone.restored)
  }

  @Test
  fun `switched off, nothing is moved either way`() = runBlocking {
    val phone = Phone()
    val a = phone.file("a")
    val off = mirror(phone, allowed = false)
    assertEquals(emptySet<DeviceKey>(), off.trash(listOf(offer(a, "bytes of a"))))
    val back = off.restore(listOf(MirroredTrash(a, sha1("bytes of a"), false)))
    assertTrue(back.back.isEmpty() && back.gone.isEmpty())
    assertTrue(phone.removed.isEmpty() && phone.restored.isEmpty())
  }
}
