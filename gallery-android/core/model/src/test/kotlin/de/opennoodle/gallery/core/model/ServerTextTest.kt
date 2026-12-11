package de.opennoodle.gallery.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerTextTest {
  @Test
  fun `a name is one line of plain text`() {
    for ((sent, shown) in mapOf(
      "Alice" to "Alice", "Al\u202Eice\u2066\n\nThis server\u0000\u200Bx" to "Alice This server x", "\u200F\u061Cأليس" to "أليس", "a\r\nb\u2028c\u0085d\te" to "a b c d e",
      " \n " to "", "👨\u200D👩\u200D👧 Ünï 用户 ❤️" to "👨\u200D👩\u200D👧 Ünï 用户 ❤️", "\uD800x\uE000\uFEFF" to "x", "می\u200Cخواهم" to "می\u200Cخواهم", "<b>x</b> [a](b)" to "<b>x</b> [a](b)",
    )) assertEquals(shown, ServerText.line(sent))
    assertEquals("", ServerText.line(null))
  }

  @Test
  fun `more than a few line breaks are none`() {
    assertEquals("No\nyou may not", ServerText.lines("No\nyou may not"))
    assertEquals("No\n then", ServerText.lines("No\r\n\r\n\n\nthen"))
    assertEquals("a\n\nb\n\n c", ServerText.page("a\n\nb\n\n\n\n\n\nc\n"))
    assertNull(ServerText.lines(null))
  }

  @Test
  fun `too much is cut, and never in the middle of a character`() {
    assertEquals(200, ServerText.line("x".repeat(100_000)).length)
    assertEquals(500, ServerText.lines("x".repeat(100_000))!!.length)
    assertEquals(2_000, ServerText.page("x".repeat(100_000)).length)
    val cut = ServerText.line("x" + "🙂".repeat(1_000))
    assertTrue(cut.length == 199 && !Character.isHighSurrogate(cut.last()))
    assertEquals("", ServerText.line("\u202E".repeat(1_000_000)))
  }
}
