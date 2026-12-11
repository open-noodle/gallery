import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import FeatureMoments

/// Flutter's `video_moments_test.dart`, and what the details do with it (38.2).
struct MomentRulesTests {
  static let a = RemoteId(high: 7, low: 1), b = RemoteId(high: 7, low: 2)

  static func moment(_ face: RemoteId, _ time: Double, score: Double = 0.5, best: Bool = false) -> VideoMoment {
    VideoMoment(face: face, time: time, score: score, isBest: best, box: MomentBox(x1: 0.1, y1: 0.2, x2: 0.3, y2: 0.4))
  }

  @Test func facesAreMergedInTimeOrder() {
    let merged = MomentRules.merged([[Self.moment(Self.a, 1), Self.moment(Self.a, 9)], [Self.moment(Self.b, 4)]])
    #expect(merged.map(\.time) == [1, 4, 9])
    let same = MomentRules.merged([[Self.moment(Self.b, 2)], [Self.moment(Self.a, 2)]])
    #expect(Set(same.map(\.id)).count == 2, "two faces at one time are two moments")
  }

  @Test func oneMomentIsStarredTheSurestBestView() {
    let all = [Self.moment(Self.a, 1, score: 0.9), Self.moment(Self.a, 2, score: 0.6, best: true), Self.moment(Self.b, 3, score: 0.8, best: true)]
    #expect(MomentRules.starred(all) == Self.moment(Self.b, 3).id)
    #expect(MomentRules.starred([Self.moment(Self.a, 1)]) == nil, "none was a best view")
    #expect(MomentRules.starred([Self.moment(Self.a, 1, score: 0, best: true)]) == Self.moment(Self.a, 1).id)
  }

  @Test func timesReadAsThePlayerShowsThem() {
    #expect(MomentRules.time(0) == "0:00" && MomentRules.time(42.9) == "0:42" && MomentRules.time(62) == "1:02")
    #expect(MomentRules.time(3725) == "1:02:05" && MomentRules.time(-1) == "0:00" && MomentRules.time(.nan) == "0:00")
  }
}

@MainActor struct VideoMomentsTests {
  static let video = RemoteId(high: 9, low: 9)
  static let anna = RemoteId(high: 5, low: 1), ben = RemoteId(high: 5, low: 2)
  static let f1 = RemoteId(high: 6, low: 1), f2 = RemoteId(high: 6, low: 2), f3 = RemoteId(high: 6, low: 3), f4 = RemoteId(high: 6, low: 4)

  final class Server: VideoMomentsServer {
    let state = Mutex<(faces: [VideoFace], moments: [RemoteId: [VideoMoment]], route: Bool, broken: Set<RemoteId>, asked: [String])>(
      ([], [:], true, [], []))

    func faces(in video: RemoteId) async throws -> [VideoFace] {
      state.withLock {
        $0.asked.append("faces \(video)")
        return $0.faces
      }
    }

    func moments(of face: RemoteId) async throws -> [VideoMoment]? {
      try state.withLock {
        $0.asked.append("moments \(face)")
        if !$0.route { return nil }
        if $0.broken.contains(face) { throw AppError.unreachable }
        return $0.moments[face] ?? []
      }
    }

    func crop(of face: RemoteId, at time: Double) async -> Data? { nil }
    var asked: [String] { state.withLock { $0.asked } }
  }

  static func server() -> Server {
    let s = Server()
    s.state.withLock {
      $0.faces = [
        VideoFace(id: f1, person: anna, personName: "Anna"), VideoFace(id: f2, person: nil),
        VideoFace(id: f3, person: ben, personName: "Ben"), VideoFace(id: f4, person: anna, personName: "Anna"),
      ]
      $0.moments = [
        f1: [MomentRulesTests.moment(f1, 8, score: 0.7, best: true), MomentRulesTests.moment(f1, 2)],
        f4: [MomentRulesTests.moment(f4, 5, score: 0.9, best: true)],
      ]
    }
    return s
  }

  static func row(video: Bool = true) -> ViewerRow {
    var r = ViewerRow(ref: AssetRef(row: RowKey(low: 3), remote: Self.video)!, createdAt: 0)
    r.isVideo = video
    return r
  }

  final class Heard { var seeks: [(RemoteId, Double)] = []; var cleared: [RemoteId] = [] }

  static func model(_ server: Server, offline: Bool = false, heard: Heard = Heard()) -> VideoMoments {
    let m = VideoMoments(server)
    m.hooks.isOffline = { offline }
    m.hooks.seek = { video, moment in heard.seeks.append((video, moment.time)) }
    m.hooks.clear = { heard.cleared.append($0) }
    return m
  }

  static func wait(_ until: @MainActor () -> Bool) async {
    for _ in 0..<2000 where !until() { await Task.yield() }
  }

  @Test func peopleWithAFaceInTheVideoUnassignedLeftOut() async {
    let m = Self.model(Self.server())
    m.show(Self.row())
    await Self.wait { !m.people.isEmpty }
    #expect(m.people.map(\.name) == ["Anna", "Ben"])
    #expect(m.people.first?.faces == [Self.f1, Self.f4], "both of Anna's faces")
  }

  /// Rule 6: an older Gallery or stock Immich has no route; nothing is offered, nothing fails.
  @Test func aServerWithoutMomentsShowsNone() async {
    let server = Self.server()
    server.state.withLock { $0.route = false }
    let m = Self.model(server)
    m.show(Self.row())
    await Self.wait { server.asked.count >= 2 }
    for _ in 0..<50 { await Task.yield() }
    #expect(m.people.isEmpty && m.video == Self.video)
    #expect(server.asked == ["faces \(Self.video)", "moments \(Self.f1)"], "one face asked, as Flutter's probe")
  }

  @Test func aPhotoOrOfflineAsksNothing() async {
    let server = Self.server()
    Self.model(server).show(Self.row(video: false))
    Self.model(server, offline: true).show(Self.row())
    Self.model(server).show(nil)
    for _ in 0..<50 { await Task.yield() }
    #expect(server.asked.isEmpty)
  }

  @Test func aPersonsMomentsAcrossFacesOneStarredAndATapSeeks() async throws {
    let heard = Heard()
    let m = Self.model(Self.server(), heard: heard)
    m.show(Self.row())
    await Self.wait { !m.people.isEmpty }
    m.toggle(Self.anna)
    #expect(m.open == Self.anna && m.row == .loading)
    await Self.wait { m.row != .loading }
    guard case let .moments(all, starred) = m.row else { Issue.record("\(m.row)"); return }
    #expect(all.map(\.time) == [2, 5, 8] && starred == all[1].id)
    m.tap(all[2])
    #expect(heard.seeks.count == 1 && heard.seeks[0].0 == Self.video && heard.seeks[0].1 == 8)
    m.toggle(Self.anna)
    #expect(m.open == nil && heard.cleared == [Self.video], "closing takes the mark away")
  }

  @Test func nobodyRecordedSaysSoAndAnUnreadableFaceGivesNone() async {
    let server = Self.server()
    let m = Self.model(server)
    m.show(Self.row())
    await Self.wait { !m.people.isEmpty }
    m.toggle(Self.ben)
    await Self.wait { m.row != .loading }
    #expect(m.row == .none)
    server.state.withLock { $0.broken = [Self.f1] }
    m.toggle(Self.anna)
    await Self.wait { m.row != .loading }
    guard case let .moments(all, _) = m.row else { Issue.record("\(m.row)"); return }
    #expect(all.map(\.time) == [5])
  }

  @Test func anotherVideoClosesTheRowAndItsMark() async {
    let heard = Heard()
    let m = Self.model(Self.server(), heard: heard)
    m.show(Self.row())
    await Self.wait { !m.people.isEmpty }
    m.toggle(Self.anna)
    m.show(Self.row(video: false))
    #expect(m.open == nil && m.people.isEmpty && m.video == nil && heard.cleared == [Self.video])
  }
}
