package de.opennoodle.gallery.feature.widget

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class ConfigureScreenTest {
  @get:Rule val compose = createComposeRule()

  private var settings by mutableStateOf(WidgetSettings())
  private var done = 0
  private var back = 0
  private val ready = ConfigureState.Ready(
    listOf("Hiking", "Winter in the mountains", "Zürich").mapIndexed { i, name -> ChoiceRow(PhotoChoice.Album(id(i + 1)), name) },
    listOf(ChoiceRow(PhotoChoice.Space(id(20)), "Climbing crew")),
    listOf(ChoiceRow(PhotoChoice.Person(id(30)), "Mia"), ChoiceRow(PhotoChoice.SpacePerson(id(20), id(31)), "Tom", "Climbing crew")),
  )

  private fun show(
    state: ConfigureState = ready, size: DpSize = DpSize(412.dp, 915.dp), dark: Boolean = false, fontScale: Float = 1f, language: String = "en",
    kind: WidgetKind = WidgetKind.Random,
  ) = compose.setContent {
    DeviceConfigurationOverride(
      DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
        DeviceConfigurationOverride.Locales(LocaleList(language)) then
        DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
    ) {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalHaptics provides Haptics(null)) {
          GalleryTheme { ConfigureScreen(state, settings, { settings = it }, { done++ }, { back++ }, Modifier.testTag("window"), kind) }
        }
      }
    }
  }

  private fun node(tag: String) = compose.onNodeWithTag(tag)

  @Test
  fun `one of all photos, favorites, the albums, Spaces and people is chosen`() {
    show()
    node("all").assertIsSelected()
    val tags = listOf(
      "favorites" to PhotoChoice.Favorites, "album:Zürich" to PhotoChoice.Album(id(3)), "space:Climbing crew" to PhotoChoice.Space(id(20)),
      "person:Mia" to PhotoChoice.Person(id(30)), "space-person:Tom" to PhotoChoice.SpacePerson(id(20), id(31)), "all" to PhotoChoice.All,
    )
    for ((tag, choice) in tags) {
      node("choices").performScrollToNode(hasTestTag(tag))
      node(tag).performClick()
      assertEquals(choice, settings.choice)
      node(tag).assertIsSelected()
    }
    node("choices").performScrollToNode(hasTestTag("space-person:Tom"))
    compose.onAllNodesWithText("Climbing crew", useUnmergedTree = true).assertCountEquals(2)
  }

  @Test
  fun `a search finds by name or by the Space, whatever the case and accents, in its section`() {
    show()
    node("search").performTextInput("zuri")
    node("album:Zürich").assertIsDisplayed()
    for (gone in listOf("all", "favorites", "album:Hiking", "space:Climbing crew", "person:Mia")) node(gone).assertDoesNotExist()
    node("search").performTextClearance()
    node("search").performTextInput("CLIMB")
    node("space:Climbing crew").assertIsDisplayed()
    node("space-person:Tom").assertIsDisplayed()
    node("person:Mia").assertDoesNotExist()
    node("search").performTextClearance()
    node("search").performTextInput("favor")
    node("favorites").assertIsDisplayed()
  }

  @Test
  fun `the caption is none, the place and date, or the name, which all photos do not have`() {
    show()
    node("choices").performScrollToNode(hasTestTag("caption-name"))
    node("caption-off").assertIsSelected()
    node("caption-name").assertIsNotEnabled()
    node("caption-place").performClick()
    assertEquals(WidgetSettings(caption = Caption.Place), settings)
    node("choices").performScrollToNode(hasTestTag("album:Hiking"))
    node("album:Hiking").performClick()
    node("choices").performScrollToNode(hasTestTag("caption-name"))
    node("caption-name").assertIsEnabled().performClick()
    assertEquals("older versions show the name as before", WidgetSettings(PhotoChoice.Album(id(1)), showName = true, caption = Caption.Name), settings)
  }

  @Test
  fun `a widget set before captions shows its name as it did`() {
    settings = WidgetSettings(PhotoChoice.Album(id(2)), showName = true)
    show()
    node("choices").performScrollToNode(hasTestTag("caption-name"))
    node("caption-name").assertIsSelected()
  }

  @Test
  fun `saved, or left as it was`() {
    show()
    node("done").performClick()
    assertEquals(1 to 0, done to back)
    compose.onNodeWithContentDescription("Back").performClick()
    assertEquals(1 to 1, done to back)
  }

  @Test
  fun `an album or a Space that is gone is all photos, a person not read yet stays chosen`() {
    settings = WidgetSettings(PhotoChoice.Album(id(9)), true)
    show()
    node("all").assertIsSelected()
    settings = WidgetSettings(PhotoChoice.Space(id(9)))
    assertEquals(PhotoChoice.All, settings.among(ready).choice)
    settings = WidgetSettings(PhotoChoice.SpacePerson(id(20), id(99)))
    assertEquals(PhotoChoice.All, settings.among(ready).choice)
    assertEquals(settings, settings.among(ConfigureState.Ready(emptyList(), emptyList(), null)))
  }

  @Test
  fun `signed out, the widget is added all the same`() {
    show(ConfigureState.SignedOut)
    node("signed-out").assertIsDisplayed()
    node("all").assertDoesNotExist()
    node("done").performClick()
    assertEquals(1, done)
  }

  @Test
  fun `the albums are read`() {
    show(ConfigureState.Loading)
    compose.onNodeWithContentDescription("Loading").assertIsDisplayed()
    node("done").assertDoesNotExist()
  }

  @Test
  fun `in a small window with large type everything is reached`() {
    show(size = DpSize(320.dp, 480.dp), fontScale = 2f, language = "de")
    for (tag in listOf("search", "all", "favorites", "album:Hiking", "album:Zürich", "space:Climbing crew", "person:Mia", "space-person:Tom", "caption-name")) {
      node("choices").performScrollToNode(hasTestTag(tag))
      node(tag).assertIsDisplayed()
    }
    node("done").assertIsDisplayed()
  }

  @Test
  fun `what is known decides the state`() {
    fun album(n: Int, name: String) = Album(id(n), name, "", 0, 0, null, false, AlbumOrder.NewestFirst, 1, null, null, null, null, false)
    assertEquals(ConfigureState.SignedOut, configureState(false, listOf(album(1, "a"))))
    assertEquals(ConfigureState.Loading, configureState(true, null))
    val state = configureState(true, listOf(album(1, "b"), album(2, "C"), album(3, "a"))) as ConfigureState.Ready
    assertEquals(listOf("a", "b", "C"), state.albums.map { it.name })
    assertEquals("ab c", (configureState(true, listOf(album(1, "a\u202Eb\nc"))) as ConfigureState.Ready).albums.single().name)
    assertTrue((configureState(true, emptyList()) as ConfigureState.Ready).albums.isEmpty())
  }

  @Test
  fun `people without a name, and those of a Space the viewer is not in, are not offered`() {
    val space = Space(id(20), "Climbing crew", null, null, id(1), null, null, false, false, null, 0, 0, emptyList(), 3, 0, emptyList(), null, true)
    val people = listOf(
      Person(PersonRef(id(30)), "Mia"), Person(PersonRef(id(32)), " "), Person(PersonRef(id(31), id(20)), "Tom"), Person(PersonRef(id(33), id(21)), "Ana"),
    )
    val state = configureState(true, emptyList(), listOf(space), people) as ConfigureState.Ready
    assertEquals(listOf(PhotoChoice.Space(id(20))), state.spaces!!.map { it.choice })
    assertEquals(listOf("Mia" to null, "Tom" to "Climbing crew"), state.people!!.map { it.name to it.subtitle })
    assertEquals(null, (configureState(true, emptyList(), null, null) as ConfigureState.Ready).people)
  }

  @Test
  fun `a mosaic offers albums and Spaces only, and is saved once one is chosen`() {
    show(kind = WidgetKind.Mosaic)
    for (gone in listOf("all", "favorites", "person:Mia", "space-person:Tom", "caption-off")) node(gone).assertDoesNotExist()
    node("done").assertIsNotEnabled()
    node("space:Climbing crew").performClick()
    assertEquals(PhotoChoice.Space(id(20)), settings.choice)
    node("space:Climbing crew").assertIsSelected()
    node("album:Hiking").performClick()
    assertEquals(PhotoChoice.Album(id(1)), settings.choice)
    node("done").assertIsEnabled().performClick()
    assertEquals(1, done)
  }

  @Test
  fun `a mosaic's album or Space that is gone is no choice, one of a list not read yet stays`() {
    assertEquals(null, WidgetSettings(PhotoChoice.Album(id(9))).amongCollections(ready))
    assertEquals(null, WidgetSettings(PhotoChoice.All).amongCollections(ready))
    assertEquals(null, WidgetSettings(PhotoChoice.Person(id(30))).amongCollections(ready))
    assertEquals(PhotoChoice.Space(id(20)), WidgetSettings(PhotoChoice.Space(id(20))).amongCollections(ready)?.choice)
    val unread = ConfigureState.Ready(emptyList(), spaces = null)
    assertEquals(PhotoChoice.Space(id(99)), WidgetSettings(PhotoChoice.Space(id(99))).amongCollections(unread)?.choice)
  }

  @Test fun pictureMosaic() { settings = WidgetSettings(PhotoChoice.Space(id(20))); show(kind = WidgetKind.Mosaic); picture("configure-mosaic") }
  @Test fun pictureMosaicLargestFont() { show(kind = WidgetKind.Mosaic, fontScale = 2f, language = "de"); picture("configure-mosaic-font-200") }

  @Test
  fun `a person widget offers people only, each Space's under its name, and is saved once one is chosen`() {
    show(kind = WidgetKind.Person)
    for (gone in listOf("all", "favorites", "album:Hiking", "space:Climbing crew", "caption-off")) node(gone).assertDoesNotExist()
    compose.onNodeWithText("Climbing crew").assertExists()
    node("done").assertIsNotEnabled()
    node("space-person:Tom").performClick()
    assertEquals(PhotoChoice.SpacePerson(id(20), id(31)), settings.choice)
    node("space-person:Tom").assertIsSelected()
    node("person:Mia").performClick()
    assertEquals(PhotoChoice.Person(id(30)), settings.choice)
    node("done").assertIsEnabled().performClick()
    assertEquals(1, done)
  }

  @Test
  fun `a person widget's person who is gone is no choice, one of a list not read yet stays`() {
    assertEquals(null, WidgetSettings(PhotoChoice.Person(id(9))).amongPeople(ready))
    assertEquals(null, WidgetSettings(PhotoChoice.Album(id(1))).amongPeople(ready))
    assertEquals(null, WidgetSettings(PhotoChoice.All).amongPeople(ready))
    assertEquals(PhotoChoice.SpacePerson(id(20), id(31)), WidgetSettings(PhotoChoice.SpacePerson(id(20), id(31))).amongPeople(ready)?.choice)
    val unread = ConfigureState.Ready(emptyList(), people = null)
    assertEquals(PhotoChoice.Person(id(99)), WidgetSettings(PhotoChoice.Person(id(99))).amongPeople(unread)?.choice)
  }

  @Test fun picturePerson() { settings = WidgetSettings(PhotoChoice.SpacePerson(id(20), id(31))); show(kind = WidgetKind.Person); picture("configure-person") }
  @Test fun picturePersonLargestFont() { show(kind = WidgetKind.Person, fontScale = 2f, language = "de"); picture("configure-person-font-200") }

  private val everyone = PhotoChoice.Birthdays(null)
  private val favorites = PhotoChoice.Birthdays(WidgetSource.Birthdays.Whose.Favorites)
  private val climbing = PhotoChoice.Birthdays(WidgetSource.Birthdays.Whose.Space(id(20)))

  @Test
  fun `a Birthdays widget offers everyone, the favorites, or a Space's people, everyone until one is chosen`() {
    settings = WidgetSettings(everyone)
    show(kind = WidgetKind.Birthdays)
    for (gone in listOf("all", "album:Hiking", "person:Mia", "space-person:Tom", "caption-off")) node(gone).assertDoesNotExist()
    node("birthdays").assertIsSelected()
    node("birthdays:favorites").performClick()
    assertEquals(favorites, settings.choice)
    node("space:Climbing crew").performClick()
    assertEquals(climbing, settings.choice)
    node("space:Climbing crew").assertIsSelected()
    node("done").assertIsEnabled().performClick()
    assertEquals(1, done)
  }

  @Test
  fun `a Birthdays widget's Space that is gone, and anything else, is everyone's, one of a list not read yet stays`() {
    assertEquals(everyone, WidgetSettings(PhotoChoice.Birthdays(WidgetSource.Birthdays.Whose.Space(id(9)))).amongBirthdays(ready).choice)
    assertEquals(everyone, WidgetSettings(PhotoChoice.All).amongBirthdays(ready).choice)
    assertEquals(favorites, WidgetSettings(favorites).amongBirthdays(ready).choice)
    assertEquals(climbing, WidgetSettings(climbing).amongBirthdays(ready).choice)
    val unread = ConfigureState.Ready(emptyList(), spaces = null)
    val other = PhotoChoice.Birthdays(WidgetSource.Birthdays.Whose.Space(id(99)))
    assertEquals(other, WidgetSettings(other).amongBirthdays(unread).choice)
  }

  @Test fun pictureBirthdays() { settings = WidgetSettings(favorites); show(kind = WidgetKind.Birthdays); picture("configure-birthdays") }
  @Test fun pictureBirthdaysLargestFont() { show(kind = WidgetKind.Birthdays, fontScale = 2f, language = "de"); picture("configure-birthdays-font-200") }

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String) {
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    node("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  @Test fun picture() { settings = WidgetSettings(PhotoChoice.Album(id(2)), true); show(); picture("configure") }
  @Test fun pictureCaption() { settings = WidgetSettings(PhotoChoice.SpacePerson(id(20), id(31)), caption = Caption.Place); show(); node("choices").performScrollToNode(hasTestTag("caption-name")); picture("configure-caption") }
  @Test fun pictureDark() { show(dark = true); picture("configure-dark") }
  @Test fun pictureRightToLeft() { settings = WidgetSettings(PhotoChoice.Favorites); show(language = "ar"); picture("configure-rtl") }
  @Test fun pictureLargestFont() { settings = WidgetSettings(PhotoChoice.Favorites); show(fontScale = 2f, language = "de"); picture("configure-font-200") }
  @Test fun pictureTablet() { show(size = DpSize(1280.dp, 800.dp)); picture("configure-tablet") }
  @Test fun pictureSignedOut() { show(ConfigureState.SignedOut); picture("configure-signed-out") }
}
