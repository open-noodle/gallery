package de.opennoodle.gallery.core.rest.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What typed text offers where the server can't search by look-alike (`/server/features` `smartSearch` false, or not read yet): the
 * file name instead, which every server searches. Android only: the shared fixture's server has smart search.
 */
class TypingSmartOffTest {
  private val off = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = false)
  private val on = off.copy(smartSearch = true)

  private fun context(server: SearchCapabilities?, state: SearchState = SearchState()) = TypingContext(SearchScope.Photos(), server = server, state = state)

  private fun rows(server: SearchCapabilities?) = TypingRegistry.standard.sections("bike", context(server)).flatMap { it.items }

  /**
   * Given a server without smart search, when "bike" is typed, then nothing offers photos that look like it; the file name is
   * offered with the text, and Return runs it.
   */
  @Test
  fun `without smart search the typed text searches file names`() {
    val rows = rows(off)
    assertTrue("no look-alike", rows.none { it.primary is TypingEffect.LookLike || it.title is TypingText.LooksLike })
    val named = rows.single { it.primary == TypingEffect.FileName("bike") }
    assertEquals(TypingText.Named("search_mode_file_name_search", "bike"), named.title)
    assertEquals(TypingEffect.FileName("bike"), TypingRegistry.standard.returnEffect("bike", context(off)))
  }

  /** Given the server's features not read yet, then the same: a look-alike is offered only where the server said it has it. */
  @Test
  fun `before the server is read no look-alike is offered`() {
    assertTrue(rows(null).none { it.primary is TypingEffect.LookLike })
    assertEquals(TypingEffect.FileName("bike"), TypingRegistry.standard.returnEffect("bike", context(null)))
  }

  /** Given smart search, then "Photos that look like" as before, and Return runs it. */
  @Test
  fun `with smart search the look-alike stays`() {
    assertTrue(rows(on).any { it.primary == TypingEffect.LookLike("bike") })
    assertTrue(rows(on).none { it.primary is TypingEffect.FileName })
    assertEquals(TypingEffect.LookLike("bike"), TypingRegistry.standard.returnEffect("bike", context(on)))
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
