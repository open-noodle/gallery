package de.opennoodle.gallery.app

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.graphics.asImageBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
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
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.locked.LockedFolder
import de.opennoodle.gallery.core.rest.locked.PinAnswer
import de.opennoodle.gallery.core.rest.locked.PinFacts
import de.opennoodle.gallery.feature.locked.Biometrics
import de.opennoodle.gallery.feature.locked.BiometricsState
import de.opennoodle.gallery.feature.locked.LockedGuard
import de.opennoodle.gallery.feature.locked.LockedModel
import de.opennoodle.gallery.feature.locked.LockedPhotos
import de.opennoodle.gallery.feature.locked.LockedPictures
import de.opennoodle.gallery.feature.locked.LockedScreen
import de.opennoodle.gallery.feature.locked.LockedTransfers
import de.opennoodle.gallery.feature.locked.PlainLockedGrid
import de.opennoodle.gallery.feature.locked.ReadPin
import de.opennoodle.gallery.feature.locked.SavedPin
import de.opennoodle.gallery.feature.viewer.ActOutcome
import de.opennoodle.gallery.feature.viewer.ClipSources
import de.opennoodle.gallery.feature.viewer.ViewerAct
import de.opennoodle.gallery.feature.viewer.ViewerActions
import de.opennoodle.gallery.feature.viewer.ViewerOverlay
import de.opennoodle.gallery.feature.viewer.ViewerPicture
import de.opennoodle.gallery.feature.viewer.ViewerStage
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The locked folder with its viewer, end to end across the real seams: the folder's page and model, a tap on its grid, the real viewer
 * over its stage behind the guard, and the app's [LockedViewerActions]. Only the server, the photos and what hands files out are made up.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class LockedViewerFlowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  @After
  fun end() = work.cancel()

  private val me = RemoteId(0x77, 1)
  private val everything = Capabilities(Capability.entries.toSet(), true)

  /** With a copy on the phone, which nothing done here may touch or hand out. */
  private fun photo(n: Long) = AssetDetails(
    AssetRef(RowKey(0, n), RemoteId(1, n), DeviceKey("external_primary", "1", n)), me, AssetKind.Image, "IMG_$n.jpg", 0, 0, 4000, 3000, null, false, false, null, false, false,
    AssetVisibility.Locked, null, null, null, null, null, null, 0,
  )

  private val folder = object : LockedFolder {
    override val isOpen = MutableStateFlow(false)
    var touches = 0
    var checks = 0
    val kept = ArrayList<Job>()
    override suspend fun facts() = PinFacts(hasPin = true, hasPassword = true)
    override suspend fun create(pin: String) = PinAnswer.HasPin
    override suspend fun change(pin: String, to: String) = PinAnswer.Done
    override suspend fun reset(password: String) = PinAnswer.Done
    override suspend fun open(pin: String) = PinAnswer.Done.also { isOpen.value = true }
    override fun close() {
      isOpen.value = false
    }

    override fun touched() {
      touches++
    }

    override fun check() {
      checks++
    }

    override fun during(work: Job) {
      kept += work
    }
  }

  private var photos by mutableStateOf(listOf(photo(1), photo(2)))
  private val list = MutableStateFlow<TimelineState>(TimelineState.Loading)

  private fun read() {
    val now = photos
    list.value = if (!folder.isOpen.value) TimelineState.Loading else TimelineState.Ready(
      IndexSnapshot(
        now.size.toLong(), now.size, null, LongArray(now.size) { now[it].ref.row.low }, IntArray(now.size) { 20_000 }, IntArray(now.size) { 0xFF336699.toInt() }, IntArray(now.size),
        if (now.isEmpty()) IntArray(0) else intArrayOf(0),
      ),
    )
  }

  /** The database's: it goes back to loading when the folder closes. */
  private val timelines = object : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = object : TimelineSource {
      override val scope = scope
      override val capabilities = emptySet<TimelineCapability>()
      override val state = list
      override val changes = emptyFlow<RowChange>()
      override suspend fun details(rows: Collection<RowKey>) = if (folder.isOpen.value) photos.filter { it.ref.row in rows } else emptyList()
      override fun refresh() = Unit
    }

    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private val mutated = ArrayList<Mutation>()
  private var error: AppError? = null
  private val mutations = object : AssetMutationsPort {
    override fun start(mutation: Mutation): Deferred<MutationResult> {
      mutated += mutation
      val undo = if (mutation is Mutation.Unlock) Mutation.Lock(mutation.assets) else null
      return CompletableDeferred(if (error != null) MutationResult(emptyList(), error = error) else MutationResult(mutation.assets, undo = undo))
    }

    override suspend fun setProfilePicture(png: ByteArray): AppError? = error("not in this test")
  }

  private val shared = ArrayList<List<RemoteId?>>()
  private val transfers = object : LockedTransfers {
    override suspend fun share(photos: List<AssetDetails>): AppError? {
      shared += photos.map { it.ref.remote }
      return error
    }

    override fun download(photos: List<AssetDetails>): Deferred<Int> = error("not from the viewer")
  }

  private object NoBiometrics : Biometrics {
    override val state = MutableStateFlow(BiometricsState.None)
    override fun refresh() = Unit
    override suspend fun save(pin: String) = SavedPin.Unavailable
    override suspend fun read() = ReadPin.Cancelled
    override suspend fun forget() = Unit
  }

  /** What the viewer does with any other photo: none of it may be reached from the folder. */
  private val elsewhere = ArrayList<ViewerAct>()

  private inner class Elsewhere : ViewerActions {
    override fun context(photo: AssetDetails, origin: ViewerOrigin) = ViewerContext(photo.facts(), me, origin, deviceDeletion = true, troubleshooting = true)
    override fun handles(action: ViewerAction) = action != ViewerAction.RemoveFromLockedFolder
    override fun handles(button: ViewerButton) = true
    override fun mayFavorite(photo: AssetDetails, origin: ViewerOrigin) = true
    override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome = ActOutcome.Done.also { elsewhere += act }
  }

  private val english by lazy {
    de.opennoodle.gallery.ui.design.strings.StringsLoader(androidx.test.core.app.ApplicationProvider.getApplicationContext()).load(de.opennoodle.gallery.ui.design.strings.AppLocale("en"))
  }

  private val actions by lazy { LockedViewerActions(Elsewhere(), folder, mutations, transfers) { english } }
  private lateinit var stage: ViewerStage
  private val isSecure get() = compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

  /** The folder unlocked, its page shown. */
  private fun show() {
    work.launch { folder.isOpen.collect { read() } }
    stage = ViewerStage(
      work, timelines, { _, _, _ -> ViewerPicture(Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888), true) }, ClipSources.None, actions, MutableStateFlow(true),
      MutableStateFlow(ViewerSettings()), { 1080 }, lockedFolder = folder.isOpen,
    )
    val model = LockedModel(work, folder, NoBiometrics, MutableStateFlow(true)) {
      LockedPhotos(work, timelines.open(TimelineScope.Locked), null, flowOf(ActionContext(me, everything, Policy())), folder, mutations, transfers)
    }
    val pictures = LockedPictures { _, _ -> Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).asImageBitmap() }
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
          GalleryTheme {
            LockedScreen(model, PlainLockedGrid(pictures, model::check) { stage.open(TimelineScope.Locked, it.ref.row) }, {})
            LockedGuard(stage.showsLocked, folder::touched) { ViewerOverlay(stage, { }, immersive = false) }
          }
        }
      }
    }
    compose.waitForIdle()
    "123456".forEach { compose.onNodeWithTag("key:$it").performClick() }
    compose.waitForIdle()
  }

  private fun open() {
    show()
    compose.onAllNodesWithTag("tile").onFirst().performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("viewer").assertIsDisplayed()
  }

  private fun menu(entry: String) {
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:$entry").performClick()
    compose.waitForIdle()
  }

  @Test
  fun `a tap opens the photo over the folder, in no screenshot, and touches there are use of the folder`() {
    open()
    assertEquals(RowKey(0, 1), stage.opened?.row)
    assertTrue(isSecure)
    val before = folder.touches
    compose.onNodeWithTag("viewer-menu").performClick()
    assertTrue(folder.touches > before)
  }

  @Test
  fun `the folder locking leaves the question for the PIN and nothing of the photo`() {
    open()
    compose.runOnIdle { folder.close() }
    compose.waitForIdle()
    assertNull(stage.opened)
    compose.onNodeWithTag("viewer").assertDoesNotExist()
    compose.onNodeWithTag("grid").assertDoesNotExist()
    compose.onNodeWithTag("pin").assertIsDisplayed()
    assertTrue("the question too is in no screenshot", isSecure)
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.onNodeWithTag("viewer").assertDoesNotExist()
  }

  @Test
  fun `sharing goes the folder's own way`() {
    open()
    compose.onNodeWithTag("bar:Share").performClick()
    compose.waitForIdle()
    assertEquals(listOf(listOf<RemoteId?>(RemoteId(1, 1))), shared)
    assertTrue(elsewhere.isEmpty())
  }

  @Test
  fun `deleting asks, and then deletes for good, and the server locks only once it is done`() {
    open()
    menu("Delete")
    assertTrue("only asked", mutated.isEmpty())
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    // Not the phone's copy, as from the folder's own bar.
    assertEquals(listOf<Mutation>(Mutation.DeleteForever(listOf(RemoteId(1, 1)))), mutated)
    assertEquals(1, folder.kept.size)
    compose.onNodeWithText("Permanently deleted 1 asset").assertExists()
    assertTrue(elsewhere.isEmpty())
  }

  @Test
  fun `one that leaves the folder is said, and can be put back`() {
    open()
    menu("RemoveFromLockedFolder")
    assertEquals(listOf<Mutation>(Mutation.Unlock(listOf(RemoteId(1, 1)))), mutated)
    assertEquals(1, folder.kept.size)
    compose.onNodeWithText("1 removed from the locked folder").assertExists()
    compose.onNodeWithText("Undo").performClick()
    compose.waitForIdle()
    assertEquals(Mutation.Lock(listOf(RemoteId(1, 1))), mutated.last())
  }

  @Test
  fun `what fails is said, and the server is asked whether it closed the folder`() {
    error = AppError.Forbidden
    open()
    menu("RemoveFromLockedFolder")
    assertEquals(1, folder.checks)
    compose.onNodeWithText("1 removed from the locked folder").assertDoesNotExist()
  }

  /** Whatever a button may ask for one day. */
  @Test
  fun `nothing else reaches the ways of other photos`() = runBlocking {
    val all = ViewerAction.entries.map { ViewerAct.Menu(it) } + ViewerButton.entries.map { ViewerAct.Bar(it) } + ViewerAct.Favorite(true)
    for (act in all) {
      actions.act(act, photo(1), ViewerOrigin.Locked, TimelineScope.Locked)
      actions.act(act, photo(1), ViewerOrigin.Locked)
    }
    assertTrue("$elsewhere", elsewhere.isEmpty())
    assertEquals(setOf(Mutation.Unlock(listOf(RemoteId(1, 1))), Mutation.DeleteForever(listOf(RemoteId(1, 1)))), mutated.toSet())
    for (act in all) actions.act(act, photo(1), ViewerOrigin.Main, TimelineScope.Main())
    assertEquals("and theirs are as they were", all, elsewhere)
  }
}
