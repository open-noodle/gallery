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
  private val library = FakeLibrary()
  private val mosaics = HashSet<WidgetSource>()
  private val persons = HashSet<WidgetSource>()
  private val birthdays = HashSet<WidgetSource>()
  private var cleanupPlaced = false
  private val writer by lazy {
    ShelfWriter(
      sessions, shelf, photos, server, { albums.toList() }, { "$it years ago" }, { today }, ::now, library = library, mosaics = { mosaics.toSet() }, people = { persons.toSet() },
      birthdays = { birthdays.toSet() }, cleanup = { cleanupPlaced },
    )
  }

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
    assertEquals(ShelfMemory(id(90), "5 years ago", 5, 2, "5 years ago"), memory.memory)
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

  // Batch 1: Spaces, people and the day's memories

  private val space = id(60)
  private val mia = id(70)
  private val tom = id(71)

  private fun spaceAndPeople() {
    library.spaces = listOf(ShelfSpace(space, "Climbing crew", "green", 3))
    library.people = listOf(ShelfPerson(mia, "Mia"), ShelfPerson(tom, "Tom", space, "Climbing crew"), ShelfPerson(id(72), " "))
  }

  @Test
  fun `Spaces and people are listed in sections of their own, and a placed one's photos written, as its page shows them`() {
    spaceAndPeople()
    photos.spaces[space] = listOf(photo(10, owner = ben), photo(11, visibility = AssetVisibility.Archive), photo(12, visibility = AssetVisibility.Hidden))
    photos.people[mia] = listOf(photo(13, owner = ben), photo(14, visibility = AssetVisibility.Archive))
    write(WidgetSource.Space(space), WidgetSource.Person(mia))
    assertEquals(
      listOf(
        ShelfCollection("album:${id(50)}", "Zürich", "album", "albums"),
        ShelfCollection("space:$space", "Climbing crew", "space", "spaces"),
        ShelfCollection("person:$mia", "Mia", "person", "people"),
        ShelfCollection("space-person:$space:$tom", "Tom", "person", "people"),
      ),
      written.collections,
    )
    assertEquals(ShelfFacts(name = "Climbing crew", color = "green", count = 3), written.facts["space:$space"])
    assertEquals("whoever added them, archived too", listOf(10, 11), ids(WidgetSource.Space(space)))
    assertEquals("as the People page: in the timeline, whoever's", listOf(13), ids(WidgetSource.Person(mia)))
    assertEquals("asset?id=${id(10)}&in=space:$space", written[WidgetSource.Space(space)]!!.photos.first().link)
  }

  @Test
  fun `the People list is asked for only while a widget shows a person, and the collections stay as they were without it`() {
    spaceAndPeople()
    write(WidgetSource.Person(mia))
    write()
    assertEquals(listOf("people"), library.asked)
    assertEquals(4, written.collections.size)
    library.people = null
    write(WidgetSource.Person(mia))
    assertEquals("without the server they stay", 4, written.collections.size)
  }

  @Test
  fun `a Space person's photos are the server's, asked for those placed, four a time, and without the server what was there stays`() {
    spaceAndPeople()
    photos.elsewhere += listOf(photo(20, owner = ben), photo(21, owner = ben), photo(22, owner = ben, visibility = AssetVisibility.Locked))
    library.spacePeople[space to tom] = listOf(id(20), id(21), id(22), id(23))
    val placed = WidgetSource.SpacePerson(space, tom)
    write(placed)
    assertEquals("those synced here that may be shown", listOf(20, 21), ids(placed)?.sorted())
    assertEquals(listOf("people", "space person ${tom.low}"), library.asked)
    library.spacePeople[space to tom] = null
    write(placed)
    assertEquals(listOf(20, 21), ids(placed)?.sorted())
    val others = (80..85).map { WidgetSource.SpacePerson(space, id(it)) }
    library.asked.clear()
    write(*others.toTypedArray())
    assertEquals(4, library.asked.count { it.startsWith("space person") })
    assertEquals("one never asked has nothing yet, and says so", ShelfSet(emptyList(), isIncomplete = true), written[others.last()])
  }

  @Test
  fun `a Space the viewer left goes at once, with its photos and its people`() {
    spaceAndPeople()
    photos.spaces[space] = listOf(photo(10))
    library.spacePeople[space to tom] = listOf(id(10))
    write(WidgetSource.Space(space), WidgetSource.SpacePerson(space, tom))
    assertEquals(listOf(10), ids(WidgetSource.SpacePerson(space, tom)))
    library.spaces = emptyList()
    write(WidgetSource.Space(space), WidgetSource.SpacePerson(space, tom))
    assertNull(ids(WidgetSource.Space(space)))
    assertNull(ids(WidgetSource.SpacePerson(space, tom)))
    assertEquals(listOf("album:${id(50)}", "person:$mia"), written.collections.map { it.identity })
    assertNull(written.facts["space:$space"])
  }

  @Test
  fun `where a photo was taken, and whose it is when it is not the viewer's`() {
    spaceAndPeople()
    photos.spaces[space] = listOf(photo(10, owner = ben), photo(11))
    library.facts[id(10)] = ShelfPhotoFacts("Dolomites", "Ben")
    library.facts[id(11)] = ShelfPhotoFacts(" ", "Anna")
    write(WidgetSource.Space(space))
    val (ben, own) = written[WidgetSource.Space(space)]!!.photos
    assertEquals(Triple("Dolomites", "Ben", "2020-01-10"), Triple(ben.place, ben.ownerName, ben.takenAt))
    assertEquals(null to null, own.place to own.ownerName)
  }

  @Test
  fun `today's memories are asked for at the first write of a day, and kept for the rest of it`() {
    photos.library += photo(1)
    server.memories = listOf(DayMemory(id(90), 2021, listOf(id(1))))
    repeat(3) { write(WidgetSource.Memories) }
    assertEquals(listOf("memories 2026-03-09"), server.asked)
    today = today.plusDays(1)
    repeat(2) { write(WidgetSource.Memories) }
    assertEquals("after midnight once", listOf("memories 2026-03-09", "memories 2026-03-10"), server.asked)
    assertEquals(ShelfMemory(id(90), "5 years ago", 5, 1, "5 years ago"), written[WidgetSource.Memories]!!.photos.single().memory)
  }

  @Test
  fun `every memory of the day keeps its first photo on the shelf, in the server's order`() {
    photos.library += (1..20).map { photo(it) }
    server.memories = listOf(DayMemory(id(90), 2021, (1..14).map(::id)), DayMemory(id(91), 2019, listOf(id(15), id(16))), DayMemory(id(92), 2018, listOf(id(17))))
    write(WidgetSource.Memories)
    val set = written[WidgetSource.Memories]!!.photos
    assertEquals(12, set.size)
    assertEquals(listOf(id(90), id(91), id(92)), set.mapNotNull { it.memory?.id }.distinct())
    assertEquals((1..10).toList() + listOf(15, 17), ids(WidgetSource.Memories))
  }

  // Batch 1: Space pulse

  @Test
  fun `a Space's pulse facts, what is new, who added it, its newest photos by date taken and its cover, as the Spaces list says`() {
    val who = ShelfContributor(ben.userId, "Ben", "red")
    library.spaces = listOf(
      ShelfSpace(
        space, "Climbing crew", "green", 30, newCount = 23, lastContributor = who, lastActivityAt = 1_799_000_000_000,
        recent = listOf(id(10), id(11), id(12), id(13), id(14), id(15)), cover = id(16),
      ),
      ShelfSpace(id(61), "Book club", "red", 612, newCount = 612, neverOpened = true),
    )
    photos.elsewhere += listOf(
      photo(10, owner = ben), photo(11, owner = ben), photo(12, visibility = AssetVisibility.Locked), photo(13, owner = ben, visibility = AssetVisibility.Archive),
      photo(14, owner = ben), photo(16, owner = ben),
    )
    write()
    val facts = written.facts.getValue("space:$space")
    assertEquals(listOf(23, 30), listOf(facts.newCount, facts.count))
    assertEquals(who, facts.lastContributor)
    assertEquals(1_799_000_000_000, facts.lastActivityAt)
    assertEquals("the newest four by date taken, as they may be shown, here", listOf(14, 13, 11, 10), facts.recent?.map { it.id.low.toInt() })
    assertEquals("asset?id=${id(14)}&in=space:$space", facts.recent?.first()?.link)
    assertEquals(id(16), facts.cover?.id)
    assertNull("a pulse has no set of its own", ids(WidgetSource.Space(space)))
    val never = written.facts.getValue("space:${id(61)}")
    assertEquals(true to 612, never.neverOpened to never.newCount)
    assertNull(never.recent)
  }

  @Test
  fun `a Space never opened is told by the Spaces list, everything new, and nobody who added it`() {
    assertEquals(true, ShelfSpace.neverOpened(newCount = 612, assetCount = 612, contributor = null))
    assertEquals(false, ShelfSpace.neverOpened(newCount = 23, assetCount = 612, contributor = null))
    assertEquals("all new since the viewer looked, by somebody", false, ShelfSpace.neverOpened(newCount = 612, assetCount = 612, contributor = ben.userId))
    assertEquals("nothing in it", false, ShelfSpace.neverOpened(newCount = 0, assetCount = 0, contributor = null))
    assertNull("an older server says nothing", ShelfSpace.neverOpened(newCount = null, assetCount = 612, contributor = null))
  }

  // Batch 2: mosaic

  @Test
  fun `an album a mosaic is set to gets its name, count and nine newest photos by upload, as it may show them, and no other album any facts`() {
    mosaics += WidgetSource.Album(id(50))
    library.albumCounts[id(50)] = 214
    photos.albums[id(50)] = (1..12).map { photo(it, uploadedAt = 1_000L * it) } +
      listOf(photo(20, uploadedAt = 99_000, visibility = AssetVisibility.Locked), photo(21, uploadedAt = 98_000, kind = de.opennoodle.gallery.core.api.AssetKind.Video))
    photos.albums[id(51)] = listOf(photo(30))
    albums += id(51) to "Bern"
    write()
    val facts = written.facts.getValue("album:${id(50)}")
    assertEquals("Zürich" to 214, facts.name to facts.count)
    assertEquals("newest added first, the locked one and the video left out", (12 downTo 4).toList(), facts.newest?.map { it.id.low.toInt() })
    assertEquals("asset?id=${id(12)}&in=album:${id(50)}", facts.newest?.first()?.link)
    assertNull("no mosaic is set to it", written.facts["album:${id(51)}"])
    assertNull("a mosaic's photos are facts, not a set", ids(WidgetSource.Album(id(50))))
  }

  @Test
  fun `a Space a mosaic is set to gets its newest photos beside its pulse facts, and leaving it takes them away`() {
    mosaics += WidgetSource.Space(space)
    library.spaces = listOf(ShelfSpace(space, "Climbing crew", "green", 30, recent = listOf(id(10))))
    photos.elsewhere += photo(10, owner = ben)
    photos.spaces[space] = listOf(photo(10, owner = ben, uploadedAt = 1), photo(11, owner = ben, uploadedAt = 2, visibility = AssetVisibility.Archive))
    write()
    val facts = written.facts.getValue("space:$space")
    assertEquals(listOf(11, 10), facts.newest?.map { it.id.low.toInt() })
    assertEquals(listOf(10), facts.recent?.map { it.id.low.toInt() })
    assertEquals("Climbing crew" to 30, facts.name to facts.count)
    library.spaces = emptyList()
    write()
    assertNull("left: nothing of it stays", written.facts["space:$space"])
  }

  @Test
  fun `whoever writes, a placed mosaic keeps its photos, a frame's own write does not take them away`() {
    mosaics += WidgetSource.Album(id(50))
    photos.albums[id(50)] = listOf(photo(1, uploadedAt = 5))
    val prepared = blocking { writer.prepare(Session(anna, 1), setOf(WidgetSource.Favorites)) }
    assertEquals(listOf(id(1)), prepared.facts.getValue("album:${id(50)}").newest?.map { it.id })
    mosaics.clear()
    assertNull("once no mosaic is set to it", blocking { writer.prepare(Session(anna, 1), emptySet()) }.facts["album:${id(50)}"])
  }

  @Test
  fun `an empty album a mosaic is set to says so, its newest are written, none`() {
    mosaics += WidgetSource.Album(id(50))
    write()
    assertEquals(emptyList<ShelfPhoto>(), written.facts.getValue("album:${id(50)}").newest)
  }

  // Batch 2: person

  private val day = 24 * 60 * 60 * 1000L

  @Test
  fun `a person a widget is set to gets their name, count, birthday and face, their newest photos by date taken and how many came this week, as the People page shows them`() {
    persons += WidgetSource.Person(mia)
    library.spaces = emptyList()
    library.people = listOf(ShelfPerson(mia, "Mia", birthDate = LocalDate.of(2022, 3, 14), photos = 342, updatedAt = 77), ShelfPerson(tom, "Tom"))
    photos.people[mia] = listOf(
      photo(1, uploadedAt = now() - 30 * day), photo(2, uploadedAt = now() - 6 * day, owner = ben), photo(3, uploadedAt = now() - 1 * day),
      photo(4, uploadedAt = now() - 8 * day), photo(5, uploadedAt = now(), visibility = AssetVisibility.Archive),
      photo(6, uploadedAt = now() - 2 * day, visibility = AssetVisibility.Locked),
    )
    photos.people[tom] = listOf(photo(9, uploadedAt = now()))
    write()
    assertEquals(listOf("people"), library.asked)
    val facts = written.facts.getValue("person:$mia")
    assertEquals(Triple("Mia", 342, "2022-03-14"), Triple(facts.name, facts.count, facts.birthDate))
    assertEquals("in the timeline, whoever's, uploaded in the last 7 days", 2, facts.addedThisWeek)
    assertEquals("newest taken first, archived and locked left out", listOf(4, 3, 2, 1), facts.recent?.map { it.id.low.toInt() })
    assertEquals("asset?id=${id(4)}&in=person:$mia", facts.recent?.first()?.link)
    assertEquals(ShelfWriter.faceOf(mia, 77), facts.face)
    assertEquals(77L, faceVersion(facts.face!!))
    assertNull("no widget is set to Tom", written.facts["person:$tom"])
    assertNull("a person's photos are facts, not a set", ids(WidgetSource.Person(mia)))
  }

  @Test
  fun `a Space person's facts take the server's photo list, asked once a write even with a frame of them too, and leaving the Space takes them away`() {
    spaceAndPeople()
    library.people = listOf(ShelfPerson(tom, "Tom", space, "Climbing crew", LocalDate.of(2019, 12, 1), 12))
    val placed = WidgetSource.SpacePerson(space, tom)
    persons += placed
    photos.elsewhere += listOf(photo(20, owner = ben, uploadedAt = now() - 2 * day), photo(21, owner = ben, uploadedAt = now() - 9 * day), photo(22, owner = ben, visibility = AssetVisibility.Locked))
    library.spacePeople[space to tom] = listOf(id(20), id(21), id(22), id(23))
    write(placed)
    assertEquals(listOf("people", "space person ${tom.low}"), library.asked)
    val facts = written.facts.getValue("space-person:$space:$tom")
    assertEquals(Triple("Tom", 12, "2019-12-01"), Triple(facts.name, facts.count, facts.birthDate))
    assertEquals(1, facts.addedThisWeek)
    assertEquals(listOf(21, 20), facts.recent?.map { it.id.low.toInt() })
    assertEquals(ShelfWriter.faceOf(tom, null), facts.face)
    library.spacePeople[space to tom] = null
    write()
    assertEquals("without the server the photos stay", listOf(21, 20), written.facts.getValue("space-person:$space:$tom").recent?.map { it.id.low.toInt() })
    library.spaces = emptyList()
    write()
    assertNull("left: nothing of them stays", written.facts["space-person:$space:$tom"])
  }

  @Test
  fun `a person hidden since has no facts, and without the People list what was known stays`() {
    persons += WidgetSource.Person(mia)
    library.people = listOf(ShelfPerson(mia, "Mia", birthDate = LocalDate.of(2022, 3, 14), photos = 3))
    photos.people[mia] = listOf(photo(1, uploadedAt = now()))
    write()
    library.people = null
    write()
    assertEquals("Mia" to "2022-03-14", written.facts.getValue("person:$mia").let { it.name to it.birthDate })
    library.people = emptyList()
    write()
    assertNull(written.facts["person:$mia"])
  }

  // Batch 2: birthdays

  private val everyone = WidgetSource.Birthdays(null)

  @Test
  fun `a Birthdays widget for everyone gets the People list's birthdays, the next first, favourites and pets marked, faces named, nameless and dateless left out`() {
    library.spaces = listOf(ShelfSpace(space, "Climbing crew"))
    library.people = listOf(
      ShelfPerson(mia, "Mia", birthDate = LocalDate.of(2022, 3, 9), updatedAt = 5, isFavorite = true),
      ShelfPerson(tom, "Tom", space, "Climbing crew", LocalDate.of(1990, 3, 8)),
      ShelfPerson(id(72), "Rex", birthDate = LocalDate.of(2019, 3, 12), isPet = true),
      ShelfPerson(id(73), "Ana"),
      ShelfPerson(id(74), " ", birthDate = LocalDate.of(2000, 3, 10)),
    )
    write()
    assertNull("no Birthdays widget, no list and no People list asked for", written.birthdays[BirthdaysPlanner.EVERYONE])
    assertEquals(emptyList<String>(), library.asked)
    birthdays += WidgetSource.Birthdays(WidgetSource.Birthdays.Whose.Favorites)
    write()
    assertEquals(listOf("people"), library.asked)
    assertEquals(
      listOf(
        ShelfBirthday("person:$mia", "Mia", "2022-03-09", ShelfWriter.faceOf(mia, 5), isFavorite = true),
        ShelfBirthday("person:${id(72)}", "Rex", "2019-03-12", ShelfWriter.faceOf(id(72), null), isPet = true),
        ShelfBirthday("space-person:$space:$tom", "Tom", "1990-03-08", ShelfWriter.faceOf(tom, null), "Climbing crew"),
      ),
      written.birthdays[BirthdaysPlanner.EVERYONE],
    )
    assertEquals("one list for everyone's and the favorites'", setOf(BirthdaysPlanner.EVERYONE), written.birthdays.keys)
  }

  @Test
  fun `without the People list the list stays, a Space left takes its people from it, and a list holds the next hundred at most`() {
    birthdays += everyone
    library.spaces = listOf(ShelfSpace(space, "Climbing crew"))
    library.people = listOf(ShelfPerson(mia, "Mia", birthDate = LocalDate.of(2022, 3, 9)), ShelfPerson(tom, "Tom", space, "Climbing crew", LocalDate.of(1990, 3, 8)))
    write()
    library.people = null
    write()
    assertEquals(listOf("person:$mia", "space-person:$space:$tom"), written.birthdays.getValue(BirthdaysPlanner.EVERYONE).map { it.identity })
    library.spaces = emptyList()
    write()
    assertEquals(listOf("person:$mia"), written.birthdays.getValue(BirthdaysPlanner.EVERYONE).map { it.identity })
    library.people = (1..150).map { ShelfPerson(id(1000 + it), "P$it", birthDate = today.minusYears(30).plusDays(it.toLong())) }
    write()
    val list = written.birthdays.getValue(BirthdaysPlanner.EVERYONE)
    assertEquals(ShelfWriter.BIRTHDAYS, list.size)
    assertEquals("the next first", "P1" to "P${ShelfWriter.BIRTHDAYS}", list.first().name to list.last().name)
  }

  @Test
  fun `a Space's Birthdays widget gets that Space's own people, asked of the server for four Spaces a write, and none once the viewer left`() {
    val spaces = (0..4).map { id(60 + it) }
    library.spaces = spaces.map { ShelfSpace(it, "Space ${it.low}") }
    spaces.forEach { s -> library.ofSpaces[s] = listOf(ShelfPerson(tom, "Tom", birthDate = LocalDate.of(1990, 3, 10))) }
    birthdays += spaces.map { WidgetSource.Birthdays(WidgetSource.Birthdays.Whose.Space(it)) }
    write()
    assertEquals("no People list for a Space's alone; four Spaces asked", 4, library.asked.count { it.startsWith("space people") })
    assertEquals(listOf("space people 60", "space people 61", "space people 62", "space people 63"), library.asked)
    val family = "birthdays:space:$space"
    assertEquals(listOf(ShelfBirthday("space-person:$space:$tom", "Tom", "1990-03-10", ShelfWriter.faceOf(tom, null), "Space 60")), written.birthdays[family])
    assertEquals(4, written.birthdays.size)
    library.ofSpaces[space] = null
    write()
    assertEquals("without the server it stays", "Tom", written.birthdays[family]?.single()?.name)
    library.spaces = library.spaces!!.drop(1)
    write()
    assertNull("left: nothing of it stays", written.birthdays[family])
  }
  private fun cleanupOf(vararg queues: ShelfCleanupQueue) = ShelfCleanup(now(), queues.sumOf { it.bytes }, queues.toList())

  @Test
  fun `no Cleanup widget placed, its figures are never asked for and none are written, whoever writes`() {
    library.cleanup = cleanupOf(ShelfCleanupQueue("blurry", 3, 5))
    blocking { writer.write(emptySet(), cleanup = true) }
    write()
    assertEquals(emptyList<String>(), library.asked.filter { it == "cleanup" })
    assertNull(written.cleanup)
  }

  @Test
  fun `a placed Cleanup widget's figures are fetched by the background run alone, kept by other writes, and kept when the server does not answer`() {
    cleanupPlaced = true
    photos.library += listOf(photo(70), photo(71))
    val fetched = cleanupOf(
      ShelfCleanupQueue("space_hogs", 6, 600, picture = ShelfWriter.fileOf(id(70)), photo = id(70)),
      ShelfCleanupQueue("screenshots", 52, 80, picture = ShelfWriter.fileOf(id(71)), photo = id(71)),
    )
    library.cleanup = fetched
    blocking { writer.write(emptySet(), cleanup = true) }
    assertEquals(fetched, written.cleanup)
    assertEquals(listOf("cleanup"), library.asked.filter { it == "cleanup" })
    library.cleanup = cleanupOf(ShelfCleanupQueue("blurry", 1, 1))
    write(WidgetSource.All)
    assertEquals("a write at a sync asks nothing", fetched, written.cleanup)
    library.cleanup = null
    blocking { writer.write(emptySet(), cleanup = true) }
    assertEquals("offline, the figures stay, with when they were fetched", fetched, written.cleanup)
    assertEquals(2, library.asked.count { it == "cleanup" })
    blocking { writer.writeBackup(ShelfBackup(1, 1, 0, "idle")) }
    assertEquals(fetched, written.cleanup)
    cleanupPlaced = false
    write()
    assertNull("the widget taken away, its figures go", written.cleanup)
  }

  @Test
  fun `a queue's picture is written for the three it shows alone, and only where its photo may be one of all photos`() {
    cleanupPlaced = true
    photos.library += listOf(
      photo(70), photo(71, visibility = AssetVisibility.Archive), photo(72, visibility = AssetVisibility.Locked),
      photo(73, deletedAt = 5), photo(74, owner = ben), photo(75), photo(77, kind = de.opennoodle.gallery.core.api.AssetKind.Video),
    )
    fun queue(id: String, bytes: Long, photo: Int?) = ShelfCleanupQueue(id, 1, bytes, picture = photo?.let { ShelfWriter.fileOf(id(it)) }, photo = photo?.let(::id))
    fun pictures() = written.cleanup!!.queues.map { it.picture }
    library.cleanup = cleanupOf(queue("space_hogs", 600, 70), queue("bursts", 500, 71), queue("screenshots", 400, 72), queue("duplicates", 300, 75), queue("blurry", 200, 75))
    blocking { writer.write(emptySet(), cleanup = true) }
    assertEquals("archived, locked: not; beyond the three shown: not", listOf(ShelfWriter.fileOf(id(70)), null, null, null, null), pictures())
    assertEquals(listOf(id(70), null, null, null, null), written.cleanup!!.queues.map { it.photo })
    library.cleanup = cleanupOf(queue("space_hogs", 600, 73), queue("bursts", 500, 74), queue("screenshots", 400, 76), queue("blurry", 300, 77))
    blocking { writer.write(emptySet(), cleanup = true) }
    assertEquals("in the trash, someone else's, not here, a video", listOf(null, null, null, null), pictures())
    // Kept figures are checked again at every write, as every shelf photo is: a cover locked since leaves the widget.
    library.cleanup = cleanupOf(queue("space_hogs", 600, 70), queue("bursts", 500, 75))
    blocking { writer.write(emptySet(), cleanup = true) }
    assertEquals(listOf(ShelfWriter.fileOf(id(70)), ShelfWriter.fileOf(id(75))), pictures())
    photos.library.replaceAll { if (it.ref.remote == id(70)) photo(70, visibility = AssetVisibility.Locked) else it }
    write(WidgetSource.All)
    assertEquals(listOf(null, ShelfWriter.fileOf(id(75))), pictures())
  }
}
