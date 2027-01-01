/// A look and how much of it.
public struct AppliedLook: Hashable, Sendable {
  public let look: Look
  public let strength: Double

  public init(_ look: Look, strength: Double) {
    self.look = look
    self.strength = strength
  }
}

/// Everything the editor changes of one photo or video, as it is shown at one moment.
public struct EditDraft: Equatable, Sendable {
  /// Nil for what cannot be cropped.
  public var transform: TransformDraft?
  public var adjust: ImageAdjust
  /// The look the colours are, until one of them is moved by hand.
  public var look: AppliedLook?
  /// What is drawn on the photo, the lowest first.
  public var marks: [MarkupMark]
  /// Of a video; nil for a photo.
  public var trim: TrimRange?
  /// Reset takes away what the server holds, also values this app does not know.
  public var isReset: Bool

  public init(
    transform: TransformDraft? = nil, adjust: ImageAdjust = .neutral, look: AppliedLook? = nil, marks: [MarkupMark] = [],
    trim: TrimRange? = nil, isReset: Bool = false
  ) {
    self.transform = transform
    self.adjust = adjust
    self.look = look
    self.marks = marks
    self.trim = trim
    self.isReset = isReset
  }
}

/// Undo and redo within one opening of the editor (`EditHistory` of the Android app). A change that is still under a finger is not
/// here yet, so a whole drag is one step.
public struct EditHistory: Equatable, Sendable {
  /// The most steps that are kept. The photo as it was opened always is.
  public static let limit = 50

  /// The first is what was opened.
  public private(set) var drafts: [EditDraft]
  /// Which one is shown.
  public private(set) var position = 0

  public init(_ opened: EditDraft) { drafts = [opened] }

  public var present: EditDraft { drafts[position] }
  public var canUndo: Bool { position > 0 }
  public var canRedo: Bool { position < drafts.count - 1 }

  /// Another step, which takes the place of the ones that were undone. Nothing when nothing changed.
  public mutating func changed(to draft: EditDraft) {
    guard draft != present else { return }
    drafts.removeSubrange((position + 1)...)
    drafts.append(draft)
    if drafts.count > Self.limit + 1 { drafts.remove(at: 1) }
    position = drafts.count - 1
  }

  /// The step that is shown went on.
  public mutating func went(on draft: EditDraft) {
    guard position > 0 else { return changed(to: draft) }
    guard draft != present else { return }
    drafts.removeSubrange((position + 1)...)
    drafts[position] = draft
  }

  public mutating func jump(to index: Int) { if drafts.indices.contains(index) { position = index } }
}
