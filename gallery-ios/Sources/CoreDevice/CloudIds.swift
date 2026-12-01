import CoreAPI
import CoreModel
import Foundation

/// iCloud ids of the photos, for what the server knows of the same photos on other devices (spec finding 6).
///
/// Those the library has only half of are asked about again every time; those it has none of once per process, because without
/// iCloud Photos that is all of them.
public actor CloudIds {
  private let library: any PhotoLibrary
  private let store: any DeviceIndexStore
  private let page: Int
  private var without = Set<DeviceKey>()
  private var incomplete = Set<DeviceKey>()
  private var hasAskedAll = false

  public init(_ library: any PhotoLibrary, _ store: any DeviceIndexStore, page: Int = 500) {
    self.library = library
    self.store = store
    self.page = page
  }

  /// `new` are photos that were just read. Takes over what checksums the server has for them.
  public func resolve(_ new: Set<DeviceKey>) async throws {
    var found = false
    if hasAskedAll {
      let keys = Array(new.union(incomplete))
      for start in stride(from: 0, to: keys.count, by: page) {
        found = try await ask(Array(keys[start..<min(start + page, keys.count)])) || found
      }
    } else {
      var last: DeviceKey?
      while true {
        let keys = try await store.withoutCloudId(after: last, limit: page)
        guard let end = keys.last else { break }
        last = end
        found = try await ask(keys.filter { !without.contains($0) }) || found
      }
      hasAskedAll = true
    }
    if found { try await store.inheritChecksums() }
  }

  private func ask(_ keys: [DeviceKey]) async throws -> Bool {
    if keys.isEmpty { return false }
    try Task.checkCancellation()
    var known: [DeviceKey: String] = [:]
    for (key, id) in try await library.cloudIds(keys) {
      incomplete.remove(key)
      switch id {
      case let .known(id): known[key] = id
      case .incomplete: incomplete.insert(key)
      case .none: without.insert(key)
      }
    }
    try await store.setCloudIds(known)
    return !known.isEmpty
  }
}
