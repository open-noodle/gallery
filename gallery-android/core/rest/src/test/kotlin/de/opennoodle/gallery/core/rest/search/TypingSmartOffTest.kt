package de.opennoodle.gallery.core.rest.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What typed text offers before `/server/features` was read: the file name, as where the server has no smart search, which
 * `fixtures/search_typing` holds.
 */
class TypingSmartOffTest {
  private fun context(server: SearchCapabilities?) = TypingContext(SearchScope.Photos(), server = server)

  /** Given the server's features not read yet, then the same: a look-alike is offered only where the server said it has it. */
  @Test
  fun `before the server is read no look-alike is offered`() {
    assertTrue(TypingRegistry.standard.sections("bike", context(null)).flatMap { it.items }.none { it.primary is TypingEffect.LookLike })
    assertEquals(TypingEffect.FileName("bike"), TypingRegistry.standard.returnEffect("bike", context(null)))
  }

  /** When the file-name row runs, then the file name is that text, any text search ends, and the other filters stay. */
  @Test
  fun `the file name row sets the file name filter`() {
    val before = SearchState().favoritesOnly(true).submit("cat")
    val after = before.apply(TypingEffect.FileName("bike"))!!
    assertEquals("bike", after.filters.text.fileName)
    assertEquals(Query.None, after.query)
    assertTrue(after.filters.favoritesOnly)
  }

  /** The earlier matcher fails closed too: no look-alike unless it is told the server has smart search. */
  @Test
  fun `the matcher offers no look-alike by default`() {
    assertNull(SuggestionMatcher().match("beach", Options()).smart)
  }
}
