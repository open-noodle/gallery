package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.thumbhashColor
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.search.Results
import de.opennoodle.gallery.core.rest.search.ResultsSource
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchPage
import de.opennoodle.gallery.core.rest.search.SearchState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID

/** The search source of iOS (`SearchTimelineTests`), on Android's lazy months. */
@OptIn(ExperimentalCoroutinesApi::class)
class ResultsIndexTest {
  private val berlin = ZoneId.of("Europe/Berlin")
  private val hash = Base64.getDecoder().decode("1QcSHQRnh493V4dIh4eXh1h4kJUI")

  /** Taken at noon of that wall-clock day, in a zone two hours ahead. */
  private fun hit(n: Int, day: LocalDate, video: Boolean = false, favorite: Boolean = false, uploaded: LocalDate? = null, wall: Boolean = true, length: Long? = null): SearchHit {
    val noon = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 12 * 3_600_000L
    return SearchHit(
      UUID(0x1000L + n, n.toLong()).toString(), null, video, if (wall) noon else null, favorite, hash, length, null, "timeline", 1.5f,
      takenAt = noon - 2 * 3_600_000L, uploadedAt = uploaded?.let { it.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 23 * 3_600_000L },
    )
  }

  private fun day(text: String) = LocalDate.parse(text)
  private fun days(index: ResultsIndex) = index.snapshot!!.days.map { LocalDate.ofEpochDay(it.toLong()).toString() }
  private fun keys(index: ResultsIndex) = index.snapshot!!.let { s -> (0 until s.size).map(s::key) }

  private val june = (1..3).map { hit(it, LocalDate.of(2024, 6, 10 - it)) }
  private val may = (4..5).map { hit(it, LocalDate.of(2024, 5, 3), video = it == 4, favorite = it == 5) }
  private val browse = Results(source = ResultsSource.Timeline, buckets = listOf(SearchBucket("2024-06-01", 3), SearchBucket("2024-05-01", 2), SearchBucket("2024-04-01", 7)), total = 12, forState = SearchState(), round = 1)

  private fun TestScope.work() = CoroutineScope(StandardTestDispatcher(testScheduler))

  /** Answers pages as a server would, and counts what it was asked. */
  private class Pages(val pages: List<List<SearchHit>>) {
    val asked = mutableListOf<Int>()
    var failing = false
    val read: suspend (Int) -> SearchPage = { number ->
      asked += number
      if (failing) throw AppException(AppError.Unreachable)
      SearchPage(pages.getOrElse(number - 1) { emptyList() }, if (number < pages.size) number + 1 else null)
    }

    /** The answer's first page, as the engine brings it. */
    fun first(order: SearchOrder = SearchOrder.Relevance, source: ResultsSource = ResultsSource.Smart): Results {
      asked += 1
      return Results(source = source, hits = pages.first(), nextPage = if (pages.size > 1) 2 else null, order = order, forState = SearchState(), round = 1)
    }
  }

  @Test
  fun `the whole answer is there at once, its months read first, then where the grid asks`() = runTest {
    val asked = mutableListOf<String>()
    val index = ResultsIndex(browse, work()) { month ->
      asked += month
      when (month) {
        "2024-06-01" -> june
        "2024-05-01" -> may
        else -> emptyList()
      }
    }
    assertEquals(12, index.snapshot!!.size)
    assertTrue(TimelineCapability.Days in index.capabilities)
    advanceUntilIdle()
    assertEquals(listOf("2024-06-01", "2024-05-01"), asked)
    val shown = index.snapshot!!
    assertEquals("the read months, then April's stand-ins", 3 + 2 + 7, shown.size)
    assertEquals(june.map { ResultsIndex.keyOf(it) }, (0 until 3).map(shown::key))
    assertEquals(LocalDate.of(2024, 6, 9).toEpochDay().toInt(), shown.days[0])
    assertEquals(TileFlags.ON_SERVER or TileFlags.VIDEO, shown.flags[3])
    assertEquals(TileFlags.ON_SERVER or TileFlags.FAVORITE, shown.flags[4])
    assertEquals("a stand-in sits on its month's first day", LocalDate.of(2024, 4, 1).toEpochDay().toInt(), shown.days[5])
    assertTrue(index.details(listOf(shown.key(5))).isEmpty())
    advanceUntilIdle()
    assertEquals("asking for a stand-in reads its month", "2024-04-01", asked.last())
    assertEquals(5, index.snapshot!!.size)
    assertEquals(june[0].id, index.idOf(shown.key(0)).toString())
    assertEquals("what the viewer swipes through: the read photos in order", (june + may).map { it.id }, index.shownIds().map { "$it" }.take(5))
    assertEquals(june[0].id, index.details(listOf(shown.key(0))).single().ref.remote.toString())
  }

  @Test
  fun `a month is read only where the grid asks for it, so reading one does not read the rest one after another`() = runTest {
    val asked = mutableListOf<String>()
    val many = browse.copy(buckets = (1..9).map { SearchBucket("2024-0$it-01", 3) }.reversed())
    val index = ResultsIndex(many, work()) { month -> asked += month; emptyList() }
    advanceUntilIdle()
    val first = asked.toList()
    val shown = index.snapshot!!
    // A stand-in of the fifth month.
    val fifth = (0 until shown.size).first { shown.key(it).high == ResultsIndex.STAND_IN && (shown.key(it).low ushr 32).toInt() == 4 }
    index.details(listOf(shown.key(fifth)))
    advanceUntilIdle()
    assertEquals(first + "2024-05-01", asked)
  }

  @Test
  fun `at most three months are read at once`() = runTest {
    val many = browse.copy(buckets = (1..9).map { SearchBucket("2024-0$it-01", 1) }.reversed())
    val gate = CompletableDeferred<Unit>()
    var running = 0
    var most = 0
    val index = ResultsIndex(many, work()) { _ ->
      running++
      most = maxOf(most, running)
      gate.await()
      running--
      emptyList()
    }
    val shown = index.snapshot!!
    index.details((0 until shown.size).map(shown::key))
    advanceUntilIdle()
    assertEquals(3, most)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(3, most)
  }

  @Test
  fun `metadata pages stand in the order of their days, newest or oldest first, the server's order within a day`() = runTest {
    for (order in listOf(SearchOrder.Newest, SearchOrder.Oldest)) {
      val page = listOf(hit(1, day("2024-05-01")), hit(2, day("2024-06-03")), hit(3, day("2024-05-02")), hit(4, day("2024-06-03")))
      val pages = Pages(listOf(page))
      val index = ResultsIndex(pages.first(order, ResultsSource.Metadata), work(), page = pages.read) { error("no months") }
      advanceUntilIdle()
      val newest = listOf("2024-06-03", "2024-06-03", "2024-05-02", "2024-05-01")
      assertEquals(if (order == SearchOrder.Newest) newest else newest.reversed(), days(index))
      val june = keys(index).filterIndexed { i, _ -> days(index)[i] == "2024-06-03" }
      assertEquals("within a day, the server's order", listOf(page[1], page[3]).map { ResultsIndex.keyOf(it) }, june)
      assertTrue(TimelineCapability.Days in index.capabilities)
      assertTrue(TimelineCapability.LoadsMore in index.capabilities)
    }
  }

  @Test
  fun `relevance keeps the server's order, each photo with its own day, and offers no days`() = runTest {
    val page = listOf(hit(1, day("2024-05-01")), hit(2, day("2024-06-03")), hit(3, day("2024-06-03")), hit(4, day("2023-01-02")))
    val pages = Pages(listOf(page))
    val index = ResultsIndex(pages.first(), work(), page = pages.read) { error("no months") }
    advanceUntilIdle()
    assertTrue(index.isRanked)
    assertEquals(page.map { ResultsIndex.keyOf(it) }, keys(index))
    assertEquals("what a screen reader says of each", listOf("2024-05-01", "2024-06-03", "2024-06-03", "2023-01-02"), days(index))
    assertEquals("where the day changes, as in every list", listOf(0, 1, 3), index.snapshot!!.sectionStarts.toList())
    assertTrue("no headings, no Years or Months", TimelineCapability.Days !in index.capabilities)
    assertEquals("the grid draws no dates", TimelineOrder.Ranked, index.snapshot!!.order)
  }

  /** What the tiles write: the library's own come from its database. */
  @Test
  fun `the tile of a video says how long it is, in months and in pages`() = runTest {
    val found = listOf(hit(1, day("2024-06-09"), video = true, length = 22_616), hit(2, day("2024-06-08")), hit(3, day("2024-06-07"), length = 900))
    val pages = Pages(listOf(found))
    val month = browse.copy(buckets = listOf(SearchBucket("2024-06-01", 3)), total = 3)
    for (index in listOf(ResultsIndex(pages.first(), work(), page = pages.read) { error("no months") }, ResultsIndex(month, work()) { found })) {
      advanceUntilIdle()
      val marks = index.marks(keys(index) + RowKey(ResultsIndex.STAND_IN, 0)).toList().flatten()
      assertEquals(keys(index), marks.map { it.row })
      assertEquals(listOf(22_616L, null, null), marks.map { it.durationMs })
      assertEquals("a photo that moves, as in the library", listOf(false, false, true), marks.map { it.isAnimated })
    }
  }

  @Test
  fun `two pages are read ahead of the furthest row the grid reached, the rest as it reaches them`() = runTest {
    val pages = Pages((0 until 5).map { p -> (0 until 100).map { hit(p * 100 + it, LocalDate.of(2024, 1, 10 + p)) } })
    val index = ResultsIndex(pages.first(), work(), page = pages.read) { error("no months") }
    advanceUntilIdle()
    assertEquals(listOf(1, 2), pages.asked)
    assertEquals(200, index.snapshot!!.size)
    // The grid asks for the pictures of row 150.
    index.details(listOf(index.snapshot!!.key(150)))
    advanceUntilIdle()
    assertEquals(listOf(1, 2, 3, 4), pages.asked)
    assertEquals(400, index.snapshot!!.size)
    index.reach(10_000)
    advanceUntilIdle()
    assertEquals(listOf(1, 2, 3, 4, 5), pages.asked)
    assertEquals(500, index.snapshot!!.size)
  }

  @Test
  fun `a photo named twice shows once, on pages and across months`() = runTest {
    val pages = Pages(listOf(listOf(hit(1, day("2024-05-01")), hit(2, day("2024-05-01"))), listOf(hit(2, day("2024-05-01")), hit(3, day("2024-04-01")))))
    val paged = ResultsIndex(pages.first(SearchOrder.Newest, ResultsSource.Metadata), work(), page = pages.read) { error("no months") }
    advanceUntilIdle()
    assertEquals(3, paged.snapshot!!.size)
    val twice = browse.copy(buckets = listOf(SearchBucket("2024-06-01", 2), SearchBucket("2024-05-01", 2)))
    val months = ResultsIndex(twice, work()) { month -> if (month == "2024-06-01") june.take(2) else listOf(june[1], may[0]) }
    advanceUntilIdle()
    assertEquals(listOf(june[0], june[1], may[0]).map { ResultsIndex.keyOf(it) }, keys(months))
  }

  @Test
  fun `reading again never shows a shorter list than the last until it is through`() = runTest {
    val pages = Pages((0 until 3).map { p -> (0 until 100).map { hit(p * 100 + it, LocalDate.of(2024, 1, 10 + p)) } })
    val index = ResultsIndex(pages.first(), work(), page = pages.read) { error("no months") }
    advanceUntilIdle()
    assertEquals(200, index.snapshot!!.size)
    val sizes = mutableListOf<Int>()
    val watching = backgroundScope.launch(StandardTestDispatcher(testScheduler)) {
      index.state.collect { (it as? TimelineState.Ready)?.let { ready -> sizes += ready.snapshot.size } }
    }
    pages.asked.clear()
    index.refresh()
    advanceUntilIdle()
    assertEquals("read from the first page again", listOf(1, 2), pages.asked.take(2))
    assertTrue("never fewer than 200: $sizes", sizes.all { it >= 200 })
    assertEquals(200, index.snapshot!!.size)
    watching.cancel()
  }

  @Test
  fun `a page that came just as the user asked to read again is no part of the new reading`() = runTest {
    val all = (0 until 3).map { p -> (0 until 100).map { hit(p * 100 + it, LocalDate.of(2024, 1, 10 + p)) } }
    val pages = Pages(all)
    lateinit var index: ResultsIndex
    var raced = false
    // The second page has come; before it is added, Retry reads everything again.
    val read: suspend (Int) -> SearchPage = { number ->
      val answer = pages.read(number)
      if (number == 2 && !raced) {
        raced = true
        index.refresh()
      }
      answer
    }
    index = ResultsIndex(pages.first(), work(), page = read) { error("no months") }
    index.reach(250)
    advanceUntilIdle()
    assertTrue(raced)
    assertEquals("each page once more, in order: ${pages.asked}", listOf(1, 2, 1, 2, 3), pages.asked)
    assertEquals(all.flatten().map { ResultsIndex.keyOf(it) }, keys(index))
  }

  @Test
  fun `a page that fails is asked again when the grid reaches further or the user asks again`() = runTest {
    val pages = Pages((0 until 3).map { p -> (0 until 100).map { hit(p * 100 + it, LocalDate.of(2024, 1, 10 + p)) } })
    pages.failing = true
    val index = ResultsIndex(pages.first(), work(), page = pages.read) { error("no months") }
    advanceUntilIdle()
    assertEquals(listOf(1, 2), pages.asked)
    assertEquals("what was read stays", 100, index.snapshot!!.size)
    pages.failing = false
    index.reach(50)
    advanceUntilIdle()
    assertEquals(300, index.snapshot!!.size)
  }

  @Test
  fun `a result's day is its wall clock, else its instant in this phone's zone, and by upload the day it came`() = runTest {
    val late = SearchHit(UUID(0x2000L, 1).toString(), null, false, null, false, null, null, null, "timeline", null, takenAt = day("2024-03-04").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 23 * 3_600_000L)
    // Taken at 20:00 on the 3rd in New York, which was 00:00 UTC on the 4th: 02:00 of the 4th in Berlin.
    val wall = day("2024-06-03").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 20 * 3_600_000L
    val abroad = SearchHit(UUID(0x2000L, 2).toString(), null, false, wall, false, null, null, null, "timeline", null, takenAt = wall + 4 * 3_600_000L)
    val pages = Pages(listOf(listOf(abroad, late)))
    val index = ResultsIndex(pages.first(SearchOrder.Newest, ResultsSource.Metadata), work(), zone = berlin, page = pages.read) { error("no months") }
    advanceUntilIdle()
    assertEquals("the wall clock where it was taken; else 23:00 UTC, the next day in Berlin", listOf("2024-06-03", "2024-03-05"), days(index))
    val added = browse.copy(byUpload = true, buckets = listOf(SearchBucket("2025-01-01", 1)))
    val recent = ResultsIndex(added, work(), zone = berlin) { listOf(hit(1, day("2020-03-04"), uploaded = day("2025-01-05"))) }
    advanceUntilIdle()
    assertEquals(listOf("2025-01-06"), days(recent))
    assertEquals(TimelineOrder.LastAddedFirst, recent.snapshot!!.order)
  }

  @Test
  fun `a result takes its thumbhash's average as its colour, and its shape from its ratio, a stand-in neither`() = runTest {
    val index = ResultsIndex(browse, work()) { month -> if (month == "2024-06-01") june else emptyList() }
    advanceUntilIdle()
    val shown = index.snapshot!!
    assertEquals(thumbhashColor(hash), shown.colors[0])
    assertNotEquals(0, shown.colors[0])
    assertEquals(1 / 1.5f, shown.shape(0), .01f)
    val standIn = (0 until shown.size).first { shown.key(it).high == ResultsIndex.STAND_IN }
    assertEquals(0, shown.colors[standIn])
    assertEquals(0f, shown.shape(standIn))
  }

  @Test
  fun `a heart given or taken shows on the photo, and on one of a month read later, until all is read again`() = runTest {
    var june = this@ResultsIndexTest.june
    val index = ResultsIndex(browse, work()) { month -> if (month == "2024-06-01") june else if (month == "2024-05-01") may else listOf(hit(6, day("2024-04-02"))) }
    advanceUntilIdle()
    fun hearts() = index.snapshot!!.let { s -> (0 until s.size).filter { s.flags[it] and TileFlags.FAVORITE != 0 }.map { s.key(it).low.toInt() } }
    suspend fun viewed() = index.details(keys(index)).filter { it.isFavorite }.map { it.ref.row.low.toInt() }
    fun ids(vararg n: Int) = n.map { RemoteId.parse(hit(it, day("2024-06-01")).id)!! }
    assertEquals(listOf(5), hearts())
    val before = index.snapshot!!.version
    index.favorite(ids(1, 6), true)
    index.favorite(ids(5), false)
    advanceUntilIdle()
    assertTrue("another list, which the viewer and the grid read anew", index.snapshot!!.version > before)
    assertEquals(listOf(1), hearts())
    assertEquals("the viewer as the grid; this asks for April", listOf(1), viewed())
    advanceUntilIdle()
    assertEquals("April came without it", listOf(1, 6), hearts())
    assertEquals(listOf(1, 6), viewed())
    // Read again, the server says it all.
    june = listOf(june[0], hit(2, day("2024-06-08"), favorite = true), june[2])
    index.refresh()
    advanceUntilIdle()
    assertEquals(listOf(2, 5), hearts())
  }

  @Test
  fun `snapshots come at most every 120 ms while answers land`() = runTest {
    val many = browse.copy(buckets = (1..9).map { SearchBucket("2024-0$it-01", 1) }.reversed())
    val index = ResultsIndex(many, work()) { month -> delay(10); listOf(hit(month.substring(5, 7).toInt(), day(month))) }
    val versions = mutableListOf<Pair<Long, Long>>()
    backgroundScope.launch(StandardTestDispatcher(testScheduler)) {
      index.state.collect { (it as? TimelineState.Ready)?.let { ready -> versions += testScheduler.currentTime to ready.snapshot.version } }
    }
    runCurrent()
    val shown = index.snapshot!!
    index.details((0 until shown.size).map(shown::key))
    advanceUntilIdle()
    val times = versions.map { it.first }
    assertTrue("$times", times.zipWithNext().all { (a, b) -> b - a >= ResultsIndex.PACE_MS })
    assertEquals("every month in the end", 9, index.shownIds().size)
  }

  @Test
  fun `above 60,000 photos read, the months read longest ago go back to stand-ins`() = runTest {
    val big = browse.copy(buckets = listOf(SearchBucket("2024-03-01", 30_000), SearchBucket("2024-02-01", 30_000), SearchBucket("2024-01-01", 30_000)))
    fun month(m: Int) = List(30_000) { hit(m * 100_000 + it, LocalDate.of(2024, m, 1), wall = true) }
    val index = ResultsIndex(big, work()) { text -> month(text.substring(5, 7).toInt()) }
    advanceUntilIdle()
    assertEquals(60_000, index.shownIds().size)
    val standIn = keys(index).first { it.high == ResultsIndex.STAND_IN }
    index.details(listOf(standIn))
    advanceUntilIdle()
    val ids = index.shownIds()
    assertEquals(60_000, ids.size)
    assertEquals("the size stays: the oldest read month is stand-ins again", 90_000, index.snapshot!!.size)
    assertEquals(ResultsIndex.STAND_IN, index.snapshot!!.key(0).high)
  }

  @Test
  fun `oldest first and by upload say so to the grid`() = runTest {
    val oldest = ResultsIndex(browse.copy(order = SearchOrder.Oldest, buckets = emptyList()), work()) { emptyList() }
    assertEquals(TimelineOrder.OldestFirst, oldest.snapshot!!.order)
    val added = ResultsIndex(browse.copy(byUpload = true, buckets = emptyList()), work()) { emptyList() }
    assertEquals(TimelineOrder.LastAddedFirst, added.snapshot!!.order)
  }
}
