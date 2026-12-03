import CoreAPI
import CoreGraphics
import CoreModel
import Foundation

// Live Text (40.1 to 40.3): Apple's recognition on the picture the viewer already shows. What it decides is here, without
// UIKit or VisionKit, so that `swift test` holds it; `LiveTextSystem.swift` is the only file that sees VisionKit.

/// What the recognition found in one picture.
public struct LiveTextFound: OptionSet, Hashable, Sendable {
  public let rawValue: Int
  public init(rawValue: Int) { self.rawValue = rawValue }
  /// Text, or a code that can be read.
  public static let text = LiveTextFound(rawValue: 1)
  /// Something Visual Look Up knows: a plant, an animal, a landmark.
  public static let lookUp = LiveTextFound(rawValue: 2)
}

/// A finished reading. `analysis` is the system's own result, which only the system's interaction reads.
public struct LiveTextReading: Sendable {
  public var found: LiveTextFound
  /// Of the picture that was read, so a sharper one replaces it and a smaller one does not.
  public var pixels: Int
  public var analysis: LiveTextAnalysisBox?

  public init(found: LiveTextFound, pixels: Int, analysis: LiveTextAnalysisBox? = nil) {
    self.found = found
    self.pixels = pixels
    self.analysis = analysis
  }
}

/// The system's analysis is a class that is not `Sendable`; it is made off the main thread and from then on only read on it.
public final class LiveTextAnalysisBox: @unchecked Sendable {
  public let value: AnyObject
  public init(_ value: AnyObject) { self.value = value }
}

/// Reads a picture. The system's reader on a device; a fake in tests, since a simulator may have no recognition.
public protocol LiveTextReader: Sendable {
  /// Called off the main thread. Throws when the recognition is unavailable or the task was cancelled.
  func read(_ picture: CGImage) async throws -> LiveTextReading
}

/// One version of one photo: an edit changes its thumbhash and often its size, and its text with them.
struct LiveTextVersion: Hashable {
  let ref: AssetRef
  let thumbHash: Data?
  let width: Int?
  let height: Int?
  let isEdited: Bool

  init(_ row: ViewerRow) {
    ref = row.ref
    thumbHash = row.thumbHash
    width = row.width
    height = row.height
    isEdited = row.isEdited
  }
}

/// Whether a photo is read at all.
enum LiveTextEligibility {
  /// Still pictures only; never a locked photo, whatever list it is shown in (30.4: never in caches).
  static func reads(_ row: ViewerRow?, settings: ViewerSettings, lockedView: Bool) -> Bool {
    guard settings.liveText, !lockedView, let row else { return false }
    return row.visibility != .locked && !row.isVideo && !row.isAnimated
  }
}

/// Readings of the photos seen in this viewer, in memory only, for as long as it is open. A locked photo never gets in.
@MainActor final class LiveTextMemory {
  private var kept: [LiveTextVersion: LiveTextReading] = [:]
  private var order: [LiveTextVersion] = []
  /// A reading holds the system's boxes of every line; a few photos back and forth is what is worth keeping.
  static let most = 24

  func reading(_ v: LiveTextVersion) -> LiveTextReading? { kept[v] }

  /// Keeps the reading of the larger picture of the two.
  func keep(_ r: LiveTextReading, _ v: LiveTextVersion) {
    if let old = kept[v], old.pixels >= r.pixels { return }
    if kept.updateValue(r, forKey: v) == nil { order.append(v) }
    if order.count > Self.most { kept[order.removeFirst()] = nil }
  }

  /// Every version of a photo, as when it became locked.
  func forget(_ ref: AssetRef) {
    order.removeAll { $0.ref.row == ref.row }
    kept = kept.filter { $0.key.ref.row != ref.row }
  }

  func clear() {
    kept = [:]
    order = []
  }

  var count: Int { kept.count }
}

/// Reads the picture of the photo in front, off the main thread, once per version; a new photo cancels what was read for the
/// last one, and its reading never arrives.
@MainActor final class LiveTextReads {
  private let reader: (any LiveTextReader)?
  let memory: LiveTextMemory
  private var task: Task<Void, Never>?
  private var reading: (version: LiveTextVersion, pixels: Int)?
  /// The reading for the photo in front, or nil while none is known.
  var onReading: (LiveTextReading?) -> Void = { _ in }

  init(_ reader: (any LiveTextReader)?, memory: LiveTextMemory) {
    self.reader = reader
    self.memory = memory
  }

  /// The picture of `row` that is on screen. A sharper one of the same version is read again; a smaller one is not.
  func picture(_ picture: CGImage, of row: ViewerRow, settings: ViewerSettings, lockedView: Bool) {
    guard LiveTextEligibility.reads(row, settings: settings, lockedView: lockedView), let reader else {
      if row.visibility == .locked || lockedView { memory.forget(row.ref) }
      return stop()
    }
    let version = LiveTextVersion(row), pixels = picture.width * picture.height
    if let known = memory.reading(version), known.pixels >= pixels {
      cancel()
      return onReading(known)
    }
    if let r = reading, r.version == version, r.pixels >= pixels { return }
    if reading?.version != version { onReading(memory.reading(version)) }
    cancel()
    reading = (version, pixels)
    task = Task { [weak self] in
      // Detached, so it is off the main thread; cancelling this task cancels the reading too.
      let work = Task.detached(priority: .utility) { try? await reader.read(picture) }
      let read = await withTaskCancellationHandler { await work.value } onCancel: { work.cancel() }
      guard let self, !Task.isCancelled, reading?.version == version else { return }
      reading = nil
      task = nil
      guard let read else { return }
      memory.keep(read, version)
      onReading(memory.reading(version))
    }
  }

  /// Another photo, or none: what was being read is dropped.
  func stop() {
    cancel()
    onReading(nil)
  }

  private func cancel() {
    task?.cancel()
    task = nil
    reading = nil
  }

  var isReading: Bool { task != nil }
}

/// What the viewer shows of a reading, from where it stands. One truth table, written out in `LiveTextRulesTests`.
struct LiveTextScene: Hashable {
  /// What was found; empty while nothing is known.
  var found: LiveTextFound = []
  /// The viewer's controls show (they hide for a pull, a flight home, zoom and the details).
  var controls = false
  /// A pinch is under way.
  var pinching = false
  /// The photo is lifted out of the pager: it flies or a finger pulls it.
  var away = false
  /// The system's Live Text button is on: every line is marked and can be tapped.
  var highlighted = false

  /// The system's button and its quick actions: only where something was found, and never while the photo moves.
  var showsButton: Bool { !found.isEmpty && controls && !pinching && !away }

  /// Selection, data detectors and Look Up take touches: only on a photo at rest with something found.
  var interactive: Bool { !found.isEmpty && !away }

  /// 40.2: where Apple's recognition reads text, Live Text is the one experience and the server's boxes give way.
  var serverBoxes: Bool { !found.contains(.text) }

  enum Gesture { case tap, doubleTap, hold, pull }

  /// Whether a touch at a point belongs to Live Text instead of the viewer: the system's button always; marked lines and
  /// a selection once Live Text is on or something is selected; a hold on text selects it rather than playing a Live Photo.
  func claims(_ g: Gesture, onButton: Bool, onItem: Bool, onText: Bool, selecting: Bool) -> Bool {
    guard interactive else { return false }
    if onButton { return true }
    switch g {
    case .tap, .doubleTap: return (highlighted && onItem) || (selecting && onText)
    case .hold: return onText || (highlighted && onItem)
    case .pull: return selecting && onText
    }
  }
}
