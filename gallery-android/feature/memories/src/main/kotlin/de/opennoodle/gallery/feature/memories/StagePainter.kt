package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import android.graphics.Canvas as NativeCanvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.withClip
import androidx.core.graphics.withSave
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// design: the night the player draws its photos on, the same in light and dark
internal val Night = Color(0xFF0E0F12)

internal fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

/**
 * Where a photo of [ratio] rests on a page of [w] by [h]: all of the page when that crops a third at most, else a little larger than it
 * fits. A film fits.
 */
internal fun restWidth(ratio: Float, w: Float, h: Float, isFilm: Boolean): Float {
  val fit = min(w, h * ratio)
  val cover = max(w, h * ratio)
  val bleed = fit / cover
  return if (isFilm) fit else if (bleed > .66f) cover else fit * min(1.14f, 1f / bleed)
}


/** How much a blurred copy of a photo covers the color beneath it, around the photo. As on iOS. */
private const val BLUR = .75f

/** Between the photos of a collage, in dp. */
private const val SEAM = 2f

/** Everything that is drawn each frame and is no text. No object is made for it. */
private class StagePainter(private val m: PlayerState, private val density: Float, private val rtl: Boolean) {
  private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
  private val flat = Paint()
  private val clip = Path()
  private val full = RectF()
  private val box = RectF()
  private val dst = RectF()
  private val part = RectF()
  private val page = RectF()
  private val src = Rect()

  /** The middle of [b], as large as covers [to]. */
  private fun put(c: NativeCanvas, b: Bitmap, to: RectF, a: Float) {
    if (b.isRecycled || to.isEmpty) return
    val k = max(to.width() / b.width, to.height() / b.height)
    val sw = to.width() / k
    val sh = to.height() / k
    src.set(((b.width - sw) / 2).toInt(), ((b.height - sh) / 2).toInt(), ((b.width + sw) / 2 + .5f).toInt(), ((b.height + sh) / 2 + .5f).toInt())
    paint.alpha = (255 * a).toInt()
    c.drawBitmap(b, src, to, paint)
  }

  private fun rest(s: Shot, on: RectF, out: RectF) {
    val r = s.best?.let(s::shape) ?: s.ratio.takeIf { it > 0f } ?: (on.width() / on.height())
    var pw = restWidth(r, on.width(), on.height(), s.isFilm)
    var ox = 0f
    var oy = 0f
    if (!m.policy.reduced && !s.isFilm) {
      val growth = if (s.k % 2 == 0) .07f * s.t else .075f - .065f * s.t
      pw *= 1 + growth
      val a = s.k * 2.1f
      ox = cos(a) * growth * pw * .22f
      oy = sin(a) * growth * pw / r * .22f
    }
    val ph = pw / r
    // A photo that fills the page keeps filling it while it moves.
    if (pw >= on.width()) ox = ox.coerceIn(-(pw - on.width()) / 2, (pw - on.width()) / 2)
    if (ph >= on.height()) oy = oy.coerceIn(-(ph - on.height()) / 2, (ph - on.height()) / 2)
    out.set(on.centerX() - pw / 2 + ox, on.centerY() - ph / 2 + oy, on.centerX() + pw / 2 + ox, on.centerY() + ph / 2 + oy)
  }

  private fun night(s: Shot) = lerp(Night, Color(s.color), .42f).toArgb()

  private fun tint(c: NativeCanvas, s: Shot, on: RectF, a: Float) {
    flat.color = night(s)
    flat.alpha = (255 * a).toInt()
    c.drawRect(on, flat)
    s.hash?.let { put(c, it, on, a * BLUR) }
  }

  /** So much of [on] the photos of a collage share: all but its foot. A card has no foot. */
  private fun shared(on: RectF) = on.height() * (1 - m.foot / m.size.height * m.open.coerceIn(0f, 1f))

  /** Where the [k]th photo of a slide that several share goes in [on]: above its foot, half a seam from each neighbour. */
  private fun cell(s: Slide, k: Int, on: RectF, out: RectF) {
    val p = s.places[k]
    val x = if (rtl) 1 - p.x - p.width else p.x
    val half = SEAM * density / 2
    val height = shared(on)
    out.set(
      on.left + (x * on.width()).toFloat() + if (x > .001) half else 0f, on.top + (p.y * height).toFloat() + if (p.y > .001) half else 0f,
      on.left + ((x + p.width) * on.width()).toFloat() - if (x + p.width < .999) half else 0f, on.top + ((p.y + p.height) * height).toFloat() - if (p.y + p.height < .999) half else 0f,
    )
  }

  /** The photos that share a slide, at rest. Below them is a blurred copy of the first. */
  private fun shared(c: NativeCanvas, s: Slide, on: RectF, a: Float) {
    tint(c, s.shot, on, a)
    flat.color = Night.toArgb()
    flat.alpha = (255 * a).toInt()
    c.drawRect(on.left, on.top, on.right, on.top + shared(on), flat)
    for (k in s.shots.indices) {
      cell(s, k, on, part)
      photo(c, s.shots[k], part, a)
    }
  }

  private fun photo(c: NativeCanvas, s: Shot, to: RectF, a: Float) {
    val b = s.best
    if (b == null) {
      flat.color = s.color
      flat.alpha = (255 * a).toInt()
      c.drawRect(to, flat)
      return
    }
    val u = s.under
    if (u != null && s.swap.value < 1f) {
      put(c, u, to, a)
      put(c, b, to, a * s.swap.value)
    } else put(c, b, to, a)
  }

  /** One memory's page. The shift moves the picture against the page while pages slide. */
  private fun page(c: NativeCanvas, r: Reel?, on: RectF, shiftX: Float, shiftY: Float, current: Boolean) {
    if (r == null) {
      flat.color = Night.toArgb()
      c.drawRect(on, flat)
      return
    }
    val o = if (current) m.out else null
    val f = if (o != null) m.fade.value else 1f
    if (o != null && f < 1f) slide(c, o, on, shiftX, shiftY, 1f, 0f)
    slide(c, r.slide, on, shiftX, shiftY, f, if (o != null && !m.policy.reduced) (1 - f) * m.way * 14 * density * (if (rtl) -1 else 1) else 0f)
  }

  private fun slide(c: NativeCanvas, slide: Slide, on: RectF, shiftX: Float, shiftY: Float, f: Float, lean: Float) {
    val s = slide.shot
    if (slide.isShared) {
      if (shiftX != 0f || shiftY != 0f || lean != 0f) tint(c, s, on, f)
      dst.set(on)
      dst.offset(shiftX + lean, shiftY)
      return shared(c, slide, dst, f)
    }
    rest(s, on, dst)
    if (!(dst.contains(on) && s.sharp != null) || f < 1f) tint(c, s, on, f)
    dst.offset(shiftX + lean, shiftY)
    photo(c, s, dst, f)
  }

  fun draw(c: NativeCanvas, w: Float, h: Float) {
    val p = m.open
    val q = p.coerceIn(0f, 1f)
    val d = m.drag.value
    val pull = (max(0f, d.y) / (h * .5f)).coerceIn(0f, 1f)
    val bk = m.back.value
    val z = (1f - .34f * pull) * (1 - .1f * bk)
    full.set(w / 2 - w * z / 2 + d.x, h / 2 - h * z / 2 + d.y, w / 2 + w * z / 2 + d.x, h / 2 + h * z / 2 + d.y)
    val reel = m.now
    val cell = m.cell
    if (m.tile != null && cell != null && reel != null) return toTile(c, reel.slide, m.flying ?: reel.shot, cell, w, h, p, q)

    // The page in its window: from the card to the whole screen.
    var alpha = 1f
    if (cell != null) {
      if (p >= 0f) box.set(mix(cell.left, full.left, p), mix(cell.top, full.top, p), mix(cell.right, full.right, p), mix(cell.bottom, full.bottom, p)) else {
        // Not larger than its place: it swings a little smaller.
        val k = (1f + p * .7f).coerceIn(.9f, 1f) / 2
        box.set(cell.centerX() - cell.width() * k, cell.centerY() - cell.height() * k, cell.centerX() + cell.width() * k, cell.centerY() + cell.height() * k)
      }
    } else {
      val k = .9f + .1f * min(p, 1f)
      box.set(full.centerX() - full.width() * k / 2, full.centerY() - full.height() * k / 2, full.centerX() + full.width() * k / 2, full.centerY() + full.height() * k / 2)
      alpha = q
    }
    flat.color = android.graphics.Color.BLACK
    flat.alpha = (255 * (.62f * q * (1 - pull * .8f) * (1 - .4f * bk))).toInt()
    c.drawRect(0f, 0f, w, h, flat)
    flat.alpha = 255
    val corner = m.play.cards?.radius ?: (26 * density)
    val rad = max(mix(corner, 32 * density * min(1f, pull * 3), q), 32 * density * bk)
    val save = if (alpha < 1f) c.saveLayerAlpha(box, (255 * alpha).toInt()) else c.save()
    if (rad > .5f) {
      clip.rewind()
      clip.addRoundRect(box, rad, rad, Path.Direction.CW)
      c.clipPath(clip)
    } else c.clipRect(box)
    when {
      m.slide.value != Offset.Zero && q > .99f -> pages(c, reel, w, h)
      reel == null -> page(c, null, box, 0f, 0f, true)
      q > .9995f && p <= 1f -> page(c, reel, full, 0f, 0f, true)
      else -> flying(c, reel.slide, cell, p)
    }
    if (cell != null && q < .6f) card(c, reel, cell, q)
    c.restoreToCount(save)
  }

  /** To its tile: the page goes, the photo itself flies. */
  private fun toTile(c: NativeCanvas, slide: Slide, s: Shot, cell: RectF, w: Float, h: Float, p: Float, q: Float) {
    c.withSave {
      flat.color = night(s)
      flat.alpha = (255 * q * q).toInt()
      c.drawRect(0f, 0f, w, h, flat)
      if (slide.isShared) {
        // The others go with the page.
        shared(c, slide, full, q * q)
        cell(slide, slide.shots.indexOf(s), full, dst)
      } else rest(s, full, dst)
      val rad = m.tile?.corner ?: 0f
      if (p >= 0f) dst.set(mix(cell.left, dst.left, p), mix(cell.top, dst.top, p), mix(cell.right, dst.right, p), mix(cell.bottom, dst.bottom, p)) else {
        val k = (1f + p * 2.4f).coerceIn(.72f, 1f) / 2
        dst.set(cell.centerX() - cell.width() * k, cell.centerY() - cell.height() * k, cell.centerX() + cell.width() * k, cell.centerY() + cell.height() * k)
      }
      clip.rewind()
      clip.addRoundRect(dst, rad * (1 - q), rad * (1 - q), Path.Direction.CW)
      c.clipPath(clip)
      photo(c, s, dst, 1f)
    }
  }

  private fun pages(c: NativeCanvas, reel: Reel?, w: Float, h: Float) {
    val slide = m.slide.value
    val side = slide.y == 0f
    val span = if (side) w else h
    val sign = if (side && rtl) -1f else 1f
    val s = (if (side) slide.x else slide.y) * sign / span
    val other = m.play.reel(m.play.at + if (s < 0) 1 else -1).takeIf { !(m.restarting && s < 0) }
    val has = if (s < 0) m.play.at < m.play.memories.size else m.play.at > 0
    // The page on top.
    val over = m.shift(if (s < 0) 1 else 0, s)
    val under = m.shift(if (s < 0) 0 else -1, s)
    if (s < 0 || has) {
      lay(c, if (s < 0) reel else other, under, 0f, s < 0, span, sign, side)
      flat.color = android.graphics.Color.BLACK
      flat.alpha = (130 * (1 - over).coerceIn(0f, 1f)).toInt()
      c.drawRect(page, flat)
      flat.alpha = 255
    } else {
      flat.color = Night.toArgb()
      c.drawRect(full, flat)
    }
    if (s > 0 || has) lay(c, if (s < 0) other else reel, over, -over * .2f, s > 0, span, sign, side)
  }

  private fun lay(c: NativeCanvas, r: Reel?, at: Float, inner: Float, current: Boolean, span: Float, sign: Float, side: Boolean) {
    page.set(full)
    page.offset(if (side) at * span * sign else 0f, if (side) 0f else at * span * sign)
    c.withClip(page) { page(c, r, page, if (side) inner * span * sign else 0f, if (side) 0f else inner * span * sign, current) }
  }

  /** In flight the photo opens from the card's crop to its own shape. */
  private fun flying(c: NativeCanvas, slide: Slide, cell: RectF?, p: Float) {
    if (slide.isShared) return shared(c, slide, box, 1f)
    val s = slide.shot
    val o = m.out?.takeUnless { it.isShared }?.shot
    tint(c, s, box, 1f)
    rest(s, full, dst)
    if (cell != null) {
      if (p >= 0f) dst.set(mix(cell.left, dst.left, p), mix(cell.top, dst.top, p), mix(cell.right, dst.right, p), mix(cell.bottom, dst.bottom, p)) else dst.set(box)
    }
    if (o != null && m.fade.value < 1f) photo(c, o, dst, 1f)
    photo(c, s, dst, if (o != null) m.fade.value else 1f)
  }

  /** The card it belongs to, coming up as it lands. */
  private fun card(c: NativeCanvas, reel: Reel?, cell: RectF, q: Float) {
    val memory = m.play.card
    val art = m.play.cards?.art(memory.id) ?: return
    val a = (1 - q / .6f).let { it * it * (3 - 2 * it) }
    val same = reel != null && reel.memory === memory && reel.at == 0
    if (!same) m.stage.pictures.card(memory.cover.details)?.let { put(c, it, box, a) }
    val k = box.width() / cell.width()
    c.translate(box.left, box.bottom - cell.height() * k)
    c.scale(k, k)
    art.draw(c, cell.width(), cell.height(), 0f, 0f, a)
  }
}

@Composable
internal fun Stage(m: PlayerState, rtl: Boolean) {
  val density = with(androidx.compose.ui.platform.LocalDensity.current) { 1.dp.toPx() }
  val painter = remember(m, rtl, density) { StagePainter(m, density, rtl) }
  Canvas(Modifier.fillMaxSize()) { drawIntoCanvas { painter.draw(it.nativeCanvas, size.width, size.height) } }
}
