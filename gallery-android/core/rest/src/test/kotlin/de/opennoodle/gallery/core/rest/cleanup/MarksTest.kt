package de.opennoodle.gallery.core.rest.cleanup

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** `library_cleanup_marks_test.dart`, `library_cleanup_marks_store_test.dart` and the series book. */
class MarksTest {
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun `keep, favourite and trash build the marks in order, and undo takes them back in reverse`() {
    val book = MarkBook()
    book.mark(rid(1), Mark.Keep)
    book.mark(rid(2), Mark.Favorite)
    book.mark(rid(3), Mark.Trash)
    assertEquals(listOf(rid(1), rid(2), rid(3)), book.all.keys.toList())
    assertTrue(book.undo())
    assertEquals(listOf(rid(1), rid(2)), book.all.keys.toList())
    book.undo()
    book.undo()
    assertTrue(book.isEmpty)
    assertFalse("nothing to undo is nothing", book.undo())
  }

  @Test
  fun `marking many is one decision, and undoing a re-mark restores the earlier mark`() {
    val book = MarkBook()
    book.mark(rid(1), Mark.Trash)
    book.markMany(listOf(rid(1), rid(2), rid(3)), Mark.Keep)
    assertEquals(3, book.count(Mark.Keep))
    book.undo()
    assertEquals(mapOf(rid(1) to Mark.Trash), book.all)
  }

  @Test
  fun `the grid tap cycles none, keep, favourite, trash, none`() {
    val book = MarkBook()
    val seen = (1..4).map {
      book.cycle(rid(1))
      book[rid(1)]
    }
    assertEquals(listOf(Mark.Keep, Mark.Favorite, Mark.Trash, null), seen)
  }

  @Test
  fun `settled marks are gone and take the undo steps with them`() {
    val book = MarkBook()
    book.mark(rid(1), Mark.Keep)
    book.mark(rid(2), Mark.Trash)
    book.settle(listOf(rid(1)))
    assertEquals(mapOf(rid(2) to Mark.Trash), book.all)
    assertFalse(book.canUndo)
  }

  @Test
  fun `marks and undo steps survive JSON, and damaged entries are dropped alone`() {
    val book = MarkBook()
    book.mark(rid(1), Mark.Keep)
    book.markMany(listOf(rid(2), rid(3)), Mark.Trash)
    val again = MarkBook.fromJson(Json.parseToJsonElement(book.toJson().toString()))
    assertEquals(book.all, again.all)
    again.undo()
    assertEquals(mapOf(rid(1) to Mark.Keep), again.all)
    val damaged = MarkBook.fromJson(Json.parseToJsonElement("""{"marks":{"${rid(1)}":"keep","nope":"keep","${rid(2)}":"burn"},"history":[[["${rid(1)}",null]],"x",[[1,2]]]}"""))
    assertEquals(mapOf(rid(1) to Mark.Keep), damaged.all)
    assertTrue(damaged.undo())
    assertTrue(damaged.isEmpty)
  }

  @Test
  fun `marks for photos no longer in the day are dropped, with their undo steps`() {
    val book = MarkBook()
    book.mark(rid(1), Mark.Keep)
    book.mark(rid(2), Mark.Trash)
    book.retainWhere { it == rid(2) }
    assertEquals(mapOf(rid(2) to Mark.Trash), book.all)
    book.undo()
    assertTrue(book.isEmpty)
    assertFalse(book.canUndo)
  }

  @Test
  fun `the store keeps marks per user and day, removes an empty book, and reads garbage as none`() = runBlocking {
    val store = MarksStore({ folder.root })
    val day = MarksStore.rewindKey(rid(100), 815)
    store.save(day, MarkBook().apply { mark(rid(1), Mark.Trash) })
    assertEquals(mapOf(rid(1) to Mark.Trash), store.load(day)!!.all)
    assertNull("another user", store.load(MarksStore.rewindKey(rid(101), 815)))
    assertNull("another day", store.load(MarksStore.rewindKey(rid(100), 816)))
    assertNull("a queue", store.load(MarksStore.queueKey(rid(100), CleanupQueue.Blurry)))
    store.save(day, MarkBook())
    assertEquals(emptyList<String>(), folder.root.list()!!.toList())
    folder.root.resolve("$day.json").writeText("{not json")
    assertNull(store.load(day))
  }

  @Test
  fun `the last save wins even when saves are asked back to back`() = runBlocking {
    val store = MarksStore({ folder.root })
    val books = (1..20).map { n -> MarkBook().apply { (1..n).forEach { mark(rid(it), Mark.Keep) } } }
    books.forEach { store.save("k", it) }
    assertEquals(20, store.load("k")!!.size)
  }

  private fun series(vararg frames: Int, suggested: Int = frames.first()) =
    CleanupSeries(rid(1000 + frames.first()), frames.map { photo(it) }, setOf(rid(suggested)))

  @Test
  fun `a series starts on its suggestion, frames flip, chips select and never decide`() {
    val s = series(1, 2, 3, suggested = 2)
    val book = SeriesBook()
    fun marks() = SeriesMarks(false, book.decided, book.frameMarks, book.insteadOn)
    assertEquals(SeriesOutcome(OutcomeKind.KeepTrash, 1, 2), marks().outcome(s))
    book.flip(s, rid(2))
    assertEquals(SeriesOutcome(OutcomeKind.TrashAll, 0, 3), marks().outcome(s))
    book.pick(s, SeriesPick.All)
    assertEquals(SeriesOutcome(OutcomeKind.KeepAll, 3, 0), marks().outcome(s))
    book.pick(s, SeriesPick.Instead)
    assertEquals(OutcomeKind.Stack, marks().outcome(s).kind)
    assertTrue(marks().decisions.isEmpty())
    // A tapped frame turns the chip off and flips from what was shown: every frame kept.
    book.flip(s, rid(3))
    assertEquals(SeriesOutcome(OutcomeKind.KeepTrash, 2, 1), marks().outcome(s))
    assertFalse(marks().isInstead(s))
  }

  @Test
  fun `duplicates refuse every copy trashed, and dismiss with the chip on`() {
    val s = series(1, 2)
    val book = SeriesBook()
    fun marks() = SeriesMarks(true, book.decided, book.frameMarks, book.insteadOn)
    book.flip(s, rid(1))
    assertEquals(OutcomeKind.Refused, marks().outcome(s).kind)
    assertNull(marks().decisionFor(s))
    book.pick(s, SeriesPick.Instead)
    assertEquals(SeriesDecision.Dismiss, marks().decisionFor(s))
  }

  @Test
  fun `a stack is undone with the selection it had, and a skip is never saved`() {
    val a = series(1, 2)
    val b = series(3, 4)
    val book = SeriesBook()
    book.flip(a, rid(2))
    book.stack(a.id)
    book.decide(b.id, SeriesDecision.Skip)
    val saved = SeriesBook.fromJson(Json.parseToJsonElement(book.toJson().toString()))
    assertEquals(mapOf(a.id to SeriesDecision.Stack), saved.decided)
    assertEquals(listOf(b.id), book.undo())
    assertEquals(listOf(a.id), book.undo())
    assertEquals(emptyMap<Any, Any>(), book.decided)
    assertTrue("the frame mark stays", book.frameMarks[rid(2)] == true)
    assertTrue(book.insteadOn.isEmpty())
    assertEquals(listOf(a.id), saved.undo())
    assertTrue(saved.decided.isEmpty())
  }

  @Test
  fun `keep the suggestion for all is one step that resets the frames`() {
    val a = series(1, 2)
    val b = series(3, 4)
    val book = SeriesBook()
    book.flip(a, rid(2))
    book.decideMany(listOf(a.id, b.id), SeriesDecision.AsSet, mapOf(a.id to listOf(rid(1), rid(2)), b.id to listOf(rid(3), rid(4))))
    assertTrue(book.frameMarks.isEmpty())
    book.undo()
    assertEquals(mapOf(rid(2) to true), book.frameMarks)
    assertTrue(book.decided.isEmpty())
  }
}
