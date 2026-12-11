package de.opennoodle.gallery.core.rest.search

// The sources and prefixes typing starts with (Android search spec 6.1, iOS 6.7.2). App and other features add actions through the
// context and sources through the registry; nothing here names a widget: the Filters section is the catalogue's `suggest`. Ported
// from the iOS build's `CoreModel/Search/TypingSources.swift`.

/** Filters at most. */
const val MOST_FILTERS = 4

/** Albums and spaces while typing, the top hit included. */
const val MOST_SCOPES = 4

/** Actions while typing; `>` lists them all. */
const val MOST_ACTIONS = 3

/** Selection actions before typing, before "More actions". */
const val MOST_SELECTION = 4

/** Recently opened albums and spaces shown. */
const val SHOWN_OPENED = 2

/**
 * Sources in this order: selection, recent, opened, top hit, filters, search in, scopes, actions, go to, looks like, people, tags,
 * and the album, space and create subpanels. Prefixes `@` People, `#` Tags, `/` Albums, `>` Actions.
 */
val TypingRegistry.Companion.standard: TypingRegistry
  get() = TypingRegistry(
    sources = listOf(
      Sources.selection, Sources.recent, Sources.opened, Sources.topHit, Sources.filters, Sources.searchIn, Sources.scopes, Sources.actions,
      Sources.goTo, Sources.smart, Sources.people, Sources.tags, Sources.pickAlbum, Sources.pickSpace, Sources.createAlbum, Sources.exists,
    ),
    prefixes = listOf(
      TypingPrefix('@', "people", listOf("people")),
      TypingPrefix('#', "tags", listOf("tags")),
      TypingPrefix('/', "albums", listOf("searchIn", "scopes")),
      TypingPrefix('>', "actions", listOf("actions", "goTo")),
    ),
  )

private object Sources {
  private val Empty = setOf(TypingSource.Shows.Empty)
  private val Typed = setOf(TypingSource.Shows.Typed)
  private val PrefixOnly = emptySet<TypingSource.Shows>()

  // ---- Before typing

  /** With photos selected: the first four of their actions, and More actions, which types `>`. */
  val selection = TypingSource("selection", 0, { TypingText.Counted("selected_count", it.selected) }, Empty) { _, context ->
    if (context.selected <= 0) return@TypingSource emptyList()
    val offered = context.actions.filter { it.target == TypingAction.Target.Selection && it.offered(context) }.take(MOST_SELECTION).map { item(it, context) }
    offered + TypingItem("more", TypingText.key("search_more_actions"), icon = TypingIcon.Symbol("MoreHoriz"), primary = TypingEffect.Type(">"))
  }

  /** The last ten searches, without counts; one whose people, places or tags are not in the loaded lists is greyed. */
  val recent = TypingSource("recent", 5, { TypingText.key("recent") }, Empty, canClear = true) { _, context ->
    context.recents.searches.mapIndexed { at, recent ->
      val texts = SearchWidget.all.flatMap { it.tokens(recent.filters) }.map { it.text }.toMutableList()
      (recent.query as? Query.Text)?.let { texts.add(0, WidgetText.Verbatim("“${it.text}”")) }
      TypingItem(
        "recent-$at", TypingText.Joined(texts), icon = TypingIcon.Symbol("History"), primary = TypingEffect.Recall(recent),
        isGreyed = isMissing(recent.filters, context.options),
      )
    }
  }

  /** The two albums or spaces opened last. */
  val opened = TypingSource("opened", 8, { TypingText.key("search_recently_opened") }, Empty) { _, context ->
    context.recents.opened.mapNotNull { scope -> context.scopes.firstOrNull { it.scope.samePage(scope) } }.take(SHOWN_OPENED).map { scopeItem(it, context) }
  }

  // ---- While typing

  /** The best album or space, from three letters. On its own page it says so, and moves nowhere. */
  val topHit = TypingSource("topHit", 0, { TypingText.key("search_top_hit") }, Typed, style = TypingSection.Style.Card) { query, context ->
    if (!query.has(3)) return@TypingSource emptyList()
    val best = scopeMatches(query.text, context, keepCurrent = true).firstOrNull() ?: return@TypingSource emptyList()
    val card = scopeItem(best, context)
    listOf(if (best.scope.samePage(context.scope)) card.copy(isHere = true, primary = null) else card)
  }

  /** The union of every widget's `suggest`, ranked by the fuzzy score, then count; at most four. */
  val filters = TypingSource("filters", 10, { TypingText.key("filters") }, Typed) { query, context ->
    val server = context.server ?: return@TypingSource emptyList()
    val shown = context.state.widgets(scope = context.scope, capabilities = server, options = context.options, wholeScope = null).map { it.id }
    rank(shown.flatMap { it.descriptor.suggest(query.text, context.options, context.words, context.state.filters) }).take(MOST_FILTERS)
  }

  /**
   * Under `/`, before the albums and spaces: the Library, when not in it, and the page the search moved on from, when there is one and
   * it is not the Library. Each keeps the filters; the text never narrows them.
   */
  val searchIn = TypingSource("searchIn", 15, { TypingText.key("search_keeping_filters") }, PrefixOnly) { _, context ->
    val rows = mutableListOf<TypingItem>()
    val inLibrary = context.scope is SearchScope.Photos
    if (!inLibrary) {
      rows += TypingItem(
        "scope-library", TypingText.key("library"), TypingText.key("search_all_your_photos"), TypingIcon.Symbol("PhotoLibrary"),
        primary = TypingEffect.MoveScope(SearchScope.Photos()),
      )
    }
    val back = context.back
    if (back != null && (back !is SearchScope.Photos || inLibrary)) {
      val name = context.backName?.let(WidgetText::Verbatim)
        ?: context.scopes.firstOrNull { it.scope.samePage(back) || it.scope.samePage(back.listed) }?.let { WidgetText.Verbatim(it.name) }
        ?: back.name?.let(WidgetText::Verbatim)
        ?: back.word
      rows += TypingItem("scope-back", TypingText.BackTo(name), icon = TypingIcon.Symbol(back.symbol), primary = TypingEffect.Back)
    }
    rows.map { row -> if (row.primary != null && !context.canRun(row.primary)) row.greyed() else row }
  }

  /** Albums and spaces after the top hit, never the page's own; under `/`, every one but the page's own. */
  val scopes = TypingSource("scopes", 20, { TypingText.key("search_albums_and_spaces_title") }, Typed) { query, context ->
    if (query.mode == TypingQuery.Mode.Prefix('/')) {
      return@TypingSource scopeMatches(query.text, context, keepCurrent = false).map { scopeItem(it, context) }
    }
    var found = scopeMatches(query.text, context, keepCurrent = true)
    if (query.has(3) && found.isNotEmpty()) found = found.drop(1)
    found.filter { !it.scope.samePage(context.scope) }.take(MOST_SCOPES - 1).map { scopeItem(it, context) }
  }

  /** From two letters, at most three; under `>`, every one offered. */
  val actions = TypingSource("actions", 30, { TypingText.key("actions") }, Typed) { query, context ->
    val isAll = query.mode == TypingQuery.Mode.Prefix('>')
    if (!isAll && !query.has(2)) return@TypingSource emptyList()
    val offered = context.actions.filter { it.offered(context) && (!isAll || it.target != TypingAction.Target.None) }
    val found = actionMatches(offered, query.text, context)
    if (isAll) found else found.take(MOST_ACTIONS)
  }

  /** Under `>` with nothing selected: the pages to go to. */
  val goTo = TypingSource("goTo", 40, { TypingText.key("search_go_to") }, PrefixOnly) { query, context ->
    actionMatches(context.actions.filter { it.target == TypingAction.Target.None && it.offered(context) }, query.text, context)
  }

  /**
   * "Photos that look like …" once text is typed, where the server said it has smart search. Elsewhere, and before the server is
   * read, the text as a file name, which every server searches: a look-alike there only fails (fail closed, CLAUDE.md rule 6).
   */
  val smart = TypingSource("smart", 90, { null }, Typed) { query, context ->
    if (context.server?.smartSearch == true) {
      listOf(TypingItem("smart", TypingText.LooksLike(query.text), icon = TypingIcon.Symbol("Search"), primary = TypingEffect.LookLike(query.text)))
    } else {
      listOf(
        TypingItem(
          "fileName", TypingText.Named("search_mode_file_name_search", query.text), icon = TypingIcon.Symbol("Search"),
          primary = TypingEffect.FileName(query.text),
        ),
      )
    }
  }

  // ---- Pickers

  /**
   * "‹ Add 12 photos to": a new album, by the typed name where no album has it, then the albums the photos may go to, narrowed by the
   * text. An album of exactly that name comes first, and Return adds to it.
   */
  val pickAlbum = TypingSource(
    "pickAlbum", 0, { TypingText.Counted("search_add_photos_to", it.target.count) }, PrefixOnly, panel = TypingSubpanel.PICK_ALBUM,
  ) { query, context ->
    val albums = targets(query.text, context, spaces = false)
    val rows = albums.map { targetItem(it, context) }.toMutableList()
    val exact = albums.firstOrNull { Fuzzy.isSame(it.name, query.text) }
    if (exact != null) {
      val at = rows.indexOfFirst { it.primary == TypingEffect.AddTo(exact.scope) }
      if (at >= 0) rows.add(0, rows.removeAt(at).copy(isReturn = true))
    }
    if (!context.canRun(TypingEffect.Create(""))) return@TypingSource rows
    if (query.mode == TypingQuery.Mode.Empty) {
      return@TypingSource listOf(
        TypingItem("newAlbum", TypingText.key("search_new_album"), icon = TypingIcon.Symbol("AddCircle"), primary = TypingEffect.Subpanel(TypingSubpanel.CREATE_ALBUM)),
      ) + rows
    }
    if (exact != null) return@TypingSource rows
    listOf(
      TypingItem(
        "newAlbum", TypingText.Named("search_new_album_named", query.text), TypingText.Counted("search_with_photos", context.target.count),
        TypingIcon.Symbol("AddCircle"), primary = TypingEffect.Create(query.text), isReturn = true,
      ),
    ) + rows
  }

  /** "‹ Add 12 photos to": the spaces the viewer may add to, without the one searched in. An exact name takes Return. */
  val pickSpace = TypingSource(
    "pickSpace", 0, { TypingText.Counted("search_add_photos_to", it.target.count) }, PrefixOnly, panel = TypingSubpanel.PICK_SPACE,
  ) { query, context ->
    val spaces = targets(query.text, context, spaces = true)
    val rows = spaces.map { targetItem(it, context) }
    val exact = spaces.indexOfFirst { Fuzzy.isSame(it.name, query.text) }
    if (exact < 0) rows else rows.mapIndexed { i, row -> if (i == exact) row.copy(isReturn = true) else row }
  }

  /** The new album: the typed text is its name, "with N photos", and Create, which Return runs. Nothing typed creates nothing. */
  val createAlbum = TypingSource(
    "createAlbum", 0, { TypingText.key("new_album") }, PrefixOnly, style = TypingSection.Style.Form, panel = TypingSubpanel.CREATE_ALBUM,
  ) { query, context ->
    val n = context.target.count
    if (query.mode != TypingQuery.Mode.Typed) {
      return@TypingSource listOf(
        TypingItem("create", TypingText.key("album_name"), TypingText.Counted("search_with_photos", n), TypingIcon.Symbol("AddCircle"), primary = null, isGreyed = true),
      )
    }
    val create = TypingEffect.Create(query.text)
    val row = TypingItem("create", TypingText.verbatim(query.text), TypingText.Counted("search_with_photos", n), TypingIcon.Symbol("AddCircle"), primary = create)
    listOf(if (context.canRun(create)) row.copy(isReturn = true) else row.greyed())
  }

  /** Under the new album: an album that already has its name, to add to instead. Creating stays: the server allows two of a name. */
  val exists = TypingSource("exists", 10, { TypingText.key("search_album_exists") }, PrefixOnly, panel = TypingSubpanel.CREATE_ALBUM) { query, context ->
    if (query.mode != TypingQuery.Mode.Typed) return@TypingSource emptyList()
    targets(query.text, context, spaces = false).filter { Fuzzy.isSame(it.name, query.text) }.map { targetItem(it, context) }
  }

  // ---- Prefixes

  /** `@`: people only, with their faces and counts. */
  val people = TypingSource("people", 10, { TypingText.key("people") }, PrefixOnly) { query, context -> listed(SearchWidgetId.People, query, context) }

  /** `#`: tags only. */
  val tags = TypingSource("tags", 10, { TypingText.key("tags") }, PrefixOnly) { query, context -> listed(SearchWidgetId.Tags, query, context) }

  // ---- Helpers

  /** Every option of one widget under its prefix, all of them before anything follows it. Nothing where the widget is hidden here. */
  private fun listed(id: SearchWidgetId, query: TypingQuery, context: TypingContext): List<TypingItem> {
    val server = context.server ?: return emptyList()
    if (context.state.widgets(listOf(id), context.scope, server, context.options, null).isEmpty()) return emptyList()
    val widget = id.descriptor
    if (Fuzzy.isBlank(query.text)) return widget.suggestAll(context.options, context.state.filters)
    return rank(widget.suggest(query.text, context.options, context.words, context.state.filters))
  }

  /** Best score first, then the most photos, then as listed. */
  fun rank(items: List<TypingItem>): List<TypingItem> = items.withIndex().sortedWith(
    compareByDescending<IndexedValue<TypingItem>> { it.value.score ?: FuzzyScore.None }.thenByDescending { it.value.count ?: 0 }.thenBy { it.index },
  ).map { it.value }

  /** Albums or spaces the photos of the picker may go to, narrowed by [text]. */
  private fun targets(text: String, context: TypingContext, spaces: Boolean): List<SearchScopeEntry> {
    val list = context.scopes.filter { it.isSpace == spaces && context.canAdd(it) }
    return Fuzzy.ranked(list, text, { it.name }, { it.count })
  }

  private fun scopeMatches(text: String, context: TypingContext, keepCurrent: Boolean): List<SearchScopeEntry> {
    val list = if (keepCurrent) context.scopes else context.scopes.filter { !it.scope.samePage(context.scope) }
    return Fuzzy.ranked(list, text, { it.name }, { it.count })
  }

  private fun kind(entry: SearchScopeEntry) = TypingText.Counted(if (entry.isSpace) "search_kind_space" else "search_kind_album", entry.count)

  private fun cover(entry: SearchScopeEntry) = TypingIcon.Cover(entry.cover, entry.color, entry.isSpace)

  private fun targetItem(entry: SearchScopeEntry, context: TypingContext): TypingItem {
    val add = TypingEffect.AddTo(entry.scope)
    val row = TypingItem("scope-${entry.scope.rowKey}", TypingText.verbatim(entry.name), kind(entry), cover(entry), primary = add)
    return if (!context.canRun(add) || context.isOffline) row.greyed() else row
  }

  fun scopeItem(entry: SearchScopeEntry, context: TypingContext): TypingItem {
    val move = TypingEffect.MoveScope(entry.scope)
    var row = TypingItem("scope-${entry.scope.rowKey}", TypingText.verbatim(entry.name), kind(entry), cover(entry), primary = move)
    if (!context.canRun(move)) row = row.greyed()
    // "+ N": the selection into it, where it may go.
    val add = TypingEffect.AddTo(entry.scope)
    if (context.selected > 0 && context.panel == null && context.canAdd(entry) && context.canRun(add)) row = row.copy(secondary = listOf(add))
    return row
  }

  private fun actionMatches(actions: List<TypingAction>, text: String, context: TypingContext): List<TypingItem> {
    val typed = !Fuzzy.isBlank(text)
    return actions.mapNotNull { action ->
      val row = item(action, context)
      if (!typed) return@mapNotNull row
      val names = listOf(plainWords(row.title, context)) + action.keywords
      val score = names.mapNotNull { Fuzzy.score(it, text) }.maxOrNull() ?: return@mapNotNull null
      row.copy(score = score)
    }.withIndex().sortedWith(compareByDescending<IndexedValue<TypingItem>> { it.value.score ?: FuzzyScore.None }.thenBy { it.index }).map { it.value }
  }

  fun item(action: TypingAction, context: TypingContext): TypingItem {
    val row = TypingItem("action-${action.id}", action.title(context), icon = TypingIcon.Symbol(action.icon), primary = action.effect, isDestructive = action.isDestructive)
    // Offline when it needs the server, or with nobody to run it: listed, greyed, and a tap does nothing.
    return if ((context.isOffline && action.needsServer) || !context.canRun(action.effect) || !action.isRunnable(context)) row.greyed() else row
  }

  /** The words an action is found by, in the reader's language: its title without its number. */
  private fun plainWords(title: TypingText, context: TypingContext): String = when (title) {
    is TypingText.Plain -> context.words.name(title.text)
    is TypingText.Joined -> title.texts.joinToString(" ") { context.words.name(it) }
    is TypingText.Counted -> context.words.name(WidgetText.Key(title.key))
    is TypingText.LooksLike -> title.text
    is TypingText.BackTo -> context.words.name(title.name)
    is TypingText.Named -> "${context.words.name(WidgetText.Key(title.key))} ${title.name}"
  }

  /** Someone or something of the recent is not in the lists loaded; a list not loaded tells nothing. */
  private fun isMissing(filters: Filters, options: Options): Boolean {
    options.people?.let { people ->
      val ids = people.map { it.filterId }.toSet()
      if (filters.people.any { it.filterId !in ids }) return true
    }
    options.tags?.let { tags ->
      val ids = tags.map { it.id }.toSet()
      if (filters.tags.any { it.id !in ids }) return true
    }
    val place = filters.place
    val countries = options.countries
    if (countries != null && place != null) {
      val country = countries.firstOrNull { it.country == place.country } ?: return true
      val city = place.city
      val cities = country.cities
      if (city != null && cities != null && cities.none { it.city == city }) return true
    }
    return false
  }
}
