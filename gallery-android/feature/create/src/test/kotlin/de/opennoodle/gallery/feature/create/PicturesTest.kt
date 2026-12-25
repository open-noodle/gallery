package de.opennoodle.gallery.feature.create

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.DpSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.create.CollageFont
import de.opennoodle.gallery.core.model.create.CollageLayout
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CollagePoint
import de.opennoodle.gallery.core.model.create.CollageTitlePlace
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.core.model.create.DescribedKind
import de.opennoodle.gallery.core.model.create.DescribedPart
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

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

  private fun create(name: String, text: String = "", size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en") {
    lateinit var model: CreateModel
    compose.setContent {
      Window(size, dark, fontScale, language) {
        val scope = rememberCoroutineScope()
        val ports = remember {
          FakePorts(scope).apply {
            answers["beach"] = Result.success(beach)
            answers["Ben"] = Result.success(Described("", listOf(DescribedPart(DescribedKind.Person, "Ben", "Ben", isUsed = false, options = listOf("Ben Meyer", "Ben Roth"))), emptyList()))
            answers["away"] = Result.failure(AppException(AppError.Offline))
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

  @Test fun `create`() = create("create")
  @Test fun `create in the dark, with what was found`() = create("create-found-dark", "beach", dark = true)
  @Test fun `create, which Ben`() = create("create-which", "Ben")
  @Test fun `create without the server, in large letters`() = create("create-offline-font-200", "away", fontScale = 2f)
  @Test fun `create from the right`() = create("create-rtl", "beach", language = "ar")
  @Test fun `create on a tablet`() = create("create-tablet", "beach", size = Tablet)
  @Test fun `collage`() = collage("collage", title = "Iceland")
  @Test fun `collage of prints in the dark, one selected`() = collage("collage-prints-dark", dark = true) { it.withLayout(CollageLayout.Prints).let { maker -> maker.with(maker.design.copy(background = 0xBCD7E6)) }.select(1) }
  @Test fun `collage of portholes from the right`() = collage("collage-portholes-rtl", language = "ar") { it.withLayout(CollageLayout.Portholes) }
  @Test fun `collage of a photo booth, in large letters`() = collage("collage-booth-font-200", fontScale = 2f) { it.withLayout(CollageLayout.Booth) }
  @Test fun `collage with its title on the photos, in any color`() {
    collage("collage-title-free", title = "Iceland") {
      val maker = it.withLayout(CollageLayout.Slanted)
      maker.with(maker.design.copy(titleSize = 150.0, titleFont = CollageFont.Hand)).moveTitle(CollagePoint(.5, .2))
    }
    compose.onNodeWithTag("collage-color-any").performSemanticsAction(SemanticsActions.OnClick)
    compose.onNodeWithTag("collage-color-brightness").performScrollTo()
    capture("collage-title-color")
  }
  @Test fun `collage with bubbles and a title above, in the dark from the right`() = collage("collage-bubbles-dark-rtl", dark = true, language = "ar", title = "Iceland") {
    val maker = it.withLayout(CollageLayout.Bubbles)
    maker.with(maker.design.copy(background = 0x18191C, titlePlace = CollageTitlePlace.Above, titleSize = 100.0, titleFont = CollageFont.Serif))
  }
  @Test fun `collage on a phone that lies`() = collage("collage-lying", size = PhoneLying)
  @Test fun `collage on a tablet`() = collage("collage-tablet", size = Tablet, title = "Iceland")
}
