package de.opennoodle.gallery.core.model.create

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.Serializable

/**
 * A photo to make something of: its shape is known before its picture is. A server that does not say the size gives a square. For a film
 * it can be a video, of so many [seconds].
 */
@Serializable
data class CreatePhoto(val id: RemoteId, val size: CollageSize = CollageSize(1.0, 1.0), val thumbHash: String? = null, val seconds: Double? = null) {
  constructor(id: RemoteId, width: Int?, height: Int?, thumbHash: String? = null, seconds: Double? = null) : this(
    id,
    if (width != null && height != null && width > 0 && height > 0) CollageSize(width.toDouble(), height.toDouble()) else CollageSize(1.0, 1.0),
    thumbHash,
    seconds,
  )
}

/** How the page looks. */
@Serializable
data class CollageDesign(
  val layout: CollageLayout = CollageLayout.Grid1,
  val ratio: Double = Collage.shapes[0].second,
  val gap: Double = 14.0,
  val corners: Double = 0.0,
  val background: Int = Collage.backgrounds[0],
  val title: String = "",
) {
  val page: CollagePage get() = CollagePage(ratio, gap, title.isNotBlank())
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
  val canAdd: Boolean get() = chosen.size < Collage.MAX_PHOTOS
  val canRemove: Boolean get() = chosen.size > Collage.MIN_PHOTOS

  fun viewOf(id: RemoteId): CollageView = views[id] ?: CollageView.Start

  /** Everything about the page but its layout, which decides where the photos go: [withLayout]. */
  fun with(design: CollageDesign): CollageMaker = copy(design = design.copy(layout = this.design.layout))

  fun withLayout(layout: CollageLayout): CollageMaker = copy(design = design.copy(layout = layout)).arranged(chosen)

  fun select(index: Int): CollageMaker = copy(selected = index.takeIf { it != selected && it in chosen.indices })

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

  private fun sizeOf(id: RemoteId) = photos.first { it.id == id }.size

  private fun arranged(ids: List<RemoteId>): CollageMaker {
    val order = Collage.arrange(ids.map(::sizeOf), Collage.frames(design.layout, ids.size, design.page)).first
    return copy(chosen = order.map { ids[it] }, selected = null)
  }

  companion object {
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
