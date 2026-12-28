package de.opennoodle.gallery.core.model.create

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A photo to make something of: its shape is known before its picture is. A server that does not say the size gives a square. */
@Serializable
data class CreatePhoto(val id: RemoteId, val size: CollageSize = CollageSize(1.0, 1.0), val thumbHash: String? = null) {
  constructor(id: RemoteId, width: Int?, height: Int?, thumbHash: String? = null) : this(
    id,
    if (width != null && height != null && width > 0 && height > 0) CollageSize(width.toDouble(), height.toDouble()) else CollageSize(1.0, 1.0),
    thumbHash,
  )
}

/** [Plain] is the font of the app. The others are the device's. */
enum class CollageFont(val id: String) {
  Plain("plain"),
  Serif("serif"),
  Hand("hand"),
  Typed("typed"),
}

/**
 * How the page looks. [titleAt] is the middle of a title that is anywhere, in parts of the page. Without a [titleColor] it is whatever can
 * be read there. [cuts] is where the lines of a grid were moved to.
 */
@Serializable
data class CollageDesign(
  val layout: CollageLayout = CollageLayout.Grid1,
  val ratio: Double = Collage.shapes[0].second,
  val gap: Double = 14.0,
  val corners: Double = 0.0,
  val background: Int = Collage.backgrounds[0],
  val title: String = "",
  val titlePlace: CollageTitlePlace = CollageTitlePlace.Below,
  val titleAt: CollagePoint = CollagePoint(0.5, 0.82),
  val titleSize: Double = Collage.TITLE_START,
  val titleFont: CollageFont = CollageFont.Plain,
  val titleColor: Int? = null,
  val cuts: Map<String, Double> = emptyMap(),
) {
  val page: CollagePage get() = CollagePage(ratio, gap, title.isNotBlank(), titlePlace, titleSize, cuts)
}

/**
 * One collage while it is made: which photo is in which frame, and how the page looks. Every change is a new value. The web's is
 * `web/src/lib/gallery/create/collage-editor.svelte.ts`, the iPhone app's `CollageMaker.swift`.
 */
@Serializable
@ConsistentCopyVisibility
data class CollageMaker private constructor(
  val photos: List<CreatePhoto>,
  /** Ids in the order of the frames. */
  val chosen: List<RemoteId>,
  val design: CollageDesign,
  val selected: Int? = null,
  private val views: Map<RemoteId, CollageView> = emptyMap(),
) {
  val frames: List<CollageFrame> get() = Collage.frames(design.layout, chosen.size, design.page)
  val lines: List<CollageLine> get() = Collage.lines(design.layout, chosen.size, design.page)
  val canAdd: Boolean get() = chosen.size < Collage.MAX_PHOTOS
  val canRemove: Boolean get() = chosen.size > Collage.MIN_PHOTOS

  fun viewOf(id: RemoteId): CollageView = views[id] ?: CollageView.Start

  /** Everything about the page but its layout, which decides where the photos go: [withLayout]. */
  fun with(design: CollageDesign): CollageMaker = copy(design = design.copy(layout = this.design.layout))

  fun withLayout(layout: CollageLayout): CollageMaker = copy(design = design.copy(layout = layout, cuts = emptyMap())).arranged(chosen)

  fun select(index: Int): CollageMaker = copy(selected = index.takeIf { it != selected && it in chosen.indices })

  fun deselect(): CollageMaker = copy(selected = null)

  /** A tap in the strip: puts the photo in the selected frame, or else adds it to the page or takes it off. */
  fun choose(id: RemoteId): CollageMaker {
    if (photos.none { it.id == id }) return this
    val from = chosen.indexOf(id)
    val to = selected
    return when {
      to != null && from != to -> {
        val next = chosen.toMutableList()
        if (from >= 0) next[from] = next[to]
        next[to] = id
        copy(chosen = next, selected = null)
      }
      from >= 0 -> remove(from)
      canAdd -> arranged(chosen + id)
      else -> this
    }
  }

  fun remove(index: Int): CollageMaker =
    if (canRemove && index in chosen.indices) arranged(chosen.filterIndexed { other, _ -> other != index }) else this

  /** The zoom stays with the photo, not with the frame. */
  fun zoom(index: Int, zoom: Double): CollageMaker {
    val id = chosen.getOrNull(index) ?: return this
    return copy(views = views + (id to viewOf(id).copy(zoom = zoom.coerceIn(1.0, Collage.MAX_ZOOM))))
  }

  /** Moves the photo inside its frame, by units of the page. */
  fun drag(index: Int, dx: Double, dy: Double): CollageMaker {
    val id = chosen.getOrNull(index) ?: return this
    return copy(views = views + (id to Collage.drag(sizeOf(id), frames[index], viewOf(id), dx, dy)))
  }

  /** Moves a line of the grid, held where a photo beside it would get too narrow. */
  fun move(line: CollageLine, to: Double): CollageMaker {
    val at = if (abs(to - line.start) < SNAP) line.start else min(line.max, max(line.min, to))
    return copy(design = design.copy(cuts = design.cuts + (line.id to at)))
  }

  /** Puts the middle of the title at a point of the page, in parts of it. From then on it is on the photos. */
  fun moveTitle(to: CollagePoint): CollageMaker {
    fun hold(value: Double) = if (abs(value - 0.5) < SNAP) 0.5 else value.coerceIn(0.04, 0.96)
    return copy(design = design.copy(titlePlace = CollageTitlePlace.Free, titleAt = CollagePoint(hold(to.x), hold(to.y))))
  }

  private fun sizeOf(id: RemoteId) = photos.first { it.id == id }.size

  private fun arranged(ids: List<RemoteId>): CollageMaker {
    // Another number of photos has other lines.
    val design = if (ids.size == chosen.size) design else design.copy(cuts = emptyMap())
    val order = Collage.arrange(ids.map(::sizeOf), Collage.frames(design.layout, ids.size, design.page)).first
    return copy(chosen = order.map { ids[it] }, selected = null, design = design)
  }

  companion object {
    /** How near its place a moved line or title returns to it, in parts of the page. */
    private const val SNAP = 0.015

    /** Photos to choose from in one collage. */
    const val MAX_CANDIDATES = 24

    /** Photos on the page when nobody chose how many. */
    const val START_COUNT = 4

    /** Null with fewer photos than a collage has. [count] of them start out on the page; the others are there to choose from. */
    fun of(photos: List<CreatePhoto>, count: Int = Collage.MAX_PHOTOS, title: String = ""): CollageMaker? {
      val candidates = photos.distinctBy { it.id }.take(MAX_CANDIDATES)
      if (candidates.size < Collage.MIN_PHOTOS) return null
      val start = candidates.take(count.coerceIn(Collage.MIN_PHOTOS, Collage.MAX_PHOTOS))
      val design = CollageDesign(title = title)
      val (layout, order) = Collage.suggest(start.map { it.size }, design.page)
      return CollageMaker(candidates, order.map { start[it].id }, design.copy(layout = layout))
    }
  }
}
