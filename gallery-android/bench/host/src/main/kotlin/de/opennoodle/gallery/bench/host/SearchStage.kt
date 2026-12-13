package de.opennoodle.gallery.bench.host

import android.annotation.SuppressLint
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.Point
import de.opennoodle.gallery.bench.probe.ScenesBuilder
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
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
import de.opennoodle.gallery.core.rest.search.SearchScopeEntry
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.TagOption
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import kotlinx.coroutines.delay
import java.util.UUID

/**
 * Search as the app draws it: opened on the Photos tab of [BenchApp] as the dock's Search opens it, its answers shown in
 * that tab's own grid in place of its photos, and over them the search's own chrome, the one the app's shell draws. The server answers
 * in a few milliseconds with a library of 20,000 photos; every picture comes through the app's own pipeline.
 */
class SearchStage(private val activity: ComponentActivity, private val app: BenchApp) {
  private val stage: View get() = app.view.rootView
  /** The control's field, alone on the screen in the app's place. */
  private var plain: ComposeView? = null

  /** As many photos as the filters leave: fewer for each one. */
  class Server : SearchServer {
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

  /** Opens a search, as the dock's Search does. */
  fun show() {
    app.navigation = app.startSearch(app.navigation, Policy())
  }

  /** Ends it, as its ✕ does. */
  fun hide() {
    app.navigation = app.navigation.endSearch()
  }

  /** A text field and nothing else, at the place of search's; the app is not drawn meanwhile. */
  private fun showPlainField() {
    app.view.visibility = View.GONE
    plain = ComposeView(activity).also {
      activity.addContentView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
      it.setContent {
        GalleryTheme {
          var text by remember { mutableStateOf("") }
          Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            BasicTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 40.dp).testTag("plain-field"))
          }
        }
      }
    }
  }

  private fun hidePlainField() {
    plain?.let {
      (it.parent as? FrameLayout)?.removeView(it)
      it.disposeComposition()
    }
    plain = null
    app.view.visibility = View.VISIBLE
  }

  /** A filter of the next kind, as a sheet would set it. */
  fun ask(round: Int) {
    app.session?.model?.value?.update {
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

  fun scenes(to: ScenesBuilder) = with(to) {
    // The field as drawn: the search's own, or the plain one of the control.
    val field = { tagged(stage, "search-field") ?: tagged(stage, "plain-field") ?: Point(stage.width * .4f, stage.height - stage.resources.displayMetrics.density * 72) }
    // What takes the keyboard away while typing: the button in the place of ✕. Without it nothing is typed and there is no keyboard
    // to hide; a tap in its stead would land on the photos under typing's panel and open one, which every later scene then lies under.
    val hideKeyboard = { tagged(stage, "search-hide-keyboard") }
    // The Photos tab in the shell, as it stands before Search is tapped.
    step {
      app.reset()
      pause(2500)
    }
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
        hideKeyboard()?.let { tap(it) }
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
      hideKeyboard()?.let { tap(it) }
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
      hidePlainField()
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
      // Ended before the next opens: a search opened in the same frame would be taken for the same one.
      pause(600)
      // The layout the scene starts from, each time.
      app.settings.change { it.copy(search = it.search.copy(searchLayout = null)) }
      app.filtersAtStart = true
      show()
      pause(1500)
      // Both widgets placed in sight before the scene looks for them: a fallback point lands on nothing, and the drag then renders
      // nothing at all. Said in the log when it does not happen, so a failed run tells why.
      val placed = await(5_000) { tagged(stage, "widget-people") != null && tagged(stage, "widget-places") != null }
      if (!placed) android.util.Log.w("gallery-bench", "filters edit drag: widgets not in sight, people=${tagged(stage, "widget-people")} places=${tagged(stage, "widget-places")} filters=${tagged(stage, "filters-page")}")
    }
    // Edit mode: a widget held, carried down across the others and back, the gap moving and the grid reflowing under it.
    scene("filters edit drag", Kind.TRANSITION) {
      // People in the first-run layout, under the quick filters of edit mode, and a place in Places below it.
      // Where the layout draws them on this device (a tablet puts them side by side), found once, as the scene starts.
      val people = tagged(stage, "widget-people") ?: Point(dp(100f), dp(420f))
      val below = tagged(stage, "widget-places") ?: Point(dp(100f), dp(600f))
      android.util.Log.i("gallery-bench", "filters edit drag: from $people to $below")
      repeat(3) {
        longPressDrag(people, below, 900)
        pause(700)
        longPressDrag(below, people, 900)
        pause(700)
      }
    }
    step {
      hide()
      app.filtersAtStart = false
      pause(600)
    }
  }

  companion object {
    private val NAMES = listOf("Anna", "Ben", "Clara", "David", "Eva", "Felix", "Greta", "Hugo", "Ida", "Jonas", "Kim", "Lena")
    private val TAGS = listOf("beach", "food", "family", "Travel", "Travel/Coast", "Travel/Mountains", "work", "snow", "garden", "city")
    private val COUNTRIES = listOf("Japan", "Portugal", "France", "Germany", "Spain", "Italy", "Norway", "Chile")
    private val CITIES = listOf("North", "South", "East", "West")
    private val MAKES = listOf("Apple", "Sony", "Fujifilm", "Canon", "Google", "Nikon", "Leica")

    /** The account's albums and spaces, as typing's `/` rows and its matches show them, with covers. */
    val LISTS = (0 until 24).map { i ->
      val name = listOf("Kyoto", "Summer", "Garden", "Family", "Coast", "Snow")[i % 6] + " ${2020 + i / 6}"
      val cover = "${RemoteId(1, 1_000L + i * 37)}"
      if (i % 4 == 3) SearchScopeEntry(SearchScope.Space("${UUID(6, i.toLong())}", name), name, 300 + i, cover, 0x4250AFL, canAdd = true)
      else SearchScopeEntry(SearchScope.Album("${UUID(7, i.toLong())}", name), name, 40 + i, cover, canAdd = i % 2 == 0)
    }
  }
}
