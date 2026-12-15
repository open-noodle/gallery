package de.opennoodle.gallery.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.rest.search.ListPerson
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.ListToken
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A list's field at the bottom (iOS `ListSearchLayer`, `ListSearchModel`): the keyboard at once, what is
 * typed the list's, `@` and its people, Return and Backspace, ✕; and its pictures on each list, light, dark and at 1.5 times the text.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class ListSearchBarTest {
  @get:Rule val compose = createComposeRule()

  private val search = ListSearch()
  private var closed = 0
  private val owners = listOf(ListPerson("1", "Anna", 3), ListPerson("2", "Annabel", 9), ListPerson("3", "Ben", 1))
  private var shown by mutableStateOf(true)

  private fun show(list: SearchedList, people: List<ListPerson>? = owners, dark: Boolean = false, fontScale: Float = 1f, query: ListQuery = ListQuery()) {
    search.follow(list)
    search.set(query)
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.DarkMode(dark) then DeviceConfigurationOverride.FontScale(fontScale)) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme {
              Surface(Modifier.size(360.dp, 420.dp).testTag("window"), color = MaterialTheme.colorScheme.surface) {
                Box(Modifier.fillMaxSize()) { if (shown) ListSearchBar(search, people, { closed++ }) }
              }
            }
          }
        }
      }
    }
    compose.waitForIdle()
  }

  private fun query() = search.open.value?.query

  @Test
  fun `the keyboard opens at once, once, and what is typed is the list's`() {
    show(SearchedList.Albums)
    compose.onNodeWithTag("list-search-field").assertIsFocused()
    compose.onNodeWithText("Search albums").assertExists()
    compose.onNodeWithTag("list-search-field").performTextReplacement("kyto")
    assertEquals(ListQuery("kyto"), query())
    // Covered by an item opened from the list, and back: the field is there again, without the keyboard.
    shown = false
    compose.waitForIdle()
    shown = true
    compose.waitForIdle()
    compose.onNodeWithTag("list-search-field").assertIsNotFocused()
    assertEquals("still filtered", "kyto", query()?.text)
  }

  @Test
  fun `at offers the people not chosen, the most items first, then by name typed, and picking one is a token`() {
    show(SearchedList.Albums)
    compose.onNodeWithTag("list-search-field").performTextReplacement("@")
    compose.onNodeWithTag("list-search-people").assertExists()
    compose.onNodeWithText("9 Albums").assertExists()
    compose.onNodeWithTag("list-search-field").performTextReplacement("@anna")
    compose.onNodeWithTag("typing-list-person-1").performClick()
    assertEquals(ListQuery("", listOf(ListToken("1", "Anna"))), query())
    compose.onNodeWithTag("list-token-1").assertExists()
    compose.onAllNodesWithTag("list-search-people").assertCountEquals(0)
    compose.onNodeWithTag("list-search-field").assertIsFocused()
  }

  @Test
  fun `Return with at and one person offered picks them and keeps the keyboard, otherwise it closes it`() {
    show(SearchedList.Albums)
    compose.onNodeWithTag("list-search-field").performTextReplacement("@ben")
    compose.onNodeWithTag("list-search-field").performImeAction()
    assertEquals(listOf(ListToken("3", "Ben")), query()?.tokens)
    compose.onNodeWithTag("list-search-field").assertIsFocused()
    compose.onNodeWithTag("list-search-field").performTextReplacement("@ann")
    compose.onNodeWithTag("list-search-field").performImeAction()
    assertEquals("two offered: nobody picked", 1, query()?.tokens?.size)
    compose.onNodeWithTag("list-search-field").performTextReplacement("lisbon")
    compose.onNodeWithTag("list-search-field").performImeAction()
    compose.onNodeWithTag("list-search-field").assertIsNotFocused()
  }

  @Test
  fun `Backspace in empty text selects the last token, a second takes it, and the x ends the search`() {
    show(SearchedList.Spaces, query = ListQuery(tokens = listOf(ListToken("1", "Anna"), ListToken("3", "Ben"))))
    compose.onNodeWithText("with Ben").assertExists()
    // The field holds its mark alone: its deletion is Backspace at the start.
    compose.onNodeWithTag("list-search-field").performTextReplacement("")
    compose.waitForIdle()
    compose.onNodeWithTag("list-token-3").assertIsSelected()
    assertEquals("the first Backspace only selects", 2, query()?.tokens?.size)
    compose.onNodeWithTag("list-search-field").performTextReplacement("")
    assertEquals(listOf(ListToken("1", "Anna")), query()?.tokens)
    compose.onNodeWithTag("list-search-close").performClick()
    assertEquals(1, closed)
  }

  @Test
  fun `the x in the field takes the text and every person at once, and shows with people alone`() {
    show(SearchedList.Spaces, query = ListQuery(tokens = listOf(ListToken("1", "Anna"))))
    compose.onNodeWithTag("list-search-clear-text").assertExists()
    compose.onNodeWithTag("list-search-field").performTextReplacement("lisbon")
    assertEquals(ListQuery("lisbon", listOf(ListToken("1", "Anna"))), query())
    compose.onNodeWithTag("list-search-clear-text").performClick()
    compose.waitForIdle()
    assertEquals(ListQuery(), query())
    compose.onAllNodesWithTag("list-search-clear-text").assertCountEquals(0)
    assertEquals("the search stays open", 0, closed)
  }

  @Test
  fun `a list without people offers nobody after at, and filters by nothing`() {
    show(SearchedList.Places, people = null)
    compose.onNodeWithText("Search places").assertExists()
    compose.onNodeWithTag("list-search-field").performTextReplacement("@an")
    compose.onAllNodesWithTag("list-search-people").assertCountEquals(0)
  }

  // Pictures: each list's field while it is searched (the mockup's bar), with `@` open on Albums and tokens on Spaces.

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String) {
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private fun albums(dark: Boolean = false, fontScale: Float = 1f) {
    show(SearchedList.Albums, dark = dark, fontScale = fontScale)
    compose.onNodeWithTag("list-search-field").performTextReplacement("@an")
  }

  @Test fun listAlbums() = albums().also { picture("list-albums") }

  @Test fun listAlbumsDark() = albums(dark = true).also { picture("list-albums-dark") }

  @Test fun listAlbumsLargeText() = albums(fontScale = 1.5f).also { picture("list-albums-font-150") }

  private fun spaces(dark: Boolean = false, fontScale: Float = 1f) =
    show(SearchedList.Spaces, dark = dark, fontScale = fontScale, query = ListQuery("fam", listOf(ListToken("1", "Anna"))))

  @Test fun listSpaces() = spaces().also { picture("list-spaces") }

  @Test fun listSpacesDark() = spaces(dark = true).also { picture("list-spaces-dark") }

  @Test fun listSpacesLargeText() = spaces(fontScale = 1.5f).also { picture("list-spaces-font-150") }

  @Test fun listPeople() = show(SearchedList.People(), people = null).also { picture("list-people") }

  @Test fun listPeopleDark() = show(SearchedList.People(), people = null, dark = true).also { picture("list-people-dark") }

  @Test fun listPeopleLargeText() = show(SearchedList.People(), people = null, fontScale = 1.5f).also { picture("list-people-font-150") }

  @Test fun listPlaces() = show(SearchedList.Places, people = null, query = ListQuery("kyoto")).also { picture("list-places") }

  @Test fun listPlacesDark() = show(SearchedList.Places, people = null, dark = true, query = ListQuery("kyoto")).also { picture("list-places-dark") }

  @Test fun listPlacesLargeText() = show(SearchedList.Places, people = null, fontScale = 1.5f, query = ListQuery("kyoto")).also { picture("list-places-font-150") }
}
