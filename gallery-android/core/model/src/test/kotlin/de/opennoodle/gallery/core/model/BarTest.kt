package de.opennoodle.gallery.core.model

import de.opennoodle.gallery.core.model.Tab.Albums
import de.opennoodle.gallery.core.model.Tab.Archive
import de.opennoodle.gallery.core.model.Tab.Cleanup
import de.opennoodle.gallery.core.model.Tab.Favorites
import de.opennoodle.gallery.core.model.Tab.Library
import de.opennoodle.gallery.core.model.Tab.Map
import de.opennoodle.gallery.core.model.Tab.People
import de.opennoodle.gallery.core.model.Tab.Photos
import de.opennoodle.gallery.core.model.Tab.Spaces
import de.opennoodle.gallery.core.model.Tab.Trash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 6, iOS `ShellBar` and `BarArrangement`. Search is not a [Tab]: it is the bar's last place, and counts towards the limit. */
class BarTest {
  private val all = BarOffers(spaces = true, cleanup = true, trash = true)
  private val stock = BarOffers(spaces = false, cleanup = false, trash = false)

  private fun tabs(chosen: List<Tab>?, wide: Boolean = false, spacesInDock: Boolean = true, offers: BarOffers = all) =
    Bar.tabs(chosen, wide, spacesInDock, offers)

  private fun arrangement(chosen: List<Tab>?, wide: Boolean = false, offers: BarOffers = all) = BarArrangement.of(chosen, wide, true, offers)

  // Given a bar that was never arranged, when it is shown, then it is today's: Spaces or Albums by the setting, both when wide.
  @Test
  fun `never arranged is the bar as it came`() {
    assertEquals(listOf(Photos, Spaces, Library), tabs(null))
    assertEquals(listOf(Photos, Albums, Library), tabs(null, spacesInDock = false))
    assertEquals(listOf(Photos, Albums, Spaces, Library), tabs(null, wide = true, spacesInDock = false))
    assertEquals(listOf(Photos, Albums, Library), tabs(null, offers = stock))
  }

  // Given an arrangement, when it is shown, then the Library comes first whatever was saved, each place once.
  @Test
  fun `the Library is first, and each place is there once`() {
    assertEquals(listOf(Photos, People, Map), tabs(listOf(People, Photos, Map, People)))
    assertEquals(listOf(Photos), tabs(emptyList()))
  }

  // Given more places than fit, when shown, then the last ones go: four places and Search make five.
  @Test
  fun `at most five with Search, on a phone and on a wide window`() {
    val many = listOf(People, Map, Favorites, Archive, Albums)
    assertEquals(listOf(Photos, People, Map, Favorites), tabs(many))
    assertEquals(listOf(Photos, People, Map, Favorites), tabs(many, wide = true))
    assertEquals(5, Bar.limit(wide = false))
    assertEquals(5, Bar.limit(wide = true))
  }

  // Given a place the server lacks, when shown, then it is hidden; when arranged, then it is kept in what is saved.
  @Test
  fun `a place the server lacks is hidden but kept`() {
    val chosen = listOf(Spaces, People, Cleanup, Trash)
    assertEquals(listOf(Photos, People), tabs(chosen, offers = stock))
    val arranged = arrangement(chosen, offers = stock)
    assertEquals(listOf(Photos, People), arranged.places)
    assertFalse(Spaces in arranged.others)
    assertEquals(listOf(People, Spaces, Cleanup, Trash), arranged.chosen)
    // Kept places take no room.
    assertFalse(arranged.isFull)
  }

  // Given stored names, when read, then unknown ones are dropped and the Library is not stored as a choice.
  @Test
  fun `unknown stored names are dropped`() {
    assertEquals(listOf(People, Map), Bar.parse(listOf("People", "Teleporter", "Photos", "Map", "People")))
    assertNull(Bar.parse(null))
    assertEquals(listOf("People", "Map"), Bar.names(listOf(Photos, People, Map)))
  }

  // Given the settings page, when a place is added, then it goes before Search; when the bar is full, then it is refused.
  @Test
  fun `adding goes in before Search, until the bar is full`() {
    var bar = arrangement(listOf(Albums))
    bar = checkNotNull(bar.add(People))
    bar = checkNotNull(bar.add(Map, at = 1))
    assertEquals(listOf(Photos, Map, Albums, People), bar.places)
    assertTrue(bar.isFull)
    assertNull("full", bar.add(Favorites))
    assertNull("already there", arrangement(listOf(Albums)).add(Albums))
    assertNull("the server lacks it", arrangement(emptyList(), offers = stock).add(Spaces))
    assertNull("fixed", arrangement(emptyList()).add(Photos))
  }

  // Given an arranged bar, when a place is removed, moved or shifted, then the Library stays first.
  @Test
  fun `the Library stays where it is`() {
    val bar = arrangement(listOf(Albums, People, Map))
    assertNull(bar.remove(Photos))
    assertEquals(listOf(Photos, People, Map), bar.remove(Albums)?.places)
    assertEquals(listOf(Photos, People, Map, Albums), bar.move(Albums, 9)?.places)
    assertEquals(listOf(Photos, Map, Albums, People), bar.move(Map, 0)?.places)
    assertNull(bar.move(Photos, 2))
    assertNull("no change", bar.move(Albums, 1))
    assertEquals(listOf(Photos, People, Albums, Map), bar.shift(Albums, 1)?.places)
    assertNull("not before the Library", bar.shift(Albums, -1))
    assertNull("not after the last", bar.shift(Map, 1))
    assertEquals(listOf(Photos, Albums, Map, People), bar.shift(Map, -1)?.places)
  }

  // Given the settings page of a bar never arranged, then it starts from the bar as it came, and offers the rest.
  @Test
  fun `arranging starts from what the bar shows`() {
    val bar = arrangement(null)
    assertEquals(listOf(Photos, Spaces, Library), bar.places)
    assertEquals(Tab.entries - listOf(Photos, Spaces, Library), bar.others)
    assertEquals(listOf(Photos, Albums, Spaces, Library), arrangement(null, wide = true).places)
  }

  @Test
  fun `a wide window has room both ways`() {
    assertTrue(Bar.isWide(800f, 600f))
    assertFalse(Bar.isWide(900f, 420f))
  }

  @Test
  fun `what the server offers`() {
    assertEquals("nothing changes places while the server has not said", BarOffers(spaces = true, cleanup = false, trash = true), BarOffers.of(Capabilities.Unknown, cleanup = false))
    assertEquals(BarOffers(spaces = false, cleanup = true, trash = false), BarOffers.of(Capabilities(emptySet(), loaded = true), cleanup = true))
    assertTrue(Favorites in stock)
    assertFalse(Trash in stock)
  }

  @Test
  fun `every place but the first four is a page of its own`() {
    for (tab in Tab.entries) assertEquals("$tab", tab !in listOf(Photos, Albums, Spaces, Library), tab.route != null)
  }
}
