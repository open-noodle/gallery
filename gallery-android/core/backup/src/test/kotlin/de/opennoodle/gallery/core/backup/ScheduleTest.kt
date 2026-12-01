package de.opennoodle.gallery.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which jobs there are, and when. */
class ScheduleTest {
  private val now = 1_000_000_000L
  private val on = BackupSettings(enabled = true)
  private val some = Outlook(on, null, null, waiting = 3, unhashed = 0, confirming = 0, manual = 0, fruitless = 0, NetworkKind.Unmetered, now)
  private val minute = 60_000L

  private fun upload(outlook: Outlook) = Schedule.upload(outlook, "me")

  private fun blocked(reason: GlobalReason, fruitless: Int = 1) = some.copy(stop = Stop.Blocked(reason), fruitless = fruitless)

  @Test
  fun `nothing is scheduled to upload when there is nothing to do, or nobody wants it`() {
    assertNull(upload(some.copy(waiting = 0)))
    assertNull(upload(some.copy(settings = BackupSettings())))
    assertNull(upload(some.copy(stop = Stop.SessionOver)))
    assertNotNull(upload(some))
    assertNotNull("what has no checksum may be new", upload(some.copy(waiting = 0, unhashed = 1)))
    assertNotNull("what was uploaded is confirmed", upload(some.copy(waiting = 0, confirming = 1)))
  }

  @Test
  fun `the network is what the rules ask for, and a job that is not for it does not begin`() {
    for (photos in listOf(false, true)) for (videos in listOf(false, true)) {
      val spec = upload(some.copy(settings = on.copy(rules = NetworkRules(photos, videos))))!!
      assertEquals(if (photos || videos) NetworkNeed.Any else NetworkNeed.Unmetered, spec.network)
    }
  }

  @Test
  fun `videos that wait for an unmetered network do not begin a job over mobile data again and again`() {
    val rest = some.copy(settings = on.copy(rules = NetworkRules(photosOnMobileData = true)), stop = Stop.Done, network = NetworkKind.Metered)
    assertEquals(NetworkNeed.Unmetered to now, upload(rest)!!.let { it.network to it.at })
    assertEquals(NetworkNeed.Any, upload(rest.copy(nextAt = now + 1))!!.network)
    assertEquals(NetworkNeed.Any, upload(rest.copy(stop = null))!!.network)
    assertEquals(NetworkNeed.Any, upload(rest.copy(settings = on.copy(rules = NetworkRules(true, true))))!!.network)
  }

  @Test
  fun `charging and battery are asked of automatic backup only`() {
    val spec = upload(some.copy(settings = on.copy(chargingOnly = true)))!!
    assertTrue(spec.charging && spec.batteryNotLow)
    assertFalse(upload(some)!!.charging)
    val manual = upload(some.copy(settings = on.copy(chargingOnly = true), manual = 1))!!
    assertEquals(listOf(false, false, NetworkNeed.Any), listOf(manual.charging, manual.batteryNotLow, manual.network))
    assertNotNull("also with backup off", upload(some.copy(settings = BackupSettings(), manual = 1)))
  }

  @Test
  fun `after a run, when the next one may begin`() {
    assertEquals(now, upload(some)!!.at)
    assertEquals(now, upload(some.copy(stop = Stop.Budget))!!.at)
    assertEquals("there are checksums to be made", now, upload(some.copy(stop = Stop.Done, unhashed = 5))!!.at)
    assertEquals("failures wait for a job of their own for a while", now + 15 * minute, upload(some.copy(stop = Stop.Done, nextAt = now + 5_000))!!.at)
    assertEquals(now + 90 * minute, upload(some.copy(stop = Stop.Done, nextAt = now + 90 * minute))!!.at)
    assertEquals(now + 15 * minute, upload(some.copy(stop = Stop.Done))!!.at)
  }

  @Test
  fun `every reason, and whether a job can do anything about it`() {
    val constraint = setOf(GlobalReason.Offline, GlobalReason.NoUnmeteredNetwork, GlobalReason.BatteryLow, GlobalReason.NotCharging)
    val server = setOf(
      GlobalReason.ServerUnreachable, GlobalReason.NotThisServer, GlobalReason.ServerTrouble, GlobalReason.NetworkNotApproved, GlobalReason.Checking,
    )
    for (reason in GlobalReason.entries) {
      val at = upload(blocked(reason))?.at
      when (reason) {
        in constraint -> assertEquals("$reason", now, at)
        in server -> assertEquals("$reason", now + minute, at)
        GlobalReason.Paused -> assertEquals(now, at)
        else -> assertNull("$reason is the user's", at)
      }
    }
    for (stop in listOf(null, Stop.Done, Stop.Blocked(GlobalReason.Paused))) {
      val paused = some.copy(stop = stop, settings = on.copy(pausedUntil = now + 1_234))
      assertEquals(now + 1_234, upload(paused)!!.at)
      assertEquals("what is asked for goes on", NetworkNeed.Any, upload(paused.copy(manual = 1))!!.network)
      assertTrue(upload(paused.copy(manual = 1))!!.at != now + 1_234)
    }
  }

  @Test
  fun `what is in vain is done less and less often, at least every hour`() {
    fun waits(reason: GlobalReason) = (1..7).map { (upload(blocked(reason, it))!!.at - now) / minute }
    assertEquals(listOf(1L, 5, 15, 60, 60, 60, 60), waits(GlobalReason.ServerUnreachable))
    // The first time a constraint of the job stands for it; a job that began all the same knows better.
    assertEquals(listOf(0L, 1, 5, 15, 60, 60, 60), waits(GlobalReason.NoUnmeteredNetwork))
  }

  @Test
  fun `signed out there is nothing, and off there is no watching for photos`() {
    assertEquals(emptyList<JobSpec>(), Schedule.plan(null, on, upload(some)))
    assertEquals(listOf(RunKind.Periodic, RunKind.Charging), Schedule.plan("me", BackupSettings(), null).map { it.kind })
    val plan = Schedule.plan("me", on, upload(some))
    assertEquals(listOf(RunKind.NewPhotos, RunKind.Periodic, RunKind.Charging, RunKind.Upload), plan.map { it.kind })
    assertEquals("a reboot keeps the periodic ones alone", listOf(RunKind.Periodic, RunKind.Charging), plan.filter { it.persisted }.map { it.kind })
    assertEquals("checksums need no network", NetworkNeed.None, plan.single { it.kind == RunKind.Periodic }.network)
    assertEquals("a job without a network is one Android 16 lets wait", NetworkNeed.Any, plan.single { it.kind == RunKind.NewPhotos }.network)
    assertEquals(listOf(6L, 1L), plan.mapNotNull { it.periodMillis }.map { it / 3_600_000 })
    assertTrue(plan.single { it.kind == RunKind.Charging }.charging)
  }

  @Test
  fun `the delay is the user's, for each there is`() {
    for (seconds in BackupSettings.DELAYS) {
      val trigger = Schedule.newPhotos("me", on.copy(delaySeconds = seconds))!!.photos!!
      assertEquals(seconds * 1_000L, trigger.delayMillis)
      assertEquals(seconds * 4_000L, trigger.longestMillis)
    }
    assertEquals(listOf(5, 30, 120, 600), BackupSettings.DELAYS)
    assertEquals(30, BackupSettings().delaySeconds)
  }

  // What Android is told

  private fun scheduled(specs: List<JobSpec>) = specs.map { ScheduledJob(it.kind, it.terms, it.at) }

  private fun changes(wanted: List<JobSpec>, scheduled: List<ScheduledJob>, running: Set<RunKind> = emptySet(), keepTransfer: Boolean = true) =
    Schedule.changes(wanted, scheduled, running, keepTransfer)

  @Test
  fun `what is there already is not put again`() {
    val plan = Schedule.plan("me", on, upload(some))
    assertEquals(plan.map { Schedule.Change.Put(it) }, changes(plan, emptyList()))
    assertEquals(emptyList<Schedule.Change>(), changes(plan, scheduled(plan)))
    val again = Schedule.plan("me", on, upload(some.copy(now = now + 5)))
    assertEquals("later is not sooner", emptyList<Schedule.Change>(), changes(again, scheduled(plan)))
    val sooner = plan.map { if (it.kind == RunKind.Upload) it.copy(at = now - 5) else it }
    assertEquals(listOf(RunKind.Upload), changes(sooner, scheduled(plan)).map { (it as Schedule.Change.Put).spec.kind })
  }

  @Test
  fun `what is chosen takes effect at once`() {
    val plan = Schedule.plan("me", on, upload(some))
    fun kinds(settings: BackupSettings, owner: String? = "me") =
      changes(Schedule.plan(owner, settings, owner?.let { Schedule.upload(some.copy(settings = settings), it) }), scheduled(plan)).groupBy({ it is Schedule.Change.Put }) {
        (it as? Schedule.Change.Put)?.spec?.kind ?: (it as Schedule.Change.Cancel).kind
      }
    assertEquals(mapOf(true to listOf(RunKind.NewPhotos)), kinds(on.copy(delaySeconds = 600)))
    assertEquals(mapOf(true to listOf(RunKind.Upload)), kinds(on.copy(chargingOnly = true)))
    assertEquals(mapOf(true to listOf(RunKind.Upload)), kinds(on.copy(rules = NetworkRules(photosOnMobileData = true))))
    assertEquals(mapOf(false to listOf(RunKind.NewPhotos, RunKind.Upload)), kinds(BackupSettings()))
    assertEquals(mapOf(false to plan.map { it.kind }), kinds(on, owner = null))
    assertEquals("another account's jobs are others", mapOf(true to plan.map { it.kind }), kinds(on, owner = "you"))
  }

  /** Over everything there can be: no change ends a job that runs, none begins a second uploader, and after it all is as it should be. */
  @Test
  fun `no change ends what runs or begins a second uploader`() {
    val plans = listOf(
      emptyList(), Schedule.plan("me", BackupSettings(), null), Schedule.plan("me", on, null), Schedule.plan("me", on, upload(some)),
      Schedule.plan("me", on.copy(delaySeconds = 5, chargingOnly = true), upload(some.copy(settings = on.copy(chargingOnly = true)))),
    )
    val transfer = Schedule.transfer("me", on)
    val others = setOf(RunKind.Upload, RunKind.Transfer, RunKind.Service, RunKind.Periodic, RunKind.Charging)
    var cases = 0
    for (wanted in plans) for (there in plans) for (withTransfer in listOf(false, true)) for (keep in listOf(false, true)) for (mask in 0 until (1 shl RunKind.entries.size)) {
      val before = scheduled(there) + if (withTransfer) scheduled(listOf(transfer)) else emptyList()
      val running = RunKind.entries.filter { mask and (1 shl it.ordinal) != 0 && (it == RunKind.Service || before.any { job -> job.kind == it }) }.toSet()
      val changes = changes(wanted, before, running, keep)
      val puts = changes.filterIsInstance<Schedule.Change.Put>().map { it.spec }
      assertTrue("$changes while $running", puts.none { it.kind in running })
      if (running.any { it in others } || withTransfer && keep) assertTrue("$changes while $running", puts.none { it.kind == RunKind.Upload })
      assertTrue(puts.none { it.kind == RunKind.Transfer })
      val cancels = changes.filterIsInstance<Schedule.Change.Cancel>().map { it.kind }
      if (wanted.isEmpty()) assertEquals(before.map { it.kind }.filter { it != RunKind.Transfer || !keep }.toSet(), cancels.toSet())
      else assertTrue("$cancels while $running", cancels.none { it in running && it != RunKind.Transfer })
      assertEquals(changes.size, (puts.map { it.kind } + cancels).toSet().size)
      val after = before.filter { it.kind !in cancels }.associateBy { it.kind } + puts.associate { it.kind to ScheduledJob(it.kind, it.terms, it.at) }
      for (spec in wanted) if (spec.kind !in running && !(spec.kind == RunKind.Upload && (running.any { it in others } || withTransfer && keep))) {
        assertEquals(spec.terms, after[spec.kind]?.terms)
        assertTrue(after.getValue(spec.kind).at <= spec.at || spec.kind != RunKind.Upload)
      }
      cases++
    }
    assertTrue("$cases", cases == 5 * 5 * 4 * 64)
  }
}
