package de.opennoodle.gallery.feature.create

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.model.create.MadeFilm
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.coroutines.EmptyCoroutineContext

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp")
class FilmPageTest {
  @get:Rule val compose = createComposeRule()
  private lateinit var ports: FakePorts
  private lateinit var model: FilmModel
  private val server = FakeFilms()
  private val opened = ArrayList<Route>()

  private fun show(start: Route.Film = Route.Film(photos(1..5), "Iceland")) {
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        model = remember {
          ports = FakePorts(scope)
          FilmModel(ports, FilmShelf(server), start, ports.music, EmptyCoroutineContext)
        }
        FilmPage(model, { opened += it }, {})
      }
    }
  }

  @Test
  fun `a film is made, followed and watched`() {
    show()
    compose.onNodeWithTag("film-count").assertTextEquals("5 of up to 30 photos in the film")
    compose.onNodeWithTag("film-choice-1").performClick()
    compose.onNodeWithTag("film-count").assertTextEquals("4 of up to 30 photos in the film")
    compose.onNodeWithTag("film-time").assertTextEquals("\u20660:00 / 0:12\u2069")
    compose.onNodeWithTag("film-title").performScrollTo().performTextReplacement("June")
    compose.onNodeWithTag("film-pace-Quick").performScrollTo().performClick().assertIsSelected()
    compose.onNodeWithTag("film-shape-square").performScrollTo().performClick().assertIsSelected()
    compose.onNodeWithTag("film-make").performClick().assertIsNotEnabled()
    val order = server.orders.single()
    assertEquals(listOf(listOf(1, 3, 4, 5).map(::id), Film.Shape.Square, 2.0, "June"), listOf(order.photos, order.shape, order.hold, order.title))
    compose.onNodeWithText("Your server is making the film. This can take a few minutes.").performScrollTo()
    server.made = listOf(MadeFilm(id(901), "June", MadeFilm.Stage.Ready(id(77))))
    runBlocking { model.shelf.load() }
    compose.onNodeWithTag("film-view").performScrollTo().performClick()
    assertEquals(listOf<Route>(Route.Asset(id(77))), opened)
  }

  @Test
  fun `which part of a video is shown, and whether it is heard`() {
    val tape = Tape()
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        model = remember {
          ports = FakePorts(scope).apply { tapes[id(1)] = tape }
          FilmModel(ports, FilmShelf(server, MutableStateFlow(true)), Route.Film(listOf(video(1)) + photos(2..3)), ports.music, EmptyCoroutineContext)
        }
        FilmPage(model, {}, {})
      }
    }
    compose.onNodeWithTag("film-count").assertTextEquals("3 of up to 30 photos and videos in the film")
    compose.onNodeWithTag("film-choice-0").assertContentDescriptionEquals("Photo 1, Video")
    compose.runOnIdle { assertTrue("a player draws only into a view", tape.isSeen) }
    compose.onNodeWithTag("film-clip-seconds-0").performScrollTo().assertTextEquals("6 seconds")
    compose.onNodeWithTag("film-clip-longer-0").performScrollTo().performClick()
    compose.onNodeWithTag("film-clip-seconds-0").assertTextEquals("9 seconds")
    compose.onNodeWithTag("film-clip-start-0").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(5f) }
    compose.runOnIdle { assertEquals(Film.ClipChoice(5.0, 3) to 5.0, model.choices[id(1)] to tape.position) }
    compose.onNodeWithTag("film-clip-sound").performScrollTo().assertIsOn().performClick().assertIsOff()
    repeat(2) { compose.onNodeWithTag("film-clip-shorter-0").performScrollTo().performClick() }
    compose.onNodeWithTag("film-clip-shorter-0").assertIsNotEnabled()
    compose.onNodeWithTag("film-choice-1").performScrollTo().performClick()
    compose.onNodeWithTag("film-count").assertTextEquals("A film needs at least three photos or videos.")
  }

  @Test
  fun `two photos are too few, and a refused film says so`() {
    show(Route.Film(photos(1..3)))
    compose.onNodeWithTag("film-choice-0").performClick()
    compose.onNodeWithTag("film-count").assertTextEquals("A film needs at least three photos.")
    compose.onNodeWithTag("film-make").assertIsNotEnabled()
    compose.onNodeWithTag("film-choice-0").performClick()
    server.refuses = true
    compose.onNodeWithTag("film-make").assertIsEnabled().performClick()
    compose.onNodeWithTag("film-send-failed").assertExists()
    compose.onNodeWithTag("film-make").assertIsEnabled()
  }

  @Test
  fun `it plays, and music is chosen from the list`() {
    show()
    compose.onNodeWithContentDescription("Play").performClick()
    compose.onNodeWithContentDescription("Pause").performClick()
    compose.onNodeWithTag("film-music").performScrollTo().assertTextContains("No music").performClick()
    compose.onNodeWithText("The film is silent").assertExists()
    assertTrue("one hears what one chooses", !ports.music.isPaused)
    compose.onNodeWithTag("recap-music:neon").performClick()
    compose.runOnIdle { assertEquals(Neon.beat.let(Film.Pace.Easy::hold), model.film.hold, 0.0) }
  }

  @Test
  fun `what was chosen is there after the process ended`() {
    val restoring = StateRestorationTester(compose)
    restoring.setContent {
      Window {
        val scope = rememberCoroutineScope()
        val ports = remember { FakePorts(scope).apply { films.value = FilmShelf(server) } }
        FilmPage(ports, Route.Film(photos(1..5), "Iceland"), {}, {})
      }
    }
    compose.onNodeWithTag("film-choice-1").performClick()
    compose.onNodeWithTag("film-title").performScrollTo().performTextReplacement("June")
    restoring.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("film-count").assertTextEquals("4 of up to 30 photos in the film")
    compose.onNodeWithTag("film-title").assertTextContains("June")
  }

  @Test
  fun `without a server that makes films there is no maker`() {
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        FilmPage(remember { FakePorts(scope) }, Route.Film(photos(1..5)), {}, {})
      }
    }
    compose.onNodeWithTag("film-make").assertDoesNotExist()
  }
}
