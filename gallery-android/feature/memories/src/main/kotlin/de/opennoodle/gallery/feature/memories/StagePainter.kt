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


/** Everything that is drawn each frame and is no text. No object is made for it. */
private class StagePainter(private val m: PlayerState, private val density: Float, private val rtl: Boolean) {
  private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
  private val flat = Paint()
  private val clip = Path()
  private val full = RectF()
  private val box = RectF()
  private val dst = RectF()
  private val page = RectF()
  private val slot = RectF()
  private val src = Rect()

  /** Width by height of the screen. */
  private var shape = 1f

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
    s.hash?.let { put(c, it, on, a * .62f) }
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

  /** The place of a photo on a page that is shared. */
  private fun spot(sheet: Sheet, k: Int, on: RectF, out: RectF) {
    val place = sheet.places(shape)[k]
    val x = if (rtl) 1 - place.x - place.width else place.x
    out.set(on.left + (x * on.width()).toFloat(), on.top + (place.y * on.height()).toFloat(), on.left + ((x + place.width) * on.width()).toFloat(), on.top + ((place.y + place.height) * on.height()).toFloat())
    if (sheet.page.kind == CollagePage.Kind.Collage) out.inset(SEAM * density, SEAM * density)
  }

  /** The photo as large as covers [to], and [zoom] times that. */
  private fun cover(s: Shot, to: RectF, zoom: Float, out: RectF) {
    val r = s.best?.let(s::shape) ?: s.ratio.takeIf { it > 0f } ?: (to.width() / to.height())
    val pw = max(to.width(), to.height() * r) * zoom
    out.set(to.centerX() - pw / 2, to.centerY() - pw / r / 2, to.centerX() + pw / 2, to.centerY() + pw / r / 2)
  }

  /** Photos that share a page. Up to [seen] they have come, and those before the last are a little darker. */
  private fun shared(c: NativeCanvas, sheet: Sheet, seen: Float, on: RectF, shiftX: Float, shiftY: Float, a: Float) {
    val save = if (a < 1f) c.saveLayerAlpha(on, (255 * a).toInt()) else c.save()
    c.clipRect(on)
    val isPile = sheet.page.kind == CollagePage.Kind.Pile
    if (isPile) tint(c, sheet.shots[0], on, 1f) else {
      flat.color = Night.toArgb()
      c.drawRect(on, flat)
    }
    c.translate(shiftX, shiftY)
    for (k in sheet.shots.indices) {
      val s = sheet.shots[k]
      // The first comes with its page.
      val here = if (k == 0) 1f else (seen - s.k + 1).coerceIn(0f, 1f)
      if (isPile && here == 0f) break
      spot(sheet, k, on, slot)
      c.withSave { placed(c, sheet, k, here, (seen - s.k).coerceIn(0f, 1f)) }
    }
    c.restoreToCount(save)
  }

  /** One photo of a shared page, in [slot]: as far as it is [here], and under as much of the [veil]. */
  private fun placed(c: NativeCanvas, sheet: Sheet, k: Int, here: Float, veil: Float) {
    val s = sheet.shots[k]
    val zoom = if (m.policy.reduced) 1f else mix(ARRIVAL, 1f, here)
    if (sheet.page.kind == CollagePage.Kind.Pile) {
      if (!m.policy.reduced) c.rotate(sheet.places(shape)[k].turn.toFloat(), slot.centerX(), slot.centerY())
      c.scale(zoom, zoom, slot.centerX(), slot.centerY())
      clip.rewind()
      clip.addRoundRect(slot, PILE_CORNER * density, PILE_CORNER * density, Path.Direction.CW)
      c.clipPath(clip)
      cover(s, slot, 1f, dst)
    } else {
      c.clipRect(slot)
      // Its color holds its place until it comes.
      if (here < 1f || s.sharp == null) tint(c, s, slot, 1f)
      cover(s, slot, zoom, dst)
    }
    photo(c, s, dst, here)
    if (veil > 0f) {
      flat.color = android.graphics.Color.BLACK
      flat.alpha = (255 * VEIL * veil).toInt()
      c.drawRect(slot, flat)
      flat.alpha = 255
    }
  }

  /** One memory's page. The shift moves the picture against the page while pages slide. */
  private fun page(c: NativeCanvas, r: Reel?, on: RectF, shiftX: Float, shiftY: Float, current: Boolean) {
    if (r == null) {
      flat.color = Night.toArgb()
      c.drawRect(on, flat)
      return
    }
    val s = r.shot
    val o = if (current) m.out else null
    val f = if (o != null) m.fade.value else 1f
    if (o != null && f < 1f) if (o.sheet.isShared) shared(c, o.sheet, m.outSeen, on, shiftX, shiftY, 1f) else {
      tint(c, o, on, 1f)
      rest(o, on, dst)
      dst.offset(shiftX, shiftY)
      photo(c, o, dst, 1f)
    }
    if (s.sheet.isShared) return shared(c, s.sheet, r.seen, on, shiftX, shiftY, f)
    rest(s, on, dst)
    if (!(dst.contains(on) && s.sharp != null) || f < 1f) tint(c, s, on, f)
    val lean = if (o != null && !m.policy.reduced) (1 - f) * m.way * 14 * density * (if (rtl) -1 else 1) else 0f
    dst.offset(shiftX + lean, shiftY)
    photo(c, s, dst, f)
  }

  fun draw(c: NativeCanvas, w: Float, h: Float) {
    shape = w / h
    val p = m.open
    val q = p.coerceIn(0f, 1f)
    val d = m.drag.value
    val pull = (max(0f, d.y) / (h * .5f)).coerceIn(0f, 1f)
    val bk = m.back.value
    val z = (1f - .34f * pull) * (1 - .1f * bk)
    full.set(w / 2 - w * z / 2 + d.x, h / 2 - h * z / 2 + d.y, w / 2 + w * z / 2 + d.x, h / 2 + h * z / 2 + d.y)
    val reel = m.now
    val cell = m.cell
    if (m.tile != null && cell != null && reel != null) return toTile(c, reel.shot, cell, w, h, p, q)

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
      reel.shot.sheet.isShared -> c.withSave {
        // All of it, as large as covers its window.
        val k = max(box.width() / full.width(), box.height() / full.height())
        c.translate(box.centerX(), box.centerY())
        c.scale(k, k)
        c.translate(-full.centerX(), -full.centerY())
        shared(c, reel.shot.sheet, reel.seen, full, 0f, 0f, 1f)
      }
      else -> flying(c, reel.shot, cell, p)
    }
    if (cell != null && q < .6f) card(c, reel, cell, q)
    c.restoreToCount(save)
  }

  /** To its tile: the page goes, the photo itself flies. */
  private fun toTile(c: NativeCanvas, s: Shot, cell: RectF, w: Float, h: Float, p: Float, q: Float) {
    c.withSave {
      flat.color = night(s)
      flat.alpha = (255 * q * q).toInt()
      c.drawRect(0f, 0f, w, h, flat)
      if (s.sheet.isShared) spot(s.sheet, s.k - s.sheet.page.start, full, dst) else rest(s, full, dst)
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
  private fun flying(c: NativeCanvas, s: Shot, cell: RectF?, p: Float) {
    val o = m.out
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

  private companion object {
    /** Half of what is between two photos, in dp. */
    const val SEAM = 1f
    const val PILE_CORNER = 10f

    /** How much darker those are that came before the last. */
    const val VEIL = .28f

    /** One comes from this much larger. */
    const val ARRIVAL = 1.12f
  }
}

@Composable
internal fun Stage(m: PlayerState, rtl: Boolean) {
  val density = with(androidx.compose.ui.platform.LocalDensity.current) { 1.dp.toPx() }
  val painter = remember(m, rtl, density) { StagePainter(m, density, rtl) }
  Canvas(Modifier.fillMaxSize()) { drawIntoCanvas { painter.draw(it.nativeCanvas, size.width, size.height) } }
}
