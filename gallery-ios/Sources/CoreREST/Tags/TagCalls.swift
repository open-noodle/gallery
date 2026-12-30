import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// The Tags page's calls, and their last answers in the account's `ServerCache`. Written only while the session that read them
/// is the current one, as `KeptPeopleLists` is.
public struct TagCalls: TagsPort {
  static let listKey = "tags"
  static func photosKey(_ tag: String) -> String { "tags/photos/\(tag)" }
  /// Not kept beyond this: about 200,000 photos of one tag.
  static let mostBytes = 8 << 20
  /// Years asked for at once.
  static let atOnce = 4

  private let caller: ApiCaller
  private let cache: any ServerCache
  private let sessions: any SessionPort
  private let session: Session
  private let isGallery: @Sendable () -> Bool?
  private let onProblem: @Sendable (String, any Error) -> Void

  /// `isGallery`: not stock Immich; nil while nothing is known of the server.
  public init(
    _ caller: ApiCaller, _ cache: any ServerCache, _ sessions: any SessionPort, _ session: Session,
    isGallery: @escaping @Sendable () -> Bool?, onProblem: @escaping @Sendable (String, any Error) -> Void = { _, _ in }
  ) {
    self.caller = caller
    self.cache = cache
    self.sessions = sessions
    self.session = session
    self.isGallery = isGallery
    self.onProblem = onProblem
  }

  public func kept() async -> TagList? {
    guard let kept: [KeptTag] = await read(Self.listKey) else { return nil }
    return TagList(kept.map { TagEntry($0.value, ids: $0.ids, count: $0.count, cover: $0.cover) })
  }

  public func read() async throws -> TagList {
    let now = try await list()
    await keep(now.all.map { KeptTag(value: $0.value, ids: $0.ids, count: $0.count, cover: $0.cover) }, Self.listKey)
    return now
  }

  private func list() async throws -> TagList {
    do {
      let all: [Tolerant<WireTagOverview>] = try await caller.fetch(ApiRequest(method: "GET", path: ["tags", "overview"]))
      return TagList(all.compactMap { $0.value?.entry })
    } catch let error as AppError where error.isUnknownRoute {
      // An older server or stock Immich, where `overview` is no tag's id: the names alone.
      let all: [Tolerant<WireTag>] = try await caller.fetch(ApiRequest(method: "GET", path: ["tags"]))
      var ids: [String: [RemoteId]] = [:]
      for tag in all.compactMap({ $0.value?.tag }) { ids[tag.value, default: []].append(tag.id) }
      return TagList(ids.map { TagEntry($0.key, ids: $0.value) })
    }
  }

  public func keptPhotos(_ tag: String) async -> [RemoteId]? { await read(Self.photosKey(tag)) }

  public func photos(_ tag: String, ids: [RemoteId]) async throws -> [RemoteId] {
    guard let isGallery = isGallery() else { throw AppError.unreachable }
    let photos: [RemoteId]
    if isGallery {
      let scope: Query = [("tagIds", ids.map(\.description)), ("withSharedSpaces", ["true"])]
      do {
        photos = try await named(by: scope)
      } catch AppError.validation {
        // Up to 6.0.0 a server takes no shared spaces without a visibility.
        photos = try await named(by: scope + [("visibility", ["timeline"])])
      }
    } else {
      // Stock Immich knows one tag at a time, and would ignore `tagIds` and answer with the whole library.
      var all: [RemoteId] = []
      for id in ids { all += try await named(by: [("tagId", [id.description])]) }
      photos = all
    }
    var seen: Set<RemoteId> = []
    let once = photos.filter { seen.insert($0).inserted }
    await keep(once, Self.photosKey(tag))
    return once
  }

  private typealias Query = [(String, [String])]

  /// By year, a few at a time; a server that knows no years answers by month.
  private func named(by scope: Query) async throws -> [RemoteId] {
    let sized = scope + [("bucketSize", ["year"])]
    let buckets: [Tolerant<WireBucket>] = try await caller.fetch(ApiRequest(method: "GET", path: ["timeline", "buckets"], query: sized))
    let names = buckets.compactMap { $0.value?.timeBucket }
    return try await withThrowingTaskGroup(of: (Int, [RemoteId]).self) { group in
      var next = names.enumerated().makeIterator(), all = Array(repeating: [RemoteId](), count: names.count)
      func ask(_ at: Int, _ bucket: String) {
        group.addTask { [caller] in
          let answer: WireBucketIds = try await caller.fetch(
            ApiRequest(method: "GET", path: ["timeline", "bucket"], query: sized + [("timeBucket", [bucket])]))
          return (at, answer.id.compactMap(RemoteId.init))
        }
      }
      for _ in 0..<Self.atOnce { if let (at, bucket) = next.next() { ask(at, bucket) } }
      while let (at, ids) = try await group.next() {
        all[at] = ids
        if let (at, bucket) = next.next() { ask(at, bucket) }
      }
      return all.flatMap { $0 }
    }
  }

  private func read<T: Decodable>(_ key: String) async -> T? {
    do {
      guard let text = try await cache.read(session.account, key), isShallowJSON(Data(text.utf8)) else { return nil }
      return try? JSONDecoder().decode(T.self, from: Data(text.utf8))
    } catch {
      onProblem("tags cannot be read", error)
      return nil
    }
  }

  private func keep(_ value: some Encodable, _ key: String) async {
    guard let data = try? JSONEncoder().encode(value), data.count <= Self.mostBytes else { return }
    let cache = cache, account = session.account, text = String(decoding: data, as: UTF8.self)
    do {
      try await sessions.run(session, work: {}, commit: { try await cache.write(account, key, text) })
    } catch is CancellationError {
    } catch {
      onProblem("tags cannot be kept", error)
    }
  }

  private struct KeptTag: Codable {
    var value: String, ids: [RemoteId], count: Int?, cover: RemoteId?
  }
}

struct WireTagOverview: Decodable {
  var value: String
  var tagIds: [String]
  var assetCount: Int?
  var coverAssetId: String?
  var entry: TagEntry {
    TagEntry(value, ids: tagIds.compactMap(RemoteId.init), count: assetCount, cover: coverAssetId.flatMap(RemoteId.init))
  }
}

private struct WireBucket: Decodable { var timeBucket: String }
private struct WireBucketIds: Decodable { var id: [String] }

extension AppError {
  /// Refused as something the server has never heard of.
  fileprivate var isUnknownRoute: Bool {
    switch self {
    case .gone, .validation, .unsupported: true
    default: false
    }
  }
}
