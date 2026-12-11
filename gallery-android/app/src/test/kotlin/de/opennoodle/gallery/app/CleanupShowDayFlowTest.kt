package de.opennoodle.gallery.app

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.CleanupSettings
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.cleanup.CalendarDay
import de.opennoodle.gallery.core.rest.cleanup.CleanupActions
import de.opennoodle.gallery.core.rest.cleanup.CleanupCalendar
import de.opennoodle.gallery.core.rest.cleanup.CleanupFilters
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.CleanupPhoto
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.CleanupServer
import de.opennoodle.gallery.core.rest.cleanup.MarksStore
import de.opennoodle.gallery.core.rest.cleanup.PhotoDetails
import de.opennoodle.gallery.core.rest.cleanup.ResolveGroup
import de.opennoodle.gallery.core.rest.cleanup.RewindYear
import de.opennoodle.gallery.core.rest.cleanup.ServerKind
import de.opennoodle.gallery.core.rest.cleanup.SessionKey
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.OptionsPart
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.SearchSpaces
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.TypingAction
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.standard
import de.opennoodle.gallery.feature.cleanup.CleanupPictures
import de.opennoodle.gallery.feature.cleanup.SessionNav
import de.opennoodle.gallery.feature.cleanup.SessionPage
import de.opennoodle.gallery.feature.search.PageSearch
import de.opennoodle.gallery.feature.search.SearchModel
import de.opennoodle.gallery.feature.search.SearchSession
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Rule as JRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Cleanup's "Show that day" (search spec 4.5 "Entry points", D14), end to end across the real seams: the real rewind page over the
 * cleanup hub, a photo's details sheet, the row App lends it ([showDayOf]) opening the Library search as every entry point does
 * ([PageSearch.library], as `searchLibrary` calls it), and the [SearchSession] following the navigation to a server that is asked for
 * that day alone.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class CleanupShowDayFlowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  @get:JRule val folder = TemporaryFolder()

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val hubScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

  @After
  fun end() {
    work.cancel()
    hubScope.cancel()
  }

  private val me = RemoteId(0x39, 1)
  private val zone: ZoneId = ZoneId.of("Europe/Berlin")

  /** A photo of 15 August 2022, half past eleven at night where it was taken: its own clock's day, not UTC's. */
  private fun photo(n: Long, year: Int) =
    CleanupPhoto(RemoteId(5, n), false, "IMG_$n.jpg", "$year-08-15T23:30:00.000Z", 4000, 3000, null, 2_000_000, false, false, "Lisbon", false)

  /** Today's rewind of 15 August: two photos of 2022. Anything else of the server's fails the test. */
  private inner class Cleanup : CleanupServer {
    override suspend fun calendar() = CleanupCalendar(listOf(CalendarDay(815, 2, false)), 5, 0)
    override suspend fun rewindYears(monthDay: Int) = if (monthDay == 815) listOf(RewindYear(2022, 2)) else emptyList()
    override suspend fun rewindPhotos(monthDay: Int, year: Int) = if (monthDay == 815 && year == 2022) listOf(photo(1, 2022), photo(2, 2022)) else emptyList()
    override suspend fun details(id: RemoteId) = PhotoDetails(camera = "Pixel 8", fileName = "IMG.jpg")
    override suspend fun albumsOf(id: RemoteId) = emptyList<String>()
    override suspend fun page(queue: CleanupQueue, cursor: String?, limit: Int, filters: CleanupFilters?) = error("not in this test")
    override suspend fun count(queue: CleanupQueue, filters: CleanupFilters?) = error("not in this test")
    override suspend fun trash() = error("not in this test")
    override suspend fun commit(queue: CleanupQueue, trash: List<RemoteId>, favorite: List<RemoteId>, keep: List<RemoteId>, completeMonthDay: Int?) = error("not in this test")
    override suspend fun lookup(ids: List<RemoteId>) = error("not in this test")
    override suspend fun duplicates() = error("not in this test")
    override suspend fun resolve(groups: List<ResolveGroup>) = error("not in this test")
    override suspend fun dismiss(group: RemoteId) = error("not in this test")
  }

  private object Actions : CleanupActions {
    override suspend fun restore(ids: List<RemoteId>): AppError? = error("not in this test")
    override suspend fun stack(ids: List<RemoteId>): AppError? = error("not in this test")
  }

  /** The Library's search: what it was asked. */
  private class Library : SearchServer {
    val asked = CopyOnWriteArrayList<SearchParams>()

    override suspend fun capabilities() = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = true)
    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>) = OptionsPart().also { asked += params }
    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean) = emptyList<SearchBucket>().also { asked += params }
    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean) = emptyList<SearchHit>()
    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int) = de.opennoodle.gallery.core.rest.search.SearchPage(emptyList(), null)
    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = de.opennoodle.gallery.core.rest.search.SearchPage(emptyList(), null)
    override suspend fun statistics(params: SearchParams): Int? = null
  }

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  /** Pages' own photos: none here. */
  private object Nothing : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = object : TimelineSource {
      override val scope = scope
      override val capabilities = setOf(TimelineCapability.Days)
      override val state: StateFlow<TimelineState> = MutableStateFlow(TimelineState.Ready(IndexSnapshot(1, 0, null, LongArray(0), IntArray(0), IntArray(0), IntArray(0), IntArray(0))))
      override val changes = emptyFlow<RowChange>()
      override suspend fun details(rows: Collection<RowKey>) = emptyList<de.opennoodle.gallery.core.api.AssetDetails>()
      override fun refresh() = Unit
    }

    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private var navigation by mutableStateOf(Navigation())

  /**
   * Given a search open on the Photos tab and the Library's rewind of 15 August, when a photo's details are opened and Show that day
   * is tapped, then the Library is searched on the Photos tab's first page in place of the search that was open, with When set to the
   * day the photo was taken by its own clock and nothing else, and the server is asked for that day.
   */
  @Test
  fun `show that day searches the Library for the day the photo was taken`() {
    val library = Library()
    val pages = PageTimelines(Nothing, work)
    val settings = Settings()
    val session = SearchSession(
      work, pages,
      open = { scope, state, warmed, inside ->
        SearchModel(scope, library, inside, state, settings, "$me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, zone = zone, timing = SearchTiming(0, 0), warmed = warmed)
      },
      typing = TypingModel(work).apply { actions = TypingAction.standard },
      clearSelection = {},
    )
    // A search open already, of something else; Cleanup on the Library tab.
    val open = PageSearch.library(Navigation(), Policy(), LibraryView.Both, "$me", de.opennoodle.gallery.core.rest.search.SearchStart(SearchState().submit("beach")), SearchSpaces())!!
    navigation = open.copy(tab = Tab.Library).push(Route.Cleanup).push(Route.CleanupRewind(815))
    val hub = CleanupHub(hubScope, Cleanup(), MarksStore({ folder.root }, Dispatchers.Unconfined), RemoteId(0x39, 999), { ServerKind.Gallery }, { true })
    hub.probe()
    val showDay = showDayOf({ change -> navigation = change(navigation) }) { now, start -> PageSearch.library(now, Policy(), LibraryView.Both, "$me", start, SearchSpaces()) }
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(412.dp, 915.dp))) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme {
              LaunchedEffect(navigation.search) { session.follow(navigation.search) }
              val pageScope = rememberCoroutineScope()
              val rewind = remember { hub.session(SessionKey(CleanupQueue.Rewind, 815), Actions, null, {}, on = pageScope) }
              var cleanup by remember { mutableStateOf(CleanupSettings(overlaySeen = true, seriesOverlaySeen = true, gridHintSeen = true)) }
              SessionPage(rewind, hub, cleanup, { edit -> cleanup = edit(cleanup) }, CleanupPictures.None, SessionNav({}, {}, showDay = showDay))
            }
          }
        }
      }
    }
    compose.waitForIdle()
    compose.waitUntil(5_000) { session.model.value?.state?.value?.query != de.opennoodle.gallery.core.rest.search.Query.None }

    compose.onAllNodes(hasTestTag("card") and hasClickAction()).onFirst().performClick()
    compose.onNodeWithTag("details-show-day").performClick()

    val day = LocalDate.of(2022, 8, 15)
    val at = navigation.search!!
    assertEquals(Tab.Photos, navigation.tab)
    assertEquals("the Photos tab's first page, the pages above it closed", emptyList<Any>(), navigation.pages)
    assertEquals(SearchScope.Photos(LibraryView.Both), PageSearch.scopeOf(at))
    assertEquals(SearchState().date(DateFilter.Custom(day.toEpochDay(), day.toEpochDay())), PageSearch.stateOf(at))
    compose.waitUntil(5_000) { session.model.value?.state?.value == PageSearch.stateOf(at) }
    // The server compares wall clocks (`localTakenRange`): midnight of the day and of the next, as UTC.
    compose.waitUntil(5_000) { library.asked.any { it.takenAfter != null } }
    val asked = library.asked.last { it.takenAfter != null }
    assertEquals(day.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(), asked.takenAfter)
    assertEquals(day.plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(), asked.takenBefore)
    assertEquals("not the beach", null, asked.query)

    // Ending the search (✕ or Back, both Navigation.endSearch) goes back to the rewind it was started from, the Library tab's pages
    // as they were, and the session lets the search go (search spec 4.5).
    val left = navigation
    compose.runOnIdle { navigation = navigation.endSearch() }
    compose.waitForIdle()
    compose.waitUntil(5_000) { session.model.value == null }
    assertEquals(Tab.Library, navigation.tab)
    assertEquals(listOf(Route.Cleanup, Route.CleanupRewind(815)), navigation.pages.map { it.route })
    assertEquals("Back the same", navigation, left.back())
  }
}
