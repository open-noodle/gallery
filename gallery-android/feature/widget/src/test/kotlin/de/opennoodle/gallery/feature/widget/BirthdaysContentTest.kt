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
import de.opennoodle.gallery.feature.widget.BirthdaysData.NOW
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.TimeZone

/** What the Birthdays widget says and where a tap goes, at each size, and how its faces are decoded. */
@RunWith(AndroidJUnit4::class)
class BirthdaysContentTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val strings = StringsLoader(context)

  private val small = DpSize(110.dp, 110.dp)
  private val medium = DpSize(330.dp, 150.dp)
  private val large = DpSize(330.dp, 330.dp)

  @Before
  fun zone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

  private fun linkOf(link: String?) = Intent("open ${link ?: "app"}")

  private fun birthdays(size: DpSize, shown: ShelfContents = BirthdaysData.contents, language: String = "en", test: GlanceAppWidgetUnitTest.() -> Unit) =
    runGlanceAppWidgetUnitTest {
      setContext(context)
      setAppWidgetSize(size)
      provideComposable {
        val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
        BirthdaysContent(BirthdaysData.plan(family, shown), strings.load(AppLocale(language)), widgetColors(ColorPreset.Indigo), NOW, BirthdaysData.faces()) {
          actionStartActivity(linkOf(it))
        }
      }
      test()
    }

  private val mia = "people?id=${id(80)}&space=${id(60)}"

  @Test
  fun `small, a birthday today, Today, the face, Mia turns 4, and Tom tomorrow, Mia opens Mia and the rest People`() = birthdays(small) {
    onNode(hasTestTag("header")).assertHasText("Today")
    onNode(hasTestTag("title")).assertHasText("Mia turns 4")
    onNode(hasTestTag("detail")).assertHasText("and Tom tomorrow")
    onNode(hasTestTag("face")).assertExists()
    onNode(hasTestTag("row")).assertHasStartActivityClickAction(linkOf(mia))
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(linkOf("people"))
  }

  @Test
  fun `small on a quiet day, none today or tomorrow, and who is next with the date`() = birthdays(small, BirthdaysData.quiet) {
    onNode(hasTestTag("header")).assertHasText("Birthdays")
    onNode(hasTestTag("title")).assertHasText("None today or tomorrow")
    onNode(hasTestTag("detail")).assertHasText("Next: Ana, ${date(BirthdaysData.plan(WidgetRefresher.SMALL, BirthdaysData.quiet).let { it.detail!!.args["date"] as WidgetDate }.at, java.util.Locale.ENGLISH)}")
    onAllNodes(hasTestTag("row")).assertCountEquals(0)
  }

  @Test
  fun `small with nobody in 30 days`() = birthdays(small, BirthdaysData.nobody) {
    onNode(hasTestTag("title")).assertHasText("No birthdays in the next 30 days")
    onAllNodes(hasTestTag("detail")).assertCountEquals(0)
  }

  @Test
  fun `medium, the date, today's and tomorrow's as rows with the Space name and a badge, each opening its person`() = birthdays(medium) {
    onNode(hasTestTag("header")).assertHasText("Birthdays")
    onNode(hasTestTag("aside")).assertExists()
    onAllNodes(hasTestTag("row")).assertCountEquals(2)
    onAllNodes(hasTestTag("row"))[0].assertHasStartActivityClickAction(linkOf(mia))
    onAllNodes(hasTestTag("row"))[1].assertHasStartActivityClickAction(linkOf("people?id=${id(81)}"))
    onAllNodes(hasText("Family")).assertCountEquals(1)
    onAllNodes(hasTestTag("badge")).assertCountEquals(2)
    onNode(hasText("Tom turns 35")).assertExists()
  }

  @Test
  fun `medium on a quiet day, the words and the next two`() = birthdays(medium, BirthdaysData.quiet) {
    onNode(hasTestTag("title")).assertHasText("None today or tomorrow")
    onAllNodes(hasTestTag("row")).assertCountEquals(2)
    onAllNodes(hasTestTag("badge")).assertCountEquals(0)
    onNode(hasText("Ana turns 38")).assertExists()
  }

  @Test
  fun `large, next 30 days, six rows, Grandma without a face drawn by her initial`() = birthdays(large) {
    onNode(hasTestTag("aside")).assertHasText("Next 30 days")
    onAllNodes(hasTestTag("row")).assertCountEquals(6)
    onNode(hasTextEqualTo("G")).assertExists()
    onAllNodes(hasText("Kim turns 42")).assertCountEquals(0)
  }

  @Test
  fun `before the app wrote the list, and signed out, they say so`() {
    birthdays(small, BirthdaysData.unwritten) { onNode(hasTestTag("message")).assertHasText("Open the app to show birthdays") }
    birthdays(medium, ShelfContents.SignedOut) { onNode(hasTestTag("message")).assertExists() }
  }

  @Test
  fun `each face is decoded once for every size`() {
    val plans = listOf(WidgetRefresher.SMALL, WidgetRefresher.MEDIUM, WidgetRefresher.LARGE).associateWith { BirthdaysData.plan(it) }
    val asked = ArrayList<String>()
    val faces = runBlocking { birthdayFaces(plans) { row -> asked += row.name; row.face?.let { PersonData.face() } } }
    assertEquals(listOf("Mia", "Tom", "Ana", "Rex", "Grandma", "Leo"), asked)
    assertEquals("Grandma has no face", 5, faces.size)
  }
}
