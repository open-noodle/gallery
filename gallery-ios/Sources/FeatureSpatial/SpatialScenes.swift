import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryImages
import GalleryStrings
import Observation
import UIMotion
import UITimeline

/// What the scene is drawn from: the photo's preview, its depth map made ready, and the plane that stays still.
public struct SpatialSource: Sendable {
  /// The preview as 8-bit RGBA in sRGB, whatever form it was decoded in: the GPU takes these bytes as they are.
  public let pixels: [UInt8]
  public let imageWidth: Int, imageHeight: Int
  public let depth: [UInt8]
  public let width: Int, height: Int
  /// 0 to 1 (`SpatialDepth.subject`).
  public let focus: Double
}

/// What the app gives Spatial Scene.
public struct SpatialHooks {
  /// `spatialScene` of the server's features: false until they are read, on servers from before it and on stock Immich.
  public var isEnabled: @MainActor () -> Bool = { false }
  /// The system's Reduce Motion: the scene is a movement, so it is not offered then.
  public var reduced: @MainActor () -> Bool = { false }
  /// What an item says about the photo changed: the viewer reads its bars again.
  public var changed: @MainActor () -> Void = {}
  public var say: @MainActor (StringKey) -> Void = { _ in }
  /// The photo's preview, as the viewer has it from the server.
  public var preview: @Sendable (RemoteId, Data?) async -> CGImage? = { _, _ in nil }

  public init() {}
}

/// Spatial Scene in the viewer (38.1): whether the server offers it on the photo in front, the switch, and the scene's sources.
/// The facts are read again every time a photo comes to the front, so a depth map made again on the web is drawn the next time
/// without a refresh of any kind (the address carries the map's time).
@MainActor @Observable public final class SpatialScenes {
  /// The photo the scene is on, or none. An id rather than a flag: another photo in front has no scene without anything
  /// having to turn it off, as the web's `spatialSceneState`.
  public private(set) var showing: RemoteId?

  @ObservationIgnored public var hooks = SpatialHooks()
  @ObservationIgnored private let server: any SpatialSceneServer
  @ObservationIgnored private var facts: [RemoteId: SpatialSceneFacts] = [:]
  @ObservationIgnored private var asking: (id: RemoteId, task: Task<Void, Never>)?
  @ObservationIgnored private var front: RemoteId?
  /// The last two made ready, by photo, thumbhash and map version: a map made again is another key.
  @ObservationIgnored private var sources: [(key: String, source: SpatialSource)] = []

  public init(_ server: any SpatialSceneServer) { self.server = server }

  /// A still photo of the server, outside the locked folder, while the server has the feature and motion is not reduced.
  public func mayOffer(_ row: ViewerRow?) -> Bool {
    guard let row, row.ref.remote != nil, !row.isVideo, row.visibility != .locked, !row.isTrashed else { return false }
    return hooks.isEnabled() && !hooks.reduced()
  }

  public func isOffered(_ row: ViewerRow?) -> Bool {
    guard mayOffer(row), let id = row?.ref.remote else { return false }
    return facts[id]?.offered == true
  }

  public func isShowing(_ row: ViewerRow?) -> Bool { row?.ref.remote.map { $0 == showing } ?? false }

  /// The photo in front changed, or what is known of it; nil when the viewer closed. A photo that comes to the front again is
  /// asked about again.
  public func shown(_ row: ViewerRow?) {
    if row == nil {
      showing = nil
      // A server that does not say when its map was made (5.11.1) gets it asked again the next time the viewer opens.
      sources = []
    }
    let id = mayOffer(row) ? row?.ref.remote : nil
    guard id != front else { return }
    front = id
    asking?.task.cancel()
    asking = nil
    guard let id else { return }
    let server = server
    let task = Task { [weak self] in
      let read = try? await server.facts(of: id)
      guard let self, !Task.isCancelled, front == id else { return }
      asking = nil
      // A failed read keeps what was known: offline the switch says so instead of vanishing.
      guard let read else { return }
      let before = facts[id]
      facts[id] = read
      if !read.offered, showing == id { showing = nil }
      if before != read { hooks.changed() }
    }
    asking = (id, task)
  }

  public func toggle(_ row: ViewerRow?) {
    guard let row, let id = row.ref.remote else { return }
    showing = showing == id ? nil : (isOffered(row) ? id : nil)
    hooks.changed()
  }

  /// Motion was reduced while a scene showed.
  public func stop() {
    guard showing != nil else { return }
    showing = nil
    hooks.changed()
  }

  /// The scene could not be drawn: the photo comes back, and the user is told.
  public func failed(_ id: RemoteId) {
    guard showing == id else { return }
    showing = nil
    hooks.say(S.spatial_scene_unavailable)
    hooks.changed()
  }

  /// The preview and the depth map of the photo, made ready off the main thread; nil where either cannot be had.
  public func source(_ row: ViewerRow) async -> SpatialSource? {
    guard let id = row.ref.remote else { return nil }
    let version = facts[id]?.depthMapMadeAt
    let key = Self.key(id, row.thumbHash, version)
    if let kept = sources.first(where: { $0.key == key }) { return kept.source }
    let server = server, preview = hooks.preview, hash = row.thumbHash
    async let image = preview(id, hash)
    async let map = server.depthMap(of: id, thumbHash: hash, version: version)
    guard let picture = await image, let bytes = await map else { return nil }
    let made = await Task.detached(priority: .userInitiated) { Self.prepare(picture, bytes) }.value
    guard let made else { return nil }
    sources.removeAll { $0.key == key }
    sources.append((key, made))
    if sources.count > 2 { sources.removeFirst() }
    return made
  }

  /// A memory warning, or the viewer closed.
  public func forget() {
    sources = []
    facts = [:]
    front = nil
    asking?.task.cancel()
    asking = nil
    showing = nil
  }

  static func key(_ id: RemoteId, _ hash: Data?, _ version: String?) -> String {
    "\(id)|\(hash?.base64EncodedString() ?? "")|\(version ?? "")"
  }

  /// The greyscale map, at most 2,048 pixels a side (the server makes about 518), dilated, with its still plane.
  nonisolated static func prepare(_ picture: CGImage, _ png: Data) -> SpatialSource? {
    let file = PictureFile(png)
    guard let info = file.info, info.isSafe, let map = file.decode(long: min(max(info.width, info.height), 2048)) else { return nil }
    let w = map.width, h = map.height
    guard w > 0, h > 0 else { return nil }
    var grey = [UInt8](repeating: 0, count: w * h)
    let drawn = grey.withUnsafeMutableBytes { buffer -> Bool in
      guard
        let context = CGContext(
          data: buffer.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w, space: CGColorSpaceCreateDeviceGray(),
          bitmapInfo: CGImageAlphaInfo.none.rawValue)
      else { return false }
      context.draw(map, in: CGRect(x: 0, y: 0, width: w, height: h))
      return true
    }
    guard drawn else { return nil }
    let focus = SpatialDepth.subject(grey)
    let depth = SpatialDepth.dilate(grey, width: w, height: h, radius: SpatialDepth.dilation)
    let scale = min(1, 2048 / Double(max(picture.width, picture.height, 1)))
    let iw = max(1, Int(Double(picture.width) * scale)), ih = max(1, Int(Double(picture.height) * scale))
    var rgba = [UInt8](repeating: 0, count: iw * ih * 4)
    let painted = rgba.withUnsafeMutableBytes { buffer -> Bool in
      guard let space = CGColorSpace(name: CGColorSpace.sRGB),
        let context = CGContext(
          data: buffer.baseAddress, width: iw, height: ih, bitsPerComponent: 8, bytesPerRow: iw * 4, space: space,
          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue)
      else { return false }
      context.interpolationQuality = .high
      context.draw(picture, in: CGRect(x: 0, y: 0, width: iw, height: ih))
      return true
    }
    guard painted else { return nil }
    return SpatialSource(pixels: rgba, imageWidth: iw, imageHeight: ih, depth: depth, width: w, height: h, focus: focus)
  }
}

/// The switch in the viewer's menu.
extension SpatialScenes {
  public func item() -> ViewerItem {
    ViewerItem(
      .spatialScene, S.spatial_scene_show, symbol: "view.3d", needsServer: true,
      shows: { [weak self] s in self?.isOffered(s.shown) ?? false },
      isOn: { [weak self] s in self?.isShowing(s.shown) ?? false },
      onTitle: S.spatial_scene_hide
    ) { [weak self] s, _ in self?.toggle(s.shown) }
  }
}
