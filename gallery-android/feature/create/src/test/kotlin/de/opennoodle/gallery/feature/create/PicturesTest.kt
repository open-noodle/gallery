package de.opennoodle.gallery.feature.create

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.DpSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.CollageLayout
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.Creation
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationOften
import de.opennoodle.gallery.core.model.create.CreationPhoto
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.CreationRecipe
import de.opennoodle.gallery.core.model.create.CreationRule
import de.opennoodle.gallery.core.model.create.CreationWhen
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.core.model.create.DescribedKind
import de.opennoodle.gallery.core.model.create.DescribedPart
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.model.create.MadeFilm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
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

  private val pets = CreationRule(id(7), CreationRecipe(CreationWhen.Pet), "Rex and the garden", CreationOften.Month)
  private val rules = listOf(
    CreationRule(id(1), CreationRecipe(CreationWhen.Trip), fixedKey = "trip_collage"),
    CreationRule(id(2), CreationRecipe(CreationWhen.Words, words = "sunset", make = CreationMake.Styled, look = CreationLook.Golden), fixedKey = "golden_hour", isOn = false),
    pets,
  )

  private fun creation(number: Int, make: CreationMake, look: CreationLook, photos: Int, rule: CreationRule = rules[0]) =
    Creation(id(number), rule, CreationWhen.Trip, CreationPicture(make, look, List(photos) { CreationPhoto(id(number + it), 2021 + it) }, "Lisbon"))

  private fun suggestedFilm() = Creation(
    id(54), CreationRule(id(3), CreationRecipe(CreationWhen.Trip, make = CreationMake.Film), fixedKey = "trip_film"), CreationWhen.Trip,
    CreationPicture(CreationMake.Film, CreationLook.None, List(8) { CreationPhoto(id(54 + it), 2026, width = 400, height = 300) }, "Lisbon"),
  )

  /** [act] once they are drawn. */
  private fun creations(
    name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", count: Int = 4, set: FakeCreations.() -> Unit = {}, act: (CreationsModel) -> Unit = {},
  ) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val ports = FakeCreations(scope).apply {
      ruleList = rules
      list = listOf(
        creation(10, CreationMake.Collage, CreationLook.None, 4), creation(21, CreationMake.Styled, CreationLook.Golden, 1, pets),
        creation(32, CreationMake.ThenAndNow, CreationLook.None, 2), creation(43, CreationMake.Strip, CreationLook.Noir, 4),
      ).take(count)
      set()
    }
    val model = CreationsModel(ports)
    runBlocking {
      model.load()
      model.drawAll()
    }
    compose.setContent { Window(size, dark, fontScale, language) { CreationsPage(model, null, {}, {}) } }
    compose.waitForIdle()
    act(model)
    capture(name)
    scope.cancel()
  }

  private fun settled(model: CreationsModel, at: Int, state: (CreationsModel.State) -> Boolean) = compose.waitUntil(20_000) { state(model.items[at].state) }

  private fun rules(name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", set: FakeCreations.() -> Unit = {}, act: () -> Unit = {}) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val ports = FakeCreations(scope).apply {
      ruleList = rules
      persons = listOf("Ada", "Ben Roth", "Rex", "", "Clara", "Mia").mapIndexed { k, name -> Person(PersonRef(id(k)), name, isPet = name == "Rex") }
      set()
    }
    compose.setContent { Window(size, dark, fontScale, language) { RulesPage(ports) {} } }
    compose.waitForIdle()
    act()
    capture(name)
    scope.cancel()
  }

  private fun tap(tag: String) {
    compose.onNodeWithTag(tag).performScrollTo().performClick()
    compose.waitForIdle()
  }

  @Test fun `creations`() = creations("creations")
  @Test fun `creations from the right in the dark, one saved`() = creations("creations-saved-dark-rtl", dark = true, language = "ar") { model ->
    model.save(model.items[0].id)
    settled(model, 0) { it is CreationsModel.State.Saved && it.photo != null }
  }
  @Test fun `a creation that is not for me, in large letters`() = creations("creations-dismissed-font-200", fontScale = 2f, count = 1) { model ->
    model.dismiss(model.items[0].id)
    settled(model, 0) { it == CreationsModel.State.Dismissed }
    compose.onNodeWithTag("creations-list").performScrollToNode(hasTestTag("creation-just-this"))
  }
  @Test fun `creations on a tablet`() = creations("creations-tablet", size = Tablet)
  @Test fun `a suggested film`() = creations("creations-film", set = { list = listOf(suggestedFilm(), creation(43, CreationMake.Strip, CreationLook.Noir, 4)) })
  @Test fun `a suggested film from the right in the dark, in large letters`() =
    creations("creations-film-dark-rtl-font-200", dark = true, language = "ar", fontScale = 2f, set = { list = listOf(suggestedFilm()) })
  @Test fun `a film that is being made`() = creations("creations-filmed", set = { list = listOf(suggestedFilm()) }) { model ->
    model.filmed(model.items[0].id)
    settled(model, 0) { it == CreationsModel.State.Filmed }
  }
  @Test fun `no creations`() = creations("creations-empty", count = 0)
  @Test fun `rules`() = rules("creation-rules")
  @Test fun `rules without memories, in large letters`() = rules("creation-rules-off-font-200", fontScale = 2f, language = "de", set = { hasMemories.value = false })
  @Test fun `rules from the right in the dark`() = rules("creation-rules-dark-rtl", dark = true, language = "ar")
  @Test fun `a rule with its preview`() = rules("creation-rule-preview") {
    tap("creation-rule:${id(7)}")
    drawn()
    compose.onNodeWithTag("creation-rule-save").performScrollTo()
  }
  @Test fun `a new rule on a tablet`() = rules("creation-rule-tablet-dark", size = Tablet, dark = true) {
    tap("creation-rule-new")
    drawn()
  }
  @Test fun `the people of a rule`() = rules("creation-rule-people") {
    tap("creation-rule-new")
    tap("creation-rule-when")
    compose.onNodeWithTag("choice:person").performClick()
    compose.waitForIdle()
    tap("creation-rule-person")
  }

  /** The preview is drawn on another thread. */
  private fun drawn() {
    compose.onNodeWithTag("creation-rule-preview").performScrollTo()
    compose.waitUntil(20_000) {
      Thread.sleep(500)
      compose.onAllNodes(isIndeterminate()).fetchSemanticsNodes().isEmpty()
    }
    compose.waitForIdle()
  }

  private fun isIndeterminate() = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)
}
