import CoreGraphics
import CoreModel
import Foundation
import GalleryImages
import Observation

/// The pictures of a session's cards, asked for ahead of the top card so a throw never uncovers a blank one and never waits
/// for a decode (39.8). Previews of the top and the next three, thumbhashes of the next ten; what leaves the window is let go.
@MainActor @Observable
public final class CleanupPictures {
  public private(set) var previews: [String: CGImage] = [:]
  public private(set) var thumbnails: [String: CGImage] = [:]
  public private(set) var hashes: [String: CGImage] = [:]
  /// Asked and answered, with a picture or without.
  public private(set) var settled: Set<String> = []
  /// Previews asked for, in order: what tests and the bench read.
  @ObservationIgnored public private(set) var asked: [String] = []
  @ObservationIgnored private let load: @Sendable (CleanupAsset, CleanupPictureSize) async -> CGImage?
  @ObservationIgnored private var running: [String: Task<Void, Never>] = [:]
  @ObservationIgnored private var thumbTasks: [String: Task<Void, Never>] = [:]

  public init(_ load: @escaping @Sendable (CleanupAsset, CleanupPictureSize) async -> CGImage?) { self.load = load }

  /// The top card's face: a preview only once it has been decoded or failed.
  public func face(_ id: String) -> CardFace { settled.contains(id) ? .preview : .placeholder }

  /// `undecided` in deck order, the top card first.
  public func prepare(_ undecided: [CleanupAsset]) {
    let window = DeckRules.window(undecided.map(\.id)), byId = Dictionary(undecided.map { ($0.id, $0) }) { a, _ in a }
    for id in window.hashes where hashes[id] == nil {
      if let hash = byId[id]?.thumbhash.flatMap({ Data(base64Encoded: $0) }), let image = ThumbHash.decode([UInt8](hash)) {
        hashes[id] = image
      }
    }
    for id in window.previews where running[id] == nil && !settled.contains(id) {
      guard let asset = byId[id] else { continue }
      asked.append(id)
      running[id] = Task { [load] in
        let image = await load(asset, .preview)
        guard !Task.isCancelled else { return }
        self.previews[id] = image
        self.settled.insert(id)
        self.running[id] = nil
      }
      thumbnail(asset)
    }
    // Cards already decided may come back with undo: only what is far behind is let go.
    let keep = Set(window.hashes)
    for (id, task) in running where !keep.contains(id) {
      task.cancel()
      running[id] = nil
    }
  }

  /// One preview outside the deck's window, such as a frame looked at larger; nothing else is let go for it.
  public func preview(_ asset: CleanupAsset) {
    guard running[asset.id] == nil, !settled.contains(asset.id) else { return }
    running[asset.id] = Task { [load] in
      let image = await load(asset, .preview)
      guard !Task.isCancelled else { return }
      self.previews[asset.id] = image
      self.settled.insert(asset.id)
      self.running[asset.id] = nil
    }
  }

  /// A tile's picture, asked once.
  public func thumbnail(_ asset: CleanupAsset) {
    guard thumbnails[asset.id] == nil, thumbTasks[asset.id] == nil else { return }
    thumbTasks[asset.id] = Task { [load] in
      if let image = await load(asset, .thumbnail) { self.thumbnails[asset.id] = image }
    }
  }

  public func hash(_ asset: CleanupAsset) -> CGImage? {
    if let known = hashes[asset.id] { return known }
    return asset.thumbhash.flatMap { Data(base64Encoded: $0) }.flatMap { ThumbHash.decode([UInt8]($0)) }
  }

  /// The best there is for a tile or a card now.
  public func best(_ id: String) -> CGImage? { previews[id] ?? thumbnails[id] ?? hashes[id] }

  /// A memory warning, or the screen left: everything goes.
  public func clear() {
    running.values.forEach { $0.cancel() }
    thumbTasks.values.forEach { $0.cancel() }
    running = [:]
    thumbTasks = [:]
    previews = [:]
    thumbnails = [:]
    hashes = [:]
    settled = []
  }
}
