import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIDesign
import UIMotion

/// One photo or video being edited. Everything is the server's: the edits it holds are read when the editor opens,
/// a save waits for its answer and then for its edited files, and a refusal leaves the photo as the server
/// has it while the draft stays to be tried again. Nothing is written to the photo library.
@MainActor @Observable public final class EditorModel {
  public enum Phase: Equatable, Sendable {
    case loading
    /// Reading failed; it can be tried again.
    case failed
    /// Nothing here can be edited, and why.
    case unsupported(StringKey)
    case ready
  }

  /// What Auto-straighten has to say when it moves nothing.
  public enum Straightened: Equatable, Sendable { case already, unclear }

  @ObservationIgnored public let services: EditorServices
  public let id: RemoteId
  public private(set) var phase = Phase.loading
  public private(set) var tools: [EditorTool: ToolState] = [:]
  public var tool = EditorTool.transform
  public private(set) var asset: EditableAsset?
  /// The photo without its edits.
  public private(set) var picture: CGImage?

  public private(set) var transformBase: TransformDraft?
  public var transform: TransformDraft?
  /// The server holds an edit this app cannot send back; crop, rotate and mirror stay off so it is kept.
  public private(set) var hasUnknownEdits = false
  public private(set) var adjustBase = ImageAdjust.neutral
  public var adjust = ImageAdjust.neutral
  /// Which of its values the server knows; the controls of the others are hidden.
  public private(set) var support = AdjustSupport()
  /// The look the colours are, until one of them is moved by hand.
  public private(set) var look: Look?
  public private(set) var lookStrength = 100.0
  /// Reset takes away what the server holds, also values this app does not know.
  private var wasReset = false
  /// Small copies of the untouched photo, for Auto, the looks' pictures and finding a horizon.
  @ObservationIgnored private var sample: PixelSample?
  @ObservationIgnored private var levelSample: PixelSample?
  /// The next drag over the photo draws the crop.
  public var isDrawing = false
  /// The straighten slider is held, which is when lines to compare with help most.
  public var isStraightening = false
  public private(set) var straightened: Straightened?
  public var guide: CropGuideChoice { didSet { if guide != oldValue { services.keepCropGuide(guide) } } }
  public private(set) var trimBase: TrimRange?
  public var trim: TrimRange? {
    didSet {
      // The preview shows the frame of the handle that moved.
      guard let trim, let oldValue else { return }
      if trim.start != oldValue.start { focus = trim.start } else if trim.end != oldValue.end { focus = trim.end }
    }
  }
  /// The second of the original the trim preview shows.
  public var focus = 0.0

  public private(set) var isSaving = false
  /// Leaving with unsaved changes asks first.
  public var asksToDiscard = false
  /// Told when the editor is done: saved, discarded or left without changes.
  @ObservationIgnored public var onClose: @MainActor () -> Void = {}

  public init(_ services: EditorServices, id: RemoteId) {
    self.services = services
    self.id = id
    guide = services.cropGuide()
  }

  var strings: Strings { services.strings }

  // MARK: Reading

  public func load() async {
    phase = .loading
    let server = services.server, id = id, support = services.support()
    do {
      let a = try await server.asset(id)
      asset = a
      // The length of the original decides whether it can be trimmed; the asset's is the trimmed one.
      let trimmed = a.kind == .video && support.trim ? try await server.trim(id) : nil
      var facts = EditorFacts(
        kind: a.kind, isOwner: a.owner != nil && a.owner == services.user(), serverSaysEditable: a.canEdit,
        durationSeconds: trimmed?.originalDuration ?? a.durationSeconds)
      facts.isTrashed = a.isTrashed
      facts.isLocked = a.isLocked
      facts.isReadOnly = services.isReadOnly()
      var offered = editorTools(facts, support)
      // Without a size nothing can be cropped, and the server refuses the edit.
      if a.size.isEmpty { offered[.transform] = .hidden }
      if offered[.transform] != .hidden || offered[.adjust] != .hidden {
        let pictures = services.pictures
        let crops = offered[.transform] != .hidden, colors = offered[.adjust] != .hidden
        async let list = crops ? server.edits(id) : nil
        async let colours = colors ? server.adjust(id) : nil
        async let image = pictures.original(id, longest: 2048)
        if let list = try await list {
          hasUnknownEdits = list.hasUnknown
          if list.hasUnknown { offered[.transform] = .hidden } else { transformBase = TransformDraft(size: a.size, edits: list.edits) }
        }
        let read = try await colours ?? AdjustRead()
        adjustBase = read.adjust
        self.support = read.support
        if read.support.looks { offered[.looks] = offered[.adjust] }
        let loaded = try await image
        picture = loaded
        (sample, levelSample) = await Task.detached { (PixelSample(loaded, longest: 200), PixelSample(loaded, longest: 320)) }.value
      }
      if offered[.trim] != .hidden {
        let whole = trimmed?.originalDuration ?? a.durationSeconds ?? 0
        trimBase = TrimRange(duration: whole, start: trimmed?.start ?? 0, end: trimmed?.end)
      }
      transform = transformBase
      adjust = adjustBase
      trim = trimBase
      look = nil
      lookStrength = 100
      wasReset = false
      straightened = nil
      isDrawing = false
      tools = offered
      guard let first = [EditorTool.looks, .transform, .adjust, .trim].first(where: { offered[$0] != .hidden }) else {
        phase = .unsupported(hasUnknownEdits ? S.editor_unknown_edits : S.editor_unsupported)
        return
      }
      tool = first
      phase = .ready
    } catch {
      phase = .failed
    }
  }

  // MARK: What changed

  var transformChanged: Bool {
    guard let now = transform, let was = transformBase else { return false }
    return !now.isSame(as: was)
  }

  var adjustChanged: Bool {
    tools[.adjust, default: .hidden] != .hidden && (adjust != adjustBase || wasReset && support.hasMore)
  }

  var trimChanged: Bool {
    guard let now = trim, let was = trimBase else { return false }
    return abs(now.start - was.start) > 0.001 || abs(now.end - was.end) > 0.001
  }

  public var hasChanges: Bool { transformChanged || adjustChanged || trimChanged }

  /// Whether Reset would change anything: the draft is not yet the untouched original.
  public var canReset: Bool {
    !(transform?.isNeutral ?? true) || !adjust.isNeutral || !(trim?.isWhole ?? true)
  }

  public var canSave: Bool { hasChanges && !isSaving && !services.isOffline() && !services.isReadOnly() }

  // MARK: Changes

  /// Back to the original: saved, it removes the edits, the adjustment and the trim.
  public func reset() {
    transform?.reset()
    adjust = .neutral
    look = nil
    straightened = nil
    isDrawing = false
    wasReset = true
    trim?.reset()
    services.feel(.toggle)
  }

  // MARK: Colours

  /// One slider moved by hand: the colours are no look any more.
  public func set(_ amount: ImageAdjust.Amount, _ value: Double) {
    guard adjust[amount] != value.rounded() else { return }
    adjust[amount] = value.rounded()
    look = nil
  }

  /// A look takes the place of the other colours; nil is the photo's own. A negative stays inverted.
  public func choose(_ look: Look?, strength: Double = 100) {
    let strength = strength.rounded()
    self.look = look
    lookStrength = strength
    adjust = adjust.colours(of: look?.adjust(strength: strength, invert: adjust.invert) ?? ImageAdjust(invert: adjust.invert))
  }

  /// The photo in its own colours, turned from a negative or not.
  public var isOriginal: Bool { adjust.colours(of: ImageAdjust(invert: adjust.invert)) == adjust }

  /// Values for the sliders worked out from the photo.
  public func applyAuto() {
    guard let sample else { return }
    look = nil
    adjust = adjust.colours(of: autoAdjust(rgba: sample.rgba, invert: adjust.invert))
    services.feel(.tick)
  }

  /// Small pictures of the photo with each look, nil as it was taken.
  public func lookPictures() async -> [Look?: CGImage] {
    guard let sample else { return [:] }
    let invert = adjust.invert
    return await Task.detached {
      var out: [Look?: CGImage] = [:]
      out[Look?.none] = sample.image(ImageAdjust(invert: invert))
      for look in Look.allCases { out[look] = sample.image(look.adjust(strength: 100, invert: invert)) }
      return out
    }.value
  }

  // MARK: Straightening

  /// A mirrored photo turns the other way on screen than the original that is stored turned.
  private var sign: Double { transform?.turn.mirrored ?? false ? -1 : 1 }

  /// As the photo is seen: a higher number turns it clockwise.
  public var shownDegrees: Double {
    get { adjust.straighten * sign + 0 }
    set {
      straightened = nil
      adjust.straighten = (newValue * 10).rounded() / 10 * sign + 0
    }
  }

  public func straightenAutomatically() async {
    guard let sample = levelSample else { return }
    let found = await Task.detached { Straighten.find(rgba: sample.rgba, width: sample.width, height: sample.height) }.value
    guard let found else {
      straightened = .unclear
      return
    }
    // Less than this is not worth softening the photo for.
    let isStraight = abs(found) < 0.4
    straightened = isStraight ? .already : nil
    adjust.straighten = isStraight ? 0 : found
    services.feel(.tick)
  }

  /// The crop on the photo before it is turned and mirrored, which is where the vignette lies.
  public var crop: UnitRect { transform?.crop ?? transformBase?.crop ?? .whole }

  /// Leaving asks first when something is unsaved.
  public func close() {
    guard !isSaving else { return }
    if hasChanges { asksToDiscard = true } else { onClose() }
  }

  public func discard() {
    asksToDiscard = false
    onClose()
  }

  private enum Step {
    /// Everything the server holds of the adjustment, before new values are sent.
    case clear
    case adjust(ImageAdjust), transform(TransformDraft), trim(TrimRange)
  }

  /// True when the server took all of it. Each part waits for the edited files of the one before, so two edit jobs never
  /// render one photo at once (as the web editor does); the last is waited for before the editor closes.
  @discardableResult
  public func save() async -> Bool {
    guard hasChanges, !isSaving else { return false }
    if services.isOffline() {
      services.toasts.say(strings(S.offline))
      return false
    }
    var steps: [Step] = []
    if adjustChanged {
      if wasReset, support.hasMore, !adjust.isNeutral { steps.append(.clear) }
      steps.append(.adjust(adjust))
    }
    if transformChanged, let transform { steps.append(.transform(transform)) }
    if trimChanged, let trim { steps.append(.trim(trim)) }
    isSaving = true
    defer { isSaving = false }
    for step in steps {
      // Listening starts before asking: the event may come before the answer.
      let ready = services.readiness?.edited()
      do {
        try await send(step)
      } catch {
        refused(error)
        return false
      }
      switch step {
      case .clear:
        adjustBase = .neutral
        wasReset = false
      case let .adjust(value):
        adjustBase = value
        wasReset = false
      case let .transform(value): transformBase = value
      case let .trim(value): trimBase = value
      }
      await waitForFiles(ready)
    }
    services.feel(.confirm)
    services.toasts.say(strings(S.editor_edits_applied_success))
    onClose()
    return true
  }

  private func send(_ step: Step) async throws {
    let server = services.server, id = id
    switch step {
    case .clear: try await server.removeAdjust(id)
    case let .adjust(value):
      // Zeros are sent like any other value, so that what this app does not know stays; only a reset takes that away too.
      if value.isNeutral, wasReset || !support.looks {
        try await server.removeAdjust(id)
      } else {
        try await server.setAdjust(id, value, support)
      }
    case let .transform(value):
      let edits = value.edits
      if edits.isEmpty { try await server.removeEdits(id) } else { try await server.setEdits(id, edits) }
    case let .trim(value):
      if value.isWhole { try await server.removeTrim(id) } else { try await server.setTrim(id, start: value.start, end: value.end) }
    }
  }

  private func waitForFiles(_ events: AsyncStream<RemoteId>?) async {
    guard let events else { return }
    let id = id, wait = services.readyWait
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await done in events where done == id { return } }
      group.addTask { try? await Task.sleep(for: wait) }
      await group.next()
      group.cancelAll()
    }
  }

  /// The photo stays as the server has it; what was asked stays here to be tried again.
  private func refused(_ error: any Error) {
    services.feel(.reject)
    if case AppError.offline = error {
      services.toasts.say(strings(S.offline))
    } else {
      services.toasts.say(strings(S.editor_edits_applied_error))
    }
  }
}
