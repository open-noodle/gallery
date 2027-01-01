import CoreAPI
import CoreGraphics
import CoreModel
import GalleryImages
import Observation

@MainActor @Observable public final class PeopleCollections {
  private let server: any PeopleCollectionsServer
  private let loader: ImageLoader
  private let report: (String, any Error) -> Void
  private(set) var items: [PeopleCollection]?
  private(set) var busy = false
  private(set) var revision = 0

  public init(_ server: any PeopleCollectionsServer, loader: ImageLoader, report: @escaping (String, any Error) -> Void) {
    self.server = server
    self.loader = loader
    self.report = report
  }

  var canCreate: Bool { items.map { $0.count < PeopleCollection.limit } ?? false }

  func refresh() async {
    guard !busy else { return }
    busy = true
    defer { busy = false }
    do {
      items = try await server.collections()
      revision += 1
    } catch {
      report("load groups", error)
    }
  }

  func cover(_ group: PeopleCollection) async -> CGImage? {
    do {
      guard let id = try await server.cover(of: group), let ref = AssetRef(row: RowKey(server: id), remote: id) else { return nil }
      return try await loader.load(ImageRequest(PhotoFacts(ref: ref), .card, side: 720)).image
    } catch {
      report("load group cover", error)
      return nil
    }
  }

  func add(_ group: PeopleCollection) async -> AppError? {
    guard let items, group.canAdd(to: items) else { return .validation(nil) }
    return await save(items + [group])
  }

  func remove(_ group: PeopleCollection) async -> AppError? {
    guard let items, items.contains(group) else { return .gone }
    return await save(items.filter { $0 != group })
  }

  private func save(_ groups: [PeopleCollection]) async -> AppError? {
    guard !busy else { return .validation(nil) }
    busy = true
    defer { busy = false }
    do {
      items = try await server.saveCollections(groups)
      return items == nil ? .unsupported : nil
    } catch {
      report("save groups", error)
      return error as? AppError ?? .bug(error)
    }
  }
}
