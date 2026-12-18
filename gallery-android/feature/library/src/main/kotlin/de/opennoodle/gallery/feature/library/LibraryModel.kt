package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/** How many photos a list has, and its newest for a cover. [cover] is null for an empty one; [color] is its colour, 0 when not known. */
class ListSummary(val count: Int, val cover: AssetDetails?, val color: Int = 0) {
  val isEmpty: Boolean get() = count == 0

  override fun equals(other: Any?) = other is ListSummary && other.count == count && other.cover?.ref == cover?.ref &&
    other.cover?.contentVersion == cover?.contentVersion && other.color == color

  override fun hashCode() = count * 31 + (cover?.ref?.hashCode() ?: 0)

  companion object {
    val Empty = ListSummary(0, null)
  }
}

/**
 * Of one timeline, while somebody collects it: what the database says, so without the server too. Nothing while it is read; an
 * index that cannot be read is said as empty, the page says why. [TimelinePort] opens what is not shown yet as null: empty too.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun TimelinePort.summaryOf(scope: TimelineScope): Flow<ListSummary> = flow {
  val source = open(scope) ?: return@flow emit(ListSummary.Empty)
  try {
    source.state.transformLatest { state ->
      when (state) {
        TimelineState.Loading -> Unit
        is TimelineState.Failed -> emit(ListSummary.Empty)
        is TimelineState.Ready -> {
          val snapshot = state.snapshot
          if (snapshot.size == 0) emit(ListSummary.Empty)
          else emit(ListSummary(snapshot.size, source.details(listOf(snapshot.key(0))).firstOrNull(), snapshot.colors[0]))
        }
      }
    }.distinctUntilChanged().collect { emit(it) }
  } finally {
    source.close()
  }
}

/** What the Library page knows besides its slots. [isOnline]: the server answers. [trashDays]: null when the server has not said. */
data class LibraryFacts(val capabilities: Capabilities = Capabilities.Unknown, val isOnline: Boolean = false, val trashDays: Int? = null)

/**
 * The Library's own lists, the phone's albums and the pinned row. Each summary is read while somebody looks at it, and stays a few
 * seconds after, so that a page that comes back shows what it showed.
 */
class LibraryModel(
  private val scope: CoroutineScope,
  private val timelines: TimelinePort,
  private val settings: AppSettingsPort,
  facts: Flow<LibraryFacts>,
  /** The phone's albums with photos; null until they are known. */
  deviceAlbums: Flow<List<DeviceAlbum>?> = emptyFlow(),
  partners: Flow<Partners> = emptyFlow(),
  /** Who is signed in, for whose the pins are. */
  owner: Flow<String?> = flowOf(null),
) {
  private val ownerNow: StateFlow<String?> = owner.stateIn(scope, SharingStarted.Eagerly, null)

  val facts: StateFlow<LibraryFacts> = facts.stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), LibraryFacts())

  val pins: StateFlow<List<Route>> = combine(settings.state, ownerNow) { now, owner -> Pins.read(ownPins(now, owner)) }.distinctUntilChanged()
    .stateIn(scope, SharingStarted.Eagerly, Pins.read(ownPins(settings.state.value, ownerNow.value)))

  /** Those with photos, the camera first, then by name. */
  val deviceAlbums: StateFlow<List<DeviceAlbum>?> = deviceAlbums.map { albums ->
    albums?.filter { it.count > 0 }?.sortedWith(compareBy<DeviceAlbum>({ !it.isCamera }, { it.name?.lowercase() ?: "\uffff" }, { it.id.bucketId }))
  }.distinctUntilChanged().stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), null)

  val partners: StateFlow<Partners?> = partners.stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), null)

  private val summaries = HashMap<TimelineScope, StateFlow<ListSummary?>>()

  /** Main thread. */
  fun summary(of: TimelineScope): StateFlow<ListSummary?> =
    summaries.getOrPut(of) { timelines.summaryOf(of).stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), null) }

  fun summary(of: PhotoList) = summary(of.scope)

  /** A page's mosaic photos and the job that reads them. */
  private class Mosaic(val photos: StateFlow<PinPhotos?>, val job: Job)

  /** Guarded by itself: the page asks on the main thread, a change of the pins lets go on the model's. */
  private val mosaics = HashMap<TimelineScope, Mosaic>()

  /**
   * A pinned page's first photos, for its mosaic on the Collections page (#1425): read while somebody looks at it and kept a few seconds
   * after, one reader per page however often it is drawn (a widget and its lifted copy share it); once unpinned, its reader stops and its
   * photos go ([keepPhotos]).
   */
  fun pinPhotos(of: TimelineScope): StateFlow<PinPhotos?> = synchronized(mosaics) {
    mosaics.getOrPut(of) {
      val job = Job(scope.coroutineContext[Job])
      val photos = timelines.pinPhotosOf(of, PinContent.most(de.opennoodle.gallery.core.model.grid.WidgetSize.Large))
        .stateIn(CoroutineScope(scope.coroutineContext + job), SharingStarted.WhileSubscribed(KEPT_MS), null)
      Mosaic(photos, job)
    }.photos
  }

  /** Lets go of the photos and readers of pages that are neither pinned nor one of the three lists' sections (iOS `keepPhotos`). */
  private fun keepPhotos(pins: List<Route>) {
    val kept = pins.mapNotNullTo(HashSet()) { Pins.scopeOf(it) } + QUICK_SECTIONS.map { it.second.scope }
    val gone = synchronized(mosaics) {
      val gone = mosaics.filterKeys { it !in kept }
      mosaics.keys.removeAll(gone.keys)
      gone.values
    }
    gone.forEach { it.job.cancel() }
  }

  init {
    scope.launch { pins.collect(::keepPhotos) }
  }

  /** The Collections page's arrangement (`libraryLayout`, #1425) for whoever is signed in: which sections show where, and the pins placed on the page. */
  val layout: StateFlow<CollectionsLayout> = combine(settings.state, ownerNow) { now, owner -> layoutOf(now, owner, ownPinTexts(now, owner)) }
    .distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, layoutOf(settings.state.value, ownerNow.value, ownPinTexts(settings.state.value, ownerNow.value)))

  /** The places of the bar the page shows; null until the page says, which is the bar as it came. */
  private val bar = MutableStateFlow<List<Tab>?>(null)

  /** The page tells which places its bar shows: an untouched Albums or Spaces is drawn by today's rule against them ([leadShelf]). */
  fun seeBar(tabs: List<Tab>) {
    bar.value = tabs
  }

  /** The pins whose pages the page can show (texts as `libraryPins` writes them); null until the page says, which is every pin. */
  private val shownPins = MutableStateFlow<Set<String>?>(null)

  /** The page tells which pins it can show: a pin whose page is not here (a deleted album) is not drawn, as in the row, and keeps its place. */
  fun seePins(shown: Set<String>?) {
    shownPins.value = shown
  }

  /** What the page draws [layout] against: the pins, Spaces where the server has them, and the lead shelf of the bar. Read on every draw. */
  fun layoutContext(): CollectionsContext = context(ownPinTexts(settings.state.value, ownerNow.value))

  /** The same, against the bar [tabs] and the pins the page can show ([shown]; null: every one) of this draw. */
  fun layoutContext(tabs: List<Tab>, shown: Set<String>?): CollectionsContext = context(ownPinTexts(settings.state.value, ownerNow.value), tabs, shown)

  private fun context(pins: List<String>, tabs: List<Tab>? = bar.value, shown: Set<String>? = shownPins.value): CollectionsContext {
    val capabilities = facts.value.capabilities
    val bar = tabs ?: Tab.shown(capabilities)
    return CollectionsContext(
      pins, CollectionsContext.hasSpaces(capabilities), CollectionsContext.leadShelfOnly(bar, capabilities),
      pinShown = { shown == null || it in shown },
    )
  }

  /** Keeps [next] as `libraryLayout`, this account's (the page's editor saves through this). Nothing is written while it is what is stored. */
  fun setLayout(next: CollectionsLayout) {
    val owner = ownerNow.value
    settings.change { now ->
      if (next.toStore == now.layoutOf(owner)) now else now.copy(libraryLayout = next.toStore, libraryLayoutOf = owner)
    }
  }

  /** The untouched page (Reset): every pin back in the Pinned row, none unpinned. */
  fun resetLayout() = setLayout(layout.value.reset())

  /** At the end of the row; with the Pinned row hidden, a tile at the start of the page instead, so that it is never out of sight. */
  fun pin(route: Route) = edit(route) { Pins.add(it, route) }

  /** Off the row, and its widget off the page if it has one. */
  fun unpin(route: Route) = edit(route) { Pins.remove(it, route) }

  fun move(route: Route, by: Int) = edit(null) { Pins.move(it, route, by) }

  /** A pin's widget off the page and the pin back at the end of the Pinned row ([text]: as `libraryPins` has it), in one change. */
  fun putBack(text: String) {
    val owner = ownerNow.value
    settings.change { now ->
      val texts = ownPinTexts(now, owner)
      val (next, pins) = layoutOf(now, owner, texts).putBack(text, Int.MAX_VALUE, context(texts))
      val saved = storedPins(now, owner)
      now.copy(libraryPins = Pins.write(Pins.read(pins), saved, Pins.texts(saved)), libraryPinsOf = owner, libraryLayout = next.toStore, libraryLayoutOf = owner)
    }
  }

  /** A pin's text: as `libraryPins` stored it, else as this app writes it. The layout's `pin:` widgets name pins by it. */
  fun text(route: Route): String = Pins.texts(storedPins(settings.state.value, ownerNow.value))[route] ?: Pins.write(listOf(route)).single()

  /** Unpins [route]; what it gives puts the pins and the page back as they were (the toast's Undo), unknown pins too. */
  fun unpinUndoably(route: Route): () -> Unit {
    val was = settings.state.value
    unpin(route)
    return { restorePins(was) }
  }

  /**
   * Pins [route] as [pin] does (Pin something in edit mode, iOS's `CollectionsEditing.add`); what it gives puts the pins and the page
   * back as they were, a tile it placed included (the toast's Undo). Null where nothing was pinned.
   */
  fun pinUndoably(route: Route): (() -> Unit)? {
    val was = settings.state.value
    pin(route)
    if (settings.state.value == was) return null
    return { restorePins(was) }
  }

  private fun restorePins(was: AppSettings) = settings.change {
    it.copy(libraryPins = was.libraryPins, libraryPinsOf = was.libraryPinsOf, libraryLayout = was.libraryLayout, libraryLayoutOf = was.libraryLayoutOf)
  }

  /** The pins and, where [route] was pinned or unpinned, the layout, in one change of the settings. */
  private fun edit(route: Route?, change: (List<Route>) -> List<Route>) {
    val owner = ownerNow.value
    settings.change { now ->
      val saved = storedPins(now, owner)
      val stored = Pins.texts(saved)
      fun text(route: Route) = stored[route] ?: Pins.write(listOf(route)).single()
      val before = Pins.read(saved)
      val after = change(before)
      if (after == before) return@change now
      // What another version wrote stays as it was stored (iOS `Pins.write(_:over:texts:)`).
      val pinned = now.copy(libraryPins = Pins.write(after, saved, stored), libraryPinsOf = owner)
      val text = route?.let(::text) ?: return@change pinned
      val was = before.map(::text)
      val texts = after.map(::text)
      val layout = layoutOf(pinned, owner, if (text in texts) texts else was)
      val next = if (text in texts) layout.pinned(text, context(texts)) else layout.unpin(text, context(was)).first
      if (next.isSameArrangement(layout)) pinned else pinned.copy(libraryLayout = next.toStore, libraryLayoutOf = owner)
    }
  }

  /** The pins' texts, in their order, each as `libraryPins` stored it. */
  private fun ownPinTexts(settings: AppSettings, owner: String?): List<String> {
    val saved = storedPins(settings, owner)
    val texts = Pins.texts(saved)
    return Pins.read(saved).map { texts[it] ?: Pins.write(listOf(it)).single() }
  }

  /** `libraryPins` as stored for [owner], or the default pins' texts where nothing is. */
  private fun storedPins(settings: AppSettings, owner: String?): List<String> = ownPins(settings, owner) ?: Pins.write(Pins.Default)

  private fun layoutOf(settings: AppSettings, owner: String?, pins: List<String>): CollectionsLayout = CollectionsLayout.read(settings.layoutOf(owner), pins)

  /** What another account pinned is not shown, nor built on. */
  private fun ownPins(settings: AppSettings, owner: String?): List<String>? =
    settings.libraryPins.takeIf { settings.libraryPinsOf == null || settings.libraryPinsOf == owner }

  private companion object {
    const val KEPT_MS = 5_000L
  }
}
