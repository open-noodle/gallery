package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.Job
import kotlin.math.ceil
import kotlin.math.max

/** How pages and pictures are drawn and let go. [B] is a bitmap. */
interface PageGraphics<B : Any> {
  fun canvas(width: Int, height: Int): PageCanvas<B>

  /** Filled with an opaque [background], or 0 for none: then nothing under it has to be drawn, or mixed in. */
  fun canvas(width: Int, height: Int, background: Int): PageCanvas<B> = canvas(width, height)

  /** One pixel per color. Main thread. */
  fun tiny(colors: IntArray, cols: Int, rows: Int): B

  /** A copy of the middle of [picture], [side] pixels or fewer. */
  fun square(picture: B, side: Int): B

  /** The same picture where it is drawn fastest. Takes [picture] over. Any thread. */
  fun toScreen(picture: B): B

  fun shorterSide(picture: B): Int

  fun bytes(picture: B): Long

  fun recycle(picture: B)

  /** A square's pixels, [Squares.BYTES] of them, or null when it is not of that size. */
  fun pack(square: B): ByteArray? = null

  fun unpack(pixels: ByteArray): B? = null
}

/** The pixels of one page. Cells never overlap, so different ones may be drawn at the same time. */
interface PageCanvas<B : Any> {
  fun photo(left: Float, top: Float, side: Float, tall: Float, picture: B)

  fun fill(left: Float, top: Float, side: Float, tall: Float, argb: Int)

  fun hash(left: Float, top: Float, side: Float, tall: Float, pixels: HashPixels)

  /** What there is so far, to be shown. Null when there is no memory for it. */
  fun snapshot(): B?

  fun recycle()
}

/** A grid of square cells. [id] tells geometries of one screen apart and is below 64. */
class PageGeometry(val id: Int, val cols: Int, val cell: Float, gap: Float, val rtl: Boolean = false) {
  init {
    require(id in 0 until 64 && cols > 0)
  }

  val pitch = cell + gap

  /** Nothing is between two photos. */
  val isTouching = gap == 0f

  /** As much as a texture that is worth drawing at once. */
  val rowsPerPage = max(2, (512 / pitch).toInt())
  val slotsPerPage get() = rowsPerPage * cols

  fun left(slot: Int) = (if (rtl) cols - 1 - slot % cols else slot % cols) * pitch
  fun top(slot: Int) = (slot / cols) * pitch
}

/** What is on a page: the same photos in the same cells are the same page, wherever they are in the timeline. */
internal class PageContent(val geometry: PageGeometry, snapshot: IndexSnapshot, first: Int, until: Int) {
  val lead = max(0, -first)
  val size = until - first
  private val high = if (snapshot.hasSmallKeys) null else LongArray(size) { if (it < lead) 0 else snapshot.keyHigh(first + it) }
  private val low = LongArray(size) { if (it < lead) 0 else snapshot.keyLow(first + it) }
  private val hash = (low.contentHashCode() * 31 + (high?.contentHashCode() ?: 0)) * 31 + geometry.id * 31 + lead

  fun key(slot: Int): RowKey? = if (slot < lead) null else RowKey(high?.get(slot) ?: 0, low[slot])

  override fun hashCode() = hash
  override fun equals(other: Any?) = other is PageContent && other.hash == hash && other.geometry === geometry && other.lead == lead &&
    other.low.contentEquals(low) && (other.high contentEquals high)
}

/** A block of rows drawn into one picture. Dense levels show a handful of these instead of thousands of textures. */
class Page<B : Any> internal constructor(internal val content: PageContent, private val colors: IntArray, graphics: PageGraphics<B>, internal val background: Int = 0) {
  val geometry get() = content.geometry
  internal val size = content.size
  val rows = (size + geometry.cols - 1) / geometry.cols
  val width = ceil(geometry.cols * geometry.pitch).toInt()
  val height = ceil(rows * geometry.pitch).toInt()

  /**
   * How tall the cell of a slot is drawn. Where photos touch, the last row goes on to the page's own end, less than a pixel
   * further: what is behind would show there as a line.
   */
  internal fun tall(slot: Int): Float = if (geometry.isTouching && slot / geometry.cols == rows - 1) height - geometry.top(slot) else geometry.cell

  /** One pixel per photo, ready at once and drawn scaled up until the page itself arrives. */
  val tiny: B = graphics.tiny(colors, geometry.cols, rows)

  /** Of the photo in a slot, 0 where there is none. */
  internal fun color(slot: Int): Int = colors[slot - slot % geometry.cols + if (geometry.rtl) geometry.cols - 1 - slot % geometry.cols else slot % geometry.cols]

  // Main thread.

  var shown: B? = null
    internal set

  /** What [shown] fades in over. */
  var before: B? = null
    internal set
  var born = 0L
    internal set

  /** The last of its pictures the screen has drawn: the GPU has that one. The screen's to say. */
  var drawn: B? = null
  internal var lastWanted = 0L

  /** Where it was found last. */
  internal var slot = Long.MIN_VALUE

  // Guarded by Pages.

  internal var canvas: PageCanvas<B>? = null

  /** Workers that draw into [canvas] now. */
  internal var drawing = 0
  internal var photos: Array<ImageSubject.Photo?>? = null
  internal var basing = false
  internal var based = false

  /** The index may have changed under it. */
  internal var stale = false
  internal var checking = false

  /** Moves when everything is to be drawn anew, so what was loaded for the time before does not count. */
  internal var epoch = 0

  /** Filled again behind what is shown, which stays until all of it is there. */
  internal var quiet = false
  internal val done = BooleanArray(size)
  private var next = 0
  private val again = ArrayDeque<Int>()

  /** Slots that failed and may work later. */
  internal val failed = ArrayList<Int>()
  internal val loading = HashMap<Int, Job>()

  /** Slots whose pictures only the server has. */
  internal val far = ArrayDeque<Int>()

  /** It is on screen, or was when it was wanted last. */
  @Volatile internal var isSeen = false
  internal var left = size
  internal var dirty = false
  internal var publishing = false
  internal var published = Long.MIN_VALUE / 2
  internal var hasPublished = false
  internal var dead = false
  internal var fresh: B? = null

  /** Everything is there that can be. */
  @Volatile var isComplete = false
    internal set

  /** Photos arrive scattered over the page, so a screen dissolves in rather than filling block by block. */
  private val stride = run {
    var step = max(1, (size * .618f).toInt())
    while (gcd(step, size) != 1) step++
    step
  }

  /** How much of it nobody has looked for yet. What is on its way counts as there, so a screen advances together. */
  internal fun untried() = (left - far.size - loading.size) / size.toFloat()

  /** How much of it the server has still to be asked for. */
  internal fun unasked() = far.size / size.toFloat()

  /** The next slot worth loading, or -1. */
  internal fun take(wait: (Int) -> Long): Int {
    while (again.isNotEmpty()) again.removeFirst().let { if (!done[it]) return it }
    while (next < size) {
      val slot = ((next++.toLong() * stride) % size).toInt()
      if (!done[slot] && slot !in failed) return slot
    }
    for (i in failed.indices) if (wait(failed[i]) == 0L) {
      left++
      return failed.removeAt(i)
    }
    return -1
  }

  internal fun putBack(slot: Int) {
    again.addLast(slot)
  }

  internal fun hasMore(wait: (Int) -> Long) = again.isNotEmpty() || next < size || failed.any { wait(it) == 0L }

  /** Everything is to be drawn anew. */
  internal fun restart() {
    epoch++
    based = false
    quiet = shown != null || fresh != null
    isComplete = false
    done.fill(false)
    next = 0
    again.clear()
    far.clear()
    failed.clear()
    left = size
    dirty = false
  }
}

private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
