package de.opennoodle.gallery.feature.create

import android.content.pm.ApplicationInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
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
import de.opennoodle.gallery.core.rest.editor.Look
import de.opennoodle.gallery.core.rest.editor.MarkupFont
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.editing.LocalDrawing
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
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

  private fun open(tab: CollageModel.Tab) = compose.onNodeWithTag("collage-tab-${tab.name}").performSemanticsAction(SemanticsActions.OnClick)
  private fun press(tag: String) = compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)

  private fun looks(name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en") {
    compose.setContent { Window(size, dark, fontScale, language) { Maker("Iceland") { it.select(1) } } }
    open(CollageModel.Tab.Looks)
    press("look-Noir")
    capture(name)
  }

  private fun drawn(name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", act: () -> Unit = {}) {
    lateinit var model: CollageModel
    compose.setContent {
      Window(size, dark, fontScale, language) {
        val scope = rememberCoroutineScope()
        model = remember { CollageModel(FakePorts(scope), CollageMaker.of(photos(1..9), 4, "Iceland")!!) }
        CollagePage(model) {}
      }
    }
    compose.runOnIdle {
      model.look = CollageLook(Look.Soft)
      model.open(CollageModel.Tab.Markup)
      model.drawing.change {
        it.copy(
          marks = listOf(
            MarkupMark(MarkupKind.Highlighter, listOf(.2, .93, .8, .93), "#ffd23f", width = 50.0, opacity = 45.0),
            MarkupMark(MarkupKind.Arrow, listOf(.15, .8, .4, .6), "#1d7afc", width = 12.0),
            MarkupMark(MarkupKind.Text, listOf(.7, .15), "#ffffff", width = 60.0, text = "Anna", font = MarkupFont.Round),
          ),
        )
      }
      model.drawing.add("🐶")
    }
    act()
    capture(name)
  }

  /** A sheet is a window of its own, of the size of the screen, and has to be set up like one. */
  @OptIn(ExperimentalRoborazziApi::class)
  private fun stickers(name: String, search: String? = null, font: Float = 1f) {
    RuntimeEnvironment.setFontScale(font)
    val direction = if ("ldrtl" in RuntimeEnvironment.getQualifiers()) LayoutDirection.Rtl else LayoutDirection.Ltr
    compose.setContent {
      // As in the app's manifest, which a test of one module does not have.
      LocalContext.current.applicationInfo.run { flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL }
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(
          LocalLayoutDirection provides direction, LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current),
          LocalDrawing provides Dispatchers.Unconfined,
        ) {
          GalleryTheme { Maker("Iceland") { it } }
        }
      }
    }
    open(CollageModel.Tab.Markup)
    press("markup-stickers")
    if (search != null) compose.onNodeWithTag("sticker-search").performTextInput(search)
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    captureScreenRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  @Test @Config(qualifiers = "w412dp-h915dp-mdpi") fun `stickers`() = stickers("stickers")
  @Test @Config(qualifiers = "de-w412dp-h915dp-night-mdpi") fun `stickers in the dark, in large letters`() = stickers("stickers-dark-font-200", font = 2f)
  @Test @Config(qualifiers = "ar-ldrtl-w412dp-h915dp-mdpi") fun `stickers that were searched for, from the right`() = stickers("stickers-search-rtl", "dog")
  @Test fun `looks of a collage, one photo without colours`() = looks("collage-looks")
  @Test fun `looks of a collage in the dark, from the right`() = looks("collage-looks-dark-rtl", dark = true, language = "ar")
  @Test fun `looks of a collage in large letters`() = looks("collage-looks-font-200", fontScale = 2f, language = "de")
  @Test fun `looks of a collage on a phone that lies`() = looks("collage-looks-lying", size = PhoneLying)
  @Test fun `drawing on a collage`() = drawn("collage-markup")
  @Test fun `drawing on a collage in the dark, from the right`() = drawn("collage-markup-dark-rtl", dark = true, language = "ar")
  @Test fun `drawing on a collage in large letters`() = drawn("collage-markup-font-200", fontScale = 2f, language = "de")
  @Test fun `drawing on a collage on a tablet`() = drawn("collage-markup-tablet", size = Tablet)
}
