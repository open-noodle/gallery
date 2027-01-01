package de.opennoodle.gallery.ui.timeline

import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.RemoteId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.random.Random

/** Dates in a form that shows which words were asked for. */
object PlainWords : DateWords {
  override fun day(date: LocalDate) = "day(${date.dayOfMonth}.${date.monthValue})"
  override fun days(from: LocalDate, to: LocalDate) = "days($from..$to)"
  override fun weekdayAndYear(date: LocalDate) = "weekday(${date.dayOfWeek.value} ${date.year})"
  override fun month(date: LocalDate) = "month(${date.monthValue})"
  override fun shortMonth(date: LocalDate) = "short(${date.monthValue})"
  override fun months(from: LocalDate, to: LocalDate) = "months(${from.monthValue}..${to.monthValue})"
  override fun shortDay(date: LocalDate) = "shortDay(${date.dayOfMonth}.${date.monthValue})"
  override fun year(date: LocalDate) = "${date.year}"
  override fun monthAndYear(date: LocalDate) = "${date.monthValue}/${date.year}"
  override fun heading(date: LocalDate, thisYear: Int) = "heading($date)"
  override fun full(date: LocalDate) = "$date"
  override fun range(from: String, to: String) = "$from – $to"
  override fun count(number: Int) = "$number"
}

class SmallPartsTest {
  private fun told(a: String, b: String, period: Period) =
    TimeOnScreen.of(LocalDate.parse(a).toEpochDay().toInt(), LocalDate.parse(b).toEpochDay().toInt(), period, PlainWords).let { it.line to it.under }

  @Test fun `the time on screen is a day, a range of days, months or years`() {
    assertEquals("day(3.3)" to "weekday(1 2025)", told("2025-03-03", "2025-03-03", Period.Day))
    assertEquals("days(2025-03-01..2025-03-03)" to "2025", told("2025-03-01", "2025-03-03", Period.Day))
    assertEquals("days(2025-02-27..2025-03-03)" to "2025", told("2025-03-03", "2025-02-27", Period.Day))
    assertEquals("shortDay(30.12) – shortDay(2.1)" to "2024 – 2025", told("2025-01-02", "2024-12-30", Period.Day))
    assertEquals("month(3)" to "2025", told("2025-03-03", "2025-03-30", Period.Month))
    assertEquals("months(2..3)" to "2025", told("2025-03-03", "2025-02-03", Period.Month))
    assertEquals("short(11) – short(2)" to "2023 – 2025", told("2025-02-03", "2023-11-03", Period.Month))
    assertEquals("2025" to "", told("2025-02-03", "2025-11-03", Period.Year))
    assertEquals("2019 – 2025" to "", told("2025-02-03", "2019-11-03", Period.Year))
  }

  @Test fun `it rolls forward with newer photos`() {
    val old = TimeOnScreen.of(100, 120, Period.Day, PlainWords)
    val new = TimeOnScreen.of(100, 121, Period.Day, PlainWords)
    assertTrue(new.order > old.order)
  }

  @Test fun `the title rolls after a moment of rest, and never twice in a second`() {
    val pace = TitlePace()
    assertEquals(0, pace.due(1, 0))
    pace.show(1, 0)
    assertEquals(-1, pace.due(1, 100))
    // It changed at 500: 320 ms of rest, and a second after the last.
    assertEquals(500, pace.due(2, 500))
    assertEquals(320, pace.due(3, 900))
    assertEquals(20, pace.due(3, 1200))
    assertEquals(0, pace.due(3, 1220))
    pace.show(3, 1220)
    // Scrolling on: every change starts the rest anew, but now and then it rolls.
    var rolled = 0
    for (t in 1300L..6000L step 16) if (pace.due(t, t) == 0L) {
      pace.show(t, t)
      rolled++
    }
    assertTrue("$rolled", rolled in 2..4)
  }

  @Test fun `a row set is a set`() {
    val random = Random(5)
    val set = RowSet()
    val real = HashSet<Pair<Long, Long>>()
    repeat(20_000) {
      val row = (if (random.nextBoolean()) 0L else random.nextLong(4)) to random.nextLong(900)
      if (random.nextInt(3) > 0) assertEquals(real.add(row), set.add(row.first, row.second))
      else assertEquals(real.remove(row), set.remove(row.first, row.second))
      assertEquals(real.size, set.size)
    }
    for (h in 0L until 4) for (l in 0L until 900) assertEquals((h to l) in real, set.contains(h, l))
    val seen = HashSet<Pair<Long, Long>>()
    set.forEach { high, low -> seen += high to low }
    assertEquals(real, seen)
    set.clear()
    assertFalse(set.contains(0, 1))
  }

  @Test fun `fades are remembered for a while`() {
    val times = RowTimes()
    for (i in 0L until 100) times.put(0, i, i)
    assertTrue(times.size <= 32)
    assertEquals(99L, times.get(0, 99))
    times.put(0, 99, 500)
    assertEquals(500L, times.get(0, 99))
    times.dropBefore(400)
    assertEquals(1, times.size)
    assertEquals(-1L, times.get(0, 98))
  }

  // ---- marks

  private val all = MarkRules()

  @Test fun `only what is unusual is marked`() {
    val usual = TileFlags.ON_SERVER or TileFlags.ON_DEVICE
    assertEquals(KindMark.None, Marks.kind(usual, false, all))
    assertEquals(StorageMark.None, Marks.storage(usual, TileUploads.NONE, all))
    assertEquals(StorageMark.None, Marks.storage(TileFlags.ON_SERVER, TileUploads.NONE, all))
    assertFalse(Marks.favorite(usual, all))
  }

  @Test fun `a tile says one thing about what it is`() {
    val everything = TileFlags.VIDEO or TileFlags.STACK or TileFlags.MOTION
    assertEquals(KindMark.Video, Marks.kind(everything, true, all))
    assertEquals(KindMark.Stack, Marks.kind(TileFlags.STACK or TileFlags.MOTION, true, all))
    assertEquals(KindMark.Motion, Marks.kind(TileFlags.MOTION, true, all))
    assertEquals(KindMark.Animated, Marks.kind(0, true, all))
    assertEquals(KindMark.Motion, Marks.kind(TileFlags.STACK or TileFlags.MOTION, true, all.copy(stacks = false)))
  }

  @Test fun `not backed up yet is said of what is only here, and uploads always`() {
    val here = TileFlags.ON_DEVICE
    assertEquals(StorageMark.OnDeviceOnly, Marks.storage(here, TileUploads.NONE, all))
    val off = all.copy(storage = false)
    assertEquals(StorageMark.None, Marks.storage(here, TileUploads.NONE, off))
    assertEquals(StorageMark.Uploading, Marks.storage(here, .4f, off))
    assertEquals(StorageMark.Uploading, Marks.storage(here, 0f, all))
    assertEquals(StorageMark.Waiting, Marks.storage(here, TileUploads.WAITING, off))
    assertEquals(StorageMark.Failed, Marks.storage(here, TileUploads.FAILED, off))
    assertEquals(StorageMark.Done, Marks.storage(here or TileFlags.ON_SERVER, TileUploads.DONE, all))
  }

  @Test fun `favorites are marked except where all are`() {
    assertTrue(Marks.favorite(TileFlags.FAVORITE, all))
    assertFalse(Marks.favorite(TileFlags.FAVORITE, all.copy(favorites = false)))
  }

  @Test fun `an AI star is marked beside the heart, and in a list of favorites too`() {
    assertTrue(Marks.aiStar(TileFlags.AI_STAR or TileFlags.FAVORITE))
    assertFalse(Marks.aiStar(TileFlags.FAVORITE))
  }

  @Test fun `a list says nothing about what all of it has in common`() {
    val id = RemoteId(1, 1)
    val scopes = listOf(
      TimelineScope.Main(), TimelineScope.DeviceAlbum("v", "b"), TimelineScope.Favorites, TimelineScope.Archive, TimelineScope.Trash, TimelineScope.Videos,
      TimelineScope.RecentlyAdded, TimelineScope.RecentlyTaken, TimelineScope.Album(id), TimelineScope.Space(id), TimelineScope.SpaceAlbum(id, id),
      TimelineScope.Person(id), TimelineScope.Place("x"), TimelineScope.Partner(id), TimelineScope.RemoteAssets(listOf(id)), TimelineScope.Other("search", ""),
    )
    fun named(of: (MarkRules) -> Boolean) = scopes.filterNot { of(MarkRules.of(it)) }.map { it.javaClass.simpleName }
    // The space's own pages, its people's photos (`sharedSpacePerson`), and the trash.
    assertEquals(listOf("Trash", "Space", "SpaceAlbum", "RemoteAssets"), named { it.spaces })
    assertEquals(listOf("Favorites"), named { it.favorites })
    assertEquals(listOf("Main", "DeviceAlbum"), scopes.filter { MarkRules.of(it).storage }.map { it.javaClass.simpleName })
    assertTrue(scopes.none { MarkRules.of(it, storage = false, spaces = false).let { rules -> rules.storage || rules.spaces } })
  }

  @Test fun `durations are short`() = assertEquals(
    listOf("0:00", "0:07", "1:05", "12:03", "1:02:03", "0:00"),
    listOf(999L, 7_400, 65_000, 723_000, 3_723_000, -5).map(Marks::duration),
  )

  // ---- scrubber

  private fun track(size: Int = 20_000, level: Int = 2): Pair<ScrubTrack, GridModel> {
    val model = GridModel()
    model.resize(PHONE)
    model.snapTo(level)
    model.show(photos(size))
    return ScrubTrack(model.layout(), model.snapshot!!, model.maxScroll()) to model
  }

  @Test fun `snapping goes to the start of the nearest month`() {
    val (track, model) = track()
    assertTrue(track.snaps)
    assertEquals(0.0, track.snapped(0f, PHONE.readFrom), 0.0)
    for (f in listOf(.1f, .33f, .5f, .77f, .95f)) {
      val y = track.snapped(f, PHONE.readFrom)
      val layout = model.layout()
      // The row below the header holds the first photo of a month.
      val row = layout.at(0f, y + PHONE.readFrom + 1, false)..layout.at(1079f, y + PHONE.readFrom + 1, false)
      val days = row.map { model.snapshot!!.days[it] }.map { periodOf(it, Period.Month) }
      val before = periodOf(model.snapshot!!.days[row.first - 1], Period.Month)
      assertTrue("at $f", days.any { it != before })
      assertTrue("at $f", kotlin.math.abs(y - f * model.maxScroll()) < model.maxScroll() * .02)
    }
  }

  @Test fun `a short library scrubs freely`() = assertFalse(track(300).first.snaps)

  @Test fun `a step is a month, forth and back`() {
    val (track, model) = track()
    val start = track.snapped(.5f, PHONE.readFrom)
    val next = track.month(start, PHONE.readFrom, 1)
    assertTrue(next > start)
    assertEquals(start, track.month(next, PHONE.readFrom, -1), 1.0)
    assertEquals(0.0, track.month(0.0, PHONE.readFrom, -1), 0.0)
    assertTrue(track.month(model.maxScroll(), PHONE.readFrom, 1) <= model.maxScroll())
  }

  @Test fun `a step names the month it went to, wherever in its row that month starts`() {
    for (rtl in listOf(false, true)) for (level in 0..Levels.last) {
      val model = GridModel()
      model.resize(PHONE.copy(rtl = rtl))
      model.snapTo(level)
      model.show(photos(20_000))
      val scrubbed = GridScrubbed(model, { PlainGridWords }, { model.scrollTo(it) })
      val months = periodStarts(model.snapshot!!, Period.Month)
      for (k in 1..12) {
        scrubbed.step(1)
        assertEquals("level $level, step $k${if (rtl) ", right to left" else ""}", periodOf(model.snapshot!!.days[months[k]], Period.Month), scrubbed.mark?.key)
      }
    }
  }

  @Test fun `the ribbon's colors are where the years are on the track`() {
    fun colorOf(year: Int) = 0xff000000.toInt() or (year * 7919 and 0xffffff)
    for (level in listOf(2, 5)) {
      val model = GridModel()
      model.resize(PHONE)
      model.snapTo(level)
      val base = photos(14_000)
      // Each year a color of its own.
      model.show(base.with(2, IntArray(base.size) { colorOf(java.time.LocalDate.ofEpochDay(base.days[it].toLong()).year) }, base.flags))
      val track = ScrubTrack(model.layout(), model.snapshot!!, model.maxScroll())
      val parts = 150
      val ribbon = track.ribbon(parts) { 1f }
      val years = track.years()
      assertTrue(years.size >= 3)
      for (k in 1 until years.size) {
        val (year, at) = years[k]
        // Two parts either side of where the track says a year begins, the ribbon has the year before and the year.
        val part = (at * parts).toInt()
        // A year that begins on the last screen is at the end of the track.
        if (part + 2 >= parts) continue
        assertEquals("before $year at $at, level $level", colorOf(years[k - 1].first), ribbon[part - 2])
        assertEquals("after $year at $at, level $level", colorOf(year), ribbon[part + 2])
      }
    }
  }

  @Test fun `every year has its place, in order`() {
    for (level in 0..Levels.last) {
      val (track, _) = track(level = level)
      val years = track.years()
      assertEquals(years.map { it.first }.sortedDescending(), years.map { it.first })
      assertEquals(years.map { it.second }.sorted(), years.map { it.second })
      assertEquals(years.size, years.map { it.first }.toSet().size)
    }
  }

  @Test fun `the ribbon has the strongest color of each part, whatever is unknown`() {
    val (track, _) = track()
    assertEquals(150, track.ribbon(150) { (it and 0xff).toFloat() }.size)
    val (small, _) = track(1)
    assertEquals(150, small.ribbon(150) { 1f }.size)
  }

  @Test fun `the grid's ribbon is made of its photos' colors, and its years are in words`() {
    val (_, model) = track()
    val scrubbed = GridScrubbed(model, { PlainGridWords }, { })
    assertTrue(scrubbed.ribbon(150).count { it != 0 } > 100)
    assertEquals(track().first.years().map { "${it.first}" }, scrubbed.years().map { it.text })
    assertTrue(scrubbed.isScrubbable)
    scrubbed.isOffered = false
    assertFalse(scrubbed.isScrubbable)
  }

  @Test fun `a list without photos has no months and does not fall over`() {
    val model = GridModel()
    model.resize(PHONE)
    val none = snapshotOf(LongArray(0)) { 0 }
    model.show(none)
    assertFalse(ScrubTrack(model.layout(), none, 0.0).snaps)
    assertTrue(ScrubTrack(model.layout(), none, 0.0).years().isEmpty())
  }
}
