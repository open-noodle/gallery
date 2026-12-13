package de.opennoodle.gallery.feature.places

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.GeoPoint
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** location_picker_test.dart, `map_location_picker.page.dart`, `edit_location.action.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class LocationScreensTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val places = FakePlaces()
  private val mutations = FakeMutations()
  private val engine = FakeEngine()
  private val whereabouts = FakeWhereabouts()
  private val kit = MapKit(engine, whereabouts, { false }, { })
  private var server by mutableStateOf(MapServer("https://x/l", "https://x/d"))
  private var assets = listOf(id("a"))
  private val done = ArrayList<MutationResult>()
  private var closed = 0
  private val berlin = GeoPoint(52.520008, 13.404954)

  @Composable
  private fun Content() = Window { EditLocation(assets, LocationEdits(FakeCollections(places), mutations), kit, server, { done += it }, { closed++ }) }

  private fun open() {
    compose.setContent { Content() }
    compose.waitForIdle()
  }

  private fun type(latitude: String?, longitude: String?) {
    latitude?.let { compose.onNodeWithTag("latitude").performTextReplacement(it) }
    longitude?.let { compose.onNodeWithTag("longitude").performTextReplacement(it) }
  }

  private fun update() {
    compose.onNodeWithTag("update").performClick()
    compose.waitForIdle()
  }

  private fun saved() = mutations.asked.single() as Mutation.SetLocation

  @Test
  fun `both values that are typed are saved, for all of the selection`() {
    assets = listOf(id("a"), id("b"))
    places.known[id("a")] = berlin
    open()
    compose.onNode(hasSetTextAction().and(androidx.compose.ui.test.hasTestTag("latitude"))).assertTextContains("")
    type("12,5", "-70.25")
    update()
    assertEquals(Mutation.SetLocation(assets, 12.5, -70.25), saved())
    assertEquals(1, done.size)
    assertEquals(1, closed)
  }

  @Test
  fun `one photo begins with where it is, and what is not edited keeps its full value`() {
    places.known[id("a")] = berlin
    open()
    compose.onNodeWithTag("latitude").assertTextContains("52.5200")
    compose.onNodeWithTag("longitude").assertTextContains("13.4050")
    type(null, "14")
    update()
    assertEquals(Mutation.SetLocation(assets, 52.520008, 14.0), saved())
  }

  @Test
  fun `what is no place says so and saves nothing`() {
    open()
    update()
    compose.onNodeWithText("Enter a valid latitude").assertExists()
    compose.onNodeWithText("Enter a valid longitude").assertExists()
    type("91", "10")
    compose.onNodeWithText("Enter a valid latitude").assertExists()
    compose.onAllNodesWithText("Enter a valid longitude").assertCountEquals(0)
    update()
    assertTrue(mutations.asked.isEmpty())
    assertEquals(0, closed)
  }

  @Test
  fun `while it is saved it is not saved again, and what failed stays to be tried again`() {
    val answer = CompletableDeferred<MutationResult>()
    mutations.answer = answer
    open()
    type("1", "2")
    update()
    update()
    assertEquals("asked once while it is saved", 1, mutations.asked.size)
    answer.complete(MutationResult(emptyList(), mapOf(id("a") to AppError.Forbidden)))
    compose.waitForIdle()
    compose.onNodeWithTag("problem").assertTextEquals("Unable to update location")
    assertEquals(0, closed + done.size)
    mutations.answer = null
    update()
    assertEquals(2, mutations.asked.size)
    assertEquals(1, closed)
  }

  @Test
  fun `what was done of it is told, with what was not`() {
    assets = listOf(id("a"), id("b"))
    mutations.answer = CompletableDeferred(MutationResult(listOf(id("a")), mapOf(id("b") to AppError.Forbidden)))
    open()
    type("1", "2")
    update()
    assertEquals(listOf(id("a")) to setOf(id("b")), done.single().let { it.done to it.failed.keys })
    assertEquals(1, closed)
  }

  @Test
  fun `offline nothing is saved or kept for later`() {
    server = server.copy(isOnline = false)
    open()
    type("1", "2")
    compose.onNodeWithTag("update").assertIsNotEnabled()
    compose.onNodeWithTag("offline").assertExists()
    compose.onNodeWithTag("update").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    compose.waitForIdle()
    assertTrue("nothing is kept for later", mutations.asked.isEmpty())
    server = server.copy(isOnline = true)
    compose.waitForIdle()
    compose.onNodeWithTag("update").assertIsEnabled()
  }

  @Test
  fun `a place is chosen on the map, and only when it is used`() {
    open()
    compose.onNodeWithTag("choose-on-map").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("use-location").assertIsNotEnabled()
    compose.onNodeWithTag("picked").assertTextEquals("Tap the map to choose a place")
    assertEquals(GeoPoint(0.0, 0.0), engine.state!!.position!!.at)
    compose.runOnIdle { engine.listener!!.onTap(GeoPoint(51.4779, 0.0)) }
    compose.onNodeWithTag("picked").assertTextEquals("\u206651.4779, 0.0000\u2069")
    assertEquals(GeoPoint(51.4779, 0.0), engine.content.pin)
    compose.onNodeWithTag("picker-close").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("latitude").assertTextContains("")
    compose.onNodeWithTag("choose-on-map").performClick()
    compose.waitForIdle()
    compose.runOnIdle { engine.listener!!.onTap(GeoPoint(51.4779, 0.0)) }
    compose.onNodeWithTag("use-location").performClick()
    compose.waitForIdle()
    update()
    assertEquals(Mutation.SetLocation(assets, 51.4779, 0.0), saved())
  }

  @Test
  fun `or is where the phone is, and begins where the photo is`() {
    places.known[id("a")] = berlin
    open()
    compose.onNodeWithTag("choose-on-map").performClick()
    compose.waitForIdle()
    assertEquals(berlin, engine.content.pin)
    assertEquals(berlin, engine.state!!.position!!.at)
    compose.onNodeWithTag("picker-here").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("picked").assertTextEquals("\u206647.0000, 8.0000\u2069")
    whereabouts.at = null
    compose.onNodeWithTag("picker-here").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Cannot get user's location").assertExists()
    compose.onNodeWithTag("picked").assertTextEquals("\u206647.0000, 8.0000\u2069")
  }

  @Test
  fun `a server without maps still takes coordinates`() {
    server = MapServer(isOff = true)
    open()
    compose.onAllNodesWithTag("choose-on-map").assertCountEquals(0)
    type("1", "2")
    update()
    assertEquals(1, done.size)
  }

  @Test
  fun `what was typed and the map that was open survive the process`() {
    places.known[id("a")] = berlin
    val restored = StateRestorationTester(compose)
    restored.setContent { Content() }
    compose.waitForIdle()
    type(null, "14.1")
    compose.onNodeWithTag("choose-on-map").performClick()
    compose.waitForIdle()
    compose.runOnIdle { engine.listener!!.onTap(GeoPoint(1.0, 2.0)) }
    compose.waitForIdle()
    // Somebody else has moved the photo meanwhile.
    places.known[id("a")] = GeoPoint(0.0, 0.0)
    restored.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("picked").assertTextEquals("\u20661.0000, 2.0000\u2069")
    compose.onNodeWithTag("picker-close").performClick()
    compose.waitForIdle()
    update()
    assertEquals(Mutation.SetLocation(assets, 52.520008, 14.1), saved())
  }
}
