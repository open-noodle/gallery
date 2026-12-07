// The sources and prefixes typing starts with (search spec 6.7, 6.7.2). App and other features add actions through the context
// and sources through the registry; nothing here names a widget: the Filters section is the catalogue's `suggest`.

extension TypingRegistry {
  /// Filters at most (6.7).
  public static let mostFilters = 4
  /// Albums and spaces while typing, the top hit included.
  public static let mostScopes = 4
  /// Actions while typing; `>` lists them all.
  public static let mostActions = 3

  public static var standard: TypingRegistry {
    TypingRegistry(
      sources: [
        selection, recent, opened, topHit, filters, searchIn, scopes, actions, goTo, smart, people, tags, pickAlbum, pickSpace,
        createAlbum, exists,
      ],
      prefixes: [
        TypingPrefix("@", label: "people", sources: ["people"]),
        TypingPrefix("#", label: "tags", sources: ["tags"]),
        TypingPrefix("/", label: "albums", sources: ["searchIn", "scopes"]),
        TypingPrefix(">", label: "actions", sources: ["actions", "goTo"]),
      ]
    )
  }

  // MARK: Before typing

  /// With photos selected: the first four of their actions, and More actions, which types `>`.
  static let selection = TypingSource(
    "selection", order: 0, title: { .counted("selected_count", $0.selected) }, shows: [.empty]
  ) { _, context in
    guard context.selected > 0 else { return [] }
    let offered = context.actions.filter { $0.target == .selection && $0.offered(context) }.prefix(4).map { item($0, context) }
    var more = TypingItem(id: "more", title: .plain(.key("search_more_actions")), icon: .symbol("ellipsis.circle"), primary: .type(">"))
    more.name = nil
    return offered + [more]
  }

  /// The last ten searches, without counts; one whose people, places or tags are not in the loaded lists is greyed.
  static let recent = TypingSource(
    "recent", order: 5, title: { _ in .plain(.key("recent")) }, shows: [.empty], canClear: true
  ) { _, context in
    context.recents.searches.enumerated().map { at, recent in
      var texts = SearchWidget.all.flatMap { $0.tokens(recent.filters) }.map(\.text)
      if case let .text(query) = recent.query { texts.insert(.verbatim("“\(query)”"), at: 0) }
      var row = TypingItem(id: "recent-\(at)", title: .joined(texts), icon: .symbol("clock"), primary: .recall(recent))
      row.isGreyed = isMissing(recent.filters, from: context.options)
      return row
    }
  }

  /// The two albums or spaces opened last.
  static let opened = TypingSource(
    "opened", order: 8, title: { _ in .plain(.key("search_recently_opened")) }, shows: [.empty]
  ) { _, context in
    let entries = context.recents.openedScopes.compactMap { scope in context.scopes.first { $0.scope == scope } }
    return entries.prefix(2).map { scopeItem($0, context) }
  }

  // MARK: While typing

  /// The best album or space, from three letters (6.7).
  static let topHit = TypingSource(
    "topHit", order: 0, title: { _ in .plain(.key("search_top_hit")) }, shows: [.typed], style: .card
  ) { query, context in
    guard query.has(3), let best = scopeMatches(query.text, context, keepCurrent: true).first else { return [] }
    var card = scopeItem(best, context)
    if best.scope == context.scope {
      card.isHere = true
      card.primary = nil
    }
    return [card]
  }

  /// The union of every widget's `suggest`, ranked by the fuzzy score, then count; at most four.
  static let filters = TypingSource(
    "filters", order: 10, title: { _ in .plain(.key("filters")) }, shows: [.typed]
  ) { query, context in
    guard let server = context.server else { return [] }
    let shown = context.state.widgets(in: context.scope, on: server, options: context.options, wholeScope: nil).map(\.id)
    let all = shown.flatMap { $0.descriptor.suggest(query.text, context.options, context.words, filters: context.state.filters) }
    return Array(rank(all).prefix(mostFilters))
  }

  /// Under `/`, before the albums and spaces (6.8): the Library, when not in it, and the page the search moved on from, when
  /// there is one and it is not the Library. Each keeps the filters; the text never narrows them.
  static let searchIn = TypingSource(
    "searchIn", order: 15, title: { _ in .plain(.key("search_keeping_filters")) }, shows: []
  ) { _, context in
    var rows: [TypingItem] = []
    let inLibrary: Bool = if case .photos = context.scope { true } else { false }
    if !inLibrary {
      var library = TypingItem(
        id: "scope-library", title: .plain(.key("library")), subtitle: .plain(.key("search_all_your_photos")),
        icon: .symbol("photo.on.rectangle.angled"), primary: .moveScope(.photos()))
      library.name = nil
      rows.append(library)
    }
    if let back = context.back {
      let isLibrary: Bool = if case .photos = back { true } else { false }
      if !isLibrary || inLibrary {
        let name = context.backName.map(WidgetText.verbatim)
          ?? context.scopes.first { $0.scope == back || $0.scope == back.listed }.map { .verbatim($0.name) } ?? back.word
        rows.append(TypingItem(id: "scope-back", title: .backTo(name), icon: .symbol(back.symbol), primary: .back))
      }
    }
    return rows.map { row in
      guard let effect = row.primary, !context.canRun(effect) else { return row }
      var greyed = row
      greyed.primary = nil
      greyed.isGreyed = true
      return greyed
    }
  }

  /// Albums and spaces after the top hit; under `/`, every one but the page's own.
  static let scopes = TypingSource(
    "scopes", order: 20, title: { _ in .plain(.key("search_albums_and_spaces_title")) }, shows: [.typed]
  ) { query, context in
    if query.mode == .prefix("/") {
      return scopeMatches(query.text, context, keepCurrent: false).map { scopeItem($0, context) }
    }
    var found = scopeMatches(query.text, context, keepCurrent: true)
    if query.has(3), !found.isEmpty { found.removeFirst() }
    return found.filter { $0.scope != context.scope }.prefix(mostScopes - 1).map { scopeItem($0, context) }
  }

  /// From two letters, at most three; under `>`, every one offered.
  static let actions = TypingSource(
    "actions", order: 30, title: { _ in .plain(.key("actions")) }, shows: [.typed]
  ) { query, context in
    let isAll = query.mode == .prefix(">")
    guard isAll || query.has(2) else { return [] }
    let offered = context.actions.filter { $0.offered(context) && (!isAll || $0.target != .none) }
    let found = actionMatches(offered, query.text, context)
    return isAll ? found : Array(found.prefix(mostActions))
  }

  /// Under `>` with nothing selected: the Library's pages to go to.
  static let goTo = TypingSource("goTo", order: 40, title: { _ in .plain(.key("search_go_to")) }, shows: []) { query, context in
    actionMatches(context.actions.filter { $0.target == .none && $0.offered(context) }, query.text, context)
  }

  /// "Photos that look like …", always, once text is typed (owner, 2026-12-05). Where the server has smart search off, or has
  /// not said yet, it is greyed and runs nothing, Return included; once the server has said so, it says why (spec 8: server
  /// gates fail closed).
  static let smart = TypingSource("smart", order: 90, title: { _ in nil }, shows: [.typed]) { query, context in
    var item = TypingItem(id: "smart", title: .looksLike(query.text), icon: .symbol("magnifyingglass"), primary: .lookLike(query.text))
    if context.server?.hasSmartSearch != true {
      item.primary = nil
      item.isGreyed = true
      if context.server != nil { item.subtitle = .plain(.key("cmdk_smart_unavailable")) }
    }
    return [item]
  }

  // MARK: Pickers (6.7.1)

  /// "‹ Add 12 photos to": a new album, by the typed name where no album has it, then the albums the photos may go to,
  /// narrowed by the text. An album of exactly that name comes first, and Return adds to it.
  static let pickAlbum = TypingSource(
    "pickAlbum", order: 0, title: { .counted("search_add_photos_to", $0.target.count) }, shows: [],
    panel: TypingSubpanel.pickAlbum
  ) { query, context in
    let albums = targets(query.text, context, spaces: false)
    var rows = albums.map { targetItem($0, context) }
    let exact = albums.first { Fuzzy.isSame($0.name, query.text) }
    if let exact, let at = rows.firstIndex(where: { $0.primary == .addTo(exact.scope) }) {
      rows[at].isReturn = true
      rows.insert(rows.remove(at: at), at: 0)
    }
    guard context.canRun(.create("")) else { return rows }
    if query.mode == .empty {
      var new = TypingItem(id: "newAlbum", title: .plain(.key("search_new_album")), icon: .symbol("plus"),
                           primary: .subpanel(TypingSubpanel.createAlbum))
      new.name = nil
      return [new] + rows
    }
    guard exact == nil else { return rows }
    var new = TypingItem(
      id: "newAlbum", title: .named("search_new_album_named", query.text), subtitle: .counted("search_with_photos", context.target.count),
      icon: .symbol("plus"), primary: .create(query.text))
    new.isReturn = true
    return [new] + rows
  }

  /// "‹ Add 12 photos to": the spaces the viewer may add to, without the one searched in.
  static let pickSpace = TypingSource(
    "pickSpace", order: 0, title: { .counted("search_add_photos_to", $0.target.count) }, shows: [],
    panel: TypingSubpanel.pickSpace
  ) { query, context in
    var rows = targets(query.text, context, spaces: true).map { targetItem($0, context) }
    if let exact = rows.firstIndex(where: { row in
      context.scopes.contains { "scope-\($0.scope)" == row.id && Fuzzy.isSame($0.name, query.text) }
    }) {
      rows[exact].isReturn = true
    }
    return rows
  }

  /// The new album: the typed text is its name, "with N photos", and Create, which Return runs. Nothing typed creates
  /// nothing.
  static let createAlbum = TypingSource(
    "createAlbum", order: 0, title: { _ in .plain(.key("new_album")) }, shows: [], style: .form, panel: TypingSubpanel.createAlbum
  ) { query, context in
    let n = context.target.count
    guard query.mode == .typed else {
      var empty = TypingItem(id: "create", title: .plain(.key("album_name")), subtitle: .counted("search_with_photos", n),
                             icon: .symbol("rectangle.stack.badge.plus"), primary: nil)
      empty.isGreyed = true
      return [empty]
    }
    var row = TypingItem(
      id: "create", title: .plain(.verbatim(query.text)), subtitle: .counted("search_with_photos", n),
      icon: .symbol("rectangle.stack.badge.plus"), primary: .create(query.text))
    if !context.canRun(row.primary!) {
      row.primary = nil
      row.isGreyed = true
    }
    row.isReturn = row.primary != nil
    return [row]
  }

  /// Under the new album: an album that already has its name, to add to instead. Creating stays: the server allows two
  /// albums of a name.
  static let exists = TypingSource(
    "exists", order: 10, title: { _ in .plain(.key("search_album_exists")) }, shows: [], panel: TypingSubpanel.createAlbum
  ) { query, context in
    guard query.mode == .typed else { return [] }
    return targets(query.text, context, spaces: false).filter { Fuzzy.isSame($0.name, query.text) }.map { targetItem($0, context) }
  }

  /// Albums or spaces the photos of the picker may go to, narrowed by `text`.
  private static func targets(_ text: String, _ context: TypingContext, spaces: Bool) -> [SearchScopeEntry] {
    let list = context.scopes.filter { $0.isSpace == spaces && context.canAdd(to: $0) }
    if Fuzzy.words(text).isEmpty { return list }
    return Fuzzy.ranked(list, text, name: \.name, count: \.count)
  }

  private static func targetItem(_ entry: SearchScopeEntry, _ context: TypingContext) -> TypingItem {
    var row = TypingItem(
      id: "scope-\(entry.scope)", title: .plain(.verbatim(entry.name)),
      subtitle: .counted(entry.isSpace ? "search_kind_space" : "search_kind_album", entry.count),
      icon: .cover(entry.cover, color: entry.color, isSpace: entry.isSpace), primary: .addTo(entry.scope))
    row.name = nil
    if !context.canRun(.addTo(entry.scope)) || context.isOffline {
      row.primary = nil
      row.isGreyed = true
    }
    return row
  }

  // MARK: Prefixes

  /// `@`: people only, with their faces and counts.
  static let people = TypingSource("people", order: 10, title: { _ in .plain(.key("people")) }, shows: []) { query, context in
    listed(.people, query, context)
  }

  /// `#`: tags only.
  static let tags = TypingSource("tags", order: 10, title: { _ in .plain(.key("tags")) }, shows: []) { query, context in
    listed(.tags, query, context)
  }

  // MARK: Helpers

  /// Every option of one widget under its prefix, all of them before anything follows it.
  private static func listed(_ id: SearchWidgetID, _ query: TypingQuery, _ context: TypingContext) -> [TypingItem] {
    guard let server = context.server, context.state.widgets([id], in: context.scope, on: server, options: context.options,
      wholeScope: nil).first != nil else { return [] }
    let widget = id.descriptor
    if Fuzzy.words(query.text).isEmpty { return widget.suggestAll(context.options, context.words, filters: context.state.filters) }
    return rank(widget.suggest(query.text, context.options, context.words, filters: context.state.filters))
  }

  /// Best score first, then the most photos, then as listed.
  static func rank(_ items: [TypingItem]) -> [TypingItem] {
    items.enumerated().sorted { a, b in
      let sa = a.element.score ?? FuzzyScore(prefixes: 0, exact: 0), sb = b.element.score ?? FuzzyScore(prefixes: 0, exact: 0)
      if sa != sb { return sa > sb }
      let ca = a.element.count ?? 0, cb = b.element.count ?? 0
      if ca != cb { return ca > cb }
      return a.offset < b.offset
    }.map(\.element)
  }

  private static func scopeMatches(_ text: String, _ context: TypingContext, keepCurrent: Bool) -> [SearchScopeEntry] {
    let list = keepCurrent ? context.scopes : context.scopes.filter { $0.scope != context.scope }
    if Fuzzy.words(text).isEmpty { return list }
    return Fuzzy.ranked(list, text, name: \.name, count: \.count)
  }

  static func scopeItem(_ entry: SearchScopeEntry, _ context: TypingContext) -> TypingItem {
    var row = TypingItem(
      id: "scope-\(entry.scope)", title: .plain(.verbatim(entry.name)),
      subtitle: .counted(entry.isSpace ? "search_kind_space" : "search_kind_album", entry.count),
      icon: .cover(entry.cover, color: entry.color, isSpace: entry.isSpace), primary: .moveScope(entry.scope)
    )
    if !context.canRun(.moveScope(entry.scope)) {
      row.primary = nil
      row.isGreyed = true
    }
    // "+ N": the selection into it, where it may go (6.7).
    if context.selected > 0, context.panel == nil, context.canAdd(to: entry), context.canRun(.addTo(entry.scope)) {
      row.secondary = [.addTo(entry.scope)]
    }
    return row
  }

  private static func actionMatches(_ actions: [TypingAction], _ text: String, _ context: TypingContext) -> [TypingItem] {
    let typed = !Fuzzy.words(text).isEmpty
    return actions.compactMap { action -> TypingItem? in
      let row = item(action, context)
      guard typed else { return row }
      let names = [plainWords(row.title, context)] + action.keywords
      guard let score = names.compactMap({ Fuzzy.score($0, text) }).max() else { return nil }
      var scored = row
      scored.score = score
      return scored
    }.enumerated().sorted { a, b in
      let sa = a.element.score ?? FuzzyScore(prefixes: 0, exact: 0), sb = b.element.score ?? FuzzyScore(prefixes: 0, exact: 0)
      return sa != sb ? sa > sb : a.offset < b.offset
    }.map(\.element)
  }

  static func item(_ action: TypingAction, _ context: TypingContext) -> TypingItem {
    var row = TypingItem(id: "action-\(action.id)", title: action.title(context), icon: .symbol(action.icon), primary: action.effect)
    row.isDestructive = action.isDestructive
    // Offline when it needs the server: listed, greyed, saying why, and a tap does nothing. One nobody runs is not offered.
    if context.isOffline && action.needsServer {
      row.isGreyed = true
      row.primary = nil
      row.subtitle = .plain(.key("search_action_offline"))
    }
    return row
  }

  /// The words an action is found by, in the reader's language: its title without its number.
  private static func plainWords(_ title: TypingText, _ context: TypingContext) -> String {
    switch title {
    case let .plain(text): context.words.name(text)
    case let .joined(texts): texts.map(context.words.name).joined(separator: " ")
    case let .counted(key, _): context.words.name(.key(key))
    case let .looksLike(text): text
    case let .backTo(name): context.words.name(name)
    case let .named(key, name): "\(context.words.name(.key(key))) \(name)"
    }
  }

  /// Someone or something of the recent is not in the lists loaded; a list not loaded tells nothing.
  private static func isMissing(_ filters: SearchFilters, from options: SearchOptions) -> Bool {
    let lists = options.lists
    if let people = lists.people {
      let ids = Set(people.map(\.person.filterId))
      if filters.people.contains(where: { !ids.contains($0.filterId) }) { return true }
    }
    if let tags = lists.tags {
      let ids = Set(tags.map(\.tag.id))
      if filters.tags.contains(where: { !ids.contains($0.id) }) { return true }
    }
    if let countries = lists.countries, let place = filters.place {
      guard let country = countries.first(where: { $0.name == place.country }) else { return true }
      if let city = place.city, let cities = country.cities, !cities.contains(where: { $0.name == city }) { return true }
    }
    return false
  }
}
