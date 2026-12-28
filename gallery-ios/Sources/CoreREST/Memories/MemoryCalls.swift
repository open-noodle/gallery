import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// A photo as the server named it beside its memory.
struct ServerMemoryPhoto: Hashable, Codable, Sendable {
  var id: RemoteId
  var owner: RemoteId?
  var isVideo = false
  var name = ""
  var createdAt: Int64 = 0
  var localDateTime: Int64?
  var width: Int?
  var height: Int?
  var milliseconds: Int64?
  var isEdited = false
  var hasMotion = false
  var thumbHash: String?
  var city: String?

  var photo: MemoryPhoto? {
    // No row of the database has a high half of its own, so the two never meet.
    let row = RowKey(high: Int64(bitPattern: id.high), low: Int64(bitPattern: id.low))
    guard let ref = AssetRef(row: row, remote: id) else { return nil }
    return MemoryPhoto(
      PhotoFacts(
        ref: ref, owner: owner, kind: isVideo ? .video : .image, name: name, createdAt: createdAt, width: width, height: height,
        milliseconds: milliseconds, isEdited: isEdited, isAnimated: !isVideo && !hasMotion && (milliseconds ?? 0) > 0,
        thumbHash: thumbHash.flatMap { Data(base64Encoded: $0) }.map { [UInt8]($0) }, city: city
      ),
      localDateTime: localDateTime
    )
  }
}

/// A memory as the server sent it. Kept as it is, for a start without the server.
struct ServerMemory: Hashable, Codable, Sendable {
  var id: RemoteId
  var type: String
  /// JSON.
  var data: String
  var isSaved = false
  var memoryAt: Int64 = 0
  var showAt: Int64?
  var hideAt: Int64?
  var seenAt: Int64?
  var photos: [ServerMemoryPhoto]

  /// Photos as they are known here, without those that are no longer to be shown. Nil when none is left.
  func memory(_ known: KnownPhotos) -> Memory? {
    Memory(
      id: id, kind: MemoryKind(named: type), data: Data(data.utf8), isSaved: isSaved, memoryAt: memoryAt, showAt: showAt,
      isSeen: seenAt != nil,
      photos: photos.compactMap { known.gone.contains($0.id) ? nil : known.shown[$0.id] ?? $0.photo }
    )
  }

  /// The server compares with the midnight of the viewer's day, written as if it were UTC. Without an end it does not end.
  func isShown(on day: CalendarDay) -> Bool {
    let midnight = Int64(day.number) * 86_400_000
    return (showAt ?? midnight) <= midnight && (hideAt ?? midnight) >= midnight
  }
}

/// `GET /memories`, read by hand, as everything that older servers answer too: a row without its id is left out, and so is one
/// without photos.
struct MemoryCalls: Sendable {
  static let pageSize = 100
  /// A server that does not know pages would otherwise be asked for ever.
  static let mostPages = 50
  static let mostPhotos = 500
  private static let path = ["memories"]

  let transport: any HTTPTransport

  /// The date alone, Gregorian and in ASCII digits: the server refuses a time. Without one it says everything it ever made, with
  /// all the photos, because it only then asks when a memory ends.
  func lane(_ day: CalendarDay) async throws -> [ServerMemory] {
    try await rows([("for", [day.iso])]).prefix(Self.pageSize).compactMap { Self.memory($0) }
  }

  /// The next page that brings anything. Memories the viewer does not want, or sees no photo of, are missing from a page, so a
  /// short one is not the last (`memory_api.repository.dart`).
  func page(saved: Bool, after cursor: MemoryCursor?) async throws -> (memories: [ServerMemory], next: MemoryCursor?) {
    let total = if let cursor { cursor.total } else { try await total(saved) }
    var page = cursor?.page ?? 1, seen = cursor?.seen ?? []
    while true {
      let answer = try await rows([("page", ["\(page)"]), ("size", ["\(Self.pageSize)"])] + Self.filter(saved))
      let new = answer.prefix(Self.pageSize).compactMap { Self.memory($0) }.filter { seen.insert($0.id).inserted }
      // A server that ignores pages says the same again.
      let repeats = new.isEmpty && answer.contains { Self.id($0["id"]).map { seen.contains($0) } ?? false }
      let isLast = page >= Self.mostPages || repeats || (total.map { page * Self.pageSize >= $0 } ?? answer.isEmpty)
      page += 1
      if isLast { return (new, nil) }
      if !new.isEmpty { return (new, MemoryCursor(page: page, total: total, seen: seen)) }
      try Task.checkCancellation()
    }
  }

  /// Only the owner may, whose memories alone are opened so.
  func update(_ id: RemoteId, _ change: DTO.MemoryUpdateDto) async throws {
    _ = try await transport.execute(ApiRequest(method: "PATCH", path: Self.path + ["\(id)"], body: try JSONEncoder().encode(change)))
  }

  /// Nil where it cannot be had: that only says less about where the end is.
  private func total(_ saved: Bool) async throws -> Int? {
    do {
      let data = try await transport.execute(ApiRequest(method: "GET", path: Self.path + ["statistics"], query: Self.filter(saved)))
      return ((parsedJSON(data) as? [String: Any])?["total"] as? NSNumber)?.intValue
    } catch is CancellationError {
      throw CancellationError()
    } catch {
      return nil
    }
  }

  /// Not asked for, what is yet to be shown comes too.
  private static func filter(_ saved: Bool) -> [(String, [String])] {
    [("isUpcoming", ["false"])] + (saved ? [("isSaved", ["true"])] : [])
  }

  private func rows(_ query: [(String, [String])]) async throws -> [[String: Any]] {
    let data = try await transport.execute(ApiRequest(method: "GET", path: Self.path, query: query))
    guard let list = parsedJSON(data) as? [Any] else { throw AppError.bug(NoList()) }
    return list.compactMap { $0 as? [String: Any] }
  }

  struct NoList: Error {}

  // MARK: Reading

  static func memory(_ json: [String: Any]) -> ServerMemory? {
    guard let id = id(json["id"]) else { return nil }
    var seen: Set<RemoteId> = []
    let photos = (json["assets"] as? [Any] ?? []).compactMap { ($0 as? [String: Any]).flatMap { photo($0) } }
      .filter { seen.insert($0.id).inserted }.prefix(mostPhotos)
    if photos.isEmpty { return nil }
    let data = (json["data"] as? [String: Any]).flatMap { try? JSONSerialization.data(withJSONObject: $0, options: .sortedKeys) }
    return ServerMemory(
      id: id, type: json["type"] as? String ?? "", data: data.map { String(decoding: $0, as: UTF8.self) } ?? "{}",
      isSaved: json["isSaved"] as? Bool ?? false, memoryAt: time(json["memoryAt"]) ?? 0, showAt: time(json["showAt"]),
      hideAt: time(json["hideAt"]), seenAt: time(json["seenAt"]), photos: Array(photos)
    )
  }

  /// Nil for one that is not to be shown.
  private static func photo(_ json: [String: Any]) -> ServerMemoryPhoto? {
    guard let id = id(json["id"]) else { return nil }
    if json["isTrashed"] as? Bool == true { return nil }
    if let visibility = json["visibility"] as? String, visibility != "timeline" { return nil }
    func positive(_ key: String) -> Int? { (json[key] as? NSNumber).map(\.intValue).flatMap { $0 > 0 ? $0 : nil } }
    return ServerMemoryPhoto(
      id: id, owner: self.id(json["ownerId"]), isVideo: json["type"] as? String == "VIDEO",
      name: ServerText.line(json["originalFileName"] as? String), createdAt: time(json["fileCreatedAt"]) ?? 0,
      localDateTime: time(json["localDateTime"]), width: positive("width"), height: positive("height"),
      milliseconds: duration(json["duration"]), isEdited: json["isEdited"] as? Bool ?? false,
      hasMotion: json["livePhotoVideoId"] is String, thumbHash: (json["thumbhash"] as? String).flatMap { $0.count <= 100 ? $0 : nil },
      city: (json["exifInfo"] as? [String: Any]).flatMap { $0["city"] as? String }.map { ServerText.line($0) }.flatMap { $0.isEmpty ? nil : $0 }
    )
  }

  static func id(_ value: Any?) -> RemoteId? { (value as? String).flatMap { RemoteId($0) } }

  /// Milliseconds, and before Immich 3 `H:MM:SS.ffffff`.
  static func duration(_ value: Any?) -> Int64? {
    let most = 7.0 * 86_400_000
    var milliseconds = (value as? NSNumber)?.doubleValue
    if let text = value as? String {
      let parts = text.split(separator: ":", omittingEmptySubsequences: false).map { Double($0) }
      if parts.count == 3, let h = parts[0], let m = parts[1], let s = parts[2] { milliseconds = ((h * 60 + m) * 60 + s) * 1000 }
    }
    guard let milliseconds, milliseconds > 0, milliseconds <= most else { return nil }
    return Int64(milliseconds)
  }

  /// Epoch milliseconds, nil for what is no date. A date alone, or without a zone, is as if it were UTC. By hand: Foundation's
  /// calendar is Julian before 1582, the server's is not.
  static func time(_ value: Any?) -> Int64? {
    guard let text = value as? String,
      let match = text.wholeMatch(of: /(\d{4})-(\d\d)-(\d\d)(?:[T ](\d\d):(\d\d)(?::(\d\d)(?:\.(\d{1,9}))?)?(Z|[+-]\d\d:?\d\d)?)?/)
    else { return nil }
    func number(_ text: Substring?) -> Int { text.flatMap { Int($0) } ?? 0 }
    let month = number(match.2), day = number(match.3), hour = number(match.4), minute = number(match.5), second = number(match.6)
    guard (1...12).contains(month), (1...31).contains(day), hour < 24, minute < 60, second < 61 else { return nil }
    var seconds = CalendarDay(year: number(match.1), month: month, day: day).number * 86_400 + hour * 3600 + minute * 60 + second
    if let zone = match.8, zone != "Z" {
      let digits = zone.dropFirst().filter { $0 != ":" }
      seconds -= (zone.hasPrefix("-") ? -1 : 1) * (number(digits.prefix(2)) * 60 + number(digits.suffix(2))) * 60
    }
    let fraction = match.7.map { number(($0 + "00").prefix(3)) } ?? 0
    return Int64(seconds) * 1000 + Int64(fraction)
  }
}

/// What the server wrote is text like any other of its, in a title too: no line breaks, nothing that turns the direction.
func cleanedText(of json: Data) -> Data {
  guard let object = parsedJSON(json) as? [String: Any] else { return Data("{}".utf8) }
  func clean(_ value: Any) -> Any {
    switch value {
    case let text as String: ServerText.line(text)
    case let list as [Any]: list.map(clean)
    case let object as [String: Any]: object.mapValues(clean)
    default: value
    }
  }
  return (try? JSONSerialization.data(withJSONObject: clean(object), options: .sortedKeys)) ?? Data("{}".utf8)
}
