import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIDesign
import UIMotion

/// One photo or video being edited (34). Everything is the server's: the edits it holds are read when the editor opens
/// (34.0, e), a save waits for its answer and then for its edited files (34.4), and a refusal leaves the photo as the server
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
        adjustBase = try await colours ?? .neutral
        picture = try await image
      }
      if offered[.trim] != .hidden {
        let whole = trimmed?.originalDuration ?? a.durationSeconds ?? 0
        trimBase = TrimRange(duration: whole, start: trimmed?.start ?? 0, end: trimmed?.end)
      }
      transform = transformBase
      adjust = adjustBase
      trim = trimBase
      tools = offered
      guard let first = [EditorTool.transform, .adjust, .trim].first(where: { offered[$0] != .hidden }) else {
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

  var adjustChanged: Bool { tools[.adjust, default: .hidden] != .hidden && adjust != adjustBase }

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

  /// Back to the original: saved, it removes the edits, the adjustment and the trim (34.4).
  public func reset() {
    transform?.reset()
    adjust = .neutral
    trim?.reset()
    services.feel(.toggle)
  }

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
    if adjustChanged { steps.append(.adjust(adjust)) }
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
      case let .adjust(value): adjustBase = value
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
    case let .adjust(value):
      if value.isNeutral { try await server.removeAdjust(id) } else { try await server.setAdjust(id, value) }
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
