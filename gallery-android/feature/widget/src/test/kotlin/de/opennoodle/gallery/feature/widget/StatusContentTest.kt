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
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.feature.widget.StatusData.NOW
import de.opennoodle.gallery.feature.widget.StatusData.source
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.TimeZone

/** What the pulse and backup widgets say and where their taps go, at each size. */
@RunWith(AndroidJUnit4::class)
class StatusContentTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val strings = StringsLoader(context)
  private val colors = widgetColors(ColorPreset.Indigo)

  private val small = DpSize(110.dp, 110.dp)
  private val medium = DpSize(330.dp, 150.dp)
  private val large = DpSize(330.dp, 330.dp)

  @Before
  fun zone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

  private fun linkOf(link: String?) = Intent("open ${link ?: "app"}")

  private fun family(size: DpSize) = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())

  private fun pulse(source: WidgetSource, size: DpSize, language: String = "en", test: GlanceAppWidgetUnitTest.() -> Unit) = runGlanceAppWidgetUnitTest {
    setContext(context)
    setAppWidgetSize(size)
    provideComposable {
      PulseContent(StatusData.pulse(source, family(size)), strings.load(AppLocale(language)), colors, NOW, StatusData.pictures()) { actionStartActivity(linkOf(it)) }
    }
    test()
  }

  private fun backup(backup: ShelfBackup?, size: DpSize, test: GlanceAppWidgetUnitTest.() -> Unit) = runGlanceAppWidgetUnitTest {
    setContext(context)
    setAppWidgetSize(size)
    provideComposable {
      BackupContent(StatusData.backup(backup, family(size)), strings.load(AppLocale("en")), colors, NOW) { link, backUp ->
        // The click check compares intents without their extras: the action says which.
        actionStartActivity(if (backUp) Intent("back up now ${link ?: "app"}") else linkOf(link))
      }
    }
    test()
  }

  @Test
  fun `small, the Space by name, its count, new photos and who, and a tap opens it`() = pulse(StatusData.family.source, small) {
    onNode(hasTestTag("name")).assertHasText("Family")
    onNode(hasTestTag("count")).assertHasText("23")
    onNode(hasTestTag("caption")).assertHasText("new photos")
    onNode(hasContentDescription("Ana")).assertExists()
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(linkOf("space?id=${id(60)}"))
    onNode(hasTestTag("cell")).assertDoesNotExist()
  }

  @Test
  fun `medium, who and when, four photos each opening itself, the rest counted on the last`() = pulse(StatusData.family.source, medium) {
    onNode(hasTestTag("caption")).assertHasText("new from Ana")
    onNode(hasTestTag("detail")).assertHasText("Last added 2 hr. ago")
    onAllNodes(hasTestTag("cell")).assertCountEquals(4)
    onAllNodes(hasTestTag("cell"))[0].assertHasStartActivityClickAction(linkOf("asset?id=${id(10)}&in=space:${id(60)}"))
    onNode(hasTestTag("more")).assertHasText("+19")
  }

  @Test
  fun `nothing new, up to date over its cover, no count`() = pulse(StatusData.garden.source, small) {
    onNode(hasTestTag("cover")).assertExists()
    onNode(hasTestTag("caption")).assertHasText("Up to date")
    onNode(hasTestTag("count")).assertDoesNotExist()
  }

  @Test
  fun `a Space never opened is new to the viewer, not a count`() = pulse(StatusData.trip.source, small) {
    onNode(hasTestTag("caption")).assertHasText("New to you · 612 photos")
    onNode(hasTestTag("count")).assertDoesNotExist()
  }

  @Test
  fun `large, All Spaces, how many have new photos and a row each that opens its Space`() = pulse(WidgetSource.Spaces, large) {
    onNode(hasTestTag("title")).assertHasText("Spaces")
    onNode(hasTestTag("subtitle")).assertHasText("4 with new photos")
    onAllNodes(hasTestTag("row")).assertCountEquals(PulsePlanner.ROWS)
    onAllNodes(hasTestTag("row"))[1].assertHasStartActivityClickAction(linkOf("space?id=${id(61)}"))
    onNode(hasText("8 new · Tom · yesterday")).assertExists()
    onAllNodes(hasTestTag("badge")).assertCountEquals(3)
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(linkOf("spaces"))
  }

  @Test
  fun `in the language of the app`() = pulse(StatusData.family.source, medium, "de") {
    onNode(hasTestTag("caption")).assertHasText("neu von Ana")
  }

  @Test
  fun `a Space the viewer left says so, and opens the app`() = pulse(WidgetSource.Space(id(99)), small) {
    onNode(hasTestTag("message")).assertHasText("Space not found")
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(linkOf(null))
  }

  @Test
  fun `small backup, the ring read out, what waits and when, and a tap opens backup`() = backup(StatusData.idle, small) {
    onNode(hasTestTag("ring")).assert(hasContentDescription("99 percent backed up"))
    onNode(hasText("99%")).assertExists()
    onNode(hasTestTag("title")).assertHasText("12 waiting")
    onNode(hasTestTag("detail")).assertHasText("Backed up 4 min. ago")
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(linkOf("backup"))
    onNode(hasTestTag("action")).assertDoesNotExist()
  }

  @Test
  fun `medium backup, how many of how many and when, and Back up now starts a run`() = backup(StatusData.idle, medium) {
    onNode(hasTestTag("title")).assertHasText("12 photos waiting")
    onNode(hasTestTag("detail")).assertHasText("2,341 of 2,353 backed up · 4 min. ago")
    onNode(hasTestTag("action")).assertHasStartActivityClickAction(Intent("back up now backup"))
    onNode(hasText("Back up now")).assertExists()
  }

  @Test
  fun `paused, the reason the app gave`() = backup(StatusData.paused, medium) {
    onNode(hasTestTag("title")).assertHasText("Paused")
    onNode(hasTestTag("detail")).assertHasText("Waiting for Wi-Fi")
  }

  @Test
  fun `off, Turn on opens backup without starting anything`() = backup(StatusData.off, medium) {
    onNode(hasTestTag("title")).assertHasText("Backup is off")
    onNode(hasTestTag("action")).assertHasStartActivityClickAction(linkOf("backup"))
    onNode(hasText("Turn on")).assertExists()
  }

  @Test
  fun `no backup written yet, open the app`() = backup(null, small) {
    onNode(hasTestTag("message")).assertHasText("Open the app to see your backup")
  }

  @Test
  fun `times as short as a line wants them`() {
    val day = 24 * StatusData.HOUR
    val said = listOf(NOW - 20_000, NOW - 4 * 60_000, NOW - 2 * StatusData.HOUR, NOW - day, NOW - 3 * day, NOW - 20 * day).map { ago(it, NOW, Locale.ENGLISH, java.time.ZoneOffset.UTC) }
    assertEquals(listOf("now", "4 min. ago", "2 hr. ago", "yesterday", "Tuesday", "Dec 26"), said)
  }

  @Test
  fun `the tile, what waits under Back up, active while backup runs`() {
    val words = strings.load(AppLocale("en"))
    assertEquals(TileState("Back up", "12 waiting", active = true), tileOf(StatusData.running, words))
    assertEquals(TileState("Back up", "12 waiting", active = false), tileOf(StatusData.idle, words))
    assertEquals(TileState("Back up", "All backed up", active = false), tileOf(StatusData.done, words))
    assertEquals(TileState("Back up", "Backup is off", active = false), tileOf(StatusData.off, words))
    assertEquals(TileState("Back up", null, active = false), tileOf(null, words))
  }
}
