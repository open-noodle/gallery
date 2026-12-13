package de.opennoodle.gallery.feature.actions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

val ME = RemoteId(9, 9)
val OTHER = RemoteId(8, 8)

/** One photo of the page. [device]: also on this phone; [remote] false: only there. */
data class Photo(
  val owner: RemoteId? = ME,
  val remote: Boolean = true,
  val device: Boolean = false,
  val favorite: Boolean = false,
  val visibility: AssetVisibility = AssetVisibility.Timeline,
  val trashed: Boolean = false,
  val stack: RemoteId? = null,
  val kind: AssetKind = AssetKind.Image,
)

fun remoteOf(i: Int) = RemoteId(1, i.toLong())

fun deviceOf(i: Int) = DeviceKey("external_primary", "v", i.toLong())

/** The photos of a page, which change as the server says. */
class FakePage(photos: List<Photo>, override val scope: TimelineScope = TimelineScope.Main()) : TimelineSource {
  var photos = photos.toMutableList()
  override val capabilities = emptySet<TimelineCapability>()
  override val state = MutableStateFlow<TimelineState>(TimelineState.Ready(snapshot()))
  override val changes = emptyFlow<RowChange>()

  fun snapshot(shown: List<Int> = photos.indices.toList()): IndexSnapshot = IndexSnapshot(
    (state0++).toLong(), shown.size, null, LongArray(shown.size) { shown[it] + 1L }, IntArray(shown.size) { 20_000 }, IntArray(shown.size), IntArray(shown.size), intArrayOf(0),
  )

  private var state0 = 1

  /** The rows of [gone] leave the page. */
  fun remove(gone: Collection<RemoteId>) {
    val left = photos.indices.filter { remoteOf(it) !in gone }
    state.value = TimelineState.Ready(snapshot(left))
  }

  fun details(i: Int): AssetDetails {
    val photo = photos[i]
    val ref = AssetRef(RowKey(0, i + 1L), remoteOf(i).takeIf { photo.remote }, deviceOf(i).takeIf { photo.device })
    return AssetDetails(
      ref, photo.owner.takeIf { photo.remote }, photo.kind, "IMG_$i.jpg", 0, 0, null, null, null, photo.favorite, false, null, false, false,
      photo.visibility.takeIf { photo.remote }, if (photo.trashed) 1L else null, null, photo.stack, null, null, null, 0,
    )
  }

  /** Reading the photos waits for it, then fails with [detailsFail] if set. */
  var detailsWait: CompletableDeferred<Unit>? = null
  var detailsFail: Exception? = null

  override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> {
    detailsWait?.await()
    detailsFail?.let { throw it }
    return rows.map { details((it.low - 1).toInt()) }
  }

  override fun refresh() = Unit
}

class FakeMutations : AssetMutationsPort {
  val started = ArrayList<Mutation>()
  var fails: Map<RemoteId, AppError> = emptyMap()

  /** The user says no to Android's question about the phone's files. */
  var declines = false

  /** An answer that has yet to come. */
  var waits: CompletableDeferred<Unit>? = null
  var onDone: (Mutation, List<RemoteId>) -> Unit = { _, _ -> }

  /** The port itself fails, as a bug would. */
  var breaks: Exception? = null

  override fun start(mutation: Mutation): Deferred<MutationResult> {
    started += mutation
    breaks?.let { return CompletableDeferred<MutationResult>().apply { completeExceptionally(it) } }
    val ok = if (declines && mutation.copies.isNotEmpty()) emptyList() else mutation.assets.filter { it !in fails }
    val undo = when (mutation) {
      is Mutation.Archive -> Mutation.Unarchive(ok)
      is Mutation.Unarchive -> Mutation.Archive(ok)
      is Mutation.Trash -> Mutation.Restore(ok)
      is Mutation.Restore -> Mutation.Trash(ok)
      else -> null
    }?.takeIf { ok.isNotEmpty() }
    val result = if (declines && mutation.copies.isNotEmpty()) MutationResult(emptyList(), declined = true, deviceKept = mutation.copies.size)
    else MutationResult(ok, mutation.assets.filter { it in fails }.associateWith { fails.getValue(it) }, undo, deviceDeleted = mutation.copies.size)
    val gate = waits ?: return CompletableDeferred(result).also { onDone(mutation, ok) }
    val answer = CompletableDeferred<MutationResult>()
    gate.invokeOnCompletion {
      onDone(mutation, ok)
      answer.complete(result)
    }
    return answer
  }

  override suspend fun setProfilePicture(png: ByteArray): AppError? = error("not here")
}

class FakeTransfers : ActionTransfers {
  val shared = ArrayList<Pair<List<RemoteId?>, ShareQuality>>()
  val downloaded = ArrayList<List<RemoteId?>>()
  val uploaded = ArrayList<List<DeviceKey>>()
  var shareAnswer: Shared? = null
  var shareHangs = false
  var downloadAnswer = CompletableDeferred<Downloaded>()

  override suspend fun share(photos: List<AssetDetails>, quality: ShareQuality, onProgress: (Float?) -> Unit): Shared {
    shared += photos.map { it.ref.remote } to quality
    onProgress(0.5f)
    if (shareHangs) awaitCancellation()
    return shareAnswer ?: Shared(photos.size)
  }

  override fun download(photos: List<AssetDetails>): Deferred<Downloaded> {
    downloaded += photos.filter { it.ref.device == null }.map { it.ref.remote }
    return downloadAnswer
  }

  var uploadFails: Exception? = null

  override suspend fun upload(files: List<DeviceKey>): Int {
    uploadFails?.let { throw it }
    uploaded += files
    return files.size
  }
}

fun context(
  online: Boolean = true,
  capabilities: Set<Capability> = Capability.entries.toSet(),
  readOnly: Boolean = false,
  deviceDeletion: Boolean = false,
) = ActionContext(ME, Capabilities(capabilities, true), Policy(readOnly = readOnly), isOnline = online, deviceDeletion = deviceDeletion)

/** A page with [photos], all of them selected, and its actions. */
class Stage(
  scope: CoroutineScope,
  photos: List<Photo>,
  val surface: de.opennoodle.gallery.core.api.Surface = de.opennoodle.gallery.core.api.Surface.Photos(),
  context: ActionContext = context(),
  handlers: Map<de.opennoodle.gallery.core.api.AssetAction, ActionHandler> = emptyMap(),
  quality: ShareQuality = ShareQuality.Original,
  select: Boolean = true,
) {
  val page = FakePage(photos)
  val mutations = FakeMutations()
  val transfers = FakeTransfers()
  val context = MutableStateFlow(context)
  val selection = Selection(scope, page, null)
  val actions = SelectionActions(scope, selection, surface, this.context, ActionPorts(mutations, transfers, page::details) { quality }, handlers)

  init {
    if (select) selectAll()
  }

  fun selectAll() {
    val snapshot = (page.state.value as TimelineState.Ready).snapshot
    selection.set(snapshot, 0 until snapshot.size, true)
  }

  init {
    // What the server confirmed leaves the page, as the database would have it.
    mutations.onDone = { mutation, done ->
      if (mutation is Mutation.Trash || mutation is Mutation.Archive || mutation is Mutation.Restore || mutation is Mutation.DeleteForever) page.remove(done)
    }
  }
}

@Composable
fun Themed(dark: Boolean = false, content: @Composable () -> Unit) {
  val view = LocalView.current
  ProvideStrings(rememberStringsLoader()) {
    CompositionLocalProvider(LocalHaptics provides Haptics(view)) { GalleryTheme(ThemeSettings(preset = ColorPreset.Green, colorful = !dark), content) }
  }
}
