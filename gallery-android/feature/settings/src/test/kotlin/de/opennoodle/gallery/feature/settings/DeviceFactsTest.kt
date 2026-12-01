package de.opennoodle.gallery.feature.settings

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.HashCounts
import de.opennoodle.gallery.core.api.HashFailure
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.api.HashStatus
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.api.IndexStatus
import de.opennoodle.gallery.core.api.MediaAccess
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceFactsTest {
  private fun album(name: String?, count: Int, camera: Boolean, selection: AlbumSelection, mounted: Boolean) =
    DeviceAlbum(DeviceAlbumId("v", "$name"), name, camera, count, null, null, selection, mounted)

  @Test
  fun `everything that can be wrong is said, and nothing about what is not`() {
    val calm = DeviceIndexState(
      IndexStatus(DeviceAccess(MediaAccess.Full, true), IndexPhase.UpToDate, 0, 0, emptySet()),
      HashStatus(HashPhase.UpToDate, HashCounts(3, 0, 0, emptyMap())), listOf(album("Camera", 3, true, AlbumSelection.None, true)),
    )
    assertEquals(
      listOf(
        "access: Full", "originals: true", "index: UpToDate", "completed: 1970-01-01T00:00:00Z", "files: 3", "hashing: UpToDate", "hashed: 3",
        "waiting: 0", "album: Camera 3 None camera shown",
      ),
      facts(calm),
    )
    val trouble = DeviceIndexState(
      IndexStatus(DeviceAccess(MediaAccess.Partial, false), IndexPhase.Failed(mapOf("card" to "broken")), null, 2, setOf("card")),
      HashStatus(HashPhase.NeedsMediaLocation, HashCounts(0, 1, 4, mapOf(HashFailure.Stalled to 2))),
      listOf(album(null, 1, false, AlbumSelection.Excluded, false)),
    )
    assertEquals(
      listOf(
        "access: Partial", "originals: false", "index: Failed card: broken", "completed: never", "files: 1", "skipped: 2", "not mounted: card",
        "hashing: NeedsMediaLocation", "hashed: 0", "waiting: 1", "rechecking: 4", "failed: Stalled 2", "album: / 1 Excluded not mounted",
      ),
      facts(trouble),
    )
    assertEquals("index: Scanning v 7", facts(calm.copy(index = calm.index.copy(phase = IndexPhase.Scanning("v", 7))))[2])
  }
}
