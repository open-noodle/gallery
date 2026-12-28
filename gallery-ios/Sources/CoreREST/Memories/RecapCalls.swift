import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// `GET /recaps`. Read by hand and leniently, as the memories are: what cannot be read is missing, and a page without what it is about
/// is left out.
public struct RecapCalls: Recaps {
  private static let path = ["recaps"]
  /// Of anything the server lists.
  private static let most = 400

  private let caller: ApiCaller
  private let user: RemoteId

  /// `user` is whose photos these are: a recap is only ever of one's own.
  public init(_ caller: ApiCaller, user: RemoteId) {
    self.caller = caller
    self.user = user
  }

  public func list() async throws -> RecapList {
    let json: [String: Any]
    do {
      json = try await get(Self.path)
    } catch AppError.unsupported, AppError.gone {
      return RecapList(years: [], allTimeCount: 0)
    }
    return RecapList(
      years: rows(json["years"]).compactMap { row in
        int(row["year"]).map { RecapList.Year($0, count: int(row["count"]) ?? 0, cover: photo(row["asset"])) }
      },
      allTimeCount: int(json["allTimeCount"]) ?? 0
    )
  }

  public func recap(_ year: Int?) async throws -> Recap {
    let json = try await get(Self.path + [year.map { "\($0)" } ?? "all-time"])
    var recap = Recap(year: year)
    recap.count = int(json["count"]) ?? 0
    recap.previousCount = int(json["previousCount"])
    recap.videoSeconds = (json["videoSeconds"] as? NSNumber)?.doubleValue ?? 0
    recap.periods = rows(json["periods"]).compactMap { row in
      int(row["period"]).map { RecapPeriod($0, count: int(row["count"]) ?? 0, photo: photo(row["asset"])) }
    }
    recap.dayCount = int(json["dayCount"]) ?? 0
    recap.days = list(json["days"]).compactMap(day)
    recap.longestStreak = int(row(json["longestStreak"])?["days"])
    recap.longestBreak = int(row(json["longestBreak"])?["days"])
    recap.busiestDay = row(json["busiestDay"]).flatMap { row in
      day(row["date"]).map { Recap.BusiestDay(day: $0, count: int(row["count"]) ?? 0, city: text(row["city"]), photo: photo(row["asset"])) }
    }
    recap.hours = list(json["hours"]).compactMap(int)
    if recap.hours.count != 24 { recap.hours = [] }
    recap.countryCount = list(json["countries"]).count
    recap.cityCount = int(json["cityCount"]) ?? 0
    recap.kilometers = int(json["distanceKm"]) ?? 0
    recap.tripCount = int(json["tripCount"]) ?? 0
    recap.home = place(json["home"])
    recap.places = list(json["places"]).compactMap(place)
    recap.furthest = place(json["furthest"])
    recap.newPlaces = list(json["newPlaces"]).compactMap(place)
    recap.newPlaceCount = int(json["newPlaceCount"]) ?? 0
    recap.returnedPlaces = list(json["returnedPlaces"]).compactMap(place)
    recap.people = list(json["people"]).compactMap(person)
    recap.pets = list(json["pets"]).compactMap(person)
    recap.newPeople = list(json["newPeople"]).compactMap(person)
    recap.newPeopleCount = int(json["newPeopleCount"]) ?? 0
    recap.pair = row(json["pair"]).flatMap { row in
      let people = list(row["people"]).compactMap(person)
      return people.count == 2 ? Recap.Pair(people: people, count: int(row["count"]) ?? 0, photo: photo(row["asset"])) : nil
    }
    recap.biggestGroup = row(json["biggestGroup"]).flatMap { row in
      photo(row["asset"]).map { Recap.Group(people: int(row["people"]) ?? 0, photo: $0) }
    }
    recap.cameras = rows(json["cameras"]).compactMap { row in
      text(row["name"]).map { Recap.Camera(name: $0, count: int(row["count"]) ?? 0) }
    }
    recap.milestones = rows(json["milestones"]).compactMap { row in
      guard let number = int(row["number"]), let photo = photo(row["asset"]) else { return nil }
      return Recap.Milestone(number: number, photo: photo)
    }
    recap.firstPhoto = photo(json["firstAsset"])
    recap.lastPhoto = photo(json["lastAsset"])
    recap.colors = list(json["colors"]).compactMap { value in
      (value as? String).flatMap { $0.count == 7 && $0.hasPrefix("#") ? UInt32($0.dropFirst(), radix: 16) : nil }
    }
    recap.pages = list(json["pages"]).compactMap { ($0 as? String).flatMap(RecapPage.init) }.filter { recap.has($0) }
    return recap
  }

  private func get(_ path: [String]) async throws -> [String: Any] {
    let data = try await caller.transport.execute(ApiRequest(method: "GET", path: path))
    guard let json = parsedJSON(data) as? [String: Any] else { throw AppError.bug(UndecodableAnswer()) }
    return json
  }

  // MARK: Reading

  private func list(_ value: Any?) -> [Any] { Array((value as? [Any] ?? []).prefix(Self.most)) }
  private func row(_ value: Any?) -> [String: Any]? { value as? [String: Any] }
  private func rows(_ value: Any?) -> [[String: Any]] { list(value).compactMap { $0 as? [String: Any] } }
  private func int(_ value: Any?) -> Int? { (value as? NSNumber)?.intValue }
  private func text(_ value: Any?) -> String? { (value as? String).map { ServerText.line($0) }.flatMap { $0.isEmpty ? nil : $0 } }

  /// `YYYY-MM-DD`.
  private func day(_ value: Any?) -> CalendarDay? {
    guard let match = (value as? String)?.wholeMatch(of: /(\d{4})-(\d\d)-(\d\d)/), let year = Int(match.1), let month = Int(match.2),
      let day = Int(match.3), (1...12).contains(month), (1...31).contains(day)
    else { return nil }
    return CalendarDay(year: year, month: month, day: day)
  }

  private func photo(_ value: Any?) -> RecapPhoto? {
    guard let row = row(value), let id = MemoryCalls.id(row["id"]), let day = day(row["date"]) else { return nil }
    let hash = (row["thumbhash"] as? String).flatMap { $0.count <= 100 ? $0 : nil }
    let known = ServerMemoryPhoto(id: id, owner: user, isVideo: row["type"] as? String == "VIDEO", thumbHash: hash)
    return known.photo.map { RecapPhoto($0, day: day) }
  }

  private func place(_ value: Any?) -> RecapPlace? {
    guard let row = row(value), let latitude = (row["latitude"] as? NSNumber)?.doubleValue,
      let longitude = (row["longitude"] as? NSNumber)?.doubleValue, abs(latitude) <= 90, abs(longitude) <= 180
    else { return nil }
    return RecapPlace(
      country: text(row["country"]), city: text(row["city"]), latitude: latitude, longitude: longitude, count: int(row["count"]) ?? 0,
      firstDay: day(row["firstDate"]), years: list(row["years"]).compactMap(int), kilometers: int(row["distanceKm"]), photo: photo(row["asset"])
    )
  }

  private func person(_ value: Any?) -> RecapPerson? {
    guard let row = row(value), let id = MemoryCalls.id(row["id"]), let name = text(row["name"]) else { return nil }
    return RecapPerson(id: id, name: name, count: int(row["count"]) ?? 0, days: int(row["days"]) ?? 0, firstDay: day(row["firstDate"]))
  }
}

extension Recap {
  /// Whether what the page is about came with it.
  func has(_ page: RecapPage) -> Bool {
    switch page {
    case .cover, .records, .poster: true
    case .count, .periods: !periods.isEmpty
    case .first: firstPhoto != nil
    case .days: year != nil
    case .busiestDay: busiestDay?.photo != nil
    case .map: !places.isEmpty
    case .furthest: furthest?.photo != nil
    case .newPlaces: !newPlaces.isEmpty
    case .returnedPlaces: !returnedPlaces.isEmpty
    case .people: !people.isEmpty
    case .pets: !pets.isEmpty
    case .newPeople: !newPeople.isEmpty
    case .pair: pair?.photo != nil
    case .group: biggestGroup != nil
    case .hours: hours.contains { $0 > 0 }
    case .cameras: !cameras.isEmpty
    case .milestones: !milestones.isEmpty
    case .ends: firstPhoto != nil && lastPhoto != nil
    case .colors: !colors.isEmpty
    }
  }
}
