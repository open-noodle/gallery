package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.api.TaskId
import de.opennoodle.gallery.core.api.TaskKind
import de.opennoodle.gallery.core.api.TaskProgress
import de.opennoodle.gallery.core.api.TaskState
import de.opennoodle.gallery.core.backup.GlobalReason
import de.opennoodle.gallery.core.backup.Source
import de.opennoodle.gallery.core.backup.StandbyBucket
import de.opennoodle.gallery.core.backup.UploadKind
import de.opennoodle.gallery.core.backup.UploadingFile
import de.opennoodle.gallery.core.model.AppError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cards, notices and the numbers beside them. */
class ProblemsTest {
  private val fine = SystemFacts()

  private fun problems(reason: GlobalReason?, system: SystemFacts = fine) = problems(situation(totals(ready = 1), reason), system)

  @Test
  fun `what is in the way has a card`() {
    assertEquals(
      mapOf(
        GlobalReason.SignedOut to Problem.SignedOut, GlobalReason.SignedOutByServer to Problem.SignedOut, GlobalReason.NoPhotoAccess to Problem.NoPhotos,
        GlobalReason.NeedsLocation to Problem.Location, GlobalReason.DeviceFull to Problem.StorageFull, GlobalReason.LocalNetworkNotAllowed to Problem.LocalNetwork,
        GlobalReason.NetworkNotApproved to Problem.NewNetwork, GlobalReason.NotThisServer to Problem.WrongServer, GlobalReason.CannotReadServer to Problem.UpdateApp,
        GlobalReason.QuotaFull to Problem.Quota,
      ).entries.associate { it.key to listOf(it.value) },
      GlobalReason.entries.associateWith { problems(it) }.filterValues { it.isNotEmpty() },
    )
    assertEquals(emptyList<Problem>(), problems(null))
  }

  @Test
  fun `every problem can be seen, one after the other in a fixed order`() {
    val seen = States.values.flatMap { (situation, system) -> problems(situation, system) }.toSet()
    assertEquals(Problem.entries.toSet(), seen)
    for ((situation, system) in States.values) problems(situation, system).let { assertEquals(it.distinct(), it) }
  }

  @Test
  fun `a server that is away is a problem after a day, and no problem without a network`() {
    fun away(hours: Int, offline: Boolean = false) =
      problems(situation(totals(ready = 1), GlobalReason.ServerUnreachable, checkedAt = NOW - hours * 3_600_000L, link = States.getValue("server-away").first.link!!.copy(offline = offline)), fine)
    assertEquals(emptyList<Problem>(), away(23))
    assertEquals(listOf(Problem.Server), away(24))
    assertEquals(emptyList<Problem>(), away(24, offline = true))
  }

  @Test
  fun `what Android does is only a problem while backup is on`() {
    val limits = SystemFacts(backgroundRestricted = true, hibernates = true, notifications = false)
    assertEquals(listOf(Problem.Battery, Problem.Hibernation, Problem.Notifications), problems(situation(totals()), limits))
    assertEquals(emptyList<Problem>(), problems(situation(totals(), GlobalReason.Off), limits))
    assertEquals(emptyList<Problem>(), problems(situation(null, GlobalReason.Off, albums = emptyList()), limits))
    assertEquals(listOf(Problem.SignedOut), problems(situation(null, GlobalReason.SignedOut), limits))
  }

  @Test
  fun `the channel that tells of problems may be turned off by itself`() {
    assertEquals(listOf(Problem.Notifications), problems(situation(), SystemFacts(problemNotices = false)))
  }

  @Test
  fun `standby is said when it holds backup up, and not that Android saves battery as with any app`() {
    fun standby(bucket: StandbyBucket, good: Long? = null, optimized: Boolean = true, waiting: Int = 1) =
      problems(situation(totals(ready = waiting), goodAt = good), SystemFacts(bucket = bucket, batteryOptimized = optimized))
    for (bucket in listOf(StandbyBucket.Active, StandbyBucket.WorkingSet, StandbyBucket.Frequent, StandbyBucket.Unknown)) assertEquals(emptyList<Problem>(), standby(bucket))
    for (bucket in listOf(StandbyBucket.Rare, StandbyBucket.Restricted)) assertEquals(listOf(Problem.Standby), standby(bucket))
    assertEquals(listOf(Problem.Standby), standby(StandbyBucket.Active, NOW - STALE_AFTER))
    assertEquals(emptyList<Problem>(), standby(StandbyBucket.Active, NOW - STALE_AFTER, optimized = false))
    assertEquals(emptyList<Problem>(), standby(StandbyBucket.Active, NOW - STALE_AFTER, waiting = 0))
  }

  @Test
  fun `a card that is out matters when one of its albums is chosen`() {
    val out = album("SD", 20, mounted = false)
    fun problems(chosen: Boolean) = problems(
      situation(missing = setOf("1234"), albums = SomeAlbums + if (chosen) out.copy(selection = de.opennoodle.gallery.core.api.AlbumSelection.Selected) else out), fine,
    )
    assertEquals(listOf(Problem.CardOut), problems(true))
    assertEquals(emptyList<Problem>(), problems(false))
  }

  // Notices

  private val failed = situation(totals(10, failing = 2, unreadable = 1))

  @Test
  fun `a notice is told once, and again when there is more of it`() {
    val first = notice(failed, Told(), visible = false)
    assertEquals(BackupNotice.Failed(3, 10), first)
    assertNull(notice(failed, Told(first), visible = false))
    assertNull("fewer is no news", notice(situation(totals(10, failing = 1)), Told(first), visible = false))
    assertEquals(BackupNotice.Failed(4, 10), notice(situation(totals(10, failing = 4)), Told(first), visible = false))
  }

  @Test
  fun `nothing is told while a screen shows it, with backup off, or of what passes by itself`() {
    assertNull(notice(failed, Told(), visible = true))
    assertNull(notice(situation(totals(failing = 2), GlobalReason.Off), Told(), visible = false))
    assertNull("nobody's backup", notice(situation(null, GlobalReason.SignedOutByServer, enabled = false), Told(), visible = false))
    for (reason in GlobalReason.entries) {
      val told = notice(situation(totals(ready = 1), reason), Told(), visible = false)
      val expected = setOf(
        GlobalReason.NoPhotoAccess, GlobalReason.NeedsLocation, GlobalReason.DeviceFull, GlobalReason.LocalNetworkNotAllowed, GlobalReason.QuotaFull, GlobalReason.CannotReadServer,
        GlobalReason.NotThisServer, GlobalReason.SignedOutByServer,
      )
      assertEquals("$reason", reason in expected, told is BackupNotice.Blocked)
    }
    assertNull(notice(Situation.Unknown, Told(), visible = false))
  }

  @Test
  fun `a notice goes when it is not so any more`() {
    val told = Told(BackupNotice.Failed(3, 10))
    assertFalse(isOver(failed, told))
    assertFalse("not known", isOver(Situation.Unknown, told))
    assertTrue(isOver(situation(totals(10)), told))
    val quota = Told(BackupNotice.Blocked(Case.QuotaFull))
    assertFalse(isOver(situation(totals(ready = 1), GlobalReason.QuotaFull), quota))
    assertFalse("not yet known", isOver(situation(null, GlobalReason.Checking), quota))
    assertTrue(isOver(situation(totals()), quota))
    assertTrue(isOver(situation(totals(), goodAt = NOW), Told(BackupNotice.Stale(NOW - 9 * DAY, 5))))
    assertFalse(isOver(situation(totals(ready = 1), goodAt = NOW - 9 * DAY), Told(BackupNotice.Stale(NOW - 9 * DAY, 5))))
    assertFalse(isOver(failed, Told()))
  }

  @Test
  fun `what was told is remembered across processes, and what cannot be read is nothing`() {
    for (notice in listOf(null, BackupNotice.Failed(3, 10), BackupNotice.Blocked(Case.QuotaFull), BackupNotice.Stale(NOW, 5))) {
      assertEquals(Told(notice), Told.decode(Told(notice).encode()))
    }
    for (text in listOf("", "failed", "failed x 1", "blocked Nothing", "stale 1", "of later")) assertEquals(text, Told(), Told.decode(text))
  }

  @Test
  fun `the stale alarm looks again before it tells, and tells once`() {
    fun stale(since: Long, waiting: Int = 5, wanted: Boolean = true, told: Told = Told(), reason: GlobalReason? = GlobalReason.NoUnmeteredNetwork) =
      staleNotice(situation(totals(ready = waiting), reason, goodAt = since), told, wanted)
    val since = NOW - STALE_AFTER
    assertEquals(BackupNotice.Stale(since, 5), stale(since))
    assertNull("a late alarm", stale(since + 1))
    assertNull("put right meanwhile", stale(since, waiting = 0))
    assertNull("not wanted", stale(since, wanted = false))
    assertNull("off", stale(since, reason = GlobalReason.Off))
    assertNull("told", stale(since, told = Told(BackupNotice.Stale(since, 3))))
    assertEquals("another time", BackupNotice.Stale(since, 5), stale(since, told = Told(BackupNotice.Stale(since - DAY, 3))))
    assertNull("never known", staleNotice(situation(totals(ready = 5)), Told(), wanted = true))
  }

  @Test
  fun `photos that cannot be read keep the backup stale, and are what the stale notice counts`() {
    // Found on iOS: with nothing else waiting the notice had nothing to count and said nothing, however long they stayed off.
    val since = NOW - STALE_AFTER
    assertEquals(BackupNotice.Stale(since, 2), staleNotice(situation(totals(unreadable = 2), goodAt = since), Told(), wanted = true))
    assertEquals(BackupNotice.Stale(since, 5), staleNotice(situation(totals(ready = 3, unreadable = 2), goodAt = since), Told(), wanted = true))
    assertNull("told once for that time", staleNotice(situation(totals(unreadable = 2), goodAt = since), Told(BackupNotice.Stale(since, 2)), wanted = true))
  }

  @Test
  fun `a backup that was never whole is stale from when it was turned on`() {
    // The alarm went off for it, and the notice was dropped: those stuck from the start (only some photos allowed, a first video
    // that never finishes, no Wi-Fi) were never told.
    val armed = NOW - STALE_AFTER
    assertEquals(BackupNotice.Stale(armed, 5), staleNotice(situation(totals(ready = 5), armedAt = armed), Told(), wanted = true))
    assertNull("not yet", staleNotice(situation(totals(ready = 5), armedAt = armed + 1), Told(), wanted = true))
    assertEquals("once whole, from then", BackupNotice.Stale(armed - DAY, 5), staleNotice(situation(totals(ready = 5), goodAt = armed - DAY, armedAt = armed - 9 * DAY), Told(), wanted = true))
  }

  private fun task(id: String, state: TaskState, kind: TaskKind = TaskKind.Upload) = TaskProgress(TaskId(kind, id), id, state)

  @Test
  fun `uploads somebody asked for are one notification`() {
    assertNull(uploadNotice(emptyList()))
    assertNull(uploadNotice(listOf(task("a", TaskState.Done()), task("b", TaskState.Failed(AppError.Gone)), task("c", TaskState.Cancelled))))
    assertNull(uploadNotice(listOf(task("a", TaskState.Waiting, TaskKind.Download))))
    assertEquals(UploadNotice(0, 0, 1, null), uploadNotice(listOf(task("a", TaskState.Waiting))))
    assertEquals(
      UploadNotice(1, 1, 4, .375f),
      uploadNotice(
        listOf(
          task("a", TaskState.Done()), task("b", TaskState.Running(50, 100)), task("c", TaskState.Waiting), task("d", TaskState.Failed(AppError.Gone)), task("e", TaskState.Cancelled),
          task("f", TaskState.Running(1, 2), TaskKind.Share),
        ),
      ),
    )
  }

  // Speed

  private fun file(id: Long, sent: Long) = UploadingFile(Source.Shared(id), "$id", sent, 100_000, UploadKind.Automatic)

  @Test
  fun `the speed is that of the last seconds, of all together`() {
    val speed = Speed()
    assertNull(speed.update(listOf(file(1, 0)), 0))
    assertNull("too short to tell", speed.update(listOf(file(1, 500)), 500))
    assertEquals(1_000L, speed.update(listOf(file(1, 1_000)), 1_000))
    assertEquals(1_500L, speed.update(listOf(file(1, 2_000), file(2, 1_000)), 2_000))
    // Through and replaced: what it had sent was counted.
    assertEquals(1_333L, speed.update(listOf(file(2, 2_000)), 3_000))
    for (t in 4L..20L) speed.update(listOf(file(2, 2_000)), t * 1_000)
    assertEquals("it stands still", 0L, speed.update(listOf(file(2, 2_000)), 21_000))
    assertNull(speed.update(emptyList(), 22_000))
    assertNull("another one begins anew", speed.update(listOf(file(3, 70_000)), 23_000))
  }

  @Test
  fun `one that starts over has sent what it has sent since`() {
    val speed = Speed()
    speed.update(listOf(file(1, 50_000)), 0)
    assertEquals(2_000L, speed.update(listOf(file(1, 2_000)), 1_000))
  }
}
