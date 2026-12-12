package de.opennoodle.gallery.feature.search

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a move that dropped people says (slice 21h, search spec 11.3; iOS `SearchWordsTests`): which page it is, by the scope moved
 * into, the names listed, and an unnamed person read as "Unknown".
 */
@RunWith(AndroidJUnit4::class)
class DroppedWordsTest {
  @get:Rule val compose = createComposeRule()

  private fun english(): Words {
    var words: Words? = null
    compose.setContent { ProvideStrings(rememberStringsLoader()) { words = Words(LocalStrings.current) } }
    compose.waitUntil(5_000) { words != null }
    return words!!
  }

  @Test fun `each scope says it its own way, names listed, the unnamed as Unknown`() {
    val words = english()
    fun said(names: List<String>, into: SearchScope) = words.dropped(SearchDropped(names, into))
    assertEquals("Anna isn't in this space", said(listOf("Anna"), SearchScope.Space("s")))
    assertEquals("Anna isn't in this space", said(listOf("Anna"), SearchScope.SpacePerson("s", "p")))
    assertEquals("Anna and Ben aren't in this album", said(listOf("Anna", "Ben"), SearchScope.Album("a")))
    assertEquals("Pia isn't in this album", said(listOf("Pia"), SearchScope.SpaceAlbum("a")))
    assertEquals("Unknown isn't in your Library", said(listOf(""), SearchScope.Photos()))
    assertEquals("Pia, Unknown, and Quinn aren't searched here", said(listOf("Pia", " ", "Quinn"), SearchScope.Archive("me")))
  }

  @Test fun `the scope pill names its page, or what it is`() {
    val words = english()
    assertEquals("Trip", words.scopeName(SearchScope.Album("a"), "Trip"))
    assertEquals("Album", words.scopeName(SearchScope.SpaceAlbum("a"), null))
    assertEquals("Space", words.scopeName(SearchScope.Space("s"), " "))
  }
}
