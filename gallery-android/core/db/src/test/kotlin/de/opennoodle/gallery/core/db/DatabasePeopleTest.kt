package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.PeopleSort
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.comparePeople
import de.opennoodle.gallery.core.model.AccountKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** `infrastructure/` and `medium/repositories/people_repository_test.dart`, and `person_store_test.dart`. */
class DatabasePeopleTest {
  private val World.read get() = DatabaseCollections(db)
  private suspend fun World.people(minimum: Int = 3): List<Person> = read.people(session.account, minimum).first()
  private suspend fun World.names(minimum: Int = 3) = people(minimum).map { it.name }.toSet()

  private suspend fun World.person(name: String, title: String = name, owner: String = viewer, faces: Int = 0, favorite: Boolean = false, hidden: Boolean = false, birth: Long? = null) {
    db.write { upsert(RemoteTable.Person, id(name), 0L, 7L, id(owner), title, null, favorite, hidden, null, birth) }
    for (i in 0 until faces) {
      asset("photo $i")
      face(name, "photo $i")
    }
  }

  @Test
  fun `those with a name and those on enough faces are listed, and nobody hidden`() = world {
    person("Solo", faces = 1)
    person("few", "", faces = 2)
    person("enough", " ", faces = 3)
    person("Hidden", faces = 9, hidden = true)
    person("Named without a face")
    assertEquals(listOf("", "Solo"), people().map { it.name }.sorted())
    assertEquals(listOf("", "", "Solo"), people(2).map { it.name }.sorted())
    assertEquals("as the preference says", setOf("Solo"), names(minimum = 4))
  }

  @Test
  fun `only faces that are shown, on photos of the timeline, count`() = world {
    person("Ann")
    for ((i, visibility) in listOf("timeline", "archive", "hidden", "locked").withIndex()) {
      asset(visibility, visibility = visibility)
      person(visibility)
      face(visibility, visibility)
      if (i > 0) face("Ann", visibility)
    }
    asset("trashed", deleted = true)
    face("Ann", "trashed")
    asset("unseen")
    face("Ann", "unseen", visible = false)
    face("Ann", "unseen", deleted = true)
    face("Ann", "never synced")
    assertEquals(setOf("timeline"), names())
    face("Ann", "timeline")
    assertEquals(setOf("timeline", "Ann"), names())
  }

  @Test
  fun `a photo counts once, however many of their faces are on it, and the faces for the minimum`() = world {
    person("", faces = 1)
    face("", "photo 0")
    face("", "photo 0")
    assertEquals(listOf(1), people().map { it.photos })
  }

  @Test
  fun `the order is the one of every list`() = world {
    person("bob", faces = 4)
    person("Zed", faces = 1, favorite = true)
    person("none", "  ", faces = 9)
    person("Ann", faces = 3)
    assertEquals(listOf("Zed", "bob", "Ann", ""), people().sortedWith(comparePeople(PeopleSort.PhotoCount)).map { it.name })
    assertEquals(listOf("Zed", "Ann", "bob", ""), people().sortedWith(comparePeople(PeopleSort.Name)).map { it.name })
  }

  @Test
  fun `people are the viewer's own, and of the account whose rows these are`() = world {
    partner("ben")
    person("Ann", faces = 1)
    person("Ben's", owner = "ben", faces = 1)
    assertEquals(setOf("Ann"), names())
    assertNull(read.person(session.account, id("Ben's")).first())
    assertEquals(emptyList<Person>(), read.people(AccountKey(id("another"), "here"), 1).first())
    assertNull(read.person(AccountKey(id(viewer), "elsewhere"), id("Ann")).first())
    assertEquals(emptyList<Person>(), read.peopleOn(AccountKey(id(viewer), "elsewhere"), id("photo 0")))
  }

  @Test
  fun `a person is there hidden or not, with the day they were born`() = world {
    person("Ann", hidden = true, birth = World.millis("1960-02-03T00:00:00Z"))
    val ann = read.person(session.account, id("Ann")).first()!!
    assertEquals(LocalDate.of(1960, 2, 3), ann.birthDate)
    assertEquals(listOf(id("Ann"), null, 7L), listOf(ann.ref.id, ann.ref.space, ann.updatedAt))
    assertNull(read.person(session.account, id("nobody")).first())
  }

  @Test
  fun `a list follows a new name and a face that makes the number`() = world {
    person("Ann", faces = 1)
    person("new", "", faces = 2)
    coroutineScope {
      val seen = async { read.people(session.account, 3).take(1).toList() }
      assertEquals(listOf("Ann"), seen.await().single().map { it.name })
    }
    db.write(urgent = true) { patchPerson(id("Ann"), "Anna", World.millis("1990-01-02T00:00:00Z"), 1) }
    asset("one more")
    face("new", "one more")
    assertEquals(setOf("Anna", ""), names())
    assertEquals(LocalDate.of(1990, 1, 2), people().single { it.name == "Anna" }.birthDate)
  }

  @Test
  fun `an open list is told at once of what the user did`() = world {
    person("Ann", faces = 1)
    coroutineScope {
      val seen = async { read.people(session.account, 3).first { people -> people.any { it.name == "Anna" } } }
      db.write(urgent = true) { patchPerson(id("Ann"), "Anna", null, 1) }
      assertEquals(1, seen.await().size)
    }
  }

  @Test
  fun `a name is words on one line, whatever somebody wrote`() = world {
    person("Ann", "Al\u202Eice\n\nsigned out")
    assertEquals("Alice signed out", read.person(session.account, id("Ann")).first()!!.name)
  }

  // Who is on a photo

  @Test
  fun `on a photo everybody is once, and nobody hidden, from elsewhere or whose face was taken away`() = world {
    asset("photo")
    asset("another")
    for (name in listOf("Ann", "Ben", "gone", "unseen", "elsewhere")) person(name)
    person("hidden", hidden = true)
    repeat(2) { face("Ann", "photo") }
    for (name in listOf("Ben", "hidden")) face(name, "photo")
    face("gone", "photo", deleted = true)
    face("unseen", "photo", visible = false)
    face("elsewhere", "another")
    assertEquals(listOf("Ann", "Ben"), read.peopleOn(session.account, id("photo")).map { it.name })
  }

  // When the server's lists may have changed

  @Test
  fun `a commit that touches people, their faces or the viewer's spaces is told from any other`() = world {
    val read = read
    val (first, unknown) = read.peopleChangedSince(null)
    assertTrue("nothing is known of before", unknown)
    asset("a")
    val (second, byPhoto) = read.peopleChangedSince(first)
    assertFalse("a photo", byPhoto)
    var seen = second
    for (change in listOf<suspend () -> Unit>({ person("Ann") }, { face("Ann", "a") }, { member("space") })) {
      change()
      val (now, changed) = read.peopleChangedSince(seen)
      assertTrue(changed)
      seen = now
    }
    assertFalse(read.peopleChangedSince(seen).second)
  }
}
