package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerKind
import de.opennoodle.gallery.core.rest.patient
import de.opennoodle.gallery.testing.ContractFixtures
import de.opennoodle.gallery.testing.ContractServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Library Cleanup against what the real server answered (`mobile/test/fixtures/cleanup_contract`, recorded by the e2e spec
 * `gallery-cleanup-contract.e2e-spec.ts`). Each test walks one flow of the Flutter tests through the real sessions and the real client;
 * the strict server answers only a request that a fixture not served yet records, so a request that differs in a query, a body or its
 * order fails. Together the walks serve all 76 fixtures, which [ALL_SERVED] holds.
 */
class CleanupContractTest {
  @get:Rule val folder = TemporaryFolder()

  /** The ids of every fixture by their seed labels (`asset:q1`). */
  private val ids: Map<String, RemoteId> = File(System.getProperty("gallery.contracts.dir"), "cleanup_contract").listFiles { f -> f.extension == "json" }!!
    .flatMap { file -> (Json.parseToJsonElement(file.readText()).jsonObject["ids"] as? JsonObject).orEmpty().entries }
    .associate { (id, label) -> label.jsonPrimitive.content to RemoteId.parse(id)!! }

  private fun id(label: String) = ids[label] ?: error("no fixture names $label")
  private fun asset(label: String) = id("asset:$label")
  private fun blurry(n: Int) = asset("blurry-${n.toString().padStart(2, '0')}")

  private val me = RemoteId(1, 1)

  /** Restores and stacks as the requests the app's mutations make (as `MutationServer` takes them). */
  private class HttpActions(private val transport: HttpTransport) : CleanupActions {
    var changes = 0

    override suspend fun restore(ids: List<RemoteId>): AppError? = send("POST", listOf("trash", "restore", "assets"), "ids", ids)

    override suspend fun stack(ids: List<RemoteId>): AppError? = send("POST", listOf("stacks"), "assetIds", ids)

    override fun changed() {
      changes++
    }

    private suspend fun send(method: String, path: List<String>, name: String, ids: List<RemoteId>): AppError? = try {
      transport.execute(ApiRequest(method, path, body = buildJsonObject { putJsonArray(name) { ids.forEach { add(JsonPrimitive("$it")) } } }.toString()))
      null
    } catch (e: AppException) {
      e.error
    }
  }

  private class Walk(val hub: CleanupHub, val actions: HttpActions, val scope: CoroutineScope)

  private fun walk(
    vararg names: String,
    kind: ServerKind = ServerKind.Gallery,
    trashOn: Boolean = true,
    strict: Boolean = true,
    block: suspend Walk.(ContractServer) -> Unit,
  ): List<String> = runBlocking {
    val server = ContractServer(ContractFixtures.load(File(System.getProperty("gallery.contracts.dir"), "cleanup_contract")) { it in names }, once = true)
    server.start()
    // One thread, as on screen: everything the sessions do runs on this loop.
    val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[kotlinx.coroutines.Job]))
    try {
      val transport = HttpTransport(OkHttpClient().patient(), { server.endpoint.toHttpUrl() })
      val hub = CleanupHub(scope, LiveCleanupServer({ transport }) { "Europe/Lisbon" }, MarksStore({ folder.root }), me, { kind }, { trashOn })
      Walk(hub, HttpActions(transport), scope).block(server)
      if (strict) assertEquals("unmatched requests", emptyList<String>(), server.dispatcher.unmatched)
      served += server.dispatcher.served
      server.dispatcher.served
    } finally {
      scope.cancel()
      server.stop()
    }
  }

  private fun Walk.rewind(monthDay: Int) = hub.session(SessionKey(CleanupQueue.Rewind, monthDay), actions, null, {})

  @Test
  fun `probe, rewind, apply and stop, undo, resume, finish, Blurry, apply, undo, filters`() {
    val served = walk(
      "010-calendar", "020-rewind-815-years", "021-rewind-815-2022", "022-rewind-815-2020", "030-in-spaces-q2", "031-commit-apply-and-stop", "032-restore-q2",
      "040-rewind-815-years-resumed", "041-rewind-815-2022-resumed", "042-rewind-815-2020-resumed", "050-in-spaces-q1", "051-in-spaces-q1-again",
      "052-commit-finish-day", "053-calendar-after-finish", "060-blurry-page-1", "061-blurry-page-2", "062-blurry-page-3", "063-blurry-page-4",
      "070-in-spaces-blurry", "071-commit-blurry", "072-restore-blurry", "073-blurry-dark-strict",
    ) { server ->
      val support = hub.probe().await()
      val calendar = (support as Support.Supported).calendar!!
      assertEquals(366, calendar.days.size)
      assertTrue(calendar.day(1224)!!.reviewed)
      assertFalse(calendar.day(815)!!.reviewed)
      assertEquals(listOf("010-calendar"), server.dispatcher.served)

      // The rewind of 15 August: the years, then each year, newest first.
      val session = rewind(815)
      session.settled()
      assertEquals(listOf(2022 to 2, 2020 to 3), session.state.value.years.map { it.year to it.photos.size })
      assertEquals(listOf("p1", "p2", "q1", "q2", "q3").map(::asset), session.state.value.photos.map { it.id })

      session.keep(asset("p1"))
      session.favorite(asset("p2"))
      session.trash(asset("q2"))
      val stopped = session.applyAndStop()
      assertEquals(ApplyStatus.Applied, stopped.status)
      assertEquals(listOf(asset("q2")), stopped.trashed)
      assertFalse(stopped.dayCompleted)
      assertEquals(listOf("030-in-spaces-q2", "031-commit-apply-and-stop"), server.dispatcher.served.drop(4))
      assertEquals(listOf(asset("q2")), session.restoreTrashed(stopped))
      assertEquals("032-restore-q2", server.dispatcher.served.last())
      assertEquals(1, actions.changes)

      // Again: what was decided is skipped, and the restored photo is back.
      val again = rewind(815)
      again.settled()
      assertEquals(2, again.state.value.alreadyDone)
      assertEquals(listOf("q1", "q2", "q3").map(::asset), again.state.value.photos.map { it.id })

      // q1 is in a shared space: declining commits nothing; confirming commits once, with the day.
      again.trash(asset("q1"))
      assertEquals(ApplyStatus.Cancelled, again.finishDay(keepTheRest = true) { false }.status)
      assertEquals("050-in-spaces-q1", server.dispatcher.served.last())
      assertEquals(mapOf(asset("q1") to Mark.Trash), again.state.value.marks)
      var asked: TrashCheck? = null
      val finished = again.finishDay(keepTheRest = true) {
        asked = it
        true
      }
      assertEquals(1, asked!!.inSpaces)
      assertTrue(finished.dayCompleted)
      assertEquals(listOf(asset("q1")), finished.trashed)
      assertEquals(listOf("051-in-spaces-q1-again", "052-commit-finish-day", "053-calendar-after-finish"), server.dispatcher.served.drop(11))
      val after = (hub.support.value as Support.Supported).calendar!!
      assertTrue(after.day(815)!!.reviewed)
      assertEquals(2, after.daysReviewed)

      // Blurry, four a page: three pages open, the fourth comes as ten cards remain.
      var savedFilters: CleanupFilters? = null
      val queue = hub.session(SessionKey(CleanupQueue.Blurry), actions, CleanupFilters(), { savedFilters = it }, pageSize = 4, withCount = false)
      queue.settled()
      assertEquals(listOf("060-blurry-page-1", "061-blurry-page-2", "062-blurry-page-3"), server.dispatcher.served.drop(14))
      assertEquals(12, queue.state.value.photos.size)
      queue.trash(blurry(1))
      queue.trash(blurry(2))
      queue.settled()
      assertEquals("063-blurry-page-4", server.dispatcher.served.last())
      assertEquals(13, queue.state.value.photos.size)
      assertFalse(queue.state.value.hasMore)
      assertEquals(BlurReason.Blurry, queue.state.value.photos.first().reason)
      assertEquals(BlurReason.Dark, queue.state.value.photos.last().reason)

      queue.favorite(blurry(3))
      queue.keep(blurry(4))
      queue.keep(blurry(5))
      queue.undo()
      assertEquals(listOf(1, 2, 3, 4).map(::blurry), queue.state.value.marks.keys.toList())
      val applied = queue.applyAndStop()
      assertEquals(listOf(blurry(1), blurry(2)), applied.trashed)
      assertEquals(listOf("070-in-spaces-blurry", "071-commit-blurry"), server.dispatcher.served.drop(18))
      assertEquals(listOf(blurry(1), blurry(2)), queue.restoreTrashed(applied))
      assertEquals("072-restore-blurry", server.dispatcher.served.last())

      val strict = CleanupFilters(strictness = Strictness.Strict, reason = BlurReason.Dark, hideFaces = false)
      queue.setFilters(strict)
      assertEquals(strict, queue.state.value.filters)
      assertEquals("073-blurry-dark-strict", server.dispatcher.served.last())
      assertEquals(listOf("dark-2.png", "dark-1.png"), queue.state.value.photos.map { it.fileName })
      assertEquals(strict, savedFilters)
    }
    assertEquals(22, served.size)
  }

  @Test
  fun `a server without cleanup answers the probe 404, and nothing else is asked, now or when Library opens again`() {
    walk("011-calendar-no-cleanup") { server ->
      assertEquals(Support.Unsupported, hub.probe().await())
      assertEquals(Support.Unsupported, hub.probe().await())
      assertEquals(listOf("GET /api/cleanup/calendar"), server.dispatcher.requests)
    }
  }

  @Test
  fun `a stock Immich server is never asked anything, nor one whose version is not known yet`() {
    walk(kind = ServerKind.Stock) { server ->
      assertEquals(Support.Unsupported, hub.probe().await())
      assertEquals(emptyList<String>(), server.dispatcher.requests)
    }
    walk(kind = ServerKind.Unknown) { server ->
      assertEquals(Support.Unknown, hub.probe().await())
      assertEquals(emptyList<String>(), server.dispatcher.requests)
    }
  }

  @Test
  fun `the overview of an ordinary day, with quick wins and the trash, then Start`() {
    val day = 1224
    walk("010-calendar", "012-overview-count-space-hogs", "013-overview-count-bursts", "014-overview-count-screenshots", "015-overview-count-duplicates",
      "016-overview-count-blurry", "017-overview-cover-blurry", "018-overview-trash", "019a-overview-rewind-1224-years", "019b-overview-rewind-1224-2021",
      "019c-rewind-1224-years", "019d-rewind-1224-2021",
    ) { server ->
      hub.probe().await()
      // The Library row's subtitle: today's years, which the overview then reuses.
      assertEquals(listOf(RewindYear(2021, 1)), hub.yearsOf(day).await())
      val overview = hub.overview { day }
      overview.start()
      overview.refreshed()
      val state = overview.state.value
      val ready = state.day as DayState.Ready
      assertEquals(1, ready.photoCount)
      assertEquals(2021, ready.busiest!!.year)
      assertNull(ready.photos!!.resume)
      assertTrue(state.calendar!!.day(day)!!.reviewed)
      assertEquals(CleanupQueue.quickWins, state.shownQuickWins)
      assertEquals(13, (state.counts[CleanupQueue.Blurry] as CountState.Loaded).count.count)
      assertTrue((state.counts[CleanupQueue.Screenshots] as CountState.Loaded).count.isAnalysing)
      assertEquals(setOf(CleanupQueue.Blurry), state.covers.keys)
      assertEquals(13169L, state.couldFree)
      assertNotNull(state.trash)
      assertEquals(10, server.dispatcher.served.size)

      val session = rewind(day)
      session.settled()
      // Reviewed before: its one photo was kept then, so the rewind has it done and nothing left to decide.
      assertEquals(0, session.state.value.photos.size)
      assertEquals(1 to 1, session.state.value.decided to session.state.value.total)
      assertEquals("Madrid", (overview.state.value.day as DayState.Ready).photos!!.city)
      assertEquals(listOf("019c-rewind-1224-years", "019d-rewind-1224-2021"), server.dispatcher.served.takeLast(2))
    }
  }

  @Test
  fun `with marks kept for the day, the overview reads every year and says where the rewind resumes`() {
    walk("010-calendar", "012-overview-count-space-hogs", "013-overview-count-bursts", "014-overview-count-screenshots", "015-overview-count-duplicates",
      "016-overview-count-blurry", "017-overview-cover-blurry", "018-overview-trash", "020-rewind-815-years", "021-rewind-815-2022", "022-rewind-815-2020",
      "023-rewind-815-years-from-overview", "024-rewind-815-2022-from-overview", "025-rewind-815-2020-from-overview",
    ) { server ->
      hub.store.save(MarksStore.rewindKey(me, 815), MarkBook().apply { mark(asset("p1"), Mark.Keep) })
      hub.probe().await()
      val overview = hub.overview { 815 }
      overview.start()
      overview.refreshed()
      val ready = overview.state.value.day as DayState.Ready
      assertEquals(Resume(1, 5), ready.photos!!.resume)
      val session = rewind(815)
      session.settled()
      assertTrue(session.state.value.restored)
      assertEquals(mapOf(asset("p1") to Mark.Keep), session.state.value.marks)
      assertEquals(1, session.state.value.decided)
      assertEquals(14, server.dispatcher.served.size)
    }
  }

  @Test
  fun `the details of a photo come from the asset and its albums`() {
    walk("100-details-asset-q2", "101-details-albums-q2") {
      val details = hub.server.details(asset("q2"))
      assertNotNull(details.camera)
      assertEquals("q2.png", details.fileName)
      assertEquals(listOf("Summer"), hub.server.albumsOf(asset("q2")))
    }
  }

  @Test
  fun `21 June in the grid, a favourite, a trash, keep the rest, finish`() {
    walk("010-calendar", "110-rewind-621-years", "111-rewind-621-2024", "112-rewind-621-2019", "113-in-spaces-r1", "114-commit-finish-621", "115-calendar-after-621") { server ->
      hub.probe().await() // with the support known, a finished day reads the calendar again
      val session = rewind(621)
      session.settled()
      assertEquals(listOf(2024, 2019), session.state.value.years.map { it.year })
      session.cycle(asset("s1"))
      session.cycle(asset("s1"))
      session.cycle(asset("r1"))
      session.cycle(asset("r1"))
      session.cycle(asset("r1"))
      session.keepTheRest(2024)
      session.keepTheRest(2019)
      assertEquals(mapOf(asset("s1") to Mark.Favorite, asset("r1") to Mark.Trash, asset("r2") to Mark.Keep, asset("s2") to Mark.Keep), session.state.value.marks)
      val result = session.finishDay()
      assertTrue(result.dayCompleted)
      assertEquals(listOf("113-in-spaces-r1", "114-commit-finish-621", "115-calendar-after-621"), server.dispatcher.served.takeLast(3))
    }
  }

  @Test
  fun `Blurry, filters, paging on, three marks, apply, undo the trash`() {
    walk(
      "200-queues-blurry-count", "201-queues-blurry-page-1", "202-queues-blurry-page-2", "203-queues-blurry-page-3", "204-queues-blurry-reason-count",
      "205-queues-blurry-reason-page-1", "206-queues-blurry-reason-page-2", "207-queues-blurry-reason-page-3", "208-queues-blurry-reason-page-4",
      "209-queues-in-spaces-blurry", "210-queues-commit-blurry", "211-queues-restore-blurry",
    ) { server ->
      val queue = hub.session(SessionKey(CleanupQueue.Blurry), actions, CleanupFilters(), {}, pageSize = 4)
      queue.settled()
      assertEquals(16, queue.state.value.count!!.count)
      assertEquals(12, queue.state.value.photos.size)
      queue.setFilters(CleanupFilters(reason = BlurReason.Blurry))
      queue.settled()
      assertEquals(13, queue.state.value.count!!.count)
      assertEquals(12, queue.state.value.photos.size)
      queue.trash(blurry(13))
      queue.favorite(blurry(14))
      queue.keep(blurry(15))
      queue.settled()
      assertEquals("208-queues-blurry-reason-page-4", server.dispatcher.served.last())
      val applied = queue.applyAndStop()
      assertEquals(listOf(blurry(13)), applied.trashed)
      assertEquals(listOf(blurry(13)), queue.restoreTrashed(applied))
      assertEquals(12, server.dispatcher.served.size)
    }
  }

  @Test
  fun `Screenshots, three marked for trash at once, applied`() {
    walk("220-queues-screenshots-count", "221-queues-screenshots-page-1", "222-queues-in-spaces-screenshots", "223-queues-commit-screenshots") { server ->
      val queue = hub.session(SessionKey(CleanupQueue.Screenshots), actions, CleanupFilters(), {}, pageSize = 4)
      queue.settled()
      assertEquals(4, queue.state.value.photos.size)
      queue.markMany(listOf("shot-1", "shot-2", "shot-3").map(::asset), Mark.Trash)
      assertTrue(queue.applyAndStop().isApplied)
      assertEquals(listOf(asset("shot-4")), queue.state.value.photos.map { it.id })
      assertEquals(4, server.dispatcher.served.size)
    }
  }

  @Test
  fun `Space hogs, the web's defaults, then every type from 50 MiB`() {
    walk("230-queues-space-hogs-count", "231-queues-space-hogs-page-1", "232-queues-space-hogs-all-count", "233-queues-space-hogs-all-page-1") { server ->
      val queue = hub.session(SessionKey(CleanupQueue.SpaceHogs), actions, CleanupFilters(), {}, pageSize = 4)
      queue.settled()
      assertEquals(2, queue.state.value.photos.size)
      assertTrue(queue.state.value.photos.all { it.isVideo })
      queue.setFilters(CleanupFilters(type = HogType.All, minSize = 52_428_800))
      queue.settled()
      assertEquals(3, queue.state.value.photos.size)
      assertEquals(4, server.dispatcher.served.size)
    }
  }

  @Test
  fun `Bursts, one series as set, one changed, one stacked, applied once, the trash undone`() {
    walk("300-bursts-count", "301-bursts-page-1", "302-bursts-in-spaces", "303-bursts-commit", "304-bursts-stack", "305-bursts-restore") { server ->
      val bursts = hub.series(CleanupQueue.Bursts, actions, pageSize = 4)
      bursts.settled()
      val (a, b, c) = bursts.state.value.series
      assertEquals(3, bursts.state.value.count!!.count)
      assertEquals(SeriesOutcome(OutcomeKind.KeepTrash, 1, 2), bursts.state.value.marks.outcome(a))
      assertTrue(bursts.applySeries(a.id))
      bursts.flip(b.id, asset("burst-b1"))
      assertEquals(SeriesOutcome(OutcomeKind.KeepTrash, 2, 1), bursts.state.value.marks.outcome(b))
      assertTrue(bursts.applySeries(b.id))
      assertTrue(bursts.stackSeries(c.id))
      assertEquals(3, bursts.state.value.pending)
      val applied = bursts.apply()
      assertTrue(applied.isApplied)
      assertEquals(listOf("burst-a1", "burst-a3", "burst-b2").map(::asset), applied.trashed)
      assertEquals(emptyList<CleanupSeries>(), bursts.state.value.series)
      assertEquals(applied.trashed, bursts.restoreTrashed(applied))
      // Back with the frames that came back, while two remain: a's two trashed frames.
      assertEquals(listOf(a.id), bursts.state.value.series.map { it.id })
      assertEquals(6, server.dispatcher.served.size)
    }
  }

  @Test
  fun `Duplicates, the suggestion, a changed group, one not duplicates, and every copy is never trashed`() {
    walk("310-duplicates-list", "311-duplicates-in-spaces", "312-duplicates-resolve", "313-duplicates-dismiss", "314-duplicates-restore") { server ->
      val duplicates = hub.series(CleanupQueue.Duplicates, actions)
      duplicates.settled()
      val (a, b, c) = duplicates.state.value.series
      assertEquals(listOf(id("duplicate:a"), id("duplicate:b"), id("duplicate:c")), listOf(a.id, b.id, c.id))
      assertTrue(duplicates.applySeries(a.id))
      duplicates.flip(b.id, asset("dup-b2"))
      assertEquals(OutcomeKind.Refused, duplicates.state.value.marks.outcome(b).kind)
      assertFalse("every copy trashed is refused", duplicates.applySeries(b.id))
      duplicates.flip(b.id, asset("dup-b3"))
      assertTrue(duplicates.applySeries(b.id))
      duplicates.pick(c.id, SeriesPick.Instead)
      assertEquals(OutcomeKind.Dismiss, duplicates.state.value.marks.outcome(c).kind)
      assertTrue(duplicates.applySeries(c.id))
      val applied = duplicates.apply()
      assertTrue(applied.isApplied)
      assertEquals(listOf("dup-a1", "dup-b1", "dup-b2").map(::asset), applied.trashed)
      assertEquals(applied.trashed, duplicates.restoreTrashed(applied))
      assertEquals(5, server.dispatcher.served.size)
    }
  }

  @Test
  fun `the strict server takes no completeMonthDay on an apply and stop`() {
    walk("031-commit-apply-and-stop", strict = false) { server ->
      val e = runCatching { hub.server.commit(CleanupQueue.Rewind, listOf(asset("q2")), listOf(asset("p2")), listOf(asset("p1")), 815) }.exceptionOrNull()
      assertTrue(e is AppException)
      assertEquals(1, server.dispatcher.unmatched.size)
      assertEquals(emptyList<String>(), server.dispatcher.served)
    }
  }

  companion object {
    private val served = mutableSetOf<String>()

    /** Every recorded fixture is served by some walk above. Runs after them; on its own it says nothing. */
    @JvmStatic
    @AfterClass
    fun `ALL_SERVED`() {
      val all = File(System.getProperty("gallery.contracts.dir"), "cleanup_contract").listFiles { f -> f.extension == "json" }!!.map { it.nameWithoutExtension }.toSet()
      if (served.isNotEmpty() && served.size > 60) assertEquals("fixtures no walk serves", emptySet<String>(), all - served)
    }
  }
}

/** Until every section of the overview has answered. */
private suspend fun OverviewModel.refreshed() {
  while (true) {
    val s = state.value
    val day = s.day as? DayState.Ready
    val covered = CleanupQueue.covered.all { q -> (s.counts[q] as? CountState.Loaded)?.count?.count?.let { it == 0 || q in s.covers } ?: (s.counts[q] != CountState.Loading) }
    if (s.calendar != null && day?.photos != null && covered && (!s.trashEnabled || s.trash != null)) {
      kotlinx.coroutines.delay(50)
      return
    }
    kotlinx.coroutines.delay(10)
  }
}
