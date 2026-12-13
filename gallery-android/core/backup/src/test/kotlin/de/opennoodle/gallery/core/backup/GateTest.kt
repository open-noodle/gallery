package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.UnverifiedNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What is in the way of all photos at once. */
class GateTest {
  private val free = GateFacts(
    SignedIn.Yes, enabled = true, DeviceAccess(MediaAccess.Full, true), journalWritable = true, localNetworkAllowed = true, ServerLink("a", ServerState.Reachable),
    NetworkKind.Unmetered, NetworkRules(), checking = false, held = false, serverTrouble = false, quotaFull = false, batteryLow = false,
  )

  /** The first that holds is the reason. */
  private val inOrder: List<Pair<GlobalReason, GateFacts.() -> GateFacts>> = listOf(
    GlobalReason.SignedOutByServer to { copy(signedIn = SignedIn.EndedByServer) },
    GlobalReason.SignedOut to { copy(signedIn = SignedIn.No) },
    GlobalReason.Off to { copy(enabled = false) },
    GlobalReason.Paused to { copy(paused = true) },
    GlobalReason.NoPhotoAccess to { copy(access = DeviceAccess(MediaAccess.None, true)) },
    GlobalReason.NeedsLocation to { copy(access = access.copy(originals = false)) },
    GlobalReason.DeviceFull to { copy(journalWritable = false) },
    GlobalReason.LocalNetworkNotAllowed to { copy(localNetworkAllowed = false) },
    GlobalReason.NetworkNotApproved to { copy(link = link!!.copy(unverifiedNetwork = UnverifiedNetwork("n"))) },
    GlobalReason.Offline to { copy(link = link!!.copy(offline = true)) },
    GlobalReason.NotThisServer to { copy(link = link!!.copy(notThisServer = true)) },
    GlobalReason.ServerUnreachable to { copy(link = link!!.copy(state = ServerState.Unreachable)) },
    GlobalReason.CannotReadServer to { copy(held = true) },
    GlobalReason.Checking to { copy(checking = true) },
    GlobalReason.ServerTrouble to { copy(serverTrouble = true) },
    GlobalReason.QuotaFull to { copy(quotaFull = true) },
    GlobalReason.NoUnmeteredNetwork to { copy(network = NetworkKind.Metered) },
    GlobalReason.BatteryLow to { copy(batteryLow = true) },
    GlobalReason.NotCharging to { copy(notCharging = true) },
  )

  @Test
  fun `nothing is in the way when nothing is`() {
    for (kind in UploadKind.entries) assertNull(globalReason(free, kind))
    assertNull(globalReason(free.copy(link = null), UploadKind.Automatic))
    assertNull("not known is not unreachable", globalReason(free.copy(link = ServerLink("a")), UploadKind.Automatic))
    assertNull("only some photos is no reason to upload none", globalReason(free.copy(access = DeviceAccess(MediaAccess.Partial, true)), UploadKind.Automatic))
  }

  @Test
  fun `every reason, for each kind of upload`() {
    val automaticOnly = setOf(
      GlobalReason.Off, GlobalReason.Paused, GlobalReason.CannotReadServer, GlobalReason.Checking, GlobalReason.NoUnmeteredNetwork, GlobalReason.BatteryLow,
      GlobalReason.NotCharging,
    )
    val libraryOnly = setOf(GlobalReason.NoPhotoAccess, GlobalReason.NeedsLocation)
    for ((reason, apply) in inOrder) for (kind in UploadKind.entries) {
      val expected = reason.takeUnless { reason in automaticOnly && kind != UploadKind.Automatic || reason in libraryOnly && kind == UploadKind.Shared }
      assertEquals("$reason for $kind", expected, globalReason(free.apply(), kind))
    }
    assertEquals(GlobalReason.entries.toSet(), inOrder.map { it.first }.toSet())
    assertEquals(GlobalReason.Offline, globalReason(free.copy(network = NetworkKind.None), UploadKind.Shared))
  }

  @Test
  fun `of any two the one that has to be put right first`() {
    for ((i, first) in inOrder.withIndex()) for (second in inOrder.drop(i + 1)) {
      // These two are values of one fact.
      if (first.first == GlobalReason.SignedOutByServer && second.first == GlobalReason.SignedOut) continue
      val facts = second.second(free).let(first.second)
      assertEquals("${first.first} before ${second.first}", first.first, globalReason(facts, UploadKind.Automatic))
    }
  }

  @Test
  fun `mobile data is allowed for photos and for videos apart`() {
    for (photos in listOf(false, true)) for (videos in listOf(false, true)) for (network in NetworkKind.entries) {
      val facts = free.copy(network = network, rules = NetworkRules(photos, videos))
      fun reason(type: DeviceFileType) = globalReason(facts, UploadKind.Automatic, type)
      fun expected(allowed: Boolean) = when {
        network == NetworkKind.None -> GlobalReason.Offline
        network == NetworkKind.Unmetered || allowed -> null
        else -> GlobalReason.NoUnmeteredNetwork
      }
      assertEquals(expected(photos), reason(DeviceFileType.Image))
      assertEquals(expected(videos), reason(DeviceFileType.Video))
      assertEquals("for all only when it is for both", if (expected(photos) != null && expected(videos) != null) expected(false) else null, globalReason(facts, UploadKind.Automatic))
    }
  }

  @Test
  fun `the pause grows from five seconds to a day, and a clock that was set back ends it`() {
    assertEquals(listOf(5L, 20, 80, 320, 1280, 5120, 20480, 81920, 86400, 86400), (1..10).map { Backoff.wait(it) / 1000 })
    assertEquals(Backoff.LONGEST, Backoff.wait(Int.MAX_VALUE))
    assertEquals(Backoff.FIRST, Backoff.wait(0))
    assertEquals(listOf(21_600L, 86_400, 86_400), (1..3).map { Backoff.wait(it, Backoff.REJECTED) / 1000 })
    assertEquals(false, Backoff.isDue(now = 1_999, failedAt = 1_000, nextAt = 2_000))
    assertEquals(true, Backoff.isDue(now = 2_000, failedAt = 1_000, nextAt = 2_000))
    assertEquals("set back to before the failure", true, Backoff.isDue(now = 999, failedAt = 1_000, nextAt = 2_000))
    assertEquals("a failure noted while the clock was ahead", true, Backoff.isDue(now = 1_000, failedAt = 0, nextAt = 1_001 + Backoff.LONGEST))
    assertEquals(false, Backoff.isDue(now = 1_000, failedAt = 0, nextAt = 1_000 + Backoff.LONGEST))
  }
}
