package de.opennoodle.gallery.feature.connect

import android.graphics.Bitmap
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.opennoodle.gallery.ui.design.components.Logo
import de.opennoodle.gallery.ui.design.theme.Brand
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

// The sign-in intro, "Bloom": specs/2026-12-03-android-sign-in-intro-design.md. Times are milliseconds from the page appearing.

internal const val PETALS_AT = 150f
private const val PETAL_STAGGER = 90f
private const val PETAL_TAKES = 1500f
private const val TURN_TAKES = 2100f
private const val RING_AT = 1400f
private const val RING_TAKES = 1600f
private const val LIGHT_AT = 1500f
private const val LIGHT_STAGGER = 80f
private const val LIGHT_TAKES = 2600f
private const val RISE_AT = 2300f
private const val RISE_TAKES = 1200f
internal const val NAME_AT = 2900f
private const val LETTERS_SPREAD = 715f
private const val LETTER_TAKES = 1000f
internal const val FORM_AT = 3300f
private const val FORM_STAGGER = 110f
private const val FORM_TAKES = 900f
private const val VERSION_AT = 3800f
private const val SPIN_AT = 3600f
private const val SPIN_TAKES = 60_000f
private const val DRIFT_AT = 4100f

/** The short version, for a session that ended: the logo is in place, the name and the form arrive. */
internal const val SHORT_AT = 2700f
internal const val INTRO_END = 4700f

private val Arrive: Easing = CubicBezierEasing(.16f, 1f, .3f, 1f)
private val Rise: Easing = CubicBezierEasing(.65f, 0f, .35f, 1f)
private val Soft: Easing = CubicBezierEasing(.22f, .61f, .36f, 1f)
private val Sway: Easing = CubicBezierEasing(.42f, 0f, .58f, 1f)

/**
 * The intro's clocks. [ConnectModel] holds one, so it plays once while the app runs: not again after a rotation or back from the
 * password, and again after the process ends.
 */
@Stable
class Intro {
  /** Into the intro, [INTRO_END] once it is over; below zero before it began. */
  internal var at by mutableFloatStateOf(-1f)

  /** For what goes on for ever: the drift, the turning, the grain. Stands still with reduced motion. */
  internal var ambient by mutableFloatStateOf(0f)

  val done: Boolean get() = at >= INTRO_END

  /** The short version: the logo and its light are in place from the start. */
  internal var short by mutableStateOf(false)

  internal fun begin(expired: Boolean, address: Boolean, reduced: Boolean) {
    if (at >= 0f) return
    short = expired
    at = when {
      reduced || !address -> INTRO_END
      expired -> SHORT_AT
      else -> 0f
    }
    ambient = if (at >= INTRO_END) 0f else at
  }

  fun finish() {
    at = INTRO_END
  }

  /** 0 to 1 over [takes] from [from], on [easing]. */
  internal fun progress(from: Float, takes: Float, easing: Easing = Arrive): Float = easing.transform(((at - from) / takes).coerceIn(0f, 1f))

  /** Like [progress], for the logo and its light, which the short version starts with in place. */
  internal fun logo(from: Float, takes: Float, easing: Easing = Arrive): Float = if (short) 1f else progress(from, takes, easing)

  /** The form's [index]th part rising into place. */
  internal fun form(index: Int): Float = progress(FORM_AT + index * FORM_STAGGER, FORM_TAKES)

  internal fun version(): Float = ((at - VERSION_AT) / FORM_TAKES).coerceIn(0f, 1f)
}

/** Runs the intro's clock and then the one for ever, each on the frame clock. With reduced motion neither runs. */
@Composable
internal fun IntroClock(intro: Intro, reduced: Boolean) {
  LaunchedEffect(intro, reduced) {
    if (reduced) return@LaunchedEffect intro.finish()
    var last = withFrameNanos { it }
    while (intro.at < INTRO_END) {
      withFrameNanos { now ->
        intro.at = min(INTRO_END, intro.at + (now - last) / 1e6f)
        last = now
      }
    }
  }
  LaunchedEffect(intro, reduced) {
    if (reduced) return@LaunchedEffect
    var last = withInfiniteAnimationFrameNanos { it }
    while (true) {
      withInfiniteAnimationFrameNanos { now ->
        intro.ambient += (now - last) / 1e6f
        last = now
      }
    }
  }
}

/** Where the logo and the name are, in pixels of the page. [logo] is the logo's centre; the name is centred on [logo]'s x. */
@Immutable
internal data class Place(val logo: Offset, val logoSize: Float, val nameTop: Float, val nameScale: Float)

/** Between [a] and [b]. */
internal fun lerp(a: Place, b: Place, f: Float) = if (f <= 0f) a else if (f >= 1f) b else Place(
  androidx.compose.ui.geometry.lerp(a.logo, b.logo, f), lerp(a.logoSize, b.logoSize, f), lerp(a.nameTop, b.nameTop, f), lerp(a.nameScale, b.nameScale, f),
)

/**
 * The page's backdrop: the dark, the light of the five colours, the ring. [start] is where the logo first appears, [light] where
 * the colours gather.
 */
@Composable
internal fun BloomLight(intro: Intro, start: Offset, light: Offset, modifier: Modifier = Modifier) {
  val density = LocalDensity.current
  val ring = with(density) { 170.dp.toPx() }
  Canvas(modifier.fillMaxSize().graphicsLayer().clearAndSetSemantics { }.drawWithCache {
    // The CSS radial-gradient(120% 80% at 50% 30%): an ellipse, drawn as a circle squashed.
    val rx = size.width * 1.2f
    val ry = size.height * .8f
    val dark = Brush.radialGradient(0f to Brand.lift, .6f to Brand.ink, 1f to Brand.edge, center = Offset.Zero, radius = rx)
    val orbs = Brand.petals.mapIndexed { i, color ->
      // A disc of 130 dp and more, softened by 60 dp: its light falls off towards the edge.
      val r = (130 + 15 * i).dp.toPx() + 60.dp.toPx()
      r to Brush.radialGradient(
        0f to color, .38f to color, .55f to color.copy(alpha = .7f), .72f to color.copy(alpha = .32f), .87f to color.copy(alpha = .08f), 1f to color.copy(alpha = 0f),
        center = Offset.Zero, radius = r,
      )
    }
    val sweep = Brush.sweepGradient(Brand.petals + Brand.petals.first(), Offset.Zero)
    onDrawBehind {
      withTransform({
        translate(size.width / 2, size.height * .3f)
        scale(1f, ry / rx, Offset.Zero)
      }) { drawRect(dark, Offset(-rx * 2, -rx * 2), Size(rx * 4, rx * 4)) }
      val at = intro.at
      val ambient = intro.ambient
      val unit = 1.dp.toPx()
      for ((i, orb) in orbs.withIndex()) {
        val p = intro.logo(LIGHT_AT + i * LIGHT_STAGGER, LIGHT_TAKES)
        if (p <= 0f) continue
        val a = i / 5f * 2 * PI.toFloat()
        val from = Offset(cos(a) * 40, sin(a) * 40)
        val rest = Offset(cos(a) * 150, sin(a) * 230)
        val far = Offset(cos(a + 1.4f) * 170, sin(a + 1.4f) * 250)
        val drift = (ambient - DRIFT_AT - i * LIGHT_STAGGER).coerceAtLeast(0f) / (14_000f + 1_700f * i)
        val swing = drift - floor(drift / 2) * 2
        val way = Sway.transform(if (swing > 1f) 2f - swing else swing)
        val at_ = androidx.compose.ui.geometry.lerp(androidx.compose.ui.geometry.lerp(from, rest, p), far, if (p >= 1f) way else 0f) * unit
        val scale = .2f + .8f * p
        translate(light.x + at_.x, light.y + at_.y) {
          scale(scale, Offset.Zero) { drawCircle(orb.second, orb.first, Offset.Zero, alpha = .28f * p, blendMode = BlendMode.Plus) }
        }
      }
      // A soft ring in the five colours, flaring out from the logo and gone: a few rings of the sweep, faint at their edges.
      if (at > RING_AT && at < RING_AT + RING_TAKES && !intro.done && !intro.short) {
        val p = Soft.transform((at - RING_AT) / RING_TAKES)
        val alpha = if (p < .4f) p / .4f * .55f else .55f * (1 - (p - .4f) / .6f)
        val grow = if (p < .4f) lerp(.3f, 1f, p / .4f) else lerp(1f, 1.6f, (p - .4f) / .6f)
        translate(start.x, start.y) {
          rotate(180f * p, Offset.Zero) {
            for (k in 0 until RING_STEPS) {
              val f = (k + .5f) / RING_STEPS
              val bell = sin(f * PI.toFloat())
              drawCircle(sweep, ring * grow * (.45f + .55f * f), Offset.Zero, alpha * bell * .45f, Stroke(ring * grow * .55f / RING_STEPS * 1.6f))
            }
          }
        }
      }
    }
  }) {}
}

private const val RING_STEPS = 7

/**
 * The logo, petal by petal: each flies in from its side and locks into place, the whole turns to rest, then rises to [place] and
 * turns once a minute.
 */
@Composable
internal fun BloomMark(intro: Intro, start: Offset, place: State<Place>, modifier: Modifier = Modifier) {
  val density = LocalDensity.current
  val full = with(density) { MARK.dp.toPx() }
  Box(modifier.fillMaxSize().wrapContentSize(Alignment.TopStart)) {
    Canvas(
      Modifier.size(MARK.dp).graphicsLayer {
        val rise = intro.logo(RISE_AT, RISE_TAKES, Rise)
        val turn = intro.logo(PETALS_AT, TURN_TAKES)
        val to = place.value
        val center = androidx.compose.ui.geometry.lerp(start, to.logo, rise)
        val s = lerp(full, to.logoSize, rise) / full * (.9f + .1f * turn)
        translationX = center.x - full / 2
        translationY = center.y - full / 2
        scaleX = s
        scaleY = s
        val spin = (intro.ambient - SPIN_AT).coerceAtLeast(0f) / SPIN_TAKES
        rotationZ = -200f * (1 - turn) + 360f * (spin - floor(spin))
      }.testTag("mark").clearAndSetSemantics { },
    ) {
      val at = intro.at
      val unit = size.width / Logo.SIZE
      scale(unit, Offset.Zero) {
        for ((i, petal) in Logo.petals.withIndex()) {
          val p = intro.logo(PETALS_AT + i * PETAL_STAGGER, PETAL_TAKES)
          if (p <= 0f && at < INTRO_END) continue
          if (p >= 1f) {
            drawPath(petal.path, petal.color)
            continue
          }
          val (x, y) = FROM[i]
          val left = 1 - p
          withTransform({
            translate(x * 70 * left, y * 90 * left)
            rotate((if (i % 2 == 1) 300f else -300f) * left, CENTER)
            scale(.4f + .6f * p, .4f + .6f * p, CENTER)
          }) { drawPath(petal.path, petal.color, alpha = min(1f, p / .35f)) }
        }
      }
    }
  }
}

private const val MARK = 132
private val CENTER = Offset(Logo.SIZE / 2, Logo.SIZE / 2)
private val FROM = listOf(0f to 1f, -1f to .3f, -.4f to -1f, .9f to -.6f, 1f to .5f)

/**
 * The app's name, the page's title: letter by letter it rises, sharpens and appears. It is no wider than [width] pixels;
 * [again] goes under it.
 */
@Composable
internal fun BloomName(intro: Intro, name: String, again: String?, width: Float, place: State<Place>, alpha: State<Float>, modifier: Modifier = Modifier) {
  val measurer = rememberTextMeasurer()
  val layout = remember(name, measurer) { measurer.measure(name, Brand.name) }
  val density = LocalDensity.current
  val fit = min(1f, width / layout.size.width)
  val letters = remember(layout) { letterBoxes(layout) }
  Box(modifier.fillMaxSize().wrapContentSize(Alignment.TopStart)) {
    with(density) {
      Canvas(
        Modifier.size(layout.size.width.toDp(), layout.size.height.toDp()).semantics { heading(); contentDescription = name }.graphicsLayer {
          val to = place.value
          transformOrigin = TransformOrigin(.5f, 0f)
          translationX = to.logo.x - layout.size.width / 2f
          translationY = to.nameTop
          scaleX = to.nameScale * fit
          scaleY = to.nameScale * fit
          this.alpha = alpha.value
        },
      ) { drawName(intro, layout, letters) }
    }
    if (again != null) Text(
      again,
      Modifier.offset {
        val to = place.value
        IntOffset(0, (to.nameTop + layout.size.height * to.nameScale * fit + 4.dp.toPx()).roundToInt())
      }.fillMaxSize().wrapContentSize(Alignment.TopCenter).graphicsLayer {
        val p = intro.progress(NAME_AT + 500f, 1400f)
        this.alpha = p * alpha.value
        translationY = (1 - p) * 8.dp.toPx()
      }.testTag("again"),
      color = Brand.content.copy(alpha = .7f), style = MaterialTheme.typography.titleMedium,
    )
  }
}

/** Each letter's box, wide enough for its neighbours' overhang. */
private fun letterBoxes(layout: TextLayoutResult): List<Rect> = (0 until layout.layoutInput.text.length).map { i ->
  val box = layout.getBoundingBox(i)
  Rect(box.left - 2f, 0f, box.right + 2f, layout.size.height.toFloat())
}

private fun DrawScope.drawName(intro: Intro, layout: TextLayoutResult, letters: List<Rect>) {
  val at = intro.at
  val last = (letters.size - 1).coerceAtLeast(1)
  if (intro.progress(NAME_AT + LETTERS_SPREAD, LETTER_TAKES) >= 1f || at >= INTRO_END) return drawText(layout)
  val stagger = min(55f, LETTERS_SPREAD / last)
  val em = layout.layoutInput.style.fontSize.toPx()
  for ((i, box) in letters.withIndex()) {
    val p = intro.progress(NAME_AT + i * stagger, LETTER_TAKES)
    if (p <= 0f) continue
    val rise = (1 - p) * .35f * em
    // Out of a blur, without one: a few faint copies spread apart that close in on the letter.
    val spread = (1 - p) * 8.dp.toPx()
    clipRect(box.left - spread, box.top - spread, box.right + spread, box.bottom + spread) {
      if (spread < .5f) {
        translate(0f, rise) { drawText(layout, alpha = p) }
      } else {
        for ((dx, dy) in BLUR) translate(dx * spread, rise + dy * spread) { drawText(layout, alpha = p * .3f) }
      }
    }
  }
}

private val BLUR = listOf(-.5f to 0f, .5f to 0f, 0f to -.5f, 0f to .5f)

/** A fine film grain over everything: one small tile of noise, moved six times a second. Still with reduced motion. */
@Composable
internal fun Grain(intro: Intro, modifier: Modifier = Modifier) {
  val tile = remember { noise() }
  val step by remember(intro) { derivedStateOf { (intro.ambient / (1000f / 6)).toInt() % GRAIN_STEPS.size } }
  Canvas(modifier.fillMaxSize().graphicsLayer().clearAndSetSemantics { }.drawWithCache {
    val brush = ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
    val k = (density / 2).coerceAtLeast(1f)
    onDrawBehind {
      val (fx, fy) = GRAIN_STEPS[step]
      scale(k, Offset.Zero) {
        translate(fx * size.width * 2 / k, fy * size.height * 2 / k) {
          drawRect(brush, Offset(-size.width / k, -size.height / k), Size(size.width * 3 / k, size.height * 3 / k), alpha = Brand.GRAIN)
        }
      }
    }
  }) {}
}

private val GRAIN_STEPS = listOf(0f to 0f, -.03f to .02f, .02f to -.03f, -.02f to -.01f, .03f to .03f, 0f to 0f)

/** The same every time, so pictures of the page are too. */
private fun noise(): ImageBitmap {
  val size = 96
  val random = Random(7)
  val pixels = IntArray(size * size) {
    val v = random.nextInt(256)
    (0xFF shl 24) or (v shl 16) or (v shl 8) or v
  }
  return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
}
