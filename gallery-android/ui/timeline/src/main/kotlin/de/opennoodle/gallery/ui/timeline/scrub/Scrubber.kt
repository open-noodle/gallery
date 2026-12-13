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
import androidx.core.graphics.ColorUtils
import de.opennoodle.gallery.ui.motion.FrameSpring
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.Spring
import de.opennoodle.gallery.ui.timeline.TextLayer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * What the scrubber says at one place: [text] in bold and [sub] lighter beside it, a month and its year, or a year alone. Another
 * [key] is a small tick, another [group] a larger one.
 */
data class ScrubMark(val key: Int, val group: Int, val text: String, val sub: String = "") {
  /** For who cannot see it. */
  val spoken: String get() = if (sub.isEmpty()) text else "$text $sub"
}

/** A year on the track, at a place of it, 0 to 1. */
class ScrubYear(val text: String, val fraction: Float)

/**
 * Where the track is in its view, in pixels. [roomTop] and [roomBottom] are where the page leaves room for it, below its header and
 * above its bar; [top] and [bottom] the ends the handle goes to, [inset] inside them.
 */
class ScrubTrackArea {
  var width = 0
  var height = 0
  var top = 0f
  var bottom = 0f
  var roomTop = 0f
  var roomBottom = 0f
  var rtl = false

  fun set(width: Int, height: Int, roomTop: Float, roomBottom: Float, rtl: Boolean, inset: Float = 0f) {
    this.width = width
    this.height = height
    this.roomTop = roomTop
    this.roomBottom = roomBottom
    top = roomTop + inset
    bottom = roomBottom - inset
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

/**
 * Neutral, so that they hold on any photo and with any palette: [ink] and [surface] are the page's (onSurface, surface), [bubble] its
 * raised surface (surfaceContainerHigh), [unknown] what parts of the ribbon nobody knows the color of are (onSurfaceVariant).
 */
data class ScrubColors(val ink: Int = Color.BLACK, val surface: Int = Color.WHITE, val bubble: Int = Color.LTGRAY, val unknown: Int = Color.GRAY)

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
  private var years: Array<TextLayer> = emptyArray()
  private var yearsAt = FloatArray(0)

  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val rect = RectF()
  private val sans = Typeface.create("sans-serif", Typeface.NORMAL)
  private val scale = min(1.3f, max(1f, fontScale))
  private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = Typeface.create(sans, 500, false)
    textSize = 13 * dp * scale
  }
  private val bold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = Typeface.create(sans, 700, false)
    textSize = 22 * dp * scale
  }
  private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = Typeface.create(sans, 500, false)
    textSize = 22 * dp * scale
  }
  private val said = TextLayer(bold)
  private val saidSub = TextLayer(light)
  private val ring = Paint(Paint.ANTI_ALIAS_FLAG)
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
    saidSub.say(now?.sub.orEmpty())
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
  val description: String get() = list.mark?.spoken.orEmpty()

  private fun build() {
    if (ribbon.isNotEmpty()) return
    ribbon = list.ribbon(PARTS)
    val names = ArrayList<TextLayer>()
    val at = ArrayList<Float>()
    var before = -1e9f
    for (year in list.years()) {
      val y = area.top + (area.bottom - area.top) * year.fraction.coerceIn(0f, 1f)
      if (y - before > 26 * dp * scale) {
        names += TextLayer(label, year.text)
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
      said.prepare(colors.ink)
      saidSub.prepare(colors.ink)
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
      // The page's ink in a thin ring of its surface: seen on light and dark photos alike.
      set(right - 6 * dp - RING * dp, y - (24 + RING) * dp, right + RING * dp, y + (24 + RING) * dp)
      ring.color = colors.surface
      ring.alpha = (230 * idle).toInt()
      c.drawRoundRect(rect, (3 + RING) * dp, (3 + RING) * dp, ring)
      set(right - 6 * dp, y - 24 * dp, right, y + 24 * dp)
      paint.color = colors.ink
      paint.alpha = (217 * idle).toInt()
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
      paint.color = if (ribbon[k] == 0) colors.unknown else ribbon[k]
      paint.alpha = if (ribbon[k] == 0) (alpha * UNKNOWN_ALPHA).toInt() else alpha
      set(right - long, at + .5f * dp, right, at + part - .5f * dp)
      c.drawRoundRect(rect, part / 2, part / 2, paint)
    }
    for (k in years.indices) {
      val b = bulge(yearsAt[k], y)
      val w = years[k].width
      val x = right - (24 * dp + 46 * dp * b) * held - w
      years[k].paint(c, if (area.rtl) area.width - x - w else x, yearsAt[k] + 5 * dp, .92f * held * (1 - b * 1.4f).coerceIn(0f, 1f))
    }
    if (!bubble(rect)) return
    // The raised surface of the page with a little of the photos' color where the handle is.
    val here = ribbon[((y - area.top) / max(1f, area.bottom - area.top) * PARTS).toInt().coerceIn(0, PARTS - 1)]
    paint.color = if (here == 0) colors.bubble else ColorUtils.blendARGB(colors.bubble, here, TINT)
    paint.alpha = alpha
    val radius = rect.height() / 2
    c.drawRoundRect(rect, radius, radius, paint)
    val baseline = rect.centerY() + 8 * dp * scale
    val gap = if (saidSub.width > 0f) SUB_GAP * dp else 0f
    val start = rect.left + 22 * dp
    // In the reading order of the page.
    if (area.rtl) {
      saidSub.paint(c, start, baseline, held * SUB_ALPHA)
      said.paint(c, start + saidSub.width + gap, baseline, held)
    } else {
      said.paint(c, start, baseline, held)
      saidSub.paint(c, start + said.width + gap, baseline, held * SUB_ALPHA)
    }
  }

  /** Where the month is said while it is held. False: it is not. */
  fun bubble(into: RectF): Boolean {
    val held = grab.value.coerceIn(0f, 1f)
    if (said.width == 0f || held <= .01f) return false
    val half = 27 * dp * scale
    // Inside the room the page leaves, also where the handle is at an end.
    val y = handleY.coerceIn(area.roomTop + half, max(area.roomTop + half, area.roomBottom - half))
    val x = area.width - 6 * dp - 72 * dp * held
    val text = said.width + (if (saidSub.width > 0f) SUB_GAP * dp + saidSub.width else 0f)
    set(x - text - 44 * dp, y - half, x, y + half)
    into.set(rect)
    return true
  }

  private fun set(left: Float, top: Float, right: Float, bottom: Float) {
    if (area.rtl) rect.set(area.width - right, top, area.width - left, bottom) else rect.set(left, top, right, bottom)
  }

  /** Made before it is drawn: drawing makes nothing. */
  private fun prepareScrim() {
    val width = area.width.toFloat()
    val w = WASH * dp
    val a = if (area.rtl) w else width - w
    val b = if (area.rtl) 0f else width
    val key = colors.surface.toLong() * 31 + area.width * 2 + (if (area.rtl) 1 else 0)
    if (scrimFor == key) return
    scrim.shader = LinearGradient(a, 0f, b, 0f, colors.surface and 0xFFFFFF, (colors.surface and 0xFFFFFF) or (0xB3 shl 24), Shader.TileMode.CLAMP)
    scrimFor = key
    // The system makes its side of a shader when that is first drawn, which would be in the middle of a frame.
    ahead.setPosition(0, 0, 1, 1)
    ahead.beginRecording().drawRect(0f, 0f, 1f, 1f, scrim)
    ahead.endRecording()
  }

  private fun paintScrim(c: Canvas, held: Float) {
    val w = WASH * dp
    scrim.alpha = (255 * held).toInt()
    if (area.rtl) c.drawRect(0f, 0f, w, area.height.toFloat(), scrim) else c.drawRect(area.width - w, 0f, area.width.toFloat(), area.height.toFloat(), scrim)
  }

  companion object {
    const val PARTS = 150
    const val STAY = 1200L

    /** Within this of the edge, and this far from its middle, the handle is held. In dp. */
    const val TOUCH = 48f
    const val REACH = 40f

    /** The handle's ends stay this far inside the room the page leaves, in dp: half the handle and a little. */
    const val INSET = 30f

    /** How much of the ribbon's color at the handle the bubble takes. */
    const val TINT = .3f

    /** The year beside the month. */
    private const val SUB_ALPHA = .65f
    private const val SUB_GAP = 7f

    /** Parts of the ribbon nobody knows the color of. */
    private const val UNKNOWN_ALPHA = .3f

    /** The ring around the handle at rest, and the wash behind the ribbon, in dp. */
    private const val RING = 1f
    private const val WASH = 170f
  }
}
