package de.opennoodle.gallery.bench.host

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Process
import de.opennoodle.gallery.bench.probe.Gestures
import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.ScenesBuilder
import de.opennoodle.gallery.bench.probe.ScrubHandle
import de.opennoodle.gallery.bench.probe.ScrubPath
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Years, Months and All of the Photos tab, as the dock's row switches them: 200,000 photos, covers by the app's own way from a server
 * that answers at once.
 */
class OverviewStage(private val app: BenchApp) {
  private val stage get() = app.view
  private val state: OverviewState get() = app.overview!!

  private val handle = object : ScrubHandle {
    private val dp = app.view.resources.displayMetrics.density
    override val x get() = stage.width - 12 * dp
    override val y get() = state.cards!!.scrubber.handleY
    override val top get() = state.cards!!.scrubber.area.top
    override val bottom get() = state.cards!!.scrubber.area.bottom
  }

  /** The dock's row, where it is drawn; the row is not there while the dock is folded, and the tab then switches as the row would. */
  private suspend fun Gestures.choose(grouping: Grouping) {
    val at = tagged(stage, "grouping:$grouping")
    if (at != null) tap(at) else state.choose(grouping)
  }

  fun scenes(to: ScenesBuilder) = with(to) {
    step {
      pause(1000)
      choose(Grouping.Years)
      pause(2500)
    }
    scene("fling years", Kind.OVERVIEW) { flings(5) }
    scene("scrub years", Kind.OVERVIEW) { scrub(handle, 4000, ScrubPath.sweep) }
    scene("pinch years", Kind.OVERVIEW) {
      repeat(3) {
        pinch(screen.height * .4f, screen.height * .22f, 400)
        pinch(screen.height * .22f, screen.height * .4f, 400)
      }
    }
    // Into the end of the list, and what it gives there.
    scene("years end", Kind.OVERVIEW) {
      scrub(handle, 1500) { it }
      flings(3)
    }
    step {
      choose(Grouping.Months)
      pause(1000)
      state.scrollToTop()
      pause(2000)
    }
    scene("fling months", Kind.OVERVIEW) { flings(5) }
    scene("scrub months", Kind.OVERVIEW) { scrub(handle, 4000, ScrubPath.sweep) }
    scene("pinch months", Kind.OVERVIEW) {
      repeat(3) {
        pinch(screen.height * .4f, screen.height * .22f, 400)
        pinch(screen.height * .22f, screen.height * .4f, 400)
      }
    }
    scene("switching", Kind.OVERVIEW) {
      repeat(3) {
        for (to in listOf(Grouping.All, Grouping.Months, Grouping.Years, Grouping.Months)) {
          choose(to)
          pause(700)
        }
      }
    }
    step { load.start() }
    scene("fling months, syncing", Kind.OVERVIEW) { flings(5) }
    step {
      load.stop()
      choose(Grouping.All)
      pause(1000)
      app.reset()
      pause(1000)
    }
  }

  /** What a sync does to these: another list four times a second, read and told apart in the background. */
  private val load = object {
    @Volatile private var isOn = false
    private var thread: Thread? = null

    fun start() {
      isOn = true
      thread = thread(name = "sync") {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        while (isOn) {
          app.photosList.value = TimelineState.Ready(app.core.retiled(400))
          Thread.sleep(250)
        }
      }
    }

    fun stop() {
      isOn = false
      thread?.join()
    }
  }
}

/** Generated JPEGs of the size of the server's previews. */
class Previews {
  private val jpegs = Array(KINDS) { k ->
    val random = Random(k)
    val b = Bitmap.createBitmap(1440, 1080, Bitmap.Config.ARGB_8888)
    val c = Canvas(b)
    fun color() = Color.HSVToColor(floatArrayOf(random.nextFloat() * 360, .2f + random.nextFloat() * .6f, .3f + random.nextFloat() * .7f))
    c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 1440f, 1080f, color(), color(), Shader.TileMode.CLAMP) })
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    repeat(400) {
      p.color = color()
      p.alpha = 90
      c.drawCircle(random.nextFloat() * 1440, random.nextFloat() * 1080, 4 + random.nextFloat() * random.nextFloat() * 180, p)
    }
    ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
  }

  fun jpeg(id: Long) = jpegs[Math.floorMod(id * 7919L, KINDS.toLong()).toInt()]

  private companion object {
    const val KINDS = 24
  }
}
