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
import java.time.ZoneId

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

  /** Whether this phone has synced: an album that is not here is gone, not on its way. */
  private var synced = true

  private val shelf by lazy { WidgetShelf(File(temporary.root, "shelf")) }
  private var minutes = 0L
  private fun now() = today.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() + minutes * 60_000
  private val library = FakeLibrary()
  private val writer by lazy { ShelfWriter(sessions, shelf, photos, server, { albums.toList() }, { "$it years ago" }, { today }, ::now, library = library) }

  private val refresher by lazy {
    WidgetRefresher(sessions, store, photos, server, shelf, writer, { synced }, ::picture, { today }, ::now) { problems += it }
  }

  /** What a sync that completes does: the shelf is written again. */
  private fun write(vararg wanted: WidgetSource) = blocking { writer.write(wanted.toSet()) }

  private fun box() = WidgetBox(listOf(PixelSize(size, size)), Long.MAX_VALUE)
  private fun refresh(kind: WidgetKind = WidgetKind.Random, again: Boolean = false, widget: Int = 1, family: String = WidgetRefresher.SMALL) =
    blocking { refresher.refresh(widget, kind, box(), again, family) }
  private fun set(choice: PhotoChoice, showName: Boolean = false, caption: Caption? = null) = blocking { store.set(1, anna, WidgetSettings(choice, showName, caption)) }
  private val shown get() = store[1].shown
  private fun shownId() = shown?.asset?.low?.toInt()

  // Random

  @Test
  fun `all photos, favorites or one album, with its name where it is wanted`() {
    photos.library += photo(1)
    photos.favorites += photo(2, favorite = true)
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
    assertEquals("as it is called now", PhotoTitle.Album("Zug"), run { albums[id(50)] = "Zug"; write(WidgetSource.Album(id(50))); refresh(); shown!!.title })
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
  fun `an album without photos says so, never shows another photo, and neither does one that is gone or not here yet`() {
    photos.library += photo(1)
    photos.favorites += photo(2, favorite = true)
    albums[id(51)] = "Empty"
    fun says(choice: PhotoChoice): Pair<ShownPhoto?, NoPhoto> {
      blocking { store.show(1, ShownPhoto(anna.local, id(2), 1), byteArrayOf(1)) }
      set(choice, showName = true)
      refresh()
      return shown to store[1].without
    }
    assertEquals(null to NoPhoto.AlbumEmpty, says(PhotoChoice.Album(id(51))))
    assertEquals(null to NoPhoto.Missing, says(PhotoChoice.Album(id(52))))
    synced = false
    assertEquals(null to NoPhoto.Waiting, says(PhotoChoice.Album(id(52))))
    photos.favorites.clear()
    assertEquals("favorites are no album", null to NoPhoto.Empty, says(PhotoChoice.Favorites))
    assertEquals("nothing is asked of the server for it", emptyList<String>(), server.asked)
  }

  @Test
  fun `a choice of a later version is not found, and is no other photo`() {
    photos.library += photo(1)
    set(PhotoChoice.Unknown(kotlinx.serialization.json.Json.parseToJsonElement("""{"type":"space","id":"x"}""")))
    refresh()
    assertEquals(null to NoPhoto.Missing, shown to store[1].without)
  }

  @Test
  fun `an album whose photos may none be seen is empty, and one whose pictures are not here waits for the server`() {
    photos.albums[id(50)] = listOf(photo(3))
    set(PhotoChoice.Album(id(50)))
    server.refused += id(3)
    refresh()
    assertEquals(null to NoPhoto.AlbumEmpty, shown to store[1].without)
    server.refused.clear()
    server.error = AppError.Offline
    failing[3] = ImageError.Unavailable(null)
    refresh()
    assertEquals(null to NoPhoto.Unreachable, shown to store[1].without)
  }

  @Test
  fun `every 20 minutes the next photo of the widget's own order, which it keeps`() {
    photos.library += List(5) { photo(it + 1) }
    val seen = List(5) { step ->
      minutes = step * 20L + 3
      refresh()
      shownId()!!
    }
    val state = store.widgetState(WidgetStateKey("random", "all", "systemSmall"))!!
    assertEquals(now() - 4 * 20 * 60_000, state.start)
    assertEquals(WidgetPlanner.order(List(5) { it + 1 }, state.seed), seen)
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
    photos.library += photo(1, owner = ben)
    photos.favorites += photo(2, favorite = true)
    set(PhotoChoice.Favorites)
    refresh()
    assertEquals(2, shownId())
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
    assertEquals("one, whichever the order has first", 1, server.asked.size)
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
    // The one that is shown is not drawn again, unless the widget changed its size.
    refresh(again = true)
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
    // Asked for again after midnight.
    today = LocalDate.of(2026, 3, 10)
    refresh(WidgetKind.Memories)
    assertNull("this year's is not ago", shown!!.title)
  }

  @Test
  fun `memories in the server's order, and in each its photos in turn`() {
    photos.library += List(4) { photo(it + 1) }
    memories(2021 to listOf(1, 2), 2022 to listOf(9, 3), 2020 to listOf(4))
    val seen = List(9) { refresh(WidgetKind.Memories); shownId()!! to shown!!.title }
    val years = mapOf(1 to 5, 2 to 5, 3 to 4, 4 to 6)
    assertEquals(listOf(1, 2, 3, 4, 1, 2, 3, 4, 1).map { it to PhotoTitle.YearsAgo(years.getValue(it)) }, seen)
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
    assertEquals(before.withoutPictures(), shown!!.withoutPictures())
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
    photos.favorites += photo(7, favorite = true)
    refresher.refresh(2, WidgetKind.Random, box())
    assertEquals(7, store[2].shown!!.asset.low.toInt())
    assertTrue(shownId() in 1..2)
  }

  // Photo frame (Batch 1)

  private val space = id(60)

  private fun climbing() {
    library.spaces = listOf(ShelfSpace(space, "Climbing crew", "green"))
    photos.spaces[space] = listOf(photo(10, owner = ben))
    library.facts[id(10)] = ShelfPhotoFacts("Dolomites", "Ben")
  }

  @Test
  fun `a Space's photo keeps all its large size shows, the place and month, whose it is, and the badge with the Space's colour`() {
    climbing()
    set(PhotoChoice.Space(space), caption = Caption.Place)
    refresh()
    val photo = shown!!
    assertEquals(10, shownId())
    assertEquals(PhotoTitle.Place("Dolomites", LocalDate.of(2020, 1, 10).toEpochDay()), photo.title)
    assertEquals("Ben" to ShownSource("space", "Climbing crew", "green"), photo.ownerName to photo.source)
    assertEquals("opens within the Space", space to null, photo.space to photo.album)
  }

  @Test
  fun `the caption is none, the name, or the place and month, and an older widget's name stays`() {
    climbing()
    set(PhotoChoice.Space(space), caption = Caption.Off)
    refresh()
    assertEquals(Triple(null, null, ShownSource("space", "Climbing crew", "green")), Triple(shown!!.title, shown!!.ownerName, shown!!.source))
    set(PhotoChoice.Space(space), caption = Caption.Name)
    refresh()
    assertEquals(Triple(PhotoTitle.Album("Climbing crew"), "Ben", null), Triple(shown!!.title, shown!!.ownerName, shown!!.source))
    set(PhotoChoice.Space(space), showName = true)
    refresh()
    assertEquals(PhotoTitle.Album("Climbing crew"), shown!!.title)
    photos.favorites += photo(3, favorite = true)
    set(PhotoChoice.Favorites, caption = Caption.Place)
    refresh()
    assertEquals(PhotoTitle.Place(null, LocalDate.of(2020, 1, 3).toEpochDay()) to ShownSource("favorites"), shown!!.title to shown!!.source)
  }

  @Test
  fun `a person's photos, and a Space person's from the server, each with their name`() {
    library.spaces = listOf(ShelfSpace(space, "Climbing crew"))
    library.people = listOf(ShelfPerson(id(70), "Mia"), ShelfPerson(id(71), "Tom", space, "Climbing crew"))
    photos.people[id(70)] = listOf(photo(13, owner = ben))
    photos.elsewhere += photo(20, owner = ben)
    library.spacePeople[space to id(71)] = listOf(id(20))
    library.facts[id(20)] = ShelfPhotoFacts(null, "Ben")
    set(PhotoChoice.Person(id(70)), caption = Caption.Place)
    refresh()
    assertEquals(13 to ShownSource("person", "Mia"), shownId() to shown!!.source)
    set(PhotoChoice.SpacePerson(space, id(71)), caption = Caption.Place)
    refresh()
    assertEquals(20 to ShownSource("person", "Tom"), shownId() to shown!!.source)
    assertEquals("a Space person's photos are not from anyone", null, shown!!.ownerName)
    assertEquals(space, shown!!.space)
  }

  @Test
  fun `a Space the viewer is not in is not found, and one empty says so`() {
    library.spaces = listOf(ShelfSpace(space, "Climbing crew"))
    set(PhotoChoice.Space(space))
    refresh()
    assertEquals(NoPhoto.AlbumEmpty, store[1].without)
    library.spaces = emptyList()
    write(WidgetSource.Space(space))
    refresh()
    assertEquals(null to NoPhoto.Missing, shown to store[1].without)
    assertEquals(WidgetView.Without(NoPhoto.Missing, "space"), widgetView(sessions.state.value, store[1]))
  }

  @Test
  fun `next, previous and shuffle move the state, and the photo shown is the one it has then`() {
    photos.library += List(5) { photo(it + 1) }
    refresh(family = WidgetRefresher.LARGE)
    val key = WidgetStateKey("random", "all", WidgetRefresher.LARGE)
    val state = store.widgetState(key)!!
    val order = WidgetPlanner.order(List(5) { it + 1 }, state.seed)
    assertEquals(order[0], shownId())
    for ((step, place) in listOf(WidgetStep.Next to 1, WidgetStep.Next to 2, WidgetStep.Previous to 1)) {
      blocking { store.moveState(key, store.widgetState(key)!!.stepped(step, 0)) }
      refresh(family = WidgetRefresher.LARGE)
      assertEquals("$step", order[place], shownId())
    }
    blocking { store.moveState(key, store.widgetState(key)!!.stepped(WidgetStep.Shuffle, 99)) }
    refresh(family = WidgetRefresher.LARGE)
    assertEquals(WidgetState(99, state.start, 1), store.widgetState(key))
    val shuffled = WidgetPlanner.order(List(5) { it + 1 }, 99)
    assertEquals(shuffled[1].takeIf { it != order[1] } ?: shuffled[2], shownId())
  }

  @Test
  fun `a memory's photo lists the day's memories in their order, each with a picture of its own`() {
    photos.library += List(8) { photo(it + 1) }
    memories(2021 to listOf(1, 2), 2019 to listOf(3), 2016 to listOf(9, 4), 2015 to listOf(5), 2014 to listOf(6))
    refresh(WidgetKind.Memories)
    val photo = shown!!
    assertEquals(Triple(1, id(90), 2), Triple(shownId(), photo.memory, photo.count))
    assertEquals(
      "four at most, by their first photo here",
      listOf(Triple(id(90), 1, 5), Triple(id(91), 3, 7), Triple(id(92), 4, 10), Triple(id(93), 5, 11)),
      photo.memories.map { Triple(it.memory, it.asset.low.toInt(), it.yearsAgo) },
    )
    assertEquals(LocalDate.of(2020, 1, 3).toEpochDay(), photo.memories[1].takenOn)
    for (memory in photo.memories) assertTrue(store.picture(memory)!!.exists())
    val files = folder.list()!!.filter { it.endsWith(".jpg") }
    assertEquals(5, files.size)
    refresh(WidgetKind.Memories)
    assertEquals("those of the photo before go", 5, folder.list()!!.count { it.endsWith(".jpg") })
  }
}
