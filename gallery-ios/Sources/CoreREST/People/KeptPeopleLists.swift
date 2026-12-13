import CoreAPI
import CoreModel
import Foundation

/// People lists in the account's `ServerCache`, one document per space and filter. Written only while the session that read them
/// is the current one, so that a list read before a sign-out never comes back after it.
public struct KeptPeopleLists: KeptPeople {
  /// A list larger than this is not kept: about 20,000 people.
  static let mostBytes = 8 << 20

  private let cache: any ServerCache
  private let sessions: any SessionPort
  private let session: Session
  private let onProblem: @Sendable (String, any Error) -> Void

  public init(
    _ cache: any ServerCache, _ sessions: any SessionPort, _ session: Session,
    onProblem: @escaping @Sendable (String, any Error) -> Void = { _, _ in }
  ) {
    self.cache = cache
    self.sessions = sessions
    self.session = session
    self.onProblem = onProblem
  }

  /// `people/everybody/all`, `people/<space>/pets`.
  static func key(_ space: RemoteId?, _ filter: PeopleFilter) -> String {
    "people/\(space?.description ?? "everybody")/\(filter.rawValue)"
  }

  public func list(_ space: RemoteId?, _ filter: PeopleFilter) async -> KeptPeopleList? {
    let text: String?
    do {
      text = try await cache.read(session.account, Self.key(space, filter))
    } catch {
      onProblem("people cannot be read", error)
      return nil
    }
    guard let data = text.map({ Data($0.utf8) }), isShallowJSON(data) else { return nil }
    return try? JSONDecoder().decode(KeptPeopleList.self, from: data)
  }

  public func keep(_ list: KeptPeopleList, _ space: RemoteId?, _ filter: PeopleFilter) async {
    guard let data = try? JSONEncoder().encode(list), data.count <= Self.mostBytes else { return }
    await write(String(decoding: data, as: UTF8.self), space, filter)
  }

  /// An empty document reads as none.
  public func forget(_ space: RemoteId?, _ filter: PeopleFilter) async { await write("", space, filter) }

  private func write(_ text: String, _ space: RemoteId?, _ filter: PeopleFilter) async {
    let cache = cache, account = session.account, key = Self.key(space, filter)
    do {
      try await sessions.run(session, work: {}, commit: { try await cache.write(account, key, text) })
    } catch is CancellationError {
    } catch {
      onProblem("people cannot be kept", error)
    }
  }
}
