import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// The 552 recorded search requests: each is made here from a scope, a state and a server's abilities, and its answer read.
struct SearchContractTests {
  static let set = ContractSet("search_contract")
  static let clock = SearchClock(today: CalendarDay(year: 2026, month: 10, day: 23), zone: TimeZone(identifier: "Europe/Berlin")!)
  static let newest = SearchServer(isGallery: true, hasOptions: true, localTakenRange: true, favoritesAcrossSpaces: true)
  static let lists = ["total", "time", "people", "tags", "places", "cameras", "ratings", "mediaTypes"]

  static func id(_ label: String) -> RemoteId { set.id(label) }
  static func person(_ name: String, token: Bool = true) -> SearchPerson {
    SearchPerson(filterId: (token ? "person:" : "") + "\(id("person:\(name)"))", name: name)
  }
  static func spacePerson(_ name: String) -> SearchPerson { SearchPerson(filterId: "\(id("space-person:\(name)"))", name: name) }
  static func tag(_ name: String) -> SearchTag { SearchTag(id: "\(id("tag:\(name)"))", value: name) }

  struct Flow {
    /// Every recording named `<prefix>-<what>` is one request of this flow.
    let prefix: String
    let scope: SearchScope
    var server = newest
    let change: (inout SearchState) -> Void

    init(
      _ prefix: String, _ scope: SearchScope, on server: SearchServer = newest,
      _ change: @escaping (inout SearchState) -> Void = { _ in }
    ) {
      self.prefix = prefix
      self.scope = scope
      self.server = server
      self.change = change
    }

    var plan: SearchPlan {
      var state = SearchState()
      change(&state)
      return SearchPlan(scope, state, on: server, clock: clock)
    }
  }

  static let japan = SearchPlace(country: "Japan"), kyoto = SearchPlace(country: "Japan", city: "Kyoto")
  static let osaka = SearchPlace(country: "Japan", city: "Osaka"), madrid = SearchPlace(country: "Spain", city: "Madrid")
  static let family = id("space:family"), me = id("user:me")
  static let album = SearchScope.album(id("album:trip")), spaceAlbum = SearchScope.spaceAlbum(id("album:space-trip"))
  static let annasPage = SearchScope.person(id("person:anna")),
    pia = SearchScope.spacePerson(space: family, person: id("space-person:pia"))

  static var flows: [Flow] {
    let anna = SearchSuggestion.person(SearchPersonOption(person("anna")))
    return [
      Flow("dimension-photos", .photos()),
      Flow("dimension-photos-kyoto", .photos()) { $0.filters.place = SearchPlace(city: "Kyoto") },
      Flow("scope-photos-filtered", .photos()) { $0.filters.place = kyoto; $0.filters.minRating = 3 },
      Flow("scope-album", album),
      Flow("scope-album-filtered", album) { $0.filters.mediaType = .image; $0.filters.place = japan },
      Flow("scope-space-album", spaceAlbum),
      Flow("scope-space-album-filtered", spaceAlbum) { $0.filters.place = madrid; $0.filters.mediaType = .image },
      Flow("scope-space", .space(family)),
      Flow("scope-space-filtered", .space(family)) { $0.filters.toggle(spacePerson("pia")); $0.filters.place = kyoto },
      Flow("scope-personal-person", annasPage),
      Flow("scope-personal-person-filtered", annasPage) {
        $0.filters.toggle(person("ben", token: false)); $0.filters.place = japan
      },
      Flow("scope-space-person", pia),
      Flow("scope-space-person-filtered", pia) {
        $0.filters.camera = SearchCamera(make: "Sony", model: "A7 IV"); $0.filters.mediaType = .image
      },
      Flow("scope-place", .place("Lisbon")),
      Flow("scope-place-filtered", .place("Lisbon")) {
        $0.filters.toggle(person("anna")); $0.filters.camera = SearchCamera(make: "Apple")
      },
      Flow("scope-favorites", .favorites),
      Flow("scope-favorites-filtered", .favorites) {
        $0.filters.toggle(person("anna")); $0.filters.place = SearchPlace(country: "Portugal")
      },
      Flow("scope-archive", .archive(owner: me)),
      Flow("scope-archive-filtered", .archive(owner: me)) { $0.filters.place = osaka; $0.filters.mediaType = .image },
      Flow("scope-videos", .videos),
      Flow("scope-videos-filtered", .videos) {
        $0.filters.place = SearchPlace(country: "Germany"); $0.filters.date = .year(2024)
      },
      Flow("scope-recently-added", .recentlyAdded(owner: me)),
      Flow("scope-recently-added-filtered", .recentlyAdded(owner: me)) {
        $0.filters.toggle(tag("beach")); $0.filters.minRating = 5
      },
      Flow("scope-recently-taken", .recentlyTaken(owner: me)),
      Flow("scope-recently-taken-filtered", .recentlyTaken(owner: me)) {
        $0.filters.text = SearchText(ocr: "menu", fileName: "menu")
      },
      Flow("scope-similar", .photos()) { $0.setReference(id("asset:kyoto-1")) },
      Flow("scope-similar-filtered", .photos()) {
        $0.setReference(id("asset:kyoto-1"))
        $0.filters.place = kyoto
        $0.filters.camera = SearchCamera(make: "Fujifilm")
      },

      // Photos as its walk picks: @a Anna, 2024, Kyoto; the filter sheet: favorites, three stars, a camera, text.
      Flow("mode-photos-anna", .photos()) { $0.pick(anna) },
      Flow("mode-photos-anna-2024", .photos()) { $0.pick(anna); $0.pick(.date(.year(2024), count: 1)) },
      Flow("mode-photos-anna-2024-kyoto", .photos()) {
        $0.pick(anna)
        $0.pick(.date(.year(2024), count: 1))
        $0.pick(.place(kyoto, count: nil))
      },
      Flow("mode-filters-favorites", .photos()) { $0.filters.favoritesOnly = true },
      Flow("mode-filters-favorites-rating", .photos()) { $0.filters.favoritesOnly = true; $0.filters.minRating = 3 },
      Flow("mode-filters-favorites-rating-camera", .photos()) { iPhone(&$0) },
      Flow("mode-filters-favorites-rating-camera-text", .photos()) { iPhone(&$0); $0.filters.text.ocr = " receipt " },

      Flow("screen-album-ben", album) { $0.filters.toggle(person("ben", token: false)) },
      Flow("screen-space-quinn", .space(family)) { $0.filters.toggle(spacePerson("quinn")) },
      Flow("screen-space-album", spaceAlbum),
      Flow("screen-space-album-madrid", spaceAlbum) { $0.filters.place = madrid },
      Flow("screen-personal-person", annasPage),
      Flow("screen-personal-person-ben", annasPage) { $0.filters.toggle(person("ben", token: false)) },
      Flow("screen-space-person", pia),
      Flow("screen-space-person-2024", pia) { $0.filters.date = .year(2024) },
      Flow("screen-place", .place("Lisbon")),
      Flow("screen-place-anna", .place("Lisbon")) { $0.filters.toggle(person("anna")) },
      Flow("screen-favorites", .favorites),
      Flow("screen-favorites-osaka", .favorites) { $0.filters.place = osaka },
      Flow("screen-archive", .archive(owner: me)),
      Flow("screen-archive-osaka", .archive(owner: me)) { $0.filters.place = osaka },
      Flow("screen-videos", .videos),
      Flow("screen-videos-2024", .videos) { $0.filters.date = .year(2024) },
      Flow("screen-recently-added", .recentlyAdded(owner: me)),
      Flow("screen-recently-added-osaka", .recentlyAdded(owner: me)) { $0.filters.place = osaka },
      Flow("screen-recently-taken", .recentlyTaken(owner: me)),
      Flow("screen-recently-taken-kyoto", .recentlyTaken(owner: me)) { $0.filters.place = kyoto },

      // A server whose favorites cannot include what others share.
      Flow("older-favorites-scope", .favorites, on: SearchServer(isGallery: true, hasOptions: true, localTakenRange: true)),
      Flow("older-favorites", .favorites, on: SearchServer(isGallery: true, hasOptions: true, localTakenRange: true)),
    ]
  }

  static func iPhone(_ state: inout SearchState) {
    state.filters.favoritesOnly = true
    state.filters.minRating = 3
    state.filters.camera = SearchCamera(make: "Apple", model: "iPhone 15")
  }

  /// Recorded with every list in one request, which the app does not send; scope and filters are what they prove.
  static var whole: [Flow] {
    let photos = SearchScope.photos()
    let similar: (inout SearchState) -> Void = { $0.setReference(id("asset:kyoto-1")) }
    return [
      Flow("options-photos", photos),
      Flow("options-photos-camera", photos) { $0.filters.camera = SearchCamera(make: "Apple", model: "iPhone 15") },
      Flow("options-photos-date", photos) { $0.filters.date = .month(year: 2024, month: 6) },
      Flow("options-photos-kyoto", photos) { $0.filters.place = SearchPlace(city: "Kyoto") },
      Flow("options-photos-person", photos) { $0.filters.toggle(person("anna")) },
      Flow("options-photos-rating", photos) { $0.filters.minRating = 4 },
      Flow("options-photos-tag", photos) { $0.filters.toggle(tag("beach")) },
      Flow("options-photos-tags", photos) { $0.filters.toggle(tag("beach")); $0.filters.toggle(tag("food")) },
      Flow("options-photos-untagged", photos) { $0.filters.setUntagged(true) },
      Flow("options-text", photos) { $0.filters.text = SearchText(ocr: "menu", fileName: "menu", description: "dinner") },
      Flow("options-query-ml-disabled", photos) { $0.submit("beach") },
      Flow("options-similar", photos, similar),
      Flow("options-similar-tags", photos) {
        $0.setReference(id("asset:kyoto-1"))
        $0.filters.mediaType = .all
        $0.filters.toggle(tag("beach"))
        $0.filters.toggle(tag("food"))
      },
      Flow("options-album", album), Flow("options-space-album", spaceAlbum), Flow("options-space", .space(family)),
      Flow("options-space-person", pia), Flow("options-personal-person", annasPage), Flow("options-place", .place("Lisbon")),
      Flow("options-videos", .videos), Flow("options-archive", .archive(owner: me)),
      Flow("options-recently-added", .recentlyAdded(owner: me)),
      Flow("options-owner-only", .recentlyTaken(owner: me)), Flow("options-favorites-screen", .favorites),
      Flow("options-favorites", .favorites, on: SearchServer(isGallery: true, hasOptions: true, localTakenRange: true)),
      Flow("options-favorites-with-spaces", photos) { $0.filters.favoritesOnly = true },
    ]
  }

  static var bucketsOnly: [Flow] {
    [
      Flow("timeline-buckets-photos", .photos()), Flow("timeline-buckets-album", album),
      Flow("timeline-buckets-space", .space(family)),
      Flow("timeline-buckets-photos-kyoto", .photos()) { $0.filters.place = SearchPlace(city: "Kyoto") },
      Flow("timeline-buckets-photos-rating", .photos()) { $0.filters.minRating = 4 },
      Flow("timeline-buckets-photos-tags", .photos()) { $0.filters.toggle(tag("beach")); $0.filters.toggle(tag("food")) },
    ]
  }

  /// What the server rejects, or takes although no screen of ours says it, said by hand.
  static func byHand(_ name: String) -> SearchParams {
    var p = SearchParams()
    switch name {
    case "options-reject-album-with-shared": p.albumId = "\(id("album:trip"))"; p.withSharedSpaces = true
    case "options-reject-partners-archive": p.visibility = .archive; p.withPartners = true
    case "options-reject-space-people-without-space":
      p.spacePersonIds = ["\(id("space-person:pia"))"]
      p.visibility = .timeline
      p.withPartners = true
      p.withSharedSpaces = true
    case "options-reject-space-with-shared": p.spaceId = "\(family)"; p.withSharedSpaces = true
    case "options-partners-without-visibility", "timeline-buckets-partners-without-visibility":
      p.isFavorite = false; p.withPartners = true
    case "options-shared-without-visibility", "timeline-buckets-shared-without-visibility": p.withSharedSpaces = true
    default: break
    }
    return p
  }

  // MARK: Replaying

  @Test func everyRecordingIsReplayed() async throws {
    #expect(Self.set.all.count == 552)
    var replayed: [String] = []

    for flow in Self.flows {
      let plan = flow.plan, names = Self.names(of: flow.prefix)
      #expect(!names.isEmpty, "\(flow.prefix)")
      for name in names { replayed.append(try await replay(name, String(name.dropFirst(flow.prefix.count + 1)), plan)) }
    }
    for flow in Self.whole {
      replayed.append(try await one(flow.prefix) { try await self.allOptions(flow.plan.params, $0, flow.prefix) })
    }
    for flow in Self.bucketsOnly { replayed.append(try await replay(flow.prefix, "timeline-buckets", flow.plan)) }
    for contract in Self.set.all where contract.name.contains("-reject-") || contract.name.hasSuffix("-without-visibility")
    {
      let p = Self.byHand(contract.name)
      replayed.append(try await one(contract.name) { server in
        if contract.name.hasPrefix("options") { return try await self.allOptions(p, server, contract.name) }
        return try await self.expectBuckets(SearchCalls(server.caller), p, .newest, false, contract.name)
      })
    }
    replayed += try await smart() + servers() + older() + stock()
    #expect(
      Set(replayed).count == replayed.count,
      "replayed twice: \(Dictionary(grouping: replayed) { $0 }.filter { $1.count > 1 }.keys)")
    #expect(Set(Self.set.all.map(\.name)).subtracting(replayed).sorted() == [])
  }

  /// The longest flow prefix a recording has is its flow.
  static func names(of prefix: String) -> [String] {
    let prefixes = flows.map(\.prefix)
    return set.all.map(\.name).filter { name in
      guard name.hasPrefix(prefix + "-") else { return false }
      let rest = String(name.dropFirst(prefix.count + 1))
      guard rest == "availability" || lists.contains(rest) || rest == "smart" || rest.hasPrefix("timeline-bucket") else {
        return false
      }
      return !prefixes.contains { $0.count > prefix.count && name.hasPrefix($0 + "-") }
    }
  }

  /// Runs one request against that recording alone, so a request that fits another cannot pass.
  func one(_ name: String, _ run: (ContractServer) async throws -> Void) async throws -> String {
    let contract = Self.set[name], server = ContractServer([contract])
    do {
      try await run(server)
      #expect(contract.status < 400, "\(name) should have been rejected")
    } catch let AppError.validation(message) {
      #expect(contract.status == 400 && message == (contract.answer as? [String: Any])?["message"] as? String, "\(name)")
    } catch {
      Issue.record("\(name): \(error) \(server.unmatched)")
    }
    #expect(server.served == [name] && server.unmatched == [], "\(name)")
    return name
  }

  func replay(_ name: String, _ what: String, _ plan: SearchPlan) async throws -> String {
    try await one(name) { server in
      let calls = SearchCalls(server.caller)
      if what == "availability" {
        self.expectPart(try await calls.options(plan.params), name)
      } else if let dimension = SearchDimension(rawValue: what) {
        self.expectPart(try await calls.options(plan.params, [dimension]), name)
      } else if what == "timeline-buckets" {
        #expect(plan.source == .timeline, "\(name)")
        try await self.expectBuckets(calls, plan.params, plan.sort, plan.isByUploadDate, name)
      } else if what.hasPrefix("timeline-bucket") {
        let month = Self.set[name].query["timeBucket"]?.first ?? ""
        let got = try await calls.bucket(plan.params, month, sort: plan.sort, byUploadDate: plan.isByUploadDate)
        // `status` is not in the API document.
        let columns = (Self.set[name].answer as! [String: Any]).filter { $0.key != "status" }
        #expect(sameJSON(try jsonObject(got), columns) && !got.id.isEmpty, "\(name)")
      } else {
        #expect(what == "smart" && plan.source == .smart, "\(name)")
        self.expectPage(try await calls.smart(plan.params, page: 1, sort: plan.sort), name)
      }
    }
  }

  func allOptions(_ p: SearchParams, _ server: ContractServer, _ name: String) async throws {
    let every: [DTO.SearchOptionsDimension] = [.availability] + SearchDimension.allCases.map { .init(rawValue: $0.rawValue) }
    expectPart(
      SearchOptionsPart(try await SearchAPI(server.caller).getSearchOptions(body: SearchCalls.optionsBody(p, every))), name)
  }

  func expectBuckets(_ calls: SearchCalls, _ p: SearchParams, _ sort: SearchSort, _ byUpload: Bool, _ name: String) async throws {
    let got = try await calls.buckets(p, sort: sort, byUploadDate: byUpload)
    #expect(sameJSON(try jsonObject(got), Self.set[name].answer), "\(name)")
  }

  func expectPage(_ page: SearchPage, _ name: String) {
    let assets = (Self.set[name].answer as! [String: Any])["assets"] as! [String: Any]
    #expect(page.assets.map(\.id) == (assets["items"] as! [[String: Any]]).map { $0["id"] as! String }, "\(name)")
    #expect(page.next == (assets["nextPage"] as? String).flatMap { Int($0) })
  }

  /// Every field the server sent is in the part, but for the identity of a person, which nothing may be filtered by.
  func expectPart(_ part: SearchOptionsPart, _ name: String) {
    var body = Self.set[name].answer as! [String: Any]
    if let people = body["people"] as? [[String: Any]] { body["people"] = people.map { $0.filter { $0.key != "id" } } }
    #expect(sameJSON(Self.json(part), body), "\(name)")
  }

  static func json(_ part: SearchOptionsPart) -> [String: Any] {
    var out: [String: Any] = [:]
    func counted(_ key: String, _ rows: [SearchNamedCount]) -> [[String: Any]] { rows.map { [key: $0.name, "count": $0.count!] } }
    if let a = part.availability {
      out["availability"] = [
        "hasAssets": a.hasAssets, "hasPeople": a.hasPeople, "hasTags": a.hasTags, "hasPlaces": a.hasPlaces,
        "hasCameras": a.hasCameras,
        "hasRatings": a.hasRatings, "hasImages": a.hasImages, "hasVideos": a.hasVideos, "hasFavorites": a.hasFavorites,
        "hasAssetsInAlbum": a.hasAssetsInAlbum, "hasAssetsNotInAlbum": a.hasAssetsNotInAlbum,
        "hasSharedFavorites": a.hasSharedFavorites,
        "hasUnidentifiedPeople": a.hasUnidentifiedPeople,
      ]
    }
    out["total"] = part.total
    out["hasUnnamedPeople"] = part.hasUnnamedPeople
    out["timeBuckets"] = part.months.map {
      $0.map { ["timeBucket": CalendarDay(year: $0.year, month: $0.month, day: 1).iso, "count": $0.count] }
    }
    out["people"] = part.people.map { $0.map { p -> [String: Any] in
        var row: [String: Any] = [
          "filterId": p.person.filterId, "name": p.person.name, "count": p.count!, "isSelected": p.isSelected,
        ]
      row["isPet"] = p.isPet
      row["primaryProfile"] = p.person.profile.map { profile -> [String: Any] in
        var out: [String: Any] = ["id": profile.id, "type": profile.kind == .spacePerson ? "space-person" : "user-person"]
        out["spaceId"] = profile.space
        return out
      }
      return row
    } }
    out["tags"] = part.tags.map {
      $0.map { ["id": $0.tag.id, "value": $0.tag.value, "count": $0.count!, "isSelected": $0.isSelected] }
    }
    out["countries"] = part.countries.map {
      $0.map { ["country": $0.name, "count": $0.count!, "cities": counted("city", $0.cities!)] }
    }
    out["cameraMakes"] = part.cameras.map {
      $0.map { ["make": $0.name, "count": $0.count!, "models": counted("model", $0.models!)] }
    }
    out["ratings"] = part.ratings.map { $0.map { ["rating": $0.stars, "count": $0.count!] } }
    out["mediaTypes"] = part.mediaTypes.map { counted("type", $0) }
    return out
  }

  // MARK: Smart search, and other servers

  /// Both were recorded without a page, which the app always names.
  func smart() async throws -> [String] {
    var similar = SearchState(), text = SearchState()
    similar.setReference(Self.id("asset:kyoto-1"))
    text.submit("beach")
    var names: [String] = []
    for (name, state) in [("smart-similar", similar), ("smart-query-ml-disabled", text)] {
      let plan = SearchPlan(.photos(), state, on: Self.newest, clock: Self.clock)
      #expect(plan.source == .smart && plan.sort == .relevance)
      names.append(try await one(name) { server in
        let body = SearchCalls.smartBody(plan.params, page: nil, sort: plan.sort)
        self.expectPage(SearchPage(try await SearchAPI(server.caller).searchSmart(body: body)), name)
      })
    }
    return names
  }

  func servers() async throws -> [String] {
    let expected: [(version: String, features: String, SearchServer)] = [
      ("server-version", "server-features", Self.newest),
      (
        "older-server-version", "older-server-features",
        SearchServer(isGallery: true, hasOptions: false, localTakenRange: true, favoritesAcrossSpaces: true)
      ),
      (
        "server-version", "older-favorites-server-features",
        SearchServer(isGallery: true, hasOptions: true, localTakenRange: true)
      ),
      ("stock-server-version", "stock-server-features", .stock),
    ]
    var names: Set<String> = []
    for (version, features, want) in expected {
      let server = ContractServer([Self.set[version], Self.set[features]])
      let got = try await SearchCalls(server.caller).capabilities()
      let answer = Self.set[features].answer as! [String: Any]
      let favorites = answer["searchFavoritesAcrossSpaces"] as? Bool == true
      // The flags that are on, by the answer's names; stock's answer cannot be read in our form, so of it only smart search,
      // which every server says, is read.
      let on = want.isGallery
        ? Set(answer.filter { $0.value as? Bool == true }.keys) : answer["smartSearch"] as? Bool == true ? ["smartSearch"] : []
      #expect(got == SearchServer(
            isGallery: want.isGallery, hasOptions: want.hasOptions, localTakenRange: want.localTakenRange,
            favoritesAcrossSpaces: favorites, features: on
      ), "\(features)")
      #expect(server.served == [version, features])
      names.formUnion(server.served)
    }
    return Array(names)
  }

  /// No counts, then each country's cities; the results are the newest server's own.
  func older() async throws -> [String] {
    let server = ContractServer(Self.set.all.filter { $0.name.hasPrefix("older-") && !$0.name.hasPrefix("older-favorites") })
    let calls = SearchCalls(server.caller), abilities = SearchServer(isGallery: true, hasOptions: false, localTakenRange: true)
    var kyoto = SearchState()
    kyoto.filters.place = Self.kyoto
    kyoto.filters.minRating = 3
    for (state, name) in [(SearchState(), "older-filters-photos"), (kyoto, "older-filters-photos-kyoto")] {
      let plan = SearchPlan(.photos(), state, on: abilities, clock: Self.clock)
      #expect(plan.options == .suggestions && plan.source == .timeline)
      let part = try await calls.suggestions(plan.params), body = Self.set[name].answer as! [String: Any]
      #expect(
        part.countries?.map(\.name) == body["countries"] as? [String]
          && part.countries?.allSatisfy { $0.cities == nil && $0.count == nil } == true)
      #expect(
        part.cameras?.map(\.name) == body["cameraMakes"] as? [String] && part.ratings?.map(\.stars) == body["ratings"] as? [Int])
      #expect(
        part.mediaTypes?.map(\.name) == body["mediaTypes"] as? [String]
          && part.hasUnnamedPeople == body["hasUnnamedPeople"] as? Bool)
      #expect(part.tags?.map(\.tag.value) == (body["tags"] as! [[String: Any]]).map { $0["value"] as! String })
      #expect(part.tags?.map(\.tag.id) == (body["tags"] as! [[String: Any]]).map { $0["id"] as! String })
      #expect(
        part.people?.map(\.person.filterId)
          == (body["people"] as! [[String: Any]]).map { "person:\(($0["primaryProfile"] as! [String: Any])["id"]!)" })
      #expect(part.people?.map(\.person.name) == (body["people"] as! [[String: Any]]).map { $0["name"] as! String })
      let a = try #require(part.availability), types = body["mediaTypes"] as! [String]
      #expect(
        a.hasAssetsInAlbum == body["hasAssetsInAlbum"] as? Bool && a.hasAssetsNotInAlbum == body["hasAssetsNotInAlbum"] as? Bool)
      #expect(
        a.hasFavorites == body["hasFavorites"] as? Bool && a.hasImages == types.contains("IMAGE")
          && a.hasVideos == types.contains("VIDEO"))
      #expect(a.hasPeople == !(body["people"] as! [Any]).isEmpty && a.hasTags == !(body["tags"] as! [Any]).isEmpty)
      for country in part.countries ?? [] {
        let recorded = name.replacing("older-filters-", with: "older-cities-") + "-" + country.name.lowercased()
        let cities = try await calls.cities(plan.params, of: country.name)
        #expect(cities.map(\.name) == Self.set[recorded].answer as? [String] && server.served.last == recorded, "\(recorded)")
      }
    }
    #expect(server.unmatched == [])
    return server.served
  }

  /// Nothing but upstream's own endpoints and parameters.
  func stock() async throws -> [String] {
    var filtered = SearchState()
    filtered.filters.mediaType = .image
    filtered.filters.favoritesOnly = true
    var names: [String] = []
    for (state, suffix) in [(SearchState(), "-unfiltered"), (filtered, "")] {
      let plan = SearchPlan(.photos(), state, on: .stock, clock: Self.clock)
      #expect(plan.options == .none && plan.source == .metadata && plan.asksForTotal)
      names.append(try await one("stock-search-metadata-photos\(suffix)") { server in
          self.expectPage(
            try await SearchCalls(server.caller).metadata(plan.params, page: 1, sort: plan.sort),
            "stock-search-metadata-photos\(suffix)")
      })
      names.append(try await one("stock-search-statistics-photos\(suffix)") { server in
        let total = try await SearchCalls(server.caller).total(plan.params)
        #expect(total == (Self.set["stock-search-statistics-photos\(suffix)"].answer as! [String: Any])["total"] as? Int)
      })
    }
    return names
  }
}
