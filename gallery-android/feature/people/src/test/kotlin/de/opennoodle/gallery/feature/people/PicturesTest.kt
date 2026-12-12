package de.opennoodle.gallery.feature.people

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.PeopleList
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.PeopleSort
import de.opennoodle.gallery.core.api.PersonDetails
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", content: @Composable () -> Unit) {
    compose.setContent { Window(size, dark, fontScale, language, content) }
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private val names = listOf("Ann", "Benjamin of the long and very old name", "Rex", "", "José", "Łukasz", "Grandma", "Søren", "", "Mia", "Noah", "Olga", "Paul")
  private val all = names.mapIndexed { i, name -> person("p$i", name, if (i % 3 == 1) "space" else null, pet = name == "Rex") }
  private val faces = DrawnFaces(all.filterIndexed { i, _ -> i in setOf(2, 3, 9) }.map { it.ref.id }.toSet())

  private val actions = object : PeopleActions {
    override fun open(person: PersonRef) = Unit
    override fun sort(by: PeopleSort) = Unit
    override fun filter(by: PeopleFilter) = Unit
    override fun retry() = Unit
    override suspend fun name(person: PersonRef, name: String): AppError? = null
    override fun back() = Unit
  }

  @Composable
  private fun People(
    list: PeopleList = people(*all.toTypedArray()), query: PeopleQuery = PeopleQuery(), online: Boolean = true, ofSpace: Boolean = false, role: SpaceRole = SpaceRole.Editor,
    searched: String? = null,
  ) = PeopleScreen(peopleState(list, query, online, spaces = listOf(space("space", role)), only = if (ofSpace) id("space") else null), faces, actions, ofSpace, searched = searched)

  // The list searched (search spec 4.7, table 2): the people and pets row, and those whose name matches, in the page's order.
  @Test fun searched() = picture("people-searched") { People(searched = "o") }

  @Test fun searchedDark() = picture("people-searched-dark", dark = true) { People(searched = "o") }

  @Test fun searchedLargeText() = picture("people-searched-font-150", fontScale = 1.5f) { People(searched = "o") }

  @Test fun searchedNobody() = picture("people-searched-none") { People(searched = "zzz") }

  @Test fun everybody() = picture("people") { People() }

  @Test fun everybodyDark() = picture("people-dark", dark = true) { People(query = PeopleQuery(filter = PeopleFilter.People)) }

  @Test fun everybodyRightToLeft() = picture("people-rtl", language = "ar") { People() }

  @Test fun everybodyLargestFont() = picture("people-font-200", fontScale = 2f, language = "de") { People() }

  @Test fun everybodyLying() = picture("people-lying", PhoneLying) { People() }

  @Test fun everybodyTablet() = picture("people-tablet", Tablet) { People() }

  @Test fun offlineAsTheyWere() = picture("people-offline") { People(people(*all.toTypedArray(), error = AppError.Unreachable, origin = de.opennoodle.gallery.core.api.PeopleOrigin.Device, readAt = null), online = false) }

  @Test fun spaceOfAViewer() = picture("people-space-viewer") { People(people(*all.map { it.copy(ref = PersonRef(it.ref.id, id("space"))) }.toTypedArray()), ofSpace = true, role = SpaceRole.Viewer) }

  @Test fun loading() = picture("people-loading") { People(PeopleList(isRefreshing = true)) }

  @Test fun nobody() = picture("people-empty") { People(people(), ofSpace = true) }

  @Test fun missing() = picture("people-missing") { People(PeopleList(error = AppError.Unreachable), online = false, ofSpace = true) }

  private val personActions = object : PersonActions {
    override suspend fun name(person: PersonRef, name: String): AppError? = null
    override suspend fun birthday(person: PersonRef, day: LocalDate): AppError? = null
    override suspend fun details(rows: List<RowKey>) = emptyList<AssetDetails>()
    override fun retry() = Unit
    override fun back() = Unit
  }

  @Composable
  private fun Person(photos: PhotosState = PhotosState.Photos(snapshot(40), 1), person: de.opennoodle.gallery.core.api.Person? = person("Grandma", birth = LocalDate.of(1941, 5, 6)), error: AppError? = null, online: Boolean = true, role: SpaceRole = SpaceRole.Editor) =
    PersonScreen(
      PersonState(PersonDetails(person, error), photos, EditRules(context(online), mapOf(id("space") to space("space", role)))), DrawnFaces(), PlainGrid { throw ImageError.Missing() },
      personActions, today = LocalDate.of(2026, 12, 1),
    )

  @Test fun person() = picture("person") { Person() }

  @Test fun personUnnamedDark() = picture("person-unnamed-dark", dark = true) { Person(person = person("x", "")) }

  @Test fun personRightToLeft() = picture("person-rtl", language = "ar") { Person() }

  @Test fun personLargestFont() = picture("person-font-200", fontScale = 2f, language = "de") { Person(person = person("x", "Benjamin of the long and very old name", birth = LocalDate.of(2025, 5, 6))) }

  @Test fun personTablet() = picture("person-tablet", Tablet) { Person() }

  @Test fun personLying() = picture("person-lying", PhoneLying) { Person() }

  @Test fun personWithoutPhotos() = picture("person-empty") { Person(PhotosState.Empty) }

  @Test fun personOffline() = picture("person-photos-missing") { Person(PhotosState.Missing(AppError.Unreachable), online = false) }

  @Test fun personGone() = picture("person-gone") { Person(PhotosState.Loading, null, AppError.Gone) }

  @Test fun shelf() = picture("shelf", DpSize(Phone.width, androidx.compose.ui.unit.Dp(200f))) { PeopleShelf(peopleState(people(*all.toTypedArray())), faces, { }, { }) }

  @Test fun options() = picture("options", DpSize(Phone.width, androidx.compose.ui.unit.Dp(200f))) { OptionsContent(false, false, { }, { }) }
}
