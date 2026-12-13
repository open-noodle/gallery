package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.CheckedCopies
import de.opennoodle.gallery.core.api.CopyDeletion
import de.opennoodle.gallery.core.api.CopyRefusal
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceDeletion
import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.FreeUpKeep
import de.opennoodle.gallery.core.api.FreeUpOutcome
import de.opennoodle.gallery.core.api.FreeUpPhoto
import de.opennoodle.gallery.core.api.FreeUpRules
import de.opennoodle.gallery.core.api.FreeUpScan
import de.opennoodle.gallery.core.api.FreeUpSettings
import de.opennoodle.gallery.core.api.FreeUpSource
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Free up space's page model (`cleanup.provider.dart`, `free_up_space_settings.dart`, `cleanup.service_test.dart`). Given remembered
 * choices and what the phone has, when the user chooses, scans and removes, then the rules follow the choices, are remembered, and
 * the outcome says what went.
 */
class FreeUpModelTest {
  private val day = 86_400_000L
  private val now = 1_000 * day

  private fun photo(id: Long, bytes: Long = 10) = FreeUpPhoto(DeviceKey("external_primary", "v1", id), RowKey(0, id), "$id.jpg", 0, bytes, false)

  private class Source(var scan: FreeUpScan? = FreeUpScan()) : FreeUpSource {
    val asked = ArrayList<FreeUpRules>()
    override suspend fun scan(rules: FreeUpRules) = scan.also { asked += rules }
  }

  private class Phone(override val isAllowed: Boolean = true) : DeviceDeletion {
    val asked = ArrayList<List<DeviceKey>>()
    var declines = false
    override suspend fun deleteEverywhere(files: List<DeviceKey>, trash: Boolean) = error("not here")
    override suspend fun check(copies: List<DeviceKey>) = CheckedCopies(copies.associateWith { FileStat(1, 1, 1) })
    override suspend fun remove(checked: CheckedCopies, trash: Boolean): CopyDeletion {
      asked += checked.sure.keys.toList()
      return if (declines) CopyDeletion(kept = checked.sure.mapValues { CopyRefusal.Unreadable }, declined = true) else CopyDeletion(checked.sure.keys)
    }
  }

  private class Memory(var value: FreeUpSettings = FreeUpSettings()) {
    val saves = ArrayList<FreeUpSettings>()
  }

  private fun model(source: Source = Source(), phone: Phone = Phone(), memory: Memory = Memory()) =
    FreeUpModel(CoroutineScope(Dispatchers.Unconfined), source, phone, { memory.value }, { memory.value = it; memory.saves += it }, { now }, batch = 2)

  private fun album(name: String) = DeviceAlbum(DeviceAlbumId("external_primary", name), name, false, 1, null, null, AlbumSelection.None, true)

  @Test
  fun `the defaults keep favorites and no type, and no cutoff is chosen, so nothing can be scanned`() {
    val source = Source()
    val model = model(source)
    assertEquals(FreeUpSettings(), model.settings.value)
    assertNull(model.rules)
    model.scan()
    assertTrue(source.asked.isEmpty())
    assertEquals(FreeUpStage.Choosing, model.stage.value)
  }

  @Test
  fun `a preset is a number of days before now, remembered, and the scan asks with every choice`() {
    val source = Source()
    val memory = Memory()
    val model = model(source, memory = memory)
    model.keep(days = 365)
    model.keepFavorites(false)
    model.keepType(FreeUpKeep.Videos)
    model.toggleAlbum(DeviceAlbumId("external_primary", "a"))
    assertEquals(FreeUpSettings(false, FreeUpKeep.Videos, setOf(DeviceAlbumId("external_primary", "a")), 365), memory.value)
    assertEquals(365, model.preset)
    model.scan()
    assertEquals(listOf(FreeUpRules(now - 365 * day, false, FreeUpKeep.Videos, setOf(DeviceAlbumId("external_primary", "a")))), source.asked)
  }

  @Test
  fun `remembered choices come back`() {
    val memory = Memory(FreeUpSettings(keepFavorites = false, cutoffDays = 30))
    val model = model(memory = memory)
    assertEquals(FreeUpRules(now - 30 * day, keepFavorites = false), model.rules)
  }

  @Test
  fun `a custom date is the days before today it is`() {
    val model = model()
    model.pick(now - 45 * day - 3_600_000)
    assertEquals(45, model.settings.value.cutoffDays)
    assertNull(model.preset)
  }

  @Test
  fun `albums of messaging apps are kept on first use only, and albums that are gone are forgotten`() {
    val memory = Memory()
    val model = model(memory = memory)
    model.albumsKnown(listOf(album("WhatsApp Images"), album("Camera")))
    assertEquals(setOf(DeviceAlbumId("external_primary", "WhatsApp Images")), model.settings.value.keptAlbums)
    assertTrue(memory.value.albumsChosen)
    model.toggleAlbum(DeviceAlbumId("external_primary", "WhatsApp Images"))
    model.albumsKnown(listOf(album("WhatsApp Images"), album("Camera")))
    assertEquals("the user's own choice stays", emptySet<DeviceAlbumId>(), model.settings.value.keptAlbums)
    model.toggleAlbum(DeviceAlbumId("external_primary", "Camera"))
    model.toggleAlbum(DeviceAlbumId("external_primary", "Old"))
    model.albumsKnown(listOf(album("Camera")))
    assertEquals(setOf(DeviceAlbumId("external_primary", "Camera")), model.settings.value.keptAlbums)
  }

  @Test
  fun `a scan before a complete sync says it is checking, and a found scan offers what it found`() {
    val source = Source(scan = null)
    val model = model(source)
    model.keep(30)
    model.scan()
    assertEquals(FreeUpStage.Found(null), model.stage.value)
    source.scan = FreeUpScan(listOf(photo(1)), notOnServer = 2)
    model.scan()
    assertEquals(FreeUpStage.Found(source.scan), model.stage.value)
  }

  @Test
  fun `a change of a choice after a scan asks for a new one`() {
    val source = Source(FreeUpScan(listOf(photo(1))))
    val model = model(source)
    model.keep(30)
    model.scan()
    assertTrue(model.stage.value is FreeUpStage.Found)
    model.keepFavorites(false)
    assertEquals(FreeUpStage.Choosing, model.stage.value)
  }

  @Test
  fun `removing asks Android in parts and says how many went and how much they took`() {
    val photos = listOf(photo(1, 100), photo(2, 200), photo(3, 300))
    val phone = Phone()
    val model = model(Source(FreeUpScan(photos, notOnServer = 1)), phone)
    model.keep(30)
    model.scan()
    model.remove()
    assertEquals(listOf(2, 1), phone.asked.map { it.size })
    assertEquals(FreeUpStage.Done(FreeUpOutcome(deleted = 3, bytes = 600), notOnServer = 1), model.stage.value)
    model.again()
    assertEquals(FreeUpStage.Choosing, model.stage.value)
  }

  @Test
  fun `declined, nothing went and the rest was not asked about`() {
    val phone = Phone().apply { declines = true }
    val model = model(Source(FreeUpScan(listOf(photo(1), photo(2), photo(3)))), phone)
    model.keep(30)
    model.scan()
    model.remove()
    assertEquals(1, phone.asked.size)
    assertEquals(FreeUpStage.Done(FreeUpOutcome(kept = 3, declined = true), 0), model.stage.value)
  }

  @Test
  fun `with device deletion off it is not offered and removes nothing`() {
    val phone = Phone(isAllowed = false)
    val model = model(Source(FreeUpScan(listOf(photo(1)))), phone)
    assertFalse(model.isOffered)
    model.keep(30)
    model.scan()
    model.remove()
    assertTrue(phone.asked.isEmpty())
  }
}
