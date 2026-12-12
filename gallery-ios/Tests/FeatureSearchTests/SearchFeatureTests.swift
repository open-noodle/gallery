import CoreAPI
import CoreModel
@testable import FeatureSearch
import Foundation
import Synchronization
import Testing

/// A server that says what it can do and counts the option requests.
final class FakeOptions: SearchOptionCalls {
  let server: SearchServer
  let asked = Mutex<[String]>([])
  init(_ server: SearchServer) { self.server = server }

  func capabilities() async throws -> SearchServer {
    asked.withLock { $0.append("capabilities") }
    return server
  }

  func options(_ p: SearchParams, _ dimensions: Set<SearchDimension>) async throws -> SearchOptionsPart {
    asked.withLock { $0.append(dimensions.first?.rawValue ?? "availability") }
    var part = SearchOptionsPart()
    if dimensions.isEmpty {
      part.availability = SearchAvailability(
        hasAssets: true, hasPeople: true, hasTags: false, hasPlaces: true, hasCameras: true, hasRatings: false, hasImages: true,
        hasVideos: false, hasFavorites: true, hasAssetsInAlbum: true, hasAssetsNotInAlbum: true
      )
    }
    if dimensions.contains(.total) { part.total = 12 }
    if dimensions.contains(.places) { part.countries = [SearchCountry("Japan", count: 3, cities: [SearchNamedCount("Kyoto", count: 3)])] }
    return part
  }

  func suggestions(_ p: SearchParams) async throws -> SearchOptionsPart {
    asked.withLock { $0.append("suggestions") }
    var part = SearchOptionsPart()
    part.countries = [SearchCountry("Japan")]
    return part
  }

  func cities(_ p: SearchParams, of country: String) async throws -> [SearchNamedCount] { [SearchNamedCount("Kyoto")] }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct SearchFeatureTests {
  func feature(_ options: FakeOptions) -> SearchFeature {
    SearchFeature(SearchPorts(results: FakeResults(), options: options, local: FakeLocal(here: [:]), rows: ServerRows()))
  }

  /// Given Gallery with options, when the Photos tab first shows, then the Library's availability and each list are asked for
  /// once, and kept for the first search.
  @Test func theLibrarysOptionsAreReadOnceBeforeTheFirstSearch() async throws {
    let options = FakeOptions(gallery), search = feature(options)
    search.warm(.photos())
    search.warm(.photos())
    for _ in 0..<2_000 where search.warmed[.photos()] == nil { try await Task.sleep(for: .milliseconds(1)) }
    let warmed = try #require(search.warmed[.photos()])
    let asked = options.asked.withLock { $0 }
    #expect(asked.prefix(2) == ["capabilities", "availability"])
    #expect(Set(asked.dropFirst(2)) == Set(SearchDimension.allCases.map(\.rawValue)) && asked.count == 2 + SearchDimension.allCases.count)
    #expect(warmed.availability?.hasPeople == true && warmed.lists.total == 12 && warmed.lists.countries?.first?.name == "Japan")
    #expect(search.server == gallery)
    search.warm(.photos())
    try await Task.sleep(for: .milliseconds(20))
    #expect(options.asked.withLock { $0.count } == asked.count)
  }

  /// Given an older Gallery server, then its lists without counts; given stock Immich, nothing but what it can do.
  @Test func olderServersAndStockImmich() async throws {
    let older = FakeOptions(SearchServer(isGallery: true, hasOptions: false, localTakenRange: true))
    let a = feature(older)
    await a.prime(.photos())
    #expect(older.asked.withLock { $0 } == ["capabilities", "suggestions"])
    #expect(a.warmed[.photos()]?.hasCounts == false && a.warmed[.photos()]?.lists.countries?.first?.name == "Japan")
    let stock = FakeOptions(.stock)
    let b = feature(stock)
    await b.prime(.photos())
    #expect(stock.asked.withLock { $0 } == ["capabilities"] && b.warmed[.photos()] == .unsupported)
  }
}
