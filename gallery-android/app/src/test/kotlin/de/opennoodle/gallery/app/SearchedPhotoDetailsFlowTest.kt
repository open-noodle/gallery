package de.opennoodle.gallery.app

import android.graphics.Bitmap
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerContext
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.core.api.facts
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.search.Results
import de.opennoodle.gallery.core.rest.search.ResultsSource
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.feature.search.ResultsIndex
import de.opennoodle.gallery.feature.viewer.ActOutcome
import de.opennoodle.gallery.feature.viewer.ClipSources
import de.opennoodle.gallery.feature.viewer.DetailsSource
import de.opennoodle.gallery.feature.viewer.PhotoDetails
import de.opennoodle.gallery.feature.viewer.ViewerAct
import de.opennoodle.gallery.feature.viewer.ViewerActions
import de.opennoodle.gallery.feature.viewer.ViewerOverlay
import de.opennoodle.gallery.feature.viewer.ViewerPicture
import de.opennoodle.gallery.feature.viewer.ViewerPictures
import de.opennoodle.gallery.feature.viewer.ViewerStage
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
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * A search result's details end to end across the real seams: a month of a browse answer as the server sends it, the real index over
 * it, shown on the page it was searched on, the real viewer opened from that page, and the real details sheet.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class SearchedPhotoDetailsFlowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  @After
  fun end() = work.cancel()

  private val me = RemoteId(0x77, 1)
  private val asset = RemoteId(0x1000, 1)

  /** As `/timeline/bucket` has it: no name, no size. */
  private val hit = SearchHit(
    "$asset", "$me", false, 1_717_408_800_000, false, null, null, null, "timeline", 1.5f, takenAt = 1_717_408_800_000,
  )

  /** The same photo as it was synced. */
  private val synced = AssetDetails(
    AssetRef(RowKey(0, 7), asset), me, AssetKind.Image, "IMG_0001.jpg", 1_717_408_800_000, 1_717_408_800_000, 3000, 2000, null, false, false, null, false, false,
    AssetVisibility.Timeline, null, null, null, null, null, null, 0,
  )

  private inner class Phone : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = object : TimelineSource {
      override val scope = scope
      override val capabilities = emptySet<TimelineCapability>()
      override val state = MutableStateFlow<TimelineState>(
        TimelineState.Ready(IndexSnapshot(1, 1, null, longArrayOf(7), intArrayOf(19_877), IntArray(1), IntArray(1), intArrayOf(0))),
      )
      override val changes = emptyFlow<RowChange>()
      override suspend fun details(rows: Collection<RowKey>) = listOf(synced).filter { it.ref.row in rows }
      override fun refresh() = Unit
    }

    override suspend fun rowOf(asset: RemoteId): RowKey? = synced.ref.row.takeIf { asset == synced.ref.remote }
  }

  private object Pictures : ViewerPictures {
    override suspend fun load(photo: AssetDetails, purpose: ImagePurpose, side: Int) = ViewerPicture(Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888), true)
  }

  private inner class Actions : ViewerActions {
    override fun context(photo: AssetDetails, origin: ViewerOrigin) = ViewerContext(photo.facts(), me, origin)
    override fun handles(action: ViewerAction) = action == ViewerAction.OpenInfo
    override fun handles(button: ViewerButton) = false
    override fun mayFavorite(photo: AssetDetails, origin: ViewerOrigin) = false
    override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome = ActOutcome.Done
  }

  /**
   * Given a photo found by the person on it, when it is opened from the results and its details are, then they have its file name and
   * its size, as when it is opened from the Library.
   */
  @Test
  fun `the details of a photo opened from a search have its file name and size`() {
    val pages = PageTimelines(Phone(), work)
    pages.of(PAGE).open(TimelineScope.Main())
    val results = Results(source = ResultsSource.Timeline, buckets = listOf(SearchBucket("2024-06-01", 1)), total = 1, forState = SearchState(), round = 1)
    val index = ResultsIndex(results, work) { listOf(hit) }
    pages.show(PAGE, index)
    val stage = ViewerStage(work, pages.viewing(), Pictures, ClipSources.None, Actions(), MutableStateFlow(true), MutableStateFlow(ViewerSettings()), { 1080 })
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(412.dp, 915.dp))) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme { ViewerOverlay(stage, { }, immersive = false, details = { PhotoDetails(it, DetailsSource.None) }) }
          }
        }
      }
    }
    // Its month is read: until then the photo is not in the list, and a viewer opened on it closes.
    until { index.shownIds() == listOf(asset) }
    compose.runOnIdle { stage.open(TimelineScope.Main(), ResultsIndex.keyOf(hit)!!) }
    until { compose.onAllNodesWithTag("viewer-menu").fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:OpenInfo").performClick()
    compose.waitForIdle()
    val file = hasAnyAncestor(hasTestTag("details-file"))
    compose.onNode(file and hasText("IMG_0001.jpg"), useUnmergedTree = true).assertExists()
    compose.onNode(file and hasText("3000 × 2000"), useUnmergedTree = true).assertExists()
  }

  /** The index paces its lists on the main looper, whose clock only moves when it is told to. */
  private fun until(condition: () -> Boolean) = compose.waitUntil(5_000) {
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    condition()
  }

  private companion object {
    const val PAGE = 4
  }
}
