package de.opennoodle.gallery.feature.places

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.MapSettings
import de.opennoodle.gallery.core.api.ThemeChoice
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.map.MarkerIndex
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", before: () -> Unit = { }, content: @Composable () -> Unit) {
    compose.setContent { Window(size, dark, fontScale, language, content) }
    compose.waitForIdle()
    before()
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private val server = MapServer("https://x/l", "https://x/d")
  private val berlin = GeoPoint(52.5, 13.4)
  private val cities = listOf("Berlin", "Llanfairpwllgwyngyllgogerychwyrndrobwllllantysiliogogoch", "München", "Paris", "Suva", "Zürich", "北京市")
  private val places = PlacesState(cities.mapIndexed { i, city -> place(city, (i * 37) % 90 + 1, row = i * 13L + 5) }, berlin, server)

  @Composable
  private fun Places(state: PlacesState = places, engine: FakeEngine = FakeEngine(), searched: String? = null) = PlacesScreen(state, engine, pictures, { }, { }, { }, searched = searched)

  // The list searched: a city by its country, which shows under it; the map gone while text is typed.
  private val countries = PlacesState(
    listOf("Berlin" to "Germany", "München" to "Germany", "Paris" to "France", "Zürich" to "Switzerland").mapIndexed { i, (city, country) -> place(city, i * 7 + 3, row = i * 13L + 5, country = country) },
    berlin, server,
  )

  @Test fun searched() = picture("places-searched") { Places(countries, searched = "germny") }
  @Test fun searchedDark() = picture("places-searched-dark", dark = true) { Places(countries, searched = "germny") }
  @Test fun searchedLargeText() = picture("places-searched-font-150", fontScale = 1.5f) { Places(countries, searched = "germny") }
  @Test fun searchedNothing() = picture("places-searched-none") { Places(countries, searched = "kyoto") }

  @Test fun list() = picture("places") { Places() }
  @Test fun listDark() = picture("places-dark", dark = true) { Places() }
  @Test fun listRightToLeft() = picture("places-rtl", language = "ar") { Places() }
  @Test fun listLargestFont() = picture("places-font-200", fontScale = 2f, language = "de") { Places() }
  @Test fun listTablet() = picture("places-tablet", Tablet) { Places() }
  @Test fun listLying() = picture("places-lying", PhoneLying) { Places() }
  @Test fun listOffline() = picture("places-offline") { Places(PlacesState(places.places, berlin, server.copy(isOnline = false)), FakeEngine().apply { picture = null }) }
  @Test fun listLoading() = picture("places-loading") { Places(PlacesState()) }
  @Test fun listEmpty() = picture("places-empty") { Places(PlacesState(emptyList(), null, server)) }
  @Test fun shelf() = picture("shelf", DpSize(Phone.width, 270.dp)) { Surface { PlacesShelf(places, FakeEngine(), { }, { }) } }

  @Composable
  private fun Place(photos: PhotosState = shown(40)) = PlaceScreen(
    PlaceState("Berlin", photos, berlin, server), PlainPhotos(pictures), { rows: List<RowKey> -> rows.map { details(it.low) } }, { }, { },
  )

  @Test fun place() = picture("place") { Place() }
  @Test fun placeRightToLeft() = picture("place-rtl-dark", language = "ar", dark = true) { Place() }
  @Test fun placeLargestFont() = picture("place-font-200", fontScale = 2f, language = "de") { Place() }
  @Test fun placeTablet() = picture("place-tablet", Tablet) { Place() }
  @Test fun placeEmpty() = picture("place-empty") { Place(shown(0)) }

  private val index = MarkerIndex(markers(berlin, GeoPoint(52.4, 13.3), GeoPoint(48.9, 2.3), GeoPoint(41.9, 12.5), GeoPoint(55.7, 12.6), GeoPoint(43.6, 1.4)))
  private val world = TimelineScope.Map(GeoBounds(40.0, 0.0, 60.0, 20.0))

  private val actions = object : MapActions {
    override fun shows(bounds: GeoBounds, zoom: Double) = Unit
    override fun choose(edit: (MapSettings) -> MapSettings) = Unit
    override suspend fun details(rows: List<RowKey>): List<AssetDetails> = rows.map { details(it.low) }
    override fun back() = Unit
  }

  private fun map(
    name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", online: Boolean = true, engine: FakeEngine = FakeEngine(),
    index: MarkerIndex = this.index, photos: PhotosState = shown(30, world), server: MapServer = this.server.copy(isOnline = online),
    searched: String? = null, places: Set<String>? = null,
  ) {
    val clusters = index.clusters(GeoBounds.World, 5.0)
    picture(name, size, dark, fontScale, language, before = { compose.waitUntil(10_000) { server.isOff || engine.content.markers.let { m -> m.size == clusters.size && m.all { it.id.endsWith("+") } } } }) {
      MapScreen(
        MapPageState(MapSettings(), server, index, clusters, photos, places), null, MapKit(engine, FakeWhereabouts(), { false }, { }), pictures, PlainPhotos(pictures), null, actions,
        searched = searched, onSearchEverywhere = { },
      )
    }
  }

  @Test fun map() = map("map")
  @Test fun mapDark() = map("map-dark", dark = true)
  @Test fun mapRightToLeft() = map("map-rtl", language = "ar")
  @Test fun mapLargestFont() = map("map-font-200", fontScale = 2f, language = "de")
  @Test fun mapTablet() = map("map-tablet", Tablet)
  @Test fun mapLying() = map("map-lying", PhoneLying, dark = true)
  @Test fun mapOffline() = map("map-offline", online = false, engine = FakeEngine(isMissing = true))
  @Test fun mapEmpty() = map("map-empty", index = MarkerIndex(markers()), photos = shown(0, world))
  @Test fun mapSearchedNone() = map("map-searched-none", index = MarkerIndex(markers()), photos = shown(0, world), searched = "dog", places = emptySet())
  @Test fun mapOff() = map("map-off", server = MapServer(isOff = true))

  @Composable
  private fun Settings(settings: MapSettings) = Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
    Box(Modifier.padding(top = 24.dp)) { MapSettingsContent(settings, { }, today = LocalDate.of(2026, 12, 1), zone = ZoneId.of("UTC")) }
  }

  private val low = DpSize(Phone.width, 640.dp)
  @Test fun settings() = picture("settings", low) { Settings(MapSettings(ThemeChoice.Dark, MapFilter(onlyFavorites = true, days = 30))) }
  @Test fun settingsRange() = picture("settings-range-dark", low, dark = true) { Settings(MapSettings(filter = MapFilter(partners = true, from = 1_767_222_000_000))) }
  @Test fun settingsLargestFont() = picture("settings-font-200-rtl", Phone, fontScale = 2f, language = "ar") { Settings(MapSettings()) }

  @Composable
  private fun Picker(start: GeoPoint?) = LocationPicker(rememberPick(start), MapKit(FakeEngine(), FakeWhereabouts(), { false }, { }), server, { }, { })

  @Test fun picker() = picture("picker") { Picker(berlin) }
  @Test fun pickerEmpty() = picture("picker-empty-font-200", fontScale = 2f, language = "de", dark = true) { Picker(null) }
  @Test fun pickerLying() = picture("picker-lying-rtl", PhoneLying, language = "ar") { Picker(berlin) }
}
