import Foundation

// Which list of people a page shows (22.1): the server's, with what was synced only where that cannot mislead. Android's
// `peopleList`, case for case.

/// What a server list said last, and whether it is being read again.
public struct ServerSaid<Value: Sendable>: Sendable {
  public var value: Value?
  /// When the server said it, in milliseconds.
  public var readAt: Int64?
  public var isRefreshing: Bool
  /// Why it could not be read anew.
  public var error: AppError?
  /// `value` is the device's copy of an answer of an earlier run, not one of this run.
  public var isKept: Bool

  public init(_ value: Value? = nil, readAt: Int64? = nil, isRefreshing: Bool = false, error: AppError? = nil, isKept: Bool = false) {
    self.value = value
    self.readAt = readAt
    self.isRefreshing = isRefreshing
    self.error = error
    self.isKept = isKept
  }
}

public enum PeopleOrigin: Sendable {
  /// There is none yet.
  case nowhere
  /// The server's, as it was last.
  case server
  /// As they were synced: the viewer's own, where space people are missing and pets cannot be told apart, or a space's.
  case device
}

public struct PeopleList: Sendable {
  public var people: [Person]
  public var origin: PeopleOrigin
  public var readAt: Int64?
  public var isRefreshing: Bool
  public var error: AppError?

  public init(
    _ people: [Person] = [], origin: PeopleOrigin = .nowhere, readAt: Int64? = nil, isRefreshing: Bool = false,
    error: AppError? = nil
  ) {
    self.people = people
    self.origin = origin
    self.readAt = readAt
    self.isRefreshing = isRefreshing
    self.error = error
  }

  /// There is nothing to show instead.
  public var isMissing: Bool { origin == .nowhere && error != nil && !isRefreshing }
  /// Shown, but the server could not be asked again.
  public var isStale: Bool { origin != .nowhere && error != nil }
}

/// What the server confirmed at `at`, until a list read later says it itself.
public struct PersonEdit: Hashable, Sendable {
  public var at: Int64
  public var name: String?
  public var birthDate: BirthDay?

  public init(at: Int64, name: String? = nil, birthDate: BirthDay? = nil) {
    self.at = at
    self.name = name
    self.birthDate = birthDate
  }

  public func on(_ person: Person) -> Person {
    var p = person
    if let name { p.name = name }
    if let birthDate { p.birthDate = birthDate }
    return p
  }

  public func then(_ later: PersonEdit) -> PersonEdit {
    PersonEdit(at: later.at, name: later.name ?? name, birthDate: later.birthDate ?? birthDate)
  }

  /// Only over a list that is older than the edit.
  public func applies(after readAt: Int64?) -> Bool { readAt.map { at >= $0 } ?? true }
}

/// What the server said last counts, however old. Before it ever did, what was synced is better than nothing: the viewer's own
/// people, or with `space` that space's, where the server syncs them (row 22.5). Not under a filter: the viewer's own cannot be
/// told from pets, and a space's are not told from the kinds of animal that are no pets. Only when the server cannot be asked
/// they are shown all the same, because an empty page would look like a loss; a space's are then told apart by what they are.
/// A space's people as synced are newer than the device's copy of an answer of an earlier run, and show over it; `everybody` is
/// then the space's own unfiltered list.
public func peopleList(
  space: RemoteId?, query: PeopleQuery, server: ServerSaid<[Person]>, everybody: ServerSaid<[Person]>?, own: [Person]?,
  edits: [PersonRef: PersonEdit] = [:]
) -> PeopleList {
  func list(_ people: [Person], _ origin: PeopleOrigin, _ readAt: Int64? = nil) -> PeopleList {
    let edited = people.map { p in edits[p.ref].flatMap { $0.applies(after: readAt) ? $0.on(p) : nil } ?? p }
    return PeopleList(
      sortedPeople(edited, by: query.sort) { $0.order }, origin: origin, readAt: readAt, isRefreshing: server.isRefreshing,
      error: server.error)
  }
  // Shown before the server answers: not an empty page while it is asked.
  let synced = own.flatMap { !$0.isEmpty || server.error != nil ? $0 : nil }
  if let said = server.value {
    if space != nil, server.isKept, query.filter == .all, let synced { return list(synced, .device) }
    return list(said, .server, server.readAt)
  }
  let nothing = PeopleList(isRefreshing: server.isRefreshing, error: server.error)
  if query.filter == .all { return synced.map { list($0, .device) } ?? nothing }
  if server.error == nil { return nothing }
  let pets = query.filter == .pets
  let known = everybody?.value?.filter { $0.isPet == pets }
  if let known, !known.isEmpty { return list(known, .server, everybody?.readAt) }
  if let own { return list(space != nil ? own.filter { $0.isPet == pets } : own, .device) }
  return nothing
}
