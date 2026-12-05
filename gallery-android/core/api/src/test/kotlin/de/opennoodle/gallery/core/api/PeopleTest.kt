package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.api.Given.everything
import de.opennoodle.gallery.core.api.Given.id
import de.opennoodle.gallery.core.api.Given.space
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** `people_sort_test.dart`, `people_service_test.dart`, `people_provider_stream_test.dart`, and what `people.utils.dart` has no test of. */
class PeopleTest {
  private fun person(name: String, title: String = name, photos: Int? = null, favorite: Boolean = false, space: RemoteId? = null, pet: Boolean = false) =
    Person(PersonRef(id(name), space), title, photos = photos, isFavorite = favorite, isPet = pet)

  private fun said(name: String, title: String = name, photos: Int? = null, favorite: Boolean = false, space: RemoteId? = null, pet: Boolean = false) =
    ServerPerson(id(name), space, title, photos, isFavorite = favorite, isPet = pet)

  private fun sorted(sort: PeopleSort, vararg people: Person) = people.toList().shuffled().sortedWith(comparePeople(sort)).map { it.name }

  // The order

  @Test
  fun `by photos favorites are first, then those with a name, then whoever is on most`() {
    val people = arrayOf(
      person("Zoe", photos = 5), person("1", "", 9), person("Mara", photos = 7), person("2", "", 3, favorite = true), person("Ada", photos = 3, favorite = true),
    )
    assertEquals(listOf("Ada", "", "Mara", "Zoe", ""), sorted(PeopleSort.PhotoCount, *people))
  }

  @Test
  fun `by name favorites are first, then the names whatever their case, then those without by their photos`() {
    val people = arrayOf(person("bob", photos = 9), person("Alice", photos = 3), person("low", "", 4), person("high", " ", 6), person("Zed", favorite = true))
    assertEquals(listOf("Zed", "Alice", "bob", " ", ""), sorted(PeopleSort.Name, *people))
  }

  @Test
  fun `equal names are ordered by photos, equal photos by name, and then by the id as it is written`() {
    assertEquals(listOf(9, 2), listOf(person("a", "Bo", 2), person("b", "bo", 9)).sortedWith(comparePeople(PeopleSort.Name)).map { it.photos })
    assertEquals(listOf("Ann", "Bob"), sorted(PeopleSort.PhotoCount, person("Bob", photos = 4), person("Ann", photos = 4)))
    val ids = listOf("7fffffff-0000-4000-8000-000000000001", "80000000-0000-4000-8000-000000000001", "80000000-0000-4000-8000-000000000002").map { RemoteId.parse(it)!! }
    for (sort in PeopleSort.entries) assertEquals(ids, ids.reversed().map { Person(PersonRef(it), "Same") }.sortedWith(comparePeople(sort)).map { it.ref.id })
  }

  @Test
  fun `one that nobody has counted is on none`() {
    assertEquals(listOf("Counted", "Not"), sorted(PeopleSort.PhotoCount, person("Not"), person("Counted", photos = 1)))
  }

  @Test
  fun `a name is found whatever its accents and case, and an empty search is none`() {
    val people = listOf(person("José Müller"), person("Łukasz"), person("Søren"), person("Ana"), person("1", ""))
    fun found(query: String) = namedLike(people, query).map { it.name }
    assertEquals(listOf("José Müller"), found("jose MULL"))
    assertEquals(listOf("José Müller"), found("josé"))
    assertEquals(listOf("Łukasz"), found("luk"))
    assertEquals(listOf("Søren"), found("soren"))
    assertEquals(people.map { it.name }, found("  "))
    assertEquals(emptyList<String>(), found("nobody"))
  }

  // Filters (`filter_person_model_test.dart`, `person_thumbnail_url_test.dart`)

  @Test
  fun `a filter names the profile, and one profile is one filter wherever it was chosen`() {
    val ann = id("Ann")
    assertEquals("person:$ann", PersonRef(ann).filterId)
    assertEquals("space-person:$ann", PersonRef(ann, id("space")).filterId)
    assertEquals(1, setOf(PersonRef(ann, id("space")), PersonRef(ann, id("space"))).size)
    assertEquals(2, setOf(PersonRef(ann), PersonRef(ann, id("space"))).size)
  }

  @Test
  fun `a suggestion is of its profile, or of the viewer's own person its id names`() {
    val ann = id("Ann")
    val profile = PersonRef(id("in space"), id("space"))
    assertEquals(profile, suggestedPerson("space-person:$ann", profile))
    assertEquals(PersonRef(id("own")), suggestedPerson("person:$ann", PersonRef(id("own"))))
    for (text in listOf("person:$ann", "$ann")) assertEquals(PersonRef(ann), suggestedPerson(text, null))
    for (text in listOf("space-person:$ann", "somebody", "")) assertNull("of which space is not said", suggestedPerson(text, null))
  }

  // The age

  @Test
  fun `an age is in months, then a year and months, then years`() {
    val born = LocalDate.of(2020, 3, 15)
    fun at(year: Int, month: Int, day: Int) = ageAt(born, LocalDate.of(year, month, day))
    assertEquals(Age.Months(0), at(2020, 3, 15))
    assertEquals(Age.Months(0), at(2020, 4, 14))
    assertEquals(Age.Months(1), at(2020, 4, 15))
    assertEquals(Age.Months(11), at(2021, 3, 14))
    assertEquals(Age.Years(1), at(2021, 3, 15))
    assertEquals(Age.YearAndMonths(1), at(2021, 4, 15))
    assertEquals(Age.YearAndMonths(11), at(2022, 3, 14))
    assertEquals(Age.Years(2), at(2022, 3, 15))
    assertEquals(Age.Years(35), at(2056, 3, 14))
    assertNull("Flutter says (null) here", at(2020, 3, 14))
  }

  // Which list is shown

  private val offline = AppError.Unreachable
  private val query = PeopleQuery()

  private fun list(
    value: List<ServerPerson>? = null, error: AppError? = null, own: List<Person>? = null, filter: PeopleFilter = PeopleFilter.All,
    everybody: List<ServerPerson>? = null, space: RemoteId? = null, refreshing: Boolean = false, edits: Map<PersonRef, PersonEdit> = emptyMap(), readAt: Long = 100,
  ) = peopleList(
    space, query.copy(filter = filter), ServerListState(value, value?.let { readAt }, refreshing, error),
    ServerListState(everybody, everybody?.let { 50 }), own, edits,
  )

  private fun PeopleList.names() = people.map { it.name }

  @Test
  fun `what the server said counts, however old, whether or not it can be asked`() {
    for (error in listOf(null, offline)) for (filter in PeopleFilter.entries) for (space in listOf(null, id("space"))) {
      val shown = list(listOf(said("Ben", photos = 1), said("Ann", photos = 2)), error, listOf(person("Own")), filter, space = space)
      assertEquals(listOf("Ann", "Ben"), shown.names())
      assertEquals(listOf(PeopleOrigin.Server, 100L, error), listOf(shown.origin, shown.readAt, shown.error))
      assertFalse(shown.isMissing)
    }
    assertEquals("also that there is nobody", PeopleOrigin.Server, list(emptyList(), offline, listOf(person("Own"))).origin)
  }

  @Test
  fun `before it ever answered the viewer's own are shown, at once and when it cannot`() {
    for (error in listOf(null, offline)) {
      val shown = list(error = error, own = listOf(person("B", photos = 1), person("A", photos = 3)))
      assertEquals(listOf("A", "B"), shown.names())
      assertEquals(PeopleOrigin.Device to null, shown.origin to shown.readAt)
    }
    assertEquals("an empty page is not shown before it answers", PeopleOrigin.Nowhere, list(own = emptyList(), refreshing = true).origin)
    assertEquals("and is the truth when it does not", PeopleOrigin.Device, list(own = emptyList(), error = offline).origin)
  }

  @Test
  fun `under a filter the viewer's own are shown only when the server cannot be asked, for pets cannot be told apart here`() {
    for (filter in listOf(PeopleFilter.People, PeopleFilter.Pets)) {
      val own = listOf(person("Own"))
      assertEquals(PeopleOrigin.Nowhere, list(own = own, filter = filter, refreshing = true).origin)
      assertEquals(listOf("Own"), list(own = own, filter = filter, error = offline).names())
      val known = listOf(said("Rex", pet = true), said("Ann"))
      val shown = list(own = own, filter = filter, error = offline, everybody = known)
      assertEquals(if (filter == PeopleFilter.Pets) listOf("Rex") else listOf("Ann"), shown.names())
      assertEquals("as old as that list", PeopleOrigin.Server to 50L, shown.origin to shown.readAt)
      assertEquals("no pets known is not nobody", listOf("Own"), list(own = own, filter = filter, error = offline, everybody = known.filter { it.isPet != (filter == PeopleFilter.Pets) }).names())
    }
  }

  @Test
  fun `a space whose people are not synced here has no list but the server's, and is missing without it`() {
    for (filter in PeopleFilter.entries) {
      val shown = list(own = null, error = offline, space = id("space"), filter = filter)
      assertEquals(PeopleOrigin.Nowhere, shown.origin)
      assertTrue(shown.isMissing)
      assertFalse("not while it is asked", list(space = id("space"), refreshing = true, error = offline).isMissing)
      assertFalse(list(space = id("space")).isMissing)
    }
  }

  @Test
  fun `a space's people synced here show before the server answers, as the viewer's own do`() {
    val space = id("space")
    val synced = listOf(person("B", photos = 1, space = space), person("A", photos = 3, space = space))
    for (error in listOf(null, offline)) {
      val shown = list(error = error, own = synced, space = space)
      assertEquals(listOf("A", "B"), shown.names())
      assertEquals(PeopleOrigin.Device to null, shown.origin to shown.readAt)
    }
    assertEquals("an empty page is not shown before it answers", PeopleOrigin.Nowhere, list(own = emptyList(), refreshing = true, space = space).origin)
    assertEquals("and is the truth when it does not", PeopleOrigin.Device, list(own = emptyList(), error = offline, space = space).origin)
    assertEquals("what the server said still counts", listOf("Ann"), list(listOf(said("Ann", space = space)), own = synced, space = space).names())
  }

  @Test
  fun `under a filter a space's synced people are shown only when the server cannot be asked, and are told apart by kind`() {
    val space = id("space")
    val synced = listOf(person("Ann", space = space), person("Rex", space = space, pet = true))
    for (filter in listOf(PeopleFilter.People, PeopleFilter.Pets)) {
      assertEquals(PeopleOrigin.Nowhere, list(own = synced, filter = filter, refreshing = true, space = space).origin)
      val shown = list(own = synced, filter = filter, error = offline, space = space)
      assertEquals(if (filter == PeopleFilter.Pets) listOf("Rex") else listOf("Ann"), shown.names())
      assertEquals(PeopleOrigin.Device, shown.origin)
    }
  }

  @Test
  fun `what the server confirmed shows until a list is read after it`() {
    val ref = PersonRef(id("Ann"), id("space"))
    val people = listOf(said("Ann", space = id("space")), said("Ann", "Ann of mine"))
    val edit = mapOf(ref to PersonEdit(120, "Anna").then(PersonEdit(130, birthDate = LocalDate.of(1990, 1, 2))))
    val before = list(people, edits = edit, readAt = 100)
    assertEquals(setOf("Anna", "Ann of mine"), before.names().toSet())
    assertEquals(LocalDate.of(1990, 1, 2), before.people.single { it.name == "Anna" }.birthDate)
    assertEquals("the other profile has the same id and is another", null, before.people.single { it.name == "Ann of mine" }.birthDate)
    assertEquals(setOf("Ann", "Ann of mine"), list(people, edits = edit, readAt = 131).names().toSet())
  }

  @Test
  fun `a day is the server's, whatever the phone's zone`() {
    fun day(at: Long) = said("Ann").copy(birthDate = at).toPerson().birthDate
    assertEquals(LocalDate.of(1990, 1, 2), day(631238400000))
    assertEquals(LocalDate.of(1960, 1, 2), day(Given.at("1960-01-02")))
    assertEquals("a server that is not in UTC", LocalDate.of(1990, 1, 2), day(631238400000 + 3_600_000))
  }

  // Who may do what

  private class Case(val person: PersonRef, val space: Space?)

  private val shared = id("space")
  private val roles = listOf(SpaceRole.Owner, SpaceRole.Editor, SpaceRole.Viewer, null)

  /**
   * By hand: a letter for the viewer's own person, for one of a space as its owner, editor, viewer, with a role nobody knows, and of
   * a space that is not known. From `people_collection.page.dart`, `person.page.dart`, `people.provider.dart` and the server's
   * `updateSpacePerson`.
   */
  private val table = mapOf(
    //                             own, owner, editor, viewer, none, unknown
    PersonOperation.View to "aaaaaa l",
    PersonOperation.EditName to "aaa--a s",
    PersonOperation.EditBirthday to "aaa--a s",
  )

  private val cases = listOf(Case(PersonRef(id("Ann")), null)) + roles.map { Case(PersonRef(id("Ann"), shared), space("space", it)) } + Case(PersonRef(id("Ann"), shared), null)

  @Test
  fun `every operation on every profile in every role, online or not, to look or to do`() {
    assertEquals(PersonOperation.entries.toSet(), table.keys)
    assertEquals(SpaceRole.entries.toSet(), roles.filterNotNull().toSet())
    for ((operation, row) in table) for ((i, case) in cases.withIndex()) for (online in listOf(true, false)) for (readOnly in listOf(true, false)) {
      for (capabilities in listOf(everything, Capabilities(everything(Capability.SharedSpaces), true), Capabilities.Unknown)) {
        val hasSpaces = Capability.SharedSpaces in capabilities
        val want = when {
          readOnly || row[i] == '-' -> CollectionAccess.Hidden
          row[7] == 'l' -> CollectionAccess.Allowed
          i > 0 && !hasSpaces -> CollectionAccess.Hidden
          online -> CollectionAccess.Allowed
          else -> CollectionAccess.Disabled(DisabledReason.Offline)
        }
        val context = CollectionContext(id("me"), capabilities, Policy(readOnly = readOnly), online)
        assertEquals("$operation $i online=$online readOnly=$readOnly spaces=$hasSpaces", want, personAccess(operation, case.person, case.space, context))
      }
    }
  }

  private fun everything(missing: Capability) = Capability.entries.toSet() - missing

  @Test
  fun `the role is of the person's own space`() {
    val other = space("another", SpaceRole.Viewer)
    assertEquals(
      "another space says nothing", CollectionAccess.Allowed,
      personAccess(PersonOperation.EditName, PersonRef(id("Ann"), shared), other, Given.context),
    )
  }

  // What is read again

  @Test
  fun `a change of a person reads every list of people again, and what moves photos or spaces the lists they are in`() {
    val space = id("space")
    assertEquals(setOf(CollectionTopics.PEOPLE), CollectionTopics.of(CollectionChange.EditPerson(PersonRef(id("Ann")), "Anna")))
    assertEquals(setOf(CollectionTopics.PEOPLE, CollectionTopics.activity(space)), CollectionTopics.of(CollectionChange.EditPerson(PersonRef(id("Ann"), space), "Anna")))
    val everybody = listOf(
      CollectionChange.ShowSpaceInTimeline(space, false), CollectionChange.LeaveSpace(space), CollectionChange.DeleteSpace(space),
      CollectionChange.LinkAlbums(space, listOf(id("album"))), CollectionChange.UnlinkAlbum(space, id("album")),
    )
    for (change in everybody) assertTrue("$change", CollectionTopics.EVERYBODY in CollectionTopics.of(change))
    assertTrue(CollectionTopics.photosOf(space).containsAll(setOf(CollectionTopics.EVERYBODY, CollectionTopics.people(space))))
    assertTrue(CollectionTopics.people(space) in CollectionTopics.of(CollectionChange.LinkAlbums(space, emptyList())))
  }
}
