package de.opennoodle.gallery.ui.timeline.scrub

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import de.opennoodle.gallery.ui.motion.FrameSpring
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/** What the scrubber says at one place. Another [key] is a small tick, another [group] a larger one: a month and its year. */
data class ScrubMark(val key: Int, val group: Int, val text: String)

/** A year on the track, at a place of it, 0 to 1. */
class ScrubYear(val text: String, val fraction: Float)

/** Where the track is in its view, in pixels. [bottom] and [top] are the ends the handle goes to. */
class ScrubTrackArea {
  var width = 0
  var height = 0
  var top = 0f
  var bottom = 0f
  var rtl = false

  fun set(width: Int, height: Int, top: Float, bottom: Float, rtl: Boolean) {
    this.width = width
    this.height = height
    this.top = top
    this.bottom = bottom
    this.rtl = rtl
  }
}

/** Something that scrolls through time, as its scrubber sees it: the grid, or the cards of Years and Months. Main thread. */
interface Scrubbed {
  /** There is enough of it to need one. */
  val isScrubbable: Boolean

  /** Nothing else has the fingers. */
  val isFree: Boolean

  /** Where it is, 0 to 1. */
  val fraction: Float
  val mark: ScrubMark?

  /** A finger asks for this place. Whoever snaps to months does it here. */
  fun scrubTo(fraction: Float)

  /** One month or year on (1) or back (-1), for keys and screen readers. */
  fun step(by: Int)

  /** The strongest colors along the whole, 0 where unknown. */
  fun ribbon(parts: Int): IntArray

  /** In their order. */
  fun years(): List<ScrubYear>
}

/** [ink] and [surface] are the page's, [accent] the handle's. */
data class ScrubColors(val ink: Int = Color.BLACK, val surface: Int = Color.WHITE, val accent: Int = Color.BLUE, val onAccent: Int = Color.WHITE, val placeholder: Int = Color.LTGRAY)

/**
 * The library as a ribbon of its own colors. At rest a handle on the edge that hides when idle; held, the ribbon bulges around the
 * finger and says where it is. The handle follows the finger exactly and keeps the place it was taken at.
 *
 * Its view asks [plan] once a frame, draws it with [paint], and hands it a touch that begins [isOnHandle].
 */
class Scrubber(val area: ScrubTrackArea, private val list: Scrubbed, private val dp: Float, fontScale: Float, private val play: (Haptic) -> Unit) {
  var isActive = false
    private set
  private val shown = FrameSpring(Spring.Fade)
  private val grab = FrameSpring(Spring.Density)

  /** Let go between two months, the handle goes to where the list is. */
  private val slip = FrameSpring(Spring.Density)
  private var grabAt = 0f
  private var lastMove = Long.MIN_VALUE / 2
  private var fingerY = 0f
  private var mark: ScrubMark? = null
  private var ribbon = IntArray(0)
  private var years: Array<Words> = emptyArray()
  private var yearsAt = FloatArray(0)

  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val rect = RectF()
  private val sans = Typeface.create("sans-serif", Typeface.NORMAL)
  private val scale = min(1.3f, max(1f, fontScale))
  private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = Typeface.create(sans, 500, false)
    textSize = 13 * dp * scale
  }
  private val bubble = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = Typeface.create(sans, 700, false)
    textSize = 22 * dp * scale
  }
  private val said = Words(bubble)
  private val scrim = Paint()
  private val ahead = RenderNode("scrubber")
  private var scrimFor = Long.MIN_VALUE
  var colors = ScrubColors()

  val isUseful: Boolean get() = area.bottom - area.top > 120 * dp && list.isScrubbable

  /** Seen well enough to be taken. */
  val isShown: Boolean get() = shown.value > .3f

  val handleY: Float get() = if (isActive) fingerY else area.top + (area.bottom - area.top) * list.fraction + slip.value

  /** It scrolled, so it shows itself for a moment. */
  fun moved(now: Long) {
    lastMove = now
  }

  /** The list is another one: colors and years are read again when they are next needed. */
  fun reset() {
    ribbon = IntArray(0)
    if (isActive) build()
  }

  fun isOnHandle(x: Float, y: Float): Boolean = isShown && isUseful && list.isFree &&
    (if (area.rtl) x < TOUCH * dp else x > area.width - TOUCH * dp) && abs(y - handleY) < REACH * dp

  fun bounds(into: Rect) {
    val y = handleY
    if (area.rtl) into.set(0, (y - REACH * dp).toInt(), (TOUCH * dp).toInt(), (y + REACH * dp).toInt())
    else into.set((area.width - TOUCH * dp).toInt(), (y - REACH * dp).toInt(), area.width, (y + REACH * dp).toInt())
  }

  /** The strip the system's back gesture leaves alone. False: there is nothing to hold. */
  fun exclusion(into: Rect): Boolean {
    if (!isUseful || shown.target == 0f) return false
    bounds(into)
    return true
  }

  fun start(y: Float) {
    val handle = handleY
    isActive = true
    slip.snap(0f)
    grabAt = handle - y
    fingerY = handle
    play(Haptic.DragStart)
    build()
    say(list.mark)
  }

  fun move(y: Float) {
    if (!isActive) return
    fingerY = (y + grabAt).coerceIn(area.top, area.bottom)
    list.scrubTo(((fingerY - area.top) / (area.bottom - area.top)).coerceIn(0f, 1f))
    val now = list.mark ?: return
    val before = mark
    if (now.key != before?.key) {
      play(if (now.group != before?.group) Haptic.Tick else Haptic.FastTick)
      say(now)
    }
  }

  private fun say(now: ScrubMark?) {
    mark = now
    said.say(now?.text.orEmpty())
  }

  /** A text that moves and fades as a layer: newer systems make objects for every text that is measured or drawn. */
  private class Words(private val paint: Paint) {
    private val layer = RenderNode("words").apply { setHasOverlappingRendering(false) }
    private var text = ""
    private var color = 0
    private var ascent = 0f
    var width = 0f
      private set

    fun say(text: String) {
      this.text = text
      width = paint.measureText(text)
      ascent = -paint.fontMetrics.top
      layer.setPosition(0, 0, width.toInt() + 2, (ascent + paint.fontMetrics.bottom).toInt() + 2)
      layer.discardDisplayList()
    }

    /** Before it is drawn. What is not drawn for a frame the system throws away. */
    fun prepare(color: Int) {
      if (layer.hasDisplayList() && this.color == color) return
      this.color = color
      paint.color = color
      layer.beginRecording().drawText(text, 1f, ascent, paint)
      layer.endRecording()
    }

    fun paint(c: Canvas, x: Float, baseline: Float, alpha: Float) {
      if (c.isHardwareAccelerated) {
        layer.translationX = x - 1
        layer.translationY = baseline - ascent
        layer.alpha = alpha
        c.drawRenderNode(layer)
      } else {
        paint.color = color
        paint.alpha = (255 * alpha).toInt()
        c.drawText(text, x, baseline, paint)
      }
    }
  }

  fun end(now: Long) {
    if (!isActive) return
    isActive = false
    slip.value = fingerY - (area.top + (area.bottom - area.top) * list.fraction)
    slip.speed = 0f
    slip.target = 0f
    moved(now)
    play(Haptic.End)
  }

  fun step(by: Int, now: Long) {
    list.step(by)
    moved(now)
  }

  /** What it says where the list is now. */
  val description: String get() = list.mark?.text.orEmpty()

  private fun build() {
    if (ribbon.isNotEmpty()) return
    ribbon = list.ribbon(PARTS)
    val names = ArrayList<Words>()
    val at = ArrayList<Float>()
    var before = -1e9f
    for (year in list.years()) {
      val y = area.top + (area.bottom - area.top) * year.fraction.coerceIn(0f, 1f)
      if (y - before > 26 * dp * scale) {
        names += Words(label).also { it.say(year.text) }
        at += y
        before = y
      }
    }
    years = names.toTypedArray()
    yearsAt = at.toFloatArray()
  }

  private fun bulge(y: Float, at: Float): Float {
    val d = (y - at) / (64 * dp)
    return exp(-d * d)
  }

  /** In how many milliseconds it has to be drawn again although nothing moves, or -1. */
  var wakeIn = -1L
    private set

  /** True while something moves. [quiet]: something else is going on, it does not show itself. */
  fun plan(now: Long, seconds: Float, quiet: Boolean, reduced: Boolean): Boolean {
    if (!isUseful) {
      wakeIn = -1
      return false
    }
    shown.target = if (isActive || !quiet && now - lastMove < STAY) 1f else 0f
    grab.target = if (isActive) 1f else 0f
    shown.step(seconds)
    grab.step(seconds, reduced)
    if (grab.value > 0f) {
      prepareScrim()
      for (k in years.indices) years[k].prepare(colors.ink)
      said.prepare(colors.onAccent)
    }
    slip.step(seconds, reduced)
    wakeIn = if (shown.target == 1f && !isActive) STAY + 50 - (now - lastMove) else -1
    return shown.isMoving || grab.isMoving || slip.isMoving
  }

  fun paint(c: Canvas) {
    if (!isUseful) return
    val y = handleY
    val right = area.width - 6 * dp
    val held = grab.value.coerceIn(0f, 1f)
    if (held > .01f && ribbon.isNotEmpty()) paintHeld(c, held, y, right)
    val idle = shown.value.coerceIn(0f, 1f) * (1 - held)
    if (idle > .01f) {
      paint.color = colors.accent
      paint.alpha = (255 * idle).toInt()
      set(right - 6 * dp, y - 24 * dp, right, y + 24 * dp)
      c.drawRoundRect(rect, 3 * dp, 3 * dp, paint)
    }
  }

  private fun paintHeld(c: Canvas, held: Float, y: Float, right: Float) {
    paintScrim(c, held)
    val alpha = (255 * held).toInt()
    val part = (area.bottom - area.top) / PARTS
    for (k in 0 until PARTS) {
      val at = area.top + k * part
      val long = 3 * dp + (9 * dp + 46 * dp * bulge(at, y)) * grab.value
      paint.color = if (ribbon[k] == 0) colors.placeholder else ribbon[k]
      paint.alpha = alpha
      set(right - long, at + .5f * dp, right, at + part - .5f * dp)
      c.drawRoundRect(rect, part / 2, part / 2, paint)
    }
    for (k in years.indices) {
      val b = bulge(yearsAt[k], y)
      val w = years[k].width
      val x = right - (24 * dp + 46 * dp * b) * held - w
      years[k].paint(c, if (area.rtl) area.width - x - w else x, yearsAt[k] + 5 * dp, .92f * held * (1 - b * 1.4f).coerceIn(0f, 1f))
    }
    if (said.width == 0f) return
    val x = right - 72 * dp * held
    set(x - said.width - 44 * dp, y - 27 * dp * scale, x, y + 27 * dp * scale)
    paint.color = colors.accent
    paint.alpha = alpha
    c.drawRoundRect(rect, 27 * dp, 27 * dp, paint)
    said.paint(c, rect.left + 22 * dp, y + 8 * dp * scale, held)
  }

  private fun set(left: Float, top: Float, right: Float, bottom: Float) {
    if (area.rtl) rect.set(area.width - right, top, area.width - left, bottom) else rect.set(left, top, right, bottom)
  }

  /** Made before it is drawn: drawing makes nothing. */
  private fun prepareScrim() {
    val width = area.width.toFloat()
    val w = 220 * dp
    val a = if (area.rtl) w else width - w
    val b = if (area.rtl) 0f else width
    val key = colors.surface.toLong() * 31 + area.width * 2 + (if (area.rtl) 1 else 0)
    if (scrimFor == key) return
    scrim.shader = LinearGradient(a, 0f, b, 0f, colors.surface and 0xFFFFFF, (colors.surface and 0xFFFFFF) or (0xE6 shl 24), Shader.TileMode.CLAMP)
    scrimFor = key
    // The system makes its side of a shader when that is first drawn, which would be in the middle of a frame.
    ahead.setPosition(0, 0, 1, 1)
    ahead.beginRecording().drawRect(0f, 0f, 1f, 1f, scrim)
    ahead.endRecording()
  }

  private fun paintScrim(c: Canvas, held: Float) {
    val w = 220 * dp
    scrim.alpha = (255 * held).toInt()
    if (area.rtl) c.drawRect(0f, 0f, w, area.height.toFloat(), scrim) else c.drawRect(area.width - w, 0f, area.width.toFloat(), area.height.toFloat(), scrim)
  }

  companion object {
    const val PARTS = 150
    const val STAY = 1200L

    /** Within this of the edge, and this far from its middle, the handle is held. In dp. */
    const val TOUCH = 48f
    const val REACH = 40f
  }
}
