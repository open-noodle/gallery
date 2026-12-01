package de.opennoodle.gallery.ui.timeline.overview

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.ui.design.shell.Grouping
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Years and Months as they look. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()
  private val stage = Stage(months(2025, 2016) { year, month -> if (year == 2023 && month in 4..5) 0 else 1 + (year * 11 + month * 17) % 90 })
  private val phone = DpSize(411.dp, 900.dp)
  private val lying = DpSize(900.dp, 411.dp)
  private val tablet = DpSize(800.dp, 1280.dp)

  @OptIn(ExperimentalRoborazziApi::class)
  private fun show(name: String, grouping: Grouping, size: DpSize = phone, dark: Boolean = false, language: String = "en", fontScale: Float = 1f, then: (CardsView) -> Unit = {}) {
    stage.size = size
    stage.dark = dark
    stage.language = language
    stage.fontScale = fontScale
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    compose.runOnIdle { stage.state.choose(grouping) }
    compose.waitForIdle()
    val view = if (grouping == Grouping.Years) stage.state.years!! else stage.state.months!!
    var time = 100_000L
    compose.runOnIdle {
      view.clock = { time }
      stage.clock { time }
      then(view)
    }
    // Everything has come and nothing fades any more.
    val canvas = Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888))
    repeat(80) {
      time += 60
      compose.runOnIdle { view.draw(canvas) }
    }
    compose.runOnIdle { view.invalidate() }
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/overview/$name.png", RoborazziOptions(compareOptions = compare))
  }

  @Test fun years() = show("years", Grouping.Years)
  @Test fun yearsDark() = show("years-dark", Grouping.Years, dark = true)
  @Test fun yearsRightToLeft() = show("years-rtl", Grouping.Years, language = "ar")
  @Test fun yearsLargestFont() = show("years-font-200", Grouping.Years, fontScale = 2f, language = "de")
  @Test fun yearsTwo() = show("years-two", Grouping.Years) { it.stepColumns(1) }
  @Test fun yearsLying() = show("years-lying", Grouping.Years, lying)
  @Test fun yearsTablet() = show("years-tablet", Grouping.Years, tablet)
  @Test fun yearsTabletLying() = show("years-tablet-lying", Grouping.Years, DpSize(tablet.height, tablet.width))

  @Test fun months() = show("months", Grouping.Months)
  @Test fun monthsDark() = show("months-dark", Grouping.Months, dark = true)
  @Test fun monthsRightToLeft() = show("months-rtl", Grouping.Months, language = "ar")
  @Test fun monthsLargestFont() = show("months-font-200", Grouping.Months, fontScale = 2f, language = "de")
  @Test fun monthsTwo() = show("months-two", Grouping.Months) { it.stepColumns(1) }
  @Test fun monthsTwoLargestFont() = show("months-two-font-200", Grouping.Months, fontScale = 2f, language = "de") { it.stepColumns(1) }
  @Test fun monthsLying() = show("months-lying", Grouping.Months, lying)
  @Test fun monthsTablet() = show("months-tablet", Grouping.Months, tablet)

  @Test fun monthsDays() {
    stage.snapshot = listOf(intArrayOf(day(2025, 3, 20), day(2025, 3, 20), day(2025, 3, 19), day(2025, 3, 4), day(2025, 2, 11)).filterIndexed { k, _ -> k in listOf(0, 3, 4) }.toIntArray())
    show("months-days", Grouping.Months, DpSize(1280.dp, 800.dp))
  }

  @Test fun monthsDaysRightToLeft() {
    stage.snapshot = listOf(intArrayOf(day(2025, 3, 20), day(2025, 3, 4), day(2025, 2, 11)))
    show("months-days-rtl", Grouping.Months, DpSize(1280.dp, 800.dp), language = "ar")
  }

  @Test fun monthsOffline() {
    stage.months.serving = Serving.Failing
    show("months-offline", Grouping.Months)
  }

  @Test fun yearsOffline() {
    stage.years.serving = Serving.Nothing
    show("years-loading-pictures", Grouping.Years)
  }

  @Test fun yearsUnknown() {
    stage.snapshot = null
    show("years-skeleton", Grouping.Years)
  }

  @Test fun monthsUnknown() {
    stage.snapshot = null
    show("months-skeleton", Grouping.Months, dark = true)
  }

  @Test fun scrubbing() = show("months-scrubbing", Grouping.Months) {
    it.scrubTo(.4f)
    it.scrubber.start(it.scrubber.handleY)
  }

  @Test fun scrubbingRightToLeft() = show("months-scrubbing-rtl", Grouping.Months, language = "ar") {
    it.scrubTo(.4f)
    it.scrubber.start(it.scrubber.handleY)
  }
}
