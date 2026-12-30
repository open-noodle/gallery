import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// The user's tags on albums, from the server, and the last answer in the account's `ServerCache`: photo tags are not synced
/// either. Written only while the session that read it is the current one, as `KeptPeopleLists` is.
public struct AlbumTagCalls: AlbumTagsPort {
  static let key = "album-tags"

  private let caller: ApiCaller
  private let cache: any ServerCache
  private let sessions: any SessionPort
  private let session: Session
  private let isOn: @Sendable () -> Bool
  private let onProblem: @Sendable (String, any Error) -> Void

  /// `isOn`: the user has tags turned on.
  public init(
    _ caller: ApiCaller, _ cache: any ServerCache, _ sessions: any SessionPort, _ session: Session, isOn: @escaping @Sendable () -> Bool,
    onProblem: @escaping @Sendable (String, any Error) -> Void = { _, _ in }
  ) {
    self.caller = caller
    self.cache = cache
    self.sessions = sessions
    self.session = session
    self.isOn = isOn
    self.onProblem = onProblem
  }

  public func kept() async -> AlbumTags? {
    guard isOn() else { return nil }
    do {
      guard let text = try await cache.read(session.account, Self.key), isShallowJSON(Data(text.utf8)) else { return nil }
      return (try? JSONDecoder().decode(Document.self, from: Data(text.utf8)))?.tags
    } catch {
      onProblem("album tags cannot be read", error)
      return nil
    }
  }

  public func read() async throws -> AlbumTags? {
    guard isOn() else { return nil }
    do {
      async let tags = ownTags()
      let links: [Tolerant<WireTagAlbums>] = try await caller.fetch(ApiRequest(method: "GET", path: ["tags", "albums"]))
      let now = AlbumTags(try await tags, Dictionary(links.compactMap { $0.value?.link }) { a, _ in a })
      await keep(now)
      return now
    } catch let error as AppError where error.isUnknownRoute {
      // An older server, or stock Immich: `albums` is no tag of theirs.
      await write("")
      return nil
    }
  }

  public func change(
    _ now: AlbumTags, _ album: RemoteId, add: [PhotoTag], new: [String], remove: [RemoteId]
  ) async throws -> AlbumTags {
    let made = new.isEmpty ? [] : try await PhotoFactsCalls(caller).createTags(new)
    if !(add + made).isEmpty { try await send("PUT", album, (add + made).map(\.id)) }
    if !remove.isEmpty { try await send("DELETE", album, remove) }
    let next = now.changing(album, add: add + made, remove: remove)
    await keep(next)
    // A new `Trips/Ski` may have made `Trips` too, which only the list says.
    return new.isEmpty ? next : (try? await read()) ?? next
  }

  private func send(_ method: String, _ album: RemoteId, _ tags: [RemoteId]) async throws {
    let body = try caller.encode(JSONValue.object([
      "albumIds": .array([.string(album.description)]), "tagIds": .array(tags.map { .string($0.description) }),
    ]))
    try await caller.send(ApiRequest(method: method, path: ["tags", "albums"], body: body))
  }

  /// The list also has other people's tags on photos shared through a space; those cannot go on an album.
  private func ownTags() async throws -> [PhotoTag] {
    let me = session.account.userId
    let all: [Tolerant<WireTag>] = try await caller.fetch(ApiRequest(method: "GET", path: ["tags"]))
    return all.compactMap(\.value).filter { $0.ownerId.map { RemoteId($0) == me } ?? true }.compactMap(\.tag)
  }

  private func keep(_ now: AlbumTags) async {
    guard let data = try? JSONEncoder().encode(Document(now)) else { return }
    await write(String(decoding: data, as: UTF8.self))
  }

  private func write(_ text: String) async {
    let cache = cache, account = session.account
    do {
      try await sessions.run(session, work: {}, commit: { try await cache.write(account, Self.key, text) })
    } catch is CancellationError {
    } catch {
      onProblem("album tags cannot be kept", error)
    }
  }

  private struct Document: Codable {
    struct Tag: Codable { var id: RemoteId, value: String, albums: [RemoteId] }
    var all: [Tag]

    init(_ now: AlbumTags) {
      all = now.tags.map { Tag(id: $0.id, value: $0.value, albums: Array(now.albums[$0.id] ?? [])) }
    }

    var tags: AlbumTags {
      AlbumTags(all.map { PhotoTag(id: $0.id, value: $0.value) }, Dictionary(all.map { ($0.id, Set($0.albums)) }) { a, _ in a })
    }
  }
}

struct WireTagAlbums: Decodable {
  var tagId: String
  var albumIds: [String]
  var link: (RemoteId, Set<RemoteId>)? { RemoteId(tagId).map { ($0, Set(albumIds.compactMap(RemoteId.init))) } }
}

extension AppError {
  /// Refused as something the server has never heard of.
  fileprivate var isUnknownRoute: Bool {
    switch self {
    case .gone, .validation, .unsupported: true
    default: false
    }
  }
}
