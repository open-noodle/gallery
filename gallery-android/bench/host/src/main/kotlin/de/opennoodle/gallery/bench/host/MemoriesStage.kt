package de.opennoodle.gallery.bench.host

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.Point
import de.opennoodle.gallery.bench.probe.ScenesBuilder
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.core.api.MemoryPhoto
import de.opennoodle.gallery.core.api.ServerMemoryPhoto
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Loaded
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.feature.memories.ClipSources
import de.opennoodle.gallery.feature.memories.LoadedMemoryPictures
import de.opennoodle.gallery.feature.memories.MemoryAction
import de.opennoodle.gallery.feature.memories.MemoryActions
import de.opennoodle.gallery.feature.memories.MemoryPlayer
import de.opennoodle.gallery.feature.memories.MemoryRow
import de.opennoodle.gallery.feature.memories.MemoryStage
import de.opennoodle.gallery.feature.memories.Offer
import de.opennoodle.gallery.feature.memories.TimelineVisit
import de.opennoodle.gallery.feature.shell.Pages
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** The lane and the player, in place of the grid while their scenes run. Pictures are decoded as the server's previews are. */
class MemoriesStage(private val activity: ComponentActivity, private val stage: FrameLayout, private val grid: View) {
  private var view: ComposeView? = null
  private var scope: CoroutineScope? = null
  private var memories: MemoryStage? = null
  private val jpegs by lazy { List(8, ::jpeg) }
  private val some = List(8) { k -> Memory(RemoteId(7, k.toLong()), MemoryFacts(MemoryKind.OnThisDay, 2015 + k), k == 2, 0, List(12) { i -> MemoryPhoto(photo(k * 100 + i)) }) }

  private fun photo(n: Int): AssetDetails =
    ServerMemoryPhoto(RemoteId(9, n.toLong()), RemoteId(1, 1), name = "$n.jpg", width = if (n % 3 == 0) 1440 else 1080, height = if (n % 3 == 0) 1080 else 1440, thumbHash = "1QcSHQRnh493V4dIh4eXh1h4kJUI").details()

  private fun jpeg(k: Int): ByteArray {
    val (w, h) = if (k % 2 == 0) 1440 to 1080 else 1080 to 1440
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Color.HSVToColor(floatArrayOf(k * 45f, .5f, .5f)), Color.HSVToColor(floatArrayOf(k * 45f + 80, .4f, .9f)), Shader.TileMode.CLAMP) }
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
    val dot = Paint()
    for (i in 0 until 4000) {
      dot.color = Color.HSVToColor(160, floatArrayOf((i * 37 % 360).toFloat(), .6f, .8f))
      canvas.drawCircle((i * 7919 % w).toFloat(), (i * 104729L % h).toFloat(), 3f + i % 11, dot)
    }
    return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray().also { bitmap.recycle() }
  }

  private suspend fun load(request: ImageRequest): Loaded<Bitmap> = withContext(Dispatchers.Default) {
    val n = (request.subject as ImageSubject.Photo).ref.remote!!.low.toInt()
    val bytes = jpegs[if (n % 3 == 0) n % 4 * 2 else n % 4 * 2 + 1]
    Loaded(BitmapFactory.decodeByteArray(bytes, 0, bytes.size), true)
  }

  fun show() {
    jpegs
    grid.visibility = View.GONE
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { this.scope = it }
    memories = MemoryStage(scope, Memories.None, LoadedMemoryPictures(::load), ClipSources.None, Nothing, MutableStateFlow(true))
    view = ComposeView(activity).also {
      stage.addView(it)
      it.setContent { Content(memories!!) }
    }
  }

  fun hide() {
    view?.let(stage::removeView)
    view = null
    scope?.cancel()
    grid.visibility = View.VISIBLE
  }

  @Composable
  private fun Content(memories: MemoryStage) {
    ProvideStrings(rememberStringsLoader()) {
      GalleryTheme {
        Pages(Navigation(), { }, { _, _ -> }, over = { host -> MemoryPlayer(memories) { host.covers = it } }) {
          Column(Modifier.fillMaxSize().safeDrawingPadding()) { MemoryRow(some, memories) }
        }
      }
    }
  }

  private object Nothing : MemoryActions {
    override fun offered(photo: AssetDetails) = MemoryAction.entries.associateWith { Offer.Enabled }
    override suspend fun favorite(photo: AssetDetails, on: Boolean): AppError? = null
    override suspend fun share(photo: AssetDetails) = false
    override suspend fun toTimeline(photo: AssetDetails): TimelineVisit? = null
  }

  fun scenes(to: ScenesBuilder) = with(to) {
    step {
      show()
      pause(2500)
    }
    val card = { Point(stage.width * .25f, stage.resources.displayMetrics.density * 150) }
    scene("memory lane", Kind.TRANSITION) {
      repeat(3) {
        drag(Point(stage.width * .8f, card().y), Point(stage.width * .2f, card().y), 140)
        pause(700)
        drag(Point(stage.width * .2f, card().y), Point(stage.width * .8f, card().y), 140)
        pause(700)
      }
    }
    step { pause(800) }
    scene("memory open", Kind.TRANSITION) {
      repeat(3) {
        tap(card())
        pause(900)
        drag(screen.at(.5f, .35f), screen.at(.55f, .75f), 220)
        pause(900)
      }
    }
    step {
      tap(card())
      pause(1500)
    }
    // Two photos by themselves, then by taps.
    scene("memory play", Kind.VIEWER) {
      pause(10_500)
      repeat(5) {
        tap(screen.at(.8f, .5f))
        pause(450)
      }
    }
    scene("memory drag", Kind.VIEWER) {
      repeat(2) {
        drag(screen.at(.85f, .5f), screen.at(.15f, .5f), 250)
        pause(700)
        drag(screen.at(.5f, .4f), screen.at(.5f, .44f), 500)
        pause(600)
        drag(screen.at(.15f, .5f), screen.at(.85f, .5f), 250)
        pause(700)
      }
    }
    scene("memory back", Kind.TRANSITION) {
      back(commit = false, ms = 350)
      pause(700)
      back(commit = true, ms = 250)
      pause(1200)
    }
    step { hide() }
  }
}
