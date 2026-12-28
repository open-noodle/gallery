import CoreAPI
import CoreModel

/// Memories that do not change, for the bench app, which is outside the package and cannot make live values.
public struct FixedMemories: Memories {
  public let isOn = LiveValue(true)
  public let lane: LiveValue<[Memory]?>
  private let all: [Memory]
  private let failsAfter: Int?
  private let pageSize: Int
  private let spaces: [RemoteId: RemoteId]

  /// `failsAfter`: that many pages of the list come from the server, and no more.
  public init(_ all: [Memory], lane: [Memory]? = nil, failsAfter: Int? = nil, pageSize: Int = 100, spaces: [RemoteId: RemoteId] = [:]) {
    self.all = all
    self.lane = LiveValue(lane ?? all)
    self.failsAfter = failsAfter
    self.pageSize = pageSize
    self.spaces = spaces
  }

  public func refresh() {}

  public func page(saved: Bool, after cursor: MemoryCursor?) async throws -> MemoryPage {
    let page = cursor?.page ?? 0
    if let failsAfter, page >= failsAfter { throw AppError.unreachable }
    let list = all.filter { !saved || $0.isSaved }, start = min(page * pageSize, list.count), end = min(start + pageSize, list.count)
    return MemoryPage(Array(list[start..<end]), next: end < list.count ? MemoryCursor(page: page + 1, total: list.count, seen: []) : nil)
  }

  public func synced(saved: Bool) async -> [Memory] { all.prefix(3).filter { !saved || $0.isSaved } }
  public func one(_ id: RemoteId) async -> Memory? { all.first { $0.id == id } }
  public func markSeen(_: RemoteId) async {}
  public func setSaved(_: RemoteId, _: Bool) async -> Bool { true }
  public func space(of photo: MemoryPhoto) async -> RemoteId? { photo.id.flatMap { spaces[$0] } }
}
