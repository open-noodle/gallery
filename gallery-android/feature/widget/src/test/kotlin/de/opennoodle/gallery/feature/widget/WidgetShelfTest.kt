package de.opennoodle.gallery.feature.widget

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.memories.DayMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** The shelf in the app's process and its file, and what the writer puts on it from the database. */
@RunWith(AndroidJUnit4::class)
class WidgetShelfTest {
  @get:Rule val temporary = TemporaryFolder()
  private val folder by lazy { File(temporary.root, "shelf") }
  private val sessions = FakeSessions()
  private val photos = FakePhotos()
  private val server = FakeServer()
  private val albums = mutableListOf(id(50) to "Zürich")
  private var today = LocalDate.of(2026, 3, 9)
  private fun now() = today.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
  private val shelf by lazy { WidgetShelf(folder) }
  private val writer by lazy { ShelfWriter(sessions, shelf, photos, server, { albums.toList() }, { "$it years ago" }, { today }, ::now) }

  private fun write(vararg wanted: WidgetSource) = blocking { writer.write(wanted.toSet()) }
  private val written get() = (shelf.contents.value as ShelfContents.Ready).shelf
  private fun ids(source: WidgetSource) = written[source]?.photos?.map { it.id.low.toInt() }

  @Test
  fun `what was written is read again by a process that starts cold, and nothing else is`() = blocking {
    assertEquals(ShelfContents.SignedOut, shelf.contents.value)
    val one = Shelf(1, "anna", mapOf("all" to ShelfSet(listOf(ShelfPhoto(id(1), "1.jpg", "asset?id=${id(1)}", takenAt = "2020-01-01")))), listOf(ShelfCollection("album:${id(50)}", "Zürich", "album")))
    shelf.write(one)
    assertEquals(ShelfContents.Ready(one), WidgetShelf(folder).contents.value)
    File(folder, "shelf.json").writeText("""{"format":3}""")
    assertEquals("a later version's is waiting", ShelfContents.Waiting, WidgetShelf(folder).contents.value)
    shelf.clear()
    assertEquals(ShelfContents.SignedOut, shelf.contents.value)
    assertEquals(emptyList<String>(), folder.list().orEmpty().toList())
  }

  @Test
  fun `another account's shelf is not this one's`() {
    val one = ShelfContents.Ready(Shelf(1, "anna"))
    assertEquals(one, one.of("anna"))
    assertEquals(ShelfContents.Waiting, one.of("ben"))
  }

  @Test
  fun `all photos and favorites always, an album and memories when a widget shows them, under the account's name`() {
    photos.library += listOf(photo(1), photo(2, owner = ben), photo(3, visibility = AssetVisibility.Archive), photo(4, favorite = true))
    photos.favorites += listOf(photo(4, favorite = true), photo(5, owner = ben, favorite = true))
    photos.albums[id(50)] = listOf(photo(6, owner = ben), photo(7, visibility = AssetVisibility.Archive), photo(8, visibility = AssetVisibility.Locked))
    server.memories = listOf(DayMemory(id(90), 2021, listOf(id(4), id(1))))
    write()
    assertEquals("anna", written.account)
    assertEquals("the viewer's own, in the timeline", listOf(1, 4), ids(WidgetSource.All))
    assertEquals(listOf(4), ids(WidgetSource.Favorites))
    assertNull(ids(WidgetSource.Album(id(50))))
    assertNull(ids(WidgetSource.Memories))
    assertEquals(emptyList<String>(), server.asked)
    assertEquals(listOf(ShelfCollection("album:${id(50)}", "Zürich", "album", "albums")), written.collections)
    write(WidgetSource.Album(id(50)), WidgetSource.Memories)
    assertEquals("whoever added it, archived too", listOf(6, 7), ids(WidgetSource.Album(id(50))))
    assertEquals("in the server's order", listOf(4, 1), ids(WidgetSource.Memories))
    val memory = written[WidgetSource.Memories]!!.photos.first()
    assertEquals(ShelfMemory(id(90), "5 years ago", 5, 2), memory.memory)
    assertEquals("memory?id=${id(90)}" to "5 years ago", memory.link to memory.caption)
    assertEquals("asset?id=${id(6)}&in=album:${id(50)}", written[WidgetSource.Album(id(50))]!!.photos.first().link)
    assertEquals("2020-01-01", written[WidgetSource.All]!!.photos.first().takenAt)
    assertEquals(listOf("memories 2026-03-09"), server.asked)
  }

  @Test
  fun `without the server today's memories stay for their day, and are asked for again`() {
    photos.library += photo(1)
    server.memories = listOf(DayMemory(id(90), 2021, listOf(id(1))))
    write(WidgetSource.Memories)
    server.error = AppError.Offline
    write(WidgetSource.Memories)
    assertEquals(listOf(1), ids(WidgetSource.Memories))
    assertFalse(written[WidgetSource.Memories]!!.isIncomplete)
    today = today.plusDays(1)
    write(WidgetSource.Memories)
    assertEquals("yesterday's are not today's", ShelfSet(emptyList(), isIncomplete = true), written[WidgetSource.Memories])
  }

  @Test
  fun `nothing is written for nobody, nor for a session that ended meanwhile`() {
    photos.library += photo(1)
    sessions.state.value = SessionState.SignedOut
    write()
    assertEquals(ShelfContents.SignedOut, shelf.contents.value)
    sessions.state.value = SessionState.Active(Session(anna, 1))
    sessions.meanwhile = { sessions.state.value = SessionState.SignedOut }
    write()
    assertEquals(ShelfContents.SignedOut, shelf.contents.value)
    assertFalse(folder.exists())
  }

  @Test
  fun `the shelf goes with the session`() = blocking {
    photos.library += photo(1)
    write()
    shelf.sessionEnd().onEnd(anna, SessionEnd.Expired)
    assertEquals(ShelfContents.SignedOut, WidgetShelf(folder).contents.value)
  }
}
