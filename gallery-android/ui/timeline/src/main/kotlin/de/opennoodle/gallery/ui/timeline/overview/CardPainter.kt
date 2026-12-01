package de.opennoodle.gallery.ui.timeline.overview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.SparseArray
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import androidx.core.util.isNotEmpty
import androidx.core.util.size
import de.opennoodle.gallery.core.image.Tile
import de.opennoodle.gallery.core.image.TileTier
import de.opennoodle.gallery.core.image.Tiles
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.FrameSpring
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Colors of the page. On cards words are white, on a shade of their photo. */
data class CardColors(val ink: Int = Color.BLACK, val quiet: Int = Color.DKGRAY, val surface: Int = Color.WHITE, val placeholder: Int = Color.LTGRAY)

/** Draws the cards that can be seen. */
internal class CardPainter(private val scroll: CardScroll, private val sizes: CardSizes, private val yearly: Boolean) {
  var covers: Tiles<Bitmap>? = null
  var words: OverviewWords? = null
  var colors = CardColors()
  var policy = MotionPolicy.Full
  var rtl = false
  var width = 0
  var daysPanel = true

  /** Nothing is asked for: it is covered, or the page it is in still comes in. */
  var hold = false

  private val dp = sizes.dp
  private val gap = 3 * dp
  private val faces = SparseArray<Face>()
  private val pool = ArrayList<Face>()
  private var shownIndex: OverviewIndex? = null

  // ---- tools

  private val picture = Paint(Paint.FILTER_BITMAP_FLAG)
  private val flat = Paint(Paint.ANTI_ALIAS_FLAG)
  private val scrim = Paint()
  private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
  private val sans = Typeface.create("sans-serif", Typeface.NORMAL)
  private val bold = Typeface.create(sans, 700, false)
  private val semibold = Typeface.create(sans, 600, false)
  private val medium = Typeface.create(sans, 500, false)
  private val rect = RectF()
  private val from = Rect()

  private fun sp(size: Float) = size * dp * sizes.fontScale

  // ---- a photo of a card

  /** A photo on a card: what stands in for it, and itself, each in a layer of its own, so that a fade draws nothing anew. */
  private inner class Pic {
    val back = RenderNode("behind")
    val front = RenderNode("photo")
    var position = -1
    var left = 0f
    var top = 0f
    var w = 0f
    var h = 0f
    var tier = TileTier.Large
    var tile: Tile<Bitmap>? = null
    var blur: Tile<Bitmap>? = null
    var zoom = 1f
    var shift = 0f
    private var bornAt = 0L
    private var fades = false
    var alpha = 1f
    var wasDrawn = false

    /** The GPU has this one: it was drawn. */
    var uploaded: Bitmap? = null
    private var isBackEmpty = false
    private var isStale = true

    fun place(position: Int, left: Float, top: Float, w: Float, h: Float, zoom: Float = 1f) {
      this.position = position
      this.left = left
      this.top = top
      this.w = w
      this.h = h
      this.zoom = zoom
      shift = 0f
      tier = tierOf(max(h, w * .75f) * zoom)
      val l = left.roundToInt()
      val t = top.roundToInt()
      val r = (left + w).roundToInt()
      val b = (top + h).roundToInt()
      back.setPosition(l, t, r, b)
      front.setPosition(l, t, r, b)
      front.setHasOverlappingRendering(false)
      front.scaleX = zoom
      front.scaleY = zoom
      front.translationY = 0f
      // Not recorded here: what it last showed may be another row's, or let go. [update] asks, before anything is drawn.
      isStale = true
    }

    /** Which photo this is the snapshot says, so what was shown for another row is gone here. True while it fades. */
    fun update(now: Long): Boolean {
      val index = scroll.index ?: return false
      val best = covers?.best(index.snapshot, position)
      val wasStale = isStale
      isStale = false
      if (best == null || best.tier == TileTier.Blur) {
        if (best !== blur || tile != null || wasStale) {
          blur = best
          tile = null
          recordBack()
          recordFront()
        }
      } else if (best !== tile || wasStale) {
        // A sharper one of what is there already takes its place; the first one fades in where its absence was seen.
        if (best !== tile) {
          fades = tile == null && wasDrawn
          bornAt = now
        }
        tile = best
        blur = null
        recordFront()
      }
      alpha = if (tile == null || !fades) 1f else eased((now - bornAt) / Duration.Base.millis.toFloat())
      if (front.alpha != alpha) front.alpha = alpha
      if (alpha >= 1f) fades = false
      // Nothing is drawn that the photo covers.
      val covered = tile != null && alpha >= 1f
      if (covered != isBackEmpty || wasStale) recordBack(covered)
      wasDrawn = true
      return fades
    }

    fun request() {
      val covers = covers ?: return
      val index = scroll.index ?: return
      if (tile == null) covers.request(index.snapshot, position, TileTier.Blur)
      covers.request(index.snapshot, position, tier)
    }

    fun shift(by: Float) {
      if (by == shift) return
      shift = by
      front.translationY = by
      back.translationY = 0f
    }

    private fun recordBack(empty: Boolean = false) {
      isBackEmpty = empty
      val c = back.beginRecording()
      if (!empty) paintBack(c, 0f, 0f)
      back.endRecording()
    }

    private fun recordFront() {
      val c = front.beginRecording()
      tile?.let { paintPicture(c, it.picture, 0f, 0f) }
      front.endRecording()
    }

    private fun paintBack(c: Canvas, x: Float, y: Float) {
      val blurred = blur
      if (blurred != null) {
        picture.alpha = 255
        paintPicture(c, blurred.picture, x, y)
        return
      }
      val color = scroll.index?.snapshot?.let { if (position in 0 until it.size) it.colors[position] else 0 } ?: 0
      flat.color = if (color == 0) colors.placeholder else color
      c.drawRect(x, y, x + w, y + h, flat)
    }

    private fun paintPicture(c: Canvas, b: Bitmap, x: Float, y: Float) {
      val k = max(w / b.width, h / b.height)
      val sw = w / k
      val sh = h / k
      from.set(((b.width - sw) / 2).roundToInt(), ((b.height - sh) / 2).roundToInt(), ((b.width + sw) / 2).roundToInt(), ((b.height + sh) / 2).roundToInt())
      rect.set(x, y, x + w, y + h)
      c.drawBitmap(b, from, rect, picture)
    }

    fun paint(c: Canvas) {
      if (c.isHardwareAccelerated) {
        c.drawRenderNode(back)
        c.drawRenderNode(front)
        return
      }
      if (tile == null || alpha < 1f) paintBack(c, left, top)
      tile?.takeIf { !it.picture.isRecycled }?.let {
        c.withClip(left, top, left + w, top + h) {
          translate(0f, shift)
          scale(zoom, zoom, left + w / 2, top + h / 2)
          picture.alpha = (255 * alpha).toInt()
          paintPicture(this, it.picture, left, top)
          picture.alpha = 255
        }
      }
    }

    fun forget() {
      tile = null
      blur = null
      position = -1
      wasDrawn = false
      uploaded = null
      fades = false
      back.discardDisplayList()
      front.discardDisplayList()
    }
  }

  // ---- a card

  /** One card as it is drawn: its own layer, made when it comes in, moved while it is there. */
  private inner class Face {
    val root = RenderNode("card")
    val bars = RenderNode("bars")
    val pics = ArrayList<Pic>()
    var used = 0
    lateinit var card: Card
    var madeFor: OverviewIndex? = null
    var madeWords: OverviewWords? = null
    var madeColors: CardColors? = null
    var madeRtl = false
    var isNeeded = false
    val grow = FrameSpring(Spring.Bloom, 0f)
    val press = FrameSpring(Spring.Bouncy, 1f)
    private var dark = 0
    private var months: Array<Span?> = arrayOfNulls(12)
    private var monthColors = IntArray(12)
    private var days: MonthDays? = null
    private var barsTop = 0f
    private var photosWide = 0f
    private var lead = 0f
    private var shade: Shader? = null
    private var side: Shader? = null
    private val clip = Path()

    val hasBars: Boolean get() = yearly && !sizes.isSmall(card.w)

    /** Made, and still there: the system throws away what a layer holds in the first frame it is not part of. */
    fun fits(card: Card) = root.hasDisplayList() && madeFor === scroll.index && madeWords === words && madeColors == colors && madeRtl == rtl &&
      this.card.w == card.w && this.card.h == card.h

    fun make(card: Card) {
      val index = scroll.index ?: return
      val sameCard = madeFor != null && this.card.key == card.key && this.card.w == card.w && this.card.h == card.h
      this.card = card
      madeFor = index
      madeWords = words
      madeColors = colors
      madeRtl = rtl
      if (!sameCard) {
        grow.snap(if (policy.reduced) 1f else 0f)
        grow.target = 1f
        press.snap(1f)
      }
      used = 0
      val w = card.w.roundToInt().coerceAtLeast(1)
      val h = card.h.roundToInt().coerceAtLeast(1)
      root.setPosition(0, 0, w, h)
      root.pivotX = w / 2f
      root.pivotY = h / 2f
      if (card.isHeading) {
        root.clipToOutline = false
        root.setOutline(null)
      } else {
        outline.setRoundRect(0, 0, w, h, radius(card))
        root.setOutline(outline)
        root.clipToOutline = true
        clip.reset()
        clip.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius(card), radius(card), Path.Direction.CW)
        if (yearly) prepareYear(index) else prepareMonth(index)
      }
      for (k in used until pics.size) pics[k].forget()
      val c = root.beginRecording()
      paint(c)
      root.endRecording()
    }

    private fun pic(position: Int, x: Float, top: Float, w: Float, h: Float, zoom: Float = 1f) {
      if (used == pics.size) pics += Pic()
      pics[used++].place(position, if (rtl) card.w - x - w else x, top, w, h, zoom)
    }

    private fun mirrored(x: Float, w: Float) = if (rtl) card.w - x - w else x

    private fun prepareYear(index: OverviewIndex) {
      val cover = index.covers[card.index]
      dark = Shades.dark(index.snapshot.colors[cover].let { if (it == 0) colors.placeholder else it })
      pic(cover, 0f, 0f, card.w, card.h, DRIFT_ZOOM)
      val transparent = dark and 0xffffff
      shade = LinearGradient(0f, card.h * .25f, 0f, card.h, intArrayOf(transparent, transparent or (184 shl 24), dark), floatArrayOf(0f, .573f, 1f), Shader.TileMode.CLAMP)
      if (!hasBars) return
      months.fill(null)
      for (m in index.monthsOf(card.index)) index.months[m].let {
        months[it.monthOfYear] = it
        monthColors[it.monthOfYear] = Shades.vivid(index.color(m))
      }
      barsTop = card.h - 14 * dp - barsHeight
      bars.setPosition(0, 0, card.w.roundToInt(), barsHeight.roundToInt())
      bars.pivotX = 0f
      bars.pivotY = barsHeight - barsFoot
      bars.setHasOverlappingRendering(false)
      bars.translationY = barsTop
      bars.scaleY = grow.value
      val c = bars.beginRecording()
      paintBars(c)
      bars.endRecording()
    }

    private val barsHeight get() = 56 * dp + max(0f, 18 * dp * (min(sizes.fontScale, 1.6f) - 1))
    private val barsFoot get() = 18 * dp * min(sizes.fontScale, 1.6f).coerceAtLeast(1f)
    private val margin get() = if (sizes.isSmall(card.w)) (if (yearly) 16 else 14) * dp else (if (yearly) 22 else 18) * dp

    private fun prepareMonth(index: OverviewIndex) {
      val m = card.index
      val count = card.span.count
      val small = sizes.isSmall(card.w)
      val wide = sizes.isWide(card.w)
      val most = if (wide) ((card.w / dp - 300) / 156).toInt().coerceIn(2, 7) else 1
      val tiles = if (wide) 1 + most + (most + 1) / 2 else when {
        small -> 1
        count >= 24 -> 4
        count >= 8 -> 3
        count >= 2 -> 2
        else -> 1
      }
      val picks = index.picks(m, tiles)
      val rest = picks.size - 1
      val columns = min(most, rest)
      dark = Shades.dark(index.snapshot.colors[picks[0]].let { if (it == 0) colors.placeholder else it })
      // Photos widen to fill the row. Only when that would crop them to a ribbon does the rest become the days panel.
      val enough = 460 * dp * (1 + columns)
      photosWide = if (wide && daysPanel && card.w - enough >= 220 * dp) enough else card.w
      lead = when {
        rest == 0 -> photosWide
        wide -> max(300 * dp, photosWide / (1 + columns))
        else -> card.w / 2
      }
      pic(picks[0], 0f, 0f, lead, card.h)
      shade = LinearGradient(0f, card.h * .35f, 0f, card.h, dark and 0xffffff, (dark and 0xffffff) or (240 shl 24), Shader.TileMode.CLAMP)
      val x = lead + gap
      if (!wide && rest > 0) {
        val w = card.w - x
        val high = if (rest == 1) card.h else (card.h - gap) * 1.2f / 2.2f
        pic(picks[1], x, 0f, w, high)
        val low = rest - 1
        val each = if (low > 0) (w - gap * (low - 1)) / low else 0f
        for (k in 0 until low) pic(picks[2 + k], x + k * (each + gap), high + gap, each, card.h - high - gap)
      } else if (rest > 0) {
        // Every other column is split when there are photos for it.
        val w = (photosWide - lead - gap * columns) / columns
        var spare = rest - columns
        var at = 1
        for (k in 0 until columns) {
          val left = lead + gap + k * (w + gap)
          if (k % 2 == 0 && spare > 0) {
            spare--
            val share = if (k % 4 == 0) 1.3f / 2.3f else 1 / 2.3f
            val high = (card.h - gap) * share
            pic(picks[at++], left, 0f, w, high)
            pic(picks[at++], left, high + gap, w, card.h - high - gap)
          } else pic(picks[at++], left, 0f, w, card.h)
        }
      }
      days = if (photosWide < card.w) index.days(m) else null
      side = if (photosWide < card.w) {
        val a = mirrored(photosWide - 150 * dp, 0f)
        val b = mirrored(photosWide, 0f)
        LinearGradient(a, 0f, b, 0f, dark and 0xffffff, dark, Shader.TileMode.CLAMP)
      } else null
    }

    fun paint(c: Canvas) {
      if (card.isHeading) return paintHeading(c)
      if (!c.isHardwareAccelerated) c.clipPath(clip)
      if (yearly) paintYear(c) else paintMonth(c)
    }

    private fun paintHeading(c: Canvas) {
      val words = words ?: return
      val base = card.h - 14 * dp
      val x = 6 * dp
      text.typeface = bold
      text.letterSpacing = -.025f
      text.textSize = fit(words.year(card.span.year), 40f, card.w * .6f)
      text.color = colors.ink
      val year = words.year(card.span.year)
      val w = text.measureText(year)
      c.drawText(year, mirrored(x, w), base, text)
      text.letterSpacing = 0f
      text.typeface = medium
      text.color = colors.quiet
      val count = words.photos(card.span.count)
      val room = card.w - x - w - 18 * dp
      text.textSize = fit(count, 16f, room)
      val shown = ellipsized(count, room)
      c.drawText(shown, mirrored(x + w + 12 * dp, text.measureText(shown)), base, text)
    }

    private fun paintYear(c: Canvas) {
      for (k in 0 until used) pics[k].paint(c)
      scrim.shader = shade
      c.drawRect(0f, card.h * .25f, card.w, card.h, scrim)
      val words = words ?: return
      val small = sizes.isSmall(card.w)
      val room = card.w - 2 * margin
      val foot = if (hasBars) barsTop - 8 * dp else card.h - 14 * dp
      val count = words.photos(card.span.count)
      text.typeface = medium
      text.letterSpacing = 0f
      text.color = Color.WHITE
      text.alpha = 217
      text.textSize = fit(count, if (small) 13f else 16f, room)
      val line = ellipsized(count, room)
      c.drawText(line, mirrored(margin, text.measureText(line)), foot - text.descent(), text)
      val top = foot - text.descent() + text.ascent()
      val year = words.year(card.span.year)
      text.typeface = bold
      text.letterSpacing = -.025f
      text.alpha = 255
      text.textSize = fit(year, if (small) 36f else 60f, room)
      c.drawText(year, mirrored(margin, text.measureText(year)), top - 4 * dp - text.descent() * .35f, text)
      text.letterSpacing = 0f
      if (!hasBars) return
      paintInitials(c)
      if (c.isHardwareAccelerated) c.drawRenderNode(bars) else {
        c.withTranslation(0f, barsTop) {
          scale(1f, grow.value, 0f, barsHeight - barsFoot)
          paintBars(this)
        }
      }
    }

    /** The shape of the year: a bar per month, as tall as it was busy, in that month's color. */
    private fun paintBars(c: Canvas) {
      val step = (card.w - 2 * margin) / 12
      val w = min(step - 4 * dp, 22 * dp)
      val height = barsHeight - barsFoot
      var most = 1
      for (span in months) if (span != null) most = max(most, span.count)
      val radius = min(w / 2, 7 * dp)
      for (m in 0 until 12) {
        val span = months[m]
        val h = max(4 * dp, if (span == null) 0f else height * sqrt(span.count / most.toFloat()))
        flat.color = if (span == null) Color.WHITE else monthColors[m]
        if (span == null) flat.alpha = 56
        val x = mirrored(margin + step * (m + .5f) - w / 2, w)
        rect.set(x, height - h, x + w, height)
        c.drawRoundRect(rect, radius, radius, flat)
      }
    }

    private fun paintInitials(c: Canvas) {
      val words = words ?: return
      val step = (card.w - 2 * margin) / 12
      text.typeface = semibold
      text.color = Color.WHITE
      text.textSize = min(sp(11f), 11 * dp * 1.6f)
      for (m in 0 until 12) {
        val letter = words.initials[m]
        text.alpha = if (months[m] == null) 102 else 217
        val w = text.measureText(letter)
        c.drawText(letter, mirrored(margin + step * (m + .5f) - w / 2, w), card.h - 14 * dp - 4 * dp, text)
      }
    }

    private fun paintMonth(c: Canvas) {
      val words = words ?: return
      flat.color = dark
      // Between the photos, and where none is.
      if (used > 1 || photosWide < card.w) {
        val x = mirrored(lead, card.w - lead)
        c.drawRect(x, 0f, x + card.w - lead, card.h, flat)
      }
      for (k in 0 until used) pics[k].paint(c)
      scrim.shader = shade
      val x = mirrored(0f, lead)
      c.drawRect(x, card.h * .35f, x + lead, card.h, scrim)
      if (photosWide < card.w) {
        scrim.shader = side
        val a = mirrored(photosWide - 150 * dp, 151 * dp)
        c.drawRect(a, 0f, a + 151 * dp, card.h, scrim)
        paintDays(c)
      }
      val small = sizes.isSmall(card.w)
      val room = lead - 2 * margin
      val count = words.photos(card.span.count)
      text.typeface = medium
      text.letterSpacing = 0f
      text.color = Color.WHITE
      text.alpha = 230
      text.textSize = fit(count, if (small) 13f else 14f, room)
      val line = ellipsized(count, room)
      val base = card.h - margin - text.descent()
      c.drawText(line, mirrored(margin, text.measureText(line)), base, text)
      val top = base + text.ascent()
      val name = words.month(card.span).replaceFirstChar(Char::titlecaseChar)
      text.typeface = bold
      text.letterSpacing = -.018f
      text.alpha = 255
      text.textSize = fit(name, if (small) 21f else 28f, room)
      val shown = ellipsized(name, room)
      c.drawText(shown, mirrored(margin, text.measureText(shown)), top - text.descent() * .6f, text)
      text.letterSpacing = 0f
    }

    /** The month as a line of days, like the months in a year's card: a bar where there are photos, a dot where not. */
    private fun paintDays(c: Canvas) {
      val days = days ?: return
      val words = words ?: return
      val index = scroll.index ?: return
      val left = daysLeft
      val step = daysStep
      val w = min(step * .62f, 14 * dp)
      val top = 40 * dp
      val foot = card.h - 46 * dp
      var most = 1
      for (d in 1..days.size) most = max(most, days.counts[d])
      text.typeface = semibold
      text.color = Color.WHITE
      text.textSize = min(sp(12f), 18 * dp)
      var labelled = Float.NEGATIVE_INFINITY
      for (d in 1..days.size) {
        val on = days.counts[d] > 0
        val middle = left + step * (d - .5f)
        val h = if (on) (foot - top) * (.45f + .55f * sqrt(days.counts[d] / most.toFloat())) else w
        flat.color = if (on) Shades.vivid(index.snapshot.colors[days.firsts[d]]) else Color.WHITE
        if (!on) flat.alpha = 41
        val x = mirrored(middle - w / 2, w)
        rect.set(x, foot - h, x + w, foot)
        c.drawRoundRect(rect, w / 2, w / 2, flat)
        if (!on || middle - labelled < 22 * dp * max(1f, min(sizes.fontScale, 1.6f))) continue
        labelled = middle
        text.alpha = 235
        val number = words.number(d)
        val nw = text.measureText(number)
        c.drawText(number, mirrored(middle - nw / 2, nw), card.h - 26 * dp, text)
      }
    }

    private val daysLeft get() = photosWide + 20 * dp
    private val daysStep get() = (card.w - photosWide - 48 * dp) / (days?.size ?: 31)

    /** The photo a tap at a place of the card goes to, where that is more than the card; -1 otherwise. */
    fun entryAt(x: Float, y: Float): Int {
      if (card.isHeading) return -1
      val mx = if (rtl) card.w - x else x
      if (hasBars && y > barsTop - 8 * dp) {
        val step = (card.w - 2 * margin) / 12
        val m = ((mx - margin) / step).toInt()
        return if (mx >= margin && m < 12) months[m]?.start ?: -1 else -1
      }
      val days = days
      if (!yearly && days != null && mx > photosWide && y > 24 * dp) {
        // A single day is a narrow target, so a tap takes the nearest one that has photos.
        val want = ((mx - daysLeft) / daysStep).toInt() + 1
        var best = -1
        for (d in 1..days.size) if (days.firsts[d] >= 0 && (best < 0 || abs(d - want) < abs(best - want))) best = d
        return if (best < 0) -1 else days.firsts[best]
      }
      return -1
    }

    /** Further than the card itself a screen reader can go: (what, where). */
    fun entries(): List<Pair<String, Int>> {
      val words = words ?: return emptyList()
      val index = scroll.index ?: return emptyList()
      if (card.isHeading) return emptyList()
      if (hasBars) return months.mapNotNull { span -> span?.let { words.entry(words.monthAndYear(it), it.count) to it.start } }
      val days = days ?: return emptyList()
      return (1..days.size).filter { days.counts[it] > 0 }.map { words.entry(words.day(index.snapshot.days[days.firsts[it]]), days.counts[it]) to days.firsts[it] }
    }

    fun step(seconds: Float): Boolean {
      var moving = false
      if (grow.isMoving && hasBars) {
        grow.step(seconds, policy.reduced)
        bars.scaleY = grow.value
        moving = true
      }
      if (press.isMoving) {
        press.step(seconds, policy.reduced)
        moving = true
      }
      return moving
    }

    fun forget() {
      for (pic in pics) pic.forget()
      used = 0
      madeFor = null
      days = null
      root.discardDisplayList()
      bars.discardDisplayList()
    }
  }

  private val outline = Outline()

  fun radius(card: Card): Float = (if (sizes.isSmall(card.w)) 24 else if (yearly) 32 else 28) * dp

  /** As large as it may be and fits, never less than half. Leaves the paint at no size: the caller sets it. */
  private fun fit(words: String, size: Float, room: Float): Float {
    val wanted = sp(size)
    text.textSize = wanted
    val w = text.measureText(words)
    return if (w <= room || w == 0f) wanted else max(wanted * room / w, wanted * .5f)
  }

  private fun ellipsized(words: String, room: Float): String =
    if (text.measureText(words) <= room) words else TextUtils.ellipsize(words, text, room, TextUtils.TruncateAt.END).toString()

  // ---- what is drawn

  /** Places in the list of cards of what is on the screen. */
  var first = 0
    private set
  var last = -1
    private set
  private var lastY = Float.NaN
  private var speed = 0f
  private var down = true

  /** Something has to be drawn again although nothing was scrolled. */
  var isAnimating = false
    private set

  /** Before a frame: what comes in is made, what is there moved on. */
  fun plan(now: Long, seconds: Float, viewHeight: Int) {
    val places = scroll.places
    if (shownIndex !== scroll.index) {
      shownIndex = scroll.index
      covers?.indexChanged()
    }
    isAnimating = false
    toUpload = null
    if (places == null || !scroll.hasCards) {
      first = 0
      last = -1
      if (faces.isNotEmpty()) forget()
      return
    }
    val y = scroll.y
    if (!lastY.isNaN() && seconds > 0f) {
      speed = (y - lastY) / seconds
      if (y != lastY) down = y > lastY
    }
    lastY = y
    // A pinch shows more of the list than there is room for.
    val zoom = scroll.zoom
    val out = if (zoom < 1f) viewHeight * (1 / zoom - 1) else 0f
    first = places.firstEndingAfter(y - out)
    last = first - 1
    while (last + 1 < places.cards.size && places.cards[last + 1].y < y + viewHeight + out) last++
    val ahead = AHEAD + places.columns
    val a = max(0, if (down) first - 1 else first - ahead)
    val b = min(places.cards.size - 1, if (down) last + ahead else last + 1)
    for (k in 0 until faces.size) faces.valueAt(k).isNeeded = false
    for (k in a..b) faces.get(places.cards[k].key)?.isNeeded = true
    var k = faces.size - 1
    while (k >= 0) {
      val face = faces.valueAt(k)
      if (!face.isNeeded) {
        face.forget()
        faces.removeAt(k)
        if (pool.size < MOST_POOLED) pool += face
      }
      k--
    }
    val asks = !hold && !scroll.isFasterThan(PACE, speed)
    var making = 1
    for (i in first..last) if (update(places.cards[i], now, seconds, asks)) isAnimating = true
    // The next ones are made one a frame, and not while the fingers change everything.
    if (!scroll.isMoving) for (i in a..b) if (i < first || i > last) {
      val card = places.cards[i]
      val face = faces.get(card.key)
      if (face == null || !face.fits(card)) {
        if (making-- <= 0) {
          isAnimating = true
          continue
        }
      }
      update(card, now, seconds, asks)
      faces.get(card.key)?.let { ahead -> for (p in 0 until ahead.used) uploadLater(ahead.pics[p]) }
    }
    if (toUpload != null) isAnimating = true
    // After the asking: what was asked for is looked up now and not in a frame that may never come.
    if (covers?.endFrame(MOST_PICTURES) == true) isAnimating = true
  }

  private fun update(card: Card, now: Long, seconds: Float, asks: Boolean): Boolean {
    var face = faces.get(card.key)
    if (face == null) {
      face = if (pool.isEmpty()) Face() else pool.removeAt(pool.size - 1)
      face.card = card
      faces.put(card.key, face)
    }
    if (!face.fits(card)) face.make(card) else face.card = card
    var moving = face.step(seconds)
    for (k in 0 until face.used) {
      val pic = face.pics[k]
      if (asks) pic.request()
      if (pic.update(now)) moving = true
    }
    if (yearly && face.used > 0) {
      // The cover drifts more slowly than the card.
      val middle = scroll.viewport / 2
      val at = if (middle > 0f) ((card.y + card.h / 2 - scroll.y - middle) / middle).coerceIn(-1f, 1f) else 0f
      face.pics[0].shift(if (policy.reduced) 0f else -at * card.h * DRIFT)
    }
    return moving
  }

  /** Where a card is drawn, in pixels of the view before the pinch's scale: its left edge and top. */
  fun left(k: Int): Float {
    val card = scroll.places!!.cards[k]
    var x = card.x
    if (scroll.isSliding && !policy.reduced) scroll.fromX(k).let { if (!it.isNaN()) x = it + (x - it) * scroll.sliding }
    return if (rtl) width - x - card.w else x
  }

  fun top(k: Int): Float {
    val card = scroll.places!!.cards[k]
    var y = card.y - scroll.y
    if (scroll.isSliding && !policy.reduced) scroll.fromY(k).let { if (!it.isNaN()) y = it + (y - it) * scroll.sliding }
    return y
  }

  fun paint(canvas: Canvas) {
    val places = scroll.places ?: return
    drawUpload(canvas)
    for (k in first..last) {
      val card = places.cards[k]
      val face = faces.get(card.key) ?: continue
      val alpha = if (scroll.isSliding && (policy.reduced || scroll.fromX(k).isNaN())) scroll.sliding.coerceIn(0f, 1f) else 1f
      val x = left(k)
      val y = top(k)
      val root = face.root
      if (canvas.isHardwareAccelerated) {
        root.translationX = x
        root.translationY = y
        root.scaleX = face.press.value
        root.scaleY = face.press.value
        for (p in 0 until face.used) face.pics[p].let { it.uploaded = it.tile?.picture }
        if (root.alpha != alpha) root.alpha = alpha
        canvas.drawRenderNode(root)
      } else {
        canvas.withTranslation(x, y) {
          scale(face.press.value, face.press.value, card.w / 2, card.h / 2)
          face.paint(this)
        }
      }
    }
  }

  /** Cards as they will be, without anything in them. */
  fun paintSkeleton(canvas: Canvas, columns: Int, width: Float, head: Float, height: Int) {
    flat.color = colors.placeholder
    val card = (width - sizes.gap * (columns - 1)) / columns
    val h = if (yearly) sizes.year(card) else sizes.month(card)
    val radius = (if (sizes.isSmall(card)) 24 else if (yearly) 32 else 28) * dp
    var y = head + if (yearly) 0f else sizes.heading + sizes.gap
    while (y < height) {
      for (c in 0 until columns) {
        val x = sizes.side + c * (card + sizes.gap)
        rect.set(x, y, x + card, y + h)
        canvas.drawRoundRect(rect, radius, radius, flat)
      }
      y += h + sizes.gap
    }
  }

  // ---- for touches and screen readers

  // The GPU gets a picture when it is first drawn, which takes it a millisecond or more. So those of the next cards are drawn once
  // where nobody sees it, one a frame, before the cards come in.
  private var toUpload: Pic? = null

  private fun uploadLater(pic: Pic) {
    if (toUpload == null && pic.tile != null && pic.uploaded !== pic.tile!!.picture) toUpload = pic
  }

  private fun drawUpload(c: Canvas) {
    val pic = toUpload ?: return
    val bitmap = pic.tile?.picture?.takeIf { !it.isRecycled } ?: return
    picture.alpha = 1
    rect.set(0f, 0f, 4f, 4f)
    c.drawBitmap(bitmap, null, rect, picture)
    picture.alpha = 255
    pic.uploaded = bitmap
  }

  private fun face(card: Card): Face? = faces.get(card.key)?.takeIf { it.madeFor != null }

  fun entryAt(k: Int, x: Float, y: Float): Int = face(scroll.places!!.cards[k])?.entryAt(x - left(k), y - top(k)) ?: -1

  fun entries(card: Card): List<Pair<String, Int>> = face(card)?.entries().orEmpty()

  fun press(card: Card, down: Boolean) {
    if (policy.reduced && down) return
    face(card)?.press?.target = if (down) PRESSED else 1f
  }

  /** As the system does with layers that were not drawn. */
  internal fun loseLayers() {
    for (k in 0 until faces.size) faces.valueAt(k).root.discardDisplayList()
  }

  /** Every card on the screen has something to draw. */
  internal fun isMade(): Boolean {
    val places = scroll.places ?: return false
    for (k in first..last) if (face(places.cards[k])?.root?.hasDisplayList() != true) return false
    return last >= first
  }

  /** Every photo on the screen is as sharp as it gets. */
  fun isComplete(): Boolean {
    val places = scroll.places ?: return false
    if (last < first) return false
    for (k in first..last) {
      val face = face(places.cards[k]) ?: return false
      for (p in 0 until face.used) if (face.pics[p].tile == null || face.pics[p].alpha < 1f) return false
    }
    return true
  }

  /** What is drawn is let go, with the pictures in it. */
  fun forget() {
    for (k in 0 until faces.size) faces.valueAt(k).forget()
    faces.clear()
    pool.clear()
  }

  val held: Int get() = faces.size

  private companion object {
    const val DRIFT_ZOOM = 1.22f
    const val DRIFT = .1f
    const val PRESSED = .96f
    const val AHEAD = 2
    const val MOST_PICTURES = 1
    const val MOST_POOLED = 24

    /** Screens a second above which nothing is asked for that will be gone. */
    const val PACE = 5f

    fun eased(t: Float): Float {
      val left = 1 - t.coerceIn(0f, 1f)
      return 1 - left * left
    }

    fun tierOf(side: Float): TileTier = when {
      side <= 130 -> TileTier.Small
      side <= 420 -> TileTier.Medium
      else -> TileTier.Large
    }
  }
}
