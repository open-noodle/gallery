package de.opennoodle.gallery.feature.cleanup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.CleanupSettings
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.CleanupPhoto
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.CleanupSeries
import de.opennoodle.gallery.core.rest.cleanup.RewindYear
import de.opennoodle.gallery.core.rest.cleanup.ServerKind
import de.opennoodle.gallery.core.rest.cleanup.SessionKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.TimeZone

/** The cleanup pages in their states, light and dark, right to left, at twice the font, on a tablet and lying. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()
  @get:Rule val folder = TemporaryFolder()

  @Before fun zone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

  private val server = FakeServer().apply {
    years = mapOf(815 to listOf(RewindYear(2022, 2), RewindYear(2019, 3)))
    photos = mapOf((815 to 2022) to listOf(photo(1, 2022), photo(2, 2022)), (815 to 2019) to listOf(photo(3, 2019, "São Paulo"), photo(4, 2019), photo(5, 2019)))
    pages = mapOf(CleanupQueue.Blurry to (10..19).map { photo(it) }, CleanupQueue.SpaceHogs to listOf(photo(30, size = 480L shl 20)))
    bursts = listOf(CleanupSeries(rid(100), listOf(photo(101), photo(102), photo(103)), setOf(rid(102))))
  }
  private val settings = CleanupSettings(overlaySeen = true, seriesOverlaySeen = true, gridHintSeen = true)
  private val hub by lazy {
    CleanupHub(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), server, marks(folder.root), rid(999), { ServerKind.Gallery }, { true }).also { it.probe() }
  }

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", before: () -> Unit = {}, content: @Composable () -> Unit) {
    compose.setContent { Window(size, dark, fontScale, language, content) }
    compose.waitForIdle()
    before()
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  @Composable
  private fun Overview(today: Int = 815) = OverviewPage(remember { hub.overview { today } }, hub, CleanupPictures.None, OverviewActions({}, {}, {}, { true }), {})

  @Composable
  private fun Rewind(s: CleanupSettings = settings) {
    val scope = rememberCoroutineScope()
    val session = remember { hub.session(SessionKey(CleanupQueue.Rewind, 815), FakeActions(), null, {}, on = scope) }
    SessionPage(session, hub, s, {}, CleanupPictures.None, SessionNav({}, {}))
  }

  @Composable
  private fun Queue(queue: CleanupQueue, s: CleanupSettings = settings) {
    val scope = rememberCoroutineScope()
    val session = remember { hub.session(SessionKey(queue), FakeActions(), s.filtersOf(queue), {}, on = scope) }
    SessionPage(session, hub, s, {}, CleanupPictures.None, SessionNav({}, {}))
  }

  @Composable
  private fun Bursts() {
    val scope = rememberCoroutineScope()
    SeriesPage(remember { hub.series(CleanupQueue.Bursts, FakeActions(), on = scope) }, hub, settings, {}, CleanupPictures.None, SessionNav({}, {}))
  }

  @Test fun overview() = picture("overview") { Overview() }
  @Test fun overviewDark() = picture("overview-dark", dark = true) { Overview() }
  @Test fun overviewRightToLeft() = picture("overview-rtl", language = "ar") { Overview() }
  @Test fun overviewLargestFont() = picture("overview-font-200", fontScale = 2f, language = "de") { Overview() }
  @Test fun overviewTablet() = picture("overview-tablet", Tablet) { Overview() }
  @Test fun overviewEmptyDay() = picture("overview-empty-day") { Overview(today = 101) }
  @Test fun overviewNeedsServer() = picture("overview-needs-server", before = {}) {
    server.years = emptyMap()
    val failing = remember {
      object : de.opennoodle.gallery.core.rest.cleanup.CleanupServer by server {
        override suspend fun rewindYears(monthDay: Int): List<RewindYear> = throw de.opennoodle.gallery.core.model.AppException(AppError.Offline)
      }
    }
    val h = remember { CleanupHub(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), failing, marks(folder.root), rid(999), { ServerKind.Gallery }, { true }) }
    OverviewPage(remember { h.overview { 815 } }, h, CleanupPictures.None, OverviewActions({}, {}, {}, null), {})
  }
  @Test fun deck() = picture("deck") { Rewind() }
  @Test fun deckDarkRightToLeft() = picture("deck-dark-rtl", dark = true, language = "ar") { Rewind() }
  @Test fun deckLying() = picture("deck-lying", DpSize(915.dp, 412.dp)) { Rewind() }
  @Test fun deckButtons() = picture("deck-buttons") { Rewind(settings.copy(buttons = true)) }
  @Test fun deckLesson() = picture("deck-lesson") { Rewind(settings.copy(overlaySeen = false)) }
  @Test fun rewindGrid() = picture("rewind-grid") { Rewind(settings.withGrid("rewind", true)) }
  @Test fun finish() = picture("finish", before = { compose.onNodeWithTag("trash").performClick(); compose.waitForIdle(); compose.onNodeWithTag("done").performClick() }) { Rewind() }
  @Test fun blurry() = picture("blurry") { Queue(CleanupQueue.Blurry) }
  @Test fun blurryGridTablet() = picture("blurry-grid-tablet", Tablet) { Queue(CleanupQueue.Blurry, settings.withGrid("blurry", true)) }
  @Test fun spaceHogs() = picture("space-hogs") { Queue(CleanupQueue.SpaceHogs) }
  @Test fun allClear() = picture("all-clear") { Queue(CleanupQueue.Screenshots) }
  @Test fun bursts() = picture("bursts") { Bursts() }
  @Test fun burstsLargestFont() = picture("bursts-font-200", fontScale = 2f) { Bursts() }
  @Test fun duplicatesVideo() = picture("duplicates-video") {
    server.duplicates = listOf(CleanupSeries(rid(200), listOf(photo(201).copy(isVideo = true), photo(202, size = 900_000).copy(isVideo = true, width = 1920, height = 1080)), setOf(rid(201))))
    val scope = rememberCoroutineScope()
    SeriesPage(remember { hub.series(CleanupQueue.Duplicates, FakeActions(), on = scope) }, hub, settings, {}, Drawn, SessionNav({}, {}))
  }
  @Test fun year() = picture("year") { YearPage(hub, 815, null, CleanupPictures.None, {}, {}, {}) }
  @Test fun month() = picture("month", dark = true) { YearPage(hub, 815, 8, CleanupPictures.None, {}, {}, {}) }
}

/** Hills under a sun, for where a picture has to be told from its card. */
private object Drawn : CleanupPictures by CleanupPictures.None {
  private val hills = ImageBitmap(400, 300).also { bitmap ->
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(400f, 300f)) {
      drawRect(Brush.verticalGradient(listOf(Color(0xFF7FB6E6), Color(0xFFF8D9A8))))
      drawCircle(Color(0xFFFFF1C4), 26f, Offset(300f, 90f))
      drawOval(Color(0xFF6E9C6B), Offset(-120f, 170f), Size(380f, 300f))
      drawOval(Color(0xFF3F6F57), Offset(120f, 200f), Size(420f, 300f))
    }
  }

  override fun known(photo: CleanupPhoto) = hills
}
