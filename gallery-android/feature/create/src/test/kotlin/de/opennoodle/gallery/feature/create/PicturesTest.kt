package de.opennoodle.gallery.feature.create

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.CollageLayout
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.core.model.create.DescribedKind
import de.opennoodle.gallery.core.model.create.DescribedPart
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.model.create.MadeFilm
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.coroutines.EmptyCoroutineContext

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()

  @OptIn(ExperimentalRoborazziApi::class)
  private fun capture(name: String) {
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private val beach = Described(
    "Ben, last summer",
    listOf(
      DescribedPart(DescribedKind.Person, "Ben", "Ben Roth"), DescribedPart(DescribedKind.Search, "beach", "beach"),
      DescribedPart(DescribedKind.Time, "last summer", "Summer 2025"), DescribedPart(DescribedKind.Place, "Atlantis", "Atlantis", isUsed = false),
    ),
    photos(1..11),
  )

  private fun create(name: String, text: String = "", size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", made: List<MadeFilm>? = null) {
    lateinit var model: CreateModel
    compose.setContent {
      Window(size, dark, fontScale, language) {
        val scope = rememberCoroutineScope()
        val ports = remember {
          FakePorts(scope).apply {
            answers["beach"] = Result.success(beach)
            answers["Ben"] = Result.success(Described("", listOf(DescribedPart(DescribedKind.Person, "Ben", "Ben", isUsed = false, options = listOf("Ben Meyer", "Ben Roth"))), emptyList()))
            answers["away"] = Result.failure(AppException(AppError.Offline))
            if (made != null) films.value = FilmShelf(FakeFilms().also { it.made = made })
            lane.value = listOf(memory(100, memoryPhoto(11), memoryPhoto(12), memoryPhoto(13)), memory(101, memoryPhoto(14), memoryPhoto(16)))
          }
        }
        model = remember { CreateModel(scope, ports, { "en" }) }
        androidx.compose.runtime.LaunchedEffect(model) { model.follow() }
        CreatePage(model, {}, {}, {})
      }
    }
    compose.runOnIdle {
      model.text = text
      model.find()
    }
    capture(name)
  }

  private fun collage(
    name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", title: String = "", set: (CollageMaker) -> CollageMaker = { it },
  ) {
    compose.setContent { Window(size, dark, fontScale, language) { Maker(title, set) } }
    capture(name)
  }

  @Composable
  private fun Maker(title: String, set: (CollageMaker) -> CollageMaker) {
    val scope = rememberCoroutineScope()
    CollagePage(remember { CollageModel(FakePorts(scope), set(CollageMaker.of(photos(1..9), 4, title)!!)) }) {}
  }

  private fun film(
    name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", title: String = "", from: IntRange = 1..9, clips: Set<Int> = emptySet(), set: FilmModel.() -> Unit = {},
  ) {
    lateinit var model: FilmModel
    compose.setContent {
      Window(size, dark, fontScale, language) {
        val scope = rememberCoroutineScope()
        model = remember {
          val ports = FakePorts(scope).apply {
            onPicture = { photo, _ ->
              val color = FakePorts.COLORS[(photo.id.low % FakePorts.COLORS.size).toInt()]
              if (photo.id.low % 2 == 0L) picture(300, 400, color, lower = 0x30343A) else picture(400, 300, color, lower = 0x30343A)
            }
          }
          val items = photos(from).mapIndexed { index, photo -> if (index in clips) photo.copy(seconds = 20.0) else photo }
          FilmModel(ports, FilmShelf(FakeFilms(), MutableStateFlow(clips.isNotEmpty())), Route.Film(items, title), ports.music, EmptyCoroutineContext)
        }
        FilmPage(model, {}, {})
      }
    }
    compose.waitForIdle()
    compose.runOnIdle { model.set() }
    capture(name)
  }

  private val films = listOf(
    MadeFilm(id(1), "Iceland in June", MadeFilm.Stage.Making), MadeFilm(id(2), "Ben", MadeFilm.Stage.Ready(id(9))), MadeFilm(id(3), "", MadeFilm.Stage.Failed),
  )

  @Test fun `create`() = create("create")
  @Test fun `create where films are made`() = create("create-films", "beach", made = films)
  @Test fun `film`() = film("film", title = "Iceland in June")
  @Test fun `film with music in the dark, two photos left out`() = film("film-dark", dark = true) {
    (ports.music() as FakeMusic).chosen = Neon
    toggle(id(1))
    toggle(id(3))
    paceTo(Film.Pace.Slow)
  }
  @Test fun `film that stands, in large letters`() = film("film-portrait-font-200", fontScale = 2f, title = "Iceland") { shapeTo(Film.Shape.Portrait) }
  @Test fun `film from the right`() = film("film-rtl", language = "ar") { shapeTo(Film.Shape.Square) }
  @Test fun `film on a phone that lies`() = film("film-lying", size = PhoneLying)
  @Test fun `film on a tablet, of a tall photo, being made`() = film("film-tablet", size = Tablet, title = "Iceland", from = 2..9) { make() }
  @Test fun `film with a video`() = film("film-video", from = 1..4, clips = setOf(1)) { clipTo(id(2), Film.ClipChoice(5.0, 2)) }
  @Test fun `film with videos in the dark, in large letters, too long`() = film("film-videos-dark-font-200", dark = true, fontScale = 2f, from = 1..9, clips = (0..8).toSet()) {
    paceTo(Film.Pace.Slow)
    for (number in 1..9) clipTo(id(number), Film.ClipChoice(0.0, 8))
    for (number in 1..9) clipTo(id(number), Film.ClipChoice(0.0, 4))
    heardTo(false)
  }
  @Test fun `film with videos from the right`() = film("film-videos-rtl", language = "ar", from = 1..4, clips = setOf(0, 1)) { clipTo(id(1), Film.ClipChoice(5.0, 2)) }
  @Test fun `film with videos on a tablet`() = film("film-videos-tablet", size = Tablet, from = 1..5, clips = setOf(0, 1)) { clipTo(id(2), Film.ClipChoice(5.0, 2)) }
  @Test fun `film with a video on a phone that lies`() = film("film-video-lying", size = PhoneLying, from = 1..4, clips = setOf(0))
  @Test fun `create in the dark, with what was found`() = create("create-found-dark", "beach", dark = true)
  @Test fun `create, which Ben`() = create("create-which", "Ben")
  @Test fun `create without the server, in large letters`() = create("create-offline-font-200", "away", fontScale = 2f)
  @Test fun `create from the right`() = create("create-rtl", "beach", language = "ar")
  @Test fun `create on a tablet`() = create("create-tablet", "beach", size = Tablet)
  @Test fun `collage`() = collage("collage", title = "Iceland")
  @Test fun `collage of prints in the dark, one selected`() = collage("collage-prints-dark", dark = true) { it.withLayout(CollageLayout.Prints).let { maker -> maker.with(maker.design.copy(background = 0xBCD7E6)) }.select(1) }
  @Test fun `collage of portholes from the right`() = collage("collage-portholes-rtl", language = "ar") { it.withLayout(CollageLayout.Portholes) }
  @Test fun `collage of a photo booth, in large letters`() = collage("collage-booth-font-200", fontScale = 2f) { it.withLayout(CollageLayout.Booth) }
  @Test fun `collage on a phone that lies`() = collage("collage-lying", size = PhoneLying)
  @Test fun `collage on a tablet`() = collage("collage-tablet", size = Tablet, title = "Iceland")
}
