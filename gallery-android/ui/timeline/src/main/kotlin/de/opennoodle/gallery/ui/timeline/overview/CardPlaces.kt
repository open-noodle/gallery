package de.opennoodle.gallery.ui.timeline.overview

import kotlin.math.max

/**
 * A card, or the heading of a year over its months, at a place worked out beforehand. [key] is its date, so that it is the same
 * card when the list around it changes. [index] is its place in [OverviewIndex.months] or [OverviewIndex.years].
 */
class Card(val key: Int, val isHeading: Boolean, val index: Int, val span: Span, val x: Float, val y: Float, val w: Float, val h: Float) {
  val end: Float get() = y + h
}

/** Sizes in pixels of one screen and font size. */
class CardSizes(val dp: Float, val fontScale: Float) {
  val gap = 12 * dp
  val side = 12 * dp

  fun isSmall(width: Float) = width < SMALL * dp
  fun isWide(width: Float) = width >= WIDE * dp

  // Words grow with the font, up to where a card would be all words; from there on they fit themselves in.
  private val grown = fontScale.coerceIn(1f, 1.6f) - 1

  fun year(width: Float): Float = when {
    isSmall(width) -> 190 + 60 * grown
    width > 620 * dp -> 340 + 110 * grown
    else -> 290 + 110 * grown
  } * dp

  /** Every month of a density has the same height, however many photos it has. */
  fun month(width: Float): Float = (if (isSmall(width)) 150 + 50 * grown else 208 + 70 * grown) * dp

  val heading: Float get() = (50 * (1 + grown) + 20) * dp

  fun mostColumns(width: Float): Int = (width / (172 * dp)).toInt().coerceAtLeast(2)

  fun yearColumns(width: Float, most: Int): Int = (width / (360 * dp)).toInt().coerceIn(1, max(1, most))

  companion object {
    const val SMALL = 280
    const val WIDE = 560
  }
}

/** Where every card of Years or Months is, below a header of [head] pixels. The x are a left-to-right page's. */
class CardPlaces private constructor(val cards: Array<Card>, val bottom: Float, val columns: Int, val cardWidth: Float) {
  /** The first card that ends below [y]. */
  fun firstEndingAfter(y: Float): Int {
    var low = 0
    var high = cards.size
    while (low < high) {
      val middle = (low + high) ushr 1
      if (cards[middle].end > y) high = middle else low = middle + 1
    }
    return low
  }

  fun indexOf(key: Int): Int = byKey[key] ?: -1

  private val byKey = HashMap<Int, Int>(cards.size * 2).also { for (k in cards.indices) it[cards[k].key] = k }

  /** The card a photo is in, or -1. */
  fun indexOfPhoto(position: Int): Int {
    // Cards come in the order of their photos; a heading starts where its first month does.
    var low = 0
    var high = cards.size - 1
    var found = -1
    while (low <= high) {
      val middle = (low + high) ushr 1
      if (cards[middle].span.start <= position) {
        found = middle
        low = middle + 1
      } else high = middle - 1
    }
    while (found >= 0 && cards[found].isHeading) found--
    return if (found >= 0 && position in cards[found].span) found else -1
  }

  private class Builder(private val sizes: CardSizes, private val width: Float, val columns: Int, private val head: Float) {
    val cards = ArrayList<Card>()
    val cardWidth = (width - sizes.gap * (columns - 1)) / columns
    private var y = head
    private var column = 0
    private var high = 0f

    fun heading(index: Int, span: Span) {
      if (column > 0) y += high + sizes.gap
      column = 0
      cards += Card(-1 - span.year, true, index, span, sizes.side, y, width, sizes.heading)
      y += sizes.heading + sizes.gap
    }

    fun card(index: Int, span: Span, key: Int, height: Float) {
      high = height
      cards += Card(key, false, index, span, sizes.side + column * (cardWidth + sizes.gap), y, cardWidth, height)
      if (++column == columns) {
        column = 0
        y += height + sizes.gap
      }
    }

    fun build() = CardPlaces(cards.toTypedArray(), if (column > 0) y + high else max(head, y - sizes.gap), columns, cardWidth)
  }

  companion object {
    /** [width] without the margins. */
    fun years(index: OverviewIndex, sizes: CardSizes, width: Float, columns: Int, head: Float): CardPlaces =
      Builder(sizes, width, columns, head).apply {
        val height = sizes.year(cardWidth)
        for (k in index.years.indices) card(k, index.years[k], index.years[k].year, height)
      }.build()

    fun months(index: OverviewIndex, sizes: CardSizes, width: Float, columns: Int, head: Float): CardPlaces =
      Builder(sizes, width, columns, head).apply {
        val height = sizes.month(cardWidth)
        for (y in index.years.indices) {
          heading(y, index.years[y])
          for (m in index.monthsOf(y)) card(m, index.months[m], index.months[m].month, height)
        }
      }.build()
  }
}
