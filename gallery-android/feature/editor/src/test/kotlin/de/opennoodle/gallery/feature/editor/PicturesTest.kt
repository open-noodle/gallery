package de.opennoodle.gallery.feature.editor

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustSupport
import de.opennoodle.gallery.core.rest.editor.CropGuide
import de.opennoodle.gallery.core.rest.editor.CropGuideChoice
import de.opennoodle.gallery.core.rest.editor.EditAction
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.core.rest.editor.Portrait
import de.opennoodle.gallery.core.rest.editor.PortraitLight
import de.opennoodle.gallery.core.rest.editor.Trim
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The editor in its states, light and dark, right to left, at twice the font, on a tablet and lying. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(
    name: String,
    size: DpSize = Phone,
    dark: Boolean = false,
    fontScale: Float = 1f,
    language: String = "en",
    tools: EditTools = EditTools(transforms = true, adjust = true),
    ports: FakePorts = FakePorts(),
    here: PhotoHere? = null,
    before: (EditorStage) -> Unit = {},
  ) {
    val stage = EditorStage(scope, ports)
    if (here == null) stage.open(PHOTO, tools) else stage.open(here)
    compose.setContent { Window(size, dark, fontScale, language) { EditorOverlay(stage, {}) } }
    compose.waitUntil(10_000) { stage.opened?.session?.state?.value.let { it is EditorState.Ready || it is EditorState.Failed } }
    compose.waitForIdle()
    before(stage)
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private fun edited() = FakePorts(FakeCalls(edits = listOf(EditAction.Crop(40, 30, 300, 220), EditAction.Rotate(90))))

  /** A server with looks and straightening. */
  private fun newest(adjust: Adjust = Adjust.Neutral, edits: List<EditAction> = emptyList(), guide: CropGuideChoice = CropGuideChoice()) =
    FakePorts(FakeCalls(edits = edits, adjust = adjust, support = AdjustSupport(looks = true, straighten = true))).apply { cropGuide = guide }

  private val stage = Portrait(focus = 80.0, light = PortraitLight.Stage, lightStrength = 100.0, lightX = .5, lightY = .4, lightSize = .3)

  /** A server that makes depth maps, and a photo with [portrait]. */
  private fun lit(portrait: Portrait, adjust: Adjust = Adjust.Neutral) =
    FakePorts(FakeCalls(adjust = adjust.copy(portrait = portrait), support = AdjustSupport(looks = true, straighten = true, portrait = true))).apply { makesDepth = true }

  /** Portrait is open, everything in it is drawn, and the photo is at full size again. */
  private fun portrayed(stage: EditorStage) {
    stage.sampled()
    tap("tool-Portrait")
    compose.waitUntil(10_000) { stage.opened!!.depth is Depth.Ready }
    compose.waitForIdle()
    compose.mainClock.advanceTimeBy(1_000)
  }

  private fun EditorStage.sampled() = compose.waitUntil(10_000) { opened?.samples != null }

  private fun tap(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performClick()

  @Test fun crop() = picture("crop", ports = edited())
  @Test fun cropDark() = picture("crop-dark", dark = true, ports = edited())
  @Test fun cropRightToLeft() = picture("crop-rtl", language = "ar", ports = edited())
  @Test fun cropLargestFont() = picture("crop-font-200", fontScale = 2f, language = "de", ports = edited())
  @Test fun cropTablet() = picture("crop-tablet", Tablet, ports = edited())
  @Test fun cropLying() = picture("crop-lying", DpSize(915.dp, 412.dp), ports = edited())
  @Test fun square() = picture("crop-square") { tap("ratio-Square") }
  @Test fun adjust() = picture("adjust", ports = FakePorts(FakeCalls(adjust = Adjust(30.0, 20.0, -60.0)))) { tap("tool-Adjust") }
  @Test fun adjustInvertedRightToLeft() = picture("adjust-invert-rtl", language = "ar", ports = FakePorts(FakeCalls(adjust = Adjust(invert = true)))) { tap("tool-Adjust") }
  @Test fun adjustLargestFont() = picture("adjust-font-200", fontScale = 2f, ports = FakePorts(FakeCalls(adjust = Adjust(exposure = -20.0)))) { tap("tool-Adjust") }
  @Test fun looks() = picture("looks", ports = newest()) { it.sampled(); compose.waitForIdle(); tap("look-Golden") }
  @Test fun looksRightToLeft() = picture("looks-rtl", language = "ar", ports = newest()) { it.sampled() }
  @Test fun looksLargestFont() = picture("looks-font-200", fontScale = 2f, language = "de", ports = newest()) { it.sampled(); compose.waitForIdle(); tap("look-Vivid") }
  @Test fun onlyHere() = picture("here", here = HERE) { it.sampled(); compose.waitForIdle(); tap("look-Golden") }
  @Test fun hereOfflineRightToLeft() = picture("here-offline-rtl", language = "ar", here = HERE.copy(isOnServer = true, isMotion = true)) { it.sampled() }
  @Test fun hereLargestFont() = picture("here-font-200", fontScale = 2f, language = "de", here = HERE) { it.sampled() }
  @Test fun looksTablet() = picture("looks-tablet", Tablet, ports = newest()) { it.sampled(); compose.waitForIdle(); tap("look-Film") }
  @Test fun everySlider() = picture("adjust-all", Tablet, ports = newest(Adjust(exposure = 12.0, warmth = 30.0, vignette = 60.0))) { it.sampled(); tap("tool-Adjust") }
  @Test fun straightened() = picture("crop-straightened", ports = newest(Adjust(straighten = 6.0), guide = CropGuideChoice(CropGuide.Spiral, 1))) { tap("tool-Crop") }
  @Test fun straightenedUnderAVignette() = picture("crop-straightened-vignette", ports = newest(Adjust(vignette = 80.0, straighten = -8.0), listOf(EditAction.Crop(40, 30, 300, 220)))) { tap("tool-Crop") }
  @Test fun portrait() = picture("portrait", ports = lit(Portrait(blur = 85.0, focus = 80.0, lightX = .5, lightY = .4, lightSize = .3))) { portrayed(it) }
  @Test fun portraitDepth() = picture("portrait-depth", ports = lit(Portrait.None)) { portrayed(it); tap("show-depth") }
  @Test fun portraitFailed() = picture("portrait-failed", ports = lit(Portrait.None).apply { depthFailing = AppError.Unreachable }) { tap("tool-Portrait") }
  @Test fun portraitRightToLeft() = picture("portrait-rtl", language = "ar", ports = lit(stage)) { portrayed(it) }
  @Test fun portraitLargestFont() = picture("portrait-font-200", fontScale = 2f, language = "de", ports = lit(stage)) { portrayed(it) }
  @Test fun portraitTablet() = picture("portrait-tablet", Tablet, ports = lit(stage.copy(blur = 60.0))) { portrayed(it) }
  @Test fun portraitStraightened() = picture("portrait-straightened", Tablet, ports = lit(stage, Adjust(warmth = 40.0, vignette = 50.0, straighten = 10.0))) { portrayed(it) }

  private val copying = EditTools(transforms = true, adjust = true, copies = true)
  @Test fun saveCopy() = picture("save-copy", tools = copying, ports = newest(edits = listOf(EditAction.Rotate(90)))) { it.sampled() }
  @Test fun saveCopyRightToLeft() = picture("save-copy-rtl", language = "ar", tools = copying, ports = newest()) { it.sampled() }
  @Test fun saveCopyLargestFont() = picture("save-copy-font-200", fontScale = 2f, language = "de", tools = copying, ports = newest()) { it.sampled() }

  @Test fun stockImmich() = picture("crop-stock", tools = EditTools(transforms = true))
  @Test fun trim() = picture("trim", tools = EditTools(trim = true), ports = FakePorts(FakeCalls(trim = Trim(500, 2_250, 4_000))))
  @Test fun trimRightToLeft() = picture("trim-rtl", language = "ar", tools = EditTools(trim = true), ports = FakePorts(FakeCalls(trim = Trim(500, 2_250, 4_000))))
  @Test fun needsServer() = picture("needs-server", ports = FakePorts(FakeCalls().apply { failing = AppError.Unreachable }).apply { online.value = false })
  @Test fun offlineWhileOpen() = picture("offline-while-open", ports = edited().also { ports -> ports.online.value = true }) { stage ->
    stage.opened!!.session.change((stage.opened!!.session.state.value as EditorState.Ready).draft.turned(1))
    (stage.ports as FakePorts).online.value = false
  }
  @Test fun newerEdits() = picture("newer-edits", ports = FakePorts(FakeCalls(edits = listOf(EditAction.Unknown("perspective")))))
  @Test fun discard() = picture("discard") { tap("rotate-right"); compose.waitForIdle(); tap("editor-close") }
}
