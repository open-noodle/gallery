package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.graphics.withTranslation
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlin.math.max
import kotlin.math.min

/** What a card says. [birthday] is the cake above it, [saved] the heart in its corner. */
data class CardText(val title: String, val sub: String? = null, val birthday: Boolean = false, val saved: Boolean = false)

/** How large things are and which way they run. */
data class CardScale(val dp: Float, val sp: Float, val rtl: Boolean)

/** Draws one card: the photo, its own dark color below, the title. The lane, the list and the flight all draw this. */
@Stable
class MemoryArt(val cover: AssetDetails, val text: CardText, private val scale: CardScale, private val pictures: MemoryPictures) {
  private val dp get() = scale.dp
  private var photo by mutableStateOf(pictures.card(cover))
  private var blur by mutableStateOf(pictures.hash(cover))

  /** What was in memory is simply there. */
  private val fade = Animatable(if (photo != null) 1f else 0f)

  private val color = pictures.color(cover)
  private val dark = shade(color) and 0xFFFFFF
  private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
  private val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
  private val veil = Paint(Paint.ANTI_ALIAS_FLAG)
  private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
  private val matrix = Matrix()
  private var shaderFor: Bitmap? = null
  private var blurFor: Bitmap? = null
  private var w = 0f
  private var h = 0f
  private var title: StaticLayout? = null
  private var sub: StaticLayout? = null
  private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 700, false)
    letterSpacing = -.01f
    color = Color.WHITE
  }
  private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 500, false)
    color = Color.WHITE
  }

  suspend fun load(side: Int, policy: MotionPolicy) {
    if (photo == null) {
      if (blur == null) blur = pictures.loadHash(cover)
      photo = pictures.loadCard(cover, side) ?: return
    }
    policy.fading { fade.animateTo(1f, policy.fade(Duration.Quick)) }
  }

  private fun size(width: Float, height: Float) {
    if (w == width && h == height) return
    w = width
    h = height
    shaderFor = null
    blurFor = null
    veil.shader = LinearGradient(0f, h * .34f, 0f, h, intArrayOf(dark, dark or (0xB0 shl 24), dark or (0xF0 shl 24)), floatArrayOf(0f, .62f, 1f), Shader.TileMode.CLAMP)
    titlePaint.textSize = (w / dp * .108f).coerceIn(15f, 25f) * scale.sp
    subPaint.textSize = (w / dp * .07f).coerceIn(12f, 14.5f) * scale.sp
    val room = (w - 2 * pad).toInt().coerceAtLeast(1)
    title = lay(text.title, titlePaint, 3, room)
    sub = text.sub?.let { lay(it, subPaint, 2, room) }
    // At the largest font the title alone is what fits.
    if (bottom() > h * .8f) sub = null
  }

  private fun lay(text: String, paint: TextPaint, lines: Int, room: Int) = StaticLayout.Builder.obtain(text, 0, text.length, paint, room).setMaxLines(lines)
    .setEllipsize(TextUtils.TruncateAt.END).setEllipsizedWidth(room).setIncludePad(false).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NORMAL).setAlignment(Layout.Alignment.ALIGN_NORMAL)
    .setTextDirection(if (scale.rtl) TextDirectionHeuristics.FIRSTSTRONG_RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR).build()

  private fun bottom() = pad + (title?.height ?: 0) + (sub?.let { it.height + 2 * dp } ?: 0f) + if (text.birthday) CAKE * dp + 4 * dp else 0f

  private val pad get() = 14 * dp

  private fun shader(b: Bitmap, p: Paint) {
    val k = max(w / b.width, h / b.height)
    matrix.setScale(k, k)
    matrix.postTranslate((w - b.width * k) / 2, (h - b.height * k) / 2)
    p.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(matrix) }
  }

  /** At the canvas' origin. [cover] and [words] fade on their own, for the flight. Where it is read it is drawn again. */
  fun draw(c: Canvas, width: Float, height: Float, r: Float, cover: Float = 1f, words: Float = 1f) {
    if (width < 1f || height < 1f) return
    size(width, height)
    if (cover > 0f) picture(c, r, cover)
    if (words > 0f) words(c, r, words)
  }

  private fun picture(c: Canvas, r: Float, alpha: Float) {
    val b = photo
    val f = if (b == null) 0f else fade.value
    if (f < 1f) {
      val x = blur
      if (x != null) {
        if (blurFor !== x) {
          blurFor = x
          shader(x, blurPaint)
        }
        blurPaint.alpha = (255 * alpha).toInt()
        c.drawRoundRect(0f, 0f, w, h, r, r, blurPaint)
      } else {
        fill.color = color
        fill.alpha = (255 * alpha).toInt()
        c.drawRoundRect(0f, 0f, w, h, r, r, fill)
      }
    }
    if (b != null && f > 0f) {
      if (shaderFor !== b) {
        shaderFor = b
        shader(b, paint)
      }
      paint.alpha = (255 * alpha * f).toInt()
      c.drawRoundRect(0f, 0f, w, h, r, r, paint)
    }
  }

  private fun words(c: Canvas, r: Float, alpha: Float) {
    veil.alpha = (255 * alpha).toInt()
    c.drawRoundRect(0f, 0f, w, h, r, r, veil)
    val t = title ?: return
    val s = sub
    mark.alpha = (255 * alpha).toInt()
    titlePaint.alpha = (255 * alpha).toInt()
    c.withTranslation(pad, h - bottom()) {
      if (text.birthday) {
        withTranslation(if (scale.rtl) w - 2 * pad - CAKE * dp else 0f) {
          scale(CAKE * dp / 24, CAKE * dp / 24)
          drawPath(MemoryPaths.cake, mark)
        }
        translate(0f, (CAKE + 4) * dp)
      }
      t.draw(this)
      if (s != null) {
        translate(0f, t.height + 2 * dp)
        subPaint.alpha = (215 * alpha).toInt()
        s.draw(this)
      }
    }
    if (text.saved) {
      val side = 22 * dp
      c.withTranslation(if (scale.rtl) pad else w - pad - side, pad) {
        scale(side / 24, side / 24)
        drawPath(MemoryPaths.heart, mark)
      }
    }
  }

  private companion object {
    const val CAKE = 20f
  }
}

/** Dark enough for white text, whatever the photo. */
internal fun shade(color: Int): Int {
  val hsv = FloatArray(3)
  Color.colorToHSV(color, hsv)
  hsv[2] = min(hsv[2], .2f)
  return Color.HSVToColor(hsv)
}
