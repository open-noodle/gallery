package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.model.AccountKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * A space's people built here from what was synced, with the rules of `getPersonsBySpaceId` and `getSpacePeople`
 * (specs/2026-12-04-space-people-sync-design.md, "What the app does").
 */
class DatabaseSpacePeopleTest {
  private val World.read get() = DatabaseCollections(db)
  private suspend fun World.people(space: String = "Family", minimum: Int = 3, account: AccountKey = session.account): List<Person> =
    read.spacePeople(account, id(space), minimum).first()!!
  private suspend fun World.names(space: String = "Family", minimum: Int = 3) = people(space, minimum).map { it.name }.toSet()

  private suspend fun World.space(name: String = "Family", pets: Boolean = true) = db.write {
    execute("UPDATE sync_state SET space_people = 1")
    upsert(RemoteTable.SharedSpace, id(name), name, null, null, id("owner"), null, null, true, pets, null, 0L, 0L)
  }

  /** Somebody of [space], on [photos] of its photos, which are put into it straight. */
  private suspend fun World.someone(
    name: String, title: String = name, space: String = "Family", photos: Int = 0, count: Int = photos, hidden: Boolean = false,
    type: String = "person", identity: String? = null, birth: Long? = null,
  ) {
    db.write {
      upsert(
        RemoteTable.SharedSpacePerson, id(name), id(space), title, birth, hidden, type, identity?.let(::id), null, count, count, 0L, 9L,
      )
    }
    for (i in 0 until photos) {
      asset("$name $i", owner = "owner")
      inSpace(space, "$name $i")
      on(name, "$name $i", space)
    }
  }

  private var faces = 0

  /** A face of [person] on [asset], linked in [space]. */
  private suspend fun World.on(person: String, asset: String, space: String = "Family", visible: Boolean = true, deleted: Boolean = false) {
    val face = id("space face ${faces++}")
    db.write {
      upsert(RemoteTable.AssetFace, face, id(asset), null, 100, 100, 1, 1, 2, 2, "machine-learning", visible, if (deleted) 1L else null)
      upsert(RemoteTable.SharedSpacePersonFace, id(person), face, id(space))
    }
  }

  @Test
  fun `somebody of the space on one of its photos is listed as the server lists them, and nobody of another space`() = world {
    space()
    space("Work")
    someone("Ann", photos = 1, count = 7, birth = 86_400_000L * 365)
    someone("Bob", space = "Work", photos = 1)
    val ann = people().single()
    assertEquals(PersonRef(id("Ann"), id("Family")), ann.ref)
    assertEquals("the server's stored count, not one made here", 7, ann.photos)
    assertEquals(LocalDate.of(1971, 1, 1), ann.birthDate)
    assertEquals(9L, ann.updatedAt)
    assertEquals(setOf("Bob"), names("Work"))
  }

  @Test
  fun `only a face that is shown, on a photo of the timeline or the archive that is not in the trash, counts`() = world {
    space()
    someone("Ann")
    for (visibility in listOf("timeline", "archive", "hidden", "locked")) {
      asset(visibility, owner = "owner", visibility = visibility)
      inSpace("Family", visibility)
      someone(visibility)
      on(visibility, visibility)
    }
    asset("trashed", owner = "owner", deleted = true)
    inSpace("Family", "trashed")
    on("Ann", "trashed")
    asset("unseen", owner = "owner")
    inSpace("Family", "unseen")
    on("Ann", "unseen", visible = false)
    on("Ann", "unseen", deleted = true)
    assertEquals(setOf("timeline", "archive"), names())
    on("Ann", "timeline")
    assertEquals(setOf("timeline", "archive", "Ann"), names())
  }

  @Test
  fun `a photo is in the space by any of its three ways, as its timeline has them, and by no other`() = world {
    space()
    member("Family")
    for (way in listOf("straight", "library", "album", "album not shown", "elsewhere")) someone(way)
    asset("straight", owner = "owner")
    inSpace("Family", "straight")
    asset("library", owner = "owner", library = "books")
    linkLibrary("Family", "books")
    asset("album", owner = "owner")
    linkAlbum("Family", "trip")
    inAlbum("trip", "album")
    asset("album not shown", owner = "owner")
    linkAlbum("Family", "hidden trip", shown = false)
    inAlbum("hidden trip", "album not shown")
    asset("elsewhere", owner = "owner")
    for (way in listOf("straight", "library", "album", "album not shown", "elsewhere")) on(way, way)
    assertEquals(setOf("straight", "library", "album"), names())
  }

  @Test
  fun `those with a shared name, and those on enough photos, are listed, nobody hidden, and a nickname is no name`() = world {
    space()
    someone("Named", photos = 1)
    someone("few", "", photos = 1, count = 2)
    someone("enough", "", photos = 1, count = 3)
    someone("Hidden", photos = 1, hidden = true)
    someone("nicknamed", "", photos = 1, count = 1)
    db.write { upsert(RemoteTable.SharedSpacePersonAlias, id("nicknamed"), id(viewer), "Nick") }
    assertEquals(listOf("", "Named"), people().map { it.name }.sorted())
    assertEquals("as the preference says", listOf("", "", "Named"), people(minimum = 2).map { it.name }.sorted())
  }

  @Test
  fun `the viewer's nickname is the name they see`() = world {
    space()
    someone("Ann", photos = 1)
    db.write { upsert(RemoteTable.SharedSpacePersonAlias, id("Ann"), id(viewer), "Mum") }
    assertEquals(setOf("Mum"), names())
  }

  @Test
  fun `pets only where the space has them`() = world {
    space(pets = false)
    someone("Ann", photos = 1)
    someone("Rex", photos = 1, type = "pet")
    assertEquals(setOf("Ann"), names())
    space(pets = true)
    assertEquals(setOf("Ann", "Rex"), names())
    assertTrue(people().single { it.name == "Rex" }.isPet)
    assertFalse(people().single { it.name == "Ann" }.isPet)
  }

  @Test
  fun `a favorite is the viewer's own person's, linked to the same identity, or else their favorite of the identity`() = world {
    space()
    someone("by own person", photos = 1, identity = "one")
    someone("own person not a favorite", photos = 1, identity = "two")
    someone("by identity", photos = 1, identity = "three")
    someone("nobody's", photos = 1, identity = "four")
    someone("no identity", photos = 1)
    db.write {
      upsert(RemoteTable.Person, id("mine"), 0L, 0L, id(viewer), "Mine", null, true, false, null, null)
      upsert(RemoteTable.Person, id("mine too"), 0L, 0L, id(viewer), "Mine too", null, false, false, null, null)
      upsert(RemoteTable.PersonIdentity, id("mine"), id("one"))
      upsert(RemoteTable.PersonIdentity, id("mine too"), id("two"))
      // The own person wins: the two never both say something about one identity, but if they did.
      upsert(RemoteTable.FaceIdentityFavorite, id("two"))
      upsert(RemoteTable.FaceIdentityFavorite, id("three"))
    }
    assertEquals(setOf("by own person", "by identity"), people().filter { it.isFavorite }.map { it.name }.toSet())
  }

  @Test
  fun `nothing for an account the database does not hold`() = world {
    space()
    someone("Ann", photos = 1)
    assertEquals(null, read.spacePeople(AccountKey(id("somebody else"), "here"), id("Family"), 3).first())
  }

  @Test
  fun `nothing is built here until a stream brought the people of spaces in full, and not after one that did not`() = world {
    space()
    someone("Ann", photos = 1)
    suspend fun listed() = read.spacePeople(session.account, id("Family"), 3).first()?.map { it.name }
    db.write { execute("UPDATE sync_state SET space_people = 0") }
    assertEquals("an older server, or none synced yet", null, listed())
    db.write { completeSync(session, 1, spacePeople = true) }
    assertEquals(listOf("Ann"), listed())
    db.write { completeSync(session, 2) }
    assertEquals("a server that stopped declaring them", null, listed())
    db.write { completeSync(session, 3, spacePeople = true) }
    db.write { wipeRemote() }
    assertEquals(null, listed())
  }

  @Test
  fun `the list follows what is synced`() = world {
    space()
    someone("Ann", photos = 1)
    val read = read
    val lists = kotlinx.coroutines.channels.Channel<List<Person>?>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    kotlinx.coroutines.coroutineScope {
      val watching = launch { read.spacePeople(session.account, id("Family"), 3).collect { lists.send(it) } }
      assertEquals(listOf("Ann"), lists.receive()!!.map { it.name })
      db.write { upsert(RemoteTable.SharedSpacePersonAlias, id("Ann"), id(viewer), "Mum") }
      assertEquals(listOf("Mum"), lists.receive()!!.map { it.name })
      db.write { deleteSpacePerson(id("Ann")) }
      assertEquals(emptyList<String>(), lists.receive()!!.map { it.name })
      db.write { execute("UPDATE sync_state SET space_people = 0") }
      assertEquals(null, lists.receive())
      watching.cancel()
    }
  }

  @Test
  fun `a person that goes takes their links and the viewer's nickname with them, and a space that goes takes its people`() = world {
    space()
    someone("Ann", photos = 1)
    someone("Bob", photos = 1)
    db.write { upsert(RemoteTable.SharedSpacePersonAlias, id("Ann"), id(viewer), "Mum") }
    db.write { deleteSpacePerson(id("Ann")) }
    db.read {
      assertEquals(0L, long("SELECT count(*) FROM shared_space_person_face WHERE person_id = ?1", id("Ann")))
      assertEquals(0L, long("SELECT count(*) FROM shared_space_person_alias"))
    }
    db.write { upsert(RemoteTable.SharedSpacePersonAlias, id("Bob"), id(viewer), "B") }
    db.write { deleteSpace(id("Family")) }
    db.read {
      for (table in listOf("shared_space_person", "shared_space_person_face", "shared_space_person_alias")) assertEquals(table, 0L, long("SELECT count(*) FROM $table"))
      assertEquals("the faces stay, as AssetFacesV3 may hold them too", 2L, long("SELECT count(*) FROM asset_face"))
    }
  }

  // On a photo of the viewer's own (#1444)

  /** The viewer's own person of [identity], on their photo "mine". */
  private suspend fun World.own(name: String, title: String = "", identity: String? = name, birth: Long? = null) {
    asset("mine")
    db.write {
      upsert(RemoteTable.Person, id("own $name"), 0L, 7L, id(viewer), title, null, false, false, null, birth)
      if (identity != null) upsert(RemoteTable.PersonIdentity, id("own $name"), id(identity))
    }
    face("own $name", "mine")
  }

  private suspend fun World.onMine() = read.peopleOn(session.account, id("mine"))

  @Test
  fun `on the viewer's own photo a person without a name is named as in a space, and stays the viewer's own`() = world {
    space()
    member("Family")
    someone("Ann", photos = 1, identity = "Ann", birth = 86_400_000L * 365)
    own("Ann")
    val ann = onMine().single()
    assertEquals("Ann", ann.name)
    assertEquals(LocalDate.of(1971, 1, 1), ann.birthDate)
    assertEquals("a tap and an edit are of the viewer's own", PersonRef(id("own Ann")), ann.ref)
    assertEquals("the face is asked for by the time of the viewer's own", 7L, ann.updatedAt)
  }

  @Test
  fun `the viewer's own name and birthday come first, each for itself, then their alias, then the space's name`() = world {
    space()
    space("Work")
    member("Family")
    member("Work")
    someone("Ann", photos = 1, identity = "Ann", birth = 86_400_000L * 365)
    own("Ann", title = "Anna")
    assertEquals(listOf("Anna" to LocalDate.of(1971, 1, 1)), onMine().map { it.name to it.birthDate })
    own("Ann", birth = 0L)
    assertEquals(listOf("Ann" to LocalDate.of(1970, 1, 1)), onMine().map { it.name to it.birthDate })
    someone("Ann at work", title = "Aaron", space = "Work", photos = 1, identity = "Ann")
    assertEquals("of two spaces the first by name", listOf("Aaron"), onMine().map { it.name })
    db.write { upsert(RemoteTable.SharedSpacePersonAlias, id("Ann"), id(viewer), "Mum") }
    assertEquals(listOf("Mum"), onMine().map { it.name })
  }

  @Test
  fun `nobody is named by a space that is not on the timeline or not the viewer's, by a hidden person, or by one without a face`() = world {
    space()
    space("Off")
    space("Theirs")
    member("Family")
    member("Off", shown = false)
    member("Theirs", user = "owner")
    someone("off", space = "Off", photos = 1, identity = "off")
    someone("theirs", space = "Theirs", photos = 1, identity = "theirs")
    someone("hidden", photos = 1, hidden = true, identity = "hidden")
    someone("faceless", identity = "faceless")
    someone("another", photos = 1, identity = "another")
    someone("no identity", photos = 1)
    for (name in listOf("off", "theirs", "hidden", "faceless")) own(name)
    own("no identity", identity = null)
    assertEquals(List(5) { "" }, onMine().map { it.name })
  }

  @Test
  fun `people on a photo are in the order of the names they show`() = world {
    space()
    member("Family")
    someone("Ben", photos = 1, identity = "Ben")
    own("nobody", identity = null)
    own("Ben")
    own("Cleo", title = "Cleo")
    own("Ann", title = "Ann")
    assertEquals(listOf("Ann", "Ben", "Cleo", ""), onMine().map { it.name })
  }
}
