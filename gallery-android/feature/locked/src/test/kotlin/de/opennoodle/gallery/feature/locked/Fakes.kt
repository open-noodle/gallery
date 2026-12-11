package de.opennoodle.gallery.feature.locked

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asImageBitmap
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
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.locked.LockedFolder
import de.opennoodle.gallery.core.rest.locked.PinAnswer
import de.opennoodle.gallery.core.rest.locked.PinFacts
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

/** A server's PIN, and the folder behind it. */
class FakeFolder(var pin: String? = "123456", var password: Boolean = true) : LockedFolder {
  override val isOpen = MutableStateFlow(false)
  val calls = ArrayList<String>()
  var touches = 0
  var checks = 0
  val kept = ArrayList<Job>()

  /** Instead of what it would say. */
  var error: AppError? = null

  /** An answer that has yet to come. */
  var waits: CompletableDeferred<Unit>? = null

  private suspend fun answer(call: String, what: () -> PinAnswer): PinAnswer {
    calls += call
    waits?.await()
    return error?.let { PinAnswer.Failed(it) } ?: what()
  }

  override suspend fun facts(): PinFacts {
    calls += "facts"
    waits?.await()
    error?.let { throw AppException(it) }
    return PinFacts(pin != null, password)
  }

  override suspend fun create(pin: String) = answer("create $pin") {
    if (this.pin != null) PinAnswer.HasPin else PinAnswer.Done.also { this.pin = pin }
  }

  override suspend fun change(pin: String, to: String) = answer("change $pin $to") {
    if (this.pin == null) PinAnswer.NoPin else if (pin != this.pin) PinAnswer.Wrong else PinAnswer.Done.also { this.pin = to }
  }

  override suspend fun reset(password: String) = answer("reset $password") {
    if (password != "right") PinAnswer.Wrong else PinAnswer.Done.also {
      pin = null
      isOpen.value = false
    }
  }

  override suspend fun open(pin: String) = answer("open $pin") {
    if (this.pin == null) PinAnswer.NoPin else if (pin != this.pin) PinAnswer.Wrong else PinAnswer.Done.also { isOpen.value = true }
  }

  override fun close() {
    calls += "close"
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

class FakeBiometrics(on: BiometricsState = BiometricsState.None, var pin: String? = null) : Biometrics {
  override val state = MutableStateFlow(on)
  var saves: SavedPin = SavedPin.Done
  var reads: ReadPin? = null
  var asked = 0
  var forgotten = 0
  var saved: String? = null

  override fun refresh() = Unit

  override suspend fun save(pin: String): SavedPin {
    asked++
    if (saves == SavedPin.Done) {
      saved = pin
      state.value = BiometricsState.On
    }
    return saves
  }

  override suspend fun read(): ReadPin {
    asked++
    val read = reads ?: pin?.let { ReadPin.Pin(it) } ?: ReadPin.Cancelled
    if (read == ReadPin.Changed) forget()
    return read
  }

  override suspend fun forget() {
    forgotten++
    pin = null
    if (state.value == BiometricsState.On) state.value = BiometricsState.Off
  }
}

val ME = RemoteId(9, 9)

class FakePhotos(count: Int) : TimelineSource {
  override val scope = TimelineScope.Locked
  override val capabilities = emptySet<de.opennoodle.gallery.core.api.TimelineCapability>()
  override val state = MutableStateFlow<TimelineState>(TimelineState.Ready(snapshot(count)))
  override val changes = emptyFlow<RowChange>()
  var closed = false
  override suspend fun details(rows: Collection<RowKey>) = rows.map(::details)
  override fun refresh() = Unit
  override fun close() {
    closed = true
  }

  companion object {
    fun snapshot(count: Int, from: Int = 0) = IndexSnapshot(
      1L + from, count, null, LongArray(count) { it + from + 1L }, IntArray(count) { 20_000 - it / 4 }, IntArray(count), IntArray(count) { 1 shl 5 },
      (0 until count step 4).toList().toIntArray(),
    )

    fun details(row: RowKey) = AssetDetails(
      AssetRef(row, RemoteId(1, row.low)), ME, AssetKind.Image, "IMG_${row.low}.jpg", 0, 0, null, null, null, false, false, null, false, false, AssetVisibility.Locked, null,
      null, null, null, null, null, 0,
    )
  }
}

class FakeMutations : AssetMutationsPort {
  val started = ArrayList<Mutation>()
  var fails: Set<RemoteId> = emptySet()
  var waits: CompletableDeferred<Unit>? = null

  /** What the server did to the photos. */
  var done: (Mutation) -> Unit = {}

  override fun start(mutation: Mutation): Deferred<MutationResult> {
    started += mutation
    val ok = mutation.assets.filter { it !in fails }
    done(mutation)
    val undo = if (mutation is Mutation.Unlock) Mutation.Lock(ok) else null
    return CompletableDeferred(MutationResult(ok, mutation.assets.filter { it in fails }.associateWith { AppError.Forbidden }, undo))
  }

  override suspend fun setProfilePicture(png: ByteArray): AppError? = error("")
}

class FakeTransfers : LockedTransfers {
  val shared = ArrayList<List<RemoteId?>>()
  val downloaded = ArrayList<List<RemoteId?>>()
  var error: AppError? = null
  var failures = 0

  override suspend fun share(photos: List<AssetDetails>): AppError? {
    shared += photos.map { it.ref.remote }
    return error
  }

  override fun download(photos: List<AssetDetails>): Deferred<Int> {
    downloaded += photos.map { it.ref.remote }
    return CompletableDeferred(failures)
  }
}

fun actionContext(online: Boolean = true) = ActionContext(ME, Capabilities(Capability.entries.toSet(), true), Policy(), isOnline = online)

/** Everything behind the page. */
class FakeLocked(
  private val scope: CoroutineScope,
  val folder: FakeFolder = FakeFolder(),
  val biometrics: FakeBiometrics = FakeBiometrics(),
  val online: MutableStateFlow<Boolean> = MutableStateFlow(true),
  photos: Int = 6,
) {
  val source = FakePhotos(photos)
  val mutations = FakeMutations()
  val transfers = FakeTransfers()
  val context = MutableStateFlow(actionContext())
  val model = LockedModel(scope, folder, biometrics, online) {
    LockedPhotos(scope, source, null, context, folder, mutations, transfers)
  }

  fun type(pin: String) = pin.forEach(model::digit)
}

val PaintedPictures = LockedPictures { photo, _ ->
  val color = listOf(0xFF5B8DB8, 0xFF8FB18A, 0xFFC9A36A, 0xFFB8748C)[(photo.ref.row.low and 3).toInt()]
  android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(color.toInt()) }.asImageBitmap()
}

@Composable
fun Stage(dark: Boolean = false, content: @Composable () -> Unit) {
  val view = LocalView.current
  ProvideStrings(rememberStringsLoader()) {
    CompositionLocalProvider(LocalHaptics provides Haptics(view)) { GalleryTheme(ThemeSettings(preset = ColorPreset.Green, colorful = !dark), content) }
  }
}
