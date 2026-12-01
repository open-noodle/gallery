package de.opennoodle.gallery.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IdsTest {
  private val text = "0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9"

  @Test
  fun `a remote id keeps its 128 bits`() {
    val id = RemoteId.parse(text)!!
    assertEquals(0x0a1b2c3d4e5f6071L, id.high)
    assertEquals(0x8293a4b5c6d7e8f9uL.toLong(), id.low)
    assertEquals(text, id.toString())
    assertEquals(id, RemoteId.parse(text.uppercase()))
  }

  @Test
  fun `anything but a full UUID is no id`() {
    for (bad in listOf("", "1", "1-2-3-4-5", "$text ", text.dropLast(1), text.replace('-', '_'), "g" + text.drop(1))) {
      assertNull(bad, RemoteId.parse(bad))
    }
  }

  @Test
  fun `a remote id is a string in JSON`() {
    assertEquals("\"$text\"", Json.encodeToString(RemoteId.parse(text)!!))
    assertEquals(RemoteId.parse(text), Json.decodeFromString<RemoteId>("\"$text\""))
  }

  @Test
  fun `an uploaded photo stays the same row`() {
    val device = AssetRef(RowKey(1, 2), device = DeviceKey("external_primary", "v1", 42))
    val merged = device.uploadedAs(RemoteId(3, 4))
    assertEquals(device, merged)
    assertEquals(setOf(device), setOf(merged))
    assertTrue(merged.isMerged)
    assertEquals(device.device, merged.device)
  }

  @Test
  fun `a row never changes its server asset`() {
    val remote = AssetRef(RowKey(1, 2), remote = RemoteId(3, 4))
    assertThrows(IllegalArgumentException::class.java) { remote.uploadedAs(RemoteId(5, 6)) }
    assertEquals(RemoteId(3, 4), remote.uploadedAs(RemoteId(3, 4)).remote)
  }

  @Test
  fun `two rows are different photos even with one id, and an asset is somewhere`() {
    assertNotEquals(AssetRef(RowKey(1, 1), RemoteId(0, 1)), AssetRef(RowKey(1, 2), RemoteId(0, 1)))
    assertThrows(IllegalArgumentException::class.java) { AssetRef(RowKey(1, 1)) }
  }

  @Test
  fun `device ids of two store versions are different keys`() {
    assertNotEquals(DeviceKey("external_primary", "v1", 42), DeviceKey("external_primary", "v2", 42))
  }
}
