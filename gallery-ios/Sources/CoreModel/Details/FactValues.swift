import Foundation

// The values the details edit (23), in the server's words. Pure.

/// A date and time as it was on the clock where the photo was taken, with that place's offset from UTC.
public struct TakenAt: Hashable, Sendable {
  public var year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int
  /// Seconds east of UTC.
  public var offset: Int

  public init(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0, offset: Int) {
    self.year = year
    self.month = month
    self.day = day
    self.hour = hour
    self.minute = minute
    self.second = second
    self.offset = offset
  }

  /// `instant` on the clock of `offset`.
  public init(instantMillis: Int64, offset: Int) {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    let wall = Date(timeIntervalSince1970: Double(instantMillis) / 1000 + Double(offset))
    let c = calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: wall)
    self.init(
      year: c.year ?? 1970, month: c.month ?? 1, day: c.day ?? 1, hour: c.hour ?? 0, minute: c.minute ?? 0, second: c.second ?? 0,
      offset: offset)
  }

  /// `2024-05-01T13:45:00+02:00`, what the Flutter picker sends as `dateTimeOriginal`. By hand, so that no language changes
  /// its digits.
  public var wire: String {
    func two(_ n: Int) -> String { n < 10 ? "0\(n)" : "\(n)" }
    let y = String(year), yyyy = String(repeating: "0", count: max(0, 4 - y.count)) + y
    let sign = offset < 0 ? "-" : "+", minutes = abs(offset) / 60
    return "\(yyyy)-\(two(month))-\(two(day))T\(two(hour)):\(two(minute)):\(two(second))\(sign)\(two(minutes / 60)):\(two(minutes % 60))"
  }

  /// The instant, in milliseconds.
  public var instantMillis: Int64 {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    let wall = calendar.date(from: DateComponents(year: year, month: month, day: day, hour: hour, minute: minute, second: second))
    return Int64(((wall?.timeIntervalSince1970 ?? 0) - Double(offset)) * 1000)
  }
}

/// `Asia/Hong_Kong`, `UTC+08:00`, `UTC-5`, as the server keeps a photo's zone. Nil for what is neither.
public func timeZone(named name: String) -> TimeZone? {
  if let match = name.wholeMatch(of: /(?i)(?:utc|gmt)(?:([+-])(\d{1,2})(?::(\d{2}))?)?/) {
    let hours = match.2.flatMap { Int($0) } ?? 0, minutes = match.3.flatMap { Int($0) } ?? 0
    return TimeZone(secondsFromGMT: (match.1 == "-" ? -1 : 1) * (hours * 3600 + minutes * 60))
  }
  return TimeZone(identifier: name)
}

/// Where the date picker opens: the time the file says, in the zone it names, else in the zone of this device
/// (`edit_datetime.action.dart`).
public func takenAtToEdit(takenAt: Int64?, zone: String?, createdAt: Int64, here: TimeZone) -> TakenAt {
  if let takenAt {
    let at = Date(timeIntervalSince1970: Double(takenAt) / 1000)
    return TakenAt(instantMillis: takenAt, offset: zone.flatMap(timeZone(named:))?.secondsFromGMT(for: at) ?? 0)
  }
  return TakenAt(instantMillis: createdAt, offset: here.secondsFromGMT(for: Date(timeIntervalSince1970: Double(createdAt) / 1000)))
}

/// One of the user's tags.
public struct PhotoTag: Hashable, Sendable, Identifiable {
  public let id: RemoteId
  /// The whole path, `Parent/Child`.
  public let value: String

  public init(id: RemoteId, value: String) {
    self.id = id
    self.value = value
  }
}

/// What the tag picker lists for `query`: those that hold it, by path; and whether it offers to create it.
public func tagChoices(_ tags: [PhotoTag], query: String) -> (tags: [PhotoTag], canCreate: Bool) {
  let words = foldedUnits(dartTrim(query))
  let found = sortedByFoldedName(tags.filter { words.isEmpty || foldedUnits($0.value).containsRun(words) }) { $0.value }
  let trimmed = dartTrim(query)
  return (found, !trimmed.isEmpty && !tags.contains { $0.value == trimmed })
}

/// A line of text the server read in a photo, its corners as parts of the width and height (0 to 1).
public struct RecognizedText: Hashable, Sendable {
  public let text: String
  /// Top left, top right, bottom right, bottom left, as the server lists them.
  public let corners: [Point]

  public struct Point: Hashable, Sendable {
    public let x: Double, y: Double
    public init(_ x: Double, _ y: Double) {
      self.x = x
      self.y = y
    }
  }

  public init(_ text: String, corners: [Point]) {
    self.text = text
    self.corners = corners
  }

  /// Its corners in a picture of `width` by `height`, which may be mirrored for right to left: never, text is not.
  public func corners(inWidth width: Double, height: Double) -> [Point] {
    corners.map { Point($0.x * width, $0.y * height) }
  }

  /// Lines top to bottom, then from the left: how they are read aloud and listed. A line sits where its middle is.
  public static func readingOrder(_ lines: [RecognizedText]) -> [RecognizedText] {
    func middle(_ t: RecognizedText) -> Point {
      let n = Double(max(t.corners.count, 1))
      return Point(t.corners.map(\.x).reduce(0, +) / n, t.corners.map(\.y).reduce(0, +) / n)
    }
    return lines.enumerated().sorted { a, b in
      let p = middle(a.element), q = middle(b.element)
      // Within a hundredth of the height lines count as one row.
      if abs(p.y - q.y) > 0.01 { return p.y < q.y }
      if p.x != q.x { return p.x < q.x }
      return a.offset < b.offset
    }.map(\.element)
  }
}

/// What the troubleshooting page lists (23.5), in Flutter's words, which are not translated there either.
public struct TroubleshootFacts: Hashable, Sendable {
  public var name: String?
  public var remoteId: String?
  public var deviceId: String?
  public var ownerId: String?
  public var checksum: String?
  public var type: String?
  public var createdAt: String?
  public var updatedAt: String?
  public var width: Int?
  public var height: Int?
  public var durationMs: Int64?
  public var isFavorite: Bool?
  public var isEdited: Bool?
  public var cloudId: String?
  /// Of the device copy, as Photos says it.
  public var adjustmentTime: String?
  public var latitude: Double?
  public var longitude: Double?
  public var albums: [String] = []

  public init() {}

  /// Label and value, a value that is not known as nothing; the iCloud lines on iOS always.
  public var lines: [(String, String?)] {
    var out: [(String, String?)] = [
      ("Remote ID", remoteId), ("Local ID", deviceId), ("Owner ID", ownerId), ("Name", name), ("Checksum", checksum),
      ("Type", type), ("Created At", createdAt), ("Updated At", updatedAt), ("Width", width.map(String.init)),
      ("Height", height.map(String.init)), ("Duration", durationMs.map { "\($0) ms" }),
      ("Is Favorite", isFavorite.map { $0 ? "true" : "false" }), ("Is Edited", isEdited.map { $0 ? "true" : "false" }),
      ("Cloud ID", cloudId), ("Adjustment Time", adjustmentTime),
    ]
    let at = latitude.flatMap { a in longitude.map { "\(a), \($0)" } }
    out.append(("GPS Coordinates", at))
    if !albums.isEmpty { out.append(("Album", albums.joined(separator: ", "))) }
    return out
  }
}
