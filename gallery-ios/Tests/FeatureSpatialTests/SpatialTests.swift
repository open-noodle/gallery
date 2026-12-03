import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import ImageIO
import Synchronization
import Testing
import UIMotion
import UITimeline
import UniformTypeIdentifiers
@testable import FeatureSpatial

/// The depth maths, as `depth.spec.ts` and Flutter's `depth_test.dart` hold them, so the three viewers draw one scene (38.1).
struct SpatialDepthTests {
  @Test func theSubjectIsTheMeanOfTheNearerGroup() {
    // A near subject (230, 250) before a far background (20).
    #expect(abs(SpatialDepth.subject([20, 20, 20, 20, 20, 20, 230, 250]) - 240 / 255) < 1e-5)
    #expect(abs(SpatialDepth.subject([100, 100, 100]) - 100 / 255) < 1e-5, "a flat map: the mean")
    #expect(SpatialDepth.subject([]) == 0.5)
  }

  @Test func nearPixelsGrowByTheRadiusBothWays() {
    var depth = [UInt8](repeating: 0, count: 25)
    depth[12] = 255
    let out = SpatialDepth.dilate(depth, width: 5, height: 5, radius: 1)
    #expect(out.indices.filter { out[$0] == 255 } == [6, 7, 8, 11, 12, 13, 16, 17, 18])
    #expect(SpatialDepth.dilate([1, 2, 3], width: 3, height: 1, radius: 0) == [1, 2, 3])
    #expect(SpatialDepth.dilate([1, 2, 3], width: 2, height: 2, radius: 1) == [1, 2, 3], "a size that is not the map's")
  }
}

/// `tilt_test.dart`, with Core Motion's gravity (in g, the opposite of what an accelerometer reads).
struct SpatialTiltTests {
  /// Held upright, then leaned `roll` degrees right and its top tipped `pitch` degrees away.
  static func gravity(roll: Double = 0, pitch: Double = 0) -> (x: Double, y: Double, z: Double) {
    let r = roll * .pi / 180, p = pitch * .pi / 180
    return (-sin(r), -cos(r) * cos(p), -cos(r) * sin(p))
  }

  static func settle(_ t: inout SpatialTilt, _ g: (x: Double, y: Double, z: Double), _ h: SpatialTilt.Holding = .portrait) -> (x: Double, y: Double) {
    var out = (x: 0.0, y: 0.0)
    for _ in 0..<100 { out = t.update(gravity: g, holding: h) }
    return out
  }

  @Test func itStartsAtRestHoweverItIsHeld() {
    var t = SpatialTilt()
    let first = t.update(gravity: Self.gravity(roll: 5, pitch: 40), holding: .portrait)
    #expect(first.x == 0 && first.y == 0)
  }

  @Test func theRangeIsReachedRelativeToTheRest() {
    var t = SpatialTilt()
    _ = t.update(gravity: Self.gravity(pitch: 30), holding: .portrait)
    let half = Self.settle(&t, Self.gravity(roll: SpatialMotion.tiltRange / 2, pitch: 30))
    #expect(abs(half.x - 0.5) < 1e-3 && abs(half.y) < 1e-3)
    let away = Self.settle(&t, Self.gravity(pitch: 30 + SpatialMotion.tiltRange))
    #expect(abs(away.x) < 1e-3 && abs(away.y - 1) < 1e-3)
    #expect(abs(Self.settle(&t, Self.gravity(roll: -3 * SpatialMotion.tiltRange)).x + 1) < 1e-9, "clamped")
  }

  @Test func aResetMakesTheNextReadingTheRest() {
    var t = SpatialTilt()
    _ = Self.settle(&t, Self.gravity(roll: 15))
    t.reset()
    let again = t.update(gravity: Self.gravity(roll: 15), holding: .portrait)
    #expect(again.x == 0 && again.y == 0)
  }

  /// Turned on its side, the picture's right is the device's top or bottom: leaning the picture as in portrait moves x alone.
  @Test func sidewaysTheAxesOfThePictureCount() {
    // In landscapeRight the device's top points left: the picture's up is the device's +x and its right the device's -y.
    for (holding, sign) in [(SpatialTilt.Holding.landscapeRight, -1.0), (.landscapeLeft, 1.0)] {
      var t = SpatialTilt()
      _ = t.update(gravity: (x: sign, y: 0, z: 0), holding: holding)
      let r = 10 * Double.pi / 180
      let leaned = Self.settle(&t, (x: sign * cos(r), y: -sign * sin(r), z: 0), holding)
      #expect(abs(leaned.x - 0.5) < 1e-3 && abs(leaned.y) < 1e-3, "\(holding): \(leaned)")
      var upright = SpatialTilt()
      _ = upright.update(gravity: Self.gravity(), holding: .portrait)
      #expect(abs(Self.settle(&upright, Self.gravity(roll: 10)).x - leaned.x) < 1e-6, "the same lean as in portrait")
    }
  }
}

/// Where the scene looks from: after the tilt, swaying when still, nothing under reduced motion.
struct SpatialPoseTests {
  @Test func itFollowsTheTiltOnASpring() {
    var p = SpatialPose()
    _ = p.step(to: 0, reduced: false)
    p.tilted((0.5, -0.5))
    _ = p.step(to: 1 / 60, reduced: false)
    #expect(p.position.x > 0 && p.position.x < 0.1, "eases, never jumps")
    var t = 1 / 60.0
    while t < 2 {
      t += 1 / 60
      _ = p.step(to: t, reduced: false)
      p.tilted((0.5, -0.5))
    }
    #expect(abs(p.position.x - 0.5) < 0.02 && abs(p.position.y + 0.5) < 0.02)
  }

  @Test func stillForAWhileItSwaysBySelf() {
    var p = SpatialPose()
    var t = 0.0
    var moved = false
    while t < SpatialMotion.idleAfter + 2 {
      t += 1 / 60
      p.tilted((0, 0))
      moved = p.step(to: t, reduced: false) || moved
    }
    #expect(moved && abs(p.position.x) > 0.05)
  }

  @Test func underReducedMotionNothingMoves() {
    var p = SpatialPose()
    var t = 0.0
    while t < SpatialMotion.idleAfter + 2 {
      t += 1 / 60
      p.tilted((0.8, 0.8))
      let moves = p.step(to: t, reduced: true)
      #expect(!moves)
    }
    #expect(p.position.x == 0 && p.position.y == 0)
    let sway = SpatialMotion.sway(3, reduced: true)
    #expect(sway.x == 0 && sway.y == 0)
  }

  @Test func theZoomHidesTheShiftedEdges() {
    #expect(abs(SpatialMotion.zoom(focus: 0.5) - (1 + 2.2 * 0.03 * 0.5)) < 1e-12)
    #expect(SpatialMotion.zoom(focus: 0.9) == SpatialMotion.zoom(focus: 0.1))
  }
}

/// The switch, what is asked of the server and what is drawn from (38.1).
@MainActor struct SpatialScenesTests {
  static let photo = RemoteId(high: 1, low: 1), other = RemoteId(high: 1, low: 2)

  final class Server: SpatialSceneServer {
    struct Asked: Hashable { let photo: RemoteId; let hash: Data?; let version: String? }
    let state = Mutex<(facts: [RemoteId: SpatialSceneFacts], failing: Bool, read: [RemoteId], maps: [Asked], png: Data?)>(
      ([:], false, [], [], SpatialScenesTests.png()))

    func facts(of photo: RemoteId) async throws -> SpatialSceneFacts {
      try state.withLock {
        $0.read.append(photo)
        if $0.failing { throw AppError.offline }
        return $0.facts[photo] ?? .none
      }
    }

    func depthMap(of photo: RemoteId, thumbHash: Data?, version: String?) async -> Data? {
      state.withLock {
        $0.maps.append(Asked(photo: photo, hash: thumbHash, version: version))
        return $0.png
      }
    }

    func set(_ id: RemoteId, _ f: SpatialSceneFacts) { state.withLock { $0.facts[id] = f } }
    var read: [RemoteId] { state.withLock { $0.read } }
    var maps: [Asked] { state.withLock { $0.maps } }
  }

  /// A 4 x 2 greyscale PNG: near on the right.
  nonisolated static func png() -> Data? {
    let bytes: [UInt8] = [10, 10, 200, 250, 10, 10, 200, 250]
    guard let provider = CGDataProvider(data: Data(bytes) as CFData),
      let image = CGImage(
        width: 4, height: 2, bitsPerComponent: 8, bitsPerPixel: 8, bytesPerRow: 4, space: CGColorSpaceCreateDeviceGray(),
        bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.none.rawValue), provider: provider, decode: nil, shouldInterpolate: false,
        intent: .defaultIntent)
    else { return nil }
    let out = NSMutableData()
    guard let dest = CGImageDestinationCreateWithData(out, UTType.png.identifier as CFString, 1, nil) else { return nil }
    CGImageDestinationAddImage(dest, image, nil)
    return CGImageDestinationFinalize(dest) ? out as Data : nil
  }

  nonisolated static func picture() -> CGImage? {
    CGContext(data: nil, width: 4, height: 2, bitsPerComponent: 8, bytesPerRow: 16, space: CGColorSpaceCreateDeviceRGB(),
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)?.makeImage()
  }

  static func row(_ id: RemoteId = photo, video: Bool = false, hash: Data? = Data([1, 2]), visibility: ViewerRow.Visibility = .timeline) -> ViewerRow {
    var r = ViewerRow(ref: AssetRef(row: RowKey(low: Int64(id.low)), remote: id)!, createdAt: 0)
    r.isVideo = video
    r.thumbHash = hash
    r.visibility = visibility
    return r
  }

  final class Said { var keys: [StringKey] = []; var changes = 0 }

  static func scenes(_ server: Server, enabled: Bool = true, reduced: Bool = false, said: Said = Said()) -> SpatialScenes {
    let s = SpatialScenes(server)
    s.hooks.isEnabled = { enabled }
    s.hooks.reduced = { reduced }
    s.hooks.say = { said.keys.append($0) }
    s.hooks.changed = { said.changes += 1 }
    s.hooks.preview = { _, _ in SpatialScenesTests.picture() }
    return s
  }

  /// Until the read the model started has come back.
  static func settle(_ server: Server, reads: Int) async {
    for _ in 0..<500 where server.read.count < reads { await Task.yield() }
    for _ in 0..<50 { await Task.yield() }
  }

  @Test func offeredOnlyWhereTheServerMarksThePhoto() async {
    let server = Server()
    server.set(Self.photo, SpatialSceneFacts(offered: true, depthMapMadeAt: "a"))
    let said = Said()
    let s = Self.scenes(server, said: said)
    #expect(!s.isOffered(Self.row()), "nothing known before the server answers")
    s.shown(Self.row())
    await Self.settle(server, reads: 1)
    #expect(s.isOffered(Self.row()) && said.changes == 1, "the bars are read again")
    s.shown(Self.row(Self.other))
    await Self.settle(server, reads: 2)
    #expect(!s.isOffered(Self.row(Self.other)))
  }

  /// Absent means hidden: an older server or stock Immich, a video, a locked or trashed photo, reduced motion.
  @Test func whereItIsNotOfferedNothingIsAsked() async {
    let server = Server()
    server.set(Self.photo, SpatialSceneFacts(offered: true))
    for s in [Self.scenes(server, enabled: false), Self.scenes(server, reduced: true)] {
      s.shown(Self.row())
      #expect(!s.isOffered(Self.row()))
    }
    let s = Self.scenes(server)
    var trashed = Self.row()
    trashed.isTrashed = true
    for row in [Self.row(video: true), Self.row(visibility: .locked), trashed] {
      s.shown(row)
      s.shown(nil)
      #expect(!s.mayOffer(row))
    }
    await Self.settle(server, reads: 0)
    #expect(server.read.isEmpty)
  }

  /// A map made again on the web has a new time: the next time the photo comes to the front it is read, and drawn from the new map.
  @Test func aDepthMapMadeAgainIsPickedUpTheNextTime() async {
    let server = Server()
    server.set(Self.photo, SpatialSceneFacts(offered: true, depthMapMadeAt: "2026-12-01T10:00:00.000Z"))
    let s = Self.scenes(server)
    s.shown(Self.row())
    await Self.settle(server, reads: 1)
    #expect(await s.source(Self.row()) != nil)
    #expect(await s.source(Self.row()) != nil)
    #expect(server.maps.count == 1, "kept while it is the same map")
    server.set(Self.photo, SpatialSceneFacts(offered: true, depthMapMadeAt: "2026-12-03T09:00:00.000Z"))
    s.shown(Self.row())
    await Self.settle(server, reads: 1)
    #expect(server.read.count == 1, "the same photo in front is not asked twice")
    s.shown(Self.row(Self.other))
    s.shown(Self.row())
    await Self.settle(server, reads: 3)
    #expect(await s.source(Self.row()) != nil)
    #expect(server.maps.map(\.version) == ["2026-12-01T10:00:00.000Z", "2026-12-03T09:00:00.000Z"])
    #expect(server.maps.allSatisfy { $0.hash == Data([1, 2]) && $0.photo == Self.photo })
    s.shown(nil)
    s.shown(Self.row())
    await Self.settle(server, reads: 4)
    #expect(server.read.count == 4, "the viewer opened again: asked again")
  }

  /// Gallery 5.11.1 offers the scene but does not say when the map was made: the map is fetched again each time the viewer opens.
  @Test func withoutTheMapsTimeTheNextOpeningAsksAgain() async {
    let server = Server()
    server.set(Self.photo, SpatialSceneFacts(offered: true))
    let s = Self.scenes(server)
    s.shown(Self.row())
    await Self.settle(server, reads: 1)
    _ = await s.source(Self.row())
    _ = await s.source(Self.row())
    #expect(server.maps.count == 1)
    s.shown(nil)
    s.shown(Self.row())
    await Self.settle(server, reads: 2)
    _ = await s.source(Self.row())
    #expect(server.maps.count == 2 && server.maps.allSatisfy { $0.version == nil })
  }

  @Test func theSwitchTurnsItOnAndOffAndAnotherPhotoHasNone() async {
    let server = Server()
    server.set(Self.photo, SpatialSceneFacts(offered: true))
    server.set(Self.other, SpatialSceneFacts(offered: true))
    let s = Self.scenes(server)
    let item = s.item()
    let subject = ViewerSubject(key: RowKey(low: 1), row: Self.row(), context: ViewerActionContext(.remoteOnly))
    #expect(item.id == .spatialScene && item.needsServer && item.title == S.spatial_scene_show && item.onTitle == S.spatial_scene_hide)
    #expect(!item.shows(subject))
    s.shown(Self.row())
    await Self.settle(server, reads: 1)
    #expect(item.shows(subject) && !item.isOn(subject))
    s.toggle(Self.row())
    #expect(s.showing == Self.photo && item.isOn(subject))
    #expect(!s.isShowing(Self.row(Self.other)), "keyed by the photo: another one has none")
    s.toggle(Self.row())
    #expect(s.showing == nil)
    s.toggle(Self.row(Self.other))
    #expect(s.showing == nil, "not offered on what was never read")
    s.toggle(Self.row())
    s.shown(nil)
    #expect(s.showing == nil, "the viewer closed")
  }

  @Test func whenTheServerStopsOfferingItTheSceneGoes() async {
    let server = Server()
    server.set(Self.photo, SpatialSceneFacts(offered: true))
    let s = Self.scenes(server)
    s.shown(Self.row())
    await Self.settle(server, reads: 1)
    s.toggle(Self.row())
    server.set(Self.photo, .none)
    s.shown(Self.row(Self.other))
    s.shown(Self.row())
    await Self.settle(server, reads: 3)
    #expect(s.showing == nil && !s.isOffered(Self.row()))
  }

  /// Offline the read fails: what was known stays, and the viewer's menu says the switch needs the server.
  @Test func aFailedReadKeepsWhatWasKnown() async {
    let server = Server()
    server.set(Self.photo, SpatialSceneFacts(offered: true))
    let s = Self.scenes(server)
    s.shown(Self.row())
    await Self.settle(server, reads: 1)
    server.state.withLock { $0.failing = true }
    s.shown(Self.row(Self.other))
    s.shown(Self.row())
    await Self.settle(server, reads: 3)
    #expect(s.isOffered(Self.row()))
  }

  @Test func whatCannotBeDrawnSaysSoAndThePhotoComesBack() async {
    let server = Server()
    server.set(Self.photo, SpatialSceneFacts(offered: true))
    server.state.withLock { $0.png = Data("not a picture".utf8) }
    let said = Said()
    let s = Self.scenes(server, said: said)
    s.shown(Self.row())
    await Self.settle(server, reads: 1)
    s.toggle(Self.row())
    #expect(await s.source(Self.row()) == nil)
    s.failed(Self.photo)
    #expect(s.showing == nil && said.keys == [S.spatial_scene_unavailable])
    s.failed(Self.photo)
    #expect(said.keys.count == 1, "said once")
  }

  @Test func theMapIsMadeReady() throws {
    let picture = try #require(Self.picture()), png = try #require(Self.png())
    let made = try #require(SpatialScenes.prepare(picture, png))
    #expect(made.width == 4 && made.height == 2 && made.imageWidth == 4 && made.imageHeight == 2 && made.pixels.count == 32)
    #expect(made.depth.count == 8 && made.depth.allSatisfy { $0 >= 245 }, "dilated by three: the near side covers four pixels")
    #expect(abs(made.focus - 225 / 255) < 0.02, "the still plane of the map as sent, not of the dilated one")
  }

  /// Only ids, thumbhashes and the map's time go to the server; nothing the device measured.
  @Test func nothingMeasuredGoesOut() async {
    let server = Server()
    server.set(Self.photo, SpatialSceneFacts(offered: true, depthMapMadeAt: "v"))
    let s = Self.scenes(server)
    s.shown(Self.row())
    await Self.settle(server, reads: 1)
    _ = await s.source(Self.row())
    #expect(server.read == [Self.photo])
    #expect(server.maps == [Server.Asked(photo: Self.photo, hash: Data([1, 2]), version: "v")])
  }
}
