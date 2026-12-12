// List search (search spec 6.9): on the Albums, Spaces, People and Places lists, Search searches the list. It is not a session:
// what is typed filters the list by fuzzy matching (6.7) in the list's own order, so its sort is kept, and "@" offers the people
// whose tokens narrow it (an album's owner, a space's member).

/// A person a list can be narrowed to, with how many of the list's items are theirs.
public struct ListPerson: Hashable, Sendable, Identifiable {
  public let id: String
  public let name: String
  public let count: Int

  public init(id: String, name: String, count: Int) {
    self.id = id
    self.name = name
    self.count = count
  }
}

/// A person's token in a list's field.
public struct ListToken: Hashable, Sendable, Identifiable {
  public let id: String
  public let name: String

  public init(id: String, name: String) {
    self.id = id
    self.name = name
  }
}

/// What a list's field holds: its tokens, then the text.
public struct ListQuery: Hashable, Sendable {
  public var text: String
  public var tokens: [ListToken]

  public init(text: String = "", tokens: [ListToken] = []) {
    self.text = text
    self.tokens = tokens
  }

  /// "@" typed first: what follows names people to pick, and the list is not matched by it.
  public var people: String? { text.first == "@" ? String(text.dropFirst()) : nil }

  /// What the list's names are matched with.
  public var words: String { people == nil ? text : "" }

  /// Nothing narrows the list.
  public var isEmpty: Bool { tokens.isEmpty && Fuzzy.words(words).isEmpty }

  /// The person's token, once; the "@…" that found them goes.
  public mutating func add(_ person: ListPerson) {
    if !tokens.contains(where: { $0.id == person.id }) { tokens.append(ListToken(id: person.id, name: person.name)) }
    if people != nil { text = "" }
  }

  public mutating func remove(_ id: String) { tokens.removeAll { $0.id == id } }
}

public enum ListMatch {
  /// Those whose names `typed` matches, in the list's own order: matching never re-sorts the list (6.9). With nothing typed,
  /// every one. A typed text must match within one of the names.
  public static func kept<T>(_ items: [T], _ typed: String, names: (T) -> [String]) -> [T] {
    guard !Fuzzy.words(typed).isEmpty else { return items }
    return items.filter { item in names(item).contains { Fuzzy.score($0, typed) != nil } }
  }

  /// "@": the people not chosen yet whose name matches what follows it, the best match first, then those with more items.
  /// Nothing without "@".
  public static func people(_ all: [ListPerson], _ query: ListQuery) -> [ListPerson] {
    guard let typed = query.people else { return [] }
    let chosen = Set(query.tokens.map(\.id))
    let left = all.filter { !chosen.contains($0.id) }
    // With nothing after "@", the most items first; a name typed ranks by the match before the count.
    let byCount = left.enumerated().sorted { ($0.element.count, -$0.offset) > ($1.element.count, -$1.offset) }.map(\.element)
    return Fuzzy.ranked(byCount, typed, name: \.name, count: \.count)
  }

  /// Each person once, with how many items are theirs, by name.
  public static func people<T>(_ items: [T], _ whose: (T) -> [ListToken]) -> [ListPerson] {
    var names: [String: String] = [:], counts: [String: Int] = [:]
    for item in items {
      for token in Set(whose(item)) {
        names[token.id] = token.name
        counts[token.id, default: 0] += 1
      }
    }
    return names.map { ListPerson(id: $0.key, name: $0.value, count: counts[$0.key] ?? 0) }
      .sorted { ($0.name.lowercased(), $0.id) < ($1.name.lowercased(), $1.id) }
  }
}

extension ListMatch {
  /// What "@" shows above the field: the people to pick, as typing's rows (6.7), each adding its token; `counted` is the string
  /// key that says how many of the list are theirs ("3 albums"). Nothing without "@", or with nobody left.
  public static func sections(_ all: [ListPerson], _ query: ListQuery, counted: String) -> [TypingSection] {
    let picked = people(all, query)
    guard !picked.isEmpty else { return [] }
    let items = picked.map { person in
      TypingItem(
        id: "list-person-\(person.id)", title: .plain(.verbatim(person.name)), subtitle: .counted(counted, person.count),
        icon: .symbol("person.crop.circle"),
        primary: .addFilter(.people, WidgetOption(id: person.id, label: .verbatim(person.name), count: person.count)))
    }
    return [TypingSection(id: "list-people", title: .plain(.key("people")), style: .list, items: items, canClear: false)]
  }
}

/// The people page's search: by name, those without a name only while nothing is typed, in the page's order.
public func peopleMatching(_ people: [Person], _ typed: String) -> [Person] {
  ListMatch.kept(people, typed) { $0.hasName ? [$0.name] : [] }
}

/// The places page's search: a city by its own name or by its country's ("countries and cities", 6.9).
public func placesMatching(_ places: [Place], _ typed: String) -> [Place] {
  ListMatch.kept(places, typed) { [$0.city] + ($0.country.map { [$0] } ?? []) }
}
