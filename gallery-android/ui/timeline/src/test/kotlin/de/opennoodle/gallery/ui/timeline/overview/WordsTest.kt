package de.opennoodle.gallery.ui.timeline.overview

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.intl.LocaleList
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What is written, in the language of the app, and what the menu offers. */
@RunWith(AndroidJUnit4::class)
class WordsTest {
  @get:Rule val compose = createComposeRule()

  private fun strings(language: String): Strings {
    lateinit var found: Strings
    compose.setContent { In(language) { found = it } }
    compose.waitForIdle()
    return found
  }

  @Composable
  private fun In(language: String, take: (Strings) -> Unit) = DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList(language))) {
    ProvideStrings(rememberStringsLoader()) { take(LocalStrings.current) }
  }

  private val march = Span(0, 1234, 2025 * 12 + 2)

  @Test fun `English`() {
    val words = AppOverviewWords(strings("en"))
    assertEquals("March", words.month(march))
    assertEquals("March 2025", words.monthAndYear(march))
    assertEquals("March 2025, 1,234 photos, show days", words.card(words.monthAndYear(march), march.count, false))
    assertEquals("2025, 1 photo, show months", words.card(words.year(2025), 1, true))
    assertEquals("JFMAMJJASOND", words.initials.joinToString(""))
    assertEquals("March 3, 2025", words.day(day(2025, 3, 3)))
  }

  @Test fun `German`() {
    val words = AppOverviewWords(strings("de"))
    assertEquals("März 2025", words.monthAndYear(march))
    assertEquals("1.234 Fotos", words.photos(1234))
    assertEquals("3. März 2025", words.day(day(2025, 3, 3)))
  }

  @Test fun `Polish months stand alone, and its counts agree`() {
    val words = AppOverviewWords(strings("pl"))
    assertEquals("marzec", words.month(march))
    assertEquals("2 zdjęcia", words.photos(2))
    assertEquals("5 zdjęć", words.photos(5))
  }

  @Test fun `years and days before 1970`() {
    val words = AppOverviewWords(strings("en"))
    assertEquals("December 1899", words.monthAndYear(Span(0, 1, 1899 * 12 + 11)))
    assertEquals("December 31, 1899", words.day(day(1899, 12, 31)))
  }

  // ---- the header

  private val index = OverviewIndex.of(months(2025, 2012) { _, _ -> 10 })

  @Test fun `the header says what is looked at`() {
    val strings = strings("en")
    val words = AppOverviewWords(strings)
    assertNull("All says it itself", overviewTitle(Grouping.All, index, 2020, strings, words))
    val years = overviewTitle(Grouping.Years, index, 2020, strings, words)!!
    assertEquals("Years", years.text)
    assertEquals("1,680 photos since 2012", years.line)
    val months = overviewTitle(Grouping.Months, index, 2020, strings, words)!!
    assertEquals("2020", months.text)
    assertEquals("Months", months.line)
    assertTrue("another year rolls the way time goes", overviewTitle(Grouping.Months, index, 2021, strings, words)!!.order > months.order)
    assertTrue("another view fades", years.kind != months.kind)
    assertEquals("2025", overviewTitle(Grouping.Months, index, null, strings, words)!!.text)
  }

  @Test fun `the header without photos`() {
    val strings = strings("en")
    val words = AppOverviewWords(strings)
    for (none in listOf(null, OverviewIndex.of(listOf(IntArray(0))))) {
      assertNull(overviewTitle(Grouping.Years, none, null, strings, words)!!.line)
      assertEquals("Months", overviewTitle(Grouping.Months, none, null, strings, words)!!.text)
    }
  }

  // ---- the library view

  @Test fun `the menu offers Both, Personal and Spaces, one of them on`() {
    var chosen: LibraryView? = null
    val group = libraryViewGroup(strings("en"), LibraryView.Personal) { chosen = it }
    assertEquals("Photos shown", group.title)
    assertEquals(listOf(false, true, false), group.options.map { it.on })
    assertTrue(group.options.all { it.exclusive })
    group.options[2].choose()
    assertEquals(LibraryView.Spaces, chosen)
  }

  @Test fun `what is chosen counts only while a space is on the timeline`() {
    assertEquals(LibraryView.Both, shownLibraryView(LibraryView.Spaces, hasSpace = false))
    assertEquals(LibraryView.Spaces, shownLibraryView(LibraryView.Spaces, hasSpace = true))
    assertEquals("not read yet counts as one, so that nothing loads twice", LibraryView.Spaces, shownLibraryView(LibraryView.Spaces, hasSpace = null))
  }

  @Test fun `a text search spans every photo`() {
    for (has in listOf(true, false, null)) assertEquals(LibraryView.Both, shownLibraryView(LibraryView.Personal, has, isTextSearch = true))
  }
}
