package de.opennoodle.gallery.feature.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.memories.DayMemory
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class WidgetRefresherTest {
  @get:Rule val temporary = TemporaryFolder()
  private val folder by lazy { File(temporary.root, "widgets") }
  private val store by lazy { WidgetStore(folder) }
  private val sessions = FakeSessions()
  private val photos = FakePhotos()
  private val server = FakeServer()
  private val albums = HashMap(mapOf(id(50) to "Zürich"))
  private val failing = HashMap<Int, ImageError>()
  private val sides = ArrayList<Int>()
  private val problems = ArrayList<Throwable>()
  private var today = LocalDate.of(2026, 3, 9)
  private var size = 100
  private var beforePicture: suspend () -> Unit = {}

  private suspend fun picture(photo: AssetDetails, side: Int): Bitmap {
    beforePicture()
    sides += side
    failing[photo.ref.row.low.toInt()]?.let { throw it }
    return bitmap(400, 300)
  }

  private val refresher by lazy { WidgetRefresher(sessions, store, photos, server, albums::get, ::picture, { today }, Random(2)) { problems += it } }

  private fun box() = WidgetBox(listOf(PixelSize(size, size)), Long.MAX_VALUE)
  private fun refresh(kind: WidgetKind = WidgetKind.Random, again: Boolean = false, widget: Int = 1) = blocking { refresher.refresh(widget, kind, box(), again) }
  private fun set(choice: PhotoChoice, showName: Boolean = false) = blocking { store.set(1, anna, WidgetSettings(choice, showName)) }
  private val shown get() = store[1].shown
  private fun shownId() = shown?.asset?.low?.toInt()

  // Random

  @Test
  fun `all photos, favorites or one album, with its name where it is wanted`() {
    photos.library += photo(1)
    photos.favorites += photo(2)
    photos.albums[id(50)] = listOf(photo(3))
    refresh()
    assertEquals(1 to null, shownId() to shown!!.title)
    set(PhotoChoice.All, showName = true)
    refresh()
    assertEquals(1 to null, shownId() to shown!!.title)
    set(PhotoChoice.Favorites)
    refresh()
    assertEquals(2 to null, shownId() to shown!!.title)
    set(PhotoChoice.Favorites, showName = true)
    refresh()
    assertEquals(2 to PhotoTitle.Favorites, shownId() to shown!!.title)
    set(PhotoChoice.Album(id(50)))
    refresh()
    assertEquals(3 to null, shownId() to shown!!.title)
    set(PhotoChoice.Album(id(50)), showName = true)
    refresh()
    assertEquals(3 to PhotoTitle.Album("Zürich"), shownId() to shown!!.title)
    assertEquals("as it is called now", PhotoTitle.Album("Zug"), run { albums[id(50)] = "Zug"; refresh(); shown!!.title })
  }

  @Test
  fun `a name is one line, whatever the server calls it`() {
    photos.albums[id(50)] = listOf(photo(3))
    albums[id(50)] = "a\u202Eb\nc" + "d".repeat(500)
    set(PhotoChoice.Album(id(50)), showName = true)
    refresh()
    assertEquals(PhotoTitle.Album("ab c" + "d".repeat(196)), shown!!.title)
  }

  @Test
  fun `what is remembered of a photo is what its tap and its description need`() {
    photos.library += photo(5)
    refresh()
    assertEquals(ShownPhoto("anna", id(5), today.toEpochDay(), LocalDate.of(2020, 1, 5).toEpochDay(), null, null, shown!!.picture), shown)
    val kept = BitmapFactory.decodeFile(store.picture(shown!!).path)
    assertEquals(100 to 100, kept.width to kept.height)
    assertEquals(listOf(100), sides)
  }

  @Test
  fun `an album or favorites without photos is any photo, without a name, and one that is gone too`() {
    photos.library += photo(1)
    for (choice in listOf(PhotoChoice.Favorites, PhotoChoice.Album(id(50)), PhotoChoice.Album(id(51)))) {
      blocking { store.clear(1, NoPhoto.Loading) }
      set(choice, showName = true)
      refresh()
      assertEquals("$choice", 1 to null, shownId() to shown!!.title)
    }
  }

  @Test
  fun `no photo twice in a row where there are others`() {
    photos.library += listOf(photo(1), photo(2))
    refresh()
    repeat(5) {
      val before = shownId()
      refresh()
      assertTrue(shownId() != before)
    }
    photos.library.removeAt(0)
    repeat(2) { refresh() }
    assertEquals("the only one", 2, shownId())
  }

  @Test
  fun `one whose picture is gone or cannot be shown is not it`() {
    photos.library += listOf(photo(1), photo(2), photo(3))
    failing[1] = ImageError.Undecodable("jxl")
    failing[2] = ImageError.Missing()
    refresh()
    assertEquals(3, shownId())
  }

  @Test
  fun `an account without photos says so`() {
    refresh()
    assertEquals(null to NoPhoto.Empty, shown to store[1].without)
  }

  // Privacy

  @Test
  fun `a photo the server does not let be seen any more is not it, although it is still here`() {
    photos.library += listOf(photo(1), photo(2))
    server.refused += id(1)
    repeat(3) {
      refresh()
      assertEquals(2, shownId())
    }
    server.refused += id(2)
    refresh()
    assertEquals(null to NoPhoto.Empty, shown to store[1].without)
    assertEquals("nothing left of it", listOf("widgets.json"), folder.list()!!.toList())
  }

  @Test
  fun `locked, trashed and hidden photos are never shown, wherever they come from`() {
    val bad = listOf(photo(1, visibility = AssetVisibility.Locked), photo(2, visibility = AssetVisibility.Hidden), photo(3, deletedAt = 1), photo(4, visibility = null))
    photos.library += bad
    photos.favorites += bad
    photos.albums[id(50)] = bad
    server.memories = listOf(DayMemory(id(90), 2020, bad.map { it.ref.remote!! }))
    for (choice in listOf(PhotoChoice.All, PhotoChoice.Favorites, PhotoChoice.Album(id(50)))) {
      set(choice)
      for (kind in WidgetKind.entries) {
        refresh(kind)
        assertNull("$choice $kind", shown)
      }
    }
    assertEquals("not even fetched", emptyList<Int>(), sides)
  }

  @Test
  fun `one that was locked while the server cannot be asked goes`() {
    photos.library += photo(1)
    refresh()
    photos.library.clear()
    server.error = AppError.Offline
    photos.library += photo(2)
    failing[2] = ImageError.Unavailable(null)
    refresh()
    assertEquals(null to NoPhoto.Unreachable, shown to store[1].without)
  }

  @Test
  fun `the server's no counts for the one that is shown, whatever else fails`() {
    photos.library += listOf(photo(1), photo(2))
    failing[2] = ImageError.Unavailable(null)
    refresh()
    assertEquals(1, shownId())
    server.refused += id(1)
    refresh()
    assertNull(shown)
  }

  @Test
  fun `nobody signed in, nothing is asked and nothing shown`() {
    photos.library += photo(1)
    for (state in listOf(SessionState.SignedOut, SessionState.Expired(anna))) {
      sessions.state.value = state
      for (kind in WidgetKind.entries) refresh(kind)
    }
    assertEquals(emptyList<String>(), server.asked)
    assertEquals(emptyMap<Int, StoredWidget>(), store.state.value)
  }

  @Test
  fun `what was on its way when the session ended is not shown`() {
    photos.library += photo(1)
    sessions.meanwhile = { sessions.state.value = SessionState.SignedOut }
    refresh()
    assertNull(shown)
    assertEquals(false, folder.exists())
  }

  @Test
  fun `another account's photo is not kept for this one, nor its choice used`() {
    photos.library += photo(1)
    photos.favorites += photo(2)
    set(PhotoChoice.Favorites)
    refresh()
    assertEquals(2, shownId())
    // Both accounts may see it.
    photos.library += photo(2)
    sessions.state.value = SessionState.Active(Session(ben, 2))
    server.error = AppError.Offline
    for (n in 1..2) failing[n] = ImageError.Unavailable(null)
    refresh()
    assertNull(shown)
    server.error = null
    failing.clear()
    refresh()
    assertEquals(1, shownId())
  }

  @Test
  fun `neither the token nor an address is in what a widget keeps`() {
    photos.library += photo(1)
    set(PhotoChoice.All, true)
    refresh()
    val document = File(folder, "widgets.json").readText()
    assertTrue(document, "http" !in document && "token" !in document.lowercase())
    assertEquals(setOf("widgets.json", shown!!.picture), folder.list()!!.toSet())
  }

  // Without the server

  @Test
  fun `without the server a photo whose picture is here is shown, and it is asked once`() {
    photos.library += List(9) { photo(it + 1) }
    for (n in 1..8) failing[n] = ImageError.Unavailable(null)
    server.error = AppError.Unreachable
    refresh()
    assertEquals(9, shownId())
    assertEquals(listOf("photo 1"), server.asked)
  }

  @Test
  fun `without any picture the one that is shown stays, while it is here`() {
    photos.library += listOf(photo(1), photo(2))
    refresh()
    val before = store[1]
    for (error in listOf(AppError.Offline, AppError.Unreachable, AppError.LocalNetworkNotAllowed, AppError.UnverifiedNetwork, AppError.Unauthorized)) {
      server.error = error
      for (n in 1..2) failing[n] = ImageError.Unavailable(null)
      refresh()
      assertEquals("$error", before, store[1])
    }
  }

  @Test
  fun `the first photo of all waits for the server`() {
    photos.library += photo(1)
    server.error = AppError.LocalNetworkNotAllowed
    failing[1] = ImageError.Unavailable(null)
    refresh()
    assertEquals(null to NoPhoto.Unreachable, shown to store[1].without)
    server.error = null
    failing.clear()
    refresh()
    assertEquals(1, shownId())
  }

  @Test
  fun `a failure of ours is in the log, and shows no photo that may not be`() {
    photos.library += photo(1)
    refresh()
    server.error = AppError.Bug(IllegalStateException("answer"))
    refresh()
    assertEquals(1, shownId())
    assertEquals(1, problems.size)
    beforePicture = { error("ours") }
    refresh()
    assertEquals(null to NoPhoto.Problem, shown to store[1].without)
    assertEquals(3, problems.size)
  }

  @Test
  fun `on a full phone the one that is shown stays`() {
    photos.library += listOf(photo(1), photo(2))
    refresh()
    val before = store[1]
    File(folder, "1-1.jpg.new/x").apply { parentFile!!.mkdirs() }.writeText("")
    refresh()
    assertEquals(before, store[1])
    assertEquals(1, problems.size)
  }

  // Memories

  private fun memories(vararg of: Pair<Int, List<Int>>) {
    server.memories = of.mapIndexed { i, (year, assets) -> DayMemory(id(90 + i), year, assets.map(::id)) }
  }

  @Test
  fun `a photo of a past year, with how long ago it was`() {
    photos.library += listOf(photo(1), photo(2))
    memories(2021 to listOf(2))
    refresh(WidgetKind.Memories)
    assertEquals(Triple(2, PhotoTitle.YearsAgo(5), id(90)), Triple(shownId(), shown!!.title, shown!!.memory))
    assertEquals("memories 2026-03-09", server.asked.first())
    memories(2026 to listOf(2))
    refresh(WidgetKind.Memories)
    assertNull("this year's is not ago", shown!!.title)
  }

  @Test
  fun `any memory is as likely, whichever has more photos, and any photo in it`() {
    photos.library += List(11) { photo(it + 1) }
    memories(2021 to (1..10).toList(), 2022 to listOf(11))
    val seen = List(300) { refresh(WidgetKind.Memories); shownId()!! }
    assertTrue("${seen.count { it == 11 }}", seen.count { it == 11 } in 110..190)
    assertEquals(11, seen.toSet().size)
  }

  @Test
  fun `a day without memories, or with none that is here, is any photo without a name`() {
    photos.library += photo(1)
    for (of in listOf(emptyList(), listOf(7, 8))) {
      memories(2021 to of)
      refresh(WidgetKind.Memories)
      assertEquals(Triple(1, null, null), Triple(shownId(), shown!!.title, shown!!.memory))
    }
  }

  @Test
  fun `a memory stays for its day without the server, and not beyond`() {
    photos.library += listOf(photo(1), photo(2))
    memories(2021 to listOf(2))
    refresh(WidgetKind.Memories)
    val before = store[1]
    server.error = AppError.Offline
    refresh(WidgetKind.Memories)
    assertEquals(before, store[1])
    today = today.plusDays(1)
    refresh(WidgetKind.Memories)
    assertEquals("a photo whose picture is here", null to null, shown!!.title to shown!!.memory)
    server.error = null
    memories(2021 to listOf(2))
    refresh(WidgetKind.Memories)
    today = today.plusDays(1)
    server.error = AppError.Offline
    for (n in 1..2) failing[n] = ImageError.Unavailable(null)
    refresh(WidgetKind.Memories)
    assertEquals("5 years ago is not so any more", null to NoPhoto.Unreachable, shown to store[1].without)
  }

  @Test
  fun `a memory of which nothing can be shown is followed by the next`() {
    photos.library += listOf(photo(1), photo(2), photo(3))
    memories(2021 to listOf(1), 2022 to listOf(2))
    server.refused += id(1)
    repeat(5) {
      refresh(WidgetKind.Memories)
      assertEquals(2 to PhotoTitle.YearsAgo(4), shownId() to shown!!.title)
    }
  }

  // Sizes

  @Test
  fun `after the widget was resized it is the same photo, as large as it is now`() {
    photos.library += List(20) { photo(it + 1) }
    memories(2021 to listOf(4))
    refresh(WidgetKind.Memories)
    val before = shown!!
    size = 300
    refresh(WidgetKind.Memories, again = true)
    assertEquals(before, shown!!.copy(picture = before.picture))
    val kept = BitmapFactory.decodeFile(store.picture(shown!!).path)
    assertEquals(300 to 300, kept.width to kept.height)
  }

  @Test
  fun `a resized widget keeps what it has without the server, and another photo when it may not be seen`() {
    photos.library += listOf(photo(1), photo(2))
    refresh()
    val before = store[1]
    failing[shownId()!!] = ImageError.Unavailable(null)
    refresh(again = true)
    assertEquals(before, store[1])
    failing.clear()
    server.refused += before.shown!!.asset
    refresh(again = true)
    assertEquals(3 - before.shown.asset.low.toInt(), shownId())
    photos.library.removeIf { it.ref.remote == shown!!.asset }
    server.refused.clear()
    refresh(again = true)
    assertEquals("and when it is gone", before.shown.asset, shown!!.asset)
  }

  @Test
  fun `one refresh of a widget at a time, and each widget for itself`() = blocking {
    photos.library += listOf(photo(1), photo(2))
    var running = 0
    var most = 0
    beforePicture = {
      most = maxOf(most, ++running)
      delay(20)
      running--
    }
    coroutineScope { List(4) { async { refresher.refresh(1, WidgetKind.Random, box()) } }.forEach { it.await() } }
    assertEquals(1, most)
    blocking { store.set(2, anna, WidgetSettings(PhotoChoice.Favorites)) }
    photos.favorites += photo(7)
    refresher.refresh(2, WidgetKind.Random, box())
    assertEquals(7, store[2].shown!!.asset.low.toInt())
    assertTrue(shownId() in 1..2)
  }
}
