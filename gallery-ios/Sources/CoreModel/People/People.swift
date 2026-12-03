import Foundation

// People and pets (22). Faces are synced of the viewer's own photos only, so everybody else is the server's to name: a person
// has either a row of the viewer's own, or a profile in a space. The two have ids and endpoints of their own, and are never
// confused (CLAUDE.md, Mobile).

/// Whose profile: the viewer's own, or with `space` that space's, which that space names, draws and lets its editors change.
public struct PersonRef: Hashable, Sendable, Codable {
  public let id: RemoteId
  public let space: RemoteId?

  public init(_ id: RemoteId, space: RemoteId? = nil) {
    self.id = id
    self.space = space
  }

  /// As search and its filters name them outside of a space. Within one they take the plain id.
  public var filterId: String { (space == nil ? "person:" : "space-person:") + id.description }

  /// Where an edit goes. A space's person has no row in the owner-only person table: the owner endpoint would refuse it, or
  /// change somebody else's person with the same id.
  public var write: PersonWrite { space.map { .space($0, id) } ?? .own(id) }

  /// The picture of the face, below `/api`. The owner endpoint answers 404 for a space's person (`person_thumbnail_url.dart`).
  public var thumbnailPath: [String] {
    if let space { ["shared-spaces", space.description, "people", id.description, "thumbnail"] }
    else { ["people", id.description, "thumbnail"] }
  }
}

/// The two endpoints a change of a person goes to.
public enum PersonWrite: Hashable, Sendable {
  /// `PUT /people/{id}`, owner only.
  case own(RemoteId)
  /// `PUT /shared-spaces/{space}/people/{id}`, for the space's owners and editors.
  case space(RemoteId, RemoteId)
}

/// A day without a clock, as the server keeps birthdays.
public struct BirthDay: Hashable, Sendable, Comparable, Codable {
  public let year: Int
  public let month: Int
  public let day: Int

  public init(year: Int, month: Int, day: Int) {
    self.year = year
    self.month = month
    self.day = day
  }

  /// `1990-04-21`, also with a time after it. Nil for anything else.
  public init?(wire: String) {
    guard let m = wire.prefixMatch(of: /(\d{4})-(\d{2})-(\d{2})/), let y = Int(m.1), let mo = Int(m.2), let d = Int(m.3),
      (1...12).contains(mo), (1...31).contains(d)
    else { return nil }
    self.init(year: y, month: mo, day: d)
  }

  /// Midnight UTC, in milliseconds, as the sync stores it.
  public init(utcMillis: Int64) {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    let c = calendar.dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: Double(utcMillis) / 1000))
    self.init(year: c.year ?? 1970, month: c.month ?? 1, day: c.day ?? 1)
  }

  /// `YYYY-MM-DD`, by hand: the digits must not follow the language (CLAUDE.md, Mobile).
  public var wire: String {
    func pad(_ n: Int, _ width: Int) -> String { String(repeating: "0", count: max(0, width - String(n).count)) + String(n) }
    return "\(pad(year, 4))-\(pad(month, 2))-\(pad(day, 2))"
  }

  public static func < (a: BirthDay, b: BirthDay) -> Bool { (a.year, a.month, a.day) < (b.year, b.month, b.day) }
}

public struct Person: Hashable, Sendable, Identifiable, Codable {
  public var ref: PersonRef
  public var name: String
  public var birthDate: BirthDay?
  /// Of the picture of the face, as the server says it; it changes the picture's address.
  public var updatedAt: String?
  /// Nil where nobody counted.
  public var photos: Int?
  public var isFavorite: Bool
  public var isPet: Bool
  /// Somebody else's own person, met on their photo (a partner's, an album's): only its owner may change it, and the
  /// owner endpoint would refuse anybody else.
  public var isOthers: Bool

  public init(
    _ ref: PersonRef, name: String, birthDate: BirthDay? = nil, updatedAt: String? = nil, photos: Int? = nil,
    isFavorite: Bool = false, isPet: Bool = false, isOthers: Bool = false
  ) {
    self.ref = ref
    self.name = name
    self.birthDate = birthDate
    self.updatedAt = updatedAt
    self.photos = photos
    self.isFavorite = isFavorite
    self.isPet = isPet
    self.isOthers = isOthers
  }

  public var id: PersonRef { ref }
  /// Spaces are no name.
  public var hasName: Bool { !dartTrim(name).isEmpty }
  public var order: PersonOrder {
    PersonOrder(id: ref.id.description, name: name, isFavorite: isFavorite, photoCount: photos)
  }
}

/// What the page shows. Only a Gallery server knows pets.
public enum PeopleFilter: String, CaseIterable, Sendable, Codable {
  case all, people, pets

  /// The server's `type`; nil asks for both.
  public var wire: String? {
    switch self {
    case .all: nil
    case .people: "person"
    case .pets: "pet"
    }
  }
}

public struct PeopleQuery: Hashable, Sendable {
  public var sort: PeopleSort
  public var filter: PeopleFilter
  public init(sort: PeopleSort = .photoCount, filter: PeopleFilter = .all) {
    self.sort = sort
    self.filter = filter
  }
}

/// Those whose name holds `query`, whatever its marks and case (`people_collection.page.dart`).
public func namedLike(_ people: [Person], _ query: String) -> [Person] {
  let words = foldedUnits(dartTrim(query))
  if words.isEmpty { return people }
  return people.filter { foldedUnits($0.name).containsRun(words) }
}

/// How old somebody is, in the steps it is said in (`people.utils.dart` `formatAge`).
public enum PersonAge: Hashable, Sendable {
  case months(Int)
  /// One year and so many months.
  case yearAndMonths(Int)
  case years(Int)
}

/// Nil before the birthday. Twelve months are a year, thirteen to twenty-three a year and months.
public func ageAt(_ birth: BirthDay, on day: BirthDay) -> PersonAge? {
  var years = day.year - birth.year
  if (day.month, day.day) < (birth.month, birth.day) { years -= 1 }
  if years < 0 { return nil }
  let months = (day.year - birth.year) * 12 + day.month - birth.month - (day.day < birth.day ? 1 : 0)
  if months <= 11 { return .months(months) }
  if months > 12 && months <= 23 { return .yearAndMonths(months - 12) }
  return .years(years)
}

/// A space shows its people unless face recognition is turned off there, explicitly (`space_face_recognition.dart`): an
/// older server that does not say gets an empty list at worst, never a missing page.
public func spacePeopleVisible(faceRecognition: Bool?) -> Bool { faceRecognition ?? true }

/// A filter's token: `person:<id>` or `space-person:<id>` (21.5), or a plain id.
public func personRef(filterId: String, space: RemoteId? = nil) -> PersonRef? {
  if filterId.hasPrefix("space-person:"), let id = RemoteId(String(filterId.dropFirst("space-person:".count))) {
    return PersonRef(id, space: space)
  }
  let bare = filterId.hasPrefix("person:") ? String(filterId.dropFirst("person:".count)) : filterId
  return RemoteId(bare).map { PersonRef($0) }
}
