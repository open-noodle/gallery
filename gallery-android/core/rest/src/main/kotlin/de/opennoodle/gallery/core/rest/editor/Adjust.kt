package de.opennoodle.gallery.core.rest.editor

import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One colour slider, in the order the server draws them; [wire] is its name there. */
enum class Amount(val wire: String, val range: ClosedFloatingPointRange<Double> = -100.0..100.0) {
  Exposure("exposure"), Contrast("contrast"), Saturation("saturation"), Highlights("highlights"), Shadows("shadows"), Warmth("warmth"),
  Tint("tint"), Vibrance("vibrance"), Fade("fade", 0.0..100.0), Vignette("vignette"),
  ;

  /** Known to every server that adjusts; the others only to one that answers with them. */
  val isFirst: Boolean get() = this <= Saturation
}

/**
 * Gallery's colour adjustment and straightening (`asset_image_adjust`, `specs/2026-09-20-image-adjust-tool-design.md`): each amount
 * from -100 to 100 (fade from 0), 0 unchanged. It is no action of Immich's `asset_edit`, which every installed app would fail to
 * decode in its sync.
 */
@Serializable
data class Adjust(
  val exposure: Double = 0.0,
  val contrast: Double = 0.0,
  val saturation: Double = 0.0,
  /** For scanned film negatives. */
  val invert: Boolean = false,
  val highlights: Double = 0.0,
  val shadows: Double = 0.0,
  val warmth: Double = 0.0,
  val tint: Double = 0.0,
  val vibrance: Double = 0.0,
  val fade: Double = 0.0,
  val vignette: Double = 0.0,
  /** Degrees clockwise. */
  val straighten: Double = 0.0,
  /** Blur and light by depth, drawn before the colours: [Portrait.None] unless it changes something (see [portrayed]). */
  val portrait: Portrait = Portrait.None,
) {
  init {
    require(Amount.entries.all { this[it] in it.range } && straighten in STRAIGHTEN)
    require(portrait.isActive || portrait == Portrait.None)
  }

  operator fun get(amount: Amount): Double = when (amount) {
    Amount.Exposure -> exposure
    Amount.Contrast -> contrast
    Amount.Saturation -> saturation
    Amount.Highlights -> highlights
    Amount.Shadows -> shadows
    Amount.Warmth -> warmth
    Amount.Tint -> tint
    Amount.Vibrance -> vibrance
    Amount.Fade -> fade
    Amount.Vignette -> vignette
  }

  fun with(amount: Amount, value: Double): Adjust = when (amount) {
    Amount.Exposure -> copy(exposure = value)
    Amount.Contrast -> copy(contrast = value)
    Amount.Saturation -> copy(saturation = value)
    Amount.Highlights -> copy(highlights = value)
    Amount.Shadows -> copy(shadows = value)
    Amount.Warmth -> copy(warmth = value)
    Amount.Tint -> copy(tint = value)
    Amount.Vibrance -> copy(vibrance = value)
    Amount.Fade -> copy(fade = value)
    Amount.Vignette -> copy(vignette = value)
  }

  val isNeutral: Boolean get() = this == Neutral

  /** The photo keeps its own colours, straightened or not. */
  val hasNeutralColours: Boolean get() = colours() == Neutral

  /** Without the straightening and the portrait. */
  fun colours(): Adjust = copy(straighten = 0.0, portrait = Portrait.None)

  /** The colours of [other] on a photo that stays as straight as it is, and the portrait it is. */
  fun coloursOf(other: Adjust): Adjust = other.copy(straighten = straighten, portrait = portrait)

  fun portrayed(to: Portrait): Adjust = copy(portrait = if (to.isActive) to else Portrait.None)

  companion object {
    val RANGE = -100.0..100.0
    val STRAIGHTEN = -45.0..45.0
    val Neutral = Adjust()
  }
}

/** What a server's answer says it can do. An older one leaves the newer values out: their controls are hidden then. */
data class AdjustSupport(
  /** Highlights, shadows, warmth, tint, vibrance, fade and vignette, and with them looks and Auto. */
  val looks: Boolean = false,
  val straighten: Boolean = false,
  /** Blur and lights by depth, in lights this app knows. */
  val portrait: Boolean = false,
  /** It also holds values this app does not know, which only a removal takes away. */
  val hasMore: Boolean = false,
)

data class AdjustRead(val adjust: Adjust = Adjust.Neutral, val support: AdjustSupport = AdjustSupport())

/** Math.round of the web: halves up, never minus zero. */
internal fun webRound(value: Double): Double = floor(value + 0.5) + 0.0

/**
 * Draws [adjust]'s colours into ARGB pixels: `adjustPixels` of `web/src/lib/gallery/edit/image-adjust.ts`, which is the arithmetic
 * the server renders the saved photo with (`native/crates/native_core/src/gallery.rs`). The shared fixture `editor/editor.json`
 * holds all of them to the same pictures. Off the main thread; alpha stays; the pixels may be drawn into themselves.
 *
 * The vignette needs the picture's [width] and [height] and sits in [region]: the crop, while the preview shows the whole photo.
 */
class AdjustPixels(adjust: Adjust, private val width: Int = 0, height: Int = 0, region: CropBox = CropBox.Whole) {
  private val saturation = 1 + adjust.saturation / 100
  private val vibrance = adjust.vibrance / 100
  private val mixes = adjust.saturation != 0.0 || adjust.vibrance != 0.0
  private val vignette = adjust.vignette / 100 * 0.8

  init {
    require(vignette == 0.0 || width > 0 && height > 0) { "a vignette needs the picture's size" }
  }

  // Tones of 0..LEVELS-1 over 0..1: exact at the 256 values of a channel, and fine enough after the saturation mix.
  private val red: DoubleArray
  private val green: DoubleArray
  private val blue: DoubleArray

  init {
    val warmth = adjust.warmth / 100
    val tint = adjust.tint / 100
    fun table(gain: Double) = toneOf(adjust, gain).let { tone -> DoubleArray(LEVELS) { tone(it / 4080.0) } }
    red = table((1 + 0.2 * warmth) * (1 + 0.075 * tint))
    green = table(1 - 0.15 * tint)
    blue = table((1 - 0.2 * warmth) * (1 + 0.075 * tint))
  }

  // Without a vignette nothing comes after the tones, so they are looked up rounded.
  private val reds = codes(red)
  private val greens = codes(green)
  private val blues = codes(blue)

  private val across = if (vignette == 0.0) DoubleArray(0) else reach(width, region.left, region.right - region.left)
  private val down = if (vignette == 0.0) DoubleArray(0) else reach(height, region.top, region.bottom - region.top)

  /** [row]: where the first of [pixels] lies in the picture, for one that is drawn a strip at a time. */
  fun apply(pixels: IntArray, into: IntArray = pixels, from: Int = 0, until: Int = pixels.size, row: Int = 0) {
    if (!mixes && vignette == 0.0) {
      for (i in from until until) {
        val p = pixels[i]
        into[i] = (p and ALPHA) or (reds[(p ushr 16 and 0xff) * STEP] shl 16) or (greens[(p ushr 8 and 0xff) * STEP] shl 8) or blues[(p and 0xff) * STEP]
      }
      return
    }
    for (i in from until until) {
      val p = pixels[i]
      var r = (p ushr 16 and 0xff) / 255.0
      var g = (p ushr 8 and 0xff) / 255.0
      var b = (p and 0xff) / 255.0
      if (mixes) {
        val luma = 0.213 * r + 0.715 * g + 0.072 * b
        r = clamp(luma + (r - luma) * saturation)
        g = clamp(luma + (g - luma) * saturation)
        b = clamp(luma + (b - luma) * saturation)
        if (vibrance != 0.0) {
          val amount = 1 + vibrance * (1 - (max(r, max(g, b)) - min(r, min(g, b))))
          val middle = 0.213 * r + 0.715 * g + 0.072 * b
          r = clamp(middle + (r - middle) * amount)
          g = clamp(middle + (g - middle) * amount)
          b = clamp(middle + (b - middle) * amount)
        }
      }
      val atRed = (r * 4080 + 0.5).toInt()
      val atGreen = (g * 4080 + 0.5).toInt()
      val atBlue = (b * 4080 + 0.5).toInt()
      if (vignette == 0.0) {
        into[i] = (p and ALPHA) or (reds[atRed] shl 16) or (greens[atGreen] shl 8) or blues[atBlue]
        continue
      }
      val distance = down[row + i / width] + across[i % width]
      val amount = vignette * distance * distance
      into[i] = (p and ALPHA) or (shaded(red[atRed], amount) shl 16) or (shaded(green[atGreen], amount) shl 8) or shaded(blue[atBlue], amount)
    }
  }

  private fun shaded(value: Double, amount: Double): Int = ((if (amount > 0) value * (1 - amount) else value - (1 - value) * amount) * 255 + 0.5).toInt()

  companion object {
    private const val ALPHA = -0x1000000
    private const val STEP = 16
    private const val LEVELS = 255 * STEP + 1
    private const val PEAK = 27.0 / 256

    private fun clamp(value: Double) = min(max(value, 0.0), 1.0)

    private fun codes(tones: DoubleArray) = IntArray(tones.size) { (tones[it] * 255).roundToInt() }

    private fun reach(count: Int, start: Double, size: Double) = DoubleArray(count) {
      val offset = clamp(((it + 0.5) / count - start) / size) * 2 - 1
      offset * offset / 2
    }

    private fun toneOf(adjust: Adjust, gain: Double): (Double) -> Double {
      val brightness = 1 + adjust.exposure / 100
      val contrast = 1 + adjust.contrast / 100
      val shadows = adjust.shadows / 100 * (if (adjust.shadows > 0) 0.2 else 0.1)
      val highlights = adjust.highlights / 100 * (if (adjust.highlights < 0) 0.2 else 0.1)
      val fade = adjust.fade / 100
      return { input ->
        var v = if (adjust.invert) 1 - input else input
        v = clamp(v * brightness)
        v = clamp((v - 0.5) * contrast + 0.5)
        v = clamp(v * gain)
        val rest = 1 - v
        v += (shadows * v * rest * rest * rest + highlights * v * v * v * rest) / PEAK
        clamp(v * (1 - 0.25 * fade) + 0.12 * fade)
      }
    }

    /** One channel's value after invert, exposure and contrast, as the server has it, in 0..255. */
    fun tone(value: Double, adjust: Adjust): Int = (toneOf(adjust, 1.0)(value) * 255).roundToInt()
  }
}
