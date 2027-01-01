package de.opennoodle.gallery.ui.timeline

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.util.SparseArray
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import androidx.core.graphics.withTranslation
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.image.Page
import de.opennoodle.gallery.core.image.PageGeometry
import de.opennoodle.gallery.core.image.Pages
import de.opennoodle.gallery.core.image.Tile
import de.opennoodle.gallery.core.image.TileTier
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.FrameSpring
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import de.opennoodle.gallery.ui.motion.progress
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Opaque ARGB. [placeholder] is the skeleton before there are photos; [chip] and [chipMuted] are the date chips' ground and year.
 * [unknown] is a photo nobody knows the color of while its picture comes: a middle grey as iOS has it, since one near the page's
 * color reads as a hole and flashes white when the grid zooms out fast over photos only on the device.
 */
data class GridColors(
  val ink: Int, val surface: Int, val accent: Int, val onAccent: Int, val placeholder: Int, val chip: Int = placeholder, val chipMuted: Int = ink,
  val unknown: Int = UNKNOWN,
)

/** `TimelineIndex.color` in the iOS app. */
const val UNKNOWN = 0xFF777777.toInt()

/**
 * Draws what [GridModel] says. [plan] decides and asks for pictures, [paint] only draws: nothing in it makes an object, so a
 * fling leaves nothing for the garbage collector.
 */
internal class GridPainter(private val model: GridModel, private val dp: Float, fontScale: Float) {
  var pictures: GridPictures? = null
    set(value) {
      if (field === value) return
      dropGhosts()
      seeds.clear()
      field = value
      value?.pages?.let { colorsOf(it) }
    }
  var facts: FactsLoader? = null
  var selection: GridSelection = GridSelection.None
  var uploads: TileUploads = TileUploads.Nothing
  var rules = MarkRules()
  var words: DateWords? = null
    set(value) {
      field = value
      chipTexts.clear()
    }
  var policy = MotionPolicy.Full
  var colors = GridColors(Color.BLACK, Color.WHITE, Color.BLUE, Color.WHITE, Color.LTGRAY)
    set(value) {
      if (field == value) return
      field = value
      dropGhosts()
      waveShader = null
      checkMark = null
      pictures?.pages?.let { colorsOf(it) }
    }

  private fun colorsOf(pages: Pages<Bitmap>) {
    pages.background = colors.surface
    pages.placeholder = colors.unknown
  }

  /** While the page flies in, nothing is asked for or decoded. */
  var hold = false
    set(value) {
      field = value
      pictures?.pages?.hold = value
    }

  /** The row open in the viewer: its cell stays empty. */
  var hidden: RowKey? = null

  /** The cell under the finger, and how far it has given way. */
  var pressed = -1
    private set
  private var pressDrawn = -1
  private var pressedAt = 0L
  private val press = FrameSpring(Spring.Snappy)

  /** A key's or a mouse's place in the grid, or -1. */
  var cursor = -1

  var isPreparing = false

  /** Something moves by itself. */
  var isAnimating = false
    private set

  /** Nobody can read the photos at this speed, so nothing is worth loading yet. */
  var isFast = false
    private set

  private val sp = dp * fontScale
  private val textScale = textScale(fontScale)

  /** It is elsewhere without having gone there: that is no speed. */
  fun jumped() {
    drawnAt = model.scroll
    pace = 0f
  }

  // ---- the frame

  private var lastFrame = 0L
  private var drawnAt = 0.0
  private var pace = 0f
  var firstSeen = Int.MAX_VALUE
    private set
  var lastSeen = -1
    private set
  private var dateAlpha = 1f
  private val geometries = arrayOfNulls<PageGeometry>(Levels.count)
  private val wanted = ArrayList<Page<Bitmap>>()
  private var onScreen = 0

  /** Pages of the settled level, at rest. */
  private val restPages = ArrayList<Page<Bitmap>>()
  private var seedUntil = 0L
  private val coming = DrawnGrid()
  private val places = LongArray(2)

  fun geometry(level: Int): PageGeometry {
    val layout = model.layout(level)
    val known = geometries[level]
    if (known != null && known.cols == layout.cols && known.cell == layout.cell && known.rtl == layout.rtl) return known
    return PageGeometry(level, layout.cols, layout.cell, layout.gap, layout.rtl).also { geometries[level] = it }
  }

  /** The zoom has just ended: what the dense level had is still the best there is. */
  fun zoomEnded(now: Long) {
    seedUntil = now + 1500
  }

  fun press(position: Int, now: Long) {
    pressed = position
    if (position >= 0) {
      pressDrawn = position
      pressedAt = now
    }
  }

  fun forgetPress() {
    pressed = -1
    pressDrawn = -1
    press.snap(0f)
  }

  fun isPressed(now: Long) = pressed >= 0 && now - pressedAt > PRESS_DELAY

  /** Everything a frame needs, [now] in uptime milliseconds. */
  fun plan(now: Long) {
    val dt = (now - lastFrame).coerceIn(0, 100)
    val seconds = (dt / 1000f).coerceAtMost(.064f)
    isAnimating = false
    wanted.clear()
    restPages.clear()
    toUpload.clear()
    taken = 0
    firstSeen = Int.MAX_VALUE
    lastSeen = -1
    val moved = if (model.isZooming) 0f else (abs(model.scroll - drawnAt) / max(1, model.metrics.height) / (max(4, dt) / 1000f)).toFloat()
    drawnAt = model.scroll
    lastFrame = now
    pace = max(moved, pace * .6f)
    isFast = pace > FAST
    if (reflow.step(seconds, policy.reduced)) isAnimating = true
    if (!reflow.isMoving && from.size > 0) {
      from.clear()
      headFrom.clear()
    }
    val dates = if (model.isZooming) 0f else 1f
    if (dateAlpha != dates) {
      val step = seconds * 1000 / millis(if (model.isZooming) Duration.Instant else Duration.Base)
      dateAlpha = (dateAlpha + if (model.isZooming) -step else step).coerceIn(0f, 1f)
      isAnimating = true
    }
    val target = if (isPressed(now)) 1f else 0f
    if (pressed >= 0 && target == 0f) isAnimating = true
    press.target = target
    if (press.step(seconds, policy.reduced)) isAnimating = true
    if (model.frame(seconds)) isAnimating = true
    val pictures = pictures ?: return
    val snapshot = model.snapshot ?: return
    if (model.drawnCount == 0) return
    noticeSelection(snapshot, now)
    for (k in 0 until model.drawnCount) {
      drawing = k
      planGrid(pictures, snapshot, model.drawn[k], now)
    }
    onScreen = wanted.size
    if (!isFast && !hold) planComing(pictures, snapshot, now)
    if (!model.isZooming && model.settled < Levels.PAGED && firstSeen <= lastSeen && model.layout().cell > MARKS_FROM * dp && !isFast) {
      facts?.want(snapshot, firstSeen, lastSeen)
    }
    pictures.pages.want(wanted, onScreen, isFast, pictures.budgets.pages(model.metrics.width, model.metrics.height, inUse = model.isZooming || isPreparing || model.settled >= Levels.PAGED))
    if (pictures.tiles.endFrame(TAKEN_PER_FRAME)) isAnimating = true
    pictures.wholesMade?.let { if (it.endFrame(TAKEN_PER_FRAME)) isAnimating = true }
    shed(pictures)
    planGhosts(now)
    if (waveAt != 0L || toUpload.isNotEmpty()) isAnimating = true
    if (isFast) isAnimating = true
  }

  private fun millis(duration: Duration): Int = if (policy.reduced) min(duration.millis, Duration.Quick.millis) else duration.millis

  private fun planGrid(pictures: GridPictures, snapshot: IndexSnapshot, grid: DrawnGrid, now: Long) {
    val layout = grid.layout
    val morph = grid.rows
    if (morph != null) planMorph(pictures, snapshot, grid, morph, now)
    else visit(grid) { section, r0, r1 ->
      if (grid.level >= Levels.PAGED) planPages(pictures.pages, snapshot, grid, section, r0, r1, now)
      else planCells(pictures, snapshot, grid, section, r0, r1, now)
    }
    if (grid.isMain && grid.level == model.settled && !model.isZooming) {
      if (layout.isFlow) prepareChips(layout, snapshot) else headings(grid, snapshot)
    }
  }

  /** The rows of each section that can be seen. Inlined, so that no frame makes a lambda. */
  private inline fun visit(grid: DrawnGrid, body: (section: Int, firstRow: Int, lastRow: Int) -> Unit) {
    val layout = grid.layout
    val room = if (from.size > 0) model.metrics.height * .6 else 0.0
    val low = (-grid.originY - room) / grid.scaleY
    val high = (model.metrics.height - grid.originY + room) / grid.scaleY
    val more = if (grid.level >= Levels.PAGED && isWide(grid)) 2 else 0
    var section = layout.sectionAt(low)
    while (section < layout.sections && layout.tops[section] < high) {
      val top = layout.tops[section] + layout.header
      val r0 = max(0, layout.rowAt(section, low) - more)
      val r1 = min(layout.rows(section) - 1, layout.rowAt(section, high) + more)
      if (high > top && r1 >= r0) body(section, r0, r1)
      section++
    }
  }

  /** Past the edges the rows simply continue, so a pinch never uncovers blank margins. */
  private fun isWide(grid: DrawnGrid): Boolean {
    if (!model.isZooming && grid.isMain) return false
    val step = grid.layout.pitch * grid.scale
    return grid.originX > 0 || grid.originX + grid.layout.cols * step < model.metrics.width
  }

  private fun firstColumn(grid: DrawnGrid): Int = floor(-grid.originX / (grid.layout.pitch * grid.scale)).toInt()
  private fun lastColumn(grid: DrawnGrid): Int = floor((model.metrics.width - grid.originX - .5f) / (grid.layout.pitch * grid.scale)).toInt()

  /** The photo in a cell of a row, or -1. */
  private fun positionAt(grid: DrawnGrid, section: Int, row: Int, column: Int): Int {
    val layout = grid.layout
    val at = if (layout.rtl) layout.cols - 1 - column else column
    // One photo a row at its own shape: nothing beside it, its neighbours are not of its height.
    if (layout.isShaped && at != 0) return -1
    val start = layout.starts[section]
    val end = layout.end(section)
    val position = start - layout.lead + row * layout.cols + at
    if (position in start until end) return position
    // Where a row is full it runs on into whatever comes next, so there is no edge of its section to see.
    if ((!model.isZooming && grid.isMain) || at in 0 until layout.cols || position !in 0 until model.size) return -1
    return if (at > 0 && start + (row + 1) * layout.cols > end) -1 else position
  }

  private fun planCells(pictures: GridPictures, snapshot: IndexSnapshot, grid: DrawnGrid, section: Int, r0: Int, r1: Int, now: Long) {
    for (row in r0..r1) for (column in firstColumn(grid)..lastColumn(grid)) planCell(pictures, snapshot, grid, positionAt(grid, section, row, column), now)
  }

  /** The photos of the stretching rows, and once they fade those that come in their place. */
  private fun planMorph(pictures: GridPictures, snapshot: IndexSnapshot, grid: DrawnGrid, rows: MorphRows, now: Long) {
    for (k in 0 until rows.count) {
      if (rows.section[k] >= 0) planCells(pictures, snapshot, grid, rows.section[k], rows.row[k], rows.row[k], now)
      if (rows.fade > 0f) planCell(pictures, snapshot, grid, rows.photo[k], now)
    }
  }

  private fun planCell(pictures: GridPictures, snapshot: IndexSnapshot, grid: DrawnGrid, position: Int, now: Long) {
    if (position < 0) return
    val tier = tierOf(grid)
    val tiles = if (grid.whole) pictures.wholes else pictures.tiles
    if (grid.isMain) {
      if (position < firstSeen) firstSeen = position
      if (position > lastSeen) lastSeen = position
    }
    val exact = tiles.tile(snapshot, position, tier)
    val best = tiles.best(snapshot, position)
    // Until the whole picture comes, the square there is stands in for it.
    val square = if (grid.whole) pictures.tiles.best(snapshot, position) else null
    exact?.let(::prepare)
    best?.let(::prepare)
    square?.let(::prepare)
    if (!isFast && !hold) {
      tiles.request(snapshot, position, tier)
      if (best == null && square == null) tiles.request(snapshot, position, TileTier.Blur)
    }
    if ((best == null || now - best.born < millis(Duration.Quick)) && canSeed(now)) planSeed(pictures.pages, snapshot, position)
    if (best != null && now - best.born < millis(Duration.Quick)) isAnimating = true
    if (grid.layout.cell > MARKS_FROM * dp) facts?.get(snapshot.keyHigh(position), snapshot.keyLow(position))?.let(::prepareMarks)
  }

  private val scratch = RenderNode("prepare")

  /** What drawing with a paint for the first time would make is made now. */
  private fun touch(paint: Paint) {
    val canvas = scratch.beginRecording(1, 1)
    canvas.drawRect(0f, 0f, 1f, 1f, paint)
    scratch.endRecording()
  }

  private fun prepare(tile: Tile<Bitmap>) {
    if (tile.drawer == null) tile.drawer = TilePaint(tile.picture).also { touch(it.paint) }
  }

  private fun planPages(pages: Pages<Bitmap>, snapshot: IndexSnapshot, grid: DrawnGrid, section: Int, r0: Int, r1: Int, now: Long) {
    val geometry = geometry(grid.level)
    val rows = geometry.rowsPerPage
    for (block in r0 / rows..r1 / rows) {
      val page = pageAt(pages, snapshot, grid.layout, geometry, section, block)
      wanted += page
      if (grid.isMain && grid.scale == 1f && !model.isZooming) restPages += page
      // Under something that still covers it, a page is there at once instead of fading in.
      val isCovered = grid.isMain && !model.isZooming && model.drawnCount > 1 && model.drawn[1].alpha > .95f
      if (mayTake(pages, page)) if (isCovered) pages.warm(page, now) else pages.refresh(page, now)
      if (page.shown != null && now - page.born < Pages.FADE || pages.isArriving(page)) isAnimating = true
      if (grid.isMain) {
        val first = firstOf(grid.layout, geometry, section, block)
        firstSeen = min(firstSeen, max(0, first))
        lastSeen = max(lastSeen, min(first + geometry.slotsPerPage, grid.layout.end(section)) - 1)
      }
    }
  }

  // The GPU gets a picture when it is first drawn, which takes it a millisecond or more. So a frame takes few new ones, and those
  // of a level that is not seen yet are drawn once where nobody sees it, one a frame, before the level is.
  private var taken = 0
  private val toUpload = ArrayList<Page<Bitmap>>()

  private fun mayTake(pages: Pages<Bitmap>, page: Page<Bitmap>): Boolean {
    if (!pages.isFresh(page)) return true
    isAnimating = true
    return taken++ < PAGES_PER_FRAME
  }

  private fun upload(page: Page<Bitmap>) {
    if (page.shown != null && page.drawn !== page.shown) toUpload += page
  }

  private fun drawUploads(c: Canvas) {
    if (toUpload.isEmpty()) return
    val page = toUpload[0]
    val bitmap = page.shown ?: return
    pagePaint.alpha = 1
    rect.set(0f, 0f, 4f, 4f)
    c.drawBitmap(bitmap, null, rect, pagePaint)
    page.drawn = bitmap
  }

  private fun firstOf(layout: GridLayout, geometry: PageGeometry, section: Int, block: Int) =
    layout.starts[section] - layout.lead + block * geometry.slotsPerPage

  private fun pageAt(pages: Pages<Bitmap>, snapshot: IndexSnapshot, layout: GridLayout, geometry: PageGeometry, section: Int, block: Int): Page<Bitmap> {
    val first = firstOf(layout, geometry, section, block)
    return pages.get(geometry, snapshot, first, min(first + geometry.slotsPerPage, layout.end(section)))
  }

  /** Pages are shown, at rest: the pictures of single photos may go, a few in every frame. */
  var isShedding = false

  private fun shed(pictures: GridPictures) {
    // Whole pictures are for one a row, and three a row on its way there: further out none are held.
    pictures.wholesMade?.let { if (!model.isZooming && model.settled > 1 && it.bytes > 0) it.trim(0) }
    if (!isShedding) return
    if (model.isZooming || model.settled < Levels.PAGED || pictures.tiles.bytes <= pictures.budgets.idleTiles) {
      isShedding = false
      return
    }
    val before = pictures.tiles.bytes
    pictures.tiles.trim(pictures.budgets.idleTiles, most = 3)
    if (pictures.tiles.bytes == before) isShedding = false else isAnimating = true
  }

  private var lastZoom = 0f

  private fun planComing(pictures: GridPictures, snapshot: IndexSnapshot, now: Long) {
    if (model.isZooming) {
      val a = floor(model.zoom).toInt().coerceIn(0, Levels.last - 1)
      val f = (model.zoom - a).coerceIn(0f, 1f)
      // What comes next is decoded before it is seen.
      if (model.blended < .001f) warm(pictures, snapshot, a + 1, now)
      if (model.blended > .999f) warm(pictures, snapshot, a, now)
      onScreen = wanted.size
      // And the one after it, where the fingers are going. Photos drawn one by one always have something to show.
      if (f < .3f && a > Levels.PAGED && model.zoom < lastZoom) warm(pictures, snapshot, a - 1, now)
      if (f > .7f && a + 1 in Levels.PAGED - 1 until Levels.last && model.zoom > lastZoom) warm(pictures, snapshot, a + 2, now)
    } else {
      if (isPreparing) {
        if (model.settled + 1 in Levels.PAGED..Levels.last) warm(pictures, snapshot, model.settled + 1, now)
        if (model.settled > Levels.PAGED) warm(pictures, snapshot, model.settled - 1, now)
      }
      prefetch(pictures, snapshot)
    }
    lastZoom = model.zoom
  }

  /** What a level will show when it is zoomed to, where it would appear and where it would come to rest. */
  private fun warm(pictures: GridPictures, snapshot: IndexSnapshot, level: Int, now: Long) {
    val grid = model.coming(level, coming)
    val layout = grid.layout
    val rest = model.restOf(level)
    val low = min(-grid.originY / grid.scale, rest)
    val high = max((model.metrics.height - grid.originY) / grid.scale, rest + model.metrics.height)
    if (level < Levels.PAGED) {
      val tier = tierOf(layout.cell)
      val tiles = if (layout.isShaped) pictures.wholes else pictures.tiles
      val a = layout.at(if (layout.rtl) model.metrics.width.toFloat() else 0f, low, false)
      val b = layout.at(if (layout.rtl) 0f else model.metrics.width.toFloat(), high, false)
      for (i in a..min(b, a + 400)) tiles.request(snapshot, i, tier, isAhead = true)
      return
    }
    val geometry = geometry(level)
    var section = layout.sectionAt(low)
    while (section < layout.sections && layout.tops[section] < high) {
      val top = layout.tops[section] + layout.header
      val r0 = max(0, ((low - top) / layout.pitch).toInt())
      val r1 = min(layout.rows(section) - 1, ((high - top) / layout.pitch).toInt())
      if (high > top && r1 >= r0) for (block in r0 / geometry.rowsPerPage..r1 / geometry.rowsPerPage) {
        val page = pageAt(pictures.pages, snapshot, layout, geometry, section, block)
        if (mayTake(pictures.pages, page)) pictures.pages.warm(page, now)
        upload(page)
        if (page !in wanted) wanted += page
      }
      section++
    }
  }

  var isScrubbing = false

  private fun prefetch(pictures: GridPictures, snapshot: IndexSnapshot) {
    val layout = model.layout()
    if (model.settled >= Levels.PAGED) {
      prefetchPage(pictures, snapshot, layout, model.scroll + model.metrics.height + 256 * dp)
      if (model.scroll > 0) prefetchPage(pictures, snapshot, layout, max(0.0, model.scroll - 256 * dp))
      return
    }
    if (isScrubbing || firstSeen > lastSeen) return
    val n = min(300, lastSeen - firstSeen + 1)
    val tier = tierOf(layout.cell)
    val tiles = if (layout.isShaped) pictures.wholes else pictures.tiles
    for (i in lastSeen + 1..min(snapshot.size - 1, lastSeen + n)) tiles.request(snapshot, i, tier, isAhead = true)
    for (i in max(0, firstSeen - n / 2) until firstSeen) tiles.request(snapshot, i, tier, isAhead = true)
    // Three a row: a pinch in stretches the photos around the middle into their whole pictures, so those come first (iOS asks
    // for twelve each way). Smaller than one a row will want them: enough while they stretch, and little to hold.
    if (model.settled == 1 && model.layout(0).isShaped) {
      val middle = layout.at(model.metrics.width / 2f, model.scroll + model.metrics.height * .45, false)
      for (i in max(0, middle - AHEAD)..min(snapshot.size - 1, middle + AHEAD)) pictures.wholes.request(snapshot, i, TileTier.Medium, isAhead = true)
    }
  }

  private fun prefetchPage(pictures: GridPictures, snapshot: IndexSnapshot, layout: GridLayout, y: Double) {
    if (y > layout.height) return
    val geometry = geometry(model.settled)
    val section = layout.sectionAt(y)
    val block = (max(0.0, y - layout.tops[section] - layout.header) / layout.pitch).toInt() / geometry.rowsPerPage
    if (block * geometry.rowsPerPage >= layout.rows(section)) return
    val page = pageAt(pictures.pages, snapshot, layout, geometry, section, block)
    if (page !in wanted) wanted += page
  }

  /** Whether a level has something better than colors for where it would be shown. */
  fun isReady(grid: DrawnGrid): Boolean {
    val pictures = pictures ?: return true
    val snapshot = model.snapshot ?: return true
    val layout = grid.layout
    val low = -grid.originY / grid.scale
    val high = (model.metrics.height - grid.originY) / grid.scale
    if (grid.level < Levels.PAGED) {
      val a = layout.at(if (layout.rtl) model.metrics.width.toFloat() else 0f, max(0.0, low), false)
      val b = layout.at(if (layout.rtl) 0f else model.metrics.width.toFloat(), max(0.0, high), false)
      var n = 0
      for (i in a..b) if (pictures.tiles.best(snapshot, i) != null || (grid.whole && pictures.wholes.best(snapshot, i) != null) || onPage(pictures.pages, i)) n++
      return n * 10 >= (b - a + 1) * 8
    }
    val geometry = geometry(grid.level)
    var section = layout.sectionAt(low)
    while (section < layout.sections && layout.tops[section] < high) {
      val top = layout.tops[section] + layout.header
      val r0 = max(0, ((low - top) / layout.pitch).toInt())
      val r1 = min(layout.rows(section) - 1, ((high - top) / layout.pitch).toInt())
      if (high > top && r1 >= r0) for (block in r0 / geometry.rowsPerPage..r1 / geometry.rowsPerPage) {
        val page = pageAt(pictures.pages, snapshot, layout, geometry, section, block)
        if (page.shown == null || page.drawn !== page.shown) return false
      }
      section++
    }
    return true
  }

  /** Everything on screen is as sharp as it gets. */
  fun isComplete(): Boolean {
    val pictures = pictures ?: return true
    val snapshot = model.snapshot ?: return true
    if (model.settled >= Levels.PAGED) {
      for (i in restPages.indices) if (!restPages[i].isComplete) return false
      return true
    }
    val layout = model.layout()
    val tier = tierOf(layout.cell)
    val tiles = if (layout.isShaped) pictures.wholes else pictures.tiles
    for (i in firstSeen..min(lastSeen, snapshot.size - 1)) if (tiles.tile(snapshot, i, tier) == null) return false
    return true
  }

  // ---- the same list, changed

  private val from = RowPlaces()
  private val headFrom = HashMap<Int, Float>()
  private val reflow = FrameSpring(Spring.Gentle, 1f)

  private class Ghost(val page: Page<Bitmap>, val y: Float)

  private val ghosts = ArrayList<Ghost>()
  private var ghostsAt = 0L
  private var ghostsFade = 0L

  fun dropGhosts() {
    for (ghost in ghosts) pictures?.pages?.drop(ghost.page)
    ghosts.clear()
    ghostsFade = 0L
  }

  val isReflowing: Boolean get() = reflow.isMoving || ghosts.isNotEmpty()

  /** Where everything on screen is now, so that it can move from there. Before the model has the next list. */
  fun remember(now: Long) {
    val snapshot = model.snapshot ?: return
    if (!model.hasPhotos || pictures == null) return
    val layout = model.layout()
    val grid = coming
    grid.set(layout, model.settled, 1f, 0f, -model.scroll, 1f, covers = false, isMain = true)
    from.clear()
    headFrom.clear()
    if (model.settled < Levels.PAGED) {
      val height = model.metrics.height
      val a = layout.at(0f, max(0.0, model.scroll - height * .4), false)
      val b = layout.at(model.metrics.width.toFloat(), model.scroll + height * 1.6, false)
      for (i in max(0, a - layout.cols)..min(snapshot.size - 1, b + layout.cols)) {
        from.put(snapshot.keyHigh(i), snapshot.keyLow(i), layout.left(i), (layout.top(i) - model.scroll).toFloat())
      }
      if (layout.arrangement == Arrangement.Headings) for (s in layout.sectionOf(max(0, a))..layout.sectionOf(b)) {
        headFrom[periodOf(snapshot.days[layout.starts[s]], layout.period)] = (layout.tops[s] - model.scroll).toFloat()
      }
    } else {
      dropGhosts()
      val geometry = geometry(model.settled)
      val low = model.scroll
      val high = model.scroll + model.metrics.height
      var section = layout.sectionAt(low)
      while (section < layout.sections && layout.tops[section] < high) {
        val top = layout.tops[section] + layout.header
        val r0 = max(0, ((low - top) / layout.pitch).toInt())
        val r1 = min(layout.rows(section) - 1, ((high - top) / layout.pitch).toInt())
        if (high > top && r1 >= r0) for (block in r0 / geometry.rowsPerPage..r1 / geometry.rowsPerPage) {
          val page = pictures!!.pages.peek(geometry, firstOf(layout, geometry, section, block)) ?: continue
          if (page.shown == null) continue
          pictures!!.pages.keep(page)
          ghosts += Ghost(page, (top + block * geometry.rowsPerPage * layout.pitch.toDouble() - low).toFloat())
        }
        section++
      }
      ghostsAt = now
      ghostsFade = 0L
    }
  }

  /** The model has the next list. */
  fun startReflow() {
    changedAt = model.scroll
    reflow.snap(0f)
    reflow.target = 1f
    pictures?.let {
      it.pages.indexChanged()
      it.tiles.indexChanged()
      it.wholesMade?.indexChanged()
    }
    titles.clear()
    chips.clear()
    seeds.clear()
    isAnimating = true
  }

  /** Another list altogether: nothing moves. */
  fun forget() {
    reflow.snap(1f)
    from.clear()
    headFrom.clear()
    dropGhosts()
    titles.clear()
    chips.clear()
    seeds.clear()
    forgetPress()
    pictures?.let {
      it.pages.indexChanged()
      it.tiles.indexChanged()
      it.wholesMade?.indexChanged()
    }
  }

  fun finishReflow() = reflow.snap(1f)

  private fun planGhosts(now: Long) {
    if (ghosts.isEmpty()) return
    if (ghostsFade == 0L && (now - ghostsAt > 900 || now - ghostsAt > 60 && restAllThere(now))) ghostsFade = now
    if (ghostsFade != 0L && now - ghostsFade >= millis(Duration.PageFade)) dropGhosts() else isAnimating = true
  }

  private fun restAllThere(now: Long): Boolean {
    for (i in restPages.indices) if (!restPages[i].isComplete || restPages[i].shown == null || now - restPages[i].born <= Pages.FADE) return false
    return restPages.isNotEmpty()
  }

  // ---- selection

  private var selectionVersion = Long.MIN_VALUE
  private val wasSelected = RowSet()
  private val selectedAt = RowTimes()

  private fun noticeSelection(snapshot: IndexSnapshot, now: Long) {
    val version = selection.version
    if (version != selectionVersion) {
      val isFirst = selectionVersion == Long.MIN_VALUE
      selectionVersion = version
      val layout = model.layout()
      val a = layout.at(0f, model.scroll, false)
      val b = layout.at(model.metrics.width.toFloat(), model.scroll + model.metrics.height, false)
      for (i in a..b) {
        val high = snapshot.keyHigh(i)
        val low = snapshot.keyLow(i)
        val on = selection.contains(snapshot, i)
        if (on != wasSelected.contains(high, low) && !isFirst) selectedAt.put(high, low, now)
      }
      wasSelected.clear()
      if (selection.size > 0) for (i in a..b) if (selection.contains(snapshot, i)) wasSelected.add(snapshot.keyHigh(i), snapshot.keyLow(i))
    }
    if (selection.size > 0) {
      glyphs()
      if (checkMark == null) checkMark = checkMark()
    }
    if (selectedAt.size > 0) {
      selectedAt.dropBefore(now - SELECT_MS)
      isAnimating = true
    }
  }

  /** 0 to 1 and, on the way in, a little more. */
  private fun selected(snapshot: IndexSnapshot, position: Int, now: Long): Float {
    val on = selection.size > 0 && selection.contains(snapshot, position)
    val at = if (selectedAt.size == 0) -1L else selectedAt.get(snapshot.keyHigh(position), snapshot.keyLow(position))
    if (at < 0 || policy.reduced) return if (on) 1f else 0f
    val p = Spring.Snappy.progress((now - at) / 1000f)
    return if (on) p else (1 - p).coerceIn(0f, 1f)
  }

  // ---- uploads that have just arrived

  private val doneAt = RowTimes()

  private fun donePhase(high: Long, low: Long, now: Long): Float {
    var at = doneAt.get(high, low)
    if (at < 0) {
      doneAt.put(high, low, now)
      at = now
    }
    return (now - at) / DONE_MS
  }

  // ---- seeds: a photo from the dense page it is on

  private class Seed(val bitmap: Bitmap, val paint: Paint)

  private val seeds = ArrayList<Seed>()

  private fun canSeed(now: Long) = model.isZooming || now < seedUntil

  private fun pageOf(pages: Pages<Bitmap>, position: Int): Page<Bitmap>? {
    val layout = model.layout(Levels.PAGED)
    val geometry = geometry(Levels.PAGED)
    val section = layout.sectionOf(position)
    val block = (position - layout.starts[section] + layout.lead) / geometry.slotsPerPage
    val page = pages.peek(geometry, firstOf(layout, geometry, section, block)) ?: return null
    return page.takeIf { it.isComplete && it.shown != null }
  }

  private fun onPage(pages: Pages<Bitmap>, position: Int) = pageOf(pages, position) != null

  private fun planSeed(pages: Pages<Bitmap>, snapshot: IndexSnapshot, position: Int) {
    if (position >= snapshot.size) return
    val bitmap = pageOf(pages, position)?.shown ?: return
    for (i in seeds.indices) if (seeds[i].bitmap === bitmap) return
    if (seeds.size >= 24) seeds.removeAt(0)
    seeds += Seed(bitmap, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }.also(::touch))
  }

  private fun drawSeed(c: Canvas, pages: Pages<Bitmap>, position: Int, x: Float, y: Float, size: Float, r: Float, alpha: Float, now: Long): Boolean {
    if (!canSeed(now)) return false
    val bitmap = pageOf(pages, position)?.shown ?: return false
    var paint: Paint? = null
    for (i in seeds.indices) if (seeds[i].bitmap === bitmap) paint = seeds[i].paint
    if (paint == null) return false
    paint.alpha = (255 * alpha).toInt()
    val layout = model.layout(Levels.PAGED)
    val geometry = geometry(Levels.PAGED)
    val slot = (position - layout.starts[layout.sectionOf(position)] + layout.lead) % geometry.slotsPerPage
    val px = geometry.left(slot)
    val py = geometry.top(slot)
    // Half a pixel inside, so a neighbor never shows at the edge.
    val z = size / (layout.cell - 1)
    c.withTranslation(x, y) {
      scale(z, z)
      translate(-px - .5f, -py - .5f)
      drawRoundRect(px + .5f, py + .5f, px + layout.cell - .5f, py + layout.cell - .5f, r / z, r / z, paint)
    }
    return true
  }

  // ---- drawing

  private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
  private val gapPaint = Paint()
  private val pagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
  private val tinyPaint = Paint().apply { isFilterBitmap = false }
  private val glyphPaint = Paint(Paint.FILTER_BITMAP_FLAG)
  private val sans = Typeface.create("sans-serif", Typeface.NORMAL)
  private val bold = Typeface.create(sans, 700, false)
  private val semibold = Typeface.create(sans, 600, false)
  private val medium = Typeface.create(sans, 500, false)
  private val regular = Typeface.create(sans, 400, false)
  private val markText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    typeface = semibold
    textSize = 11.5f * dp * textScale
    setShadowLayer(3 * dp, 0f, .5f * dp, 0x99000000.toInt())
  }
  private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
  }
  private val rect = RectF()
  private val source = Rect()
  private var lines = FloatArray(512)

  /** Of photos this large. */
  fun radius(cell: Float): Float = Levels.radius(cell, dp)

  fun paint(c: Canvas, now: Long) {
    val snapshot = model.snapshot ?: return
    val pictures = pictures ?: return
    drawUploads(c)
    for (k in 0 until model.drawnCount) {
      drawing = k
      val grid = model.drawn[k]
      c.withSave {
        // Nothing of the photos reaches under what is above them.
        if ((model.isZooming || !grid.isMain) && model.edge > 0f) clipRect(0f, model.edge, model.metrics.width.toFloat(), model.metrics.height.toFloat())
        drawGrid(this, pictures, snapshot, grid, now)
      }
      if (k == 0 && !model.isZooming) drawGhosts(c, now)
    }
    if (!model.isZooming) drawCursor(c)
    drawWave(c, now)
  }

  private fun drawGrid(c: Canvas, pictures: GridPictures, snapshot: IndexSnapshot, grid: DrawnGrid, now: Long) {
    val layout = grid.layout
    val scale = grid.scale
    val scaleY = grid.scaleY
    val step = layout.pitch * scale
    val size = layout.cell * scale
    val a = firstColumn(grid)
    val b = lastColumn(grid)
    val isRest = grid.isMain && grid.level == model.settled
    // Corners are round only while nothing is being zoomed, or each would be a hole to what is under it.
    val r = if (grid.covers) 0f else radius(size) * GridModel.smooth(dateAlpha)
    val tier = tierOf(grid)
    val low = -grid.originY / scaleY
    val high = (model.metrics.height - grid.originY) / scaleY
    if (grid.covers && grid.alpha < 1f) coverBands(c, grid, low, high)
    val morph = grid.rows
    if (morph != null) drawMorph(c, pictures, snapshot, grid, morph, a, b, step, size, r, tier, now)
    else visit(grid) { section, r0, r1 ->
      val top = layout.tops[section] + layout.header
      val y0 = grid.originY + top * scaleY
      if (grid.level >= Levels.PAGED) {
        drawPages(c, pictures.pages, snapshot, grid, section, r0, r1, y0, now)
      } else {
        if (grid.covers && grid.alpha < 1f) coverGaps(c, grid.originX, y0, r0, r1, a, b, step, size, grid.alpha)
        for (row in r0..r1) {
          // At one a row each row is as tall as its photo.
          val y = (grid.originY + layout.rowTop(section, row) * scaleY).toFloat()
          val tall = layout.rowHeight(section, row) * scaleY
          for (column in a..b) {
            val x = grid.originX + column * step
            val position = positionAt(grid, section, row, column)
            if (position >= 0) {
              drawMovingCell(c, pictures, snapshot, position, x, y, size, tall, r, tier, grid.alpha, grid.whole, now)
            } else if (grid.covers && grid.alpha < 1f) {
              fill.color = colors.surface
              fill.alpha = (255 * grid.alpha).toInt()
              c.drawRect(x - .7f, y - .7f, x + size + .7f, y + tall + .7f, fill)
            }
          }
        }
      }
    }
    if (!isRest || dateAlpha <= 0f) return
    if (layout.arrangement == Arrangement.Headings) drawHeadings(c, snapshot, grid, low, high)
    else if (layout.isFlow && layout.period != Period.Day) drawChips(c, grid)
  }

  /** Three a row on its way to one: in the pinched photo's column the photo that comes fades in over the one it replaces, in the same frame. */
  private fun drawMorph(
    c: Canvas, pictures: GridPictures, snapshot: IndexSnapshot, grid: DrawnGrid, rows: MorphRows, a: Int, b: Int, step: Float, size: Float, r: Float,
    tier: TileTier, now: Long,
  ) {
    val middle = grid.layout.visual(grid.anchor)
    for (k in 0 until rows.count) {
      val y = rows.top[k]
      val tall = rows.tall[k]
      val comes = rows.photo[k]
      for (column in a..b) {
        val x = grid.originX + column * step
        val was = if (rows.section[k] >= 0) positionAt(grid, rows.section[k], rows.row[k], column) else -1
        if (column != middle || was == comes) {
          if (was >= 0) drawMovingCell(c, pictures, snapshot, was, x, y, size, tall, r, tier, grid.alpha, grid.whole, now)
          continue
        }
        // Under a photo that comes it stays whole, so nothing is seen through the two; where none comes it goes by itself.
        val left = if (comes < 0) 1 - rows.fade else if (rows.fade < 1f) 1f else 0f
        if (was >= 0) drawMovingCell(c, pictures, snapshot, was, x, y, size, tall, r, tier, grid.alpha * left, grid.whole, now)
        if (comes >= 0) drawMovingCell(c, pictures, snapshot, comes, x, y, size, tall, r, tier, grid.alpha * rows.fade, grid.whole, now)
      }
    }
  }

  /** Between the sections, and beyond either end. */
  private fun coverBands(c: Canvas, grid: DrawnGrid, low: Double, high: Double) {
    val layout = grid.layout
    var section = layout.sectionAt(low)
    while (section < layout.sections && layout.tops[section] < high) {
      val top = layout.tops[section]
      coverBand(c, if (section == 0) Double.NEGATIVE_INFINITY else grid.originY + top * grid.scale, grid.originY + (top + layout.header) * grid.scale, grid.alpha)
      if (section == layout.sections - 1) coverBand(c, grid.originY + (layout.height - layout.bottomPad) * grid.scale, Double.POSITIVE_INFINITY, grid.alpha)
      section++
    }
  }

  private fun coverBand(c: Canvas, from: Double, to: Double, alpha: Float) {
    // A pixel further than it has to, so no line of what is under it stays.
    val a = max(0.0, from - 1).toFloat()
    val b = min(model.metrics.height.toDouble(), to + 1).toFloat()
    if (b <= a + 2) return
    fill.color = colors.surface
    fill.alpha = (255 * alpha).toInt()
    c.drawRect(0f, a, model.metrics.width.toFloat(), b, fill)
  }

  /** The lines between the photos of a few rows. */
  private fun coverGaps(c: Canvas, ox: Float, y0: Double, r0: Int, r1: Int, a: Int, b: Int, step: Float, size: Float, alpha: Float) {
    val n = ((b - a + 1) * (r1 - r0 + 2)) * 4
    if (lines.size < n) lines = FloatArray(n * 2)
    val gap = step - size
    if (gap <= 0f) return
    var k = 0
    for (column in a..b) {
      val x = ox + column * step
      lines[k++] = x + size + gap / 2
      lines[k++] = (y0 + r0 * step.toDouble()).toFloat()
      lines[k++] = x + size + gap / 2
      lines[k++] = (y0 + (r1 + 1) * step.toDouble()).toFloat()
      for (row in r0..r1) {
        val y = (y0 + row * step.toDouble()).toFloat() + size + gap / 2
        lines[k++] = x
        lines[k++] = y
        lines[k++] = x + size
        lines[k++] = y
      }
    }
    gapPaint.color = colors.surface
    gapPaint.alpha = (255 * alpha).toInt()
    gapPaint.strokeWidth = gap + 1.5f
    c.drawLines(lines, 0, k, gapPaint)
  }

  private fun drawMovingCell(
    c: Canvas, pictures: GridPictures, snapshot: IndexSnapshot, position: Int, x: Float, y: Float, size: Float, tall: Float, r: Float, tier: TileTier,
    alpha: Float, whole: Boolean, now: Long,
  ) {
    if (from.size == 0) return drawCell(c, pictures, snapshot, position, x, y, size, tall, r, tier, alpha, whole, now)
    val p = reflow.value
    val at = from.find(snapshot.keyHigh(position), snapshot.keyLow(position))
    if (at < 0) return drawCell(c, pictures, snapshot, position, x, y, size, tall, r, tier, alpha * p.coerceIn(0f, 1f), whole, now)
    val fromX = from.x(at)
    val fromY = from.y(at) - scrolledSinceChange()
    // A photo that changes rows fades across instead of flying the width of the screen.
    if (abs(fromY - y) > .5f && abs(fromX - x) > size * 1.6f) {
      return drawCell(c, pictures, snapshot, position, x, y, size, tall, r, tier, alpha * ((p - .5f) * 2).coerceIn(0f, 1f), whole, now)
    }
    drawCell(c, pictures, snapshot, position, fromX + (x - fromX) * p, fromY + (y - fromY) * p, size, tall, r, tier, alpha, whole, now)
  }

  /** Where the photo at [position] of the main grid is drawn now, moving or not. */
  internal fun drawnTop(position: Int): Float {
    val snapshot = model.snapshot!!
    val y = (model.layout().top(position) - model.scroll).toFloat()
    val at = from.find(snapshot.keyHigh(position), snapshot.keyLow(position))
    if (from.size == 0 || at < 0) return y
    val fromY = from.y(at) - scrolledSinceChange()
    return fromY + (y - fromY) * reflow.value
  }

  /**
   * How far the list went since it changed. Where a photo was is where it was on the screen then: what the list scrolled since, in a
   * fling above all, moves it as it moves the others, or it would be held where it was while the rest went on.
   */
  private fun scrolledSinceChange(): Float = (model.scroll - changedAt).toFloat()

  /** The scroll when the list last changed, as the model had it with the next list. */
  private var changedAt = 0.0

  /** Whole pictures are asked for as one a row wants them, also while three a row stretches to it. */
  private fun tierOf(grid: DrawnGrid): TileTier = tierOf(if (grid.whole) model.layout(0).cell else grid.layout.cell)

  /** A photo in a cell [size] wide and [tall] high; [whole]: its whole picture, at its own shape, fills it. */
  private fun drawCell(
    c: Canvas, pictures: GridPictures, snapshot: IndexSnapshot, position: Int, x0: Float, y0: Float, size0: Float, tall0: Float, r0: Float, tier: TileTier,
    alpha: Float, whole: Boolean, now: Long,
  ) {
    if (alpha < .004f || y0 > model.metrics.height || y0 + tall0 < 0) return
    val high = snapshot.keyHigh(position)
    val low = snapshot.keyLow(position)
    if (isHidden(high, low)) return
    var x = x0
    var y = y0
    var size = size0
    var tall = tall0
    var r = r0
    val select = selected(snapshot, position, now)
    val solid = select.coerceIn(0f, 1f)
    if (solid > 0f) {
      fill.color = colors.accent
      fill.alpha = (60 * alpha * solid).toInt()
      c.drawRect(x, y, x + size, y + tall, fill)
    }
    var shrink = select * .16f
    if (position == pressDrawn) shrink += press.value * .05f
    if (shrink != 0f) {
      val d = size * shrink / 2
      x += d
      y += d
      size -= d * 2
      tall -= d * 2
      r += solid * min(14 * dp, size * .16f)
    }
    val tiles = if (whole) pictures.wholes else pictures.tiles
    val square = if (whole) pictures.tiles.best(snapshot, position) else null
    val top = tiles.tile(snapshot, position, tier) ?: tiles.best(snapshot, position) ?: square
    val fade = if (top == null) 0f else ((now - top.born) / millis(Duration.Quick).toFloat()).coerceIn(0f, 1f)
    if (fade < 1f) {
      val blur = tiles.tile(snapshot, position, TileTier.Blur)
      when {
        square?.drawer != null && square !== top -> drawTile(c, square.drawer as TilePaint, x, y, size, tall, r, alpha)
        size == tall && drawSeed(c, pictures.pages, position, x, y, size, r, alpha, now) -> Unit
        blur?.drawer != null && blur !== top -> drawTile(c, blur.drawer as TilePaint, x, y, size, tall, r, alpha)
        else -> drawColor(c, snapshot.colors[position], x, y, size, tall, r, alpha)
      }
    }
    val drawer = top?.drawer as TilePaint?
    if (drawer != null) drawTile(c, drawer, x, y, size, tall, r, alpha * fade)
    if (size0 > MARKS_FROM * dp && alpha > .05f) drawMarks(c, snapshot.flags[position], high, low, x, y, size, tall, alpha, now)
    if (solid > 0f && size > 30 * dp) drawCheck(c, if (model.metrics.rtl) x + size - 11 * dp else x + 11 * dp, y + 11 * dp, 11 * dp * select, alpha * solid)
  }

  private fun isHidden(high: Long, low: Long): Boolean {
    val row = hidden ?: return false
    return row.low == low && row.high == high
  }

  private fun drawColor(c: Canvas, color: Int, x: Float, y: Float, size: Float, tall: Float, r: Float, alpha: Float) {
    fill.color = if (color == 0) colors.unknown else color
    fill.alpha = (255 * alpha).toInt()
    if (r > .5f) c.drawRoundRect(x, y, x + size, y + tall, r, r, fill) else c.drawRect(x, y, x + size, y + tall, fill)
  }

  /** The picture filling a frame [size] wide and [tall] high, around its middle: of a square cell its middle square. */
  private fun drawTile(c: Canvas, tile: TilePaint, x: Float, y: Float, size: Float, tall: Float, r: Float, alpha: Float) {
    val k = max(size / tile.width, tall / tile.height)
    val w = size / 2 / k
    val h = tall / 2 / k
    tile.paint.alpha = (255 * alpha).toInt()
    c.withTranslation(x + size / 2, y + tall / 2) {
      scale(k, k)
      if (r > .5f) drawRoundRect(-w, -h, w, h, r / k, r / k, tile.paint) else drawRect(-w, -h, w, h, tile.paint)
    }
  }

  private fun drawCheck(c: Canvas, cx: Float, cy: Float, r: Float, alpha: Float) {
    fill.color = colors.accent
    fill.alpha = (255 * alpha).toInt()
    c.drawCircle(cx, cy, r, fill)
    val bitmap = checkMark ?: checkMark().also { checkMark = it }
    glyphPaint.alpha = (255 * alpha).toInt()
    val half = bitmap.width / 2f * min(1.2f, r / (11 * dp))
    rect.set(cx - half, cy - half, cx + half, cy + half)
    c.drawBitmap(bitmap, null, rect, glyphPaint)
  }

  private var checkMark: Bitmap? = null

  /** A picture like every other: a path takes the GPU a program of its own, in the frame that selects. */
  private fun checkMark(): Bitmap {
    val side = (22 * dp).toInt()
    val bitmap = createBitmap(side, side)
    val mid = side / 2f
    Canvas(bitmap).drawPath(
      Path().apply {
        moveTo(mid - 4.6f * dp, mid + .2f * dp)
        lineTo(mid - 1.2f * dp, mid + 3.6f * dp)
        lineTo(mid + 5 * dp, mid - 3.2f * dp)
      },
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.2f * dp
        color = colors.onAccent
      },
    )
    return bitmap
  }

  // ---- marks

  private var glyphs: Glyphs? = null

  private fun glyphs(): Glyphs = glyphs ?: Glyphs.of(17 * dp * min(1.25f, textScale), dp).also { glyphs = it }

  private fun drawGlyph(c: Canvas, glyphs: Glyphs, bitmap: Bitmap, x: Float, y: Float, alpha: Float, scale: Float = 1f) {
    glyphPaint.alpha = (255 * alpha).toInt()
    val side = bitmap.width * scale
    if (scale == 1f) return c.drawBitmap(bitmap, x - glyphs.inset, y - glyphs.inset, glyphPaint)
    val mid = glyphs.size / 2
    rect.set(x + mid - side / 2, y + mid - side / 2, x + mid + side / 2, y + mid + side / 2)
    c.drawBitmap(bitmap, null, rect, glyphPaint)
  }

  /** The end a mark of [width] is put at, [used] already taken. Mirrored with the page. */
  private fun end(x: Float, size: Float, used: Float, width: Float) = if (model.metrics.rtl) x + used else x + size - used - width

  private fun drawMarks(c: Canvas, flags: Int, high: Long, low: Long, x: Float, y: Float, size: Float, tall: Float, alpha: Float, now: Long) {
    val facts = facts?.get(high, low)
    val kind = Marks.kind(flags, facts?.isAnimated == true, rules)
    val upload = uploads.state(high, low)
    val storage = Marks.storage(flags, upload, rules)
    val favorite = Marks.favorite(flags, rules)
    val aiStar = Marks.aiStar(flags)
    val hasSpaces = rules.spaces && facts != null && facts.spaces > 0
    if (kind == KindMark.None && storage == StorageMark.None && !favorite && !aiStar && !hasSpaces) return
    val glyphs = glyphs()
    val side = glyphs.size
    val margin = 6 * dp
    val upper = y + margin
    val lower = y + tall - margin - side
    if (kind != KindMark.None) {
      val bitmap = when (kind) {
        KindMark.Video -> glyphs.play
        KindMark.Stack -> glyphs.stack
        KindMark.Motion -> glyphs.motion
        else -> glyphs.animated
      }
      drawGlyph(c, glyphs, bitmap, end(x, size, margin, side), upper, alpha)
      val text = if (kind == KindMark.Video) facts?.duration else if (kind == KindMark.Stack) facts?.stack else null
      val layer = if (text == null) null else markTexts[drawing][text]
      if (layer != null && layer.width + side + margin * 3 < size) {
        layer.paint(c, end(x, size, margin + side + 3 * dp, layer.width), upper + side / 2 - markMiddle, alpha)
      }
    }
    var start = margin
    fun begin(): Float = if (model.metrics.rtl) x + size - start - side else x + start
    if (favorite) {
      drawGlyph(c, glyphs, glyphs.heart, begin(), lower, alpha)
      start += side + 3 * dp
    }
    if (aiStar) drawGlyph(c, glyphs, glyphs.aiStar, begin(), lower, alpha)
    var used = margin
    when (storage) {
      StorageMark.None -> Unit
      StorageMark.OnDeviceOnly -> drawGlyph(c, glyphs, glyphs.notBackedUp, end(x, size, used, side), lower, alpha)
      StorageMark.Waiting -> drawGlyph(c, glyphs, glyphs.waiting, end(x, size, used, side), lower, alpha)
      StorageMark.Failed -> drawGlyph(c, glyphs, glyphs.failed, end(x, size, used, side), lower, alpha)
      StorageMark.Uploading -> {
        val cx = end(x, size, used, side) + side / 2
        val cy = lower + side / 2
        stroke.strokeWidth = 2.4f * dp
        stroke.color = Color.WHITE
        stroke.alpha = (100 * alpha).toInt()
        c.drawCircle(cx, cy, side * .42f, stroke)
        stroke.alpha = (255 * alpha).toInt()
        c.drawArc(cx - side * .42f, cy - side * .42f, cx + side * .42f, cy + side * .42f, -90f, 360 * upload.coerceIn(0f, 1f), false, stroke)
      }
      StorageMark.Done -> {
        // The tick pops once, and the mark goes away.
        val t = donePhase(high, low, now)
        if (t < 1f) {
          isAnimating = true
          val pop = if (policy.reduced) 1f else 1 + .5f * exp(-t * 14) * cos(t * 26)
          drawGlyph(c, glyphs, glyphs.done, end(x, size, used, side), lower, alpha * ((1 - t) * 3).coerceIn(0f, 1f), pop)
        }
      }
    }
    if (storage != StorageMark.None) used += side + 4 * dp
    if (hasSpaces) drawSpaces(c, facts, x, size, used, lower + side / 2, alpha)
  }

  /** One dot in the color of the space, or white with how many. */
  private fun drawSpaces(c: Canvas, facts: TileFacts, x: Float, size: Float, used: Float, cy: Float, alpha: Float) {
    val r = 5.5f * dp
    val cx = end(x, size, used, r * 2) + r
    fill.color = Color.WHITE
    fill.alpha = (235 * alpha).toInt()
    c.drawCircle(cx, cy, r, fill)
    fill.color = if (facts.spaces == 1) facts.spaceColor else Color.GRAY
    fill.alpha = (255 * alpha).toInt()
    c.drawCircle(cx, cy, r - 1.5f * dp, fill)
    // Where a tile is narrow the number would run into what else it says.
    val text = facts.spaceText ?: return
    if (size < COUNT_FROM * dp) return
    val layer = markTexts[drawing][text] ?: return
    layer.paint(c, end(x, size, used + r * 2 + 3 * dp, layer.width), cy - markMiddle, alpha)
  }

  /** Which of the drawn grids it is at: each has the texts on its tiles itself, because it fades by itself. */
  private var drawing = 0
  private val markTexts = Array(GRIDS) { HashMap<String, TextLayer>() }
  private val markMiddle = (markText.ascent() + markText.descent()) / 2

  private fun prepareMarks(facts: TileFacts) {
    facts.duration?.let(::prepareMark)
    facts.stack?.let(::prepareMark)
    facts.spaceText?.let(::prepareMark)
  }

  private fun prepareMark(text: String) {
    val texts = markTexts[drawing]
    val layer = texts[text] ?: TextLayer(markText, text).also {
      if (texts.size >= TEXTS) texts.clear()
      texts[text] = it
    }
    layer.prepare(Color.WHITE)
  }

  // ---- dense levels

  private fun drawPages(c: Canvas, pages: Pages<Bitmap>, snapshot: IndexSnapshot, grid: DrawnGrid, section: Int, r0: Int, r1: Int, y0: Double, now: Long) {
    val layout = grid.layout
    val geometry = geometry(grid.level)
    val scale = grid.scale
    val rows = geometry.rowsPerPage
    val width = model.metrics.width.toFloat()
    for (block in r0 / rows..r1 / rows) {
      val page = pages.peek(geometry, firstOf(layout, geometry, section, block)) ?: continue
      // Whole pixels at rest, so the picture is copied and not resampled.
      val exact = y0 + block * rows * layout.pitch.toDouble() * scale
      val y = if (scale == 1f) Math.round(exact).toFloat() else exact.toFloat()
      val t = if (page.shown == null) 0f else GridModel.smooth(((now - page.born) / Pages.FADE.toFloat()).coerceIn(0f, 1f))
      val span = layout.cols * layout.pitch * scale
      val isWide = model.isZooming || !grid.isMain
      for (k in floor(-grid.originX / span).toInt()..floor((width - grid.originX - .5f) / span).toInt()) {
        if (k != 0 && !isWide) continue
        val x = grid.originX + k * span
        // Past the edges each row simply continues: the page again, one row up or down.
        val shifted = if (k == 0) y else y + (if (layout.rtl) k else -k) * layout.pitch * scale
        val save = if (k == 0) 0 else c.save()
        if (k != 0) c.clipRect(0f, y0.toFloat(), width, (y0 + layout.rows(section) * layout.pitch.toDouble() * scale).toFloat())
        drawPage(c, page, x, shifted, scale, grid.alpha, t)
        if (k != 0) c.restoreToCount(save)
      }
      if (selection.size > 0 || selectedAt.size > 0 || hidden != null) drawMarkedOn(c, snapshot, page, grid, section, block, y, now)
    }
  }

  private fun drawPage(c: Canvas, page: Page<Bitmap>, x: Float, y: Float, scale: Float, alpha: Float, t: Float) {
    if (t < 1f) {
      val before = page.before
      if (before != null) {
        drawPicture(c, before, x, y, scale, alpha)
      } else {
        val geometry = page.geometry
        tinyPaint.alpha = (255 * alpha).toInt()
        // Where photos touch, as tall as the page's picture will be: no line under it before that comes.
        val high = if (geometry.isTouching) page.height.toFloat() else page.rows * geometry.pitch
        rect.set(x, y, x + geometry.cols * geometry.pitch * scale, y + high * scale)
        c.drawBitmap(page.tiny, null, rect, tinyPaint)
        drawGaps(c, page, x, y, scale, alpha)
      }
    }
    page.shown?.let {
      drawPicture(c, it, x, y, scale, alpha * t)
      page.drawn = it
    }
  }

  /** Cuts the same gaps into the colors that the photos have, so nothing shifts when they arrive. */
  private fun drawGaps(c: Canvas, page: Page<Bitmap>, ox: Float, y: Float, scale: Float, alpha: Float) {
    val geometry = page.geometry
    // A line of no width would still be drawn, a pixel wide.
    if (geometry.isTouching) return
    val n = (geometry.cols - 1 + page.rows) * 4
    if (lines.size < n) lines = FloatArray(n * 2)
    val w = geometry.cols * geometry.pitch * scale
    val h = page.rows * geometry.pitch * scale
    val mid = (geometry.cell + geometry.pitch) / 2
    var k = 0
    for (column in 0 until geometry.cols - 1) {
      val x = ox + (column * geometry.pitch + mid) * scale
      lines[k++] = x
      lines[k++] = y
      lines[k++] = x
      lines[k++] = y + h
    }
    for (row in 0 until page.rows) {
      val at = y + (row * geometry.pitch + mid) * scale
      lines[k++] = ox
      lines[k++] = at
      lines[k++] = ox + w
      lines[k++] = at
    }
    gapPaint.color = colors.surface
    gapPaint.alpha = (255 * alpha).toInt()
    gapPaint.strokeWidth = (geometry.pitch - geometry.cell) * scale
    c.drawLines(lines, 0, n, gapPaint)
  }

  private fun drawPicture(c: Canvas, bitmap: Bitmap, x: Float, y: Float, scale: Float, alpha: Float) {
    pagePaint.alpha = (255 * alpha).toInt()
    if (scale == 1f) return c.drawBitmap(bitmap, x, y, pagePaint)
    rect.set(x, y, x + bitmap.width * scale, y + bitmap.height * scale)
    c.drawBitmap(bitmap, null, rect, pagePaint)
  }

  /** Selected cells, and the one open in the viewer, over their page. */
  private fun drawMarkedOn(c: Canvas, snapshot: IndexSnapshot, page: Page<Bitmap>, grid: DrawnGrid, section: Int, block: Int, y: Float, now: Long) {
    val layout = grid.layout
    val geometry = geometry(grid.level)
    val first = firstOf(layout, geometry, section, block)
    for (position in max(layout.starts[section], first) until min(first + geometry.slotsPerPage, layout.end(section))) {
      val high = snapshot.keyHigh(position)
      val low = snapshot.keyLow(position)
      val select = selected(snapshot, position, now)
      val isHidden = isHidden(high, low)
      if (select <= 0f && !isHidden) continue
      val slot = position - first
      val px = geometry.left(slot)
      val py = geometry.top(slot)
      drawMarked(c, page, snapshot.colors[position], grid.originX + px * grid.scale, y + py * grid.scale, layout.cell * grid.scale, px, py, grid.alpha, select.coerceIn(0f, 1f), isHidden)
    }
  }

  private fun drawMarked(c: Canvas, page: Page<Bitmap>, color: Int, x: Float, y: Float, size: Float, px: Float, py: Float, alpha: Float, select: Float, isHidden: Boolean) {
    fill.color = colors.surface
    fill.alpha = (255 * alpha).toInt()
    c.drawRect(x, y, x + size, y + size, fill)
    if (isHidden) return
    fill.color = colors.accent
    fill.alpha = (110 * alpha * select).toInt()
    c.drawRect(x, y, x + size, y + size, fill)
    val d = size * .1f * select
    rect.set(x + d, y + d, x + size - d, y + size - d)
    val shown = page.shown
    if (shown != null) {
      source.set(px.roundToInt(), py.roundToInt(), (px + page.geometry.cell).roundToInt(), (py + page.geometry.cell).roundToInt())
      pagePaint.alpha = (255 * alpha).toInt()
      c.drawBitmap(shown, source, rect, pagePaint)
    } else {
      fill.color = if (color == 0) colors.unknown else color
      c.drawRect(rect, fill)
    }
    if (select > 0f && size > 14 * dp) {
      fill.color = colors.accent
      c.drawCircle(x + size * .22f, y + size * .22f, size * .16f * select, fill)
    }
  }

  private fun drawGhosts(c: Canvas, now: Long) {
    if (ghosts.isEmpty()) return
    val t = if (ghostsFade == 0L) 0f else (now - ghostsFade) / millis(Duration.PageFade).toFloat()
    if (t >= 1f) return
    val scrolled = scrolledSinceChange()
    for (i in ghosts.indices) ghosts[i].page.shown?.let { drawPicture(c, it, 0f, ghosts[i].y - scrolled, 1f, 1 - t) }
  }

  private fun drawCursor(c: Canvas) {
    if (cursor !in 0 until model.size) return
    val layout = model.layout()
    val x = layout.left(cursor)
    val y = (layout.top(cursor) - model.scroll).toFloat()
    stroke.color = colors.accent
    stroke.alpha = 255
    stroke.strokeWidth = 3 * dp
    val r = max(2 * dp, radius(layout.cell))
    c.drawRoundRect(x + 1.5f * dp, y + 1.5f * dp, x + layout.cell - 1.5f * dp, y + layout.cell - 1.5f * dp, r, r, stroke)
  }

  // ---- the first content: one diagonal wave

  private var waveAt = 0L
  private var waveShader: LinearGradient? = null
  private val wavePaint = Paint()

  fun wave(now: Long) {
    waveAt = now
  }

  private fun drawWave(c: Canvas, now: Long) {
    if (waveAt == 0L) return
    val t = (now - waveAt) / millis(Duration.Wave).toFloat()
    val width = model.metrics.width.toFloat()
    val height = model.metrics.height.toFloat()
    if (t >= 1f) {
      waveAt = 0L
      return
    }
    val top = max(0f, model.headEnd)
    if (policy.reduced) {
      fill.color = colors.surface
      fill.alpha = (255 * (1 - t)).toInt()
      c.drawRect(0f, top, width, height, fill)
      return
    }
    val band = height * .45f
    val shader = waveShader ?: LinearGradient(
      0f, 0f, if (model.metrics.rtl) -band * .5f else band * .5f, band, colors.placeholder and 0xFFFFFF, colors.placeholder, Shader.TileMode.CLAMP,
    ).also {
      waveShader = it
      wavePaint.shader = it
    }
    val e = t * t * (3 - 2 * t)
    val dx = if (model.metrics.rtl) width else 0f
    val dy = -band + (height + width * .5f + band) * 1.05f * e - width * .1f * (1 - e)
    if (wavePaint.shader !== shader) wavePaint.shader = shader
    // The canvas moves and not the shader, which would be made anew for every frame.
    c.withTranslation(dx, dy) { drawRect(-dx, top - dy, width - dx, height - dy, wavePaint) }
    val layout = model.layout()
    // The gaps stay where they are, so what was the skeleton becomes the photos.
    if (model.settled < Levels.PAGED && layout.arrangement != Arrangement.Headings) {
      val step = layout.pitch
      val r1 = ceil((height - top) / step).toInt()
      val y0 = layout.first - model.scroll
      if (y0 >= 0) coverGaps(c, 0f, y0, 0, r1, 0, layout.cols - 1, step, layout.cell, 1f)
    }
  }

  /** The same cells before there are photos. */
  fun paintSkeleton(c: Canvas) {
    val metrics = model.metrics
    if (metrics.width == 0) return
    val level = model.settled
    val cols = Levels.columns(level, metrics.width, dp)
    val gap = Levels.gap(level, dp)
    val cell = (metrics.width - gap * (cols - 1)) / cols
    val r = radius(cell)
    fill.color = colors.placeholder
    var y = metrics.topInset + metrics.head
    while (y < metrics.height) {
      for (column in 0 until cols) {
        val x = column * (cell + gap)
        c.drawRoundRect(x, y, x + cell, y + cell, r, r, fill)
      }
      y += cell + gap
    }
  }

  // ---- headings

  private class Title(val layout: GridLayout, val text: TextLayer, val sub: TextLayer)

  private val titles = SparseArray<Title>()
  /** A day of this year is headed without its year: read as headings are drawn, as the grid may stay open into the next one. */
  private var thisYear = 0

  private fun headings(grid: DrawnGrid, snapshot: IndexSnapshot) {
    val layout = grid.layout
    if (layout.arrangement != Arrangement.Headings) return
    val words = words ?: return
    val year = LocalDate.now().year
    if (year != thisYear) {
      thisYear = year
      titles.clear()
    }
    var section = layout.sectionAt(-grid.originY)
    while (section < layout.sections && layout.tops[section] < model.metrics.height - grid.originY) {
      val start = layout.starts[section]
      var title = titles[start]
      if (title?.layout !== layout) title = titleOf(snapshot, layout, section, words).also { titles.put(start, it) }
      title.text.prepare(colors.ink)
      title.sub.prepare(colors.ink)
      section++
    }
  }

  private fun titleOf(snapshot: IndexSnapshot, layout: GridLayout, section: Int, words: DateWords): Title {
    val start = layout.starts[section]
    val date = LocalDate.ofEpochDay(snapshot.days[start].toLong())
    val count = words.count(layout.end(section) - start)
    val (text, sub) = when (layout.period) {
      Period.Day -> words.heading(date, thisYear) to ""
      Period.Month -> words.monthAndYear(date) to count
      Period.Year -> words.year(date) to count
    }
    val size = (if (layout.period == Period.Day) 18f else 26f) * dp * smaller(layout) * textScale
    if (headingText.textSize != size) headingText = heading(bold, size)
    return Title(layout, TextLayer(headingText, text), TextLayer(subText, sub))
  }

  /** Text of one size and weight. Not changed afterwards: layers draw with it. */
  private fun heading(face: Typeface, size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = face
    textSize = size
  }

  private var headingText = heading(bold, 18 * dp)
  private val subText = heading(medium, 13 * dp * textScale)

  /** Where days are shown small their headings are. */
  private fun smaller(layout: GridLayout) = if (layout.period == Period.Day) (layout.header / (58 * dp * textScale)).coerceIn(.68f, 1f) else 1f

  /** The circle that selects a section. Its middle, from the trailing edge. */
  val sectionCheckInset: Float get() = 28 * dp

  private fun drawHeadings(c: Canvas, snapshot: IndexSnapshot, grid: DrawnGrid, low: Double, high: Double) {
    val layout = grid.layout
    var section = layout.sectionAt(low)
    while (section < layout.sections && layout.tops[section] < high) {
      var y = (grid.originY + layout.tops[section]).toFloat()
      if (headFrom.isNotEmpty()) {
        val old = headFrom[periodOf(snapshot.days[layout.starts[section]], layout.period)]
        if (old != null) (old - scrolledSinceChange()).let { y = it + (y - it) * reflow.value }
      }
      titles[layout.starts[section]]?.let { drawHeading(c, snapshot, layout, section, it, y, GridModel.smooth(dateAlpha)) }
      section++
    }
  }

  private fun drawHeading(c: Canvas, snapshot: IndexSnapshot, layout: GridLayout, section: Int, title: Title, y: Float, alpha: Float) {
    val width = model.metrics.width
    val base = y + layout.header - 14 * dp * smaller(layout)
    val w = title.text.width
    val start = 16 * dp
    title.text.paint(c, if (layout.rtl) width - start - w else start, base, alpha)
    val isSelecting = selection.size > 0
    val sw = title.sub.width
    val room = if (isSelecting) 52 * dp else 8 * dp
    if (26 * dp + w + sw < width - room) title.sub.paint(c, if (layout.rtl) width - 26 * dp - w - sw else 26 * dp + w, base, alpha * .59f)
    if (!isSelecting) return
    val cx = if (layout.rtl) sectionCheckInset else width - sectionCheckInset
    val cy = base - 6 * dp
    if (isAllSelected(snapshot, layout.starts[section], layout.end(section))) {
      drawCheck(c, cx, cy, 11 * dp, alpha)
    } else {
      stroke.color = colors.ink
      stroke.alpha = (90 * alpha).toInt()
      stroke.strokeWidth = 1.8f * dp
      c.drawCircle(cx, cy, 10.2f * dp, stroke)
    }
  }

  fun isAllSelected(snapshot: IndexSnapshot, first: Int, until: Int): Boolean {
    if (selection.size < until - first) return false
    for (i in first until until) if (!selection.contains(snapshot, i)) return false
    return true
  }

  // ---- chips: the months of a flow

  /** A date on the photos: which mark it is for, the row it starts in, and its text. */
  inner class Chip internal constructor(val mark: Int, val row: Int, private val day: Int, private val period: Period) {
    // Only of those that are seen: a list that changes has all of its chips made anew.
    private val texts by lazy(LazyThreadSafetyMode.NONE) { chipTexts(day, period) }
    internal val text: TextLayer get() = texts.text
    internal val year: TextLayer get() = texts.year
    val width: Float get() = text.width + year.width + 18 * dp
  }

  private class ChipTexts(val text: TextLayer, val year: TextLayer)

  /** By month, or by year below zero. */
  private val chipTexts = HashMap<Int, ChipTexts>()

  private fun chipTexts(day: Int, period: Period): ChipTexts {
    val at = periodOf(day, period)
    return chipTexts.getOrPut(if (period == Period.Year) -1 - at else at) {
      val date = LocalDate.ofEpochDay(day.toLong())
      val year = words?.year(date).orEmpty()
      if (period == Period.Year) ChipTexts(TextLayer(chipText, year), TextLayer(chipYear))
      else ChipTexts(TextLayer(chipText, words?.shortMonth(date).orEmpty()), TextLayer(chipYear, " $year"))
    }
  }

  private val chips = HashMap<GridLayout, List<Chip>>()
  private val chipSize get() = 15 * sp

  val chipHeight: Float get() = max(27 * dp, 16 * sp + 13 * dp)

  fun chipLeft(chip: Chip): Float = if (model.metrics.rtl) model.metrics.width - 14 * dp - chip.width else 14 * dp

  /**
   * The months of a flow. They stand in a column, so one per row: of months that start in one row the first, in reading order, so
   * that the chip names the photos it stands on (the last one named rows that began with other months). Where the
   * rows are too low for the chips, the earlier one stays.
   */
  fun chips(layout: GridLayout, snapshot: IndexSnapshot): List<Chip> {
    if (!layout.isFlow || layout.period == Period.Day) return emptyList()
    chips[layout]?.let { return it }
    if (words == null) return emptyList()
    if (chips.size > 12) chips.clear()
    val out = ArrayList<Chip>()
    val room = chipHeight + 3 * dp
    var end = Double.NEGATIVE_INFINITY
    for (k in layout.marks.indices) {
      val position = layout.marks[k]
      val row = layout.slot(position) / layout.cols
      if (k > 0 && layout.slot(layout.marks[k - 1]) / layout.cols == row) continue
      val y = row * layout.pitch.toDouble()
      if (y < end) continue
      end = y + room
      out += Chip(k, row, snapshot.days[position], layout.period)
    }
    chips[layout] = out
    return out
  }

  private fun drawChips(c: Canvas, grid: DrawnGrid) {
    val layout = grid.layout
    val chips = chips[layout] ?: return
    val alpha = GridModel.smooth(dateAlpha) * (if (reflow.isMoving) reflow.value.coerceIn(0f, 1f) else 1f)
    val high = chipHeight
    for (k in firstShownChip(layout, chips) until chips.size) {
      val chip = chips[k]
      if (chipMiddle(layout, chip) > model.metrics.height + high) break
      val mid = chipMiddle(layout, chips, k)
      val alpha = alpha * chipAlpha(layout, chips, k)
      if (alpha <= 0f) continue
      val x = chipLeft(chip)
      rect.set(x, mid - high / 2, x + chip.width, mid + high / 2)
      fill.color = colors.chip
      fill.alpha = (240 * alpha).toInt()
      c.drawRoundRect(rect, 9 * dp, 9 * dp, fill)
      stroke.strokeWidth = .5f * dp
      stroke.color = colors.ink
      stroke.alpha = (41 * alpha).toInt()
      c.drawRoundRect(rect, 9 * dp, 9 * dp, stroke)
      val base = mid - chipMiddle
      val monthFirst = !layout.rtl
      chip.text.paint(c, if (monthFirst) x + 9 * dp else x + chip.width - 9 * dp - chip.text.width, base, alpha)
      chip.year.paint(c, if (monthFirst) x + 9 * dp + chip.text.width else x + 9 * dp, base, alpha)
    }
  }

  private val chipText = heading(semibold, chipSize)
  private val chipYear = heading(regular, chipSize)
  private val chipMiddle = (chipText.ascent() + chipText.descent()) / 2

  /** Rows grow with the index, so the first on screen is found at once. */
  private fun firstChip(layout: GridLayout, chips: List<Chip>): Int {
    var from = 0
    var to = chips.size
    val topRow = (model.scroll - layout.first - chipHeight) / layout.pitch - 1
    while (from < to) {
      val at = (from + to) / 2
      if (chips[at].row < topRow) from = at + 1 else to = at
    }
    return from
  }

  private fun prepareChips(layout: GridLayout, snapshot: IndexSnapshot) {
    val chips = chips(layout, snapshot)
    for (k in firstShownChip(layout, chips) until chips.size) {
      val chip = chips[k]
      if (chipMiddle(layout, chip) > model.metrics.height + chipHeight) break
      chip.text.prepare(colors.ink)
      chip.year.prepare(colors.chipMuted)
    }
  }

  fun chipMiddle(layout: GridLayout, chip: Chip): Float = (layout.first + chip.row * layout.pitch.toDouble() + layout.cell / 2 - model.scroll).toFloat()

  /** Where chips stand while what they are for goes by under the header: their tops, in the view. */
  private val chipLine: Float get() = model.metrics.photosFrom + STICK_GAP * dp

  /**
   * The middle of a chip where it is drawn. The chip of what goes by stays under the header until the next one meets it and pushes
   * it up, as in the system's Photos (iOS `LevelLayer.stick`).
   */
  fun chipMiddle(layout: GridLayout, chips: List<Chip>, k: Int): Float {
    val high = chipHeight
    val own = chipMiddle(layout, chips[k]) - high / 2
    var top = max(own, chipLine)
    if (k + 1 < chips.size) top = min(top, chipMiddle(layout, chips[k + 1]) - high / 2 - high - PUSH_GAP * dp)
    return max(own, top) + high / 2
  }

  /** Pushed up past its place, it fades out under the header instead of standing over it. */
  fun chipAlpha(layout: GridLayout, chips: List<Chip>, k: Int): Float =
    (1 - (chipLine - (chipMiddle(layout, chips, k) - chipHeight / 2)) / chipHeight).coerceIn(0f, 1f)

  /** The first chip that may be seen: the one held under the header is the one before the first in its own place. */
  fun firstShownChip(layout: GridLayout, chips: List<Chip>): Int = max(0, firstChip(layout, chips) - 1)

  companion object {
    /** How far below where the photos begin a chip is held, and how far apart two chips stay, in dp (iOS `stickGap`). */
    const val STICK_GAP = 8f
    const val PUSH_GAP = 6f

    /** Screens per second. */
    private const val FAST = 5f

    /** Finished pictures a frame takes at most. */
    /** Grids are drawn at once at most. */
    private const val GRIDS = 3

    /** Texts on tiles that are kept. */
    private const val TEXTS = 256
    private const val TAKEN_PER_FRAME = 4
    private const val PAGES_PER_FRAME = 2
    /** Whole pictures asked for ahead at three a row, each way from the middle (iOS: twelve). */
    private const val AHEAD = 12
    private const val PRESS_DELAY = 70
    const val SELECT_MS = 420L
    private const val DONE_MS = 1400f

    /** Smaller tiles have no room for a mark, in dp. */
    const val MARKS_FROM = 62

    /** Below this a tile of several spaces shows their mark alone (`_compactBelow`). */
    private const val COUNT_FROM = 90

    /** Text in the grid grows with the user's, as far as there is room beside photos. */
    fun textScale(fontScale: Float) = min(1.6f, max(1f, fontScale))
  }
}
