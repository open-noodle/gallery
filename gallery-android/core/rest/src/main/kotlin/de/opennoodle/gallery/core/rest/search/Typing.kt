package de.opennoodle.gallery.core.rest.search

// Typing (Android search spec 4.4, 6.1; iOS 6.7, 6.7.1, 6.7.2): the panel's list, drawn from registered sources over what is
// already loaded. There is no request per keystroke and no debounce. The panel names no source, action or prefix: adding one is a
// registration, never an edit of the panel or of the builder. Ported from the iOS build's `CoreModel/Search/Typing.swift`;
// `fixtures/search_typing` holds its cases for both apps.

/** What a row does when it is tapped. */
sealed interface TypingEffect {
  /** Adds a widget's option to the filters; one already chosen stays. */
  data class AddFilter(val widget: SearchWidgetId, val option: WidgetOption) : TypingEffect

  /** "Photos that look like …": a smart search with the text. */
  data class LookLike(val text: String) : TypingEffect

  /** The text as a file name, where the server can't search by look-alike: the file name filter set to it, any text search ended. */
  data class FileName(val text: String) : TypingEffect

  /** A recent search replaces the filters and the text; its people are translated to the scope (4.4). */
  data class Recall(val recent: SearchRecent) : TypingEffect

  /** Moves the search into an album or a space, or to the Library (21h). */
  data class MoveScope(val scope: SearchScope) : TypingEffect

  /** Back to the page the search moved on from, keeping the filters. */
  data object Back : TypingEffect

  /** Goes to a page; the search ends (6.1 "Go to"). */
  data class Open(val page: GoToPage) : TypingEffect

  /** Runs a registered action, by its id. */
  data class Action(val id: String) : TypingEffect

  /** Turns the panel into a picker of its own: [TypingSubpanel]'s ids. Any other id runs as an action. */
  data class Subpanel(val id: String) : TypingEffect

  /** Puts this text in the field: "More actions" types `>`. */
  data class Type(val text: String) : TypingEffect

  /** Puts the photos acted on (the selection, or the open picker's) into this album or space. */
  data class AddTo(val scope: SearchScope) : TypingEffect

  /** A new album of this name with the photos acted on. */
  data class Create(val name: String) : TypingEffect

  /** Back from a picker to the list. */
  data object ClosePanel : TypingEffect
}

/** The pages Go to offers (6.1), by the names App maps onto its routes. Going there ends the search. */
enum class GoToPage(val wire: String) {
  Settings("settings"), Trash("trash"), Backup("backup"), Map("map"), People("people"), Places("places"), Favorites("favorites"), Archive("archive"),
}

/** What a row or a section says, for the screen to put in words. The model has no strings. */
sealed interface TypingText {
  data class Plain(val text: WidgetText) : TypingText

  /** A recent: its values one after the other, "Anna · Kyoto". */
  data class Joined(val texts: List<WidgetText>) : TypingText

  /** A string key with a `count`: "12 selected", "Select all 1,234". */
  data class Counted(val key: String, val count: Int) : TypingText

  /** "Photos that look like “…”". */
  data class LooksLike(val text: String) : TypingText

  /** "Back to …", the page the search moved on from. */
  data class BackTo(val name: WidgetText) : TypingText

  /** A string key with a `name`: "New album “Road trip”". */
  data class Named(val key: String, val name: String) : TypingText

  companion object {
    fun key(key: String): TypingText = Plain(WidgetText.Key(key))

    fun verbatim(text: String): TypingText = Plain(WidgetText.Verbatim(text))
  }
}

sealed interface TypingIcon {
  /** One of the chrome's symbols (4.6), by its name in `Icons.kt`: `History`, `Search`, `MoreHoriz`, … */
  data class Symbol(val name: String) : TypingIcon

  /** A widget's own symbol. */
  data class Widget(val symbol: SearchSymbol) : TypingIcon

  /** A person's face, a paw for a pet. */
  data class Face(val face: PersonFace?, val isPet: Boolean) : TypingIcon

  /** An album's or a space's cover: albums in a rounded square, spaces round. */
  data class Cover(val cover: String?, val color: Long, val isSpace: Boolean) : TypingIcon
}

/** One row of the panel (6.1): `{id, title, subtitle, icon, count?, isGreyed, primary, secondary}`. */
data class TypingItem(
  val id: String,
  val title: TypingText,
  /** Under the title: a city's country, an album's kind and count. */
  val subtitle: TypingText? = null,
  val icon: TypingIcon,
  /** The photos it would leave, from the options loaded; null where there is none to tell. */
  val count: Int? = null,
  /** Null: a tap does nothing. */
  val primary: TypingEffect?,
  /** Nothing would be left, or it cannot be done now. */
  val isGreyed: Boolean = false,
  /** Already among the filters. */
  val isChosen: Boolean = false,
  /** The top hit names the page being searched: "Searching here". */
  val isHere: Boolean = false,
  /** What Return runs; the row shows the hint. */
  val isReturn: Boolean = false,
  val isDestructive: Boolean = false,
  /** With photos selected, an album's or space's "+ N": [TypingEffect.AddTo] where the viewer may add to it. */
  val secondary: List<TypingEffect> = emptyList(),
  /** The name Return compares the typed text with; null where Return never applies the row. */
  val name: String? = null,
  /** How well it matched, for ranking across widgets. */
  val score: FuzzyScore? = null,
) {
  /** Listed greyed: a tap does nothing. */
  fun greyed() = copy(primary = null, isGreyed = true)
}

/** A section of the panel, in the order its source was registered with. */
data class TypingSection(
  val id: String,
  val title: TypingText?,
  val style: Style,
  val items: List<TypingItem>,
  /** Recent's Clear. */
  val canClear: Boolean = false,
  /** A picker's way back to the list ("‹ Add 12 photos to"). */
  val canClose: Boolean = false,
) {
  enum class Style {
    List,

    /** The top hit's card. */
    Card,

    /** The new album's name, "with N photos", and Create. */
    Form,
  }
}

/** An album or a space search can move to, as App lists them. */
data class SearchScopeEntry(
  val scope: SearchScope,
  val name: String,
  val count: Int,
  /** The cover photo's id, where it has one. */
  val cover: String? = null,
  val color: Long = 0,
  /** The viewer may put photos there: an album's owner or editor, a space's. Unknown is no (fail closed). */
  val canAdd: Boolean = false,
) {
  val isSpace: Boolean get() = scope is SearchScope.Space
}

/** The words matching needs from the screen: names of string keys in the reader's language, and the month names (January first). */
class TypingWords(val name: (WidgetText) -> String, val monthNames: List<String> = englishMonths) {
  companion object {
    /** Names as they are, keys as themselves: for what has no screen. */
    val Plain = TypingWords({ text ->
      when (text) {
        is WidgetText.Verbatim -> text.text
        is WidgetText.Key -> text.key
        is WidgetText.Stars -> "${text.stars}"
        is WidgetText.Date -> "${text.date}"
      }
    })
  }
}

/** Where the selection may go, as its bar says: the add-to picker's kinds (iOS `AddToPicker`). */
enum class AddsTo {
  None,
  AlbumsOnly,
  AlbumsAndSpaces,

  /** Albums, and spaces other than the one the photos are in. */
  AlbumsAndOtherSpaces,
  ;

  /** A space may be a destination. */
  val hasSpaces: Boolean get() = this == AlbumsAndSpaces || this == AlbumsAndOtherSpaces
}

/** Everything a source matches against: all of it already loaded. */
data class TypingContext(
  val scope: SearchScope,
  val words: TypingWords = TypingWords.Plain,
  val state: SearchState = SearchState(),
  /** Null until the server said what it can do: no widget suggests before then. */
  val server: SearchCapabilities? = null,
  val options: Options = Options(),
  val scopes: List<SearchScopeEntry> = emptyList(),
  val recents: SearchRecents = SearchRecents(),
  /** Photos selected. */
  val selected: Int = 0,
  /** Where the selection may go, as its bar says: no "+ N", "Add N" or Add to without it. */
  val adds: AddsTo = AddsTo.None,
  /** A picker or the new album's name standing in for the list. */
  val panel: TypingSubpanel? = null,
  /** The results' total, for the results actions. */
  val total: Int? = null,
  val isOffline: Boolean = false,
  val isReadOnly: Boolean = false,
  /** A person page's own person. */
  val fixed: PersonPick? = null,
  val actions: List<TypingAction> = emptyList(),
  /**
   * Effects App can run now: action ids and [TypingSubpanel] ids, plus `open`, `moveScope` and `back`. A picker's id also runs what
   * it picks: adding to an album or a space, creating an album. One it cannot is greyed.
   */
  val runnable: Set<String> = emptySet(),
  /** The page Back returns to, and its name where App knows one. */
  val back: SearchScope? = null,
  val backName: String? = null,
) {
  /** The effect has someone to run it. */
  fun canRun(effect: TypingEffect): Boolean = when (effect) {
    is TypingEffect.AddFilter, is TypingEffect.LookLike, is TypingEffect.FileName, is TypingEffect.Recall, is TypingEffect.Type, TypingEffect.ClosePanel -> true
    is TypingEffect.AddTo -> (if (effect.scope is SearchScope.Space) TypingSubpanel.PICK_SPACE else TypingSubpanel.PICK_ALBUM) in runnable
    is TypingEffect.Create -> TypingSubpanel.CREATE_ALBUM in runnable
    is TypingEffect.MoveScope -> "moveScope" in runnable
    TypingEffect.Back -> "back" in runnable
    is TypingEffect.Open -> "open" in runnable
    is TypingEffect.Action -> effect.id in runnable
    is TypingEffect.Subpanel -> effect.id in runnable
  }

  /** The photos the open picker, or else an action, works on now. */
  val target: TypingTarget get() = panel?.target ?: if (selected > 0) TypingTarget.Selection(selected) else TypingTarget.Results(total ?: 0)

  /**
   * An album or a space the photos of [target] may be put into: the viewer may add to it, the selection may go to its kind, and it is
   * not the page searched (a space is no destination for its own photos; photos are already in their album).
   */
  fun canAdd(entry: SearchScopeEntry): Boolean {
    if (!entry.canAdd || entry.scope.samePage(scope)) return false
    return when (target) {
      is TypingTarget.Selection -> if (entry.isSpace) adds.hasSpaces else adds != AddsTo.None
      // Results go to albums ("Add all N to an album…").
      is TypingTarget.Results -> !entry.isSpace
    }
  }
}

/** What was typed: no text, plain text, or a prefix and what follows it. */
data class TypingQuery(val mode: Mode, val text: String) {
  sealed interface Mode {
    data object Empty : Mode

    data object Typed : Mode

    data class Prefix(val char: Char) : Mode
  }

  /** At least [n] letters or digits typed. */
  fun has(n: Int): Boolean = Fuzzy.has(text, n)
}

/** A source of rows (6.1): its section is its own: the id, the title and the order. */
class TypingSource(
  val id: String,
  val order: Int,
  val title: (TypingContext) -> TypingText?,
  /** Without a prefix: before typing, while typing, or neither (it lists under a prefix only). */
  val shows: Set<Shows>,
  val style: TypingSection.Style = TypingSection.Style.List,
  val canClear: Boolean = false,
  /** The [TypingSubpanel] it lists in, and only there; null for the list itself. */
  val panel: String? = null,
  val match: (TypingQuery, TypingContext) -> List<TypingItem>,
) {
  enum class Shows { Empty, Typed }
}

/** A prefix chip at the bottom of the panel (A4): `{char, label, sources}`. [label] is a string key. */
data class TypingPrefix(val char: Char, val label: String, val sources: List<String>)

/** An action typing offers (6.1): it runs through its effect, which App answers. */
class TypingAction(
  val id: String,
  val title: (TypingContext) -> TypingText,
  /** A symbol of 4.6, by its name in `Icons.kt`. */
  val icon: String,
  val target: Target,
  val isDestructive: Boolean = false,
  /** Offline it is greyed. */
  val needsServer: Boolean = true,
  /** More words it is found by, in English. */
  val keywords: List<String> = emptyList(),
  val isOffered: (TypingContext) -> Boolean = { true },
  /** Offered, but it can't run here now: listed greyed ("nothing to add to"). */
  val isRunnable: (TypingContext) -> Boolean = { true },
  effect: TypingEffect? = null,
) {
  val effect: TypingEffect = effect ?: TypingEffect.Action(id)

  enum class Target {
    /** The photos selected. */
    Selection,

    /** The results, with nothing selected. */
    Results,

    /** Neither: Go to. */
    None,
  }

  /** Offered on this page now: selection actions with photos selected, the others without; Go to only with nothing selected. */
  fun offered(context: TypingContext): Boolean {
    val fits = when (target) {
      Target.Selection -> context.selected > 0
      Target.Results, Target.None -> context.selected == 0
    }
    return fits && isOffered(context)
  }

  /** The lists of actions (`selection`, `standard`, TypingActions.kt). */
  companion object
}

/** The sources, prefixes and actions typing draws from. Features add theirs here; the panel and [sections] never change for them. */
data class TypingRegistry(val sources: List<TypingSource>, val prefixes: List<TypingPrefix>) {
  /** The registry typing starts with (`standard`, TypingSources.kt). */
  companion object

  /** In a picker the text only narrows it, or names the new album: no prefix is read there. */
  fun query(raw: String, inPanel: Boolean = false): TypingQuery {
    val text = dartTrim(raw)
    if (inPanel) return TypingQuery(if (text.isEmpty()) TypingQuery.Mode.Empty else TypingQuery.Mode.Typed, text)
    val first = text.firstOrNull() ?: return TypingQuery(TypingQuery.Mode.Empty, "")
    if (prefixes.any { it.char == first }) return TypingQuery(TypingQuery.Mode.Prefix(first), dartTrim(text.substring(1)))
    return TypingQuery(TypingQuery.Mode.Typed, text)
  }

  /** The panel's list for [raw] typed, in the sources' order, each section only where it has something. The row Return runs is marked. */
  fun sections(raw: String, context: TypingContext): List<TypingSection> {
    val panel = context.panel?.id
    val query = query(raw, inPanel = panel != null)
    val chosen = if (panel != null) {
      sources.filter { it.panel == panel }
    } else {
      val listed = sources.filter { it.panel == null }
      when (val mode = query.mode) {
        TypingQuery.Mode.Empty -> listed.filter { TypingSource.Shows.Empty in it.shows }
        TypingQuery.Mode.Typed -> listed.filter { TypingSource.Shows.Typed in it.shows }
        is TypingQuery.Mode.Prefix -> {
          val ids = prefixes.firstOrNull { it.char == mode.char }?.sources.orEmpty()
          listed.filter { it.id in ids }
        }
      }
    }
    val list = chosen.sortedBy { it.order }.mapNotNull { source ->
      val items = source.match(query, context)
      if (items.isEmpty()) null else TypingSection(source.id, source.title(context), source.style, items, source.canClear)
    }
    // A picker's first section has the way back, and the picker marks its own row for Return.
    if (panel != null) return list.mapIndexed { i, s -> if (i == 0) s.copy(canClose = true) else s }
    val target = returnTarget(query, list) ?: return list
    return list.map { s -> s.copy(items = s.items.map { if (it.id == target) it.copy(isReturn = true) else it }) }
  }

  /**
   * What Return does with [raw] typed (6.1): the one row whose name is the text, case and diacritics ignored; otherwise "Photos that
   * look like", or the file name where the server has no smart search. Never a search on a prefix, nor on nothing.
   */
  fun returnEffect(raw: String, context: TypingContext): TypingEffect? = sections(raw, context).asSequence().flatMap { it.items }.firstOrNull { it.isReturn }?.primary

  private fun returnTarget(query: TypingQuery, list: List<TypingSection>): String? {
    if (query.mode == TypingQuery.Mode.Empty || Fuzzy.isBlank(query.text)) return null
    val items = list.flatMap { it.items }
    val exact = items.filter { it.primary != null && it.name?.let { name -> Fuzzy.isSame(name, query.text) } == true }
    if (exact.size == 1) return exact[0].id
    // "Photos that look like", or the file name, is listed only without a prefix, so a prefix never runs it.
    return items.firstOrNull { it.primary is TypingEffect.LookLike || it.primary is TypingEffect.FileName }?.id
  }
}

/**
 * A row's effect on the search, or null where it is not the search's to do. [fixed] is a person page's person, already in every
 * request.
 */
fun SearchState.apply(effect: TypingEffect, fixed: PersonPick? = null): SearchState? = when (effect) {
  is TypingEffect.AddFilter -> add(effect.option, effect.widget, fixed)
  is TypingEffect.LookLike -> submit(effect.text)
  is TypingEffect.FileName -> clearQuery().text(filters.text.copy(fileName = effect.text.trim()))
  is TypingEffect.Recall -> copy(filters = effect.recent.filters).let { s ->
    when (val query = effect.recent.query) {
      is Query.Text -> s.submit(query.text)
      else -> s.clearQuery()
    }
  }
  else -> null
}

/** Chooses [option] in [widget] unless it is chosen already, or is the page's own person. */
fun SearchState.add(option: WidgetOption, widget: SearchWidgetId, fixed: PersonPick? = null): SearchState {
  val descriptor = widget.descriptor
  if (option.id in descriptor.selected(filters) || option.id == fixed?.filterId) return this
  return copy(filters = descriptor.select(option, filters))
}

/** The same page, whatever name it was opened by: a scope's [SearchScope.name] is not part of what it searches. */
fun SearchScope.samePage(other: SearchScope?): Boolean = other != null && page() == other.page()

private fun SearchScope.page(): SearchScope = when (this) {
  is SearchScope.Album -> copy(name = null)
  is SearchScope.SpaceAlbum -> copy(name = null)
  is SearchScope.Space -> copy(name = null)
  is SearchScope.PersonalPerson -> copy(name = null)
  is SearchScope.SpacePerson -> copy(name = null)
  else -> this
}

/** As the albums list names it: a space's album is an album. */
internal val SearchScope.listed: SearchScope get() = if (this is SearchScope.SpaceAlbum) SearchScope.Album(album, name) else this

/** What a page is, where no name for it is known: a string key, or a place's city. */
val SearchScope.word: WidgetText
  get() = when (this) {
    is SearchScope.Photos -> WidgetText.Key("library")
    is SearchScope.Album, is SearchScope.SpaceAlbum -> WidgetText.Key("album")
    is SearchScope.Space -> WidgetText.Key("spaces_space")
    is SearchScope.PersonalPerson, is SearchScope.SpacePerson -> WidgetText.Key("people")
    is SearchScope.Place -> WidgetText.Verbatim(city)
    SearchScope.Favorites -> WidgetText.Key("favorites")
    is SearchScope.Archive -> WidgetText.Key("archive")
    SearchScope.Videos -> WidgetText.Key("videos")
    is SearchScope.RecentlyAdded -> WidgetText.Key("recently_added")
    is SearchScope.RecentlyTaken -> WidgetText.Key("recently_taken")
  }

/** Its symbol (4.6), by its name in `Icons.kt`, as the Library's rows show it. */
val SearchScope.symbol: String
  get() = when (this) {
    is SearchScope.Photos -> "PhotoLibrary"
    is SearchScope.Album, is SearchScope.SpaceAlbum -> "PhotoAlbum"
    is SearchScope.Space -> "Spaces"
    is SearchScope.PersonalPerson, is SearchScope.SpacePerson -> "Person"
    is SearchScope.Place -> "LocationOn"
    SearchScope.Favorites -> "Favorite"
    is SearchScope.Archive -> "Archive"
    SearchScope.Videos -> "Videocam"
    is SearchScope.RecentlyAdded, is SearchScope.RecentlyTaken -> "PhotoLibrary"
  }

/** A row id for a scope: its kind and its id. */
internal val SearchScope.rowKey: String
  get() = when (this) {
    is SearchScope.Photos -> "photos"
    is SearchScope.Album -> "album:$album"
    is SearchScope.SpaceAlbum -> "spaceAlbum:$album"
    is SearchScope.Space -> "space:$space"
    is SearchScope.PersonalPerson -> "person:$person"
    is SearchScope.SpacePerson -> "spacePerson:$space:$person"
    is SearchScope.Place -> "place:$city"
    SearchScope.Favorites -> "favorites"
    is SearchScope.Archive -> "archive"
    SearchScope.Videos -> "videos"
    is SearchScope.RecentlyAdded -> "recentlyAdded"
    is SearchScope.RecentlyTaken -> "recentlyTaken"
  }
