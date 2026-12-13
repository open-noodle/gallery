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
import de.opennoodle.gallery.core.backup.BackgroundHealth
import de.opennoodle.gallery.core.backup.BackgroundReport
import de.opennoodle.gallery.core.backup.BackgroundRun
import de.opennoodle.gallery.core.backup.InterruptedBy
import de.opennoodle.gallery.core.backup.Interruption
import de.opennoodle.gallery.core.backup.NotificationAccess
import de.opennoodle.gallery.core.backup.RunEnd
import de.opennoodle.gallery.core.backup.RunEnded
import de.opennoodle.gallery.core.backup.RunKind
import de.opennoodle.gallery.core.backup.ScheduledJob
import de.opennoodle.gallery.core.backup.StandbyBucket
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

  @Test
  fun `what runs without a screen, what is in its way, and why it ended`() {
    val calm = DeviceIndexState(
      IndexStatus(DeviceAccess(MediaAccess.Full, true), IndexPhase.UpToDate, 0, 0, emptySet()), HashStatus(HashPhase.UpToDate, HashCounts.None), emptyList(),
    )
    val plain = facts(calm)
    val state = calm.copy(
      background = BackgroundReport(
        listOf(ScheduledJob(RunKind.Periodic, "", 0), ScheduledJob(RunKind.Upload, "", 1_000)), setOf(RunKind.Upload),
        listOf(
          BackgroundRun(2, RunKind.Upload, 5_000, "Rare metered", null, null, 1, 0),
          BackgroundRun(1, RunKind.Transfer, 1_000, "Active", 2_000, RunEnd(RunEnded.Stopped, "10"), 3, 1),
        ),
        Interruption(9_000, InterruptedBy.ForceStop), null,
      ),
      health = BackgroundHealth(
        NotificationAccess.CanAsk, batteryExempt = false, restricted = true, StandbyBucket.Rare, hibernates = true, localNetworkAllowed = false, dataSaver = true,
      ),
    )
    assertEquals(
      plain + listOf(
        "notifications: CanAsk", "standby bucket: Rare", "battery optimization: applies", "restricted by the user", "hibernates when unused", "data saver",
        "local network not allowed", "all backed up: never", "could not run since 1970-01-01T00:00:09Z: ForceStop",
        "job: Upload from 1970-01-01T00:00:01Z running", "job: Periodic", "run: Upload 1970-01-01T00:00:05Z Rare metered", "  runs, 1 uploaded, 0 failed",
        "run: Transfer 1970-01-01T00:00:01Z Active", "  Stopped 10, 3 uploaded, 1 failed",
      ),
      facts(state),
    )
    val fine = BackgroundHealth(
      NotificationAccess.Granted, batteryExempt = true, restricted = false, StandbyBucket.Active, hibernates = false, localNetworkAllowed = true, dataSaver = false,
    )
    assertEquals(plain + listOf("notifications: Granted", "standby bucket: Active", "battery optimization: exempt"), facts(calm.copy(health = fine)))
  }
}
