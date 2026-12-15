import CoreAPI
import CoreModel
import Foundation
import Testing

/// The album list's order, pinned albums first, as upstream's `RemoteAlbumService.sortAlbums` has it.
struct AlbumSortFixtureTests {
  static let suite = Fixtures.suite("album_sort")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 4)
    #expect(Self.suite.cases.allSatisfy { Set($0.tags).isSubset(of: ["native-differs"]) && !$0.steps.isEmpty })
  }

  /// `native-differs`: equal albums are ordered by name and id here, so inside a run of `ties` the order is not compared.
  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      #expect(s.fn == "sortAlbums", "no runner for \(s.fn)")
      let i = s.input, e = try #require(s.expected as? [String: Any])
      let rows = try #require(Self.suite.resolve(i["items"]) as? [[String: Any]])
      let albums = try rows.map(album)
      let wire = Dictionary(uniqueKeysWithValues: zip(albums.map(\.id), try rows.map { try #require($0["id"] as? String) }))
      let name = try #require(i["mode"] as? String), reverse = try #require(i["reverse"] as? Bool)
      let mode = try #require(Self.modes[name])
      let out = sortAlbums(albums, AlbumSort(mode, reverse: reverse))
      let ids = out.compactMap { wire[$0.id] }, expected = try #require(e["ids"] as? [String])
      let ties = (e["ties"] as? [[String]]) ?? []
      #expect(ties.isEmpty != c.tags.contains("native-differs"), "ties only where the case says the apps differ")
      #expect(runs(ids, ties) == runs(expected, ties), "\(mode) \(reverse)")
      if ties.isEmpty { #expect(out.map(\.name) == e["names"] as? [String]) }
    }
  }

  /// Flutter's names of the modes.
  private static let modes: [String: AlbumSortMode] = [
    "title": .title, "assetCount": .photoCount, "lastModified": .lastModified, "created": .created, "mostRecent": .mostRecent,
    "mostOldest": .oldest,
  ]

  /// Each id of a run of ties stands for its run, so only where the run is counts.
  private func runs(_ ids: [String], _ ties: [[String]]) -> [String] {
    let run = Dictionary(uniqueKeysWithValues: ties.enumerated().flatMap { n, ids in ids.map { ($0, "tie \(n)") } })
    return ids.map { run[$0] ?? $0 }
  }

  private func time(_ value: Any?) throws -> Int64? {
    guard let text = value as? String else { return nil }
    let date = try Date(text, strategy: Date.ISO8601FormatStyle(includingFractionalSeconds: true))
    return Int64((date.timeIntervalSince1970 * 1000).rounded())
  }

  private func album(_ j: [String: Any]) throws -> Album {
    let text = try #require(j["id"] as? String), name = try #require(j["name"] as? String)
    let created = try time(j["createdAt"]), updated = try time(j["updatedAt"])
    let id = try #require(RemoteId(text))
    var album = Album(id: id, name: name, createdAt: try #require(created), updatedAt: try #require(updated))
    album.isPinned = try #require(j["isPinned"] as? Bool)
    album.photos = try #require(j["assetCount"] as? Int)
    album.firstAt = try time(j["firstAt"])
    album.lastAt = try time(j["lastAt"])
    return album
  }
}
