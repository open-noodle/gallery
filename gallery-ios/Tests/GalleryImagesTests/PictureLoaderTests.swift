@preconcurrency import AVFoundation
import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
import UniformTypeIdentifiers
@testable import GalleryImages

private let id = RemoteId(high: 1, low: 2)
private let here = DeviceKey("d")

private func row(remote: Bool = true, device: Bool = false, _ change: (inout ViewerRow) -> Void = { _ in }) -> ViewerRow {
  var row = ViewerRow(ref: AssetRef(row: RowKey(low: 1), remote: remote ? id : nil, device: device ? here : nil)!, createdAt: 0)
  change(&row)
  return row
}

private func settings(_ change: (inout ViewerSettings) -> Void = { _ in }) -> ViewerSettings {
  var s = ViewerSettings()
  change(&s)
  return s
}

/// Which places are asked, in which order (4.7, 4.12).
struct PicturePlanTests {
  private func plan(_ r: ViewerRow, _ s: ViewerSettings = settings(), offline: Bool = false) -> PicturePlan { .init(r, s, offline: offline) }

  @Test func theDevicesCopyComesFirst() {
    let p = plan(row(device: true))
    #expect(p.first == [.device(network: false)] && p.otherwise == [.preview])
    #expect(plan(row(remote: false, device: true)).otherwise.isEmpty)
  }

  @Test func theServersPreviewThenItsOriginalIfThatIsWanted() {
    #expect(plan(row()).first == [.preview])
    #expect(plan(row(), settings { $0.loadOriginal = true }).first == [.preview, .original])
    #expect(plan(row { $0.isVideo = true }, settings { $0.loadOriginal = true }).first == [.preview], "a video's poster")
    #expect(plan(row { $0.isAnimated = true }).first == [.preview, .original], "a preview does not move")
  }

  @Test func anEditAndAPreferenceAreTheServers() {
    let edited = plan(row(device: true) { $0.isEdited = true })
    #expect(edited.first == [.preview] && edited.otherwise.isEmpty, "the device has it unedited")
    let preferred = plan(row(device: true), settings { $0.preferRemote = true })
    #expect(preferred.first == [.preview] && preferred.otherwise == [.device(network: false)])
    #expect(plan(row(remote: false, device: true), settings { $0.preferRemote = true }).first == [.device(network: false)])
  }

  @Test func offlineTheDevicesCopyElseWhatIsKept() {
    #expect(plan(row(device: true), offline: true).first == [.device(network: false)])
    let p = plan(row(), settings { $0.loadOriginal = true }, offline: true)
    #expect(p.first == [.keptPreview] && p.otherwise.isEmpty && p.missing == .notHere)
    let preferred = plan(row(device: true), settings { $0.preferRemote = true }, offline: true)
    #expect(preferred.first == [.keptPreview] && preferred.otherwise == [.device(network: false)])
  }

  @Test func whatIsOnlyInICloudIsTheServersIfItHasIt() {
    let both = row(device: true) { $0.isInCloud = true }
    #expect(plan(both).first == [.preview] && plan(both).otherwise == [.device(network: true)])
    #expect(plan(both, offline: true).first == [.keptPreview] && plan(both, offline: true).otherwise.isEmpty)
    #expect(plan(both, offline: true).missing == .inICloud)
    let alone = row(remote: false, device: true) { $0.isInCloud = true }
    #expect(plan(alone).first == [.device(network: true)])
    #expect(plan(alone, offline: true).first.isEmpty && plan(alone, offline: true).missing == .inICloud)
  }

  /// A request that must not be made offline, and one for a place the photo is not in, in every combination.
  @Test func nothingIsAskedThatCannotAnswer() {
    for remote in [true, false] {
      for device in [true, false] where remote || device {
        for bits in 0..<64 {
          let r = row(remote: remote, device: device) {
            $0.isEdited = bits & 1 != 0
            $0.isInCloud = device && bits & 2 != 0
            $0.isAnimated = bits & 4 != 0
          }
          let s = settings {
            $0.loadOriginal = bits & 8 != 0
            $0.preferRemote = bits & 16 != 0
          }
          let offline = bits & 32 != 0, p = plan(r, s, offline: offline)
          let all = p.first + p.otherwise
          #expect(Set(all).count == all.count, "none twice")
          for place in all {
            switch place {
            case .device(let network): #expect(device && network == r.isInCloud && !(network && offline))
            case .preview, .original: #expect(remote && !offline)
            case .keptPreview: #expect(remote && offline)
            }
          }
          #expect(!all.isEmpty || offline)
          let asksDevice = all.contains { $0.isDevice }
          if r.isEdited && remote { #expect(!asksDevice) }
        }
      }
    }
  }
}

/// The places as a test wants them.
private final class Places: PicturePlaces {
  let answers = Mutex<[String: Data]>([:])
  let asked = Mutex<[String]>([])
  let hold = Mutex(false)

  init(_ a: [String: Data]) { answers.withLock { $0 = a } }

  private func get(_ what: String) async throws -> PictureFile {
    asked.withLock { $0.append(what) }
    while hold.withLock({ $0 }) { try await Task.sleep(for: .milliseconds(5)) }
    guard let data = answers.withLock({ $0[what] }) else { throw AppError.unreachable }
    return PictureFile(data)
  }

  func device(_ row: ViewerRow, network: Bool, progress: @escaping @Sendable (Double) -> Void) async throws -> PictureBytes {
    if network { progress(0.5) }
    return .file(try await get("device"))
  }

  func preview(_ row: ViewerRow) async throws -> PictureFile { try await get("preview") }
  func keptPreview(_ row: ViewerRow) async -> PictureFile? { try? await get("kept") }
  func original(_ row: ViewerRow) async throws -> PictureFile { try await get("original") }
}

struct PictureLoaderTests {
  private let box = CGSize(width: 100, height: 100)

  private func steps(_ places: Places, _ row: ViewerRow, _ s: ViewerSettings = settings(), offline: Bool = false) async -> [String] {
    let loader = PictureLoader(places, settings: { s }, offline: { offline })
    var out: [String] = []
    for await step in loader.pictures(row, box: box) {
      switch step {
      case .picture(let i, let file, let place): out.append("\(place) \(i.width) \(file != nil)")
      case .animation(let a): out.append("moves \(a.frames)")
      case .progress(let p): out.append("\(p)")
      case .missing(let m): out.append("missing \(m)")
      }
    }
    return out
  }

  private func jpeg(_ w: Int) throws -> Data { try Made.file(.jpeg, [Made.image(w, w / 2)]) }

  @Test func aPictureGetsBetterUntilThereIsNoBetterOne() async throws {
    let places = Places(["preview": try jpeg(60), "original": try jpeg(400)])
    #expect(await steps(places, row(), settings { $0.loadOriginal = true }) == ["preview 60 true", "original 100 true"])
  }

  @Test func whatTheSystemCannotDecodeStaysAtThePreview() async throws {
    let places = Places(["preview": try jpeg(60), "original": Data("a raw file".utf8)])
    #expect(await steps(places, row(), settings { $0.loadOriginal = true }) == ["preview 60 true"])
  }

  @Test func aDeviceCopyThatCannotBeReadIsTheServers() async throws {
    let places = Places(["preview": try jpeg(60)])
    #expect(await steps(places, row(device: true)) == ["preview 60 true"])
    #expect(places.asked.withLock { $0 } == ["device", "preview"])
    let both = Places(["device": try jpeg(400), "preview": try jpeg(60)])
    #expect(await steps(both, row(device: true)) == ["device(network: false) 100 true"])
    #expect(both.asked.withLock { $0 } == ["device"], "the server is not asked")
  }

  @Test func whatIsNowhereSaysWhy() async throws {
    #expect(await steps(Places([:]), row(), offline: true) == ["missing notHere"])
    #expect(await steps(Places([:]), row(device: true) { $0.isInCloud = true }, offline: true) == ["missing inICloud"])
    #expect(await steps(Places([:]), row()) == ["missing unreadable"])
  }

  @Test func iCloudTellsHowFarItIs() async throws {
    let places = Places(["device": try jpeg(400)])
    #expect(await steps(places, row(remote: false, device: true) { $0.isInCloud = true }) == ["0.5", "device(network: true) 100 true"])
  }

  @Test func aPictureThatMovesIsShownStillFirst() async throws {
    let places = Places(["preview": try jpeg(60), "original": try Made.gif(frames: 3)])
    #expect(await steps(places, row { $0.isAnimated = true }) == ["preview 60 true", "moves 3"])
    let still = Places(["preview": try jpeg(60), "original": try jpeg(400)])
    #expect(await steps(still, row { $0.isAnimated = true }) == ["preview 60 true", "original 100 true"], "one that does not after all")
  }

  @Test func whoStopsListeningEndsIt() async throws {
    let places = Places(["preview": try jpeg(60), "original": try jpeg(400)])
    places.hold.withLock { $0 = true }
    let loader = PictureLoader(places, settings: { settings { $0.loadOriginal = true } }, offline: { false })
    let task = Task { for await _ in loader.pictures(row(), box: box) {} }
    while places.asked.withLock({ $0.isEmpty }) { await Task.yield() }
    task.cancel()
    await task.value
    places.hold.withLock { $0 = false }
    try await Task.sleep(for: .milliseconds(60))
    #expect(places.asked.withLock { $0 } == ["preview"], "nothing more is asked")
  }

  @Test func aPreviewIsKeptUnderWhatItLooksLike() {
    let a = ViewerServerPictures.name(id, Data([1, 2])), b = ViewerServerPictures.name(id, Data([1, 3]))
    #expect(a != b && a != ViewerServerPictures.name(RemoteId(high: 1, low: 3), Data([1, 2])))
    #expect(!ViewerServerPictures.name(id, Data([0xFF, 0xFF, 0xFF])).contains("/"), "it is a file's name")
    let query = ViewerServerPictures.query("preview", Data([1, 2]))
    #expect(query.map { "\($0.0)=\($0.1[0])" } == ["size=preview", "edited=true", "c=AQI="])
    #expect(ViewerServerPictures.query(nil, nil).map(\.0) == ["edited"])
  }
}

/// Which video is played (15.3, 15.4; the Flutter app's `video_viewer_test`).
struct VideoPlanTests {
  private let motion = RemoteId(high: 9, low: 9)

  @Test func theDevicesVideoFirst() {
    #expect(VideoPlan.places(row(device: true) { $0.isVideo = true }, offline: false) == [.device(network: false), .server(id)])
    #expect(VideoPlan.places(row { $0.isVideo = true }, offline: false) == [.server(id)])
    #expect(VideoPlan.places(row(remote: false, device: true) { $0.isVideo = true }, offline: false) == [.device(network: false)])
  }

  @Test func offlineOnlyWhatIsHere() {
    #expect(VideoPlan.places(row(device: true) { $0.isVideo = true }, offline: true) == [.device(network: false)])
    #expect(VideoPlan.places(row { $0.isVideo = true }, offline: true).isEmpty)
    let cloud = row(device: true) { $0.isVideo = true; $0.isInCloud = true }
    #expect(VideoPlan.places(cloud, offline: true).isEmpty)
    #expect(VideoPlan.places(cloud, offline: false) == [.server(id), .device(network: true)], "the server has it nearer")
  }

  @Test func aPhotosMovingPart() {
    #expect(VideoPlan.places(row { $0.motion = motion }, offline: false) == [.server(motion)])
    let live = row(device: true) { $0.motion = motion; $0.isDeviceLive = true }
    #expect(VideoPlan.places(live, offline: false) == [.device(network: false), .server(motion)])
    let mismatch = row(device: true) { $0.motion = motion }
    #expect(VideoPlan.places(mismatch, offline: false) == [.server(motion)], "the device does not know that it moves")
    #expect(VideoPlan.places(row(device: true), offline: false).isEmpty)
  }
}

struct VideoLoaderTests {
  private struct Device: DeviceVideos {
    let works: Bool
    func video(_ row: ViewerRow, network: Bool) async throws -> AVAsset {
      guard works else { throw AppError.gone }
      return AVURLAsset(url: URL(fileURLWithPath: "/videos/local-1.mp4"))
    }
  }

  private final class Streams: VideoStreams {
    let paths = Mutex<[[String]]>([])
    func part(_ path: [String], from: Int64, count: Int64?) async throws -> VideoPart {
      paths.withLock { $0.append(path) }
      throw AppError.unreachable
    }
  }

  /// The path the video is streamed from; "file" for the device's.
  private func played(
    _ r: ViewerRow, device works: Bool? = nil, _ s: ViewerSettings = settings(), offered: Bool = true, cost: NetworkCost = .unmetered
  ) async -> String? {
    let streams = Streams()
    let loader = VideoLoader(
      device: works.map { Device(works: $0) }, streams: streams, settings: { s }, offered: { offered }, cost: { cost }, offline: { false })
    guard let video = await loader.video(r) else { return nil }
    if let url = (video.asset as? AVURLAsset)?.url, url.isFileURL { return "file" }
    _ = try? await video.asset.load(.duration)
    return streams.paths.withLock { $0.first?.joined(separator: "/") }
  }

  @Test func theLocalFileWhenItExistsElseTheServersCopyElseNothing() async {
    let both = row(device: true) { $0.isVideo = true }
    #expect(await played(both, device: true) == "file")
    #expect(await played(both, device: false) == "assets/\(id)/video/playback")
    #expect(await played(row(remote: false, device: true) { $0.isVideo = true }, device: false) == nil)
  }

  @Test func theSmallCopyOnMobileData() async {
    let video = row { $0.isVideo = true }
    #expect(await played(video, cost: .metered) == "assets/\(id)/video/data-saver")
    #expect(await played(video, cost: .unmetered) == "assets/\(id)/video/playback")
    #expect(await played(video, settings { $0.originalVideo = true }, cost: .metered) == "assets/\(id)/original")
    let motion = RemoteId(high: 9, low: 9)
    #expect(await played(row { $0.motion = motion }, cost: .metered) == "assets/\(motion)/video/data-saver")
  }
}
