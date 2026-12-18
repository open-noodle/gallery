package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.grid.GridEntry
import de.opennoodle.gallery.core.model.grid.GridHolder
import de.opennoodle.gallery.core.model.grid.GridId
import de.opennoodle.gallery.core.model.grid.GridIds
import de.opennoodle.gallery.core.model.grid.GridWidget
import de.opennoodle.gallery.core.model.grid.PackedGridItem
import de.opennoodle.gallery.core.model.grid.WidgetGridLayout
import de.opennoodle.gallery.core.model.grid.WidgetSize
import de.opennoodle.gallery.core.model.grid.WidgetSize.Large
import de.opennoodle.gallery.core.model.grid.WidgetSize.Medium
import de.opennoodle.gallery.core.model.grid.WidgetSize.Row
import de.opennoodle.gallery.core.model.grid.WidgetSize.Small
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import kotlinx.serialization.json.intOrNull

// The Collections page as a grid of widgets (#1425): its sections and the pins placed on it, kept as `libraryLayout` in `AppSettings`,
// one per account as the pins are. `libraryPins` stays what is pinned and the row's order; the layout only says which pins have a widget
// of their own, where, and at what size. Ported from the iOS build's `FeatureLibrary/CollectionsLayout.swift`; the shared fixtures
// (`fixtures/collections_layout`) hold both apps to the same answers.

/**
 * A section of the Collections page, in the untouched page's order: the one list of sections ([entries]). Its [wire] name is what
 * `libraryLayout` stores: renaming one loses its place in every saved layout.
 */
enum class CollectionsSection(val wire: String) {
  Pinned("pinned"),
  Albums("albums"),
  Spaces("spaces"),
  Favorites("favorites"),
  Videos("videos"),
  RecentlyAdded("recentlyAdded"),
  People("people"),
  Places("places"),
  Memories("memories"),
  ;

  /** Shown, while the user has not touched it, by the platform's rule against the bar ([CollectionsContext.untouchedShown]). */
  val followsBar: Boolean get() = this == Albums || this == Spaces

  companion object {
    fun of(wire: String): CollectionsSection? = entries.firstOrNull { it.wire == wire }
  }
}

/**
 * A widget of the Collections page: a section, or a pin placed on the page, whose [wire] name is `pin:` and the pin's text exactly as
 * `libraryPins` keeps it. Every pin shares one descriptor.
 */
sealed interface CollectionsWidgetId : GridId {
  data class Section(val section: CollectionsSection) : CollectionsWidgetId {
    override val wire: String get() = section.wire
    override val grid: GridWidget get() = CollectionsCatalogue.widget(section)
  }

  data class Pin(val text: String) : CollectionsWidgetId {
    override val wire: String get() = PIN_PREFIX + text
    override val grid: GridWidget get() = CollectionsCatalogue.pin
  }

  companion object : GridIds<CollectionsWidgetId> {
    const val PIN_PREFIX = "pin:"

    /** Null for `pin:` alone and for a name this version does not know: its entry stays stored where it is and is not drawn. */
    override fun of(wire: String): CollectionsWidgetId? {
      CollectionsSection.of(wire)?.let { return Section(it) }
      return if (wire.startsWith(PIN_PREFIX) && wire.length > PIN_PREFIX.length) Pin(wire.substring(PIN_PREFIX.length)) else null
    }
  }
}

/**
 * The page's widgets: each section's layout facts and where it is offered, in [CollectionsSection]'s order. A new section is an entry
 * there, a branch in each `when` here, its views and its strings (the spec's "Adding a section").
 */
object CollectionsCatalogue {
  /** Each section and its layout facts, for [CollectionsLayout.read]. */
  val widgets: List<Pair<CollectionsWidgetId, GridWidget>> get() = CollectionsSection.entries.map { CollectionsWidgetId.Section(it) to widget(it) }

  /**
   * Whether [section] is offered here: Spaces only where the server has them. One that is not is neither drawn nor listed in Hidden, and
   * its stored entry keeps its place.
   */
  fun isAvailable(section: CollectionsSection, c: CollectionsContext): Boolean = when (section) {
    CollectionsSection.Spaces -> c.hasSpaces
    CollectionsSection.Pinned, CollectionsSection.Albums, CollectionsSection.Favorites, CollectionsSection.Videos,
    CollectionsSection.RecentlyAdded, CollectionsSection.People, CollectionsSection.Places, CollectionsSection.Memories -> true
  }

  /**
   * The default size of every section is a band that wraps today's shelf, measured at its own height, so the untouched page is
   * today's. Its other sizes are cells, so that on a wide screen they sit side by side. Names are string keys ([COLLECTIONS_KEYS]).
   */
  fun widget(section: CollectionsSection): GridWidget = when (section) {
    CollectionsSection.Pinned -> GridWidget(listOf(Row, Medium), Row, bands = setOf(Row, Medium), name = "library_pinned", icon = "pin")
    CollectionsSection.Albums -> shelf("albums", "albums")
    CollectionsSection.Spaces -> shelf("spaces", "spaces")
    CollectionsSection.Favorites -> quickList("favorites", "favorites")
    CollectionsSection.Videos -> quickList("videos", "videos")
    CollectionsSection.RecentlyAdded -> quickList("recently_added", "recent")
    CollectionsSection.People -> shelf("people", "people")
    CollectionsSection.Places -> shelf("places", "places")
    CollectionsSection.Memories -> shelf("memories", "memories")
  }

  /** A pin on the page: a tile when it leaves the row, cells at every size, and unpinned rather than hidden. */
  val pin = GridWidget(
    listOf(WidgetSize.Tile, WidgetSize.Strip, Small, Medium, Large), WidgetSize.Tile, removal = GridWidget.Removal.Remove,
    name = "library_pinned", icon = "pin",
  )

  /**
   * Favorites, Videos or Recently added, each a section of its own: today's quick tile at its default size, a tile, and a pin's
   * widget of the list at its other sizes. Cells at every size.
   */
  private fun quickList(name: String, icon: String) =
    GridWidget(listOf(WidgetSize.Tile, WidgetSize.Strip, Small, Medium), WidgetSize.Tile, name = name, icon = icon)

  private fun shelf(name: String, icon: String) =
    GridWidget(listOf(Small, Medium, Large, WidgetSize.ExtraLarge), Medium, bands = setOf(Medium), name = name, icon = icon)
}

/**
 * What a draw of the page knows: the pins (`libraryPins`' texts, in their order), whether the server has Spaces, the platform's rule for
 * Albums and Spaces the user has not touched, and whether a pin's page is here to be drawn.
 */
class CollectionsContext(
  val pins: List<String>,
  val hasSpaces: Boolean,
  /** Asked only for a section that [CollectionsSection.followsBar] and is not touched, on every draw. */
  val untouchedShown: (CollectionsSection) -> Boolean,
  /** Whether a pin's page is here to be drawn (a deleted album's is not): one that is not keeps its entry and place. */
  val pinShown: (String) -> Boolean = { true },
) {
  companion object {
    /**
     * The Android rule, today's [leadShelf]: of an untouched Albums and Spaces, only the one that leads the Library is shown, Albums
     * while the bar lacks it, else Spaces while the bar lacks it and the server may have them.
     */
    fun leadShelfOnly(bar: List<Tab>, capabilities: Capabilities): (CollectionsSection) -> Boolean {
      val lead = when (leadShelf(bar, capabilities)) {
        Tab.Albums -> CollectionsSection.Albums
        Tab.Spaces -> CollectionsSection.Spaces
        else -> null
      }
      return { it == lead }
    }

    /** Spaces as the Library offers them today: where the server has them, and until it has said ([leadShelf]'s rule). */
    fun hasSpaces(capabilities: Capabilities): Boolean = Capability.SharedSpaces in capabilities || !capabilities.loaded
  }
}

/**
 * The user's arrangement of the Collections page: the widgets and Hidden ([grid]), and the Albums and Spaces sections the user touched.
 * Every edit returns a new layout; one that changes nothing that is stored returns this layout as it was.
 */
data class CollectionsLayout(
  override val grid: WidgetGridLayout<CollectionsWidgetId>,
  /**
   * Albums and Spaces once the user hid, showed or resized them: from then on only the layout decides whether they are drawn. Ids this
   * app does not know stay.
   */
  val touched: List<String> = emptyList(),
) : GridHolder<CollectionsWidgetId, CollectionsLayout> {
  /** Put in Hidden by their `introduced` rule when this was read: Hidden marks them "New". */
  val isNew: Set<CollectionsWidgetId> get() = grid.isNew

  /** False: the stored text could not be read (damaged, or another `v`), and the untouched page stands in for it. */
  val isReadable: Boolean get() = grid.isReadable

  /** Changed by the user since it was read: only then is it written. */
  val isEdited: Boolean get() = grid.isEdited

  /** The text it was read from. */
  val original: String? get() = grid.original

  // ---- Writing

  /** The text to store: keys sorted, `/` not escaped, as iOS's `JSONEncoder` writes it with `.sortedKeys, .withoutEscapingSlashes`. */
  val text: String
    get() = buildString {
      append("{\"hidden\":").append(encoded(grid.hidden))
      append(",\"touched\":").append(encoded(touched))
      append(",\"v\":").append(VERSION)
      append(",\"widgets\":[")
      grid.widgets.forEachIndexed { i, e ->
        if (i > 0) append(',')
        append("{\"id\":").append(JsonPrimitive(e.id)).append(",\"size\":").append(JsonPrimitive(e.size)).append('}')
      }
      append("]}")
    }

  /** What `libraryLayout` holds now: the layout once the user changed it, the text it was read from until then. */
  val toStore: String? get() = if (isEdited) text else original

  override fun isSameArrangement(other: CollectionsLayout): Boolean =
    grid.widgets == other.grid.widgets && grid.hidden == other.grid.hidden && touched == other.touched

  // ---- What is drawn

  /**
   * Whether the page draws an id, Hidden aside: a pin while it is pinned and its page is here; a section where it is offered, and
   * Albums and Spaces, until touched, by the platform's rule. One that is not is neither drawn nor listed in Hidden, and leaves no gap.
   */
  fun isShown(c: CollectionsContext): (CollectionsWidgetId) -> Boolean {
    val touched = touched.toSet()
    val pins = c.pins.toSet()
    return { id ->
      when (id) {
        is CollectionsWidgetId.Pin -> id.text in pins && c.pinShown(id.text)
        is CollectionsWidgetId.Section -> CollectionsCatalogue.isAvailable(id.section, c) &&
          (!id.section.followsBar || id.section.wire in touched || c.untouchedShown(id.section))
      }
    }
  }

  /** The widgets the page draws, in order, each at the size it is drawn at. */
  fun drawn(c: CollectionsContext): List<GridEntry<CollectionsWidgetId>> = grid.drawn(isShown(c))

  /** Albums or Spaces the bar holds: untouched, offered here, and kept off the page by the platform's rule ([CollectionsContext.untouchedShown]). */
  fun heldByBar(c: CollectionsContext): (CollectionsWidgetId) -> Boolean {
    val touched = touched.toSet()
    return { id ->
      id is CollectionsWidgetId.Section && id.section.followsBar && id.section.wire !in touched && CollectionsCatalogue.isAvailable(id.section, c) &&
        !c.untouchedShown(id.section)
    }
  }

  /**
   * What Hidden lists: what is in it and offered here, then Albums and Spaces the bar holds, to be added (the owner's rule, #1425). A
   * section the server does not have is not listed.
   */
  fun hiddenIds(c: CollectionsContext): List<CollectionsWidgetId> {
    val shown = isShown(c)
    val held = heldByBar(c)
    val listed = grid.hiddenIds { shown(it) || held(it) }
    val more = grid.widgets.mapNotNull { grid.ids.of(it.id) }.filter { held(it) && it !in listed }.distinct()
    return listed + more
  }

  // ---- Editing

  fun move(id: CollectionsWidgetId, index: Int, c: CollectionsContext, columns: Int = 4): CollectionsLayout =
    withGrid(grid.move(id, index, columns, isShown(c)))

  fun resize(id: CollectionsWidgetId, size: WidgetSize, c: CollectionsContext, columns: Int = 4): CollectionsLayout =
    withGrid(grid.resize(id, size, columns, isShown(c)))

  fun hide(id: CollectionsWidgetId, c: CollectionsContext, columns: Int = 4): CollectionsLayout = withGrid(grid.hide(id, columns, isShown(c)))

  /**
   * Added from Hidden. Albums or Spaces, untouched, is touched: from then on the layout alone decides. One the bar held is drawn where its
   * entry stands; one in Hidden comes back at the end.
   */
  fun restore(id: CollectionsWidgetId, c: CollectionsContext, columns: Int = 4): CollectionsLayout {
    if (id !is CollectionsWidgetId.Section || !id.section.followsBar || id.section.wire in touched) return withGrid(grid.restore(id, columns, isShown(c)))
    val next = CollectionsLayout(grid, touched + id.section.wire)
    if (id.wire !in grid.hidden && grid.widgets.any { it.id == id.wire }) return next.copy(grid = grid.copy(isEdited = true))
    return next.withGrid(grid.restore(id, columns, next.isShown(c)).let { if (it.isEdited) it else it.copy(isEdited = true) })
  }

  /**
   * This layout with [grid] in place of its own, as every edit (and the editor) makes it: a change that hides, shows or resizes Albums
   * or Spaces puts it in [touched]. Itself where [grid] is its own.
   */
  override fun withGrid(grid: WidgetGridLayout<CollectionsWidgetId>): CollectionsLayout {
    if (grid === this.grid) return this
    val noted = CollectionsSection.entries.filter { it.followsBar && it.wire !in touched && state(this.grid, it.wire) != state(grid, it.wire) }
    return CollectionsLayout(grid, touched + noted.map { it.wire })
  }

  /**
   * The untouched page: the default sections ([defaults], a section introduced hidden in Hidden) and nothing touched. The generic reset
   * keeps only ids this app does not know, so no pin widget is left (every pin is back in the row, none is unpinned); what a newer app
   * stored stays. Written even where only [touched] changes.
   */
  override fun reset(): CollectionsLayout = reset(CollectionsCatalogue.widgets)

  fun reset(catalogue: List<Pair<CollectionsWidgetId, GridWidget>>): CollectionsLayout {
    val fresh = defaults(catalogue).grid
    val next = grid.reset(fresh.widgets, fresh.hidden)
    return CollectionsLayout(if (touched.isNotEmpty() && !next.isEdited) next.copy(isEdited = true) else next, emptyList())
  }

  // ---- Pins

  /** The pins that sit in the Pinned row, in `libraryPins`' order: those without a widget of their own. */
  fun rowPins(c: CollectionsContext): List<String> {
    val placed = grid.widgets.mapNotNullTo(HashSet()) { (CollectionsWidgetId.of(it.id) as? CollectionsWidgetId.Pin)?.text }
    return c.pins.filter { it !in placed }
  }

  /** A pin of the row onto the page, as a widget at [index] among the drawn ones. A pin that is not pinned is not placed. */
  fun place(pin: String, index: Int, c: CollectionsContext, size: WidgetSize = WidgetSize.Tile, columns: Int = 4): CollectionsLayout {
    if (pin !in c.pins) return this
    return withGrid(grid.insert(CollectionsWidgetId.Pin(pin), size, index, columns, isShown(c)))
  }

  /**
   * A pin widget back into the row at [index] of the row: its widget goes, and the pin moves within `libraryPins` to stand there, before
   * the row's pin now at [index], or last past the row's end. Answers the layout and the new `libraryPins`.
   */
  fun putBack(pin: String, index: Int, c: CollectionsContext, columns: Int = 4): Pair<CollectionsLayout, List<String>> {
    // A hidden row would put the pin out of sight.
    if (pin !in c.pins || hidesRow) return this to c.pins
    val next = withGrid(grid.remove(CollectionsWidgetId.Pin(pin), columns, isShown(c)))
    val row = next.rowPins(c).filter { it != pin }
    val pins = c.pins.filter { it != pin }.toMutableList()
    val at = if (index in row.indices) pins.indexOf(row[index]) else -1
    if (at >= 0) pins.add(at, pin) else pins += pin
    return next to pins
  }

  /** The Pinned row is in Hidden: a pin is never left there, out of sight ([pinned], [putBack]). */
  val hidesRow: Boolean get() = CollectionsSection.Pinned.wire in grid.hidden

  /**
   * After [pin] was pinned (it is in `c.pins`, at the end): with the Pinned row hidden, it lands as a tile at the start of the page, so
   * that it is never out of sight. With the row shown, it is in the row and nothing changes here. Every way of pinning ends here:
   * [LibraryModel.pin], and Pin something in edit mode.
   */
  fun pinned(pin: String, c: CollectionsContext, columns: Int = 4): CollectionsLayout {
    val id = CollectionsWidgetId.Pin(pin)
    if (pin !in c.pins || !hidesRow || grid.widgets.any { it.id == id.wire }) return this
    return withGrid(grid.insert(id, WidgetSize.Tile, 0, columns, isShown(c)))
  }

  /** Unpinning: the pin leaves `libraryPins` and its widget, if it has one, leaves the layout. Answers the layout and the new `libraryPins`. */
  fun unpin(pin: String, c: CollectionsContext, columns: Int = 4): Pair<CollectionsLayout, List<String>> {
    val id = CollectionsWidgetId.Pin(pin)
    val next = if (grid.widgets.any { it.id == id.wire } || id.wire in grid.hidden) withGrid(grid.remove(id, columns, isShown(c))) else this
    return next to c.pins.filter { it != pin }
  }

  companion object {
    const val VERSION = 1

    /** The untouched page, and what Reset brings back: today's page. */
    val defaults: CollectionsLayout get() = defaults(CollectionsCatalogue.widgets)

    /**
     * The untouched page of [catalogue]: each section at its default size, in order; one introduced hidden starts in Hidden, so that a
     * section added later never changes today's page (not marked new: a new user has nothing to compare it with).
     */
    fun defaults(catalogue: List<Pair<CollectionsWidgetId, GridWidget>>): CollectionsLayout {
      val (shown, hidden) = catalogue.partition { it.second.introduced == GridWidget.Introduced.Shown }
      return CollectionsLayout(
        WidgetGridLayout(CollectionsWidgetId, shown.map { (id, w) -> WidgetGridLayout.Entry(id.wire, w.defaultSize.wire) }, hidden.map { it.first.wire }),
      )
    }

    /**
     * `libraryLayout` as `AppSettings` keeps it; null while the user never arranged the page. Read as iOS's `Codable` reads it: `v` must
     * be 1 and every key there; otherwise the untouched page, marked unreadable, and the text kept. [pins] are `libraryPins`' texts: a pin
     * widget whose pin is not among them is left out here, and so dropped at the next write. Ids this app does not know stay where they
     * are, undrawn; sections the text has in none of its lists are placed by their `introduced` rule.
     */
    fun read(
      text: String?,
      pins: List<String>,
      catalogue: List<Pair<CollectionsWidgetId, GridWidget>> = CollectionsCatalogue.widgets,
    ): CollectionsLayout {
      val decoded = text?.let(::decode)
      var grid = decoded?.let { WidgetGridLayout(CollectionsWidgetId, it.widgets, it.hidden) } ?: defaults(catalogue).grid
      grid = split(grid)
      val pinned = pins.toSet()
      fun isGone(id: String) = (CollectionsWidgetId.of(id) as? CollectionsWidgetId.Pin)?.let { it.text !in pinned } ?: false
      grid = grid.copy(widgets = grid.widgets.filter { !isGone(it.id) }, hidden = grid.hidden.filter { !isGone(it) })
      // Last: what reading did to the lists is not the user's.
      return CollectionsLayout(grid.wasRead(text, isReadable = text == null || decoded != null, catalogue), decoded?.touched.orEmpty())
    }

    /** The quick row's id before it became three sections. */
    const val QUICK = "quick"

    /**
     * A layout stored before the quick row became three sections: where it stood, Favorites, Videos and Recently added stand as tiles,
     * hidden if it was. One of them the text already has keeps its own entry.
     */
    private fun split(grid: WidgetGridLayout<CollectionsWidgetId>): WidgetGridLayout<CollectionsWidgetId> {
      val lists = listOf(CollectionsSection.Favorites, CollectionsSection.Videos, CollectionsSection.RecentlyAdded).map { it.wire }
      val known = (grid.widgets.map { it.id } + grid.hidden).toSet()
      val added = lists.filter { it !in known }
      val widgets = grid.widgets.flatMap { entry ->
        if (entry.id == QUICK) added.map { WidgetGridLayout.Entry(it, WidgetSize.Tile.wire) } else listOf(entry)
      }
      val hidden = grid.hidden.flatMap { if (it == QUICK) added else listOf(it) }
      return if (widgets == grid.widgets && hidden == grid.hidden) grid else grid.copy(widgets = widgets, hidden = hidden)
    }

    /** The grid's packer. */
    fun pack(entries: List<GridEntry<CollectionsWidgetId>>, columns: Int = 4): List<PackedGridItem<CollectionsWidgetId>> =
      WidgetGridLayout.pack(entries, columns)

    /** A section's stored state, for whether an edit touched it: hidden or not, and its entries' sizes. */
    private fun state(grid: WidgetGridLayout<CollectionsWidgetId>, id: String): List<String> =
      listOf(if (id in grid.hidden) "hidden" else "") + grid.widgets.filter { it.id == id }.map { it.size }

    private class Stored(val widgets: List<WidgetGridLayout.Entry>, val hidden: List<String>, val touched: List<String>)

    private fun decode(text: String): Stored? {
      val root = try {
        Json.parseToJsonElement(text) as? JsonObject
      } catch (_: Exception) {
        null
      } ?: return null
      val v = (root["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
      if (v != VERSION) return null
      val widgets = (root["widgets"] as? JsonArray)?.map { item ->
        val o = item as? JsonObject ?: return null
        WidgetGridLayout.Entry(o.string("id") ?: return null, o.string("size") ?: return null)
      } ?: return null
      return Stored(widgets, strings(root["hidden"]) ?: return null, strings(root["touched"]) ?: return null)
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun strings(element: JsonElement?): List<String>? =
      (element as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }

    private fun encoded(list: List<String>) = list.joinToString(",", "[", "]") { JsonPrimitive(it).toString() }
  }
}

/** The string keys the catalogue names its widgets by ([GridWidget.name]): Hidden, the menus and TalkBack say them. */
internal val COLLECTIONS_KEYS: Map<String, StringKey> by lazy {
  mapOf(
    "library_pinned" to S.library_pinned, "albums" to S.albums, "spaces" to S.spaces, "favorites" to S.favorites,
    "videos" to S.videos, "recently_added" to S.recently_added, "people" to S.people, "places" to S.places, "memories" to S.memories,
  )
}
