package de.opennoodle.gallery.feature.people

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.DisabledReason
import de.opennoodle.gallery.core.api.NamesakeScope
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.PeopleSort
import de.opennoodle.gallery.core.api.PersonDetails
import de.opennoodle.gallery.core.api.PersonOperation
import de.opennoodle.gallery.core.api.PersonPhotos
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.SpaceRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import de.opennoodle.gallery.core.model.collections.CardDensity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** `people_provider_stream_test.dart`, `people_filter_button_test.dart`, `people_sort_button_test.dart`, and what the pages decide. */
@OptIn(ExperimentalCoroutinesApi::class)
class PeopleModelTest {
  private val collections = FakeCollections()
  private val settings = FakeSettings()
  private val contexts = MutableStateFlow(context())

  private fun test(block: suspend TestScope.(CoroutineScope) -> Unit) = runTest(UnconfinedTestDispatcher()) { block(backgroundScope) }

  private fun TestScope.model(space: String? = null) = PeopleModel(backgroundScope, collections, settings, contexts, space?.let(::id)).also { model ->
    backgroundScope.launch { model.state.collect { } }
  }

  @Test
  fun `the list is the one that was chosen, and follows a new choice, which is kept`() = test {
    val list = people(person("Ann"))
    collections.people.lists.value = mapOf(PeopleQuery() to list, PeopleQuery(PeopleSort.Name) to people(person("Zoe")))
    val model = model()
    assertEquals(listOf("Ann"), model.state.value.list.people.map { it.name })
    model.sort(PeopleSort.Name)
    assertEquals(listOf("Zoe"), model.state.value.list.people.map { it.name })
    model.filter(PeopleFilter.Pets)
    assertEquals(PeopleSort.Name to PeopleFilter.Pets, settings.state.value.run { peopleSort to peopleFilter })
    assertEquals(PeopleQuery(PeopleSort.Name, PeopleFilter.Pets), model.state.value.query)
  }

  @Test
  fun `a choice of pets reaches no server without them, and is back with one that has them`() = test {
    settings.state.value = AppSettings(peopleFilter = PeopleFilter.Pets)
    contexts.value = context(capabilities = Capabilities(emptySet(), loaded = true))
    val model = model()
    assertEquals(PeopleFilter.All, model.state.value.query.filter)
    assertFalse(model.state.value.canFilter)
    contexts.value = context()
    assertEquals(PeopleFilter.Pets, model.state.value.query.filter)
    assertTrue(model.state.value.canFilter)
  }

  private val all = PeopleQuery()
  private val pets = PeopleQuery(filter = PeopleFilter.Pets)

  @Test
  fun `people and pets are told apart while there is a pet or a choice to undo`() = test {
    collections.people.lists.value = mapOf(all to people(person("Ann")), pets to people())
    val model = model()
    assertFalse("no pet", model.state.value.canFilter)
    collections.people.lists.value = mapOf(all to people(person("Ann"), person("Rex", pet = true)))
    assertTrue("a pet", model.state.value.canFilter)
    collections.people.lists.value = mapOf(all to people(person("Ann")), pets to people())
    assertFalse("the pet is gone", model.state.value.canFilter)
    for (chosen in listOf(PeopleFilter.Pets, PeopleFilter.People)) {
      model.filter(chosen)
      assertTrue("$chosen can be left again", model.state.value.canFilter)
      model.filter(PeopleFilter.All)
      assertFalse(model.state.value.canFilter)
    }
  }

  @Test
  fun `a pet that only the pets' list has is found, on everybody's page and a space's`() = test {
    collections.people.lists.value = mapOf(all to people(person("Ann")), pets to people(person("one photo", "", pet = true)))
    assertTrue(model().state.value.canFilter)
    assertTrue(model("space").state.value.canFilter)
    assertEquals(listOf(all to null, pets to null, all to id("space"), pets to id("space")), collections.people.asked)
  }

  @Test
  fun `the pets' list is asked for only once everybody's shows none`() = test {
    model()
    assertEquals("not read yet", listOf<Any>(all to null), collections.people.asked)
    collections.people.lists.value = mapOf(all to people(person("Ann"), origin = PeopleOrigin.Device))
    assertEquals("the device does not know pets", listOf<Any>(all to null), collections.people.asked)
    collections.people.lists.value = mapOf(all to people(person("Rex", pet = true)))
    assertEquals("there is one", listOf<Any>(all to null), collections.people.asked)
  }

  @Test
  fun `an older server that lists everybody as pets has none`() = test {
    collections.people.lists.value = mapOf(all to people(person("Ann")), pets to people(person("Ann")))
    assertFalse(model().state.value.canFilter)
  }

  @Test
  fun `a server without pets is not asked for them`() = test {
    contexts.value = context(capabilities = Capabilities(emptySet(), loaded = true))
    collections.people.lists.value = mapOf(all to people(person("Ann")))
    assertFalse(model().state.value.canFilter)
    assertEquals(listOf<Any>(all to null), collections.people.asked)
  }

  @Test
  fun `faces are of the middle size until pinched or chosen, and stay as they were left`() = test {
    val model = model()
    assertEquals(CardDensity.Medium, model.state.value.density)
    model.density(CardDensity.Small)
    assertEquals(CardDensity.Small, settings.state.value.cards.people)
    assertEquals(CardDensity.Small, model.state.value.density)
  }

  @Test
  fun `a page of a space asks for that space's people`() = test {
    model("space")
    assertEquals(listOf(PeopleQuery() to id("space")), collections.people.asked)
  }

  @Test
  fun `a shelf is not changed by what is chosen on the page`() = test {
    settings.state.value = AppSettings(peopleSort = PeopleSort.Name, peopleFilter = PeopleFilter.Pets)
    collections.people.lists.value = mapOf(all to people(person("Ann")))
    val shelf = PeopleModel(backgroundScope, collections, settings, contexts, fixed = PeopleQuery())
    backgroundScope.launch { shelf.state.collect { } }
    assertEquals(listOf(PeopleQuery() to null), collections.people.asked)
  }

  @Test
  fun `who it is and their spaces are asked for once`() = test {
    collections.people.details.value = PersonDetails(person("Ben", space = "space"))
    person()
    assertEquals(1, collections.people.personAsked)
  }

  @Test
  fun `spaces are read only where somebody is of one, and their roles decide`() = test {
    collections.people.lists.value = mapOf(PeopleQuery() to people(person("Ann")))
    val model = model()
    assertEquals(0, collections.spaces.subscriptionCount.value)
    collections.people.lists.value = mapOf(PeopleQuery() to people(person("Ann"), person("Ben", space = "space")))
    assertEquals(1, collections.spaces.subscriptionCount.value)
    fun access(name: String) = model.state.value.run { rules.access(PersonOperation.EditName, list.people.single { it.name == name }.ref) }
    assertEquals("until it is known the server decides", CollectionAccess.Allowed, access("Ben"))
    collections.spaces.value = listOf(space("space", SpaceRole.Viewer))
    assertEquals(CollectionAccess.Hidden, access("Ben"))
    assertEquals(CollectionAccess.Allowed, access("Ann"))
    collections.spaces.value = listOf(space("space", SpaceRole.Editor))
    assertEquals(CollectionAccess.Allowed, access("Ben"))
    contexts.value = context(online = false)
    for (name in listOf("Ann", "Ben")) assertEquals(CollectionAccess.Disabled(DisabledReason.Offline), access(name))
    contexts.value = context(readOnly = true)
    for (name in listOf("Ann", "Ben")) assertEquals(CollectionAccess.Hidden, access(name))
  }

  @Test
  fun `on the page of a space its role decides, and nobody edits before it is known`() = test {
    collections.people.lists.value = mapOf(PeopleQuery() to people(person("Ben", space = "space")))
    val model = model("space")
    fun access() = model.state.value.rules.access(PersonOperation.EditName, PersonRef(id("Ben"), id("space")))
    assertEquals(CollectionAccess.Hidden, access())
    for ((role, want) in listOf(
      SpaceRole.Owner to CollectionAccess.Allowed, SpaceRole.Editor to CollectionAccess.Allowed, SpaceRole.Viewer to CollectionAccess.Hidden, null to CollectionAccess.Hidden,
    )) {
      collections.spaces.value = listOf(space("space", role))
      assertEquals("$role", want, access())
    }
  }

  @Test
  fun `a change is of the profile that is shown`() = test {
    val edits = model().edits
    val ben = PersonRef(id("Ben"), id("space"))
    edits.name(ben, "Benjamin")
    edits.birthday(PersonRef(id("Ann")), LocalDate.of(1990, 1, 2))
    assertEquals(listOf(CollectionChange.EditPerson(ben, "Benjamin"), CollectionChange.EditPerson(PersonRef(id("Ann")), birthDate = LocalDate.of(1990, 1, 2))), collections.changes)
    collections.answer = AppError.Forbidden
    assertEquals(AppError.Forbidden, edits.name(ben, "x"))
  }

  // Somebody's page

  private val timelines = FakeTimelines()

  private fun TestScope.person(ref: PersonRef = PersonRef(id("Ann"))) = PersonModel(backgroundScope, collections, timelines, contexts, ref).also { model ->
    backgroundScope.launch { model.state.collect { } }
  }

  @Test
  fun `the photos are those of the right profile, which a link does not say`() = test {
    val model = person(PersonRef(id("Ben")))
    assertTrue(model.state.value.details.isLoading)
    assertEquals(null, collections.people.photosOf)
    collections.people.details.value = PersonDetails(person("Ben", space = "space"))
    assertEquals(PersonRef(id("Ben"), id("space")), collections.people.photosOf)
  }

  @Test
  fun `the timeline is opened once, follows its photos, and is closed`() = test {
    collections.people.details.value = PersonDetails(person("Ann"))
    val scope = TimelineScope.Person(id("Ann"))
    collections.people.shown.value = PersonPhotos(scope)
    val model = person()
    val source = timelines.opened.single()
    assertEquals(scope, source.scope)
    assertEquals(PhotosState.Loading, model.state.value.photos)
    source.state.value = TimelineState.Ready(snapshot(0))
    assertEquals(PhotosState.Empty, model.state.value.photos)
    source.state.value = TimelineState.Ready(snapshot(3))
    assertEquals(3, (model.state.value.photos as PhotosState.Photos).snapshot.size)
    source.state.value = TimelineState.Failed(IllegalStateException())
    assertEquals(null, (model.state.value.photos as PhotosState.Missing).error)

    collections.people.details.value = PersonDetails(person("Ann", "Anna"))
    collections.people.shown.value = PersonPhotos(scope, AppError.Unreachable)
    assertEquals("a new name and a failed reading are no other photos", 1, timelines.opened.size)
    collections.people.shown.value = PersonPhotos(TimelineScope.RemoteAssets(listOf(id("a"))))
    assertEquals(2, timelines.opened.size)
    assertTrue(source.isClosed)
  }

  @Test
  fun `the same page goes on when more photos are named, so that it keeps its place`() = test {
    collections.people.details.value = PersonDetails(person("Ben", space = "space"))
    val model = person()
    val lists = listOf(listOf("a"), listOf("a", "b")).map { names ->
      collections.people.shown.value = PersonPhotos(TimelineScope.RemoteAssets(names.map(::id)))
      timelines.opened.last().state.value = TimelineState.Ready(snapshot(names.size))
      (model.state.value.photos as PhotosState.Photos).list
    }
    assertEquals(lists[0], lists[1])
  }

  @Test
  fun `photos that cannot be asked for say why, and are asked for again`() = test {
    collections.people.details.value = PersonDetails(person("Ben", space = "space"))
    val model = person()
    assertEquals(PhotosState.Loading, model.state.value.photos)
    collections.people.shown.value = PersonPhotos(error = AppError.Unreachable)
    assertEquals(AppError.Unreachable, (model.state.value.photos as PhotosState.Missing).error)
    model.retry()
    assertEquals(1, collections.people.agains)
  }

  @Test
  fun `the role in the person's space decides, and looking is for everybody`() = test {
    collections.people.details.value = PersonDetails(person("Ben", space = "space"))
    val model = person()
    assertEquals(CollectionAccess.Allowed, model.state.value.access(PersonOperation.EditBirthday))
    collections.spaces.value = listOf(space("space", SpaceRole.Viewer), space("other", SpaceRole.Owner))
    assertEquals(CollectionAccess.Hidden, model.state.value.access(PersonOperation.EditBirthday))
    assertEquals(CollectionAccess.Allowed, model.state.value.access(PersonOperation.View))
    collections.people.details.value = PersonDetails(error = AppError.Gone)
    assertEquals("nobody to edit", CollectionAccess.Hidden, model.state.value.access(PersonOperation.EditName))
  }

  @Test
  fun `a name is looked for where the page is, and a merge goes to the port`() = test {
    model().edits.namesake(id("Ann").let(::PersonRef), "Mira")
    model("space").edits.namesake(PersonRef(id("Ann"), id("space")), "Mira")
    PersonModel(backgroundScope, collections, FakeTimelines(), contexts, PersonRef(id("Ann"), id("space"))).edits.namesake(PersonRef(id("Ann")), "Mira")
    assertEquals(listOf(NamesakeScope.Everybody, NamesakeScope.Space(id("space")), NamesakeScope.Everybody), collections.people.among)
    model().edits.merge(PersonRef(id("Ann")), PersonRef(id("Mira")), isConfirmed = true)
    assertEquals(CollectionChange.MergePerson(PersonRef(id("Ann")), PersonRef(id("Mira")), true), collections.changes.single())
  }
}
