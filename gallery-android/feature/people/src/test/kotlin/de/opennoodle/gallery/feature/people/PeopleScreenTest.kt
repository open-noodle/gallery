package de.opennoodle.gallery.feature.people

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.unit.width
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.PeopleGroup
import de.opennoodle.gallery.core.api.PeopleGroups
import de.opennoodle.gallery.core.api.PeopleList
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.PeopleSort
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchSpaces
import de.opennoodle.gallery.core.rest.search.SearchStart
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.PageDock
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * `drift_people_collection_test.dart`, `space_people_page_test.dart`, `people_grid_test.dart`, `people_filter_button_test.dart`,
 * `people_sort_button_test.dart` and, for the name, `person_edit_modals_refresh_test.dart`.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp-mdpi")
class PeopleScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val faces = DrawnFaces()
  private var state by mutableStateOf(peopleState(people()))
  private val opened = ArrayList<PersonRef>()
  private val sorted = ArrayList<PeopleSort>()
  private val filtered = ArrayList<PeopleFilter>()
  private val named = ArrayList<Pair<PersonRef, String>>()
  private var retries = 0
  private var backs = 0
  private var answer = answered(null)
  private val sizes = ArrayList<CardDensity>()

  private fun answered(error: AppError?) = CompletableDeferred<AppError?>().also { it.complete(error) }

  private val actions = object : PeopleActions {
    override fun open(person: PersonRef) {
      opened += person
    }

    override fun sort(by: PeopleSort) {
      sorted += by
    }

    override fun filter(by: PeopleFilter) {
      filtered += by
    }

    override fun retry() {
      retries++
    }

    override suspend fun name(person: PersonRef, name: String): AppError? {
      named += person to name
      return answer.await()
    }

    override fun back() {
      backs++
    }

    override fun density(to: CardDensity) {
      sizes += to
      state = PeopleState(state.list, state.query, state.rules, to)
    }
  }

  private val ann = person("Ann")
  private val ben = person("Ben", space = "space")
  private val unnamed = person("unnamed", "", space = "space")
  private val mine = person("mine", " ")

  private val rex = person("rex", "", pet = true)

  private class Groups(var saved: List<PeopleGroup>?) : PeopleGroups {
    val changes = mutableListOf<List<PeopleGroup>>()

    override suspend fun read(): List<PeopleGroup>? = saved

    override suspend fun replace(groups: List<PeopleGroup>): List<PeopleGroup> {
      changes += groups
      saved = groups
      return groups
    }

    override suspend fun cover(group: PeopleGroup): RemoteId = id("family-photo")
  }

  private fun showGroups(api: Groups, open: (SearchStart) -> Unit = {}) {
    val groups = PeopleGroupsModel(api, { photo, side -> faces.load(FaceKey(PersonRef(photo), 7, side)) }, open)
    state = peopleState(people(ann, ben, person("Carla"), person("Daniel")), spaces = listOf(space("space", SpaceRole.Editor)))
    compose.setContent { Window { PeopleScreen(state, faces, actions, false, groups = groups) } }
    compose.waitForIdle()
  }

  @Test
  fun `a server without groups shows people without a create action`() {
    showGroups(Groups(null))
    compose.onNodeWithTag("person:${ann.ref.id}").assertIsDisplayed()
    compose.onAllNodesWithTag("people-group-add").assertCountEquals(0)
    compose.onAllNodesWithText("Groups").assertCountEquals(0)
  }

  @OptIn(ExperimentalRoborazziApi::class)
  @Test
  fun `creating a group and tapping its card searches for both profiles`() {
    val api = Groups(emptyList())
    val searches = ArrayList<SearchStart>()
    showGroups(api) { searches += it }
    compose.onAllNodesWithText("Groups").assertCountEquals(0)
    compose.onNodeWithTag("people-group-add").assertIsDisplayed().performClick()
    for (member in listOf(ann, ben)) compose.onNodeWithTag("people-group-pick:${member.ref.id}").performClick()
    compose.onNodeWithTag("people-group-name").performTextReplacement("Family")
    compose.onNodeWithTag("people-group-create").performClick()
    compose.waitForIdle()
    val ids = listOf("person:${ann.ref.id}", "space-person:${ben.ref.id}")
    assertEquals(listOf(PeopleGroup("Family", ids)), api.saved)
    compose.onNodeWithText("Groups").assertIsDisplayed()
    val card = compose.onNodeWithText("Family").assertIsDisplayed()
    if (java.lang.Boolean.getBoolean("roborazzi.test.record")) {
      compose.onNodeWithTag("window").captureRoboImage("build/people-collections.png")
    }
    card.performClick()
    compose.waitForIdle()
    val search = searches.single().into(SearchScope.Photos(), SearchSpaces(setOf(id("space").toString())))
    assertEquals(ids, search?.kept?.people?.map { it.filterId })
  }

  @Test
  fun `cancel keeps a group and confirm removes only that group`() {
    val family = PeopleGroup("Family", listOf("person:${ann.ref.id}", "space-person:${ben.ref.id}"))
    val friends = PeopleGroup("Friends", listOf("person:${ann.ref.id}", "person:${id("Carla")}"))
    val api = Groups(listOf(family, friends))
    showGroups(api)
    val card = compose.onNodeWithText(family.name)
    card.assertIsDisplayed().performTouchInput { longClick() }
    compose.onNodeWithTag("other").performClick()
    card.assertIsDisplayed()
    assertTrue(api.changes.isEmpty())

    card.performTouchInput { longClick() }
    compose.onNodeWithTag("confirm").performClick()
    card.assertDoesNotExist()
    compose.onNodeWithText(friends.name).assertIsDisplayed()
    compose.onNodeWithTag("person:${ann.ref.id}").assertIsDisplayed()
    assertEquals(listOf(listOf(friends)), api.changes)
  }

  private fun show(list: PeopleList = people(ann, ben, unnamed, mine), role: SpaceRole? = SpaceRole.Editor, online: Boolean = true, ofSpace: Boolean = false, query: PeopleQuery = PeopleQuery()) {
    state = peopleState(list, query, online, spaces = listOf(space("space", role)), only = if (ofSpace) id("space") else null)
    compose.setContent { Window { PeopleScreen(state, faces, actions, ofSpace, searched = searched) } }
  }

  /** What the list's search holds, as App lends it while open; null: not searching. */
  private var searched by mutableStateOf<String?>(null)

  private fun face(person: Person) = compose.onNodeWithTag("person:${person.ref.id}")
  private fun name(person: Person) = compose.onAllNodesWithTag("person-name:${person.ref.id}", useUnmergedTree = true)
  private fun actionsOf(person: Person) = face(person).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

  // Who is there

  @Test
  fun `it stands over the dock, whose Search searches it`() {
    val dock = PageDock()
    compose.setContent { CompositionLocalProvider(LocalPageDock provides dock) { Window { PeopleScreen(state, faces, actions, ofSpace = false) } } }
    compose.waitForIdle()
    assertTrue(dock.wanted)
  }

  @Test
  fun `everybody has their own picture, and opens by the profile they are of`() {
    show()
    assertEquals(
      setOf(PersonRef(id("Ann")), PersonRef(id("Ben"), id("space")), unnamed.ref, mine.ref),
      listOf(ann, ben, unnamed, mine).map { FaceKey(it.ref, it.updatedAt, 92).person }.toSet(),
    )
    for (one in listOf(ann, ben)) face(one).performClick()
    assertEquals(listOf(ann.ref, ben.ref), opened)
  }

  @Test
  fun `a picture is asked for by the person's own profile and version, and again when the server is back`() {
    faces.missing = setOf(id("Ben"), id("Ann"))
    show(online = false)
    compose.waitForIdle()
    assertEquals(setOf(FaceKey(ann.ref, 7, 92), FaceKey(ben.ref, 7, 92)), faces.asked.toSet())
    assertEquals(id("space"), faces.asked.first { it.person == ben.ref }.subject.space)
    faces.asked.clear()
    state = peopleState(people(ann, ben), spaces = listOf(space("space", SpaceRole.Editor)))
    compose.waitForIdle()
    assertEquals(2, faces.asked.toSet().size)
  }

  @Test
  fun `whoever listens hears a name, or what stands for one, and what else can be done`() {
    show(people(ann, unnamed, rex))
    face(ann).assertContentDescriptionEquals("Ann")
    face(unnamed).assertContentDescriptionEquals("Unnamed person")
    compose.onNodeWithTag("person:${id("rex")}").assertContentDescriptionEquals("Pet")
    assertEquals(listOf("Edit name"), actionsOf(ann))
    assertEquals(listOf("Add a name"), actionsOf(unnamed))
    assertEquals("View person", face(ann).fetchSemanticsNode().config[SemanticsActions.OnClick].label)
    val below = compose.onNodeWithTag("person-name:${ann.ref.id}").fetchSemanticsNode().config
    assertTrue("the name is said once, and done from there", SemanticsActions.OnClick !in below && SemanticsProperties.Text !in below)
  }

  // Who may be named

  @Test
  fun `an editor names everybody, and is asked to where there is no name`() {
    show()
    for (one in listOf(ann, ben, unnamed, mine)) name(one).assertCountEquals(1)
    compose.onNodeWithTag("person-name:${unnamed.ref.id}", useUnmergedTree = true).performClick()
    compose.onNodeWithTag("person-name-field").assertIsDisplayed()
  }

  @Test
  fun `a viewer sees names and cannot touch them, and is not asked for one`() {
    show(role = SpaceRole.Viewer)
    for (one in listOf(ben, unnamed)) {
      name(one).assertCountEquals(0)
      assertEquals(emptyList<String>(), actionsOf(one))
    }
    for (one in listOf(ann, mine)) name(one).assertCountEquals(1)
    for (one in listOf(ben, unnamed, ann)) {
      // Where the name is, whether or not there is one.
      face(one).performTouchInput { click(Offset(center.x, bottom + 20f)) }
      compose.onAllNodesWithTag("person-name-field").assertCountEquals(if (one == ann) 1 else 0)
    }
    compose.onNodeWithTag("cancel").performClick()
    face(ben).performClick()
    assertEquals("and looks at them all the same", listOf(ben.ref), opened)
  }

  @Test
  fun `on the page of a space its role is everybody's`() {
    show(people(ben, unnamed), SpaceRole.Viewer, ofSpace = true)
    for (one in listOf(ben, unnamed)) name(one).assertCountEquals(0)
    state = peopleState(people(ben, unnamed), spaces = listOf(space("space", SpaceRole.Owner)), only = id("space"))
    compose.waitForIdle()
    for (one in listOf(ben, unnamed)) name(one).assertCountEquals(1)
  }

  @Test
  fun `without the server nobody is named`() {
    show(online = false)
    for (one in listOf(ann, ben, unnamed, mine)) name(one).assertCountEquals(0)
    assertEquals(emptyList<String>(), actionsOf(ann))
  }

  // Naming

  private fun edit(person: Person) {
    val action = face(person).fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
    compose.runOnUiThread { action.action() }
    compose.waitForIdle()
  }

  @Test
  fun `a name that was saved closes the question, and the one it was is not saved again`() {
    show()
    edit(ben)
    compose.onNodeWithTag("person-name-field").performTextReplacement(" Benjamin ")
    compose.onNodeWithTag("save").performClick()
    compose.waitForIdle()
    assertEquals(listOf(ben.ref to "Benjamin"), named)
    compose.onAllNodesWithTag("person-name-field").assertCountEquals(0)
    edit(ann)
    compose.onNodeWithTag("save").performClick()
    compose.waitForIdle()
    assertEquals(1, named.size)
    compose.onAllNodesWithTag("person-name-field").assertCountEquals(0)
  }

  @Test
  fun `a name that was not saved stays, with why, and can be tried again`() {
    answer = answered(AppError.Unreachable)
    show()
    edit(ben)
    compose.onNodeWithTag("person-name-field").performTextReplacement("Benjamin")
    for ((error, text) in listOf(
      AppError.Unreachable to "The server cannot be reached", AppError.Forbidden to "They may be hidden, or you may no longer have access to them.",
      AppError.Validation("no") to "Unable to save name", AppError.Bug(null) to "Unable to save name",
    )) {
      answer = answered(error)
      compose.onNodeWithTag("save").performClick()
      compose.onNodeWithText(text).assertIsDisplayed()
    }
    named.clear()
    answer = answered(null)
    compose.onNodeWithTag("save").performClick()
    compose.waitForIdle()
    assertEquals(listOf(ben.ref to "Benjamin"), named)
    compose.onAllNodesWithTag("person-name-field").assertCountEquals(0)
  }

  @Test
  fun `while it is saved it is not saved again`() {
    answer = CompletableDeferred()
    show()
    edit(ben)
    compose.onNodeWithTag("person-name-field").performTextReplacement("Benjamin")
    // Two touches before anything is drawn, and another after.
    val save = compose.onNodeWithTag("save").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
    compose.runOnUiThread { repeat(2) { save() } }
    compose.waitForIdle()
    compose.onNodeWithTag("save").performClick()
    compose.waitForIdle()
    assertEquals(1, named.size)
    answer.complete(null)
    compose.waitForIdle()
    compose.onAllNodesWithTag("person-name-field").assertCountEquals(0)
  }

  @Test
  fun `a process that ended comes back to the name that was typed`() {
    val tester = StateRestorationTester(compose)
    state = peopleState(people(ann, ben), spaces = listOf(space("space", SpaceRole.Editor)))
    tester.setContent { Window { PeopleScreen(state, faces, actions, false, searched = "be") } }
    edit(ben)
    compose.onNodeWithTag("person-name-field").performTextReplacement("Benjamin")
    tester.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("person-name-field").assertTextEquals("Name", "Benjamin")
    compose.onNodeWithTag("save").performClick()
    compose.waitForIdle()
    assertEquals(listOf(ben.ref to "Benjamin"), named)
    compose.onAllNodesWithTag("person:${ann.ref.id}").assertCountEquals(0)
  }

  // Search, order, filter

  @Test
  fun `the list's search leaves those whose name matches in the page's order, the unnamed only while nothing is typed, and says when none`() {
    show(people(person("Josefine"), person("Ann"), person("José"), person("unnamed", "")))
    compose.onAllNodesWithTag("people-search").assertCountEquals(0)
    searched = ""
    compose.onNodeWithTag("person:${id("unnamed")}").assertIsDisplayed()
    searched = "jose"
    compose.onAllNodesWithTag("person:${id("Ann")}").assertCountEquals(0)
    compose.onAllNodesWithTag("person:${id("unnamed")}").assertCountEquals(0)
    val left = listOf("Josefine", "José").map { compose.onNodeWithTag("person:${id(it)}").fetchSemanticsNode().positionInRoot.x }
    assertEquals("as the page sorts, never best match first", left.sorted(), left)
    searched = "jsoe"
    compose.onAllNodesWithTag("person:${id("José")}").assertCountEquals(1)
    searched = " nobody "
    compose.onNodeWithText("No people named \"nobody\"").assertIsDisplayed()
    searched = null
    compose.onNodeWithTag("person:${id("Ann")}").assertIsDisplayed()
    compose.onNodeWithTag("back").performClick()
    assertEquals("the page's back is the page's: Back on a search is the shell's", 1, backs)
  }

  @Test
  fun `while searching, people and pets have a row of their own where the server tells them apart, and the choice stays`() {
    show(people(ann, rex))
    compose.onAllNodesWithTag("people-filter-row").assertCountEquals(0)
    searched = ""
    compose.onNodeWithTag("people-filter-row:Pets").performClick()
    assertEquals(listOf(PeopleFilter.Pets), filtered)
    searched = null
    compose.onAllNodesWithTag("people-filter-row").assertCountEquals(0)
  }

  @Test
  fun `the order and the filter are chosen from sheets that say what they are`() {
    show(people(ann, rex))
    assertEquals("Most photos", compose.onNodeWithTag("people-sort").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    compose.onNodeWithTag("people-sort").performClick()
    compose.onNodeWithTag("choice:people-sort:PhotoCount").assertIsSelected()
    compose.onNodeWithTag("choice:people-sort:Name").performClick()
    compose.onAllNodesWithTag("choice:people-sort:Name").assertCountEquals(0)
    compose.onNodeWithTag("people-filter").performClick()
    compose.onNodeWithTag("choice:people-filter:All").assertIsSelected()
    compose.onNodeWithTag("choice:people-filter:Pets").performClick()
    assertEquals(listOf(PeopleSort.Name) to listOf(PeopleFilter.Pets), sorted to filtered)
    compose.onNodeWithTag("people-filter").performClick()
    compose.onNodeWithTag("choice:people-filter:All").performClick()
    assertEquals("what it is already is no choice", 1, filtered.size)
  }

  @Test
  fun `there is no filter where there are no pets, until the server lists one`() {
    show(people(ann))
    compose.onAllNodesWithTag("people-filter").assertCountEquals(0)
    searched = ""
    compose.onAllNodesWithTag("people-filter-row").assertCountEquals(0)
    searched = null
    state = PeopleState(state.list, state.query, state.rules, otherPets = true)
    compose.onNodeWithTag("people-filter").assertIsDisplayed()
    // Nobody under Pets: the way back is there.
    state = peopleState(people(), PeopleQuery(filter = PeopleFilter.Pets))
    compose.onNodeWithTag("people-filter").assertIsDisplayed()
    state = peopleState(people(ann, rex), capabilities = Capabilities(emptySet(), loaded = true))
    compose.waitForIdle()
    compose.onAllNodesWithTag("people-filter").assertCountEquals(0)
    compose.onNodeWithTag("people-sort").assertIsDisplayed()
  }

  // Nobody, not yet, not now

  private fun note(list: PeopleList, query: PeopleQuery = PeopleQuery(), ofSpace: Boolean = false) {
    state = peopleState(list, query, spaces = listOf(space("space", SpaceRole.Editor)), only = if (ofSpace) id("space") else null)
    compose.waitForIdle()
  }

  @Test
  fun `nobody is said as what it is`() {
    show()
    note(people())
    compose.onNodeWithText("No people").assertIsDisplayed()
    note(people(), PeopleQuery(filter = PeopleFilter.Pets))
    compose.onNodeWithText("No pets").assertIsDisplayed()
  }

  @Test
  fun `a space with nobody says when there will be`() {
    show(people(), ofSpace = true)
    compose.onNodeWithText("No people found").assertIsDisplayed()
    compose.onNodeWithText("People will appear here once photos with faces are added to the space").assertIsDisplayed()
  }

  @Test
  fun `before anything is known there is the page's form, and no word of it`() {
    show(PeopleList(isRefreshing = true))
    compose.onNodeWithTag("people-loading", useUnmergedTree = true).assertExists()
    compose.onAllNodesWithTag("offline").assertCountEquals(0)
    compose.onAllNodesWithTag("people-empty").assertCountEquals(0)
  }

  @Test
  fun `what cannot be loaded says so, and is tried again`() {
    show(PeopleList(error = AppError.Unreachable), ofSpace = true)
    compose.onNodeWithText("Error loading people").assertIsDisplayed()
    compose.onNodeWithText("They show here as soon as the server answers.").assertIsDisplayed()
    compose.onNodeWithTag("offline").assertIsDisplayed()
    compose.onNodeWithTag("retry").performClick()
    assertEquals(1, retries)
    note(PeopleList(error = AppError.Forbidden), ofSpace = true)
    compose.onAllNodesWithTag("people-missing").assertCountEquals(1)
    assertNull("not the server's being away", compose.onAllNodesWithTag("x").fetchSemanticsNodes().firstOrNull())
  }

  @Test
  fun `without the server the last known are there, and whose they are is said once`() {
    show(people(ann, error = AppError.Unreachable))
    face(ann).assertIsDisplayed()
    compose.onNodeWithTag("offline").assertIsDisplayed()
    assertTrue(compose.onNodeWithTag("people-stale").fetchSemanticsNode().config[SemanticsProperties.Text].single().text.startsWith("Offline · as of Jan 1, 2026"))
    note(people(ann, origin = PeopleOrigin.Device, readAt = null, error = AppError.Unreachable))
    compose.onNodeWithTag("people-stale").assertTextEquals("Offline · only your own people")
    note(people(ann, origin = PeopleOrigin.Device, readAt = null, error = AppError.Unreachable), PeopleQuery(filter = PeopleFilter.Pets))
    compose.onNodeWithTag("people-stale").assertTextEquals("Offline · your own people, without the filter")
    // A space's people as last synced are the space's own, not the viewer's.
    note(people(ann, origin = PeopleOrigin.Device, readAt = null, error = AppError.Unreachable), ofSpace = true)
    compose.onNodeWithTag("people-stale").assertTextEquals("Offline")
    note(people(ann))
    compose.onAllNodesWithTag("people-stale").assertCountEquals(0)
    compose.onAllNodesWithTag("offline").assertCountEquals(0)
    note(people(ann, origin = PeopleOrigin.Device, readAt = null))
    compose.onAllNodesWithTag("people-stale").assertCountEquals(0)
  }

  @Test
  fun `two profiles with one id are two people`() {
    show(people(person("Ann"), person("Ann", "Ann of the space", space = "space")))
    compose.onAllNodesWithTag("person:${id("Ann")}").assertCountEquals(2)
  }

  // The Library's shelf

  @Test
  fun `the shelf shows the first of everybody, spaces' people too, and opens all of them`() {
    val all = List(30) { person("p$it", space = if (it % 2 == 0) "space" else null) }
    var everybody = 0
    compose.setContent { Window { PeopleShelf(peopleState(people(*all.toTypedArray())), faces, { opened += it }, { everybody++ }) } }
    compose.onNodeWithTag("shelf-person:${id("p0")}").assertContentDescriptionEquals("p0").performClick()
    compose.onNodeWithTag("people-all").performClick()
    assertEquals(listOf(all[0].ref) to 1, opened to everybody)
    compose.onNodeWithTag("people-row").performScrollToNode(hasTestTag("shelf-person:${id("p15")}"))
    compose.onAllNodesWithTag("shelf-person:${id("p16")}").assertCountEquals(0)
  }

  @Test
  fun `there is no shelf without anybody`() {
    compose.setContent { Window { PeopleShelf(peopleState(people()), faces, { }, { }) } }
    compose.onAllNodesWithTag("people-shelf").assertCountEquals(0)
  }

  // Sizes

  @Test
  fun `pinched apart the faces get larger, and say how many photos and how old`() {
    val today = java.time.LocalDate.now()
    show(people(person("Ann", photos = 12, birth = today.minusYears(30).minusDays(3)), ben))
    compose.onAllNodesWithText("12 items", useUnmergedTree = true).assertCountEquals(0)
    compose.onNodeWithTag("people").performTouchInput { pinch(center - Offset(30f, 0f), center - Offset(200f, 0f), center + Offset(30f, 0f), center + Offset(200f, 0f), 400) }
    compose.waitForIdle()
    assertEquals(listOf(CardDensity.Large), sizes)
    compose.onNodeWithText("12 items", useUnmergedTree = true).assertExists()
    compose.onNodeWithText("30 years old", useUnmergedTree = true).assertExists()
    assertEquals(128f, face(ben).getBoundsInRoot().width.value, .5f)
  }

  @Test
  fun `small faces are smaller`() {
    show()
    compose.runOnIdle { state = PeopleState(state.list, state.query, state.rules, CardDensity.Small) }
    compose.waitForIdle()
    assertEquals(60f, face(ann).getBoundsInRoot().width.value, .5f)
  }

  @Test
  fun `the size is chosen in the sort sheet too`() {
    show()
    compose.onNodeWithTag("people-sort").performClick()
    compose.onNodeWithTag("card-density:Medium").assertIsSelected()
    compose.onNodeWithTag("card-density:Large").performClick()
    assertEquals(listOf(CardDensity.Large), sizes)
  }
}
