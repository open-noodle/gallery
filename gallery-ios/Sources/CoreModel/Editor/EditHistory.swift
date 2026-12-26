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

  /// Nothing would be changed on the original.
  public var isUntouched: Bool { transform?.isNeutral ?? true && adjust.isNeutral && marks.isEmpty && trim?.isWhole ?? true }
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
  /// The last one that was let go, which says what the oldest kept step was.
  private var dropped: EditDraft?

  public init(_ opened: EditDraft) { drafts = [opened] }

  public var present: EditDraft { drafts[position] }
  public var canUndo: Bool { position > 0 }
  public var canRedo: Bool { position < drafts.count - 1 }

  /// Another step, which takes the place of the ones that were undone. Nothing when nothing changed.
  public mutating func changed(to draft: EditDraft) {
    guard draft != present else { return }
    drafts.removeSubrange((position + 1)...)
    if position == 0 { dropped = nil }
    drafts.append(draft)
    if drafts.count > Self.limit + 1 { dropped = drafts.remove(at: 1) }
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

  /// What each draft was made by; nil for the one that was opened.
  public var steps: [EditStep?] {
    drafts.indices.map { $0 == 0 ? nil : EditStep(from: $0 == 1 ? dropped ?? drafts[0] : drafts[$0 - 1], to: drafts[$0]) }
  }
}

/// What was done between two drafts, for the History list. `edit_steps/edit_steps.json` holds both apps to the same names.
public enum EditStep: Hashable, Sendable {
  case reset, auto
  /// The photo in its own colours again.
  case original
  case look(AppliedLook)
  case amount(ImageAdjust.Amount, Double)
  case invert
  /// Degrees as the photo is seen, clockwise.
  case straighten(Double)
  case rotate(clockwise: Bool)
  case flip(MirrorAxis)
  case crop(CropRatio), trim
  case mark(MarkupKind), sticker, markChanged, markErased
  case light(PortraitLight), lightStrength(Double), blur(Double), backdrop(Double), focus(Double)

  public init(from old: EditDraft, to new: EditDraft) {
    let moved = ImageAdjust.Amount.allCases.filter { old.adjust[$0] != new.adjust[$0] }
    if new.isReset, new.isUntouched, !old.isReset || Self.parts(old, new) + max(moved.count - 1, 0) > 1 {
      self = .reset
    } else if old.marks != new.marks {
      self = Self.drawn(old.marks, new.marks)
    } else if let look = new.look, look != old.look {
      self = .look(look)
    } else if let amount = moved.first {
      if moved.count == 1, old.look == nil || new.look != nil || !new.adjust.hasOwnColours {
        self = .amount(amount, new.adjust[amount])
      } else {
        self = new.adjust.hasOwnColours ? .original : .auto
      }
    } else if old.look != new.look {
      // The same colours, which are no look any more.
      self = new.adjust.hasOwnColours ? .original : .auto
    } else if old.adjust.invert != new.adjust.invert {
      self = .invert
    } else if old.adjust.straighten != new.adjust.straighten {
      self = .straighten(new.adjust.straighten * (new.transform?.turn.mirrored ?? false ? -1 : 1) + 0)
    } else if old.adjust.portrait != new.adjust.portrait {
      self = Self.portrayed(old.adjust.portrait, new.adjust.portrait)
    } else if let was = old.transform?.turn, let turn = new.transform?.turn, was != turn {
      self = turn == was.rotated(quarterTurns: 1) ? .rotate(clockwise: true)
        : turn == was.rotated(quarterTurns: 3) ? .rotate(clockwise: false) : .flip(turn == was.flipped(.horizontal) ? .horizontal : .vertical)
    } else if old.transform != new.transform {
      self = .crop(new.transform?.ratio ?? .free)
    } else {
      self = .trim
    }
  }

  /// How many kinds of things are different.
  private static func parts(_ old: EditDraft, _ new: EditDraft) -> Int {
    let a = old.adjust, b = new.adjust
    return [
      old.marks != new.marks, a.colours(of: b) != a, a.straighten != b.straighten, a.portrait != b.portrait, old.transform != new.transform,
      old.trim != new.trim,
    ].count { $0 }
  }

  private static func drawn(_ old: [MarkupMark], _ new: [MarkupMark]) -> EditStep {
    // Another lens takes the place of the last one.
    if let lens = new.last(where: { $0.kind == .lens })?.lens, lens != old.last(where: { $0.kind == .lens })?.lens { return .mark(.lens) }
    if new.count < old.count { return .markErased }
    guard new.count > old.count, let last = new.last else { return .markChanged }
    return last.isSticker || last.kind == .picture ? .sticker : .mark(last.kind)
  }

  /// The first change also aims it, which is not what was chosen.
  private static func portrayed(_ old: Portrait, _ new: Portrait) -> EditStep {
    if old.light != new.light { return .light(new.light) }
    if old.lightStrength != new.lightStrength { return .lightStrength(new.lightStrength) }
    if old.blur != new.blur { return .blur(new.blur) }
    if old.backdrop != new.backdrop { return .backdrop(new.backdrop) }
    return .focus(new.focus)
  }
}

extension ImageAdjust {
  /// Turned from a negative or not.
  public var hasOwnColours: Bool { Amount.allCases.allSatisfy { self[$0] == 0 } }
}
