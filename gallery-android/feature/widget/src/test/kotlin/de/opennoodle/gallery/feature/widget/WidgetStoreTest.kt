package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.api.SessionEnd
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class WidgetStoreTest {
  @get:Rule val temporary = TemporaryFolder()
  private val folder by lazy { File(temporary.root, "widgets") }
  private fun store(onProblem: (Exception) -> Unit = { throw it }) = WidgetStore(folder, onProblem = onProblem)
  private val shown = ShownPhoto(anna.local, id(7), 100, 50, PhotoTitle.Album("Zürich"), id(9))
  private fun pictures() = folder.listFiles().orEmpty().map { it.name }.filter { it.endsWith(".jpg") }.sorted()

  @Test
  fun `settings and photos are there after a restart`() = blocking {
    val store = store()
    store.set(4, anna, WidgetSettings(PhotoChoice.Album(id(3)), showName = true))
    store.set(5, anna, WidgetSettings(PhotoChoice.Favorites))
    store.show(4, shown, byteArrayOf(1, 2, 3))
    val again = store()
    assertEquals(store.state.value, again.state.value)
    assertEquals(WidgetSettings(PhotoChoice.Album(id(3)), showName = true), again[4].settingsOf(anna))
    assertEquals(WidgetSettings(PhotoChoice.Favorites), again[5].settingsOf(anna))
    val kept = again[4].shown!!
    assertEquals(shown, kept.copy(picture = ""))
    assertArrayEquals(byteArrayOf(1, 2, 3), again.picture(kept).readBytes())
  }

  @Test
  fun `a widget nobody set shows all photos, and another account has its own choice`() = blocking {
    val store = store()
    assertEquals(WidgetSettings(PhotoChoice.All, false), store[1].settingsOf(anna))
    store.set(1, anna, WidgetSettings(PhotoChoice.Album(id(3))))
    assertEquals(WidgetSettings(), store[1].settingsOf(ben))
    store.set(1, ben, WidgetSettings(PhotoChoice.Favorites))
    assertEquals("as it was", WidgetSettings(PhotoChoice.Album(id(3))), store[1].settingsOf(anna))
  }

  @Test
  fun `a new photo takes the place of the one before, in another file`() = blocking {
    val store = store()
    store.show(1, shown, byteArrayOf(1))
    store.show(2, shown, byteArrayOf(2))
    val first = store[1].shown!!
    store.show(1, shown, byteArrayOf(3))
    assertTrue(store[1].shown!!.picture != first.picture)
    assertEquals(2, pictures().size)
    assertArrayEquals(byteArrayOf(2), store.picture(store[2].shown!!).readBytes())
    assertArrayEquals(byteArrayOf(3), store.picture(store[1].shown!!).readBytes())
  }

  @Test
  fun `without a photo it says why, and no picture is left`() = blocking {
    val store = store()
    store.show(1, shown, byteArrayOf(1))
    store.clear(1, NoPhoto.Unreachable)
    assertNull(store[1].shown)
    assertEquals(NoPhoto.Unreachable, store[1].without)
    assertEquals(emptyList<String>(), pictures())
  }

  @Test
  fun `the photos that may not be shown go from the widgets that show them`() = blocking {
    val store = store()
    store.show(1, shown, byteArrayOf(1))
    store.show(2, shown.copy(asset = id(8)), byteArrayOf(2))
    assertEquals(setOf(1), store.drop(setOf(id(7))))
    assertNull(store[1].shown)
    assertEquals(id(8), store[2].shown!!.asset)
    assertEquals(listOf(store[2].shown!!.picture), pictures())
  }

  @Test
  fun `widgets that were taken away are forgotten`() = blocking {
    val store = store()
    store.set(1, anna, WidgetSettings(PhotoChoice.Favorites))
    store.show(1, shown, byteArrayOf(1))
    store.show(2, shown, byteArrayOf(2))
    store.keepOnly(setOf(2, 3))
    assertEquals(setOf(2), store().state.value.keys)
    assertEquals(listOf(store[2].shown!!.picture), pictures())
  }

  @Test
  fun `every end of a session takes the photos and leaves what was chosen`() = blocking {
    for (reason in SessionEnd.entries) {
      val store = store()
      store.set(1, anna, WidgetSettings(PhotoChoice.Album(id(3)), true))
      store.show(1, shown, byteArrayOf(1))
      File(folder, "leftover.jpg").writeText("from a process that died")
      var drawn = 0
      store.sessionEnd { drawn++ }.onEnd(anna, reason)
      assertNull("$reason", store[1].shown)
      assertEquals("$reason", emptyList<String>(), pictures())
      assertEquals("$reason", 1, drawn)
      val kept = File(folder, "widgets.json").readText()
      assertTrue("$reason: $kept", "Zürich" !in kept && id(7).toString() !in kept)
      assertEquals("$reason", WidgetSettings(PhotoChoice.Album(id(3)), true), store()[1].settingsOf(anna))
    }
  }

  @Test
  fun `on a full phone the pictures go all the same, and the end is not done yet`() = blocking {
    val store = store()
    store.show(1, shown, byteArrayOf(1))
    // Where the next document is written there is something that cannot be written to.
    File(folder, "widgets.json.new").apply { delete() }.mkdirs()
    File(folder, "widgets.json.new/x").writeText("")
    try {
      store.sessionEnd { fail("not yet") }.onEnd(anna, SessionEnd.SignedOut)
      fail()
    } catch (_: IOException) {
    }
    assertNull(store[1].shown)
    assertEquals(emptyList<String>(), pictures())
  }

  @Test
  fun `what cannot be read is as if there were none, and a later version's is read`() = blocking {
    folder.mkdirs()
    File(folder, "widgets.json").writeText("""{"widgets":{"1":{"settings":{"anna":{"choice":{"type":"favorites"},"new":1}},"without":"Later"}}}""")
    assertEquals(WidgetSettings(PhotoChoice.Favorites), store()[1].settingsOf(anna))
    assertEquals(NoPhoto.Loading, store()[1].without)
    File(folder, "widgets.json").writeText("""{"widgets":{"1":{"settings":{"anna":{"choice":{"type":"of later"}}}}}}""")
    var problems = 0
    assertEquals(emptyMap<Int, StoredWidget>(), store { problems++ }.state.value)
    assertEquals(1, problems)
  }
}
