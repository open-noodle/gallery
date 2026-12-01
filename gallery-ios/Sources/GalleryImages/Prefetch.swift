import CoreAPI
import CoreModel
import Foundation

/// The newest thumbnails, put on the disk while that costs nothing, so that they are there without a server (Android spec 4.12).
public struct Prefetch: Sendable {
  public static let most = 5_000
  static let batch = 100
  /// The size a screen of the usual density asks for.
  static let side = 320

  private let loader: ImageLoader
  private let facts: @Sendable ([RowKey]) async throws -> [RowKey: PhotoFacts]
  /// On the charger, on a network that costs nothing, with a server that answers.
  private let isAllowed: @Sendable () async -> Bool

  public init(
    _ loader: ImageLoader, facts: @escaping @Sendable ([RowKey]) async throws -> [RowKey: PhotoFacts],
    isAllowed: @escaping @Sendable () async -> Bool
  ) {
    self.loader = loader
    self.facts = facts
    self.isAllowed = isAllowed
  }

  /// The newest of `snapshot`, two at a time. Returns how many came, when all are there, it is not allowed any more, or the server
  /// stopped answering.
  public func run(_ snapshot: IndexSnapshot) async -> Int {
    let count = min(snapshot.count, Self.most)
    var came = 0
    for start in stride(from: 0, to: count, by: Self.batch) {
      let keys = (start..<min(start + Self.batch, count)).filter { snapshot.tile($0).contains(.onServer) }.map { snapshot.key($0) }
      guard let found = try? await facts(keys) else { return came }
      var wanted = keys.compactMap { found[$0] }[...]
      while !wanted.isEmpty {
        guard !Task.isCancelled, await isAllowed() else { return came }
        let pair = wanted.prefix(2)
        wanted = wanted.dropFirst(2)
        let results = await withTaskGroup(of: Bool?.self) { group in
          for one in pair { group.addTask { await keep(one) } }
          return await group.reduce(into: []) { $0.append($1) }
        }
        came += results.filter { $0 == true }.count
        if results.contains(nil) { return came }
      }
    }
    return came
  }

  /// Nil when the server does not answer; one that is missing stops nothing.
  private func keep(_ facts: PhotoFacts) async -> Bool? {
    let request = ImageRequest(facts, .cell, side: Self.side)
    // What the device has is there without a server anyway.
    guard case .server? = loader.first(request) else { return false }
    do {
      return try await loader.keep(request)
    } catch {
      return error is CancellationError || ImageError(error) == .unavailable || ImageError(error) == .over ? nil : false
    }
  }
}
