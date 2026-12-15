package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.testing.unit.assertHasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.hasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.assertHasText
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetContentTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val strings = StringsLoader(context)
  private val colors = widgetColors(ColorPreset.Indigo)
  private val open = Intent("open").setClassName("app", "Main")
  private val photo = ShownPhoto(anna.local, id(7), 1, takenOn = 18_263)

  private fun content(view: WidgetView, language: String = "en", test: androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest.() -> Unit) =
    runGlanceAppWidgetUnitTest {
      setContext(context)
      setAppWidgetSize(DpSize(110.dp, 110.dp))
      provideComposable {
        WidgetContent(view, (view as? WidgetView.Photo)?.let { bitmap() }, strings.load(AppLocale(language)), colors, actionStartActivity(open))
      }
      test()
    }

  @Test
  fun `a photo says what it is, and all of it is one tap`() = content(WidgetView.Photo(photo)) {
    onNode(hasContentDescription("Image taken on January 2, 2020")).assertExists()
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(open)
    onNode(hasTestTag("title")).assertDoesNotExist()
    onNode(hasTestTag("message")).assertDoesNotExist()
  }

  @Test
  fun `in the language of the app`() = content(WidgetView.Photo(photo.copy(title = PhotoTitle.YearsAgo(5))), "de") {
    onNode(hasContentDescription("Bild aufgenommen am 2. Januar 2020")).assertExists()
    onNode(hasTestTag("title")).assertHasText("5 Jahre")
  }

  @Test
  fun `one year is a year`() = content(WidgetView.Photo(photo.copy(title = PhotoTitle.YearsAgo(1)))) { onNode(hasText("1 year ago")).assertExists() }

  @Test
  fun `an album by its name, as it is written`() =
    content(WidgetView.Photo(photo.copy(title = PhotoTitle.Album("{count} <b>trips</b>")))) { onNode(hasText("{count} <b>trips</b>")).assertExists() }

  @Test
  fun `favorites by theirs`() = content(WidgetView.Photo(photo.copy(title = PhotoTitle.Favorites))) { onNode(hasText("Favorites")).assertExists() }

  private fun says(view: WidgetView, text: String) = content(view) {
    onNode(hasTestTag("message")).assertHasText(text)
    onNode(hasTestTag("photo")).assertDoesNotExist()
    onNode(hasTestTag("widget")).assert(hasStartActivityClickAction(open))
  }

  @Test fun `signed out`() = says(WidgetView.SignIn, "Sign in to see your photos here")
  @Test fun `no server`() = says(WidgetView.Without(NoPhoto.Unreachable), "The server can't be reached")
  @Test fun `no photos`() = says(WidgetView.Without(NoPhoto.Empty), "No photos yet")
  @Test fun loading() = says(WidgetView.Without(NoPhoto.Loading), "Loading")
  @Test fun `a failure of ours`() = says(WidgetView.Without(NoPhoto.Problem), "Error loading image")
  @Test fun `an empty album`() = says(WidgetView.Without(NoPhoto.AlbumEmpty), "This album has no photos")
  @Test fun `an album that is gone, or a choice of a later version`() = says(WidgetView.Without(NoPhoto.Missing), "Album not found")
  @Test fun `an album not here yet`() = says(WidgetView.Without(NoPhoto.Waiting), "Open the app to show this album")
}
