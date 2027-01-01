package de.opennoodle.gallery.feature.people

import de.opennoodle.gallery.core.model.RemoteId
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsSelected
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonDetails
import de.opennoodle.gallery.core.api.PersonFace
import de.opennoodle.gallery.core.api.PersonFaces
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.LocalTitleSlot
import de.opennoodle.gallery.ui.design.shell.PageDock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.getBoundsInRoot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/** `person.page.dart`, `person_sliver_app_bar.dart`, `person_option_sheet.widget.dart`, `person_edit_birthday_modal_test.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp-mdpi")
class PersonScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 12, 1)
  private val ann = person("Ann", birth = LocalDate.of(1990, 1, 2))
  private val ben = person("Ben", space = "space")
  private var state by mutableStateOf(PersonState())
  private val named = ArrayList<Pair<PersonRef, String>>()
  private val born = ArrayList<Pair<PersonRef, LocalDate>>()
  private val asked = ArrayList<List<RowKey>>()
  private var retries = 0
  private var answer: AppError? = null
  private val pictures = ArrayList<Pair<PersonRef, RemoteId>>()
  private val pages = ArrayList<Int>()
  private var facesAPage = 1
  private var readsFor = 0L
  private val grid = PlainGrid { throw ImageError.Missing() }

  private val actions = object : PersonActions {
    override suspend fun name(person: PersonRef, name: String): AppError? {
      named += person to name
      return answer
    }

    override suspend fun birthday(person: PersonRef, day: LocalDate): AppError? {
      born += person to day
      return answer
    }

    override suspend fun faces(person: PersonRef, page: Int): PersonFaces {
      pages += page
      if (readsFor > 0) delay(readsFor)
      val faces = List(facesAPage) { (page - 1) * facesAPage + it }.map { PersonFace(id("face ${it + 1}"), LocalDate.of(2026, 1, 1).plusDays(it.toLong()), isPicture = it == 0) }
      return PersonFaces(faces, hasMore = page < 2)
    }

    override suspend fun picture(person: PersonRef, face: RemoteId): AppError? {
      pictures += person to face
      return answer
    }

    override suspend fun details(rows: List<RowKey>): List<AssetDetails> {
      asked += rows
      return emptyList()
    }

    override fun retry() {
      retries++
    }

    override fun back() = Unit
  }

  private fun state(person: Person?, photos: PhotosState = PhotosState.Photos(snapshot(12), "ann"), role: SpaceRole? = SpaceRole.Editor, online: Boolean = true, error: AppError? = null) =
    PersonState(PersonDetails(person, error), photos, EditRules(context(online), listOf(space("space", role)).associateBy { it.id }))

  private fun show(person: Person?, photos: PhotosState = PhotosState.Photos(snapshot(12), "ann"), role: SpaceRole? = SpaceRole.Editor, online: Boolean = true, error: AppError? = null) {
    state = state(person, photos, role, online, error)
    compose.setContent { Window { PersonScreen(state, DrawnFaces(), grid, actions, today = today) } }
  }

  private fun change(to: PersonState) {
    state = to
    compose.waitForIdle()
  }

  private fun gone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

  // Their picture

  @Test
  fun `one of their faces is chosen as their picture, and a refusal keeps the sheet`() {
    answer = AppError.Forbidden
    show(ann)
    compose.onNodeWithTag("person-more").performClick()
    compose.onNodeWithTag("option-picture").performClick()
    compose.waitForIdle()
    assertEquals("the next page when the end shows", listOf(1, 2), pages)
    compose.onNodeWithContentDescription("Jan 1, 2026").assertIsSelected()
    compose.onNodeWithContentDescription("Jan 2, 2026").performClick()
    compose.waitForIdle()
    assertEquals(listOf(ann.ref to id("face 2")), pictures)
    compose.onNodeWithTag("person-faces").assertExists()
    answer = null
    compose.onNodeWithContentDescription("Jan 2, 2026").performClick()
    compose.waitForIdle()
    gone("person-faces")
  }

  @Test
  fun `the faces open at the first, and the next page waits for the end`() {
    facesAPage = 200
    // The empty grid is drawn with its last row alone, which it must not stay at.
    readsFor = 500
    show(ann)
    compose.onNodeWithTag("person-more").performClick()
    compose.onNodeWithTag("option-picture").performClick()
    compose.waitForIdle()
    compose.mainClock.advanceTimeBy(2_000)
    compose.waitForIdle()
    compose.onNodeWithContentDescription("Jan 1, 2026").assertIsDisplayed()
    assertEquals(listOf(1), pages)
    compose.onNodeWithTag("person-faces").performScrollToIndex(200)
    compose.mainClock.advanceTimeBy(2_000)
    compose.waitForIdle()
    assertEquals(listOf(1, 2), pages)
  }

  @Test
  fun `their picture is offered without the server, and does nothing`() {
    show(ann, online = false)
    compose.onNodeWithTag("person-more").performClick()
    compose.onNodeWithTag("option-picture").assertIsNotEnabled()
  }

  // The dock

  @Test
  fun `it stands over the dock, whatever it shows, and searching moves nothing on it`() {
    val dock = PageDock()
    var searched by mutableStateOf(false)
    state = state(null)
    compose.setContent {
      CompositionLocalProvider(LocalPageDock provides dock, LocalTitleSlot provides if (searched) ({ Text("3 results") }) else null) {
        Window { PersonScreen(state, DrawnFaces(), grid, actions, today = today) }
      }
    }
    compose.waitForIdle()
    assertTrue(dock.wanted)
    change(state(ann))
    assertTrue(dock.wanted)
    val before = compose.onNodeWithTag("person-header").assertIsDisplayed().getBoundsInRoot()
    searched = true
    compose.waitForIdle()
    compose.onNodeWithText("3 results").assertIsDisplayed()
    assertEquals(before, compose.onNodeWithTag("person-header").assertIsDisplayed().getBoundsInRoot())
    compose.onAllNodes(hasContentDescription("Search")).assertCountEquals(0)
    searched = false
    compose.waitForIdle()
    assertEquals(before, compose.onNodeWithTag("person-header").getBoundsInRoot())
  }

  /**
   * Given a search with the keyboard up over the photos, when a finger throws them and the keyboard goes, then the grid keeps the room
   * it had, frame after frame: a grid whose room changes is laid out anew, and stops where it is.
   */
  @Test
  fun `the keyboard of a search going leaves the photos the room they had, over the dock and without one`() {
    val dock = PageDock()
    val rooms = ArrayList<Dp>()
    val told = PersonGrid { _, _, bottom, _, _ -> rooms += bottom }
    state = state(ann)
    compose.setContent { CompositionLocalProvider(LocalPageDock provides dock) { Window { PersonScreen(state, DrawnFaces(), told, actions, today = today) } } }
    for ((tabs, room) in listOf(0.dp to 24.dp, 120.dp to 120.dp)) {
      compose.runOnIdle { dock.tabs = tabs }
      keyboard(330)
      rooms.clear()
      for (height in listOf(330, 200, 60, 0)) {
        keyboard(height)
        // Handed on again, or not at all.
        compose.runOnIdle { assertEquals("keyboard $height, dock $tabs", emptyList<Dp>(), rooms.filter { it != room }) }
      }
    }
  }

  private fun keyboard(height: Int) {
    compose.runOnIdle {
      val insets = android.view.WindowInsets.Builder().setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, height)).build()
      compose.activity.window.decorView.dispatchApplyWindowInsets(insets)
    }
    compose.waitForIdle()
  }

  @Test
  fun `who they are stands right under the bar`() {
    show(ann)
    val bar = compose.onNodeWithTag("person-more").getBoundsInRoot()
    val header = compose.onNodeWithTag("person-header").getBoundsInRoot()
    assertTrue("$header under $bar", header.top >= bar.bottom && header.top - bar.bottom <= 32.dp)
  }

  // Who they are

  @Test
  fun `the header says who they are, how many photos, when they were born and how old they are`() {
    show(ann)
    compose.onNodeWithTag("header-name").assertTextEquals("Ann").assert(isHeading())
    compose.onNodeWithText("12 items").assertIsDisplayed()
    compose.onNode(hasText("Jan 2, 1990 (36 years old)")).assertIsDisplayed()
    change(state(ann.copy(birthDate = LocalDate.of(2025, 10, 1))))
    compose.onNodeWithText("Oct 1, 2025 (1 year, 2 months old)").assertIsDisplayed()
    change(state(ann.copy(birthDate = LocalDate.of(2026, 11, 1))))
    compose.onNodeWithText("Nov 1, 2026 (1 month old)").assertIsDisplayed()
    change(state(ann.copy(birthDate = LocalDate.of(2027, 1, 1))))
    compose.onNodeWithText("Jan 1, 2027").assertIsDisplayed()
  }

  @Test
  fun `before anything is known nothing is said of the server`() {
    state = PersonState()
    compose.setContent { Window { PersonScreen(state, DrawnFaces(), grid, actions, today = today) } }
    gone("offline")
    gone("person-more")
  }

  @Test
  fun `the name moves into the bar when the header has gone`() {
    show(ann, PhotosState.Photos(snapshot(400), "ann"))
    compose.onAllNodesWithText("Ann").assertCountEquals(1)
    compose.onNodeWithTag("person-photos").performScrollToIndex(300)
    compose.waitForIdle()
    compose.onNodeWithText("Ann").assertIsDisplayed()
    gone("person-header")
  }

  // Who may change them

  private fun touchable(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config.contains(SemanticsActions.OnClick)

  @Test
  fun `an editor is asked for what is not known, and may change the rest`() {
    show(person("x", "", space = "space"))
    compose.onNodeWithText("Add a name").assertIsDisplayed()
    compose.onNodeWithText("Add a birthday").assertIsDisplayed()
    assertTrue(touchable("header-name") && touchable("header-birthday"))
    change(state(ann))
    assertTrue("the viewer's own", touchable("header-name") && touchable("header-birthday"))
  }

  @Test
  fun `a viewer sees what is known and is asked for nothing`() {
    show(ben.copy(birthDate = LocalDate.of(1990, 1, 2)), role = SpaceRole.Viewer)
    assertEquals(listOf(false, false), listOf("header-name", "header-birthday").map(::touchable))
    gone("person-more")
    change(state(person("x", "", space = "space"), role = SpaceRole.Viewer))
    for (tag in listOf("header-name", "header-birthday", "person-more")) gone(tag)
  }

  @Test
  fun `without the server it is said of what would need it`() {
    show(ann, online = false)
    assertEquals(listOf(false, false), listOf("header-name", "header-birthday").map(::touchable))
    compose.onNodeWithTag("offline").assertIsDisplayed()
    compose.onNodeWithTag("person-more").performClick()
    compose.onNodeWithTag("option-name").assertIsNotEnabled()
    compose.onNodeWithTag("option-birthday").assertIsNotEnabled()
    compose.onAllNodes(hasText("Offline") and hasAnyAncestor(hasTestTag("person-options"))).assertCountEquals(3)
  }

  @Test
  fun `the options are the name and the birthday, as they are, and nothing else`() {
    show(ann)
    compose.onNodeWithTag("person-more").performClick()
    compose.onNodeWithTag("option-birthday").assertIsEnabled().assertTextEquals("Edit birthday")
    compose.onNodeWithTag("option-name").performClick()
    compose.onNodeWithTag("person-name-field").performTextReplacement("Anna")
    compose.onNodeWithTag("save").performClick()
    compose.waitForIdle()
    assertEquals(listOf(ann.ref to "Anna"), named)
    gone("person-name-field")
    gone("person-options")
    change(state(ben))
    compose.onNodeWithTag("person-more").performClick()
    compose.onNodeWithTag("option-birthday").assertTextEquals("Add a birthday")
  }

  @Test
  fun `an editor who is made a viewer has nothing open any more`() {
    show(ben)
    compose.onNodeWithTag("person-more").performClick()
    compose.onNodeWithTag("option-name").assertIsDisplayed()
    change(state(ben, role = SpaceRole.Viewer))
    gone("option-name")
  }

  // The birthday

  @Test
  fun `the birthday begins where it was, and goes as the day that was chosen to the profile that is shown`() {
    show(ben.copy(birthDate = LocalDate.of(1990, 1, 2)))
    compose.onNodeWithTag("header-birthday").performClick()
    compose.onNodeWithTag("birthday").assertIsDisplayed()
    compose.onNodeWithText("Tuesday, January 16, 1990", substring = true).performClick()
    compose.onNodeWithTag("save").performClick()
    compose.waitForIdle()
    assertEquals(listOf(ben.ref to LocalDate.of(1990, 1, 16)), born)
    gone("birthday")
  }

  @Test
  fun `without one it begins thirty years ago, and is saved as it stands`() {
    show(ben)
    compose.onNodeWithTag("header-birthday").performClick()
    compose.onNodeWithTag("save").performClick()
    compose.waitForIdle()
    assertEquals(LocalDate.of(1996, 1, 1), born.single().second)
  }

  @Test
  fun `a day to come cannot be chosen`() {
    show(ben.copy(birthDate = today))
    compose.onNodeWithTag("header-birthday").performClick()
    compose.onNodeWithText("Wednesday, December 2, 2026", substring = true).assertIsNotEnabled()
    compose.onNodeWithText("Tuesday, December 1, 2026", substring = true).assertIsEnabled()
  }

  @Test
  fun `a birthday that was not saved stays, with why`() {
    answer = AppError.Validation("Validation failed")
    show(ben)
    compose.onNodeWithTag("header-birthday").performClick()
    compose.onNodeWithTag("save").performClick()
    compose.onNodeWithText("Unable to save date of birth").assertIsDisplayed()
    compose.onNodeWithTag("cancel").performClick()
    gone("birthday")
  }

  @Test
  @Config(qualifiers = "w915dp-h412dp-land-mdpi")
  fun `in a low window the birthday is typed, and can be saved there`() {
    state = state(ben)
    compose.setContent { Window(PhoneLying) { PersonScreen(state, DrawnFaces(), grid, actions, today = today) } }
    compose.onNodeWithTag("header-birthday").performClick()
    compose.onNode(hasSetTextAction()).assertIsDisplayed()
    compose.onNodeWithTag("save").assertIsDisplayed().performClick()
    compose.waitForIdle()
    assertEquals(LocalDate.of(1996, 1, 1), born.single().second)
  }

  // Their photos

  @Test
  fun `details are asked for a page at a time`() {
    show(ann, PhotosState.Photos(snapshot(1_000), "ann"))
    compose.waitForIdle()
    assertTrue("${asked.size}", asked.isNotEmpty() && asked.all { it.size in 100..200 } && asked.size <= 2)
    compose.onNodeWithTag("person-photos").performScrollToIndex(700)
    compose.waitForIdle()
    assertTrue(asked.last().any { it == RowKey(0, 701) })
  }

  @Test
  fun `no photos, not yet, and not now`() {
    show(ann, PhotosState.Loading)
    for (tag in listOf("photos-empty", "photos-missing")) gone(tag)
    compose.onNodeWithTag("header-name").assertIsDisplayed()
    change(state(ann, PhotosState.Empty))
    compose.onNodeWithText("No photos found for this person").assertIsDisplayed()
    change(state(ann, PhotosState.Missing(AppError.Unreachable)))
    compose.onNodeWithText("They show here as soon as the server answers.").assertIsDisplayed()
    compose.onNodeWithTag("retry").performClick()
    assertEquals(1, retries)
    change(state(ann, PhotosState.Missing(null)))
    compose.onNodeWithText("The photos could not be loaded").assertIsDisplayed()
    compose.onAllNodesWithText("They show here as soon as the server answers.").assertCountEquals(0)
  }

  @Test
  fun `nobody, not yet, and not now`() {
    show(null)
    compose.onNodeWithTag("person-loading", useUnmergedTree = true).assertExists()
    for (error in listOf(AppError.Gone, AppError.Forbidden, AppError.Unsupported)) {
      change(state(null, error = error))
      compose.onNodeWithText("This person isn't available").assertIsDisplayed()
      gone("retry")
    }
    change(state(null, error = AppError.Unreachable))
    compose.onNodeWithText("They show here as soon as the server answers.").assertIsDisplayed()
    compose.onNodeWithTag("retry").performClick()
    assertEquals(1, retries)
  }

  @Test
  fun `a process that ended comes back to the birthday that was chosen`() {
    val tester = StateRestorationTester(compose)
    state = state(ben.copy(birthDate = LocalDate.of(1990, 1, 2)))
    tester.setContent { Window { PersonScreen(state, DrawnFaces(), grid, actions, today = today) } }
    compose.onNodeWithTag("header-birthday").performClick()
    compose.onNodeWithText("Tuesday, January 16, 1990", substring = true).performClick()
    tester.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("save").performClick()
    compose.waitForIdle()
    assertEquals(listOf(ben.ref to LocalDate.of(1990, 1, 16)), born)
  }

  // Moments in videos

  private val opened = ArrayList<Triple<de.opennoodle.gallery.core.api.TimelineScope, RowKey, PersonRef>>()

  private fun videos(may: Boolean = true) = PersonVideos({ may }, { throw ImageError.Missing() }) { scope, row, person -> opened += Triple(scope, row, person) }

  /** Twelve photos of which the third and the seventh are videos. */
  private fun withVideos(videos: Set<Int> = setOf(2, 6)): PhotosState.Photos {
    val plain = snapshot(12)
    val flags = IntArray(12) { if (it in videos) de.opennoodle.gallery.core.api.TileFlags.VIDEO else 0 }
    val keys = LongArray(12) { it + 1L }
    val list = de.opennoodle.gallery.core.api.IndexSnapshot(1, 12, null, keys, plain.days, plain.colors, flags, plain.sectionStarts)
    return PhotosState.Photos(list, "ann", de.opennoodle.gallery.core.api.TimelineScope.Main())
  }

  private fun showWith(person: Person, photos: PhotosState, videos: PersonVideos) {
    state = state(person, photos)
    compose.setContent { Window { PersonScreen(state, DrawnFaces(), grid, actions, today = today, videos = videos) } }
  }

  @Test
  fun `their videos are listed apart, each opening in the viewer with them`() {
    showWith(ann, withVideos(), videos())
    compose.onNodeWithText("In videos").assertIsDisplayed().assert(isHeading())
    compose.onAllNodesWithTag("person-video").assertCountEquals(2)
    compose.onAllNodesWithTag("person-video")[1].performClick()
    compose.waitForIdle()
    assertEquals(listOf(Triple(de.opennoodle.gallery.core.api.TimelineScope.Main() as de.opennoodle.gallery.core.api.TimelineScope, RowKey(0, 7), ann.ref)), opened)
  }

  @Test
  fun `their videos stay apart while they are searched, but not above results that are those videos`() {
    state = state(ann, withVideos())
    compose.setContent { CompositionLocalProvider(LocalTitleSlot provides { Text("results") }) { Window { PersonScreen(state, DrawnFaces(), grid, actions, today = today, videos = videos()) } } }
    compose.onNodeWithTag("person-videos").assertExists()
    change(state(ann, withVideos((0..11).toSet())))
    gone("person-videos")
    compose.onNodeWithTag("person-header").assertIsDisplayed()
  }

  @Test
  fun `nothing where they are in no video`() {
    showWith(ann, withVideos(emptySet()), videos())
    gone("person-videos")
  }

  @Test
  fun `nothing where the server lists no moments, stock Immich`() {
    showWith(ann, withVideos(), videos(may = false))
    gone("person-videos")
  }

  @Test
  fun `a space's profile has no videos of its own here`() {
    showWith(ben, withVideos(), videos())
    gone("person-videos")
  }
}
