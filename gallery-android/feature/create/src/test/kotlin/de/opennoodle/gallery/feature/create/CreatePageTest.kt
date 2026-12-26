package de.opennoodle.gallery.feature.create

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.core.model.create.DescribedKind
import de.opennoodle.gallery.core.model.create.DescribedPart
import de.opennoodle.gallery.core.model.create.MadeFilm
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp")
class CreatePageTest {
  @get:Rule val compose = createComposeRule()
  private lateinit var ports: FakePorts
  private val opened = ArrayList<Route>()
  private var toPhotos = 0

  private fun show(set: FakePorts.() -> Unit = {}): StateRestorationTester {
    val restoring = StateRestorationTester(compose)
    restoring.setContent {
      Window {
        val scope = rememberCoroutineScope()
        ports = remember { FakePorts(scope).apply(set) }
        CreatePage(ports, { opened += it }, { toPhotos++ }, {})
      }
    }
    return restoring
  }

  private fun find(text: String) {
    compose.onNodeWithTag("create-text").performTextInput(text)
    compose.onNodeWithTag("create-find").performScrollTo().performClick()
  }

  @Test
  fun `a sentence leads to the collage maker`() {
    show { answers["Iceland"] = Result.success(Described("Iceland", listOf(DescribedPart(DescribedKind.Place, "Iceland", "Iceland")), photos(1..9))) }
    compose.onNodeWithTag("create-find").assertIsNotEnabled()
    compose.onNodeWithTag("create-text").performTextInput("Iceland")
    compose.onNodeWithTag("create-find").assertIsEnabled()
    compose.onNodeWithTag("create-text").performImeAction()
    compose.onNodeWithTag("create-collage").performScrollTo().performClick()
    assertEquals(listOf(Route.Collage(photos(1..9), "Iceland", 4)), opened)
  }

  @Test
  fun `one of several people is chosen`() {
    show {
      answers["Ben"] = Result.success(Described("", listOf(DescribedPart(DescribedKind.Person, "Ben", "Ben", isUsed = false, options = listOf("Ben Meyer", "Ben Roth"))), emptyList()))
      answers["Ben Roth"] = Result.success(Described("Ben Roth", listOf(DescribedPart(DescribedKind.Person, "Ben Roth", "Ben Roth")), photos(1..3)))
    }
    find("Ben")
    compose.onNodeWithText("Which Ben?").assertExists()
    compose.onNodeWithText("Not used: Ben", useUnmergedTree = true).assertExists()
    compose.onNodeWithText("Ben Roth").performScrollTo().performClick()
    compose.onNodeWithTag("create-collage").assertExists()
    compose.onNodeWithTag("create-text").assertTextContains("Ben Roth")
  }

  @Test
  fun `nothing, one photo and no server are told apart`() {
    show {
      answers["none"] = Result.success(Described("", emptyList(), emptyList()))
      answers["noneone"] = Result.success(Described("", emptyList(), photos(1..1)))
      answers["noneoneaway"] = Result.failure(AppException(AppError.Offline))
    }
    find("none")
    compose.onNodeWithText("No photos fit that. Try fewer words, or another place or date.").assertExists()
    find("one")
    compose.onNodeWithText("Only one photo fits that. A collage needs at least two.").assertExists()
    find("away")
    compose.onNodeWithTag("create-problem").assertExists()
    compose.onNodeWithTag("create-nothing").assertDoesNotExist()
  }

  @Test
  fun `a moment and the Photos tab are other ways to start`() {
    show { lane.value = listOf(memory(100, memoryPhoto(11), memoryPhoto(12), memoryPhoto(13))) }
    compose.onNodeWithContentDescription("3 years ago").performScrollTo()
    compose.onAllNodesWithTag("create-moment").onFirst().performClick()
    assertEquals(listOf(id(11), id(12), id(13)), (opened.single() as Route.Collage).photos.map { it.id })
    compose.onNodeWithTag("create-pick").performScrollTo().performClick()
    assertEquals(1, toPhotos)
  }

  @Test
  fun `creations are here once the server has them`() {
    lateinit var creations: CreationsModel
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        creations = remember { CreationsModel(FakeCreations(scope)) }
        CreatePage(remember { FakePorts(scope) }, { opened += it }, {}, {}, creations)
      }
    }
    compose.onNodeWithTag("create-creations").assertDoesNotExist()
    runBlocking { creations.load() }
    compose.onNodeWithTag("create-creations").performScrollTo().performClick()
    assertEquals(listOf<Route>(Route.Creations()), opened)
  }

  @Test
  fun `where the server makes films, a sentence and a moment lead to one`() {
    show {
      films.value = FilmShelf(FakeFilms().apply { made = listOf(MadeFilm(id(1), "June", MadeFilm.Stage.Ready(id(77)))) })
      answers["Iceland"] = Result.success(Described("Iceland", emptyList(), photos(1..9)))
      lane.value = listOf(memory(100, memoryPhoto(11), memoryPhoto(12), memoryPhoto(13)), memory(101, memoryPhoto(14), memoryPhoto(15)))
    }
    compose.onNodeWithTag("film-view").performClick()
    find("Iceland")
    compose.onNodeWithTag("create-film").performScrollTo().performClick()
    // The other moment has two photos.
    compose.onNodeWithContentDescription("Create a film of 3 years ago").performScrollTo().performClick()
    assertEquals(
      listOf(Route.Asset(id(77)), Route.Film(photos(1..9), "Iceland"), Route.Film(photos(11..13), "3 years ago")),
      opened,
    )
  }

  @Test
  fun `an older server is not asked for films`() {
    show {
      films.value = FilmShelf(FakeFilms().apply { answer = { throw AppException(AppError.Unsupported) } })
      lane.value = listOf(memory(100, memoryPhoto(11), memoryPhoto(12), memoryPhoto(13)))
    }
    compose.onNodeWithTag("create-moment").assertExists()
    compose.onNodeWithTag("create-moment-film").assertDoesNotExist()
  }

  @Test
  fun `what was typed and found is there after the process ended`() {
    val restoring = show { answers["Iceland"] = Result.success(Described("Iceland", emptyList(), photos(1..3))) }
    find("Iceland")
    restoring.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("create-text").assertTextContains("Iceland")
    compose.onNodeWithTag("create-collage").assertExists()
    assertEquals("nothing is asked again", emptyList<String>(), ports.asked)
  }
}
