package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where a page's grid stands, and how to put it back there. */
interface GridPlace {
  /** The photo at the top; null before there is one. */
  fun position(): TimelineAnchor?

  /** Puts [anchor]'s photo at the top of the next list the grid shows; its day finds the place when it is gone. */
  fun show(anchor: TimelineAnchor)

  /** The user took it elsewhere since the last [show]. */
  val wasMoved: Boolean
}

/** Where the user is in a page's photos: [anchor], and that photo, null when nothing is known of it any more. */
class PagePlace(val anchor: TimelineAnchor, val photo: AssetDetails?)

/**
 * The timelines the pages show, by page: what a page opens through [of] can be shown a
 * search in its place, and its grid ([attach]) put back where it stood when the search ends. Pages are known by the navigation's
 * ids, a tab's first page by `Page.rootOf`.
 */
class PageTimelines(private val port: TimelinePort, private val work: CoroutineScope) {
  private val open = HashMap<Int, MutableList<PageTimeline>>()
  private val grids = HashMap<Int, GridPlace>()
  private val shown = HashMap<Int, TimelineSource>()
  private val anchors = HashMap<Int, TimelineAnchor>()

  /** Where the user is in each searched page: kept from one answer to the next until they scroll. */
  private val places = HashMap<Int, PagePlace>()

  /**
   * The scope of each searched page's own photos, kept while the search is shown: a window made again closes the page's
   * timelines before the next window opens them, and its viewer finds the search by this scope meanwhile (#1474).
   */
  private val scopes = HashMap<Int, TimelineScope>()
  private val _searched = MutableStateFlow<Set<Int>>(emptySet())

  /** The pages that show a search in place of their photos. */
  val searched: StateFlow<Set<Int>> = _searched.asStateFlow()

  /** The port the page [page] opens its photos through. */
  fun of(page: Int): TimelinePort = object : TimelinePort by port {
    override fun open(scope: TimelineScope): TimelineSource? = port.open(scope)?.let { own -> register(page, own) }
  }

  private fun register(page: Int, own: TimelineSource): PageTimeline {
    lateinit var made: PageTimeline
    made = PageTimeline(own, work) { synchronized(this) { open[page]?.remove(made) } }
    synchronized(this) {
      open.getOrPut(page) { mutableListOf() } += made
      shown[page]?.let(made::show)
      if (page in shown) scopes.putIfAbsent(page, own.scope)
    }
    return made
  }

  /** The grid of [page], while it is drawn. Closing what this returns lets it go. */
  fun attach(page: Int, grid: GridPlace): AutoCloseable {
    synchronized(this) { grids[page] = grid }
    return AutoCloseable { synchronized(this) { if (grids[page] === grid) grids.remove(page) } }
  }

  /** Where [page]'s grid stands now; null while it has none. */
  fun position(page: Int): TimelineAnchor? = synchronized(this) { grids[page] }?.position()

  /**
   * Where the user is in [page], for the next answer to open there; null at the very top. One answer after another leads from the
   * same photo until they scroll, so a filter that shows another moment, or nothing, does not lose it. [anchor] as for [show].
   */
  suspend fun placeOn(page: Int, anchor: TimelineAnchor? = null): PagePlace? {
    val (at, from) = synchronized(this) {
      val grid = grids[page]
      val isSearched = page in shown
      if (isSearched && grid?.wasMoved != true) return places[page]
      ((if (isSearched) null else anchor) ?: grid?.position()) to (shown[page] ?: open[page]?.firstOrNull()?.own)
    }
    val place = at?.takeIf { it.offset != TimelineAnchor.UNDER_HEADER }?.let { PagePlace(it, from?.details(listOf(it.row))?.firstOrNull()) }
    synchronized(this) { if (place != null) places[page] = place else places.remove(page) }
    return place
  }

  /**
   * Shows [other] in place of [page]'s photos, at [at], or from its top. [anchor] is where its grid stood before, when the search
   * began in an earlier process; otherwise it is read now, the first time. Null shows the page's photos again, where they stood.
   */
  fun show(page: Int, other: TimelineSource?, anchor: TimelineAnchor? = null, at: TimelineAnchor? = null) {
    val (pages, back, grid) = synchronized(this) {
      if (other != null) {
        if (page !in anchors) (anchor ?: grids[page]?.position())?.let { anchors[page] = it }
        val first = (other.state.value as? TimelineState.Ready)?.snapshot?.takeIf { it.size > 0 }?.let { at ?: it.anchorAt(0, TimelineAnchor.UNDER_HEADER) }
        if (shown[page] !== other && first != null) grids[page]?.show(first)
        shown[page] = other
        open[page]?.firstOrNull()?.own?.scope?.let { scopes.putIfAbsent(page, it) }
      } else {
        shown.remove(page)
        scopes.remove(page)
        places.remove(page)
      }
      _searched.value = shown.keys.toSet()
      Triple(open[page].orEmpty().toList(), if (other == null) anchors.remove(page) else null, grids[page])
    }
    pages.forEach { it.show(other) }
    if (back != null) grid?.show(back)
  }

  /**
   * A port for the viewer: a page's photos, as the page shows them now. Opened from a searched page, it swipes through the search's
   * answer, which stays the page's: closing what it opens leaves the answer open.
   */
  fun viewing(): TimelinePort = object : TimelinePort by port {
    override fun open(scope: TimelineScope): TimelineSource? = shownFor(scope)?.let(::Borrowed) ?: port.open(scope)
  }

  /** The search shown on a page whose own photos are those of [scope]. */
  fun shownFor(scope: TimelineScope): TimelineSource? = synchronized(this) {
    shown.keys.firstOrNull { page -> scopes[page] == scope || open[page].orEmpty().any { it.own.scope == scope } }?.let(shown::get)
  }

  /** Another's timeline, which closing leaves open. Its photos have the file names and sizes that were synced where it has none. */
  private inner class Borrowed(private val of: TimelineSource) : TimelineSource by of {
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = withFiles(of.details(rows))
    override fun close() = Unit
  }

  /**
   * [photos] with the name and size of their files. A search's months come without either (`/timeline/bucket`), its pages without
   * the size, and the viewer's details show both. One that is not synced stays as the answer has it, and all of them keep their rows.
   */
  private suspend fun withFiles(photos: List<AssetDetails>): List<AssetDetails> {
    val synced = HashMap<RowKey, RowKey>()
    val assets = ArrayList<RemoteId>()
    for (photo in photos) {
      if (photo.name.isNotEmpty() && photo.width != null && photo.height != null) continue
      val asset = photo.ref.remote ?: continue
      synced[photo.ref.row] = port.rowOf(asset) ?: continue
      assets += asset
    }
    if (assets.isEmpty()) return photos
    val files = port.open(TimelineScope.RemoteAssets(assets))?.use { it.details(synced.values) }.orEmpty().associateBy { it.ref.row }
    return photos.map { photo -> synced[photo.ref.row]?.let(files::get)?.let(photo::withFile) ?: photo }
  }

  /** What [page]'s own photos are, as it opened them first; null while it has none open. A slideshow of what it shows plays it. */
  fun scopeOf(page: Int): TimelineScope? = synchronized(this) { open[page]?.firstOrNull()?.own?.scope }

  /** [page]'s own photos, as it opened them first, whatever is shown in their place; null while it has none open. */
  fun ownOn(page: Int): TimelineSource? = synchronized(this) { open[page]?.firstOrNull()?.own }

  /** What [page] shows in place of its photos. */
  fun shownOn(page: Int): TimelineSource? = synchronized(this) { shown[page] }
}
