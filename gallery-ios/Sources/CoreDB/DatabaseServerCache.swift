import CoreAPI
import CoreModel
import Foundation

public struct DatabaseServerCache: ServerCache {
  private let db: CoreDatabase
  private let now: @Sendable () -> Int64

  public init(_ db: CoreDatabase, now: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }) {
    self.db = db
    self.now = now
  }

  public func read(_ account: AccountKey, _ key: String) async throws -> String? {
    try await db.read { try $0.serverDocument(key, of: account) }
  }

  public func write(_ account: AccountKey, _ key: String, _ value: String) async throws {
    try await db.write { try $0.setServerDocument(key, of: account, to: value, now: now()) }
  }

  public func clear(_ account: AccountKey) async throws { try await db.write { try $0.clearServerDocuments(of: account) } }
}
