package de.opennoodle.gallery.feature.editor

import android.content.pm.ApplicationInfo
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustSupport
import de.opennoodle.gallery.core.rest.editor.Amount
import de.opennoodle.gallery.core.rest.editor.AppliedLook
import de.opennoodle.gallery.core.rest.editor.CropBox
import de.opennoodle.gallery.core.rest.editor.CropGuide
import de.opennoodle.gallery.core.rest.editor.CropGuideChoice
import de.opennoodle.gallery.core.rest.editor.CropRatio
import de.opennoodle.gallery.core.rest.editor.EditAction
import de.opennoodle.gallery.core.rest.editor.EditDraft
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.core.rest.editor.LensId
import de.opennoodle.gallery.core.rest.editor.Look
import de.opennoodle.gallery.core.rest.editor.MarkupFont
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupRead
import de.opennoodle.gallery.core.rest.editor.PhotoSize
import de.opennoodle.gallery.core.rest.editor.Portrait
import de.opennoodle.gallery.core.rest.editor.PortraitLight
import de.opennoodle.gallery.core.rest.editor.Trim
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.editing.LocalDrawing
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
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

  /** One of everything on a photo that is turned, and a server that keeps it. */
  private val drawing = listOf(
    MarkupMark(MarkupKind.Highlighter, listOf(.1, .3, .5, .3), "#ffd23f", width = 50.0, opacity = 45.0),
    MarkupMark(MarkupKind.Pen, listOf(.1, .8, .2, .7, .3, .8, .4, .7), "#ffffff", width = 12.0), MarkupMark(MarkupKind.Arrow, listOf(.55, .85, .8, .6), "#1d7afc", width = 12.0),
    MarkupMark(MarkupKind.Bubble, listOf(.6, .1, .92, .4), "#000000", width = 6.0), MarkupMark(MarkupKind.Magnifier, listOf(.5, .5, .62, .5), "#ffffff"),
    MarkupMark(MarkupKind.Text, listOf(.3, .5), "#ffffff", width = 70.0, text = "Anna", font = MarkupFont.Round, filled = false),
  )

  private fun drawn(marks: List<MarkupMark> = drawing, edits: List<EditAction> = emptyList(), adjust: Adjust = Adjust.Neutral) =
    FakePorts(FakeCalls(edits = edits, adjust = adjust, support = AdjustSupport(looks = true, straighten = true, portrait = true), drawing = MarkupRead(marks))).apply { makesDepth = true }

  /** Tabs and chips lie in rows of their own. */
  private fun press(tag: String) {
    compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
    compose.waitForIdle()
  }

  private fun drawing(stage: EditorStage, add: MarkupKind? = null) {
    stage.sampled()
    press("tool-Markup")
    if (add != null) {
      press("markup-add")
      press("markup-add-${add.name}")
    }
    compose.mainClock.advanceTimeBy(1_000)
  }

  @Test fun markup() = picture("markup", ports = drawn()) { drawing(it) }
  @Test fun markupText() = picture("markup-text", language = "de", ports = drawn(emptyList())) { drawing(it, MarkupKind.Text) }
  @Test fun markupRightToLeft() = picture("markup-rtl", language = "ar", ports = drawn()) { drawing(it, MarkupKind.Star) }
  @Test fun markupLargestFont() = picture("markup-font-200", fontScale = 2f, language = "de", ports = drawn()) { drawing(it) }
  @Test fun markupTablet() = picture("markup-tablet", Tablet, ports = drawn(edits = listOf(EditAction.Mirror(true)), adjust = Adjust(warmth = 40.0, straighten = 8.0))) { drawing(it, MarkupKind.Box) }
  @Test fun markupLying() = picture("markup-lying", DpSize(915.dp, 412.dp), ports = drawn()) { drawing(it) }
  @Test fun markupTurned() = picture("markup-turned", ports = drawn(edits = listOf(EditAction.Rotate(90)))) { drawing(it, MarkupKind.Arrow) }
  @Test fun markupSignature() = picture("markup-signature", ports = drawn()) {
    drawing(it, MarkupKind.Signature)
    compose.onNodeWithTag("signature-pad").performTouchInput {
      down(percentOffset(.2f, .3f))
      for (i in 1..30) moveTo(percentOffset(.2f + i * .02f, .5f + .25f * kotlin.math.sin(i * .7f)))
      up()
    }
  }
  @Test fun markupSticker() = picture("markup-sticker", ports = drawn()) {
    drawing(it)
    compose.runOnIdle { it.opened!!.desk.add("🐶") }
  }
  @Test fun markupInAnyColor() = picture("markup-color", ports = drawn()) { drawing(it); press("markup-color-any") }
  @Test fun markupUnderACrop() = picture("markup-crop", ports = drawn(edits = listOf(EditAction.Crop(40, 30, 300, 220)))) { it.sampled(); press("tool-Crop") }

  private val coloured = Adjust(exposure = 12.0, warmth = 30.0)
  private fun toneful() = newest(coloured).apply { taken = { landscape() } }
  private fun toned(stage: EditorStage) {
    stage.sampled()
    press("tool-Adjust")
    press("tones")
  }

  @Test fun histogram() = picture("histogram", ports = toneful()) { toned(it) }
  @Test fun histogramWithoutRed() = picture("histogram-no-red", language = "de", ports = toneful()) { toned(it); press("channel-Red") }
  @Test fun histogramRightToLeft() = picture("histogram-rtl", language = "ar", ports = toneful()) { toned(it) }
  @Test fun histogramLargestFont() = picture("histogram-font-200", fontScale = 2f, language = "de", ports = toneful()) { toned(it) }
  @Test fun histogramSmallPhone() = picture("histogram-small", DpSize(360.dp, 740.dp), language = "de", ports = toneful()) { toned(it) }
  @Test fun histogramLying() = picture("histogram-lying", DpSize(915.dp, 412.dp), ports = toneful()) { toned(it) }
  @Test fun histogramTablet() = picture("histogram-tablet", Tablet, ports = toneful()) { toned(it); compose.runOnIdle { it.opened!!.toneView = ToneView.Separate } }

  /** A sheet is a window of its own, of the size of the screen, and has to be set up like one. */
  @OptIn(ExperimentalRoborazziApi::class)
  private fun sheet(name: String, font: Float = 1f, ports: FakePorts = drawn(emptyList()), show: (EditorStage) -> Unit) {
    RuntimeEnvironment.setFontScale(font)
    val direction = if ("ldrtl" in RuntimeEnvironment.getQualifiers()) LayoutDirection.Rtl else LayoutDirection.Ltr
    val stage = EditorStage(scope, ports)
    stage.open(PHOTO, EditTools(transforms = true, adjust = true))
    compose.setContent {
      // As in the app's manifest, which a test of one module does not have.
      LocalContext.current.applicationInfo.run { flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL }
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(
          LocalLayoutDirection provides direction, LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current),
          LocalDrawing provides Dispatchers.Unconfined,
        ) {
          GalleryTheme { EditorOverlay(stage, {}) }
        }
      }
    }
    stage.sampled()
    show(stage)
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    captureScreenRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private fun history(name: String, font: Float = 1f) = sheet(name, font) { stage ->
    val session = stage.opened!!.session
    fun step(by: (EditDraft) -> EditDraft) = session.change(by((session.state.value as EditorState.Ready).draft))
    compose.runOnIdle {
      step { it.looking(AppliedLook(Look.Golden, 80.0)) }
      step { it.turned(1) }
      step { it.straightened(1.5) }
      step { it.coloured(it.adjust.with(Amount.Shadows, 24.0)) }
      step { it.copy(ratio = CropRatio.Square, transform = it.transform.copy(crop = CropBox(.125, 0.0, .875, 1.0))) }
      stage.opened!!.desk.add("🐶")
      session.undo()
    }
    press("history")
  }

  @Test @Config(qualifiers = "w412dp-h915dp-mdpi") fun steps() = history("history")
  @Test @Config(qualifiers = "de-w412dp-h915dp-night-mdpi") fun stepsLargestFont() = history("history-font-200", font = 2f)
  @Test @Config(qualifiers = "ar-ldrtl-w412dp-h915dp-mdpi") fun stepsRightToLeft() = history("history-rtl")

  private fun ownStickers(name: String, font: Float = 1f, stickers: FakeStickers = FakeStickers("one", "two", "three"), isEditing: Boolean = false) =
    sheet(name, font, drawn(emptyList()).apply { own = stickers }) {
      press("tool-Markup")
      press("markup-stickers")
      if (isEditing) press("own-stickers-edit")
    }

  @Test @Config(qualifiers = "w412dp-h915dp-mdpi") fun ownStickers() = ownStickers("stickers-own")
  @Test @Config(qualifiers = "w412dp-h915dp-mdpi") fun noOwnStickers() = ownStickers("stickers-own-none", stickers = FakeStickers())
  @Test @Config(qualifiers = "de-w412dp-h915dp-night-mdpi") fun ownStickersLargestFont() = ownStickers("stickers-own-font-200", font = 2f, isEditing = true)
  @Test @Config(qualifiers = "ar-ldrtl-w412dp-h915dp-mdpi") fun ownStickersRightToLeft() = ownStickers("stickers-own-rtl")

  /** A server that found [eyes] on the face that is the photo. */
  private fun faced(eyes: List<List<Double>> = listOf(EYES), edits: List<EditAction> = emptyList()) = FakePorts(
    FakeCalls(PhotoSize(800, 600), edits, support = AdjustSupport(looks = true, straighten = true, portrait = true), drawing = MarkupRead(), eyes = eyes),
  ).apply {
    makesDepth = true
    taken = { face() }
  }

  private fun wearing(stage: EditorStage, lens: LensId? = null) {
    stage.sampled()
    press("tool-Lenses")
    if (lens != null) press("lens-${lens.name}")
    compose.mainClock.advanceTimeBy(1_000)
  }

  @Test fun lenses() = picture("lenses", ports = faced()) { wearing(it, LensId.FlowerCrown) }
  @Test fun lensesRightToLeft() = picture("lenses-rtl", language = "ar", ports = faced()) { wearing(it, LensId.HeartHalo) }
  @Test fun lensesLargestFont() = picture("lenses-font-200", fontScale = 2f, language = "de", ports = faced()) { wearing(it, LensId.Cat) }
  @Test fun lensesTablet() = picture("lenses-tablet", Tablet, ports = faced()) { wearing(it, LensId.Retro) }
  @Test fun lensesLying() = picture("lenses-lying", DpSize(915.dp, 412.dp), ports = faced()) { wearing(it, LensId.BigMouth) }
  @Test fun lensesWithWords() = picture("lenses-time", language = "de", ports = faced()) { wearing(it, LensId.Time) }
  @Test fun lensesByHand() = picture("lenses-by-hand", ports = faced(emptyList())) { wearing(it, LensId.Blinds) }
  @Test fun lensesNoFace() = picture("lenses-no-face", ports = faced(emptyList())) { wearing(it) }
  @Test fun lensesTurned() = picture("lenses-turned", ports = faced(edits = listOf(EditAction.Rotate(90)))) { wearing(it, LensId.Santa) }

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
