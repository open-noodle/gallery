package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Free up space's removal (`cleanup.service_test.dart`): checked and asked in parts Android takes, a part declined stops. */
class FreeUpRemovalTest {
  private class Phone(var allowed: Boolean = true) : DeviceDeletion {
    val checked = ArrayList<List<DeviceKey>>()
    val asked = ArrayList<Pair<List<DeviceKey>, Boolean>>()
    var notOnServer = emptySet<DeviceKey>()
    var declineFrom = Int.MAX_VALUE
    var failFrom = Int.MAX_VALUE

    override val isAllowed get() = allowed

    override suspend fun deleteEverywhere(files: List<DeviceKey>, trash: Boolean) = error("not for freeing up")

    override suspend fun check(copies: List<DeviceKey>): CheckedCopies {
      checked += copies
      val (kept, sure) = copies.partition { it in notOnServer }
      return CheckedCopies(sure.associateWith { FileStat(1, 1, 1) }, kept.associateWith { CopyRefusal.NotOnServer })
    }

    override suspend fun remove(checked: CheckedCopies, trash: Boolean): CopyDeletion {
      if (checked.sure.isEmpty()) return CopyDeletion(kept = checked.kept)
      asked += checked.sure.keys.toList() to trash
      if (asked.size > declineFrom) return CopyDeletion(kept = checked.kept, declined = true)
      if (asked.size > failFrom) return CopyDeletion(kept = checked.kept, failure = SecurityException("not allowed"))
      return CopyDeletion(checked.sure.keys, checked.kept)
    }
  }

  private fun photos(count: Int) = List(count) { FreeUpPhoto(DeviceKey("external_primary", "v1", it.toLong()), RowKey(0, it.toLong()), "f$it.jpg", 0, 10, false) }

  @Test
  fun `nothing to free up asks nothing`() = runBlocking {
    val phone = Phone()
    assertEquals(FreeUpOutcome(), FreeUpRemoval.remove(emptyList(), phone))
    assertTrue(phone.checked.isEmpty() && phone.asked.isEmpty())
  }

  @Test
  fun `under 2,000 is one question, into the phone's trash`() = runBlocking {
    val phone = Phone()
    val outcome = FreeUpRemoval.remove(photos(999), phone)
    assertEquals(FreeUpOutcome(deleted = 999, bytes = 9_990), outcome)
    assertEquals(listOf(999 to true), phone.asked.map { it.first.size to it.second })
  }

  /** The system failing is no answer of the user's: the rest is not asked about, and it is said to have failed. */
  @Test
  fun `a part the system fails on stops there as a failure`() = runBlocking {
    val phone = Phone().apply { failFrom = 1 }
    val outcome = FreeUpRemoval.remove(photos(2 * FreeUpRemoval.BATCH + 1), phone)
    assertEquals(FreeUpOutcome(deleted = FreeUpRemoval.BATCH, bytes = FreeUpRemoval.BATCH * 10L, kept = FreeUpRemoval.BATCH + 1, failed = true), outcome)
    assertEquals(2, phone.asked.size)
  }

  @Test
  fun `more than 2,000 are asked about 2,000 at a time, in order`() = runBlocking {
    val phone = Phone()
    val all = photos(2 * FreeUpRemoval.BATCH + 501)
    val heard = ArrayList<Int>()
    val outcome = FreeUpRemoval.remove(all, phone) { heard += it }
    assertEquals(all.size, outcome.deleted)
    assertEquals(listOf(2_000, 2_000, 501), phone.asked.map { it.first.size })
    assertEquals(all.map { it.device }, phone.asked.flatMap { it.first })
    assertEquals(listOf(2_000, 4_000, 4_501), heard)
  }

  @Test
  fun `what the server lacks now stays, and only the rest is asked about`() = runBlocking {
    val phone = Phone()
    val all = photos(3)
    phone.notOnServer = setOf(all[1].device)
    val outcome = FreeUpRemoval.remove(all, phone)
    assertEquals(FreeUpOutcome(deleted = 2, bytes = 20, kept = 1), outcome)
    assertEquals(listOf(listOf(all[0].device, all[2].device)), phone.asked.map { it.first })
  }

  @Test
  fun `declining one question stops, and what was not asked about stays`() = runBlocking {
    val phone = Phone().apply { declineFrom = 1 }
    val outcome = FreeUpRemoval.remove(photos(5), phone, batch = 2)
    assertEquals(FreeUpOutcome(deleted = 2, bytes = 20, kept = 3, declined = true), outcome)
    assertEquals(2, phone.asked.size)
  }

  @Test
  fun `with device deletion off, nothing is read or asked`() = runBlocking {
    val phone = Phone(allowed = false)
    assertEquals(FreeUpOutcome(kept = 4), FreeUpRemoval.remove(photos(4), phone))
    assertTrue(phone.checked.isEmpty() && phone.asked.isEmpty())
  }

  @Test
  fun `albums of messaging apps are kept on first use, by a word of their name in any case`() {
    fun album(name: String?) = DeviceAlbum(DeviceAlbumId("external_primary", name ?: "none"), name, false, 1, null, null, AlbumSelection.None, true)
    val albums = listOf(album("WhatsApp Images"), album("Telegram"), album("Camera"), album(null), album("Signal"), album("LINE"), album("Online orders"))
    assertEquals(listOf("WhatsApp Images", "Telegram", "Signal", "LINE"), FreeUpRemoval.messagingAlbums(albums).map { it.bucketId })
  }
}
