import CoreAPI
import CoreModel
import Foundation

/// The recent searches earlier versions kept in the account's `ServerCache`. They are no longer shown, so what is left of them is
/// erased, once, while the session is the current one.
public enum OldSearchRecents {
  static let key = "search/recents"

  /// The cache cannot take one document out: an empty one is all that stays.
  public static func erase(_ cache: any ServerCache, _ sessions: any SessionPort, _ session: Session) async throws {
    let account = session.account
    guard let text = try await cache.read(account, key), !text.isEmpty else { return }
    _ = try await sessions.run(session, work: {}, commit: { try await cache.write(account, key, "") })
  }
}
