package de.opennoodle.gallery.core.rest.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What `fixtures/search_typing` cannot say for both apps: a source registered from outside, the symbols Android draws, and the earlier
 * field's matcher still answering on the fuzzy rule. The rest of typing is the fixture's (`SearchTypingFixtureTest`).
 */
class TypingTest {
  private val albums = listOf(
    SearchScopeEntry(SearchScope.Album("summer"), "Summer 2024", 388),
    SearchScopeEntry(SearchScope.Album("lisbon"), "Summer in Lisbon", 98),
    SearchScopeEntry(SearchScope.Space("family"), "Family", 2642),
  )

  private val actions = listOf(
    TypingAction("selectAll", { TypingText.Counted("search_select_all", it.total ?: 0) }, "SelectAll", TypingAction.Target.Results),
  )

  private val words = TypingWords({ (it as? WidgetText.Key)?.let { k -> mapOf("search_select_all" to "Select all")[k.key] } ?: TypingWords.Plain.name(it) })

  private fun context(scope: SearchScope = SearchScope.Photos()) = TypingContext(
    scope, words, server = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true), scopes = albums, total = 12,
    actions = actions, runnable = setOf("selectAll", "moveScope", "back", "open"),
  )

  /** Given a source registered with order 25, then its section stands between Albums & spaces and Actions; the builder was not touched. */
  @Test
  fun `a new source finds its place`() {
    val memories = TypingSource("memories", 25, { TypingText.key("memories") }, setOf(TypingSource.Shows.Typed)) { query, _ ->
      listOf(TypingItem("m1", TypingText.verbatim("Memory of ${query.text}"), icon = TypingIcon.Symbol("Photo"), primary = TypingEffect.Action("m1")))
    }
    val registry = TypingRegistry.standard.let { it.copy(sources = it.sources + memories) }
    assertEquals(listOf("memories", "actions", "smart"), registry.sections("se", context()).map { it.id })
    assertEquals(listOf("topHit", "scopes", "memories", "smart"), registry.sections("summer", context()).map { it.id })
  }

  /** The way back shows the page's own symbol (4.6): a space's for a space. */
  @Test
  fun `the way back shows its page's symbol`() {
    val back = TypingRegistry.standard.sections("/", context(SearchScope.Album("dolomites")).copy(back = SearchScope.Space("family")))
      .first { it.id == "searchIn" }.items.last()
    assertEquals(TypingIcon.Symbol("Spaces"), back.icon)
    assertEquals(TypingText.BackTo(WidgetText.Verbatim("Family")), back.title)
  }

  /** A page opened by its name is the page the list names: the top hit says "Searching here", and the scopes leave it out. */
  @Test
  fun `a page is the same page whatever name it was opened by`() {
    val here = context(SearchScope.Album("summer", "Summer 2024"))
    val top = TypingRegistry.standard.sections("summer", here).first { it.id == "topHit" }.items.single()
    assertTrue(top.isHere)
    assertNull(top.primary)
    assertFalse(TypingRegistry.standard.sections("/", here).first { it.id == "scopes" }.items.any { it.title == TypingText.verbatim("Summer 2024") })
    assertEquals(SearchRecents(), SearchRecents().follow(SearchScope.Album("a", "Trip"), SearchState().favoritesOnly(true), SearchScope.Album("a")))
  }

  /** Go to and the results actions are data: every page Go to names, each opening its page, and the results actions on the total. */
  @Test
  fun `the standard actions`() {
    val standard = TypingAction.standard
    assertEquals(listOf("selectAll", "addAllToAlbum", "newAlbumFromResults", "slideshowResults"), standard.filter { it.target == TypingAction.Target.Results }.map { it.id })
    assertEquals(GoToPage.entries.map { TypingEffect.Open(it) }, standard.filter { it.target == TypingAction.Target.None }.map { it.effect })
    val c = context().copy(total = 1234)
    assertEquals(TypingText.Counted("search_new_album_from", 1234), standard.first { it.id == "newAlbumFromResults" }.title(c))
    // Until App runs them, they are listed greyed.
    val greyed = TypingRegistry.standard.sections(">", c.copy(actions = standard, runnable = emptySet())).flatMap { it.items }
    assertEquals(standard.size, greyed.size)
    assertTrue(greyed.all { it.isGreyed && it.primary == null })
  }

  /** The selection's own actions come first, then the bar's, Share first wherever the bar has it, each run by `selection:<id>`. */
  @Test
  fun `the selection's actions put Share first`() {
    val bar = listOf("favorite", "delete", "share").map { SelectionActionEntry(it, WidgetText.Key(it), "Symbol") }
    assertEquals(
      listOf("addToAlbum", "createAlbum", "addToSpace", "selection:share", "selection:favorite", "selection:delete"),
      TypingAction.selection(bar).map { it.id },
    )
  }

  /** The earlier field still offers names, now by the fuzzy rule with iOS's limits, and months in the language shown. */
  @Test
  fun `the earlier field's matcher answers on the fuzzy rule`() {
    val options = Options(
      people = listOf(PersonOption("person:a", "Anna", 2), PersonOption("person:h", "Hanna", 20), PersonOption("person:b", "Annabel", 9)),
      months = listOf(MonthCount(2024, 3, 1), MonthCount(2023, 3, 4)),
    )
    val matcher = SuggestionMatcher(listOf("Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember"))
    assertEquals(listOf("Anna", "Annabel", "Hanna"), matcher.match("anna", options).people.map { it.person.name })
    assertEquals("nothing after @: the most photos first", listOf("Hanna", "Annabel", "Anna"), matcher.match("@", options).people.map { it.person.name })
    assertEquals(listOf(DateFilter.Month(2024, 3), DateFilter.Month(2023, 3)), matcher.match("mär", options).dates.map { it.date })
    assertEquals("one typo each: the most photos first", listOf("Annabel", "Anna"), matcher.match("@ana", options).people.map { it.person.name })
  }

  /** Typed dates in another language: a month's name, the latest three with photos; English names too. */
  @Test
  fun `typed months read the language shown`() {
    val months = listOf(MonthCount(2025, 6, 1), MonthCount(2024, 6, 2), MonthCount(2023, 6, 0), MonthCount(2022, 6, 4), MonthCount(2021, 6, 5))
    val german = listOf("Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember")
    assertEquals(listOf("2025-6", "2024-6", "2022-6"), typedDates("juni", months, german).map { it.option.id })
    assertEquals(listOf("2025-6", "2024-6", "2022-6"), typedDates("june", months, german).map { it.option.id })
    assertEquals(emptyList<TypedOption>(), typedDates("j", months, german))
    assertEquals(listOf("2020s"), typedDates("20s", months, german).map { it.option.id })
    assertEquals(emptyList<TypedOption>(), typedDates("1990s", months, german))
  }
}
