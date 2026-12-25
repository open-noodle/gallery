package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import android.graphics.Color
import android.view.TextureView
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustRead
import de.opennoodle.gallery.core.rest.editor.AdjustSupport
import de.opennoodle.gallery.core.rest.editor.CropBox
import de.opennoodle.gallery.core.rest.editor.CropGuideChoice
import de.opennoodle.gallery.core.rest.editor.DepthMap
import de.opennoodle.gallery.core.rest.editor.EditAction
import de.opennoodle.gallery.core.rest.editor.EditCalls
import de.opennoodle.gallery.core.rest.editor.EditCopy
import de.opennoodle.gallery.core.rest.editor.EditSession
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditedPhoto
import de.opennoodle.gallery.core.rest.editor.MarkupRead
import de.opennoodle.gallery.core.rest.editor.MarkupUpload
import de.opennoodle.gallery.core.rest.editor.PhotoSize
import de.opennoodle.gallery.core.rest.editor.Signature
import de.opennoodle.gallery.core.rest.editor.StickerMemory
import de.opennoodle.gallery.core.rest.editor.Trim
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.editing.LocalDrawing
import de.opennoodle.gallery.ui.editing.MarkupKept
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import kotlin.math.sin

val Phone = DpSize(412.dp, 915.dp)
val Tablet = DpSize(1280.dp, 800.dp)

@Composable
fun Window(size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", content: @Composable () -> Unit) {
  DeviceConfigurationOverride(
    DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
      DeviceConfigurationOverride.Locales(LocaleList(language)) then
      DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
  ) {
    ProvideStrings(rememberStringsLoader()) {
      CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current), LocalDrawing provides Dispatchers.Unconfined) {
        GalleryTheme { Box(Modifier.testTag("window")) { content() } }
      }
    }
  }
}

val PHOTO = RemoteId(3, 4)

/** A server that keeps what it is sent, says what the test says, and remembers what it was asked. */
class FakeCalls(
  var size: PhotoSize? = PhotoSize(400, 300),
  var edits: List<EditAction> = emptyList(),
  var adjust: Adjust = Adjust.Neutral,
  var trim: Trim? = null,
  var lengthMs: Long = 4_000,
  /** None of the newer colours, as an older server. */
  var support: AdjustSupport = AdjustSupport(),
  /** Null: a server that keeps no drawings. */
  var drawing: MarkupRead? = null,
) : EditCalls {
  val calls = mutableListOf<String>()
  var failing: AppError? = null
  var refuseSaves: AppError? = null

  private fun check() = failing?.let { throw AppException(it) }

  private fun saving(what: String) {
    check()
    refuseSaves?.let { throw AppException(it) }
    calls += what
  }

  override suspend fun photo(id: RemoteId): EditedPhoto {
    check()
    return EditedPhoto(size, trim != null || lengthMs != 4_000L, lengthMs)
  }

  override suspend fun edits(id: RemoteId) = edits.also { check() }

  override suspend fun saveEdits(id: RemoteId, actions: List<EditAction>) {
    saving("edits $actions")
    edits = actions
  }

  override suspend fun adjust(id: RemoteId) = AdjustRead(adjust, support).also { check() }

  override suspend fun saveAdjust(id: RemoteId, adjust: Adjust, support: AdjustSupport) {
    saving("adjust $adjust")
    this.adjust = adjust
  }

  override suspend fun removeAdjust(id: RemoteId) {
    saving("no adjust")
    adjust = Adjust.Neutral
  }

  /** The pictures that came with the last drawing. */
  var sent: MarkupUpload? = null

  override suspend fun markup(id: RemoteId) = drawing.also { check() }

  override suspend fun saveMarkup(id: RemoteId, markup: MarkupUpload) {
    saving("markup ${markup.marks.size}")
    drawing = MarkupRead(markup.marks)
    sent = markup
  }

  override suspend fun removeMarkup(id: RemoteId) {
    saving("no markup")
    drawing = MarkupRead()
  }

  /** Whether a copy comes into a stack with its original. */
  var stacks = true
  override suspend fun saveCopy(id: RemoteId, actions: List<EditAction>, adjust: Adjust?, support: AdjustSupport, markup: MarkupUpload?): EditCopy {
    saving("copy $actions $adjust" + markup?.let { " with ${it.marks.size} marks" }.orEmpty())
    return EditCopy(RemoteId(5, 6), stacks)
  }

  var faces = emptyList<CropBox>()
  override suspend fun faces(id: RemoteId) = faces.also { check() }

  override suspend fun trim(id: RemoteId) = trim.also { check() }

  override suspend fun saveTrim(id: RemoteId, trim: Trim) {
    saving("trim ${trim.startMs}-${trim.endMs}")
    this.trim = trim.takeIf { !it.isWhole }
  }
}

/** A clip that plays nothing and says where it is. */
class FakeClip : EditorClip {
  var playing = false
  var at = 0L
  var released = false
  override fun start(into: TextureView, onReady: () -> Unit) = onReady()
  override fun play(on: Boolean) {
    playing = on
  }
  override val isPlaying get() = playing
  override val position get() = at
  override fun seek(to: Long) {
    at = to
  }
  override fun release() {
    released = true
  }
}

class FakePorts(val calls: FakeCalls = FakeCalls()) : EditorPorts {
  override val online = MutableStateFlow(true)
  val edited = MutableSharedFlow<RemoteId>(extraBufferCapacity = 8)
  val saved = mutableListOf<RemoteId>()
  val clip = FakeClip()
  var pictureAsked = 0
  var taken: () -> Bitmap = { picture() }
  override var cropGuide = CropGuideChoice()
  override val markup = object : MarkupKept {
    override var signature: Signature? = null
    override var stickers = StickerMemory()
  }

  override fun session(photo: RemoteId, tools: EditTools, kept: EditSession.Kept?, scope: CoroutineScope) =
    EditSession(photo, tools, calls, edited, scope, kept, patienceMs = 50)

  override suspend fun picture(photo: RemoteId, longest: Int): Bitmap {
    pictureAsked++
    return taken()
  }

  override var makesDepth = false
  var depthAsked = 0
  var depthFailing: AppError? = null

  /** Someone near in the middle, before something far. */
  override suspend fun depth(photo: RemoteId): DepthMap {
    depthAsked++
    depthFailing?.let { throw AppException(it) }
    return DepthMap(
      ByteArray(80 * 60) {
        val x = (it % 80 - 40) / 16.0
        val y = (it / 80 - 32) / 26.0
        if (x * x + y * y < 1) 204.toByte() else 26
      },
      80, 60,
    )
  }

  override fun clip(photo: RemoteId): EditorClip = clip

  override val phone = FakePhone()

  override fun saved(photo: RemoteId) {
    saved += photo
  }
}

/** The phone's photos: every file is [picture], and what is added is counted. */
class FakePhone : PhonePhotos {
  override val folder: File = File(System.getProperty("java.io.tmpdir"), "editor-${UUID.randomUUID()}").apply { deleteOnExit() }
  val added = mutableListOf<String>()
  var unreadable = false
  var full = false

  override suspend fun read(photo: DeviceKey, into: File) {
    if (unreadable) throw FileNotFoundException("gone")
    into.outputStream().use { picture().compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  override suspend fun add(name: String, photo: File) {
    if (full) throw IOException("write failed: ENOSPC (No space left on device)")
    added += name
  }
}

val HERE = PhotoHere(DeviceKey("external_primary", "1", 7), "IMG_7.jpg", 1_700_000_000_000)

/** A sky over hills: every tone there is, which a histogram is of. */
fun landscape(width: Int = 400, height: Int = 300): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
  for (y in 0 until height) for (x in 0 until width) {
    val hills = height * (.55f + .12f * sin(x / 45f) + .05f * sin(x / 17f))
    val part = if (y < hills) y / hills else (y - hills) / (height - hills)
    setPixel(
      x, y,
      if (y < hills) Color.rgb((70 + 170 * part).toInt(), (120 + 90 * part).toInt(), (210 - 40 * part).toInt())
      else Color.rgb((95 - 70 * part).toInt(), (130 - 85 * part).toInt(), (60 - 35 * part).toInt()),
    )
  }
}

/** Four colours in four quarters, so that a turn or a mirror shows. */
fun picture(width: Int = 400, height: Int = 300): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
  for (y in 0 until height) for (x in 0 until width) {
    setPixel(
      x, y,
      when {
        x < width / 2 && y < height / 2 -> Color.rgb(220, 60, 50)
        x >= width / 2 && y < height / 2 -> Color.rgb(60, 160, 80)
        x < width / 2 -> Color.rgb(50, 90, 200)
        else -> Color.rgb(230, 200, 60)
      },
    )
  }
}
