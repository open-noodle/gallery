package de.opennoodle.gallery.ui.timeline

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.ui.motion.FrameSpring
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.Spring
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * The library as a ribbon of its own colors. At rest a handle on the edge that hides when idle; held, the ribbon bulges around the
 * finger and says where it is. It follows the finger exactly; the list follows it, month by month unless [isSmooth].
 */
internal class Scrubber(private val model: GridModel, private val dp: Float, fontScale: Float, private val play: (Haptic) -> Unit, private val scrollTo: (Double) -> Unit) {
  var words: DateWords? = null
  var isSmooth = false

  /** In a flow of photos by upload there are no months to go to. */
  var isOffered = true

  var isActive = false
    private set
  private val shown = FrameSpring(Spring.Fade)
  private val grab = FrameSpring(Spring.Density)
  private var grabAt = 0f
  private var lastMove = Long.MIN_VALUE / 2
  private var fingerY = 0f
  private var month = Int.MIN_VALUE
  private var text = ""
  private var ribbon = IntArray(0)
  private var years: Array<String> = emptyArray()
  private var yearsAt = FloatArray(0)
  private var track: ScrubTrack? = null
  private var trackOf: IndexSnapshot? = null
  private var trackIn: GridLayout? = null

  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val label = Paint(Paint.ANTI_ALIAS_FLAG)
  private val rect = RectF()
  private val sans = Typeface.create("sans-serif", Typeface.NORMAL)
  private val bold = Typeface.create(sans, 700, false)
  private val medium = Typeface.create(sans, 500, false)
  private val scale = min(1.3f, max(1f, fontScale))
  private var scrim: Paint? = null
  private var scrimFor = 0L

  val top: Float get() = model.metrics.topInset + 96 * dp
  val bottom: Float get() = model.metrics.height - model.metrics.bottomInset - 104 * dp

  /** There is enough to scroll through, and room for a track. */
  val isUseful: Boolean get() = isOffered && model.hasPhotos && bottom - top > 120 * dp && model.maxScroll() >= model.metrics.height * 2

  val fraction: Float get() = model.maxScroll().let { if (it > 0) (model.scroll / it).toFloat().coerceIn(0f, 1f) else 0f }

  /** Let go between two months, the handle goes to where the list is. */
  private val slip = FrameSpring(Spring.Density)

  val handleY: Float get() = if (isActive) fingerY else top + (bottom - top) * fraction + slip.value

  /** It scrolled, so it shows itself for a moment. */
  fun moved(now: Long) {
    lastMove = now
  }

  fun reset() {
    track = null
  }

  fun track(): ScrubTrack? {
    val snapshot = model.snapshot ?: return null
    val layout = model.layout()
    val known = track
    if (known != null && trackOf === snapshot && trackIn === layout) return known
    trackOf = snapshot
    trackIn = layout
    ribbon = IntArray(0)
    return ScrubTrack(layout, snapshot, model.maxScroll()).also { track = it }
  }

  fun isOnHandle(x: Float, y: Float): Boolean = shown.value > .3f && isUseful && !model.isZooming &&
    (if (model.metrics.rtl) x < TOUCH * dp else x > model.metrics.width - TOUCH * dp) && abs(y - handleY) < 40 * dp

  /** The strip the system's back gesture leaves alone, or null: not while there is nothing to hold. */
  fun exclusion(into: android.graphics.Rect): Boolean {
    if (!isUseful || shown.target == 0f) return false
    val y = handleY
    val width = model.metrics.width
    if (model.metrics.rtl) into.set(0, (y - 40 * dp).toInt(), (TOUCH * dp).toInt(), (y + 40 * dp).toInt())
    else into.set((width - TOUCH * dp).toInt(), (y - 40 * dp).toInt(), width, (y + 40 * dp).toInt())
    return true
  }

  fun start(y: Float) {
    val handle = handleY
    isActive = true
    slip.snap(0f)
    // The handle keeps the place it was grabbed at, so it does not jump under the finger.
    grabAt = handle - y
    fingerY = handle
    play(Haptic.DragStart)
    build()
    month = Int.MIN_VALUE
    name(silent = true)
  }

  fun move(y: Float) {
    fingerY = (y + grabAt).coerceIn(top, bottom)
    val fraction = ((fingerY - top) / (bottom - top)).coerceIn(0f, 1f)
    val track = track() ?: return
    scrollTo(if (isSmooth || !track.snaps) fraction * model.maxScroll() else track.snapped(fraction, model.metrics.readFrom))
    name(silent = false)
  }

  fun end(now: Long) {
    if (!isActive) return
    isActive = false
    slip.value = fingerY - (top + (bottom - top) * fraction)
    slip.speed = 0f
    slip.target = 0f
    moved(now)
    play(Haptic.End)
  }

  /** One month on or back. */
  fun step(months: Int, now: Long) {
    val track = track() ?: return
    scrollTo(track.month(model.scroll, model.metrics.readFrom, months))
    moved(now)
  }

  private fun name(silent: Boolean) {
    val snapshot = model.snapshot ?: return
    val day = snapshot.days[model.topPosition().coerceIn(0, snapshot.size - 1)]
    val now = periodOf(day, Period.Month)
    if (now == month) return
    if (!silent) play(if (now / 12 != month / 12) Haptic.Tick else Haptic.FastTick)
    month = now
    text = words?.monthAndYear(LocalDate.ofEpochDay(day.toLong())).orEmpty()
  }

  /** What it says where the list is now. */
  fun description(): String {
    val snapshot = model.snapshot ?: return ""
    if (snapshot.size == 0) return ""
    return words?.monthAndYear(LocalDate.ofEpochDay(snapshot.days[model.topPosition().coerceIn(0, snapshot.size - 1)].toLong())).orEmpty()
  }

  private fun build() {
    val track = track() ?: return
    if (ribbon.isNotEmpty()) return
    val hsv = FloatArray(3)
    ribbon = track.ribbon(COUNT) { color ->
      Color.colorToHSV(color, hsv)
      hsv[1] * .8f + hsv[2] * .2f
    }
    for (k in ribbon.indices) {
      if (ribbon[k] == 0) continue
      Color.colorToHSV(ribbon[k], hsv)
      hsv[1] = (hsv[1] * 1.35f).coerceAtMost(.9f)
      hsv[2] = hsv[2].coerceIn(.45f, .92f)
      ribbon[k] = Color.HSVToColor(hsv)
    }
    val names = ArrayList<String>()
    val at = ArrayList<Float>()
    var before = -1e9f
    for ((year, fraction) in track.years()) {
      val y = top + (bottom - top) * fraction
      if (y - before > 26 * dp * scale) {
        names += words?.year(LocalDate.of(year, 1, 1)).orEmpty()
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

  /** True while something moves. [wakeIn] says when it has to be drawn again otherwise, or -1. */
  fun plan(now: Long, seconds: Float, quiet: Boolean, reduced: Boolean): Boolean {
    if (!isUseful) {
      wakeIn = -1
      return false
    }
    shown.target = if (isActive || !quiet && now - lastMove < STAY) 1f else 0f
    grab.target = if (isActive) 1f else 0f
    shown.step(seconds)
    grab.step(seconds, reduced)
    slip.step(seconds, reduced)
    wakeIn = if (shown.target == 1f && !isActive) STAY + 50 - (now - lastMove) else -1
    return shown.isMoving || grab.isMoving || slip.isMoving
  }

  var wakeIn = -1L
    private set

  fun paint(c: Canvas, colors: GridColors) {
    if (!isUseful) return
    val width = model.metrics.width.toFloat()
    val rtl = model.metrics.rtl
    val y = handleY
    val right = width - 6 * dp
    val held = grab.value.coerceIn(0f, 1f)
    if (held > .01f && ribbon.isNotEmpty()) {
      paintScrim(c, colors, held)
      val alpha = (255 * held).toInt()
      val part = (bottom - top) / COUNT
      for (k in 0 until COUNT) {
        val at = top + k * part
        val long = 3 * dp + (9 * dp + 46 * dp * bulge(at, y)) * grab.value
        paint.color = if (ribbon[k] == 0) colors.placeholder else ribbon[k]
        paint.alpha = alpha
        set(right - long, at + .5f * dp, right, at + part - .5f * dp, width, rtl)
        c.drawRoundRect(rect, part / 2, part / 2, paint)
      }
      label.textSize = 13 * dp * scale
      label.typeface = medium
      for (k in years.indices) {
        val b = bulge(yearsAt[k], y)
        label.color = colors.ink
        label.alpha = (235 * held * (1 - b * 1.4f).coerceIn(0f, 1f)).toInt()
        val w = label.measureText(years[k])
        val x = right - (24 * dp + 46 * dp * b) * held - w
        c.drawText(years[k], if (rtl) width - x - w else x, yearsAt[k] + 5 * dp, label)
      }
      label.textSize = 22 * dp * scale
      label.typeface = bold
      val w = label.measureText(text)
      val x = right - 72 * dp * held
      set(x - w - 44 * dp, y - 27 * dp * scale, x, y + 27 * dp * scale, width, rtl)
      paint.color = colors.accent
      paint.alpha = alpha
      c.drawRoundRect(rect, 27 * dp, 27 * dp, paint)
      label.color = colors.onAccent
      label.alpha = alpha
      c.drawText(text, rect.left + 22 * dp, y + 8 * dp * scale, label)
    }
    val idle = shown.value.coerceIn(0f, 1f) * (1 - held)
    if (idle > .01f) {
      paint.color = colors.accent
      paint.alpha = (255 * idle).toInt()
      set(right - 6 * dp, y - 24 * dp, right, y + 24 * dp, width, rtl)
      c.drawRoundRect(rect, 3 * dp, 3 * dp, paint)
    }
  }

  private fun set(left: Float, top: Float, right: Float, bottom: Float, width: Float, rtl: Boolean) {
    if (rtl) rect.set(width - right, top, width - left, bottom) else rect.set(left, top, right, bottom)
  }

  private fun paintScrim(c: Canvas, colors: GridColors, held: Float) {
    val width = model.metrics.width.toFloat()
    val w = 220 * dp
    val a = if (model.metrics.rtl) w else width - w
    val b = if (model.metrics.rtl) 0f else width
    val key = colors.surface.toLong() * 31 + model.metrics.width * 2 + (if (model.metrics.rtl) 1 else 0)
    var p = scrim
    if (p == null || scrimFor != key) {
      p = Paint().apply { shader = LinearGradient(a, 0f, b, 0f, colors.surface and 0xFFFFFF, (colors.surface and 0xFFFFFF) or (0xE6 shl 24), Shader.TileMode.CLAMP) }
      scrim = p
      scrimFor = key
    }
    p.alpha = (255 * held).toInt()
    c.drawRect(min(a, b), 0f, max(a, b), model.metrics.height.toFloat(), p)
  }

  private companion object {
    const val COUNT = 150
    const val STAY = 1200L

    /** Within this of the edge the handle is held, in dp. */
    const val TOUCH = 48f
  }
}
