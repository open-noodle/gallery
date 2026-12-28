package de.opennoodle.gallery.core.rest.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The same as `StickersTests` of the iPhone app. */
class StickersTest {
  private val everything = EmojiGroup.entries.flatMap(Emoji::all)

  @Test
  fun `every part has emoji, and each is one`() {
    for (group in EmojiGroup.entries) {
      val all = Emoji.all(group)
      assertTrue("$group ${all.size}", all.size > 60)
      for (each in all) assertTrue("$group $each", Emoji.isOne(each.emoji) && each.name.isNotEmpty() && '+' !in each.emoji)
    }
    assertTrue(everything.size > 1800)
    assertEquals(everything.size, everything.distinctBy { it.emoji }.size)
    assertTrue(everything.any { it.isRecent })
    assertFalse("the star of this key is no mark", everything.single { it.emoji == "*\uFE0F\u20E3" }.isRecent)
  }

  @Test
  fun `they are found by every word, or by themselves`() {
    val dog = Emoji("🐶", "dog face")
    for (query in listOf("dog", " Face DOG ", "🐶", "")) assertTrue(query, dog.matches(query))
    assertFalse(dog.matches("dog cat"))
  }

  @Test
  fun `who can have a tone`() {
    for (emoji in everything) {
      val toned = emoji.with(3)
      assertEquals("$emoji", emoji.hasTone, toned != emoji.emoji)
      assertTrue("$emoji $toned", Emoji.isOne(toned))
      assertEquals(emoji.emoji, emoji.with(9))
    }
  }

  @Test
  fun `the last ones come first`() {
    var memory = StickerMemory()
    for (code in 0x1F600..0x1F613) memory = memory.used(String(Character.toChars(code)))
    assertEquals(16, memory.recent.size)
    memory = memory.used(String(Character.toChars(0x1F610)))
    assertEquals(16, memory.recent.size)
    assertEquals(listOf(0x1F610, 0x1F613), memory.recent.take(2).map { it.codePointAt(0) })
    assertEquals(memory.copy(tone = 2), StickerMemory.of(memory.copy(tone = 2).text))
    for (text in listOf(null, "", "{", "[]")) assertEquals("$text", StickerMemory(), StickerMemory.of(text))
  }

  private val canvas = MarkupCanvas(MarkupView(400.0, 300.0)) { _, _, size -> size * 2 }
  private val whole = MarkupBox(0.0, 0.0, 400.0, 300.0)

  @Test
  fun `a sticker comes in the middle, and large`() {
    val draft = MarkupDraft().add("🐶", whole, canvas)
    val mark = draft.selected!!
    assertTrue(mark.isSticker && mark.kind == MarkupKind.Text)
    val box = canvas.box(mark)
    assertEquals(84.0, box.width, 1.0)
    assertEquals(84.0, box.height, 1.0)
    assertEquals(200.0, box.x + box.width / 2, .1)
    assertEquals(150.0, box.y + box.height / 2, .1)
  }

  @Test
  fun `the box of a sticker is as it is drawn, not the line it is on`() {
    val mark = MarkupMark(MarkupKind.Text, listOf(.5, .5), text = "🐶", width = 100.0)
    val drawn = MarkupCanvas(MarkupView(1000.0, 1000.0), { emoji, size -> assertEquals("🐶", emoji); size to size / 2 }) { _, _, _ -> error("no words") }
    assertEquals(MarkupBox(450.0, 475.0, 100.0, 50.0), drawn.box(mark))
    assertFalse(mark.copy(text = "🐶🐶").isSticker)
    assertFalse(mark.copy(kind = MarkupKind.Star).isSticker)
  }

  /** Pulling at the corner makes a sticker or words larger around their middle, in one step. */
  @Test
  fun `the corner makes it larger`() {
    var draft = MarkupDraft().add("🐶", whole, canvas)
    val before = draft.selected!!
    val corner = draft.handles(canvas).single()
    assertEquals(1, corner.index)
    fun out(part: Double) = MarkupPoint(200 + (corner.place.x - 200) * part, 150 + (corner.place.y - 150) * part)
    var history = EditHistory(EditDraft(marks = draft.marks))
    draft = draft.press(corner.place, 16.0, 22.0, canvas)
    for (part in listOf(1.2, 1.6, 2.0)) {
      draft = draft.drag(out(part), 16.0, canvas)
      history = history.drawn(draft.marks, draft.isOpen)
    }
    draft = draft.release()
    history = history.drawn(draft.marks, draft.isOpen)
    val after = draft.selected!!
    assertTrue("${before.width} ${after.width}", abs(after.width / before.width - 2) < .03)
    assertEquals(before.points, after.points)
    assertEquals("one step", listOf(before), history.undo().present.marks)
    assertFalse(history.undo().canUndo)

    // Never so small that it cannot be found again, nor larger than the server takes.
    draft = draft.press(draft.handles(canvas).single().place, 16.0, 22.0, canvas)
    draft = draft.drag(MarkupPoint(200.1, 150.1), 16.0, canvas)
    assertEquals(15.0, draft.selected!!.width, 0.0)
    draft = draft.drag(MarkupPoint(9000.0, 9000.0), 16.0, canvas)
    assertEquals(600.0, draft.selected!!.width, 0.0)
    assertEquals(listOf(after), draft.cancel().marks)
  }

  @Test
  fun `words have the corner too, and a line has none`() {
    val words = MarkupDraft().add(MarkupKind.Text, whole, canvas, "Hello")
    assertEquals(listOf(1), words.handles(canvas).map { it.index })
    assertNull(MarkupDraft().selected)
    assertTrue(MarkupDraft(listOf(MarkupMark(MarkupKind.Pen, listOf(.1, .1, .5, .5)))).handles(canvas).isEmpty())
  }
}
