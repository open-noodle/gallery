package de.opennoodle.gallery.bench.host

import android.annotation.SuppressLint
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.Point
import de.opennoodle.gallery.bench.probe.ScenesBuilder
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.CameraMakeOption
import de.opennoodle.gallery.core.rest.search.CameraModelOption
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.CountryOption
import de.opennoodle.gallery.core.rest.search.MediaTypeOption
import de.opennoodle.gallery.core.rest.search.MonthCount
import de.opennoodle.gallery.core.rest.search.OptionsPart
import de.opennoodle.gallery.core.rest.search.PersonOption
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.RatingOption
import de.opennoodle.gallery.core.rest.search.SearchAvailability
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchKind
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchPage
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.TagOption
import de.opennoodle.gallery.feature.search.SearchModel
import de.opennoodle.gallery.feature.search.SearchBar
import de.opennoodle.gallery.feature.search.SearchControls
import de.opennoodle.gallery.feature.search.SearchMessages
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.ui.timeline.GridPictures
import de.opennoodle.gallery.ui.timeline.GridRoom
import de.opennoodle.gallery.ui.timeline.Timeline
import de.opennoodle.gallery.ui.timeline.TimelineOptions
import de.opennoodle.gallery.ui.timeline.rememberTimelineState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Search, in place of the grid while its scenes run: a page's grid showing the search's answer with the real field over it (slice
 * 21b), over a server that answers in a few milliseconds with a library of 20,000 photos, its pictures through the app's own pipeline.
 */
class SearchStage(private val activity: ComponentActivity, private val stage: FrameLayout, private val grid: View, private val images: Images) {
  private var view: ComposeView? = null
  private var scope: CoroutineScope? = null
  private var model: SearchModel? = null
  /** Made for each showing and closed when it ends, as the app does: what it holds is pictures the GPU has copies of. */
  private var pictures: GridPictures? = null

  private object Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) = state.update(edit)
  }

  /** As many photos as the filters leave: fewer for each one. */
  private class Server : SearchServer {
    private fun size(p: SearchParams): Int = listOfNotNull(p.country, p.city, p.make, p.minRating, p.tagIds, p.personIds, p.takenAfter).fold(20_000) { n, _ -> n / 6 } +
      if (p.query != null) 400 else 0

    override suspend fun capabilities() = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = true, ocr = true)

    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>): OptionsPart {
      delay(12)
      val n = size(params)
      val all = SearchAvailability(true, true, true, true, true, true, true, true, true, true, true)
      return when (dimensions.singleOrNull()) {
        null -> OptionsPart(availability = all)
        SearchDimension.Total -> OptionsPart(total = n)
        SearchDimension.Time -> OptionsPart(months = (0 until 120).map { MonthCount(2026 - it / 12, 12 - it % 12, n / 120 + it % 7) })
        SearchDimension.People -> OptionsPart(people = NAMES.mapIndexed { i, name -> PersonOption("person:${UUID(9, i.toLong())}", name, n / (i + 2), profileId = "${UUID(9, i.toLong())}", profileType = "user-person") })
        SearchDimension.Tags -> OptionsPart(tags = TAGS.mapIndexed { i, tag -> TagOption("${UUID(8, i.toLong())}", tag, n / (i + 3)) })
        SearchDimension.Places -> OptionsPart(countries = COUNTRIES.mapIndexed { i, c -> CountryOption(c, n / (i + 2), CITIES.map { city -> CityOption("$city $i", n / (i + 9)) }) })
        SearchDimension.Cameras -> OptionsPart(cameras = MAKES.mapIndexed { i, m -> CameraMakeOption(m, n / (i + 2), listOf(CameraModelOption("$m One", n / (i + 4)), CameraModelOption("$m Two", n / (i + 5)))) })
        SearchDimension.Ratings -> OptionsPart(ratings = (1..5).map { RatingOption(it, n / (it + 3)) })
        SearchDimension.MediaTypes -> OptionsPart(mediaTypes = listOf(MediaTypeOption(SearchKind.Image, n * 9 / 10), MediaTypeOption(SearchKind.Video, n / 10)))
      }
    }

    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()

    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean): List<SearchBucket> {
      delay(25)
      val n = size(params)
      return (0 until 120).map { SearchBucket("%04d-%02d-01".format(2026 - it / 12, 12 - it % 12), n / 120) }
    }

    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean): List<SearchHit> {
      delay(30)
      val n = size(params) / 120
      val base = month.take(4).toLong() * 100 + month.substring(5, 7).toLong()
      return List(n) { i -> hit(base * 10_000 + i, month) }
    }

    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int): SearchPage {
      delay(60)
      return SearchPage(List(size) { i -> hit(page * 1_000L + i, "2025-06-01") }, if (page < 4) page + 1 else null)
    }

    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = smart(params, page, order, size)
    override suspend fun statistics(params: SearchParams): Int? = null

    private fun hit(n: Long, month: String) = SearchHit(
      "${UUID(0x5EA4L shl 8 or 1, n)}", null, n % 23 == 0L, java.time.LocalDate.parse(month).plusDays(n % 27).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(),
      n % 11 == 0L, null, null, null, "timeline", 1f,
    )
  }

  fun show() {
    grid.visibility = View.GONE
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { this.scope = it }
    pictures = GridPictures(images) { rows -> model?.index?.value?.details(rows).orEmpty() }
    model = SearchModel(SearchScope.Photos(), Server(), scope, SearchState(), Settings, "bench", MutableStateFlow(true))
    view = ComposeView(activity).also {
      stage.addView(it)
      it.setContent { Content(model!!) }
    }
  }

  /** The Filters page over the results, in edit mode (slice 21f), for a widget carried about it. */
  private fun showFilters() {
    grid.visibility = View.GONE
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { this.scope = it }
    val model = SearchModel(SearchScope.Photos(), Server(), scope, SearchState(), Settings, "bench", MutableStateFlow(true)).also { this.model = it }
    view = ComposeView(activity).also {
      stage.addView(it)
      it.setContent {
        ProvideStrings(rememberStringsLoader()) {
          GalleryTheme { SearchControls(model, {}, androidx.compose.ui.Modifier.fillMaxSize(), filtersOpened = true, filtersEditing = true) }
        }
      }
    }
  }

  /** A text field and nothing else, at the place of search's. */
  private fun showPlainField() {
    grid.visibility = View.GONE
    view = ComposeView(activity).also {
      stage.addView(it)
      it.setContent {
        GalleryTheme {
          var text by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
          androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().safeDrawingPadding()) {
            androidx.compose.foundation.text.BasicTextField(text, { text = it }, androidx.compose.ui.Modifier.fillMaxWidth().padding(top = 40.dp).testTag("plain-field"))
          }
        }
      }
    }
  }

  fun hide() {
    view?.let(stage::removeView)
    view = null
    model?.close()
    model = null
    pictures?.close()
    pictures = null
    scope?.cancel()
    grid.visibility = View.VISIBLE
  }

  /** A filter of the next kind, as a sheet would set it. */
  fun ask(round: Int) {
    model?.update {
      when (round % 4) {
        0 -> it.place(PlacePick(COUNTRIES[round % COUNTRIES.size]))
        1 -> it.minRating(3)
        2 -> it.place(null)
        else -> it.cleared()
      }
    }
  }

  // As the harness's fingers: to the activity itself, since what comes through the window is taken for a person's.
  @SuppressLint("RestrictedApi")
  private fun key(code: Int) {
    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
  }

  @Composable
  private fun Content(model: SearchModel) {
    ProvideStrings(rememberStringsLoader()) {
      GalleryTheme {
        val index by model.index.collectAsState()
        val shown by (index?.state ?: remember { MutableStateFlow(TimelineState.Loading) }).collectAsState()
        val timeline = rememberTimelineState()
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
          Timeline(
            timeline, (shown as? TimelineState.Ready)?.snapshot, pictures!!, index?.results?.round ?: 0, androidx.compose.ui.Modifier.fillMaxSize(),
            GridRoom(bottomInset = 96.dp), TimelineOptions(isSelectable = false),
          )
          SearchMessages(model)
          SearchBar(model, onClose = {}, modifier = androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
        }
      }
    }
  }

  fun scenes(to: ScenesBuilder) = with(to) {
    // The field is at the bottom, where the dock was.
    // The field as drawn: the search's own, or the plain one of the control.
    val field = { tagged(stage, "search-field") ?: tagged(stage, "plain-field") ?: Point(stage.width * .4f, stage.height - stage.resources.displayMetrics.density * 72) }
    // Opening: the entrance and the first answer, each time anew.
    scene("search open", Kind.TRANSITION) {
      repeat(3) {
        show()
        pause(1500)
        hide()
        pause(400)
      }
    }
    step {
      show()
      pause(2000)
    }
    // The keyboard coming and going, which is the system's and Compose's as much as ours.
    scene("search keyboard", Kind.TRANSITION) {
      repeat(3) {
        tap(field())
        pause(900)
        // The focus goes with a tap on the photos, which open nothing here.
        tap(screen.at(.5f, .4f))
        pause(900)
      }
    }
    step {
      tap(field())
      pause(1500)
    }
    // What typing offers, a key every 150 ms, and taking it back, with the keyboard already up.
    scene("search type", Kind.TRANSITION) {
      repeat(2) {
        for (code in listOf(KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_Y, KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_T)) {
          key(code)
          pause(150)
        }
        repeat(4) {
          key(KeyEvent.KEYCODE_DEL)
          pause(120)
        }
      }
    }
    step {
      tap(screen.at(.5f, .4f))
      pause(900)
      hide()
      showPlainField()
      pause(1500)
      tap(field())
      pause(1500)
    }
    // The control: the same keys into a field alone on the screen, with the same keyboard up.
    scene("plain field type", Kind.TRANSITION) {
      repeat(2) {
        for (code in listOf(KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_Y, KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_T)) {
          key(code)
          pause(150)
        }
        repeat(4) {
          key(KeyEvent.KEYCODE_DEL)
          pause(120)
        }
      }
    }
    step {
      hide()
      show()
      pause(1500)
    }
    // New questions: the photos of each answer replace the last, at the top.
    scene("search results", Kind.TRANSITION) {
      repeat(8) { round ->
        ask(round)
        pause(900)
      }
    }
    step {
      ask(1)
      pause(1500)
    }
    scene("search fling", Kind.GRID) { flings(5) }
    step {
      hide()
      // The layout the scene starts from, each time.
      Settings.change { it.copy(search = it.search.copy(searchLayout = null)) }
      showFilters()
      pause(1500)
    }
    // Edit mode (21f): a widget held, carried down across the others and back, the gap moving and the grid reflowing under it.
    scene("filters edit drag", Kind.TRANSITION) {
      // People in the first-run layout, under the quick filters of edit mode, and a place in Places below it.
      // Where the layout draws them on this device (a tablet puts them side by side), found once, as the scene starts.
      val people = tagged(stage, "widget-people") ?: Point(dp(100f), dp(420f))
      val below = tagged(stage, "widget-places") ?: Point(dp(100f), dp(600f))
      repeat(3) {
        longPressDrag(people, below, 900)
        pause(700)
        longPressDrag(below, people, 900)
        pause(700)
      }
    }
    step { hide() }
  }

  private companion object {
    val NAMES = listOf("Anna", "Ben", "Clara", "David", "Eva", "Felix", "Greta", "Hugo", "Ida", "Jonas", "Kim", "Lena")
    val TAGS = listOf("beach", "food", "family", "Travel", "Travel/Coast", "Travel/Mountains", "work", "snow", "garden", "city")
    val COUNTRIES = listOf("Japan", "Portugal", "France", "Germany", "Spain", "Italy", "Norway", "Chile")
    val CITIES = listOf("North", "South", "East", "West")
    val MAKES = listOf("Apple", "Sony", "Fujifilm", "Canon", "Google", "Nikon", "Leica")
  }
}
