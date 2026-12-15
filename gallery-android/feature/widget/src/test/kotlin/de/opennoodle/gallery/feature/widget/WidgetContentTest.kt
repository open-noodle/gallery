package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.testing.unit.assertHasStartActivityClickAction
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.testing.unit.hasRunCallbackClickAction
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

  private fun content(
    view: WidgetView, language: String = "en", size: DpSize = DpSize(110.dp, 110.dp), frame: Boolean = true,
    test: androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest.() -> Unit,
  ) = runGlanceAppWidgetUnitTest {
    setContext(context)
    setAppWidgetSize(size)
    provideComposable {
      WidgetContent(
        view, (view as? WidgetView.Photo)?.let { bitmap() }, strings.load(AppLocale(language)), colors, actionStartActivity(open),
        (view as? WidgetView.Photo)?.photo?.memories.orEmpty().map { bitmap() }, link = { route -> actionStartActivity(Intent("open ${linkTo(route)}")) },
        controls = if (frame) ::frameControl else null,
      )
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

  // Batch 1: what each size draws

  private val small = DpSize(110.dp, 110.dp)
  private val medium = DpSize(330.dp, 150.dp)
  private val large = DpSize(330.dp, 330.dp)
  private val dolomites = photo.copy(
    title = PhotoTitle.Place("Dolomites", 18_263), ownerName = "Ben", source = ShownSource("space", "Climbing crew", "green"), space = id(60),
  )

  @Test
  fun `small, the place, then the month and year, and nothing else`() = content(WidgetView.Photo(dolomites), size = small) {
    onNode(hasTestTag("title")).assertHasText("Dolomites")
    onNode(hasTestTag("subtitle")).assertHasText("Jan 2020")
    onNode(hasTestTag("badge")).assertDoesNotExist()
    onAllNodes(hasTestTag("control")).assertCountEquals(0)
  }

  @Test
  fun `medium, the Space's badge, and whose the photo is`() = content(WidgetView.Photo(dolomites), size = medium) {
    onNode(hasTestTag("badge")).assertExists()
    onNode(hasText("Climbing crew")).assertExists()
    onNode(hasTestTag("subtitle")).assertHasText("Jan 2020 · from Ben")
    onAllNodes(hasTestTag("control")).assertCountEquals(0)
  }

  @Test
  fun `large, previous, shuffle and next, each moving the frame`() = content(WidgetView.Photo(dolomites), size = large) {
    onAllNodes(hasTestTag("control")).assertCountEquals(3)
    for ((step, label) in listOf(WidgetStep.Previous to "Previous photo", WidgetStep.Shuffle to "Shuffle", WidgetStep.Next to "Next photo")) {
      onNode(hasRunCallbackClickAction<FrameControl>(actionParametersOf(FrameControl.STEP to step.name))).assertExists()
      onNode(hasContentDescription(label)).assertExists()
    }
    onNode(hasTestTag("widget")).assertHasStartActivityClickAction(open)
  }

  @Test
  fun `a memories widget has no buttons, and a photo without a caption says nothing`() {
    content(WidgetView.Photo(photo.copy(source = ShownSource("favorites"))), size = large, frame = false) {
      onAllNodes(hasTestTag("control")).assertCountEquals(0)
      onNode(hasTestTag("badge")).assertExists()
      onNode(hasText("Favorites")).assertExists()
      onNode(hasTestTag("title")).assertDoesNotExist()
    }
  }

  @Test
  fun `without a place, the month alone`() = content(WidgetView.Photo(photo.copy(title = PhotoTitle.Place(null, 18_263))), size = medium) {
    onNode(hasTestTag("title")).assertHasText("Jan 2020")
    onNode(hasTestTag("subtitle")).assertDoesNotExist()
  }

  private val memory = photo.copy(
    title = PhotoTitle.YearsAgo(3), memory = id(90), count = 24,
    memories = listOf(
      ShownMemory(id(90), id(7), 3, 24, 19_341), ShownMemory(id(91), id(8), 5, 61, 18_610), ShownMemory(id(92), id(9), 7, 12, 17_880),
      ShownMemory(id(93), id(10), 10, 3, 16_784),
    ),
  )

  @Test
  fun `small memory, how long ago, large, then the day`() = content(WidgetView.Photo(memory), size = small, frame = false) {
    onNode(hasTestTag("title")).assertHasText("3 years ago")
    onNode(hasTestTag("subtitle")).assertHasText("Jan 2, 2020")
    onAllNodes(hasTestTag("memory")).assertCountEquals(0)
  }

  @Test
  fun `medium memories, on this day, and up to three of the day, each opening its own`() = content(WidgetView.Photo(memory), size = medium, frame = false) {
    onNode(hasTestTag("badge")).assertExists()
    onNode(hasText("On this day")).assertExists()
    onAllNodes(hasTestTag("memory")).assertCountEquals(3)
    onNode(hasText("2022 · 24 photos")).assertExists()
    onNode(hasText("5 years ago")).assertExists()
    for (n in 90..92) onNode(hasStartActivityClickAction(Intent("open noodle-gallery://memory?id=${id(n)}"))).assertExists()
    onNode(hasStartActivityClickAction(Intent("open noodle-gallery://memory?id=${id(93)}"))).assertDoesNotExist()
  }

  @Test
  fun `large memories, the photo with how many, and a strip of up to four years`() = content(WidgetView.Photo(memory), size = large, frame = false) {
    onNode(hasTestTag("title")).assertHasText("3 years ago")
    onNode(hasTestTag("subtitle")).assertHasText("24 photos")
    onAllNodes(hasTestTag("memory")).assertCountEquals(4)
    for (year in listOf("2022", "2020", "2018", "2015")) onNode(hasText(year)).assertExists()
    onNode(hasStartActivityClickAction(Intent("open noodle-gallery://memory?id=${id(93)}"))).assertExists()
  }

  @Test fun `a Space that is gone`() = says(WidgetView.Without(NoPhoto.Missing, "space"), "Space not found")
  @Test fun `an empty Space`() = says(WidgetView.Without(NoPhoto.AlbumEmpty, "space"), "This Space has no photos")
  @Test fun `a person that is gone`() = says(WidgetView.Without(NoPhoto.Missing, "person"), "Person not found")
  @Test fun `a person without photos`() = says(WidgetView.Without(NoPhoto.AlbumEmpty, "person"), "No photos of this person")
  @Test fun `a person not here yet`() = says(WidgetView.Without(NoPhoto.Waiting, "person"), "Open the app to show these photos")
}
