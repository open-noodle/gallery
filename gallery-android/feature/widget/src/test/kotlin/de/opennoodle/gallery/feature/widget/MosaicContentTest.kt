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
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.feature.widget.MosaicData.NOW
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.TimeZone

/** What the mosaic says and where its taps go, at each size, and how its pictures are decoded. */
@RunWith(AndroidJUnit4::class)
class MosaicContentTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val strings = StringsLoader(context)

  private val small = DpSize(110.dp, 110.dp)
  private val medium = DpSize(330.dp, 150.dp)
  private val large = DpSize(330.dp, 330.dp)

  @Before
  fun zone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

  private fun linkOf(link: String?) = Intent("open ${link ?: "app"}")

  private fun mosaic(source: WidgetSource?, size: DpSize, test: GlanceAppWidgetUnitTest.() -> Unit) = runGlanceAppWidgetUnitTest {
    setContext(context)
    setAppWidgetSize(size)
    provideComposable {
      val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
      MosaicContent(MosaicData.plan(source, family), strings.load(AppLocale("en")), widgetColors(ColorPreset.Indigo), NOW, MosaicData.pictures()) { actionStartActivity(linkOf(it)) }
    }
    test()
  }

  @Test
  fun `small, four cells, the name and count, and a tap anywhere opens the album`() = mosaic(MosaicData.lisbon, small) {
    onNode(hasTestTag("name")).assertHasText("Lisbon 2024")
    onNode(hasTestTag("count")).assertHasText("214 photos")
    onAllNodes(hasTestTag("cell")).assertCountEquals(4)
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(linkOf("album?id=${id(70)}"))
  }

  @Test
  fun `medium, five cells, each opening its photo within the album, and a badge`() = mosaic(MosaicData.lisbon, medium) {
    onAllNodes(hasTestTag("cell")).assertCountEquals(5)
    onAllNodes(hasTestTag("cell"))[0].assertHasStartActivityClickAction(linkOf("asset?id=${id(101)}&in=album:${id(70)}"))
    onAllNodes(hasTestTag("cell"))[4].assertHasStartActivityClickAction(linkOf("asset?id=${id(105)}&in=album:${id(70)}"))
    onNode(hasTestTag("name")).assertHasText("Lisbon 2024 · 214")
    onNode(hasTestTag("album")).assertExists()
  }

  @Test
  fun `large Space, its colour, the count with who added the last and the day, nine cells, recent first`() = mosaic(MosaicData.wedding, large) {
    onNode(hasTestTag("dot")).assertExists()
    onNode(hasTestTag("name")).assertHasText("Wedding 2026")
    onNode(hasTestTag("detail")).assertHasText("612 photos · Ana, Sunday")
    onAllNodes(hasTestTag("cell")).assertCountEquals(9)
    onAllNodes(hasTestTag("cell"))[0].assertHasStartActivityClickAction(linkOf("asset?id=${id(201)}&in=space:${id(71)}"))
    onAllNodes(hasTestTag("cell"))[4].assertHasStartActivityClickAction(linkOf("asset?id=${id(211)}&in=space:${id(71)}"))
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(linkOf("space?id=${id(71)}"))
  }

  @Test
  fun `large Space without anybody named says only the day, and fewer photos leave cells empty`() = mosaic(MosaicData.garden, large) {
    onNode(hasTestTag("detail")).assertHasText("3 photos · Last added today")
    onAllNodes(hasTestTag("cell")).assertCountEquals(3)
  }

  @Test
  fun `an empty album, and no choice yet, say so`() {
    mosaic(MosaicData.empty, small) { onNode(hasTestTag("message")).assertHasText("This album has no photos") }
    mosaic(null, medium) { onNode(hasTestTag("message")).assertHasText("Album not found") }
  }

  @Test
  fun `a day as people say it, by the calendar here`() {
    val hour = StatusData.HOUR
    val zone = java.time.ZoneId.of("UTC")
    // NOW is a Friday, 08:00.
    assertEquals("today", day(NOW - 7 * hour, NOW, Locale.ENGLISH, zone))
    assertEquals("yesterday", day(NOW - 9 * hour, NOW, Locale.ENGLISH, zone))
    assertEquals("Sunday", day(NOW - 5 * 24 * hour, NOW, Locale.ENGLISH, zone))
    assertEquals("8 Jan", day(NOW - 7 * 24 * hour, NOW, Locale.UK, zone))
    assertEquals("a moment after now is today", "today", day(NOW + hour, NOW, Locale.ENGLISH, zone))
    assertEquals("gestern", day(NOW - 9 * hour, NOW, Locale.GERMAN, zone))
  }

  @Test
  fun `each photo is decoded once for every size, the medium size's large one larger`() {
    val plans = listOf(WidgetRefresher.SMALL, WidgetRefresher.MEDIUM, WidgetRefresher.LARGE).associateWith { MosaicData.plan(MosaicData.lisbon, it) }
    val asked = ArrayList<Pair<Set<Int>, Int>>()
    val pictures = runBlocking { mosaicPictures(plans) { ids, side -> asked += ids.map { it.low.toInt() }.toSet() to side; MosaicData.pictures().filterKeys { it in ids } } }
    assertEquals(listOf(setOf(101) to MosaicWidget.LEAD_DP, (102..109).toSet() to MosaicWidget.CELL_DP), asked)
    assertEquals(9, pictures.size)
  }
}
