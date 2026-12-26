package de.opennoodle.gallery.ui.editing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.LruCache
import androidx.core.graphics.createBitmap
import de.opennoodle.gallery.core.rest.editor.Emoji
import de.opennoodle.gallery.core.rest.editor.EmojiGroup
import kotlin.math.max

/** Emoji as the font of this device has them, around the middle of their picture: the line they are on has more room under it than over it. */
object Stickers {
  /** The size their pictures are measured at. */
  private const val MEASURED = 256

  /** An emoji larger than [MEASURED] pixels may not be drawn at all as text. Then it is a picture, up to this size. */
  private const val LARGEST = 1024
  private const val KEPT_BYTES = 16 * 1024 * 1024

  private val inks = LruCache<String, Rect>(256)
  private val pictures = object : LruCache<Pair<String, Int>, Bitmap>(KEPT_BYTES) {
    override fun sizeOf(key: Pair<String, Int>, value: Bitmap) = value.byteCount
  }

  private fun letters(size: Float) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.FILTER_BITMAP_FLAG).apply { textSize = size }

  /** Where the picture lies around the start of its line. A font that does not say has a square on the line. */
  private fun ink(emoji: String): Rect = inks.get(emoji) ?: Rect().also {
    letters(MEASURED.toFloat()).getTextBounds(emoji, 0, emoji.length, it)
    if (it.isEmpty) it.set(0, -MEASURED, MEASURED, 0)
    inks.put(emoji, it)
  }

  fun size(emoji: String, size: Double): Pair<Double, Double> = ink(emoji).let { it.width() * size / MEASURED to it.height() * size / MEASURED }

  /** Around the middle of [on], each unit of which is [scale] pixels. */
  internal fun draw(emoji: String, size: Double, alpha: Int, on: Canvas, scale: Double) {
    val ink = ink(emoji)
    val part = (size / MEASURED).toFloat()
    if (size * scale <= MEASURED) {
      on.drawText(emoji, -ink.exactCenterX() * part, -ink.exactCenterY() * part, letters(size.toFloat()).apply { this.alpha = alpha })
      return
    }
    // In few sizes, so that pulling one larger does not make a picture for each.
    val pixels = generateSequence(MEASURED * 2) { it * 2 }.first { it >= size * scale || it >= LARGEST }
    val picture = pictures.get(emoji to pixels) ?: (picture(emoji, pixels) ?: picture(emoji, MEASURED))?.also { pictures.put(emoji to pixels, it) } ?: return
    val x = ink.width() * part / 2
    val y = ink.height() * part / 2
    on.drawBitmap(picture, null, RectF(-x, -y, x, y), letters(1f).apply { this.alpha = alpha })
  }

  /** Null where nothing came of it. */
  private fun picture(emoji: String, size: Int): Bitmap? {
    val ink = ink(emoji)
    val part = size.toFloat() / MEASURED
    val made = createBitmap(max((ink.width() * part).toInt(), 1), max((ink.height() * part).toInt(), 1))
    Canvas(made).drawText(emoji, -ink.left * part, -ink.top * part, letters(size.toFloat()))
    val row = IntArray(made.width)
    val isDrawn = (0 until made.height step 7).any { y ->
      made.getPixels(row, 0, made.width, 0, y, made.width, 1)
      row.any { it != 0 }
    }
    return if (isDrawn) made else null
  }

  /** Those this device has. The makers of Android phones have fonts of their own, so each one is tried out, once. Takes a moment. */
  val here: List<Pair<EmojiGroup, List<Emoji>>> by lazy { EmojiGroup.entries.map { group -> group to Emoji.all(group).filter { has(it.emoji) } } }

  /** Whether this device has a picture for an emoji. */
  fun has(emoji: String): Boolean = letters(20f).hasGlyph(emoji)
}
