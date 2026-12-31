@testable import CoreModel
import Foundation
import Testing

/// The typing panel: its sections and rows, what Return runs, what an effect does to the search, and the widgets' suggestions
/// (gallery-android/fixtures/search_typing).
struct SearchTypingFixtureTests {
  static let suite = Fixtures.suite("search_typing")
  static let functions: Set<String> = ["sectionIds", "section", "sections", "returnEffect", "prefixes", "apply", "submit", "asks", "suggest"]

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for (at, step) in c.steps.enumerated() {
      let input = Self.suite.filled(step.input) as! [String: Any]
      #expect(jsonText(Self.run(step.fn, input)) == jsonText(step.expected), "step \(at + 1), \(step.fn)")
    }
  }

  static func run(_ fn: String, _ input: [String: Any]) -> Any? {
    let registry = TypingRegistry.standard, text = input["text"] as? String ?? ""
    let context = Self.context(input["context"] as? [String: Any] ?? [:])
    switch fn {
    case "sectionIds": return ["ids": registry.sections(text, context).map(\.id)]
    case "sections": return ["sections": registry.sections(text, context).map { section($0, input, context.words) }]
    case "section":
      let list = registry.sections(text, context), only = input["only"] as! String
      return ["section": (only == "last" ? list.last : list.first { $0.id == only }).map { section($0, input, context.words) as Any } ?? NSNull()]
    case "returnEffect": return ["effect": effect(registry.returnEffect(text, context))]
    case "prefixes": return ["chars": registry.prefixes.map { "\($0.char)" }, "labels": registry.prefixes.map(\.label)]
    case "submit":
      var state = SearchState()
      state.submit(text)
      return ["query": typed(state).map { $0 as Any } ?? NSNull()]
    case "asks": return ["asks": target(input["target"] as! [Any]).asks]
    case "apply":
      let fixed = (input["fixed"] as? String).map { SearchPerson(filterId: $0, name: "") }
      var state = SearchState(), applied: [Bool] = [], states: [[String: Any]] = []
      for o in input["effects"] as! [[String: Any]] {
        let effect: TypingEffect = (o["recall"] as? [String: Any]).map { .recall(SearchRecent(Self.state($0))) } ?? Self.effect(o["effect"] as! String)
        applied.append(state.apply(effect, fixed: fixed))
        states.append(Self.state(state))
      }
      return ["applied": applied, "states": states]
    case "suggest":
      let words = Self.words(input["words"]), options = Self.options(input["options"], nil), name = input["widget"] as! String
      let widgets = name == "all" ? SearchWidget.all : [SearchWidgetID(rawValue: name)!.descriptor]
      return ["rows": rows(widgets.flatMap { $0.suggest(text, options, words) }, input["rows"] as! [String], words)]
    default: preconditionFailure("no function \(fn)")
    }
  }

  // MARK: What the fixture says

  static func words(_ names: Any?) -> TypingWords {
    let names = names as? [String: String] ?? [:]
    return TypingWords(name: { text in
      switch text {
      case let .verbatim(name): name
      case let .key(key): names[key] ?? key
      case let .stars(n): "\(n) stars"
      case let .date(date): SearchWords.date(date)
      }
    })
  }

  static func options(_ lists: Any?, _ later: Any?) -> SearchOptions {
    var options = SearchOptions()
    for part in [lists, later].compactMap({ $0 as? [String: Any] }) { options.merge(SearchWords.part(part)) }
    return options
  }

  static func target(_ e: [Any]) -> TypingTarget {
    let n = e[1] as! Int
    return e[0] as! String == "results" ? .results(n) : .selection(n)
  }

  /// A search as a user would have made it.
  static func state(_ o: [String: Any]) -> SearchState {
    var state = SearchState()
    for p in o["people"] as? [[String]] ?? [] {
      let profile = p.count > 2 ? PersonProfile(id: p[2], kind: .person) : nil
      state.filters.toggle(SearchPerson(filterId: p[0], name: p[1], profile: profile))
    }
    for t in o["tags"] as? [[String]] ?? [] { state.filters.toggle(SearchTag(id: t[0], value: t[1])) }
    if let place = o["place"] as? [String] { state.filters.place = SearchPlace(country: place[0], city: place.count > 1 ? place[1] : nil) }
    if let only = o["favoritesOnly"] as? Bool { state.filters.favoritesOnly = only }
    if let query = o["query"] as? String { state.submit(query) }
    return state
  }

  static func actions(_ listed: Any?, _ offer: Any?) -> [TypingAction] {
    let listed = (listed as? [[String: Any]] ?? []).map { o -> TypingAction in
      let title = (o["title"] as! String).split(separator: " ", maxSplits: 1).map(String.init)
      let targets: [String: TypingAction.Target] = ["selection": .selection, "results": .results, "none": .none]
      let pages: [String: Route] = ["open settings": .settings, "open trash": .photoList(.trash)]
      let needsWrite = o["offered"] as? String == "notReadOnly"
      return TypingAction(
        o["id"] as! String, title: { title[0] == "counted" ? .counted(title[1], $0.total ?? 0) : .plain(.key(title[1])) }, icon: "circle",
        target: targets[o["target"] as! String]!, isDestructive: o["destructive"] as? Bool == true,
        isOffered: { !needsWrite || !$0.isReadOnly }, effect: (o["effect"] as? String).map { .open(pages[$0]!) })
    }
    guard let offer = offer as? [[String: Any]] else { return listed }
    return TypingAction.selection(offer.map {
      SelectionActionEntry(
        $0["id"] as! String, title: .verbatim($0["title"] as! String), icon: "circle", isDestructive: $0["destructive"] as? Bool == true,
        needsServer: $0["needsServer"] as? Bool ?? true)
    }) + listed.filter { $0.target != .selection }
  }

  static func context(_ c: [String: Any]) -> TypingContext {
    var context = TypingContext(scope: SearchWords.scope(c["scope"] as? String ?? "photos"), words: words(c["words"]))
    if let state = c["state"] as? [String: Any] { context.state = Self.state(state) }
    if c["server"] as? String != "none" {
      context.server = SearchServer(
        isGallery: true, hasOptions: true, localTakenRange: true, features: c["smartSearch"] as? Bool == false ? [] : ["smartSearch"])
    }
    context.options = options(c["options"], c["merge"])
    context.scopes = (c["scopes"] as? [[String: Any]] ?? []).map {
      SearchScopeEntry(
        SearchWords.scope($0["scope"] as! String), name: $0["name"] as! String, count: $0["count"] as! Int, canAdd: $0["canAdd"] as? Bool == true)
    }
    for op in (c["recents"] as? [String: Any])?["ops"] as? [[String: Any]] ?? [] {
      if let search = op["record"] as? [String: Any] { context.recents.record(state(search)) }
      if let scope = op["opened"] as? String { context.recents.opened(SearchWords.scope(scope)) }
      if op["clear"] != nil { context.recents.clear() }
    }
    context.selected = c["selected"] as? Int ?? 0
    let adds: [String: AddToPicker] = [
      "none": .none, "albumsOnly": .albumsOnly, "albumsAndSpaces": .albumsAndSpaces, "albumsAndOtherSpaces": .albumsAndOtherSpaces,
    ]
    context.adds = adds[c["adds"] as? String ?? "none"]!
    context.panel = (c["panel"] as? [String: Any]).map { TypingSubpanel($0["id"] as! String, target: target($0["target"] as! [Any])) }
    context.total = c["total"] as? Int
    context.isOffline = c["isOffline"] as? Bool == true
    context.isReadOnly = c["isReadOnly"] as? Bool == true
    context.actions = actions(c["actions"], c["selectionOffer"])
    context.runnable = Set((c["runnable"] as? [String] ?? []).flatMap { name -> [String] in
      switch name {
      case "*actions": context.actions.map(\.id)
      case "*panels": Array(TypingSubpanel.all)
      default: [name]
      }
    })
    context.back = (c["back"] as? String).map { SearchWords.scope($0) }
    context.backName = c["backName"] as? String
    return context
  }

  /// Options by their id alone.
  static func effect(_ text: String) -> TypingEffect {
    let parts = text.split(separator: " ", maxSplits: 2).map(String.init), rest = text.split(separator: " ", maxSplits: 1).last.map(String.init)!
    return switch parts[0] {
    case "addFilter": .addFilter(SearchWidgetID(rawValue: parts[1])!, WidgetOption(id: parts[2], label: .verbatim(parts[2])))
    case "lookLike": .lookLike(rest)
    case "fileName": .fileName(rest)
    case "moveScope": .moveScope(SearchWords.scope(rest))
    case "action": .action(rest)
    default: preconditionFailure("no effect \(text)")
    }
  }

  // MARK: What the app says, as the fixture writes it

  static func effect(_ effect: TypingEffect?) -> Any {
    switch effect {
    case nil: NSNull()
    case let .addFilter(widget, option): "addFilter \(widget.rawValue) \(option.id)"
    case let .lookLike(text): "lookLike \(text)"
    case let .fileName(text): "fileName \(text)"
    case .recall: "recall"
    case let .moveScope(scope): "moveScope \(SearchWords.scope(scope))"
    case .back: "back"
    case .open(.settings): "open settings"
    case .open(.photoList(.trash)): "open trash"
    case let .open(route): "open \(route)"
    case let .action(id): "action \(id)"
    case let .subpanel(id): "subpanel \(id)"
    case let .type(text): "type \(text)"
    case let .addTo(scope): "addTo \(SearchWords.scope(scope))"
    case let .create(name): "create \(name)"
    case .closePanel: "closePanel"
    }
  }

  private static func typed(_ state: SearchState) -> String? { if case let .text(text) = state.query { text } else { nil } }

  static func state(_ state: SearchState) -> [String: Any] {
    var out: [String: Any] = [:]
    let filters = state.filters
    if !filters.people.isEmpty { out["people"] = filters.people.map(\.filterId) }
    if !filters.tags.isEmpty { out["tags"] = filters.tags.map(\.id) }
    if let place = filters.place { out["place"] = [place.country, place.city].compactMap { $0 } }
    if let date = filters.date { out["date"] = SearchWords.date(date) }
    if filters.favoritesOnly { out["favoritesOnly"] = true }
    if let name = filters.text.fileName { out["fileName"] = name }
    if let text = typed(state) { out["query"] = text }
    if state.sort != .newest { out["order"] = "\(state.sort)" }
    return out
  }

  private static func raw(_ text: WidgetText) -> String {
    switch text {
    case let .verbatim(text): "verbatim \(text)"
    case let .key(key): "key \(key)"
    case let .stars(n): "stars \(n)"
    case let .date(date): "date \(SearchWords.date(date))"
    }
  }

  static func raw(_ text: TypingText?) -> Any {
    switch text {
    case nil: NSNull()
    case let .plain(text): raw(text)
    case let .joined(texts): "joined " + texts.map(raw).joined(separator: " · ")
    case let .counted(key, n): "counted \(key) \(n)"
    case let .looksLike(text): "looksLike \(text)"
    case let .backTo(name): "backTo \(raw(name))"
    case let .named(key, name): "named \(key) \(name)"
    }
  }

  static func title(_ text: TypingText, _ words: TypingWords) -> String {
    switch text {
    case let .plain(text): words.name(text)
    case let .joined(texts): texts.map(words.name).joined(separator: " · ")
    case let .counted(key, n): "\(words.name(.key(key))) \(n)"
    case let .looksLike(text): "looks like \(text)"
    case let .backTo(name): "Back to \(words.name(name))"
    case let .named(key, name): "\(words.name(.key(key))) “\(name)”"
    }
  }

  private static func icon(_ icon: TypingIcon) -> String {
    switch icon {
    case .symbol: "symbol"
    case let .face(_, isPet): isPet ? "pet" : "face"
    case let .cover(_, _, isSpace): isSpace ? "cover space" : "cover album"
    }
  }

  private static func field(_ row: TypingItem, _ name: String, _ words: TypingWords) -> Any {
    switch name {
    case "title": title(row.title, words)
    case "subtitle": raw(row.subtitle)
    case "primary": effect(row.primary)
    case "secondary": row.secondary.map { effect($0) }
    case "count": row.count.map { $0 as Any } ?? NSNull()
    case "icon": icon(row.icon)
    case "name": row.name.map { $0 as Any } ?? NSNull()
    case "greyed": row.isGreyed
    case "chosen": row.isChosen
    case "here": row.isHere
    case "return": row.isReturn
    case "destructive": row.isDestructive
    default: preconditionFailure("no row field \(name)")
    }
  }

  /// One field is written bare; several as an object without the empty ones.
  static func rows(_ items: [TypingItem], _ fields: [String], _ words: TypingWords) -> [Any] {
    items.map { row in
      if fields.count == 1 { return field(row, fields[0], words) }
      return Dictionary(uniqueKeysWithValues: fields.map { ($0, field(row, $0, words)) }).filter { _, value in
        !(value is NSNull) && value as? Bool != false && (value as? [Any])?.isEmpty != true
      }
    }
  }

  private static func section(_ section: TypingSection, _ input: [String: Any], _ words: TypingWords) -> [String: Any] {
    var out: [String: Any] = [:]
    for name in input["show"] as? [String] ?? [] {
      switch name {
      case "id": out[name] = section.id
      case "title": out[name] = raw(section.title)
      case "style": out[name] = "\(section.style)"
      case "canClear": out[name] = section.canClear
      case "canClose": out[name] = section.canClose
      default: preconditionFailure("no section field \(name)")
      }
    }
    if let fields = input["rows"] as? [String] { out["rows"] = rows(section.items, fields, words) }
    return out
  }
}
