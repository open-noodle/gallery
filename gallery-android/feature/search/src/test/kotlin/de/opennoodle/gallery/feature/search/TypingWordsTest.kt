package de.opennoodle.gallery.feature.search

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SelectionActionEntry
import de.opennoodle.gallery.core.rest.search.TypingAction
import de.opennoodle.gallery.core.rest.search.TypingContext
import de.opennoodle.gallery.core.rest.search.TypingRegistry
import de.opennoodle.gallery.core.rest.search.TypingText
import de.opennoodle.gallery.core.rest.search.WidgetText
import de.opennoodle.gallery.core.rest.search.selection
import de.opennoodle.gallery.core.rest.search.standard
import de.opennoodle.gallery.core.rest.search.symbol
import de.opennoodle.gallery.core.rest.search.word
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Typing's words and symbols reach the screen (search spec 4.4, 4.6; iOS `TypingModelTests.everyTitleReadsInEnglish`). */
@RunWith(AndroidJUnit4::class)
class TypingWordsTest {
  @get:Rule val compose = createComposeRule()

  private val scopes = listOf(
    SearchScope.Photos(), SearchScope.Album("a"), SearchScope.SpaceAlbum("a"), SearchScope.Space("s"), SearchScope.PersonalPerson("p"),
    SearchScope.SpacePerson("s", "p"), SearchScope.Place("Kyoto"), SearchScope.Favorites, SearchScope.Archive("u"), SearchScope.Videos,
    SearchScope.RecentlyAdded("u"), SearchScope.RecentlyTaken("u"),
  )

  private fun english(): Words {
    var words: Words? = null
    compose.setContent { ProvideStrings(rememberStringsLoader()) { words = Words(LocalStrings.current) } }
    compose.waitUntil(5_000) { words != null }
    return words!!
  }

  @Test fun `every title the registry, the actions, the prefixes and the scopes name reads in English, never as a key`() {
    val words = english()
    val c = TypingContext(SearchScope.Photos(), total = 1234)
    val actions = TypingAction.standard.map { words.typing(it.title(c)) }
    val picks = TypingAction.selection(listOf(SelectionActionEntry("share", WidgetText.Key("share"), "Share"))).map { words.typing(it.title(c)) }
    val sections = TypingRegistry.standard.sources.mapNotNull { it.title(c) }.map(words::typing) +
      TypingRegistry.standard.prefixes.map { words.typingKey(it.label) } + scopes.map { words.typingText(it.word) } +
      listOf(TypingText.Counted("selected_count", 12), TypingText.Counted("search_kind_space", 2), TypingText.key("search_all_your_photos")).map(words::typing)
    for (title in actions + picks + sections) assertFalse(title, title.contains("_") || title.contains("{"))
    assertTrue(actions.containsAll(listOf("Select all 1,234", "Add all 1,234 to an album…", "Settings", "Trash", "Backup", "Map", "Archive")))
    assertEquals(listOf("Add to album…", "Create album", "Add to space…"), picks.take(3))
    assertTrue(sections.containsAll(listOf("Top hit", "Albums & spaces", "Recently opened", "Recent", "12 selected", "Space · 2 photos", "Library", "Go to")))
    assertEquals(listOf("People", "Tags", "Albums", "Actions"), TypingRegistry.standard.prefixes.map { words.typingKey(it.label) })
    assertEquals("Photos that look like “dogs”", words.typing(TypingText.LooksLike("dogs")))
    assertEquals("Add 12 photos to", words.typing(TypingText.Counted("search_add_photos_to", 12)))
    assertEquals("New album “Road trip”", words.typing(TypingText.Named("search_new_album_named", "Road trip")))
    assertEquals("with 1 photo", words.typing(TypingText.Counted("search_with_photos", 1)))
    assertEquals("Back to Library", words.typing(TypingText.BackTo(WidgetText.Key("library"))))
    assertEquals("Anna · Favorites", words.typing(TypingText.Joined(listOf(WidgetText.Verbatim("Anna"), WidgetText.Key("favorites")))))
  }

  @Test fun `every symbol typing names is drawn`() {
    val names = TypingAction.standard.map { it.icon } + TypingAction.selection(emptyList()).map { it.icon } + scopes.map { it.symbol } +
      listOf("History", "Search", "MoreHoriz", "AddCircle", "PhotoLibrary")
    for (name in names.toSet()) assertNotNull(name, typingSymbol(name))
  }
}
