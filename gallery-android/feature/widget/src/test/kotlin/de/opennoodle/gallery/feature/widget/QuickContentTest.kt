package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest
import androidx.glance.appwidget.testing.unit.assertHasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.testing.unit.assertHasNoClickAction
import androidx.glance.testing.unit.hasContentDescriptionEqualTo
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import org.junit.Test
import org.junit.runner.RunWith

/** What the Quick actions widget shows at each size, and where each tile goes. */
@RunWith(AndroidJUnit4::class)
class QuickContentTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val strings = StringsLoader(context)

  private fun linkOf(link: String) = Intent("open $link")

  private fun quick(size: DpSize, language: String = "en", test: GlanceAppWidgetUnitTest.() -> Unit) = runGlanceAppWidgetUnitTest {
    setContext(context)
    setAppWidgetSize(size)
    provideComposable {
      QuickContent(QuickPlanner.plan(WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())), strings.load(AppLocale(language)), widgetColors(ColorPreset.Indigo)) {
        actionStartActivity(linkOf(it))
      }
    }
    test()
  }

  private fun GlanceAppWidgetUnitTest.tiles(vararg doors: Pair<String, String>) {
    onAllNodes(hasTestTag("tile")).assertCountEquals(doors.size)
    doors.forEachIndexed { index, (label, link) ->
      onAllNodes(hasTestTag("tile"))[index].assertHasStartActivityClickAction(linkOf(link))
      onNode(hasContentDescriptionEqualTo(label)).assertHasStartActivityClickAction(linkOf(link))
    }
  }

  @Test
  fun `small, four tiles, their names said to TalkBack only, Search opens search, Spaces the Spaces tab, Back up backup and Memories today's memories`() = quick(DpSize(110.dp, 110.dp)) {
    tiles("Search" to "search", "Spaces" to "spaces", "Back up" to "backup", "Memories" to "memory")
    onAllNodes(hasTestTag("field")).assertCountEquals(0)
    onNode(hasTestTag("widget")).assertHasNoClickAction()
    onAllNodes(hasText("Search")).assertCountEquals(0)
  }

  @Test
  fun `small on most phones, each tile named`() = quick(DpSize(170.dp, 170.dp)) {
    tiles("Search" to "search", "Spaces" to "spaces", "Back up" to "backup", "Memories" to "memory")
    listOf("Search", "Spaces", "Back up", "Memories").forEach { onAllNodes(hasText(it)).assertCountEquals(1) }
  }

  @Test
  fun `medium, Search your photos above the four, opening search`() = quick(DpSize(330.dp, 150.dp)) {
    onNode(hasTestTag("field")).assertHasStartActivityClickAction(linkOf("search"))
    onAllNodes(hasText("Search your photos")).assertCountEquals(1)
    tiles("Search" to "search", "Spaces" to "spaces", "Back up" to "backup", "Memories" to "memory")
  }

  @Test
  fun `large draws as small, in the viewer's language`() = quick(DpSize(330.dp, 330.dp), language = "de") {
    onAllNodes(hasTestTag("field")).assertCountEquals(0)
    onAllNodes(hasTestTag("tile")).assertCountEquals(4)
    onAllNodes(hasTestTag("tile"))[1].assertHasStartActivityClickAction(linkOf("spaces"))
    onAllNodes(hasText("Erinnerungen")).assertCountEquals(1)
  }
}
