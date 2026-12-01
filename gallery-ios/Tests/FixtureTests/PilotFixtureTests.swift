import CoreModel
import Foundation
import Testing

struct ScrollDrainFixtureTests {
  static let suite = Fixtures.suite("scroll_drain")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 41)
    #expect(Self.suite.cases.allSatisfy { $0.tags.isEmpty && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      let i = s.input, e = s.expected as? [String: Any]
      #expect(e != nil || s.expected == nil || s.expected is NSNull, "an answer of a kind this runner does not know")
      func bool(_ k: String) throws -> Bool { try #require(i[k] as? Bool) }
      switch s.fn {
      case "decideScrollDrain":
        let drain = ScrollDrain(
          hasPending: try bool("hasPending"), segmentsLoaded: try bool("segmentsLoaded"), laidOut: try bool("laidOut"),
          segmentMatched: try bool("segmentMatched"), isOverviewTimeline: try bool("isOverviewTimeline"),
          attempts: try #require(i["attempts"] as? Int), maxAttempts: try #require(i["maxAttempts"] as? Int),
          pendingSpaceId: i["pendingSpaceId"] as? String, timelineSpaceId: i["timelineSpaceId"] as? String
        )
        #expect(drain.action.rawValue == e?["action"] as? String)
      case "findMatchingSegmentIndex":
        let dates = try #require(i["segmentDates"] as? [Any])
        let target = try #require(day(i["target"]))
        let found = matchingSegment(dates.map { day($0) }, target: target)
        #expect(e?.keys.first == "index" && same(found, e?["index"]))
      case "segmentsAreOverview":
        let names = i["segments"] as? [String]
        let kinds = names?.compactMap(SegmentKind.init)
        #expect(kinds?.count == names?.count)
        #expect(segmentsAreOverview(kinds) == e?["isOverview"] as? Bool)
      case "drainableSegments":
        let state = try #require(i["state"] as? String)
        #expect(["data", "error", "loading", "loading_with_previous"].contains(state))
        let loading = state.hasPrefix("loading")
        let holds = state == "data" || state == "loading_with_previous"
        let stream = StreamState(value: holds ? i["segments"] as? [String] : nil, isLoading: loading)
        #expect(e?.keys.first == "segments" && same(stream.drainable, e?["segments"]))
      case "decideScrollResolve":
        let outcome = ScrollResolveOutcome(
          stillMounted: try bool("stillMounted"), stillHasClients: try bool("stillHasClients"),
          targetUnchanged: try bool("targetUnchanged")
        )
        #expect(outcome.rawValue == e?["outcome"] as? String)
      default: Issue.record("no runner for \(s.fn)")
      }
    }
  }

  private func day(_ value: Any?) -> CalendarDay? {
    guard let parts = (value as? String)?.prefix(10).split(separator: "-").compactMap({ Int($0) }), parts.count == 3 else { return nil }
    return CalendarDay(year: parts[0], month: parts[1], day: parts[2])
  }
}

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
        let got: [String: Any] = ["storeIndex": m.storeIndex, "label": m.label, "defaultOrder": m.defaultOrder.rawValue, "effectiveOrder": m.order(reverse: try reverse()).rawValue]
        #expect(same(got, s.expected))
      case "spaceSortMode":
        let m = try mode(SpaceSortMode.self)
        let got: [String: Any] = ["storeIndex": m.storeIndex, "label": m.label, "defaultOrder": m.defaultOrder.rawValue, "effectiveOrder": m.order(reverse: try reverse()).rawValue]
        #expect(same(got, s.expected))
      case "spaceAlbumSortModes":
        let all = SpaceAlbumSortMode.allCases
        #expect(same(["order": all.map(\.rawValue), "labels": all.map(\.label)], s.expected))
      default: Issue.record("no runner for \(s.fn)")
      }
    }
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
