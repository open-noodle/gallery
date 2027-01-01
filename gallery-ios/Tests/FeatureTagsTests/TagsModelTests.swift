import CoreAPI
import CoreModel
import Synchronization
import Testing
@testable import FeatureTags

/// Collections' tags and the Tags page: the last list, the server's, and neither while tags are off.
@MainActor @Suite(.timeLimit(.minutes(1)))
struct TagsModelTests {
  static func id(_ n: UInt64) -> RemoteId { RemoteId(high: 0, low: n) }
  static let list = TagList([
    TagEntry("Trips", ids: [id(1), id(2)], count: 3, cover: id(9)), TagEntry("Trips/Ski", ids: [id(3)], count: 1, cover: id(8)),
  ])

  final class Calls: TagsPort {
    let last: TagList?, now: Mutex<TagList?>
    init(last: TagList? = nil, now: TagList? = nil) {
      self.last = last
      self.now = Mutex(now)
    }
    func kept() async -> TagList? { last }
    func read() async throws -> TagList {
      guard let now = now.withLock({ $0 }) else { throw AppError.offline }
      return now
    }
    func keptPhotos(_: String) async -> [RemoteId]? { nil }
    func photos(_: String, ids _: [RemoteId]) async throws -> [RemoteId] { [] }
  }

  private func model(_ calls: Calls, on: [Bool] = [true]) -> TagsModel {
    TagsModel(TagsServices(
      calls: calls, isOn: { AsyncStream { for now in on { $0.yield(now) }; $0.finish() } },
      rows: { ids in Dictionary(uniqueKeysWithValues: ids.filter { $0 == Self.id(9) }.map { ($0, RowKey(low: 90)) }) }))
  }

  @Test func theListComesWithTheCoversOfThisPhone() async {
    let model = model(Calls(now: Self.list))
    #expect(!model.hasSome && model.state == .loading)
    await model.run()
    #expect(model.hasSome && model.state == .ready)
    #expect(model.cover(Self.list["Trips"]!) == RowKey(low: 90) && model.cover(Self.list["Trips/Ski"]!) == nil)
  }

  @Test func offlineTheLastListStays() async {
    let kept = model(Calls(last: Self.list))
    await kept.run()
    #expect(kept.list == Self.list && kept.state == .ready)
    let calls = Calls(), none = model(calls)
    await none.run()
    #expect(!none.hasSome && none.state == .failed)
    calls.now.withLock { $0 = Self.list }
    await none.refresh()
    #expect(none.hasSome && none.state == .ready)
  }

  @Test func withTagsTurnedOffThereAreNone() async {
    let model = model(Calls(last: Self.list, now: Self.list), on: [true, false])
    await model.run()
    #expect(!model.hasSome && model.state == .ready)
  }

  @Test func aTagLeadsToTheTagsUnderItOrToItsPhotos() async {
    let model = model(Calls(now: Self.list))
    await model.run()
    #expect(model.route(Self.list["Trips"]!) == .tags(path: "Trips"))
    #expect(model.route(Self.list["Trips/Ski"]!) == .tag("Trips/Ski", ids: [Self.id(3)]))
    #expect(model.ids("Trips", or: [Self.id(1)]) == [Self.id(1), Self.id(2)], "from a photo's chip with one of its ids")
    #expect(model.ids("New", or: [Self.id(7)]) == [Self.id(7)])
  }
}
