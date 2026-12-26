package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraPhotosTest {
  private val phone = Phone()
  private val problems = ArrayList<String>()
  private val photos = CameraPhotos(phone, { what, _ -> problems += what }) { setOf("camera") }

  private fun key(file: Phone.File) = DeviceKey(file.volume, phone.volume(file.volume).version, file.id)

  private fun assertFromCamera(expected: Boolean, key: DeviceKey) = runBlocking { assertEquals(expected, photos.has(key)) }

  @Test
  fun `who saved it decides, and its folder where nobody is known`() {
    for ((folder, owner, camera) in listOf(
      Triple("DCIM/Camera/", "camera", true), Triple("Pictures/", "camera", true), Triple("DCIM/Camera/", "messenger", false),
      Triple("Pictures/", "messenger", false), Triple("DCIM/Camera/", null, true), Triple("DCIM/100ANDRO/", null, true), Triple("Pictures/", null, false),
    )) assertFromCamera(camera, key(phone.add("$owner.jpg", folder).also { it.owner = owner }))
  }

  @Test
  fun `one that is gone, or whose store was rebuilt or does not answer, is not`() {
    val gone = phone.add("gone.jpg").also { it.owner = "camera" }
    val there = phone.add("there.jpg").also { it.owner = "camera" }
    phone.delete(gone)
    assertFromCamera(false, key(gone))
    val before = key(there)
    phone.reset()
    assertFromCamera(false, before.copy(id = there.id))
    assertFromCamera(true, key(there))
    phone.onRead = { throw MediaReadException("dead") }
    assertFromCamera(false, key(there))
    assertEquals(listOf("who saved a photo"), problems)
  }
}
