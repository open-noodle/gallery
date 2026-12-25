import CoreModel
import Foundation
import Observation

/// What an action on photos came to, in words: the toast says it; done, the selection clears and the picker closes.
public struct SearchActOutcome: Hashable, Sendable {
  public let text: String
  public let isDone: Bool

  public init(_ text: String, isDone: Bool) {
    self.text = text
    self.isDone = isDone
  }
}

/// What runs actions on photos from the field: App's, through the same ports the album and space
/// pickers use. Without one, what needs it is greyed.
@MainActor public struct SearchActs {
  /// The photos of a target: the selection's, server rows included, or every result ("Add all" loads them).
  public var photos: ((TypingTarget) async -> [AssetRef])?
  /// Into a named album or space; a new album with a name (C8).
  public var addToAlbum: (([AssetRef], RemoteId) async -> SearchActOutcome)?
  public var addToSpace: (([AssetRef], RemoteId) async -> SearchActOutcome)?
  public var createAlbum: (([AssetRef], String) async -> SearchActOutcome)?
  /// Above `TypingTarget.askAbove` results, before loading them all: true to go on.
  public var ask: (Int) async -> Bool = { _ in true }
  /// The app's toast.
  public var say: (String) -> Void = { _ in }
  /// What to say of selected photos that could not be read, and so were not acted on: never skipped in silence.
  public var missing: (Int) -> String? = { _ in nil }
  /// Done with the selection: it clears.
  public var done: () -> Void = {}

  public init() {}
}

/// Typing in the field: what is typed, the panel's list over what is already loaded, the recent searches,
/// and what a row does. The open search's filters belong to the session; a row changes them through `change`.
@MainActor @Observable
public final class TypingModel {
  /// What is in the field, after its tokens.
  public var text = ""
  public private(set) var recents = SearchRecents()
  /// Where the sources and prefixes come from; features add theirs here (6.7.2).
  @ObservationIgnored public var registry = TypingRegistry.standard
  /// The actions offered: App registers the results actions and Go to, and the selection's (6.7.1).
  @ObservationIgnored public var actions: [TypingAction] = []
  /// The albums and spaces search can move to, as App lists them; read while typing so that they follow their lists.
  @ObservationIgnored public var scopes: () -> [SearchScopeEntry] = { [] }
  /// Asks for those lists, when typing opens: their pages may not have read them yet.
  @ObservationIgnored public var readScopes: () async -> Void = {}
  /// The reader's names of string keys and months, for matching (`TypingWords`).
  @ObservationIgnored public var words = TypingWords.plain
  /// Writes the recents to the account's cache.
  @ObservationIgnored public var keep: (SearchRecents) -> Void = { _ in }
  /// The session's: what a row changes in the search.
  @ObservationIgnored public var change: ((inout SearchSession) -> Void) -> Void = { _ in }
  /// Which spaces the timeline shows, for the people a recent brings into this scope.
  @ObservationIgnored public var spaces: () -> SearchSpaces = { SearchSpaces() }
  /// A recent's people this scope cannot take were dropped: App says so, as on a move.
  @ObservationIgnored public var dropped: (SearchFilters, SearchScope) -> Void = { _, _ in }

  // The effects a row asks of App. Nil: the row is greyed.

  /// Moves the search into an album or a space, or to the Library.
  @ObservationIgnored public var moveScope: ((SearchScope) -> Void)?
  /// Back to the page the search moved on from ("Back to …").
  @ObservationIgnored public var back: (() -> Void)?
  /// Goes to a page; the search ends.
  @ObservationIgnored public var open: ((Route) -> Void)?
  /// Runs an action or opens its subpanel, by id.
  @ObservationIgnored public var runs: [String: () -> Void] = [:]
  /// The selection's actions, as its bar offers them now, and where it may go (6.7.1).
  @ObservationIgnored public var selectionActions: () -> [TypingAction] = { [] }
  /// Runs one of the selection's actions by its entry's id, as its bar does.
  @ObservationIgnored public var runSelection: ((String) -> Void)?
  @ObservationIgnored public var adds: () -> AddToPicker = { .none }
  /// Adding to albums and spaces, creating an album (C8).
  @ObservationIgnored public var acts = SearchActs()
  /// An action is done with: the keyboard goes and the results show.
  @ObservationIgnored public var finished: () -> Void = {}
  /// A picker or the new album's name stands in for the list (6.7.1).
  public private(set) var panel: TypingSubpanel?
  /// Photos are being put somewhere: the picker waits.
  public private(set) var isActing = false

  public init() {}

  /// The recents kept for the account, read when it signs in. Recents recorded before they came (a search ended within the
  /// first moments) are newer, and stand.
  public func restore(_ kept: SearchRecents) {
    guard recents == SearchRecents() else { return }
    recents = kept
  }

  /// The session went from `was` to `now`: a search that ended or moved is a recent. The field empties when it ends.
  public func follow(from was: SearchSession?, to now: SearchSession?) {
    let before = recents
    recents.follow(from: was, to: now)
    if recents != before { keep(recents) }
    if now == nil {
      text = ""
      panel = nil
    }
  }

  /// An album or a space was opened: "Recently opened".
  public func opened(_ scope: SearchScope) {
    let before = recents
    recents.opened(scope)
    if recents != before { keep(recents) }
  }

  /// The ids of the selection's actions, before their entries' (`TypingAction.selection`).
  static let selectionPrefix = "selection:"

  /// Nothing is typed and no picker stands in for the list: the quick filters stay above the field.
  public var isUntouched: Bool { text.isEmpty && panel == nil }

  /// The keyboard went: a picker gives way to the list for next time.
  public func closePanel() { if panel != nil { panel = nil } }

  /// Typing opened: the lists it moves to are followed until it closes, so that an album made meanwhile is there to find.
  public func opened() {
    if following == nil { following = Task { [readScopes] in await readScopes() } }
  }

  /// Typing closed: text typed and not run goes with the keyboard, so that the field never shows words the results do not
  /// follow; the tokens stay. Where the photos were only scrolled the text stays too (`keepsText`). The lists are let go. Each
  /// opening used to start following them for ever, and every leftover read each album and space again at every change of the
  /// database, slowing every page opened after it.
  public func closed(keepsText: Bool = false) {
    if !keepsText { text = "" }
    following?.cancel()
    following = nil
  }

  @ObservationIgnored private var following: Task<Void, Never>?

  public func clearRecents() {
    recents.clear()
    keep(recents)
  }

  /// What the sources match against now.
  public func context(
    _ session: SearchSession, options: SearchOptions, server: SearchServer?, selected: Int = 0, total: Int? = nil,
    fixed: SearchPerson? = nil, isOffline: Bool = false, isReadOnly: Bool = false, backName: String? = nil
  ) -> TypingContext {
    var c = TypingContext(scope: session.scope, words: words)
    c.state = session.state
    c.server = server
    c.options = options
    c.scopes = scopes()
    c.recents = recents
    c.selected = selected
    c.total = total
    c.fixed = fixed
    c.isOffline = isOffline
    c.isReadOnly = isReadOnly
    c.actions = (selected > 0 ? selectionActions() : []) + actions
    c.adds = selected > 0 ? adds() : .none
    c.panel = panel
    let pickers: [String?] = acts.photos == nil ? [] : [
      acts.addToAlbum.map { _ in TypingSubpanel.pickAlbum }, acts.addToSpace.map { _ in TypingSubpanel.pickSpace },
      acts.createAlbum.map { _ in TypingSubpanel.createAlbum },
    ]
    c.runnable = Set(runs.keys).union(
      ([moveScope.map { _ in "moveScope" }, back.map { _ in "back" }, open.map { _ in "open" }] + pickers).compactMap { $0 })
    if runSelection != nil { c.runnable.formUnion(c.actions.map(\.id).filter { $0.hasPrefix(Self.selectionPrefix) }) }
    c.back = session.trail.last?.scope
    c.backName = backName
    return c
  }

  public func sections(_ context: TypingContext) -> [TypingSection] { registry.sections(text, context) }

  /// A row was tapped. A filter, a recent or "Photos that look like" changes the search and empties the field; the
  /// keyboard stays for more. A picker opens on the photos `context` acts on; adding and creating run on them, and the task
  /// returned ends when the toast has said how it went.
  @discardableResult
  public func perform(_ effect: TypingEffect, fixed: SearchPerson? = nil, context: TypingContext? = nil) -> Task<Void, Never>? {
    let target = panel?.target ?? context?.target ?? .selection(0)
    switch effect {
    case .addFilter, .lookLike:
      change { $0.state.apply(effect, fixed: fixed) }
      text = ""
    case .recall:
      // A recent keeps no scope: its people are translated to this one, as a move would.
      var dropped = SearchFilters(), into: SearchScope?
      let spaces = spaces()
      change { session in
        session.state.apply(effect, fixed: fixed)
        let moved = session.state.filters.moved(
          from: nil, to: session.scope, isQuery: session.state.isQueryMode, spaces: spaces, keepsFixed: true)
        session.state.filters = moved.kept
        (dropped, into) = (moved.dropped, session.scope)
      }
      text = ""
      if let into, !dropped.people.isEmpty { self.dropped(dropped, into) }
    case let .type(typed): text = typed
    case let .moveScope(scope): moveScope?(scope)
    case .back: back?()
    case let .open(route): open?(route)
    case let .action(id):
      text = ""
      if id.hasPrefix(Self.selectionPrefix), let runSelection {
        runSelection(String(id.dropFirst(Self.selectionPrefix.count)))
      } else {
        runs[id]?()
      }
    case let .subpanel(id):
      guard TypingSubpanel.all.contains(id) else {
        runs[id]?()
        return nil
      }
      // From the album picker, "New album…" keeps what was typed as the name; from the list, the text found the action.
      if panel == nil { text = "" }
      panel = TypingSubpanel(id, target: target)
    case .closePanel:
      panel = nil
      text = ""
    case let .addTo(scope):
      guard case let id? = scope.addId else { return nil }
      let add = scope.isSpaceScope ? acts.addToSpace : acts.addToAlbum
      guard let add else { return nil }
      return act(target) { await add($0, id) }
    case let .create(name):
      guard let create = acts.createAlbum else { return nil }
      return act(target) { await create($0, name) }
    }
    return nil
  }

  /// Puts the photos of `target` somewhere: more than `askAbove` results are asked about first. The toast says how it went;
  /// done, the picker closes, the selection clears, the keyboard goes and the search stays (6.7.1). Otherwise all stays, to
  /// try again.
  private func act(_ target: TypingTarget, _ run: @escaping ([AssetRef]) async -> SearchActOutcome) -> Task<Void, Never>? {
    guard !isActing, let photos = acts.photos else { return nil }
    isActing = true
    let acts = acts
    return Task {
      defer { isActing = false }
      if target.asks, await !acts.ask(target.count) { return }
      let refs = await photos(target)
      let unread = if case .selection = target { max(0, target.count - refs.count) } else { 0 }
      let left = unread > 0 ? acts.missing(unread) : nil
      guard !refs.isEmpty else {
        if let left { acts.say(left) }
        return
      }
      let outcome = await run(refs)
      acts.say([outcome.text, left].compactMap { $0 }.joined(separator: ". "))
      guard outcome.isDone else { return }
      panel = nil
      text = ""
      if case .selection = target { acts.done() }
      finished()
    }
  }

  /// Return: the one exact suggestion, else "Photos that look like". True when something ran, so that
  /// the keyboard goes and the results show; on a prefix with nothing exact, nothing runs.
  @discardableResult public func returnKey(_ context: TypingContext) -> Bool {
    guard let effect = registry.returnEffect(text, context) else { return false }
    perform(effect, fixed: context.fixed, context: context)
    // A picker stays up while its photos are put somewhere; the toast says when.
    if case .addTo = effect { return false }
    if case .create = effect { return false }
    return true
  }
}
