package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest
import androidx.glance.appwidget.testing.unit.assertHasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.assertHasText
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasText
import androidx.glance.testing.unit.hasTextEqualTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.feature.widget.CleanupData.DAY
import de.opennoodle.gallery.feature.widget.CleanupData.NOW
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.TimeZone

/** What the Cleanup widget says and where a tap goes, at each size; when its numbers say their age. */
@RunWith(AndroidJUnit4::class)
class CleanupContentTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val strings = StringsLoader(context)

  private val small = DpSize(110.dp, 110.dp)
  private val medium = DpSize(330.dp, 150.dp)

  @Before
  fun zone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

  private fun linkOf(link: String?) = Intent("open ${link ?: "app"}")

  private fun cleanup(size: DpSize, shown: ShelfCleanup? = CleanupData.full, now: Long = NOW, language: String = "en", test: GlanceAppWidgetUnitTest.() -> Unit) =
    runGlanceAppWidgetUnitTest {
      setContext(context)
      setAppWidgetSize(size)
      provideComposable {
        val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
        CleanupContent(CleanupData.plan(family, shown, now), strings.load(AppLocale(language)), widgetColors(ColorPreset.Indigo), now, CleanupData.pictures()) {
          actionStartActivity(linkOf(it))
        }
      }
      test()
    }

  @Test
  fun `small, the bytes you could free and Review, which opens Cleanup as the widget does`() = cleanup(small) {
    onNode(hasTestTag("bytes")).assertHasText("1.8 GiB")
    onNode(hasTestTag("title")).assertHasText("you could free")
    onAllNodes(hasTextEqualTo("Review")).assertCountEquals(1)
    onNode(hasTestTag("action")).assertHasStartActivityClickAction(linkOf("cleanup"))
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(linkOf("cleanup"))
    onAllNodes(hasTestTag("row")).assertCountEquals(0)
    onAllNodes(hasTestTag("stale")).assertCountEquals(0)
  }

  @Test
  fun `medium, the total to free and the three largest queues, each with its picture or icon, name and count, each opening Cleanup on its queue`() = cleanup(medium) {
    onNode(hasTestTag("title")).assertHasText("1.8 GiB to free")
    onAllNodes(hasTestTag("row")).assertCountEquals(3)
    val rows = listOf("space_hogs" to listOf("Space hogs", "6 files"), "duplicates" to listOf("Duplicates", "12 groups"), "bursts" to listOf("Bursts & series", "up to 14"))
    rows.forEachIndexed { index, (queue, words) ->
      onAllNodes(hasTestTag("row"))[index].assertHasStartActivityClickAction(linkOf("cleanup?queue=$queue"))
      words.forEach { onAllNodes(hasTextEqualTo(it)).assertCountEquals(1) }
    }
    onAllNodes(hasTestTag("picture")).assertCountEquals(1)
    onAllNodes(hasTestTag("icon")).assertCountEquals(2)
    onAllNodes(hasTestTag("action")).assertCountEquals(0)
  }

  @Test
  fun `medium, a queue without a count text says its number, and an analysed one so far`() = cleanup(
    medium,
    ShelfCleanup(CleanupData.FETCHED, 188_743_680, listOf(ShelfCleanupQueue("screenshots", 52, 83_886_080, analysing = true), ShelfCleanupQueue("blurry", 38, 104_857_600))),
  ) {
    onAllNodes(hasTextEqualTo("38")).assertCountEquals(1)
    onAllNodes(hasTextEqualTo("52 so far")).assertCountEquals(1)
  }

  @Test
  fun `nothing to free says so at both sizes, with no Review and no rows`() {
    for (size in listOf(small, medium)) {
      cleanup(size, CleanupData.nothing) {
        onNode(hasTestTag("title")).assertHasText("Nothing to free up")
        onAllNodes(hasTestTag("action")).assertCountEquals(0)
        onAllNodes(hasTestTag("row")).assertCountEquals(0)
      }
    }
  }

  @Test
  fun `a day old the numbers stand alone, a moment more they say the day they were fetched`() {
    // Sunday 13 December, 09:00 UTC.
    val fetched = CleanupData.full.copy(fetchedAt = NOW - 2 * DAY - 2 * 3_600_000)
    cleanup(small, fetched, now = fetched.fetchedAt + DAY) { onAllNodes(hasTestTag("stale")).assertCountEquals(0) }
    cleanup(small, fetched, now = fetched.fetchedAt + DAY + 1) { onNode(hasTestTag("stale")).assertHasText("as of yesterday") }
    cleanup(medium, fetched) { onNode(hasTestTag("stale")).assertHasText("as of Sunday") }
  }

  @Test
  fun `a server without cleanup, and a shelf the app has not written for it, say so`() {
    cleanup(small, CleanupData.full.copy(supported = false, queues = emptyList(), bytes = 0)) {
      onNode(hasTestTag("message")).assertHasText("Cleanup isn't available on this server")
    }
    cleanup(medium, null) { onNode(hasTestTag("message")).assertHasText("Open the app to see what you could free") }
  }

  @Test
  fun `in the viewer's language`() = cleanup(medium, language = "de") {
    onAllNodes(hasText("Duplikate")).assertCountEquals(1)
  }

  @Test
  fun `sizes as the Cleanup screen says them`() {
    assertEquals(listOf("512 B", "1.0 KiB", "1.8 GiB", "12 MiB"), listOf(512L, 1024L, 1_949_093_069L, 12_582_912L).map { size(it, Locale.ENGLISH) })
  }
}
