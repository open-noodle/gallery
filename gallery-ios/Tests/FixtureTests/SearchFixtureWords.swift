@testable import CoreModel
import Foundation

/// How the search fixtures write scopes, dates, people and lists (gallery-android/fixtures/README.md).
enum SearchWords {
  /// Ids are words of at most 16 letters there. Here they are their letters, so that they can be read back.
  static func id(_ word: String) -> RemoteId {
    let bytes = Array(word.utf8)
    precondition(bytes.count <= 16, "\(word) does not fit in an id")
    func part(_ from: Int) -> UInt64 { (0..<8).reduce(0) { $0 << 8 | UInt64(from + $1 < bytes.count ? bytes[from + $1] : 0) } }
    return RemoteId(high: part(0), low: part(8))
  }

  static func word(_ id: RemoteId) -> String {
    let bytes = [id.high, id.low].flatMap { part in (0..<8).map { UInt8(truncatingIfNeeded: part >> UInt64(56 - 8 * $0)) } }
    return String(decoding: bytes.prefix { $0 != 0 }, as: UTF8.self)
  }

  static let me = id("me")

  static func scope(_ text: String) -> SearchScope {
    let parts = text.split(separator: ":", omittingEmptySubsequences: false).map(String.init)
    switch (parts[0], parts.count) {
    case ("photos", 1): return .photos()
    case ("favorites", 1): return .favorites
    case ("videos", 1): return .videos
    case ("archive", 1): return .archive(owner: me)
    case ("recentlyAdded", 1): return .recentlyAdded(owner: me)
    case ("recentlyTaken", 1): return .recentlyTaken(owner: me)
    case ("place", 2): return .place(parts[1])
    case ("album", 2): return .album(id(parts[1]))
    case ("spaceAlbum", 2): return .spaceAlbum(id(parts[1]))
    case ("space", 2): return .space(id(parts[1]))
    case ("person", 2): return .person(id(parts[1]))
    case ("spacePerson", 3): return .spacePerson(space: id(parts[1]), person: id(parts[2]))
    default: preconditionFailure("no scope \(text)")
    }
  }

  static func scope(_ scope: SearchScope) -> String {
    switch scope {
    case .photos: "photos"
    case .favorites: "favorites"
    case .videos: "videos"
    case .archive: "archive"
    case .recentlyAdded: "recentlyAdded"
    case .recentlyTaken: "recentlyTaken"
    case let .place(city): "place:\(city)"
    case let .album(id): "album:\(word(id))"
    case let .spaceAlbum(id): "spaceAlbum:\(word(id))"
    case let .space(id): "space:\(word(id))"
    case let .person(id): "person:\(word(id))"
    case let .spacePerson(space, person): "spacePerson:\(word(space)):\(word(person))"
    }
  }

  static func date(_ date: SearchDate) -> String {
    switch date {
    case let .year(year): "year \(year)"
    case let .month(year, month): "month \(year)-\(month)"
    case let .decade(start): "decade \(start)"
    case let .quick(range): "quick \(range)"
    case let .custom(from, to): "custom \(String(describing: from)) \(String(describing: to))"
    }
  }

  /// The lists of an answer.
  static func part(_ o: [String: Any]) -> SearchOptionsPart {
    var part = SearchOptionsPart()
    part.total = o["total"] as? Int
    if let name = o["availability"] as? String {
      precondition(["everything", "everythingShared"].contains(name))
      part.availability = SearchAvailability(
        hasAssets: true, hasPeople: true, hasTags: true, hasPlaces: true, hasCameras: true, hasRatings: true, hasImages: true,
        hasVideos: true, hasFavorites: true, hasAssetsInAlbum: true, hasAssetsNotInAlbum: true, hasSharedFavorites: name == "everythingShared")
    }
    part.months = (o["months"] as? [[Int]])?.map { SearchMonth(year: $0[0], month: $0[1], count: $0[2]) }
    part.people = (o["people"] as? [[String: Any]])?.map { p in
      let profile = (p["profile"] as? String).map { PersonProfile(id: $0, kind: .person) }
      return SearchPersonOption(
        SearchPerson(filterId: p["filterId"] as! String, name: p["name"] as! String, profile: profile), count: p["count"] as? Int,
        isPet: p["isPet"] as? Bool)
    }
    part.tags = (o["tags"] as? [[String: Any]])?.map {
      SearchTagOption(SearchTag(id: $0["id"] as! String, value: $0["value"] as! String), count: $0["count"] as? Int)
    }
    func counted(_ list: Any?, _ name: String) -> [SearchNamedCount]? {
      (list as? [[String: Any]])?.map { SearchNamedCount($0[name] as! String, count: $0["count"] as? Int) }
    }
    part.countries = (o["countries"] as? [[String: Any]])?.map {
      SearchCountry($0["country"] as! String, count: $0["count"] as? Int, cities: counted($0["cities"], "city"))
    }
    part.cameras = (o["cameras"] as? [[String: Any]])?.map {
      SearchCameraMake($0["make"] as! String, count: $0["count"] as? Int, models: counted($0["models"], "model"))
    }
    part.ratings = (o["ratings"] as? [[Int]])?.map { SearchRating($0[0], count: $0[1]) }
    part.mediaTypes = (o["mediaTypes"] as? [[Any]])?.map { SearchNamedCount($0[0] as! String, count: $0[1] as? Int) }
    return part
  }
}
