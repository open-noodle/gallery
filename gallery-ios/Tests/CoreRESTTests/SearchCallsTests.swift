import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// What the recorded requests do not decide: each of these was a deliberate breakage that all 552 let through.
struct SearchCallsTests {
  private final class Server: HTTPTransport, @unchecked Sendable {
    var sent: [ApiRequest] = []
    var answers: [String: String]
    init(_ answers: [String: String] = [:]) { self.answers = answers }

    func execute(_ request: ApiRequest) async throws -> Data {
      sent.append(request)
      let page =
        #"{"albums":{"count":0,"facets":[],"items":[],"total":0},"assets":{"count":0,"facets":[],"items":[],"total":0,"nextPage":null}}"#
      let path = request.path.joined(separator: "/")
      switch path {
      case _ where answers[path] != nil: return Data(answers[path]!.utf8)
      case "timeline/buckets", "search/suggestions": return Data("[]".utf8)
      case "search/smart", "search/metadata": return Data(page.utf8)
      case "search/statistics": return Data(#"{"total":7}"#.utf8)
      case "search/options": return Data("{}".utf8)
      default: throw AppError.gone
      }
    }

    var body: [String: Any] { try! JSONSerialization.jsonObject(with: sent.last!.body!) as! [String: Any] }
    var query: [String: [String]] { Dictionary(uniqueKeysWithValues: sent.last!.query.filter { !$0.1.isEmpty }) }
  }

  /// Every field its own value.
  private var all: SearchParams {
    var p = SearchParams()
    p.personIds = ["person:1", "person:2"]
    p.spacePersonIds = ["sp1", "sp2"]
    p.tagIds = ["t1", "t2"]
    p.country = "co"
    p.state = "st"
    p.city = "ci"
    p.make = "ma"
    p.model = "mo"
    p.minRating = 4
    p.type = .video
    p.isFavorite = true
    p.isInAlbum = true
    p.isNotInAlbum = false
    p.visibility = .archive
    p.ocr = "oc"
    p.description = "de"
    p.originalFileName = "fi"
    p.takenAfter = "af"
    p.takenBefore = "be"
    p.ownerId = "ow"
    p.albumId = "al"
    p.spaceId = "sp"
    p.withSharedSpaces = true
    p.withSharedFavorites = true
    p.withPartners = false
    p.libraryView = .spaces
    p.query = "qu"
    p.queryAssetId = "qa"
    return p
  }

  private let common: [String: Any] = [
    "albumIds": ["al"], "personIds": ["person:1", "person:2"], "spacePersonIds": ["sp1", "sp2"], "tagIds": ["t1", "t2"],
    "country": "co",
    "state": "st", "city": "ci", "make": "ma", "model": "mo", "rating": 4, "type": "VIDEO", "isFavorite": true, "isInAlbum": true,
    "isNotInAlbum": false, "visibility": "archive", "ocr": "oc", "takenAfter": "af", "takenBefore": "be", "ownerId": "ow",
    "spaceId": "sp",
    "withSharedSpaces": true, "withSharedFavorites": true,
  ]

  @Test func eachBodyHasItsOwnFields() async throws {
    let server = Server(), calls = SearchCalls(ApiCaller(server))
    func expect(_ extra: [String: Any], _ what: Comment) { #expect(sameJSON(server.body, common.merging(extra) { $1 }), what) }
    _ = try await calls.options(all, [.people, .total])
    expect(
      [
        "description": "de", "originalFileName": "fi", "withPartners": false, "libraryView": "spaces", "query": "qu",
        "queryAssetId": "qa",
        "dimensions": ["total", "people"],
      ], "options")
    _ = try await calls.smart(all, page: 3, sort: .oldest)
    expect(["query": "qu", "queryAssetId": "qa", "order": "asc", "page": 3, "size": 100], "smart")
    _ = try await calls.metadata(all, page: 2, sort: .oldest)
    expect(
      ["description": "de", "originalFileName": "fi", "libraryView": "spaces", "order": "asc", "page": 2, "size": 100], "metadata"
    )
    #expect(try await calls.total(all) == 7)
    expect(["description": "de", "libraryView": "spaces"], "statistics")
  }

  @Test func theOrderIsNamedOrLeftToTheServer() async throws {
    let server = Server(), calls = SearchCalls(ApiCaller(server))
    func order(_ run: () async throws -> Void) async throws -> String? {
      try await run()
      return server.sent.last?.body == nil ? server.query["order"]?.first : server.body["order"] as? String
    }
    #expect(try await order { _ = try await calls.smart(all, page: 1, sort: .newest) } == "desc")
    #expect(try await order { _ = try await calls.smart(all, page: 1, sort: .relevance) } == nil)
    #expect(try await order { _ = try await calls.metadata(all, page: 1, sort: .relevance) } == "desc")
    #expect(try await order { _ = try await calls.buckets(all, sort: .newest, byUploadDate: false) } == nil)
    #expect(try await order { _ = try await calls.buckets(all, sort: .oldest, byUploadDate: false) } == "asc")
  }

  @Test func theTimelineTakesEveryFilter() async throws {
    let server = Server(), calls = SearchCalls(ApiCaller(server))
    let want: [String: [String]] = [
      "albumId": ["al"], "personIds": ["person:1", "person:2"], "spacePersonIds": ["sp1", "sp2"], "tagIds": ["t1", "t2"],
      "country": ["co"],
      "state": ["st"], "city": ["ci"], "make": ["ma"], "model": ["mo"], "rating": ["4"], "type": ["VIDEO"],
      "isFavorite": ["true"],
      "isInAlbum": ["true"], "isNotInAlbum": ["false"], "visibility": ["archive"], "ocr": ["oc"], "description": ["de"],
      "originalFileName": ["fi"], "takenAfter": ["af"], "takenBefore": ["be"], "ownerId": ["ow"], "spaceId": ["sp"],
      "withSharedSpaces": ["true"], "withSharedFavorites": ["true"], "withPartners": ["false"], "libraryView": ["spaces"], "order": ["asc"],
      "orderBy": ["createdAt"]
    ]
    _ = try await calls.buckets(all, sort: .oldest, byUploadDate: true)
    #expect(server.query == want)
    _ = try? await calls.bucket(all, "2024-06-01", sort: .oldest, byUploadDate: true)
    #expect(
      server.query == want.merging(["timeBucket": ["2024-06-01"]]) { $1 } && server.sent.last?.path == ["timeline", "bucket"])
  }

  @Test func suggestionListsTakeWhatTheyCan() async throws {
    let server = Server(), calls = SearchCalls(ApiCaller(server))
    let want: [String: [String]] = [
      "albumId": ["al"], "personIds": ["person:1", "person:2"], "tagIds": ["t1", "t2"], "country": ["co"], "state": ["st"],
      "city": ["ci"],
      "make": ["ma"], "model": ["mo"], "rating": ["4"], "mediaType": ["VIDEO"], "isFavorite": ["true"], "isInAlbum": ["true"],
      "isNotInAlbum": ["false"], "takenAfter": ["af"], "takenBefore": ["be"], "ownerId": ["ow"], "spaceId": ["sp"],
      "withSharedSpaces": ["true"],
    ]
    _ = try? await calls.suggestions(all)
    #expect(server.query == want && server.sent.last?.path == ["search", "suggestions", "filters"])
    _ = try await calls.cities(all, of: "Spain")
    var cities = want.merging(["country": ["Spain"], "type": ["city"]]) { $1 }
    cities["state"] = nil
    cities["city"] = nil
    #expect(server.query == cities)
    // In a space, space people go by the one name these know.
    var space = SearchParams()
    space.spacePersonIds = ["sp1"]
    space.spaceId = "s"
    _ = try? await calls.suggestions(space)
    #expect(server.query == ["personIds": ["sp1"], "spaceId": ["s"]])
    _ = try await calls.cities(space, of: "x")
    #expect(server.query["personIds"] == ["sp1"])
  }

  @Test func whatIsEmptyStaysOffTheWire() async throws {
    let server = Server(), calls = SearchCalls(ApiCaller(server))
    var p = SearchParams()
    p.personIds = []
    p.tagIds = []
    _ = try await calls.options(p)
    #expect(sameJSON(server.body, ["dimensions": ["availability"]]))
    p.untagged = true
    p.tagIds = ["t"]
    p.type = .all
    p.libraryView = .both
    _ = try await calls.options(p)
    #expect(sameJSON(server.body, ["dimensions": ["availability"], "tagIds": NSNull()]))
    p.type = .image
    p.visibility = .timeline
    p.libraryView = .personal
    p.untagged = false
    _ = try await calls.metadata(p, page: 1, sort: .newest)
    let want: [String: Any] = [
      "tagIds": ["t"], "type": "IMAGE", "visibility": "timeline", "libraryView": "personal", "order": "desc", "page": 1,
      "size": 100
    ]
    #expect(sameJSON(server.body, want))
  }

  @Test func anOlderServersPeopleGoByTheirProfile() async throws {
    let lists = """
      {"cameraMakes":["m"],"countries":["c"],"hasAssetsInAlbum":true,"hasAssetsNotInAlbum":false,"hasFavorites":true,"hasUnnamedPeople":true,
       "mediaTypes":["VIDEO"],"ratings":[2],"tags":[{"id":"t","value":"v"}],"people":[
        {"id":"identity-1","name":"Pia","primaryProfile":{"id":"p1","type":"space-person","spaceId":"s1"}},
        {"id":"identity-2","name":"Anna","primaryProfile":{"id":"p2","type":"user-person"}}, {"id":"bare","name":"Old"}]}
      """
    let calls = SearchCalls(ApiCaller(Server(["search/suggestions/filters": lists])))
    let photos = try await calls.suggestions(SearchParams())
    #expect(photos.people?.map(\.person.filterId) == ["space-person:p1", "person:p2", "bare"])
    #expect(
      photos.people?.map(\.person.profile) == [
        PersonProfile(id: "p1", kind: .spacePerson, space: "s1"), PersonProfile(id: "p2", kind: .person), nil,
      ])
    let a = try #require(photos.availability)
    #expect(a.hasAssets && a.hasAssetsInAlbum && !a.hasAssetsNotInAlbum && a.hasFavorites && !a.hasImages && a.hasVideos)
    #expect(a.hasPeople && a.hasTags && a.hasPlaces && a.hasCameras && a.hasRatings && photos.hasUnnamedPeople == true)
    var space = SearchParams()
    space.spaceId = "s1"
    #expect(try await calls.suggestions(space).people?.map(\.person.filterId) == ["p1", "p2", "bare"])
    let empty =
      #"{"cameraMakes":[],"countries":[],"hasAssetsInAlbum":false,"hasAssetsNotInAlbum":true,"hasFavorites":false,"hasUnnamedPeople":false,"mediaTypes":["IMAGE"],"ratings":[],"tags":[],"people":[]}"#
    let none = try #require(
      try await SearchCalls(ApiCaller(Server(["search/suggestions/filters": empty]))).suggestions(SearchParams()).availability)
    #expect(none.hasAssets && none.hasImages && !none.hasVideos && none.hasAssetsNotInAlbum && !none.hasAssetsInAlbum)
    #expect(!none.hasPeople && !none.hasTags && !none.hasPlaces && !none.hasCameras && !none.hasRatings && !none.hasFavorites)
  }

  /// `hasSharedFavorites` came later than the rest (specs/2026-12-05-shared-favorites-design.md): a server that leaves it
  /// out has none to offer, in either answer.
  @Test func sharedFavoritesAreOnlyWhereTheServerSaysSo() async throws {
    let lists = #""cameraMakes":[],"countries":[],"mediaTypes":[],"ratings":[],"tags":[],"people":[],"hasUnnamedPeople":false,"#
    let others = """
      "hasAssets":true,"hasAssetsInAlbum":false,"hasAssetsNotInAlbum":true,"hasCameras":false,"hasFavorites":true,"hasImages":true,
      "hasPeople":false,"hasPlaces":false,"hasRatings":false,"hasTags":false,"hasVideos":false
      """
    for (said, has) in [("", false), (#","hasSharedFavorites":false"#, false), (#","hasSharedFavorites":true"#, true)] {
      let calls = SearchCalls(ApiCaller(Server([
        "search/options": #"{"stale":false,"availability":{\#(others)\#(said)}}"#,
        "search/suggestions/filters": #"{\#(lists)"hasAssetsInAlbum":false,"hasAssetsNotInAlbum":true,"hasFavorites":true\#(said)}"#,
      ])))
      #expect(try await calls.options(SearchParams()).availability?.hasSharedFavorites == has, "options \(said)")
      #expect(try await calls.suggestions(SearchParams()).availability?.hasSharedFavorites == has, "suggestions \(said)")
    }
  }

  @Test func aPageKnowsTheNext() async throws {
    func next(_ value: String) async throws -> Int? {
      let albums = #"{"count":0,"facets":[],"items":[],"total":0}"#
      let page = #"{"albums":\#(albums),"assets":{"count":0,"facets":[],"items":[],"total":0,"nextPage":\#(value)}}"#
      return try await SearchCalls(ApiCaller(Server(["search/smart": page]))).smart(SearchParams(), page: 1, sort: .newest).next
    }
    #expect(try await next(#""2""#) == 2)
    #expect(try await next("null") == nil)
    #expect(try await next(#""x""#) == nil)
  }

  /// The spaces of results the device has no row of (B15): `POST /assets/spaces` with the ids, at most 1,000 a call, as the
  /// web's badges ask; a photo in none, or named by a bad id, is left out. An older server, which has no such call, fails.
  @Test func theSpacesOfResults() async throws {
    let one = RemoteId("a7a026e9-9ca1-4960-8197-fb1adc269894")!, two = RemoteId("5ec2c666-2090-4b1d-8ade-27503d58745c")!
    let space = RemoteId("fd5da66e-5b01-424b-844a-19c2c6cb252b")!
    let answer = #"{"assets":[{"assetId":"\#(one)","spaceIds":["\#(space)","bad"]},{"assetId":"\#(two)","spaceIds":[]},{"assetId":"bad","spaceIds":["\#(space)"]}]}"#
    let server = Server(["assets/spaces": answer])
    let ids = [one, two] + (0..<1_200).map { RemoteId(high: 7, low: UInt64($0)) }
    let found = try await SearchCalls(ApiCaller(server)).spaces(of: ids)
    #expect(found == [one: [space]])
    #expect(server.sent.map(\.method) == ["POST", "POST"] && server.sent.allSatisfy { $0.path == ["assets", "spaces"] })
    let bodies = server.sent.map { try! JSONSerialization.jsonObject(with: $0.body!) as! [String: [String]] }
    #expect(bodies.map { $0["assetIds"]?.count } == [1_000, 202] && bodies[0]["assetIds"]?.first == "\(one)")
    await #expect(throws: (any Error).self) { try await SearchCalls(ApiCaller(Server())).spaces(of: [one]) }
  }

  @Test func aStaleAnswerSaysSo() async throws {
    let people =
      #"[{"id":"x","filterId":"space-person:p","name":"P","count":3,"isSelected":true,"primaryProfile":{"id":"p","type":"space-person","spaceId":"s"}}]"#
    let part = try await SearchCalls(ApiCaller(Server(["search/options": "{\"stale\":true,\"people\":\(people)}"]))).options(
      SearchParams(), [.people])
    #expect(
      part.stale && part.people?.first?.person.profile == PersonProfile(id: "p", kind: .spacePerson, space: "s")
        && part.people?.first?.isPet == nil)
    #expect(part.availability == nil && part.total == nil && part.tags == nil)
  }

  @Test func whichServerItIs() async throws {
    let features = try JSONSerialization.data(
      withJSONObject: (SearchContractTests.set["server-features"].answer as! [String: Any]))
    func ask(_ version: String, _ change: (inout [String: Any]) -> Void) async throws -> SearchServer {
      var json = try JSONSerialization.jsonObject(with: features) as! [String: Any]
      change(&json)
      let text = String(decoding: try JSONSerialization.data(withJSONObject: json), as: UTF8.self)
      let v = version.split(separator: ".")
      let answer = "{\"featureLevel\":1,\"major\":\(v[0]),\"minor\":\(v[1]),\"patch\":\(v[2]),\"prerelease\":null}"
      return try await SearchCalls(ApiCaller(Server(["server/version": answer, "server/features": text]))).capabilities()
    }
    // Declared sync types decide, whatever the version says; without them it has to be above Immich's own.
    #expect(try await ask("3.4.2") { _ in }.isGallery)
    #expect(try await !ask("6.0.0") { $0["syncRequestTypes"] = ["AssetsV1"] }.isGallery)
    #expect(try await ask("5.0.1") { $0["syncRequestTypes"] = nil }.isGallery)
    #expect(try await !ask("5.0.0") { $0["syncRequestTypes"] = nil }.isGallery)
    #expect(try await !ask("4.9.9") { $0["syncRequestTypes"] = nil }.isGallery)
    let off = try await ask("6.0.0") {
      $0["searchOptions"] = false; $0["localTakenRange"] = nil; $0["searchFavoritesAcrossSpaces"] = true
    }
    #expect(!off.hasOptions && !off.localTakenRange && off.favoritesAcrossSpaces)
    // Widgets gate on features by name: what is on is listed, what is off or missing is not.
    #expect(
      off.features.contains("searchFavoritesAcrossSpaces") && off.features.contains("map")
        && !off.features.contains("searchOptions") && !off.features.contains("localTakenRange")
        && !off.features.contains("smartSearch") && !off.features.contains("syncRequestTypes"))
    #expect(try await ask("6.0.0") { $0["smartSearch"] = true }.features.contains("smartSearch"))
    // Features that cannot be read are stock's; features that could not be asked for are a failure to tell.
    await #expect(throws: AppError.self) {
      try await SearchCalls(
        ApiCaller(Server(["server/version": #"{"featureLevel":1,"major":6,"minor":0,"patch":0,"prerelease":null}"#]))
      ).capabilities()
    }
  }
}
