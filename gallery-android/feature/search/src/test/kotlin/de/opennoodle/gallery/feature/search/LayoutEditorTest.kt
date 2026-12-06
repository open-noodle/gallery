package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.SearchSettings
import de.opennoodle.gallery.core.rest.search.SearchLayout
import de.opennoodle.gallery.core.rest.search.SearchWidget
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.WidgetSize
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Edit mode's changes (search spec 4.3, 6.1 "Layout edits", 11.2; iOS `LayoutEditorTests`): each one is saved at once as
 * `searchLayout`; a change that changes nothing and a refused add save nothing; Hide and Reset can be undone from their toast (A6).
 */
class LayoutEditorTest {
  private class Settings(search: SearchSettings = SearchSettings()) : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings(search = search))
    var writes = 0
    override fun change(edit: (AppSettings) -> AppSettings) {
      writes++
      state.value = edit(state.value)
    }
  }

  /** An editor over [settings], as the page wires it. */
  private fun editor(settings: Settings) =
    LayoutEditor(SearchLayout.read(settings.state.value.search.searchLayout)) { next -> settings.change { it.copy(search = it.search.copy(searchLayout = next.toStore)) } }

  private fun stored(settings: Settings) = settings.state.value.search.searchLayout

  private fun drawn(e: LayoutEditor) = e.layout.drawn { true }.map { "${it.id.wire}:${it.size.wire}" }

  @Test
  fun `given nothing stored, a hidden widget is saved, and its Undo stores again what was there, which was nothing`() {
    val settings = Settings()
    val e = editor(settings)
    val before = e.hide(SearchWidgetId.People)
    assertNotNull(before)
    assertEquals(listOf(SearchWidgetId.People), SearchLayout.read(stored(settings)).hiddenIds { true })
    e.restoreTo(before!!)
    assertNull(stored(settings))
    assertEquals("people:small", drawn(e).first())
  }

  @Test
  fun `every kind of edit is saved once, and the saved text reads back as what the page shows`() {
    val settings = Settings()
    val e = editor(settings)
    val edits: List<Pair<String, () -> Unit>> = listOf(
      "move" to { e.move(SearchWidgetId.Places, 0) },
      "resize" to { e.resize(SearchWidgetId.Tags, WidgetSize.Medium) },
      "step" to { e.stepSize(SearchWidgetId.Favorites) },
      "hide" to { e.hide(SearchWidgetId.Camera) },
      "restore" to { e.restore(SearchWidgetId.Camera) },
      "add quick" to { e.addQuick(SearchWidgetId.Favorites) },
      "move quick" to { e.moveQuick(SearchWidgetId.Favorites, 0) },
      "remove quick" to { e.removeQuick(SearchWidgetId.When) },
      "earlier" to { e.moveEarlier(SearchWidgetId.Untagged) },
      "reset" to { e.reset() },
    )
    for ((name, edit) in edits) {
      val was = stored(settings)
      val writes = settings.writes
      edit()
      assertNotEquals("$name was saved", was, stored(settings))
      assertEquals("$name was saved once", writes + 1, settings.writes)
      val read = SearchLayout.read(stored(settings))
      assertEquals("$name saved what it shows", e.layout.widgets, read.widgets)
      assertEquals("$name saved the quick filters", e.layout.quick, read.quick)
    }
  }

  @Test
  fun `a change that changes nothing saves nothing`() {
    val settings = Settings()
    val e = editor(settings)
    e.resize(SearchWidgetId.People, WidgetSize.Small)
    e.move(SearchWidgetId.People, 0)
    e.removeQuick(SearchWidgetId.Tags)
    assertNull(e.hide(SearchWidgetId.People).let { e.hide(SearchWidgetId.People) })
    assertEquals("only the first hide", 1, settings.writes)
  }

  @Test
  fun `given a full quick bar, one more is refused and nothing is saved`() {
    val settings = Settings()
    val e = editor(settings)
    assertTrue(e.addQuick(SearchWidgetId.Favorites) && e.addQuick(SearchWidgetId.Tags))
    assertTrue(e.isQuickFull)
    val saved = stored(settings)
    val writes = settings.writes
    assertFalse(e.addQuick(SearchWidgetId.Camera))
    assertEquals(saved, stored(settings))
    assertEquals(writes, settings.writes)
    // One already there is refused too.
    e.removeQuick(SearchWidgetId.Tags)
    assertFalse(e.addQuick(SearchWidgetId.People))
  }

  @Test
  fun `TalkBack's moves say where the widget stands, and a move that cannot change anything saves nothing`() {
    val settings = Settings()
    val e = editor(settings)
    assertEquals(SearchLayout.Position(3, 12), e.moveEarlier(SearchWidgetId.Favorites))
    assertEquals(SearchLayout.Position(1, 12), e.moveToStart(SearchWidgetId.Favorites))
    val now = stored(settings)
    assertNull(e.moveEarlier(SearchWidgetId.Favorites))
    assertEquals(now, stored(settings))
    assertEquals(SearchLayout.Position(1, 3), e.quickEarlier(SearchWidgetId.When))
    assertNull(e.quickEarlier(SearchWidgetId.When))
    assertEquals(SearchLayout.Position(3, 3), e.quickToEnd(SearchWidgetId.When))
  }

  @Test
  fun `the editor works among what the page draws, on the page's columns`() {
    val e = editor(Settings())
    e.shown = SearchWidgetId.entries.toSet() - SearchWidgetId.People
    e.columns = 2
    assertEquals(SearchLayout.Position(1, 11), e.position(SearchWidgetId.When))
    assertNull(e.position(SearchWidgetId.People))
    e.stepSize(SearchWidgetId.When)
    // When was Small; the next by area is Medium, drawn 2×2 on two columns.
    assertEquals(WidgetSize.Medium, e.layout.drawn { true }.first { it.id == SearchWidgetId.When }.size)
  }

  @Test
  fun `Reset brings back the defaults and its Undo the layout before`() {
    val settings = Settings()
    val e = editor(settings)
    e.hide(SearchWidgetId.Tags)
    e.removeQuick(SearchWidgetId.When)
    e.resize(SearchWidgetId.People, WidgetSize.Large)
    val arranged = e.layout
    val before = e.reset()!!
    assertEquals(SearchWidget.defaultLayout, e.layout.drawn { true })
    assertEquals(SearchWidget.defaultQuick, e.layout.quickIds)
    e.restoreTo(before)
    assertEquals(arranged.widgets, SearchLayout.read(stored(settings)).widgets)
    assertEquals(arranged.quick, SearchLayout.read(stored(settings)).quick)
  }

  // ---- End to end

  /**
   * Edit mode, the settings and the next launch: given the page arranged (a move, a resize, a widget hidden and the quick filters
   * changed), when the app starts again, the settings it reads give the same page and quick bar; and a stored value this version cannot
   * read stays stored until the first edit.
   */
  @Test
  fun `an arranged page survives a restart, and an unreadable one stays until the first edit`() {
    val settings = Settings()
    val e = editor(settings)
    e.move(SearchWidgetId.Text, 0)
    e.resize(SearchWidgetId.People, WidgetSize.Large)
    e.hide(SearchWidgetId.Albums)
    e.removeQuick(SearchWidgetId.Places)
    e.addQuick(SearchWidgetId.Favorites)
    e.moveQuick(SearchWidgetId.Favorites, 0)
    val read = SearchLayout.read(stored(settings))
    assertEquals(e.layout.drawn { true }, read.drawn { true })
    assertEquals(SearchWidgetId.Text, read.drawn { true }.first().id)
    assertEquals(listOf(SearchWidgetId.Albums), read.hiddenIds { true })
    assertEquals(listOf(SearchWidgetId.Favorites, SearchWidgetId.People, SearchWidgetId.When), read.quickDrawn { true })

    val newer = """{"v":2,"grid":"anything"}"""
    val kept = Settings(SearchSettings(searchLayout = newer))
    val again = editor(kept)
    assertEquals(SearchWidget.defaultLayout, again.layout.drawn { true })
    again.resize(SearchWidgetId.People, WidgetSize.Small)
    assertEquals("a change that changes nothing leaves it", newer, stored(kept))
    again.hide(SearchWidgetId.Untagged)
    assertEquals(listOf(SearchWidgetId.Untagged), SearchLayout.read(stored(kept)).hiddenIds { true })
  }
}
