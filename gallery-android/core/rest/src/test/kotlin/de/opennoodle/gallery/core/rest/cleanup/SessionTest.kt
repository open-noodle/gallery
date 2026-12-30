package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** `library_cleanup_session_test.dart`, `library_cleanup_queue_test.dart`, `library_cleanup_support_test.dart`. */
class SessionTest {
  @get:Rule val folder = TemporaryFolder()
  private val server = FakeCleanupServer()
  private val actions = FakeActions()
  private val me = RemoteId(9, 9)
  private var trashOn = true

  private fun <T> run(block: suspend CoroutineScope.(CleanupHub) -> T): T = runBlocking {
    val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
    try {
      scope.block(CleanupHub(scope, server, MarksStore({ folder.root }), me, { ServerKind.Gallery }, { trashOn }))
    } finally {
      scope.cancel()
    }
  }

  private fun CleanupHub.rewind() = session(SessionKey(CleanupQueue.Rewind, 815), actions, null, {})

  private fun CleanupHub.blurry(pageSize: Int = 4) = session(SessionKey(CleanupQueue.Blurry), actions, CleanupFilters(), {}, pageSize, withCount = false)

  private fun day(vararg perYear: Pair<Int, List<CleanupPhoto>>) {
    server.years = perYear.map { (y, p) -> RewindYear(y, p.size) }
    server.photos = perYear.toMap()
  }

  @Test
  fun `the rewind asks for the years, then each year, and skips what an earlier visit decided`() = run { hub ->
    day(2022 to listOf(photo(1, 2022), photo(2, 2022, kept = true)), 2020 to listOf(photo(3)))
    val s = hub.rewind()
    s.settled()
    assertEquals("years 815", server.calls.first())
    assertEquals(setOf("photos 815/2022", "photos 815/2020"), server.calls.drop(1).toSet())
    assertEquals(listOf(rid(1), rid(3)), s.state.value.photos.map { it.id })
    assertEquals(1, s.state.value.alreadyDone)
    assertEquals(1 to 3, s.state.value.decided to s.state.value.total)
  }

  @Test
  fun `a failing load is an error that retry recovers from`() = run { hub ->
    val good = server.years
    server.years = good
    val failing = object : CleanupServer by server {
      var fail = true
      override suspend fun rewindYears(monthDay: Int): List<RewindYear> = if (fail) throw AppException(AppError.Unreachable) else server.rewindYears(monthDay)
    }
    val s = PhotoSession(SessionKey(CleanupQueue.Rewind, 815), this, failing, actions, hub.store, me, { true })
    s.settled()
    assertEquals(Load.Failed(AppError.Unreachable), s.state.value.load)
    failing.fail = false
    s.retry()
    s.settled()
    assertEquals(Load.Ready, s.state.value.load)
  }

  @Test
  fun `marks and undo send nothing, and keep the rest of a year marks only its untouched photos as one step`() = run { hub ->
    day(2022 to listOf(photo(1, 2022), photo(2, 2022)), 2020 to listOf(photo(3), photo(4)))
    val s = hub.rewind()
    s.settled()
    val asked = server.calls.size
    s.trash(rid(1))
    s.keepTheRest(2022)
    assertEquals(mapOf(rid(1) to Mark.Trash, rid(2) to Mark.Keep), s.state.value.marks)
    s.undo()
    assertEquals(mapOf(rid(1) to Mark.Trash), s.state.value.marks)
    assertEquals(asked, server.calls.size)
  }

  @Test
  fun `apply and stop chunks every list at 1000 and never completes the day, what it applied counts as done`() = run { hub ->
    day(2020 to (1..2500).map { photo(it) })
    val s = hub.rewind()
    s.settled()
    s.markMany((1..2100).map(::rid), Mark.Keep)
    s.markMany((2101..2200).map(::rid), Mark.Favorite)
    val result = s.applyAndStop()
    assertTrue(result.isApplied)
    assertEquals(listOf(listOf(0, 100, 1000), listOf(0, 0, 1000), listOf(0, 0, 100)), server.commits.map { c -> (1..3).map { (c[it] as List<*>).size } })
    assertTrue(server.commits.all { it[4] == null })
    assertEquals(2200, s.state.value.alreadyDone)
    assertEquals(300, s.state.value.photos.size)
    assertFalse("nothing trashed, nothing asked", "lookup" in server.calls)
  }

  @Test
  fun `finishing sends completeMonthDay on the last chunk only, also with nothing marked, then reads the calendar again`() = run { hub ->
    day(2020 to (1..1500).map { photo(it) })
    hub.probe().await()
    val s = hub.rewind()
    s.settled()
    s.markMany((1..1500).map(::rid), Mark.Trash)
    assertTrue(s.finishDay { true }.dayCompleted)
    assertEquals(listOf(null, 815), server.commits.map { it[4] })
    assertEquals(2, server.calls.count { it == "calendar" })
    server.commits.clear()
    val empty = hub.rewind()
    empty.settled()
    assertTrue(empty.finishDay().dayCompleted)
    assertEquals(listOf(listOf(CleanupQueue.Rewind, emptyList<RemoteId>(), emptyList<RemoteId>(), emptyList<RemoteId>(), 815)), server.commits)
  }

  @Test
  fun `keep the rest adds every untouched photo to the keeps, skipped ids are reported`() = run { hub ->
    day(2020 to listOf(photo(1), photo(2), photo(3)))
    server.skippedIds = setOf(rid(3))
    val s = hub.rewind()
    s.settled()
    s.favorite(rid(1))
    val result = s.finishDay(keepTheRest = true)
    assertEquals(listOf(rid(2), rid(3)), server.commits.single()[3])
    assertEquals(listOf(rid(3)), result.skipped.map { it.id })
  }

  @Test
  fun `a failed chunk keeps the rest marked and kept on the phone, and says how many went through`() = run { hub ->
    day(2020 to (1..2500).map { photo(it) })
    server.failCommitAt = 1
    val s = hub.rewind()
    s.settled()
    s.markMany((1..2500).map(::rid), Mark.Keep)
    val result = s.applyAndStop()
    assertEquals(ApplyStatus.Failed, result.status)
    assertEquals(1 to 3, result.stepsDone to result.stepsTotal)
    assertEquals(1500, s.state.value.marks.size)
    assertEquals(1500, hub.store.load(MarksStore.rewindKey(me, 815))!!.size)
  }

  @Test
  fun `a queue has no day to finish`() = run { hub ->
    val q = hub.blurry()
    assertTrue(runCatching { q.finishDay() }.exceptionOrNull() is IllegalStateException)
  }

  @Test
  fun `trash in a shared space is confirmed first, and declining or nobody to ask commits nothing`() = run { hub ->
    day(2020 to listOf(photo(1), photo(2)))
    server.inSpaces = setOf(rid(1))
    val s = hub.rewind()
    s.settled()
    s.trash(rid(1))
    var asked: TrashCheck? = null
    assertEquals(ApplyStatus.Cancelled, s.applyAndStop { asked = it; false }.status)
    assertEquals(TrashCheck(1, 1, 0, true), asked)
    assertEquals(ApplyStatus.Cancelled, s.applyAndStop(null).status)
    assertEquals(emptyList<Any>(), server.commits)
    assertEquals(mapOf(rid(1) to Mark.Trash), s.state.value.marks)
    assertTrue(s.applyAndStop { true }.isApplied)
  }

  @Test
  fun `a second apply while one is asking or committing commits nothing and does not throw`() = run { hub ->
    // Bursts: the confirmation is asked before anything is committed; while it is open the session is already applying.
    val bursts = (0 until 2).map { i -> CleanupSeries(rid(500 + i), listOf(photo(10 * i + 1), photo(10 * i + 2)), setOf(rid(10 * i + 2))) }
    server.pages = listOf(QueuePage(emptyList(), bursts, null))
    server.inSpaces = setOf(rid(1))
    val b = hub.series(CleanupQueue.Bursts, actions, 4)
    b.settled()
    assertTrue(b.applySeries(bursts[0].id))
    val answer = CompletableDeferred<Boolean>()
    val first = async { b.apply { answer.await() } }
    yield()
    assertTrue("applying while the question is open", b.state.value.applying != null)
    assertEquals(ApplyStatus.Cancelled, b.apply { true }.status)
    answer.complete(true)
    assertTrue(first.await().isApplied)
    assertEquals(1, server.commits.size)

    // A rewind: the same while its commit is under way.
    day(2020 to listOf(photo(1), photo(2)))
    val s = hub.rewind()
    s.settled()
    s.trash(rid(1))
    val asked = CompletableDeferred<Boolean>()
    val applying = async { s.applyAndStop { asked.await() } }
    yield()
    assertEquals(ApplyStatus.Cancelled, s.applyAndStop { true }.status)
    asked.complete(true)
    assertTrue(applying.await().isApplied)
    assertEquals(2, server.commits.size)
  }

  @Test
  fun `with the trash off the user is always asked, and no undo is offered`() = run { hub ->
    trashOn = false
    day(2020 to listOf(photo(1)))
    val s = hub.rewind()
    s.settled()
    s.trash(rid(1))
    var asked: TrashCheck? = null
    val result = s.applyAndStop { asked = it; true }
    assertFalse(asked!!.trashEnabled)
    assertFalse(result.undoable)
    assertEquals(emptyList<RemoteId>(), s.restoreTrashed(result))
    assertTrue(actions.restored.isEmpty())
  }

  @Test
  fun `external photos are confirmed even with the trash on, a failed lookup commits nothing, no trash asks nothing`() = run { hub ->
    day(2020 to listOf(photo(1), photo(2)))
    server.external = setOf(rid(1))
    val s = hub.rewind()
    s.settled()
    s.trash(rid(1))
    var asked: TrashCheck? = null
    s.applyAndStop { asked = it; false }
    assertEquals(1, asked!!.external)
    server.lookupFails = true
    assertEquals(ApplyStatus.LookupFailed, s.applyAndStop { true }.status)
    assertTrue(server.commits.isEmpty())
    s.discard()
    s.keep(rid(2))
    val lookups = server.calls.count { it == "lookup" }
    assertTrue(s.applyAndStop().isApplied)
    assertEquals(lookups, server.calls.count { it == "lookup" })
  }

  @Test
  fun `the lookup is asked in chunks of 1000, and both counts are summed`() = run { hub ->
    day(2020 to (1..1500).map { photo(it) })
    server.inSpaces = setOf(rid(1), rid(1200))
    server.external = setOf(rid(1300))
    val s = hub.rewind()
    s.settled()
    s.markMany((1..1500).map(::rid), Mark.Trash)
    var asked: TrashCheck? = null
    s.applyAndStop { asked = it; false }
    assertEquals(listOf(1000, 500), server.lookups.map { it.size })
    assertEquals(TrashCheck(1500, 2, 1, true), asked)
  }

  @Test
  fun `the trash undo restores exactly what the server trashed, back in its place`() = run { hub ->
    day(2020 to listOf(photo(1), photo(2), photo(3)))
    server.skippedIds = setOf(rid(3))
    val s = hub.rewind()
    s.settled()
    s.trash(rid(1))
    s.trash(rid(3))
    s.keep(rid(2))
    val result = s.applyAndStop()
    assertEquals(listOf(rid(1)), result.trashed)
    assertEquals(emptyList<CleanupPhoto>(), s.state.value.photos)
    assertEquals(listOf(rid(1)), s.restoreTrashed(result))
    assertEquals(listOf(listOf(rid(1))), actions.restored)
    assertEquals(listOf(rid(1)), s.state.value.photos.map { it.id })
  }

  @Test
  fun `marks are kept as they are made and come back in a new session, only for photos still there`() = run { hub ->
    day(2020 to listOf(photo(1), photo(2)))
    val s = hub.rewind()
    s.settled()
    s.trash(rid(1))
    s.keep(rid(2))
    s.settled()
    hub.store.load(MarksStore.rewindKey(me, 815)) // the saves before it are written
    day(2020 to listOf(photo(1)))
    val again = hub.rewind()
    again.settled()
    assertTrue(again.state.value.restored)
    assertEquals(mapOf(rid(1) to Mark.Trash), again.state.value.marks)
    // Another user, another day: nothing.
    val other = PhotoSession(SessionKey(CleanupQueue.Rewind, 815), this, server, actions, hub.store, RemoteId(1, 2), { true })
    other.settled()
    assertFalse(other.state.value.restored)
  }

  @Test
  fun `applied and discarded marks leave the phone`() = run { hub ->
    day(2020 to listOf(photo(1), photo(2)))
    val s = hub.rewind()
    s.settled()
    s.keep(rid(1))
    s.applyAndStop()
    assertNull(hub.store.load(MarksStore.rewindKey(me, 815)))
    s.trash(rid(2))
    s.discard()
    hub.store.load("flush")
    assertNull(hub.store.load(MarksStore.rewindKey(me, 815)))
  }

  private fun pages(vararg sizes: Int): List<QueuePage> {
    var n = 0
    return sizes.mapIndexed { i, size -> QueuePage((1..size).map { photo(++n) }, emptyList(), if (i < sizes.size - 1) "${i + 1}" else null) }
  }

  @Test
  fun `a queue pages with the web's filters and the cursor as ten cards remain, short pages chain, a null cursor stops`() = run { hub ->
    server.pages = pages(4, 2, 4, 4, 4)
    val q = hub.blurry()
    q.settled()
    assertEquals(
      listOf("page blurry - 4 hideFaces=true,reason=all,strictness=balanced", "page blurry 1 4 hideFaces=true,reason=all,strictness=balanced"),
      server.calls.take(2),
    )
    assertEquals("as many as make more than ten", 14, q.state.value.photos.size)
    q.markMany((1..3).map(::rid), Mark.Keep)
    q.settled()
    assertEquals("eleven left: not yet", 14, q.state.value.photos.size)
    q.keep(rid(4))
    q.settled()
    assertEquals(18, q.state.value.photos.size)
    assertFalse(q.state.value.hasMore)
    val asked = server.calls.size
    q.markMany((5..18).map(::rid), Mark.Trash)
    q.settled()
    assertEquals(asked, server.calls.size)
  }

  @Test
  fun `a later page that fails is said, and the cards loaded stay`() = run { hub ->
    server.pages = pages(4, 4, 4)
    server.pageFails = setOf(1)
    val q = hub.blurry()
    q.settled()
    assertEquals(Load.Ready, q.state.value.load)
    assertEquals(4, q.state.value.photos.size)
    assertEquals(AppError.Unreachable, q.state.value.pagingError)
  }

  @Test
  fun `Space hogs sends its type and size, Screenshots and Bursts send none`() = run { hub ->
    hub.session(SessionKey(CleanupQueue.SpaceHogs), actions, CleanupFilters(), {}, 4, withCount = false).settled()
    hub.session(SessionKey(CleanupQueue.Screenshots), actions, CleanupFilters(), {}, 4, withCount = false).settled()
    assertEquals(listOf("page space_hogs - 4 minSize=104857600,type=video", "page screenshots - 4 none"), server.calls)
  }

  @Test
  fun `killed with marks, a queue reads on to the page they sit in and restores them, a mark for a photo gone is dropped`() = run { hub ->
    server.pages = pages(4, 4, 4, 4, 4)
    hub.store.save(MarksStore.queueKey(me, CleanupQueue.Blurry), MarkBook().apply { mark(rid(18), Mark.Trash); mark(rid(99), Mark.Keep) })
    val q = hub.blurry()
    q.settled()
    assertEquals(20, q.state.value.photos.size)
    assertEquals(mapOf(rid(18) to Mark.Trash), q.state.value.marks)
    assertTrue(q.state.value.restored)
  }

  @Test
  fun `a queue applies under its own queue, never with a day, and applied photos leave it`() = run { hub ->
    server.pages = pages(12)
    val q = hub.blurry()
    q.settled()
    q.trash(rid(1))
    q.favorite(rid(2))
    val result = q.applyAndStop()
    assertEquals(listOf(CleanupQueue.Blurry, listOf(rid(1)), listOf(rid(2)), emptyList<RemoteId>(), null), server.commits.single())
    assertEquals(10, q.state.value.photos.size)
    assertTrue(result.undoable)
    assertEquals(1, actions.changes)
  }

  @Test
  fun `series - bursts commit their frames and stack, duplicates resolve in batches of 10 and dismiss`() = run { hub ->
    val bursts = (0 until 3).map { i -> CleanupSeries(rid(500 + i), listOf(photo(10 * i + 1), photo(10 * i + 2)), setOf(rid(10 * i + 2))) }
    server.pages = listOf(QueuePage(emptyList(), bursts, null))
    val b = hub.series(CleanupQueue.Bursts, actions, 4)
    b.settled()
    assertTrue(b.applySeries(bursts[0].id))
    b.skip(bursts[1].id)
    assertTrue(b.stackSeries(bursts[2].id))
    assertEquals(2, b.state.value.pending)
    b.apply()
    assertEquals(listOf(CleanupQueue.Bursts, listOf(rid(1)), emptyList<RemoteId>(), listOf(rid(2)), null), server.commits.single())
    assertEquals(listOf(listOf(rid(22), rid(21))), actions.stacked)
    assertEquals("the skipped one stays", listOf(bursts[1].id), b.state.value.series.map { it.id })

    server.duplicateGroups = (0 until 60).map { i -> CleanupSeries(rid(2000 + i), listOf(photo(3000 + 2 * i), photo(3001 + 2 * i)), setOf(rid(3000 + 2 * i))) }
    val d = hub.series(CleanupQueue.Duplicates, actions)
    d.settled()
    d.keepSuggestionForAll()
    d.pick(server.duplicateGroups[0].id, SeriesPick.Instead)
    assertEquals(60, d.state.value.pending)
    d.apply()
    assertEquals(listOf(10, 10, 10, 10, 10, 9), server.resolved.map { it.size })
    assertEquals(listOf(server.duplicateGroups[0].id), server.dismissed)
  }

  private suspend fun decidedDuplicates(hub: CleanupHub, count: Int): SeriesSession {
    server.duplicateGroups = (0 until count).map { i -> CleanupSeries(rid(2000 + i), listOf(photo(3000 + 2 * i), photo(3001 + 2 * i)), setOf(rid(3000 + 2 * i))) }
    return hub.series(CleanupQueue.Duplicates, actions).also {
      it.settled()
      it.keepSuggestionForAll()
    }
  }

  @Test
  fun `duplicates whose answer was lost leave the list as far as the server got, and the rest can be applied again`() = run { hub ->
    val d = decidedDuplicates(hub, 15)
    server.losesAnswerAfter = 4
    val lost = d.apply()
    assertEquals(ApplyStatus.Failed, lost.status)
    assertEquals(AppError.Unreachable, lost.error)
    assertEquals("only what the server said it trashed can be undone", emptyList<RemoteId>(), lost.trashed)
    assertEquals(server.duplicateGroups.drop(4).map { it.id }, d.state.value.series.map { it.id })
    assertEquals(11, d.state.value.pending)

    val again = d.apply()
    assertEquals(ApplyStatus.Applied, again.status)
    assertEquals(11, again.trashed.size)
    assertTrue(d.state.value.series.isEmpty())
  }

  @Test
  fun `duplicates resolved elsewhere do not keep the rest of their request from being resolved`() = run { hub ->
    val d = decidedDuplicates(hub, 12)
    server.finished += server.duplicateGroups.take(3).map { it.id }
    val result = d.apply()
    assertEquals(ApplyStatus.Applied, result.status)
    assertEquals(listOf(10, 7, 2), server.resolved.map { it.size })
    assertEquals(9, result.trashed.size)
    assertTrue(d.state.value.series.isEmpty())
  }

  @Test
  fun `a refused request is not sent again when the list cannot be read`() = run { hub ->
    val d = decidedDuplicates(hub, 3)
    val stale = server.duplicateGroups[0].id
    server.finished += stale
    server.duplicatesFail = true
    val result = d.apply()
    assertEquals(ApplyStatus.Failed, result.status)
    assertEquals(1, server.resolved.size)
    assertEquals("nothing is dropped unless the server says so", 3, d.state.value.pending)
  }

  @Test
  fun `the server kind decides whether to ask, and the placeholder waits`() {
    assertEquals(ServerKind.Gallery, ServerKind.of(Triple(3, 0, 0), setOf("SharedSpacesV1")))
    assertEquals(ServerKind.Stock, ServerKind.of(Triple(9, 0, 0), setOf("AssetsV1")))
    assertEquals(ServerKind.Unknown, ServerKind.of(null, null))
    assertEquals(ServerKind.Unknown, ServerKind.of(Triple(0, 0, 0), null))
    assertEquals(ServerKind.Stock, ServerKind.of(Triple(5, 0, 0), null))
    assertEquals(ServerKind.Gallery, ServerKind.of(Triple(5, 2, 0), null))
  }

  @Test
  fun `a refused probe is no for good, a network failure is no for now and asked again`() = run { hub ->
    server.calendarAnswer = { throw AppException(AppError.Forbidden) }
    assertEquals(Support.Unsupported, hub.probe().await())
    hub.probe().await()
    assertEquals(1, server.calls.count { it == "calendar" })
    val other = CleanupHub(this, server, hub.store, me, { ServerKind.Gallery }, { true })
    server.calendarAnswer = { throw AppException(AppError.Unreachable) }
    assertEquals(Support.Unavailable, other.probe().await())
    server.calendarAnswer = { CleanupCalendar(emptyList(), 2, 3) }
    assertTrue(other.probe().await() is Support.Supported)
    other.probe().await()
    assertEquals(3, server.calls.count { it == "calendar" })
  }

  @Test
  fun `known from before, the server's absence leaves Cleanup there and says it needs the server`() = run { hub ->
    server.calendarAnswer = { throw AppException(AppError.Offline) }
    val remembering = CleanupHub(this, server, hub.store, me, { ServerKind.Gallery }, { true }, remembered = { true })
    assertEquals(Support.Supported(null), remembering.probe().await())
  }

  @Test
  fun `the next day is the next unreviewed one with photos, wrapping at the year's end`() {
    val days = listOf(CalendarDay(101, 3, false), CalendarDay(815, 2, false), CalendarDay(816, 0, false), CalendarDay(817, 4, true), CalendarDay(1231, 1, false))
    assertEquals(1231, nextUnreviewedDay(days, 815))
    assertEquals(101, nextUnreviewedDay(days, 1231))
    assertNull(nextUnreviewedDay(listOf(CalendarDay(815, 2, false), CalendarDay(816, 0, false)), 815))
    assertEquals(29, daysIn(2))
    assertNull(rewindMinutes(7))
    assertEquals(1, rewindMinutes(8))
    assertEquals(RewindYear(2021, 3), busiestYear(listOf(RewindYear(2019, 3), RewindYear(2021, 3), RewindYear(2020, 1))))
    val scale = ShadeScale(listOf(0, 1, 2, 3, 4, 100))
    // Quartiles of 1, 2, 3, 4, 100: 2, 3 and 4.
    assertEquals(listOf(0, 1, 1, 2, 3, 4), listOf(0, 1, 2, 3, 4, 100).map(scale::level))
  }
}
