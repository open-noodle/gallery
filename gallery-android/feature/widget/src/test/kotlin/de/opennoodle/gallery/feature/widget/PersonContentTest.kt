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
import de.opennoodle.gallery.feature.widget.PersonData.NOW
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.TimeZone

/** What the person widget says and where a tap goes, at each size, and how its pictures are decoded. */
@RunWith(AndroidJUnit4::class)
class PersonContentTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val strings = StringsLoader(context)

  private val small = DpSize(110.dp, 110.dp)
  private val medium = DpSize(330.dp, 150.dp)

  @Before
  fun zone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

  private fun linkOf(link: String?) = Intent("open ${link ?: "app"}")

  private fun person(source: WidgetSource?, size: DpSize, language: String = "en", test: GlanceAppWidgetUnitTest.() -> Unit) = runGlanceAppWidgetUnitTest {
    setContext(context)
    setAppWidgetSize(size)
    provideComposable {
      val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
      PersonContent(PersonData.plan(source, family), strings.load(AppLocale(language)), widgetColors(ColorPreset.Indigo), NOW, PersonData.pictures(source, family)) {
        actionStartActivity(linkOf(it))
      }
    }
    test()
  }

  @Test
  fun `small Space person, the face on a blurred photo of them, the name and count, and a tap opens them in the Space`() = person(PersonData.ana, small) {
    onNode(hasTestTag("name")).assertHasText("Ana")
    onNode(hasTestTag("count")).assertHasText("58 photos")
    onNode(hasTestTag("backdrop")).assertExists()
    onNode(hasTestTag("face")).assertExists()
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(linkOf("people?id=${id(81)}&space=${id(60)}"))
  }

  @Test
  fun `small, a birthday in four days, the present, who turns how old, and the weekday instead of the photo and count`() = person(PersonData.mia, small) {
    onNode(hasTestTag("header")).assertHasText("Birthday")
    onNode(hasTestTag("title")).assertHasText("Mia turns 4")
    onNode(hasTestTag("when")).assertHasText("on Tuesday")
    onAllNodes(hasTestTag("backdrop")).assertCountEquals(0)
    onAllNodes(hasTestTag("count")).assertCountEquals(0)
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(linkOf("people?id=${id(80)}"))
  }

  @Test
  fun `small, today, and without a birth year`() {
    person(PersonData.tom, small) {
      onNode(hasTestTag("title")).assertHasText("Tom turns 47")
      onNode(hasTestTag("when")).assertHasText("today")
    }
    person(PersonData.noa, small) {
      onNode(hasTestTag("title")).assertHasText("Noa's birthday")
      onNode(hasTestTag("when")).assertHasText("tomorrow")
    }
  }

  @Test
  fun `medium, the face, the birthday, what is new this week and two recent photos`() = person(PersonData.mia, medium) {
    onNode(hasTestTag("name")).assertHasText("Mia")
    onNode(hasTestTag("line")).assertHasText("Turns 4 on Tuesday")
    onNode(hasTestTag("new")).assertHasText("12 new this week")
    onAllNodes(hasTestTag("photo")).assertCountEquals(2)
  }

  @Test
  fun `medium, nothing new this week and no birthday close, the count and no new line`() = person(PersonData.ana, medium) {
    onNode(hasTestTag("line")).assertHasText("58 photos")
    onAllNodes(hasTestTag("new")).assertCountEquals(0)
  }

  @Test
  fun `the weekday in the viewer's language`() = person(PersonData.mia, medium, language = "de") {
    onNode(hasTestTag("line")).assertHasText(strings.load(AppLocale("de")).get(de.opennoodle.gallery.ui.design.strings.S.widget_person_turns_on, "age" to 4, "day" to "Dienstag"))
  }

  @Test
  fun `no photos of them, and no choice yet, say so`() {
    person(PersonData.nobody, small) { onNode(hasTestTag("message")).assertHasText("No photos of this person") }
    person(null, medium) { onNode(hasTestTag("message")).assertHasText("Person not found") }
  }

  @Test
  fun `each photo is decoded once for both sizes, the backdrop blurred from the same picture, and the face once`() {
    val plans = listOf(WidgetRefresher.SMALL, WidgetRefresher.MEDIUM).associateWith { PersonData.plan(PersonData.ana, it) }
    val asked = ArrayList<Set<Int>>()
    var faces = 0
    val decoded = PersonData.pictures(PersonData.ana, WidgetRefresher.MEDIUM).photos
    val pictures = runBlocking {
      personPictures(plans, { ids -> asked += ids.map { it.low.toInt() }.toSet(); decoded.filterKeys { it in ids } }) { faces++; PersonData.face() }
    }
    assertEquals(listOf(setOf(201, 202)), asked)
    assertEquals(1, faces)
    val backdrop = checkNotNull(pictures.backdrop)
    assertNotSame(decoded.getValue(id(201)), backdrop)
    assertTrue("a few kilobytes", backdrop.byteCount <= 32 * 32 * 4)
  }
}
