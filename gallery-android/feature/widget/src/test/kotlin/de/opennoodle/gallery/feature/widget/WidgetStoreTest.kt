package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.api.SessionEnd
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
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
  fun `a photo frame's place is kept by kind, source and size, shared by widgets alike, and goes with the session`() = blocking {
    val store = store()
    val album = WidgetStateKey("random", "album:${id(3)}", "systemSmall")
    store.keepState(album, WidgetState(7, 1_000, 2))
    store.keepState(album, WidgetState(8, 2_000))
    assertEquals("the first stays", WidgetState(7, 1_000, 2), store.widgetState(album))
    assertNull("another size has its own", store.widgetState(album.copy(family = "systemLarge")))
    store.set(1, anna, WidgetSettings())
    assertEquals("after a restart", WidgetState(7, 1_000, 2), store().widgetState(album))
    val document = Json.parseToJsonElement(File(folder, "widgets.json").readText()).jsonObject
    assertEquals(setOf("random|album:${id(3)}|systemSmall"), document.getValue("states").jsonObject.keys)
    store.endSession()
    assertNull(store.widgetState(album))
    assertNull(store().widgetState(album))
  }

  @Test
  fun `no more places are kept than widgets are placed at once, the newest`() = blocking {
    val store = store()
    repeat(70) { store.keepState(WidgetStateKey("random", "all", "f$it"), WidgetState(1, it.toLong())) }
    assertNull(store.widgetState(WidgetStateKey("random", "all", "f5")))
    assertEquals(WidgetState(1, 6), store.widgetState(WidgetStateKey("random", "all", "f6")))
    assertEquals(WidgetState(1, 69), store().widgetState(WidgetStateKey("random", "all", "f69")))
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
  fun `a later version's fields are read past, and a choice of a later version is kept as it was`() = blocking {
    folder.mkdirs()
    File(folder, "widgets.json").writeText("""{"widgets":{"1":{"settings":{"anna":{"choice":{"type":"favorites"},"new":1}},"without":"Later"}}}""")
    assertEquals(WidgetSettings(PhotoChoice.Favorites), store()[1].settingsOf(anna))
    assertEquals(NoPhoto.Loading, store()[1].without)
    File(folder, "widgets.json").writeText("""{"widgets":{"1":{"settings":{"anna":{"choice":{"type":"of later"}}}}}}""")
    var problems = 0
    val choice = store { problems++ }[1].settingsOf(anna).choice
    assertTrue("$choice", choice is PhotoChoice.Unknown)
    assertEquals(0, problems)
  }

  private val file get() = File(folder, "widgets.json")
  private fun entries() = Json.parseToJsonElement(file.readText()).jsonObject.getValue("widgets").jsonObject

  /** Written by this version, beside one of a later version: a place it does not know, with a field it does not know. */
  private val later = """{"widgets":{
    "1":{"settings":{"anna":{"choice":{"type":"album","id":"${id(3)}"},"showName":true}},"without":"Empty"},
    "2":{"settings":{"anna":{"choice":{"type":"place","name":"Lisbon","extra":1},"caption":"placeAndDate"}},"without":"Loading","next":[1,2]}
  }}"""

  @Test
  fun `the widgets of a later version are written back as they were when another is set`() = blocking {
    folder.mkdirs()
    file.writeText(later)
    val before = Json.parseToJsonElement(later).jsonObject.getValue("widgets").jsonObject
    val store = store()
    assertEquals(PhotoChoice.Album(id(3)), store[1].settingsOf(anna).choice)
    assertTrue(store[2].settingsOf(anna).choice is PhotoChoice.Unknown)
    store.set(3, anna, WidgetSettings(PhotoChoice.Favorites))
    val after = entries()
    assertEquals(before.getValue("1"), after.getValue("1"))
    assertEquals(before.getValue("2"), after.getValue("2"))
    assertEquals(WidgetSettings(PhotoChoice.Favorites), store()[3].settingsOf(anna))
  }

  @Test
  fun `a widget's choice and fields of a later version stay while it shows photos, and for another account's choice`() = blocking {
    folder.mkdirs()
    file.writeText(later)
    val before = Json.parseToJsonElement(later).jsonObject.getValue("widgets").jsonObject.getValue("2").jsonObject
    val store = store()
    store.show(2, shown, byteArrayOf(1))
    store.set(2, ben, WidgetSettings(PhotoChoice.Favorites))
    val after = entries().getValue("2").jsonObject
    assertEquals(before.getValue("settings").jsonObject.getValue("anna"), after.getValue("settings").jsonObject.getValue("anna"))
    assertEquals(before.getValue("next"), after.getValue("next"))
    assertEquals(WidgetSettings(PhotoChoice.Favorites), store()[2].settingsOf(ben))
    assertEquals(shown, store()[2].shown!!.copy(picture = ""))
    // Chosen again here, it is what was chosen here.
    store.set(2, anna, WidgetSettings(PhotoChoice.Favorites))
    assertEquals(WidgetSettings(PhotoChoice.Favorites), store()[2].settingsOf(anna))
    assertEquals("""{"choice":{"type":"favorites"},"showName":false,"caption":null}""", entries().getValue("2").jsonObject.getValue("settings").jsonObject.getValue("anna").toString())
  }

  @Test
  fun `a widget that cannot be read fails alone, and stays in the file`() = blocking {
    folder.mkdirs()
    file.writeText("""{"widgets":{"1":{"settings":{"anna":{"choice":{"type":"favorites"}}}},"2":{"settings":5},"x":{},"4":{"settings":{"anna":{"choice":{"type":"album","id":"${id(3)}"}}},"shown":{"title":{"type":"of later"}}}}}""")
    val problems = ArrayList<Exception>()
    val store = store { problems += it }
    assertEquals(WidgetSettings(PhotoChoice.Favorites), store[1].settingsOf(anna))
    assertEquals(WidgetSettings(), store[2].settingsOf(anna))
    assertEquals("a photo it cannot read is none", WidgetSettings(PhotoChoice.Album(id(3))), store[4].settingsOf(anna))
    assertNull(store[4].shown)
    assertTrue("$problems", problems.isNotEmpty())
    store.set(3, anna, WidgetSettings(PhotoChoice.Favorites))
    assertEquals("""{"settings":5}""", entries().getValue("2").toString())
    assertEquals("{}", entries().getValue("x").toString())
    assertEquals(setOf("1", "2", "3", "4", "x"), entries().keys)
  }

  @Test
  fun `a file that cannot be read is never written empty`() = blocking {
    folder.mkdirs()
    file.writeText("""{"widgets":{"1":""")
    var problems = 0
    val store = store { problems++ }
    assertEquals(emptyMap<Int, StoredWidget>(), store.state.value)
    assertEquals(1, problems)
    store.keepOnly(emptySet())
    store.endSession()
    assertEquals("""{"widgets":{"1":""", file.readText())
    store.set(1, anna, WidgetSettings(PhotoChoice.Favorites))
    assertEquals(WidgetSettings(PhotoChoice.Favorites), store()[1].settingsOf(anna))
  }

  @Test
  fun `widgets taken away go from the file, those that could not be read too`() = blocking {
    folder.mkdirs()
    file.writeText("""{"widgets":{"1":{"settings":5},"2":{"settings":{"anna":{"choice":{"type":"place","id":"x"}}}}}}""")
    val store = store { }
    store.keepOnly(setOf(3))
    assertEquals(emptySet<String>(), entries().keys)
  }

  @Test
  fun `a Birthdays widget keeps whose birthdays it shows, and an older one reads a choice it does not know as unknown, as it was`() {
    val everyone = PhotoChoice.Birthdays(null)
    val favorites = PhotoChoice.Birthdays(WidgetSource.Birthdays.Whose.Favorites)
    val family = PhotoChoice.Birthdays(WidgetSource.Birthdays.Whose.Space(id(60)))
    val written = listOf(everyone, favorites, family).map { Json.encodeToString(PhotoChoiceSerializer, it) }
    assertEquals(listOf("""{"type":"birthdays"}""", """{"type":"birthdays","of":"favorites"}""", """{"type":"birthdays","space":"${id(60)}"}"""), written)
    assertEquals(listOf(everyone, favorites, family), written.map { Json.decodeFromString(PhotoChoiceSerializer, it) })
    assertEquals(listOf("birthdays", "birthdays:favorites", "birthdays:space:${id(60)}"), listOf(everyone, favorites, family).map { it.source.identity })
    assertEquals(family, WidgetSource.of("birthdays:space:${id(60)}").choice)
    val later = """{"type":"birthdays","of":"pets"}"""
    assertEquals(PhotoChoice.Unknown(Json.parseToJsonElement(later)), Json.decodeFromString(PhotoChoiceSerializer, later))
  }
}
