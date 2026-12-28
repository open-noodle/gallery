package de.opennoodle.gallery.core.model.create

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@Serializable
data class CollageSize(val width: Double, val height: Double)

data class CollageBox(val x: Double, val y: Double, val width: Double, val height: Double)

/** White paper around a photo, as on a print; [bottom] is the wider edge, and can reach under other frames. */
data class CollagePaper(val edge: Double, val bottom: Double)

/** [turn] is in degrees, clockwise. The corners of a frame that [isSquare] stay square whatever the page's setting. */
data class CollageFrame(
  val box: CollageBox,
  val turn: Double = 0.0,
  val isRound: Boolean = false,
  val isSquare: Boolean = false,
  val paper: CollagePaper? = null,
)

/** The part of a photo a frame shows: the point it centers on, in parts of the photo, and how far it is zoomed in. */
@Serializable
data class CollageView(val x: Double, val y: Double, val zoom: Double) {
  companion object {
    /** Photos are seldom centered on what matters: heads are nearer the top. */
    val Start = CollageView(0.5, 0.42, 1.0)
  }
}

data class CollagePage(val ratio: Double, val gap: Double, val hasTitle: Boolean) {
  val height: Double get() = Collage.PAGE_WIDTH / ratio

  /** Where the title goes: a band at the bottom of the page. */
  val titleBox: CollageBox
    get() = CollageBox(40.0, height - Collage.TITLE_HEIGHT, Collage.PAGE_WIDTH - 80, Collage.TITLE_HEIGHT - 20)
  internal val room: CollageSize get() = CollageSize(Collage.PAGE_WIDTH, height - (if (hasTitle) Collage.TITLE_HEIGHT else 0.0))
}

enum class CollageLayout(val id: String) {
  Grid1("grid-1"),
  Grid2("grid-2"),
  Grid3("grid-3"),
  Prints("prints"),
  Booth("booth"),
  Portholes("portholes"),
}

/**
 * The geometry of a collage, the same as the web's (`web/src/lib/gallery/create/collage.ts`) and the iPhone app's: all three replay
 * `fixtures/collage`. A page is [PAGE_WIDTH] units wide whatever its size in pixels, so the preview and the saved photo are one drawing
 * at two scales. Design: `specs/2026-12-23-create-design.md`.
 */
object Collage {
  const val PAGE_WIDTH = 1000.0
  const val MIN_PHOTOS = 2
  const val MAX_PHOTOS = 6
  const val MAX_ZOOM = 4.0
  internal const val TITLE_HEIGHT = 110.0

  /** The pages' shapes: the label and width by height. */
  val shapes: List<Pair<String, Double>> = listOf("4:5" to 4.0 / 5, "1:1" to 1.0, "9:16" to 9.0 / 16, "3:2" to 3.0 / 2)
  val backgrounds: List<Int> = listOf(0xFFFFFF, 0xF3EAD9, 0x18191C, 0xF6C9C4, 0xBCD7E6, 0xC9D8BD)

  fun frames(layout: CollageLayout, count: Int, page: CollagePage): List<CollageFrame> = when (layout) {
    CollageLayout.Grid1 -> grid(0, count, page)
    CollageLayout.Grid2 -> grid(1, count, page)
    CollageLayout.Grid3 -> grid(2, count, page)
    CollageLayout.Prints -> prints(count, page)
    CollageLayout.Booth -> booth(count, page)
    CollageLayout.Portholes -> portholes(count, page)
  }

  /** The gap is the same between photos and around the page. */
  private fun grid(index: Int, count: Int, page: CollagePage): List<CollageFrame> {
    val gap = page.gap
    val room = page.room
    return CollageGrids.parts.getValue(count)[index].map { part ->
      CollageFrame(
        CollageBox(
          x = gap / 2 + part.x * (room.width - gap) + gap / 2,
          y = gap / 2 + part.y * (room.height - gap) + gap / 2,
          width = part.width * (room.width - gap) - gap,
          height = part.height * (room.height - gap) - gap,
        ),
      )
    }
  }

  /** Rows and columns that leave the largest cells for things about as wide as they are high, kept close together. */
  private fun cells(count: Int, room: CollageSize): List<CollageBox> {
    var columns = 1
    var side = 0.0
    for (tried in 1..count) {
      val found = min(room.width / tried, room.height / ((count + tried - 1) / tried))
      // Nearly as large in fewer rows fills a wide page better.
      if (found * 1.12 > side) {
        columns = tried
        side = found
      }
    }
    val rows = (count + columns - 1) / columns
    val width = min(room.width / columns, side * 1.25)
    val height = min(room.height / rows, side * 1.25)
    val top = (room.height - rows * height) / 2
    return List(count) { index ->
      val row = index / columns
      // A last row that is not full is centered.
      val inRow = if (row == rows - 1) count - row * columns else columns
      val start = (room.width - inRow * width) / 2
      CollageBox(start + (index - row * columns) * width, top + row * height, width, height)
    }
  }

  private fun inMiddleOf(cell: CollageBox, width: Double, height: Double) =
    CollageBox(cell.x + (cell.width - width) / 2, cell.y + (cell.height - height) / 2, width, height)

  private val turns = listOf(-5.0, 4.0, 3.0, -4.0, -3.0, 5.0)

  // What a print turned by the largest of them takes up, in widths of the print.
  private const val TURNED_WIDTH = 1.12
  private const val TURNED_HEIGHT = 1.23

  private fun prints(count: Int, page: CollagePage) = cells(count, page.room).mapIndexed { index, cell ->
    val width = min(cell.width / TURNED_WIDTH, cell.height / TURNED_HEIGHT) - page.gap
    val edge = width * 0.05
    val paper = CollagePaper(edge, width * 0.17)
    val outer = inMiddleOf(cell, width, width + paper.bottom - edge)
    CollageFrame(
      CollageBox(outer.x + edge, outer.y + edge, width - 2 * edge, outer.height - edge - paper.bottom),
      turn = turns[index],
      isSquare = true,
      paper = paper,
    )
  }

  private fun portholes(count: Int, page: CollagePage) = cells(count, page.room).map { cell ->
    val side = min(cell.width, cell.height) * 0.96 - page.gap
    CollageFrame(inMiddleOf(cell, side, side), isRound = true)
  }

  /** One strip of a photo booth, or two side by side when there are many photos or the page is wide. */
  private fun booth(count: Int, page: CollagePage): List<CollageFrame> {
    val room = page.room
    val strips = if (count > 3 || page.ratio > 1) 2 else 1
    val perStrip = (count + strips - 1) / strips
    val margin = 60.0
    val between = 12 + page.gap * 0.6
    val height = (room.height - 2 * margin - (perStrip - 1) * between) / perStrip
    val width = min(height * 1.3, (room.width - 2 * margin) / strips - 2 * between - 40)
    return List(count) { index ->
      val strip = index / perStrip
      val inStrip = if (strip == strips - 1) count - strip * perStrip else perStrip
      val top = (room.height - inStrip * height - (inStrip - 1) * between) / 2
      val center = room.width / 2 + (strip - (strips - 1) / 2.0) * (width + 2 * between + 40)
      val place = index - strip * perStrip
      CollageFrame(
        CollageBox(center - width / 2, top + place * (height + between), width, height),
        isSquare = true,
        // The first photo of a strip brings the paper for all of it.
        paper = if (place == 0) CollagePaper(between, (inStrip - 1) * (height + between) + between) else null,
      )
    }
  }

  /** The part of a photo that fills a frame, in the photo's own pixels: never past its edges. */
  fun crop(photo: CollageSize, frame: CollageBox, view: CollageView): CollageBox {
    val scale = max(frame.width / photo.width, frame.height / photo.height) * clamp(view.zoom, 1.0, MAX_ZOOM)
    val width = min(photo.width, frame.width / scale)
    val height = min(photo.height, frame.height / scale)
    return CollageBox(
      x = clamp(view.x * photo.width - width / 2, 0.0, photo.width - width),
      y = clamp(view.y * photo.height - height / 2, 0.0, photo.height - height),
      width = width,
      height = height,
    )
  }

  /** The view after its photo is dragged by some units of the page, held where the photo's edge meets the frame's. */
  fun drag(photo: CollageSize, frame: CollageFrame, view: CollageView, dx: Double, dy: Double): CollageView {
    val crop = crop(photo, frame.box, view)
    val angle = (-frame.turn * Math.PI) / 180
    val alongX = dx * cos(angle) - dy * sin(angle)
    val alongY = dx * sin(angle) + dy * cos(angle)
    val x = crop.x + crop.width / 2 - (alongX / frame.box.width) * crop.width
    val y = crop.y + crop.height / 2 - (alongY / frame.box.height) * crop.height
    return CollageView(
      x = clamp(x, crop.width / 2, photo.width - crop.width / 2) / photo.width,
      y = clamp(y, crop.height / 2, photo.height - crop.height / 2) / photo.height,
      zoom = view.zoom,
    )
  }

  // Not coerceIn, which throws when rounding puts the lower end a hair above the upper one.
  private fun clamp(value: Double, low: Double, high: Double) = min(high, max(low, value))

  /** How much of a photo a frame cuts away: 0 when the shapes match, and the same for too wide as for too high. */
  private fun cutAway(photo: CollageSize, frame: CollageBox) = abs(ln(photo.width / photo.height / (frame.width / frame.height)))

  /** Which photo goes in which frame so that least is cut away, and how much is: up to 6 photos, so every order is tried. */
  fun arrange(photos: List<CollageSize>, frames: List<CollageFrame>): Pair<List<Int>, Double> {
    var best = photos.indices.toList()
    var bestCost = Double.POSITIVE_INFINITY
    fun place(order: List<Int>, cost: Double) {
      if (cost >= bestCost - 1e-9) return
      if (order.size == frames.size) {
        best = order
        bestCost = cost
        return
      }
      for (index in photos.indices) {
        if (index !in order) place(order + index, cost + cutAway(photos[index], frames[order.size].box))
      }
    }
    place(emptyList(), 0.0)
    return best to bestCost
  }

  /** The grid that suits these photos best, with the photos in the order that suits it. */
  fun suggest(photos: List<CollageSize>, page: CollagePage): Pair<CollageLayout, List<Int>> {
    var best = CollageLayout.Grid1 to photos.indices.toList()
    var bestCost = Double.POSITIVE_INFINITY
    for (layout in listOf(CollageLayout.Grid1, CollageLayout.Grid2, CollageLayout.Grid3)) {
      val (order, cost) = arrange(photos, frames(layout, photos.size, page))
      if (cost < bestCost - 1e-9) {
        best = layout to order
        bestCost = cost
      }
    }
    return best
  }
}
