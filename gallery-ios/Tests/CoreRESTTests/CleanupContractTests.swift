import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// The 76 recorded cleanup requests, walked through the real sessions in the order they were recorded. A request that was not
/// recorded, or a second one like it, fails.
@MainActor struct CleanupContractTests {
  nonisolated static let set = ContractSet("cleanup_contract")
  static func id(_ label: String) -> String { set.ids["asset:\(label)"]! }
  static func ids(_ labels: String...) -> [String] { labels.map { id($0) } }

  actor Memory: CleanupStore {
    var files: [String: Data] = [:]
    func load(_ key: String) -> Data? { files[key] }
    func save(_ key: String, _ data: Data?) { files[key] = data }
  }

  /// A walk over the recordings with these numbers.
  struct Walk {
    let server: ContractServer
    let calls: CleanupCalls
    let store = Memory()

    init(_ numbers: ClosedRange<Int>..., without: [String] = []) {
      let mine = CleanupContractTests.set.all.filter { contract in
        numbers.contains { $0.contains(Int(contract.name.prefix(3))!) } && !without.contains(contract.name)
      }
      server = ContractServer(mine, onceEach: true)
      calls = CleanupCalls(server.caller) { TimeZone(identifier: "Europe/Lisbon")! }
      expected = mine.map(\.name)
    }
    let expected: [String]

    @MainActor func session(_ target: CleanupTarget, _ filters: CleanupFilters? = nil) -> CleanupSession {
      CleanupSession(target, user: "me", server: calls, store: store, filters: filters, pageSize: 4) { true }
    }

    @MainActor func series(_ queue: CleanupQueue) -> CleanupSeriesSession {
      CleanupSeriesSession(queue, user: "me", server: calls, store: store, pageSize: 4) { true }
    }

    func done() -> [String] {
      #expect(server.unmatched == [])
      #expect(server.served.sorted() == expected.sorted())
      return server.served
    }
  }

  @Test func everyRecordingIsReplayed() async throws {
    var served: [String] = []
    served += try await overview()
    served += try await rewind()
    served += try await finishedInOneGo()
    served += try await blurry()
    served += await details()
    served += try await photoQueues()
    served += try await bursts()
    served += try await duplicates()
    served += await noCleanup()
    #expect(Self.set.all.count == 76)
    #expect(served.sorted() == Self.set.all.map(\.name).sorted())
  }

  // MARK: Walks

  private func supported(_ walk: Walk) async throws -> CleanupCalendar {
    guard case let .supported(calendar) = await CleanupSupport.probe(.gallery, walk.calls) else {
      throw AppError.unsupported
    }
    return calendar
  }

  func overview() async throws -> [String] {
    let walk = Walk(10...19, without: ["011-calendar-no-cleanup"])
    let calendar = try await supported(walk)
    #expect(calendar.days.count == 366 && calendar.day(1224)?.isReviewed == true && calendar.day(815)?.isReviewed == false)
    #expect(calendar.streak == 1 && calendar.daysReviewed == 1 && calendar.nextUnreviewed(after: 701) == 815)
    var cards: [CleanupCardState] = []
    for queue in CleanupQueue.quickWins { cards.append(.loaded(try await walk.calls.count(queue))) }
    let bytes = Self.set.all.filter { $0.name.contains("overview-count") }.map {
      (($0.answer as! [String: Any])["bytes"] as! NSNumber).int64Value
    }
    #expect(CleanupCardState.couldFree(cards) == bytes.reduce(0, +))
    #expect(try await walk.calls.cover(.blurry)?.id == Self.id("blurry-01"))
    let trash = try await walk.calls.trash()
    #expect(Self.same(trash.count, "018-overview-trash", "count"))
    // The today card, then the rewind it opens, which reads the day again.
    let years = try await walk.calls.years(1224)
    #expect(years.map(\.year) == [2021])
    let photos = try await walk.calls.photos(1224, year: 2021)
    let card = CleanupDayPhotos(years, photos: [2021: photos], marks: nil)
    #expect(card.collage.map(\.id) == [Self.id("x1")] && card.resume == nil)
    let session = walk.session(.rewind(monthDay: 1224))
    await session.load()
    #expect(session.state.load.isReady && session.state.alreadyDone == 1 && session.state.assets.isEmpty)
    return walk.done()
  }

  func rewind() async throws -> [String] {
    let walk = Walk(20...53)
    // Recorded twice over: from the overview, and as the rewind that is opened.
    let first = walk.session(.rewind(monthDay: 815)), session = walk.session(.rewind(monthDay: 815))
    await first.load()
    await session.load()
    #expect(session.state.assets.map(\.id) == Self.ids("p1", "p2", "q1", "q2", "q3"))
    #expect(session.state.years.map { [$0.year, $0.assets.count, $0.count] } == [[2022, 2, 2], [2020, 3, 3]])

    session.mark(Self.id("p1"), .keep)
    session.mark(Self.id("p2"), .favorite)
    session.mark(Self.id("q2"), .trash)
    let stopped = await session.applyAndStop()
    #expect(stopped.status == .applied && stopped.trashed == [Self.id("q2")] && !stopped.dayCompleted && stopped.canUndoTrash)
    #expect(try await session.restore(stopped) == [Self.id("q2")])

    let again = walk.session(.rewind(monthDay: 815))
    await again.load()
    #expect(
      again.state.alreadyDone == 2 && again.state.assets.map(\.id) == Self.ids("q1", "q2", "q3") && again.state.decided == 2
        && again.state.total == 5)
    again.mark(Self.id("q1"), .trash)
    let declined = await again.finishDay(keepTheRest: true) { _ in false }
    #expect(declined.status == .cancelled && again.state.marks.ids(.trash) == [Self.id("q1")])
    var asked: CleanupTrashCheck?
    let finished = await again.finishDay(keepTheRest: true) { check in
      asked = check
      return true
    }
    #expect(asked == CleanupTrashCheck(trashCount: 1, inSpaces: 1, external: 0, trashEnabled: true))
    #expect(finished.dayCompleted && finished.trashed == [Self.id("q1")] && finished.kept == 2 && finished.favorited == 0)
    let calendar = try await walk.calls.calendar()
    #expect(calendar.day(815)?.isReviewed == true && calendar.daysReviewed == 2)
    return walk.done()
  }

  func finishedInOneGo() async throws -> [String] {
    let walk = Walk(110...115)
    let session = walk.session(.rewind(monthDay: 621))
    await session.load()
    #expect(
      session.state.assets.map(\.id) == Self.ids("r1", "r2", "s1", "s2")
        && session.state.assets.map(\.city) == ["Faro", "Faro", "Braga", nil])
    session.cycle(Self.id("s1"))
    session.cycle(Self.id("s1"))
    session.mark(Self.id("r1"), .trash)
    var completed = 0
    session.onDayCompleted = { completed += 1 }
    let done = await session.finishDay(keepTheRest: true)
    #expect(done.status == .applied && done.dayCompleted && completed == 1 && done.favorited == 1 && session.state.assets.isEmpty)
    #expect(session.state.alreadyDone == 3)
    #expect(try await walk.calls.calendar().daysReviewed == Self.number("115-calendar-after-621", "daysReviewed"))
    return walk.done()
  }

  func blurry() async throws -> [String] {
    let walk = Walk(60...73)
    let session = walk.session(.queue(.blurry))
    await session.load()
    await session.settled()
    // Four to a page: twelve leave more than ten undecided.
    #expect(session.state.assets.count == 12 && session.state.hasMore)
    let b = (1...5).map { Self.id("blurry-0\($0)") }
    session.mark(b[0], .trash)
    session.mark(b[1], .trash)
    try await Self.until { session.state.assets.count == 13 }
    await session.settled()
    #expect(!session.state.hasMore && session.state.assets.first?.reason == .blurry && session.state.assets.last?.reason == .dark)
    session.mark(b[2], .favorite)
    session.mark(b[3], .keep)
    session.mark(b[4], .keep)
    session.undo()
    #expect(session.state.marks.ids == Array(b.prefix(4)))
    let applied = await session.applyAndStop()
    #expect(applied.status == .applied && applied.trashed == [b[0], b[1]])
    #expect(try await session.restore(applied) == [b[0], b[1]])
    var filters = CleanupFilters(.blurry)
    filters.strictness = .strict
    filters.reason = .dark
    filters.hidesFaces = false
    await session.setFilters(filters)
    #expect(session.state.assets.map(\.fileName) == ["dark-2.png", "dark-1.png"])
    return walk.done()
  }

  func details() async -> [String] {
    let walk = Walk(100...101)
    let (asset, albums) = await walk.calls.details(Self.id("q2"))
    #expect(
      asset?.id == Self.id("q2")
        && asset?.exifInfo?.make.valueOrNil == (Self.set["100-details-asset-q2"].answer as! [String: Any]).exif("make"))
    #expect(albums?.map(\.albumName) == ["Summer"])
    return walk.done()
  }

  func photoQueues() async throws -> [String] {
    let walk = Walk(200...233)
    func count(_ filters: CleanupFilters, _ recorded: String) async throws {
      #expect(Self.same(try await walk.calls.count(filters.queue, filters).count, recorded, "count"))
    }
    try await count(CleanupFilters(.blurry), "200-queues-blurry-count")
    let session = walk.session(.queue(.blurry))
    await session.load()
    await session.settled()
    var blurry = CleanupFilters(.blurry)
    blurry.reason = .blurry
    try await count(blurry, "204-queues-blurry-reason-count")
    await session.setFilters(blurry)
    await session.settled()
    session.mark(Self.id("blurry-13"), .trash)
    session.mark(Self.id("blurry-14"), .favorite)
    session.mark(Self.id("blurry-15"), .keep)
    try await Self.until { walk.server.served.contains("208-queues-blurry-reason-page-4") }
    await session.settled()
    let applied = await session.applyAndStop()
    #expect(applied.trashed == [Self.id("blurry-13")])
    try await session.restore(applied)

    try await count(CleanupFilters(.screenshots), "220-queues-screenshots-count")
    let shots = walk.session(.queue(.screenshots))
    await shots.load()
    #expect(shots.state.assets.count == 4 && !shots.state.hasMore && shots.state.assets.contains { $0.width == nil })
    shots.mark(Self.ids("shot-1", "shot-2", "shot-3"), .trash)
    #expect(await shots.applyAndStop().trashed.count == 3)

    try await count(CleanupFilters(.spaceHogs), "230-queues-space-hogs-count")
    let hogs = walk.session(.queue(.spaceHogs))
    await hogs.load()
    #expect(hogs.state.assets.allSatisfy(\.isVideo) && hogs.state.assets.map(\.bytes) == [314_572_800, 157_286_400])
    var every = CleanupFilters(.spaceHogs)
    every.type = .all
    every.minSize = 52_428_800
    try await count(every, "232-queues-space-hogs-all-count")
    await hogs.setFilters(every)
    #expect(hogs.state.assets.map(\.id) == Self.ids("hog-1", "hog-2", "hog-3"))
    return walk.done()
  }

  func bursts() async throws -> [String] {
    let walk = Walk(300...305)
    #expect(Self.same(try await walk.calls.count(.bursts).count, "300-bursts-count", "count"))
    let session = walk.series(.bursts)
    await session.load()
    await session.settled()
    let all = session.state.series
    let a = try #require(all.first { $0.assets.contains { $0.id == Self.id("burst-a1") } }),
      b = try #require(all.first { $0.assets.contains { $0.id == Self.id("burst-b1") } })
    let c = try #require(all.first { $0.assets.contains { $0.id == Self.id("burst-c1") } })
    #expect(a.source == .burstId && b.source == .timeWindow && a.suggested == [Self.id("burst-a2")])
    session.decide(a.id)
    session.pick(b.id, .all)
    session.flip(b.id, Self.id("burst-b2"))
    session.decide(b.id)
    session.stack(c.id)
    let applied = await session.apply()
    #expect(
      applied.status == .applied && session.state.series.isEmpty
        && applied.trashed == Self.ids("burst-a1", "burst-a3", "burst-b2"))
    try await session.restore(applied)
    // Only a still has two photos.
    #expect(
      session.state.series.map(\.id) == [a.id] && session.state.series[0].assets.map(\.id) == Self.ids("burst-a1", "burst-a3"))
    return walk.done()
  }

  func duplicates() async throws -> [String] {
    let walk = Walk(310...314)
    let session = walk.series(.duplicates)
    await session.load()
    let series = session.state.series
    #expect(
      series.map(\.id) == ["a", "b", "c"].map { Self.set.ids["duplicate:\($0)"]! }
        && series.allSatisfy { $0.source == .duplicates })
    session.decide(series[0].id)
    session.flip(series[1].id, Self.id("dup-b2"))
    #expect(!session.decide(series[1].id))
    session.flip(series[1].id, Self.id("dup-b3"))
    session.decide(series[1].id)
    session.pick(series[2].id, .instead)
    session.decide(series[2].id)
    let applied = await session.apply()
    #expect(
      applied.status == .applied && applied.trashed == Self.ids("dup-a1", "dup-b1", "dup-b2") && session.state.series.isEmpty)
    try await session.restore(applied)
    #expect(session.state.series.isEmpty)
    return walk.done()
  }

  func noCleanup() async -> [String] {
    let walk = Walk(11...11)
    #expect(await CleanupSupport.probe(.gallery, walk.calls) == .unsupported)
    #expect(await CleanupSupport.probe(.stock, walk.calls) == .unsupported)
    #expect(await CleanupSupport.probe(.unknown, walk.calls) == .unknown)
    return walk.done()
  }

  /// Every field a photo came with is in the photo.
  @Test func everyFieldOfEveryPhotoIsRead() throws {
    var read = 0
    for contract in Self.set.all {
      let body = contract.answer as? [String: Any] ?? [:]
      let groups = (body["groups"] as? [[String: Any]] ?? []).flatMap { $0["assets"] as! [[String: Any]] }
      guard contract.request["path"] as? String != "/api/assets/\(Self.id("q2"))" else { continue }
      for json in (body["items"] as? [[String: Any]] ?? []) + (body["assets"] as? [[String: Any]] ?? []) + groups {
        guard json["kept"] != nil else { continue }
        let data = try JSONSerialization.data(withJSONObject: json)
        let photo = CleanupAsset(try JSONDecoder().decode(DTO.CleanupAssetDto.self, from: data))
        var back: [String: Any] = [
          "id": photo.id, "type": photo.isVideo ? "VIDEO" : "IMAGE", "originalFileName": photo.fileName,
          "localDateTime": photo.localDateTime,
          "thumbhash": photo.thumbhash ?? NSNull(), "width": photo.width ?? NSNull(), "height": photo.height ?? NSNull(),
          "duration": photo.duration ?? NSNull(), "fileSize": photo.bytes, "isFavorite": photo.isFavorite,
          "inAlbum": photo.inAlbum,
          "city": photo.city ?? NSNull(), "kept": photo.kept, "sharpness": photo.sharpness ?? NSNull(),
        ]
        back["reason"] = photo.reason?.rawValue
        for key in ["sharpness", "city", "duration", "width", "height", "thumbhash"] where json[key] == nil { back[key] = nil }
        #expect(sameJSON(back, json), "\(contract.name)")
        read += 1
      }
    }
    #expect(read > 60)
  }

  @Test func aDuplicateTakesWhatTheAssetLacksFromItsData() throws {
    let groups = Self.set["310-duplicates-list"].answer as! [[String: Any]]
    var asset = (groups[0]["assets"] as! [[String: Any]])[0]
    asset["width"] = NSNull()
    asset["height"] = NSNull()
    asset["duration"] = 7000
    var exif = asset["exifInfo"] as! [String: Any]
    exif["exifImageWidth"] = 41
    exif["exifImageHeight"] = 42
    exif["fileSizeInByte"] = 43
    exif["city"] = "Porto"
    asset["exifInfo"] = exif
    func read() throws -> CleanupAsset {
      CleanupAsset(try JSONDecoder().decode(DTO.AssetResponseDto.self, from: JSONSerialization.data(withJSONObject: asset)))
    }
    let bare = try read()
    #expect(
      bare.width == 41 && bare.height == 42 && bare.bytes == 43 && bare.city == "Porto" && bare.duration == 7000 && !bare.kept
        && !bare.inAlbum)
    #expect(
      bare.thumbhash == "thumbhash" && bare.fileName == asset["originalFileName"] as? String
        && bare.localDateTime == asset["localDateTime"] as? String)
    asset["width"] = 51
    asset["height"] = 52
    asset["isFavorite"] = true
    asset["type"] = "VIDEO"
    let own = try read()
    #expect(own.width == 51 && own.height == 52 && own.isFavorite && own.isVideo && !bare.isVideo && !bare.isFavorite)
  }

  @Test func theLookupAsksForAThousandAtATime() async throws {
    final class Answers: HTTPTransport, @unchecked Sendable {
      var sizes: [Int] = []
      func execute(_ request: ApiRequest) async throws -> Data {
        let ids = (try JSONSerialization.jsonObject(with: request.body!) as! [String: [String]])["assetIds"]!
        sizes.append(ids.count)
        return try JSONSerialization.data(withJSONObject: [
          "assetIds": ids.filter { ["a3", "a1003"].contains($0) }, "externalAssetIds": ids.filter { $0 == "a1100" },
        ])
      }
    }
    let answers = Answers()
    let found = try await CleanupCalls(ApiCaller(answers)).lookUp((1...1200).map { "a\($0)" })
    #expect(answers.sizes == [1000, 200] && found.inSpaces == ["a3", "a1003"] && found.external == ["a1100"])
  }

  // MARK: Helpers

  static func number(_ name: String, _ key: String) -> Int { ((set[name].answer as! [String: Any])[key] as! NSNumber).intValue }
  static func same(_ count: Int, _ name: String, _ key: String) -> Bool { count == number(name, key) }

  static func until(_ done: () -> Bool) async throws {
    for _ in 0..<2000 where !done() { try await Task.sleep(for: .milliseconds(1)) }
    #expect(done())
  }
}

extension [String: Any] {
  fileprivate func exif(_ key: String) -> String? { (self["exifInfo"] as? [String: Any])?[key] as? String }
}
