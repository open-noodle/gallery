import CoreAPI
import CoreModel
import Foundation

/// The recent searches and the albums and spaces opened last (search spec 6.7), in the account's `ServerCache`: one list for
/// every page, per account. Written only while the session that read them is the current one, as `KeptPeopleLists` is, so
/// that what one account searched never shows to the next.
public struct KeptSearchRecents: Sendable {
  static let key = "search/recents"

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

  /// None where nothing was kept, or what was kept cannot be read.
  public func read() async -> SearchRecents {
    do {
      let text = try await cache.read(session.account, Self.key)
      // Too deep to be read at all is none, as the people lists.
      guard let text, isShallowJSON(Data(text.utf8)) else { return SearchRecents() }
      return SearchRecents.read(text)
    } catch {
      onProblem("search recents cannot be read", error)
      return SearchRecents()
    }
  }

  public func keep(_ recents: SearchRecents) async {
    guard let text = recents.text else { return }
    let cache = cache, account = session.account
    do {
      try await sessions.run(session, work: {}, commit: { try await cache.write(account, Self.key, text) })
    } catch is CancellationError {
    } catch {
      onProblem("search recents cannot be kept", error)
    }
  }
}
