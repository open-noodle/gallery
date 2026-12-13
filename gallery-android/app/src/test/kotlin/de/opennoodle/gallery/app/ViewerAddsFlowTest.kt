package de.opennoodle.gallery.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.AddResult
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionUser
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.SpacePick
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
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.viewer.ActOutcome
import de.opennoodle.gallery.feature.viewer.ClipSources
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The viewer's Add and Upload end to end across the real seams: the real viewer over its stage, its bar and Add's list, the app's
 * [AddingViewerActions] and [ViewerAdds], the real add-to sheet with the collections port beneath it, the locked folder's own way with
 * the mutations port, the upload the selection bar asks for, and what the viewer says afterwards.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class ViewerAddsFlowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  @After
  fun end() = work.cancel()

  private val me = RemoteId(0x77, 1)
  private val user = CollectionUser(me, "Maria", "maria@test.local", "blue", false, 0)
  private val alps = Album(RemoteId(0xa1, 1), "Alps", "", 0, 0, null, false, AlbumOrder.OldestFirst, 5, null, null, user, AlbumRole.Owner, false)

  private fun photo(n: Long, remote: Boolean = true, device: Boolean = false) = AssetDetails(
    AssetRef(RowKey(0, n), if (remote) RemoteId(1, n) else null, if (device) DeviceKey("external_primary", "1", n) else null), if (remote) me else null,
    AssetKind.Image, "IMG_$n.jpg", 1_764_590_400_000 + n * 60_000, 1_764_590_400_000 + n * 60_000, 4000, 3000, null, false, false, null, false, false,
    de.opennoodle.gallery.core.api.AssetVisibility.Timeline, null, null, null, null, null, null, 0,
  )

  private inner class Timelines(private val photos: List<AssetDetails>) : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = object : TimelineSource {
      override val scope = scope
      override val capabilities = emptySet<TimelineCapability>()
      override val state = MutableStateFlow<TimelineState>(
        TimelineState.Ready(
          IndexSnapshot(
            1, photos.size, null, LongArray(photos.size) { photos[it].ref.row.low }, IntArray(photos.size) { 20_000 }, IntArray(photos.size) { 0xFF336699.toInt() },
            IntArray(photos.size), intArrayOf(0),
          ),
        ),
      )
      override val changes = emptyFlow<RowChange>()
      override suspend fun details(rows: Collection<RowKey>) = photos.filter { it.ref.row in rows }
      override fun refresh() = Unit
    }

    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private object Pictures : ViewerPictures {
    override suspend fun load(photo: AssetDetails, purpose: ImagePurpose, side: Int) = ViewerPicture(Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888), true)
  }

  /** The app's actions beneath: Share and archive, as the viewer had them; nothing of Add's picker, lock or upload. */
  private inner class Base : ViewerActions {
    override fun context(photo: AssetDetails, origin: ViewerOrigin) = ViewerContext(photo.facts(), me, origin)
    override fun handles(action: ViewerAction) = action in setOf(ViewerAction.OpenInfo, ViewerAction.Share, ViewerAction.Archive, ViewerAction.Unarchive)
    override fun handles(button: ViewerButton) = button in setOf(ViewerButton.Share, ViewerButton.Delete, ViewerButton.Restore, ViewerButton.Add, ViewerButton.Edit)
    override fun mayFavorite(photo: AssetDetails, origin: ViewerOrigin) = false
    override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome = ActOutcome.Done
  }

  private val added = CopyOnWriteArrayList<Pair<CollectionTarget, List<RemoteId?>>>()
  private val mutated = CopyOnWriteArrayList<Mutation>()
  private val uploaded = CopyOnWriteArrayList<List<DeviceKey>>()

  /** The server answers no_permission for every photo. */
  private var refuse = false

  private val mutations = object : AssetMutationsPort {
    override fun start(mutation: Mutation): Deferred<MutationResult> {
      mutated += mutation
      return CompletableDeferred(MutationResult(mutation.assets))
    }

    override suspend fun setProfilePicture(png: ByteArray): AppError? = error("not in this test")
  }

  @Suppress("UNCHECKED_CAST")
  private fun collections(): CollectionsPort = Proxy.newProxyInstance(CollectionsPort::class.java.classLoader, arrayOf(CollectionsPort::class.java)) { self, method, args ->
    when (method.name) {
      "equals" -> self === args?.firstOrNull()
      "hashCode" -> System.identityHashCode(self)
      "toString" -> "collections"
      "getAlbums" -> flowOf(listOf(alps))
      "getSpaces" -> flowOf(emptyList<Any>())
      "add" -> {
        val target = args!![0] as CollectionTarget
        val photos = args[1] as List<AssetRef>
        added += target to photos.map { it.remote }
        val ids = photos.mapNotNull { it.remote }
        CompletableDeferred(
          if (refuse) AddResult(emptyList(), emptyList(), emptyList(), ids.associateWith { AppError.Forbidden }, photos)
          else AddResult(ids, emptyList(), emptyList(), emptyMap(), emptyList()),
        )
      }
      else -> error("not in this test: ${method.name}")
    }
  } as CollectionsPort

  private object NoPictures : CollectionPictures {
    override suspend fun photo(asset: RemoteId, side: Int) = null
    override suspend fun avatar(user: RemoteId, version: Long) = null
  }

  private val english by lazy {
    de.opennoodle.gallery.ui.design.strings.StringsLoader(androidx.test.core.app.ApplicationProvider.getApplicationContext()).load(de.opennoodle.gallery.ui.design.strings.AppLocale("en"))
  }

  private lateinit var stage: ViewerStage

  private fun show(vararg photos: AssetDetails) {
    val everything = Capabilities(Capability.entries.toSet(), true)
    val adds = ViewerAdds(
      upload = { files -> uploaded += files; files.size },
      actionContext = { ActionContext(me, everything, Policy()) },
      strings = { english },
    )
    stage = ViewerStage(
      work, Timelines(photos.toList()), Pictures, ClipSources.None, AddingViewerActions(Base(), adds), MutableStateFlow(true), MutableStateFlow(ViewerSettings()),
      { 1080 },
    )
    val collections = collections()
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(412.dp, 915.dp))) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme {
              ViewerOverlay(stage, { }, immersive = false)
              ViewerAddsLayer(
                adds, collections, flowOf(CollectionContext(me, everything, Policy(), true)), MutableStateFlow(SpacePick.Default), NoPictures, mutations,
              )
            }
          }
        }
      }
    }
    compose.runOnIdle { stage.open(TimelineScope.Main(), photos.first().ref.row) }
    compose.waitForIdle()
  }

  /**
   * Given the viewer's own photo on the server, when Add is tapped and the album is picked in the sheet the selection bar's Add to
   * opens, then the photo goes into it and the viewer says so.
   */
  @Test
  fun `Add puts the photo into an album through the add-to sheet`() {
    show(photo(1))
    compose.onNodeWithTag("bar:Add").performClick()
    compose.onNodeWithTag("add:AddTo").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("add-to-album:${alps.id}").performClick()
    compose.waitForIdle()
    assertEquals(listOf(CollectionTarget.Album(alps.id) to listOf<RemoteId?>(RemoteId(1, 1))), added.toList())
    compose.onNodeWithText("Added to Alps").assertExists()
    compose.onNodeWithTag("add-to").assertDoesNotExist()
  }

  /** Given an album the server will not take the photo into (`no_permission`), then the viewer says it cannot be added, not that it failed. */
  @Test
  fun `a photo the album refuses is said to be one that cannot be added`() {
    refuse = true
    show(photo(1))
    compose.onNodeWithTag("bar:Add").performClick()
    compose.onNodeWithTag("add:AddTo").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("add-to-album:${alps.id}").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Asset cannot be added to the album").assertExists()
  }

  /** Given the viewer's own photo, when Move to locked folder is chosen under Add, then it is locked and the viewer says so. */
  @Test
  fun `Add moves the photo into the locked folder`() {
    show(photo(1))
    compose.onNodeWithTag("bar:Add").performClick()
    compose.onNodeWithTag("add:MoveToLockedFolder").performClick()
    compose.waitForIdle()
    assertEquals(listOf(Mutation.Lock(listOf(RemoteId(1, 1)), emptyList())), mutated.toList())
    compose.onNodeWithText("1 added to the locked folder").assertExists()
  }

  /** Given a photo only on this phone, when Upload is tapped in the viewer's bar, then it goes to the server first and the viewer says so. */
  @Test
  fun `a photo only on this phone uploads from the viewer`() {
    show(photo(2, remote = false, device = true))
    compose.onNodeWithTag("bar:Upload").performClick()
    compose.waitForIdle()
    assertEquals(listOf(listOf(DeviceKey("external_primary", "1", 2))), uploaded.toList())
    compose.onNodeWithText("1 photo goes to your server ahead of the rest").assertExists()
  }
}
