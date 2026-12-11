package de.opennoodle.gallery.ui.timeline.overview

import de.opennoodle.gallery.ui.motion.FrameSpring
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Where a list of cards was left: the card under the header and how far above or below it that begins. */
data class CardAnchor(val key: Int, val offset: Float)

/**
 * A scroll of cards at known places, and the two-finger change of how many stand in a row. Nothing is guessed, so it opens where it
 * belongs; a change of the list, the window or the columns leaves the card that is read where it is. Pixels, no Android.
 */
internal class CardScroll(private val arrange: (OverviewIndex, columns: Int) -> CardPlaces) {
  var index: OverviewIndex? = null
    private set
  var places: CardPlaces? = null
    private set
  var y = 0f
    private set
  var viewport = 0f
    private set
  var head = 0f
    private set
  private var foot = 0f
  var columns = 1
    private set
  var mostColumns = 2
    private set

  val most: Float get() = max(0f, (places?.bottom ?: 0f) + foot - viewport)
  val fraction: Float get() = most.let { if (it > 0f) (y / it).coerceIn(0f, 1f) else 0f }
  val hasCards: Boolean get() = places?.cards?.isNotEmpty() == true

  // ---- what is where

  /**
   * The list, the window or the columns, whichever changed. The first time it opens at [anchor], or at the photo [position] when it
   * knows neither card; later what is read stays.
   */
  fun show(index: OverviewIndex?, columns: Int, mostColumns: Int, viewport: Float, head: Float, foot: Float, anchor: CardAnchor? = null, position: Int = -1) {
    val held = if (hasCards) this.anchor() else anchor
    val before = this.index
    val wasShown = hasCards
    this.index = index
    this.columns = columns
    this.mostColumns = mostColumns
    this.viewport = viewport
    this.head = head
    this.foot = foot
    places = index?.let { arrange(it, columns) }
    settle()
    val places = places ?: return
    if (places.cards.isEmpty()) {
      y = 0f
      kept = null
      return
    }
    when {
      // At the top it stays there: what is newest is what is read.
      wasShown && y <= 0f -> y = 0f
      held != null && places.indexOf(held.key) >= 0 -> y = places.cards[places.indexOf(held.key)].y - head - held.offset
      // Its card is gone: the next one in the order of the list.
      held != null && wasShown && before != null -> y = placeOf(places.cards[nearest(held.key, places)].span.start)
      position >= 0 -> y = placeOf(position)
    }
    y = y.coerceIn(0f, most)
    kept = held?.takeIf { places.indexOf(it.key) >= 0 && y > 0f }
  }

  private fun nearest(key: Int, places: CardPlaces): Int {
    val cards = places.cards
    val isNewestFirst = cards.first().span.month >= cards.last().span.month
    for (k in cards.indices) if (!cards[k].isHeading && (if (isNewestFirst) cards[k].key <= key else cards[k].key >= key)) return k
    return cards.indices.last { !cards[it].isHeading }
  }

  /** The card that is read: nearest below the header, or the last one. */
  fun first(): Card? {
    val cards = places?.cards ?: return null
    var k = places!!.firstEndingAfter(y + head)
    while (k < cards.size) {
      val card = cards[k]
      if (!card.isHeading && card.y + card.h / 2 > y + head) return card
      k++
    }
    k = cards.size - 1
    while (k >= 0 && cards[k].isHeading) k--
    return if (k >= 0) cards[k] else null
  }

  fun anchor(): CardAnchor? = kept ?: first()?.let { CardAnchor(it.key, it.y - y - head) }

  /** What was held when something else than the user changed the list: with more in a row, or at an end, [first] is another card. */
  private var kept: CardAnchor? = null

  /** The scroll that puts a photo's card just under the header, with its heading where it is the first below that. */
  fun placeOf(position: Int): Float {
    val places = places ?: return 0f
    val k = places.indexOfPhoto(position)
    if (k < 0) return 0f
    val top = if (k > 0 && places.cards[k - 1].isHeading) places.cards[k - 1].y else places.cards[k].y
    return (top - head).coerceIn(0f, most)
  }

  /** The card at a place of the view. The x are a left-to-right page's. */
  fun at(x: Float, viewY: Float): Card? {
    val places = places ?: return null
    val inList = viewY + y
    var k = places.firstEndingAfter(inList)
    while (k < places.cards.size) {
      val card = places.cards[k++]
      if (card.y > inList) return null
      if (x >= card.x && x < card.x + card.w) return card
    }
    return null
  }

  // ---- moving

  /** How far it went. */
  fun moveTo(to: Float): Float {
    val before = y
    y = to.coerceIn(0f, most)
    if (y != before) kept = null
    return y - before
  }

  // ---- how many in a row

  /** 0 to 1: cards slide from where they were to where they are. */
  private val slide = FrameSpring(Spring.Photo, 1f)

  /** The whole list, sized so that a card is as large as it was. */
  private val jump = FrameSpring(Spring.Photo, 1f)

  /** The whole list, giving under two fingers. */
  private val pull = FrameSpring(Spring.Recoil, 1f)
  private var fromX = FloatArray(0)
  private var fromY = FloatArray(0)
  private var spread = 1f
  var isPinching = false
    private set

  /** What the list is scaled by, around [focusX] and [focusY] of the view. */
  val zoom: Float get() = jump.value * pull.value
  var focusX = 0f
    private set
  var focusY = 0f
    private set
  val sliding: Float get() = slide.value
  val isSliding: Boolean get() = slide.isMoving && fromX.isNotEmpty()
  val isMoving: Boolean get() = slide.isMoving || jump.isMoving || pull.isMoving

  fun beginPinch() {
    isPinching = true
    spread = 1f
  }

  /**
   * The fingers are [by] times as far apart as they just were, around ([x], [y]). [togetherForMore]: fingers that close in make more
   * cards. True when the columns changed, at most by one.
   */
  fun pinch(by: Float, x: Float, y: Float, togetherForMore: Boolean, rtlWidth: Float = -1f): Boolean {
    spread *= by
    focusX = x
    focusY = y
    val more = if (togetherForMore) spread < CLOSE else spread > APART
    val fewer = if (togetherForMore) spread > APART else spread < CLOSE
    val to = if (more) min(columns + 1, mostColumns) else if (fewer) max(columns - 1, 1) else columns
    val changed = to != columns && change(to, x, y, rtlWidth)
    if (changed) spread = 1f
    pull.snap(1 + (spread.coerceIn(.7f, 1.4f) - 1) * FOLLOWS)
    return changed
  }

  fun endPinch() {
    isPinching = false
    pull.target = 1f
  }

  /** Without fingers: around the card that is read. */
  fun changeTo(to: Int, width: Float): Boolean {
    val columns = to.coerceIn(1, mostColumns)
    if (columns == this.columns) return false
    focusX = width / 2
    focusY = viewport * .4f
    return change(columns, focusX, focusY, -1f)
  }

  /** The card under the fingers stays there, and the list goes on from the size it has on the screen. */
  private fun change(to: Int, x: Float, viewY: Float, rtlWidth: Float): Boolean {
    val index = index ?: return false
    val before = places ?: return false
    val hit = at(if (rtlWidth >= 0f) rtlWidth - x else x, viewY) ?: before.cards.getOrNull(before.firstEndingAfter(y + viewY).coerceAtMost(before.cards.size - 1))
    val size = (zoom * to / columns).coerceIn(.6f, 1.7f)
    columns = to
    places = arrange(index, to)
    val after = places!!
    val scrolled = y
    val low = scrolled - viewport
    val high = scrolled + 2 * viewport
    fromX = FloatArray(after.cards.size) { Float.NaN }
    fromY = FloatArray(after.cards.size) { Float.NaN }
    var k = before.firstEndingAfter(low)
    while (k < before.cards.size && before.cards[k].y < high) {
      val card = before.cards[k++]
      val now = after.indexOf(card.key)
      if (now >= 0) {
        fromX[now] = card.x
        fromY[now] = card.y - scrolled
      }
    }
    hit?.let { old ->
      val now = after.indexOf(old.key)
      if (now >= 0) y = (after.cards[now].y - (old.y - scrolled)).coerceIn(0f, most)
    }
    kept = null
    slide.value = 0f
    slide.speed = 0f
    slide.target = 1f
    jump.value = size
    jump.target = 1f
    return true
  }

  /** Where a card, by its place in the list, was on the screen before the columns changed. NaN: it was not there. */
  fun fromX(card: Int): Float = fromX.getOrElse(card) { Float.NaN }
  fun fromY(card: Int): Float = fromY.getOrElse(card) { Float.NaN }

  private fun settle() {
    forgetFrom()
    slide.snap(1f)
    jump.snap(1f)
    if (!isPinching) pull.snap(1f)
  }

  fun step(seconds: Float, reduced: Boolean) {
    slide.step(seconds, reduced)
    jump.step(seconds, reduced)
    if (!isPinching) pull.step(seconds, reduced)
    if (!slide.isMoving && fromX.isNotEmpty()) forgetFrom()
  }

  private fun forgetFrom() {
    fromX = NOWHERE
    fromY = NOWHERE
  }

  /** It would pass the screen more than [screens] times a second. */
  fun isFasterThan(screens: Float, pixelsPerSecond: Float): Boolean = viewport > 0f && abs(pixelsPerSecond) > screens * viewport

  private companion object {
    val NOWHERE = FloatArray(0)
    const val CLOSE = .8f
    const val APART = 1.25f

    /** How much of the fingers' movement the list gives (6.3). */
    const val FOLLOWS = .45f
  }
}
