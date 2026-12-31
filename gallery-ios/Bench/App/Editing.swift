import AVFoundation
import CoreAPI
import CoreModel
import FeatureActions
import FeatureEditor
import Foundation
import GalleryStrings
import ImageIO
import SwiftUI
import Synchronization
import UIDesign
import UIKit
import UIMotion
import UITimeline

/// The editor over the bundled library, with a server that keeps edits in memory and answers as the launch arguments say:
/// -latency 0.4 -refuse 1 -offline 1 -away 1 (gone, which the app has not noticed, with the photo on this device) -readOnly 1 -theirs 1 -server stock|5.8|5.10. `-page editor` opens it on the photo at
/// `-show` (or the fourth), `-page editor-video` on the first video.
@MainActor final class Editing {
  let entry: EditorEntry
  let rotation: BatchRotation
  let services: EditorServices
  /// The row the editor is open on, for the page.
  var open: (ViewerRow) -> Void = { _ in }
  static var isPresenting = false
  static var pageOpened = false

  init(_ viewing: Viewing, _ acting: Acting, _ o: Options) {
    let server = BenchEditorServer(viewing, o)
    var s = EditorServices(
      server: server, readiness: server, pictures: server, frames: AssetVideoFrames { id in try server.video(id) },
      strings: viewing.timeline.model.strings, toasts: acting.toasts)
    s.user = { RemoteId(high: 1, low: 1) }
    let support = UserDefaults.standard.string(forKey: "server") ?? "5.10"
    s.support = {
      switch support {
      case "stock": EditorSupport(version: (3, 4, 2, nil), declaredSyncTypes: nil)
      case "5.8": EditorSupport(version: (5, 8, 0, nil), declaredSyncTypes: ["AssetEditsV1"])
      default: EditorSupport(version: (5, 10, 0, nil), declaredSyncTypes: ["AssetEditsV1"])
      }
    }
    s.makesDepth = { support == "5.10" }
    s.isOffline = { o.offline }
    if UserDefaults.standard.bool(forKey: "away") { s.device = BenchLibrary(server) }
    s.isReadOnly = { o.readOnly }
    s.feel = { Haptics.shared.play($0) }
    services = s
    entry = EditorEntry(s)
    rotation = BatchRotation(s)
    // The wiring the app needs, as the bench does it.
    viewing.services.items.append(EditorItems.edit(entry) { [weak self] row in self?.open(row) })
    entry.onKnown = { [weak viewing] _ in viewing?.open?.refresh() }
    acting.actions.hooks.more = RotationChoice.all.map { choice in
      SelectionMore(id: "rotate-\(choice.quarterTurns)", title: choice.title, symbol: choice.symbol, shows: { [rotation] in rotation.isOffered }) {
        [rotation] rows, done in
        Task {
          await rotation.rotate(rows, quarterTurns: choice.quarterTurns)
          done()
        }
      }
    }
  }

  func model(_ row: ViewerRow) -> EditorModel? {
    guard let id = row.ref.remote else { return nil }
    let here = PhotoHere(key: DeviceKey("bench/\(id.low)"), name: "IMG_1.HEIC", taken: .now, isOnServer: true)
    return EditorModel(services, id: id, orHere: services.device == nil ? nil : here)
  }
}

/// The same photos as files of this device. What is saved goes nowhere.
private struct BenchLibrary: DeviceEditing {
  let server: BenchEditorServer
  init(_ server: BenchEditorServer) { self.server = server }

  func file(_ key: DeviceKey) async throws -> Data {
    guard let low = UInt64(key.localIdentifier.dropFirst(6)) else { throw AppError.gone }
    let picture = try await server.original(RemoteId(high: 0, low: low), longest: 2048)
    guard let data = UIImage(cgImage: picture).jpegData(compressionQuality: 0.9) else { throw AppError.gone }
    return data
  }

  func mayAdd() async -> Bool { true }
  func add(_ jpeg: Data, name: String) async throws {}
}

/// Holds each photo's edits, adjustment and trim for as long as the bench runs; says the files are ready after the latency.
final class BenchEditorServer: EditorServer, EditReadiness, EditorPictures, @unchecked Sendable {
  private struct State {
    var edits: [RemoteId: [AssetEdit]] = [:]
    var adjust: [RemoteId: ImageAdjust] = [:]
    var markup: [RemoteId: [MarkupMark]] = [:]
    var trims: [RemoteId: TrimRead] = [:]
    var listeners: [AsyncStream<RemoteId>.Continuation] = []
  }

  private let state = Mutex(State())
  private let latency: Double
  private let refuses: Bool
  private let theirs: Bool
  private let source: @Sendable (RemoteId) -> Int

  init(_ viewing: Viewing, _ o: Options) {
    latency = o.latency
    refuses = o.refuse
    theirs = UserDefaults.standard.bool(forKey: "theirs")
    let account = viewing.state.withLock { $0.account }
    source = { account.source(RowKey(low: Int64(bitPattern: $0.low))) }
  }

  private func wait() async throws { try await Task.sleep(for: .seconds(latency)) }

  private func refuse() throws { if refuses { throw AppError.validation("Refused by the bench") } }

  private func done(_ id: RemoteId) {
    let listeners = state.withLock { $0.listeners }
    Task {
      try? await Task.sleep(for: .seconds(latency * 3))
      for l in listeners { l.yield(id) }
    }
  }

  func asset(_ id: RemoteId) async throws -> EditableAsset {
    try await wait()
    if UserDefaults.standard.bool(forKey: "away") { throw AppError.unreachable }
    let fx = Fixtures.photos[source(id)]
    let kind: EditorFacts.Kind = fx.motion ? .motion : fx.video ? .video : .image
    return EditableAsset(
      id: id, kind: kind, owner: theirs ? RemoteId(high: 4, low: 4) : RemoteId(high: 1, low: 1), canEdit: theirs ? true : nil,
      size: PixelSize(width: fx.width, height: fx.height), durationSeconds: fx.video ? Double(fx.ms) / 1000 : nil)
  }

  func edits(_ id: RemoteId) async throws -> EditList {
    try await wait()
    return EditList(state.withLock { $0.edits[id] ?? [] })
  }

  func setEdits(_ id: RemoteId, _ edits: [AssetEdit]) async throws {
    try await wait()
    try refuse()
    state.withLock { $0.edits[id] = edits }
    done(id)
  }

  func removeEdits(_ id: RemoteId) async throws { try await setEdits(id, []) }

  func adjust(_ id: RemoteId) async throws -> AdjustRead {
    try await wait()
    return AdjustRead(state.withLock { $0.adjust[id] ?? .neutral }, support: AdjustSupport(looks: true, straighten: true, portrait: true))
  }

  func faces(_ id: RemoteId) async throws -> [UnitRect] { [] }

  /// Nearer towards the bottom, with something round in the middle.
  func depth(_ id: RemoteId) async throws -> CGImage {
    try await wait()
    let width = 160, height = 120
    let near = (0..<width * height).map { i -> UInt8 in
      let x = Double(i % width) / Double(width) - 0.5, y = Double(i / width) / Double(height) - 0.5
      return x * x + y * y < 0.06 ? 220 : UInt8(60 + 80 * (y + 0.5))
    }
    guard let provider = CGDataProvider(data: Data(near) as CFData), let image = CGImage(
      width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 8, bytesPerRow: width, space: CGColorSpaceCreateDeviceGray(),
      bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.none.rawValue), provider: provider, decode: nil, shouldInterpolate: true,
      intent: .defaultIntent) else { throw AppError.gone }
    return image
  }

  func setAdjust(_ id: RemoteId, _ adjust: ImageAdjust, _ support: AdjustSupport) async throws {
    try await wait()
    try refuse()
    state.withLock { $0.adjust[id] = adjust }
    done(id)
  }

  func removeAdjust(_ id: RemoteId) async throws { try await setAdjust(id, .neutral, AdjustSupport()) }

  func markup(_ id: RemoteId) async throws -> MarkupRead? {
    try await wait()
    return MarkupRead(state.withLock { $0.markup[id] ?? [] })
  }

  func setMarkup(_ id: RemoteId, _ markup: MarkupUpload) async throws {
    try await wait()
    try refuse()
    state.withLock { $0.markup[id] = markup.marks }
    done(id)
  }

  func removeMarkup(_ id: RemoteId) async throws {
    try await wait()
    try refuse()
    state.withLock { $0.markup[id] = nil }
    done(id)
  }

  func saveCopy(_ id: RemoteId, _ edits: [AssetEdit], _ adjust: ImageAdjust?, _ support: AdjustSupport, _ markup: MarkupUpload?) async throws
    -> EditCopy {
    try await wait()
    try refuse()
    return EditCopy(id: RemoteId(high: id.high, low: id.low ^ 1), isStacked: !theirs)
  }

  func trim(_ id: RemoteId) async throws -> TrimRead? {
    try await wait()
    return state.withLock { $0.trims[id] }
  }

  func setTrim(_ id: RemoteId, start: Double, end: Double) async throws {
    try await wait()
    try refuse()
    let whole = Double(Fixtures.photos[source(id)].ms) / 1000
    state.withLock { $0.trims[id] = TrimRead(start: start, end: end, originalDuration: whole) }
    done(id)
  }

  func removeTrim(_ id: RemoteId) async throws {
    try await wait()
    state.withLock { $0.trims[id] = nil }
    done(id)
  }

  func editable(_ ids: [RemoteId]) async throws -> Set<RemoteId> {
    try await wait()
    return Set(ids)
  }

  func edited() -> AsyncStream<RemoteId> {
    let (stream, continuation) = AsyncStream<RemoteId>.makeStream()
    state.withLock { $0.listeners.append(continuation) }
    return stream
  }

  func original(_ id: RemoteId, longest: Int) async throws -> CGImage {
    let k = source(id)
    if let url = Fixtures.url(k, big: true), let src = CGImageSourceCreateWithURL(url as CFURL, nil),
       let image = CGImageSourceCreateThumbnailAtIndex(src, 0, [
         kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: longest,
         kCGImageSourceCreateThumbnailWithTransform: true,
       ] as CFDictionary) {
      return image
    }
    // Without the bundled photos: a plain one of the photo's shape.
    let fx = Fixtures.photos[k]
    let w = 800, h = max(1, Int(800 / max(fx.ratio, 0.01)))
    return UIGraphicsImageRenderer(size: CGSize(width: w, height: h)).image { c in
      UIColor(hue: CGFloat(k % 12) / 12, saturation: 0.6, brightness: 0.8, alpha: 1).setFill()
      c.fill(CGRect(x: 0, y: 0, width: w, height: h))
      UIColor.white.setFill()
      c.fill(CGRect(x: 0, y: 0, width: w / 3, height: h / 3))
    }.cgImage!
  }

  /// The bundled video, or an error without one: the strip then stays plain.
  func video(_ id: RemoteId) throws -> AVAsset {
    guard let url = Fixtures.root?.appendingPathComponent("v/\(source(id)).mp4"), FileManager.default.fileExists(atPath: url.path) else {
      throw AppError.gone
    }
    return AVURLAsset(url: url)
  }
}

extension Editing {
  /// Full screen over whatever is on top, the viewer included; it closes itself.
  func present(_ row: ViewerRow, in window: UIWindow?) {
    // One at a time: a second open while one shows would be left under it.
    guard let window, !Self.isPresenting, let model = model(row) else { return }
    Self.isPresenting = true
    let host = UIHostingController(rootView: EditorScreen(model).environment(\.strings, services.strings))
    host.modalPresentationStyle = .fullScreen
    model.onClose = { [weak host] in
      Editing.isPresenting = false
      host?.dismiss(animated: true)
    }
    var top = window.rootViewController
    while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
    top?.present(host, animated: true)
  }
}
