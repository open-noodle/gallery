import CoreModel
import Foundation
import Testing

struct CollectionSortFixtureTests {
  static let suite = Fixtures.suite("collection_sort")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 45)
    #expect(Self.suite.cases.allSatisfy { $0.tags.isEmpty && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      let i = s.input, e = s.expected as? [String: Any]
      #expect(e != nil || s.expected == nil || s.expected is NSNull, "an answer of a kind this runner does not know")
      func rows() throws -> [[String: Any]] { try #require(Self.suite.resolve(i["items"]) as? [[String: Any]]) }
      func query() throws -> String { try #require(i["query"] as? String) }
      func reverse() throws -> Bool { try #require(i["reverse"] as? Bool) }
      func mode<M: RawRepresentable<String>>(_: M.Type) throws -> M {
        let raw = try #require(i["mode"] as? String)
        return try #require(M(rawValue: raw))
      }
      switch s.fn {
      case "filterAndSortSpaceAlbums":
        let out = filterAndSort(try rows().map(album), query: try query(), mode: try mode(SpaceAlbumSortMode.self), reverse: try reverse())
        #expect(out.map(\.id) == e?["ids"] as? [String])
        #expect(out.map(\.name) == e?["names"] as? [String])
      case "filterAndSortSpaces":
        let out = filterAndSort(try rows().map(space), query: try query(), mode: try mode(SpaceSortMode.self), reverse: try reverse())
        #expect(out.map(\.id) == e?["ids"] as? [String])
        #expect(out.map(\.name) == e?["names"] as? [String])
      case "spaceAlbumSortMode":
        let m = try mode(SpaceAlbumSortMode.self)
        let got: [String: Any] = ["label": m.label, "defaultOrder": m.defaultOrder.rawValue, "effectiveOrder": m.order(reverse: try reverse()).rawValue]
        #expect(same(got, withoutStoreIndex(s.expected)))
      case "spaceSortMode":
        let m = try mode(SpaceSortMode.self)
        let got: [String: Any] = ["label": m.label, "defaultOrder": m.defaultOrder.rawValue, "effectiveOrder": m.order(reverse: try reverse()).rawValue]
        #expect(same(got, withoutStoreIndex(s.expected)))
      case "spaceAlbumSortModes":
        let all = SpaceAlbumSortMode.allCases
        #expect(same(["order": all.map(\.rawValue), "labels": all.map(\.label)], s.expected))
      default: Issue.record("no runner for \(s.fn)")
      }
    }
  }

  /// Flutter stores a sort as its index; the app stores the raw value, so the index is not compared.
  private func withoutStoreIndex(_ expected: Any?) -> Any? {
    guard var e = expected as? [String: Any] else { return expected }
    e["storeIndex"] = nil
    return e
  }

  private func date(_ value: Any?) throws -> Date? {
    guard let text = value as? String else { return nil }
    return try Date(text, strategy: Date.ISO8601FormatStyle(includingFractionalSeconds: true))
  }

  private func known(_ value: Any?) throws -> Date {
    let found = try date(value)
    return try #require(found)
  }

  private func album(_ j: [String: Any]) throws -> SpaceAlbumItem {
    SpaceAlbumItem(
      id: try #require(j["id"] as? String), name: try #require(j["name"] as? String), description: j["description"] as? String,
      assetCount: try #require(j["assetCount"] as? Int), linkedAt: try known(j["linkedAt"]),
      updatedAt: try known(j["updatedAt"]), createdAt: try known(j["createdAt"]),
      startDate: try date(j["startDate"]), endDate: try date(j["endDate"])
    )
  }

  private func space(_ j: [String: Any]) throws -> SpaceItem {
    SpaceItem(
      id: try #require(j["id"] as? String), name: try #require(j["name"] as? String),
      createdAt: try known(j["createdAt"]), updatedAt: try date(j["updatedAt"]),
      lastActivityAt: try date(j["lastActivityAt"]), memberCount: j["memberCount"] as? Int, assetCount: j["assetCount"] as? Int
    )
  }
}
