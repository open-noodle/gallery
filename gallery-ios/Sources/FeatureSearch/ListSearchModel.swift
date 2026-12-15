import CoreModel
import Foundation
import GalleryStrings
import Observation
import UITimeline

/// What App gives a list's search for one list page: the list's own model holds what is typed, and filters.
@MainActor public struct ListSearchPort {
  /// What the field holds, as the list's model has it.
  public var query: () -> ListQuery
  public var set: (ListQuery) -> Void
  /// Whom "@" offers: an album's owners, a space's members. Nil for a list without "@".
  public var people: (() -> [ListPerson])?
  /// The string key that says how many of the list are someone's: "3 albums".
  public var counted: String
  public var placeholder: StringKey
  /// A token's words: the name, or "with Anna".
  public var token: (ListToken, Strings) -> String
  public var start: () -> Void
  public var end: () -> Void

  public init(
    query: @escaping () -> ListQuery, set: @escaping (ListQuery) -> Void, people: (() -> [ListPerson])?, counted: String,
    placeholder: StringKey, token: @escaping (ListToken, Strings) -> String = { token, _ in token.name },
    start: @escaping () -> Void, end: @escaping () -> Void
  ) {
    self.query = query
    self.set = set
    self.people = people
    self.counted = counted
    self.placeholder = placeholder
    self.token = token
    self.start = start
    self.end = end
  }
}

/// The field of a list's search: not a session. It follows the list the shell searches, sends what is typed
/// to the list's model through its port, lists the people "@" offers as typing's rows, and ✕ asks the shell to end it.
@MainActor @Observable
public final class ListSearchModel {
  /// The list searched; nil when none is.
  public private(set) var route: Route?
  /// Its page is on top: an item opened from it covers it until Back.
  public private(set) var isShown = false
  /// The keyboard is up. It opens with the search, and stays down once an item covered the list.
  public var isTyping = false
  @ObservationIgnored public var port: (Route) -> ListSearchPort? = { _ in nil }
  /// ✕: the shell ends the list's search.
  @ObservationIgnored public var close: () -> Void = {}
  @ObservationIgnored private var current: ListSearchPort?

  public init() {}

  /// The shell's list search is now `route`, shown or covered.
  public func change(to route: Route?, shown: Bool) {
    if route != self.route {
      current?.end()
      self.route = route
      current = route.flatMap(port)
      current?.start()
      // The keyboard opens at once.
      isTyping = current != nil && shown
    } else if !shown {
      isTyping = false
    }
    isShown = current != nil && shown
  }

  public var placeholder: StringKey? { current?.placeholder }

  private var query: ListQuery { current?.query() ?? ListQuery() }

  /// What is typed after the tokens.
  public var text: String {
    get { query.text }
    set {
      var q = query
      q.text = newValue
      if q != query { current?.set(q) }
    }
  }

  public var tokens: [ListToken] { query.tokens }

  /// The list has people for "@": the field offers the prefix.
  public var hasPeople: Bool { route != nil && current?.people != nil }

  /// A token's words, as its list says them.
  public func words(_ token: ListToken, _ tr: Strings) -> String { current?.token(token, tr) ?? token.name }

  /// "@": the people to pick, as typing's rows.
  public var sections: [TypingSection] {
    guard let current, let people = current.people else { return [] }
    return ListMatch.sections(people(), query, counted: current.counted)
  }

  /// A row was tapped: a person's token.
  @discardableResult public func perform(_ effect: TypingEffect) -> Task<Void, Never>? {
    guard case let .addFilter(_, option) = effect, case let .verbatim(name) = option.label else { return nil }
    var q = query
    q.add(ListPerson(id: option.id, name: name, count: option.count ?? 0))
    current?.set(q)
    return nil
  }

  /// A token was taken out of the field.
  public func remove(_ id: String) {
    var q = query
    q.remove(id)
    current?.set(q)
  }

  /// The field's ✕: every token goes, in one change.
  public func removeAll() {
    var q = query
    for token in tokens { q.remove(token.id) }
    current?.set(q)
  }

  /// Return: "@" with one person left picks them, and the keyboard stays; otherwise the keyboard goes. True when it goes.
  @discardableResult public func submit() -> Bool {
    if query.people != nil {
      let rows = sections.first?.items ?? []
      if rows.count == 1, let pick = rows.first?.primary { perform(pick) }
      return false
    }
    return true
  }

  public func closeSearch() { close() }
}
