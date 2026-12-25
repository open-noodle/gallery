import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIMotion

/// The drawing tools on what they draw on: a photo in the editor, or the page of a collage. What is drawn, and the way back, is
/// `draft`.
@MainActor @Observable public final class MarkupTools {
  public var draft = MarkupDraft() { didSet { onChange() } }
  /// Told of every change, also while a finger is down.
  @ObservationIgnored public var onChange: () -> Void = {}
  /// A magnifier shows the pixels of one photo.
  public let hasMagnifier: Bool
  @ObservationIgnored let kept: MarkupKept
  /// Nil without a server.
  @ObservationIgnored public let own: OwnStickers?
  @ObservationIgnored let strings: Strings
  @ObservationIgnored let feel: (Haptic) -> Void
  /// The frame that is drawn in, and the part of it that can be seen: what is added goes in the middle of it.
  @ObservationIgnored public var place: () -> (canvas: MarkupCanvas, region: MarkupBox) = {
    (MarkupDrawing.canvas(MarkupView(width: 1, height: 1)), MarkupBox(x: 0, y: 0, width: 1, height: 1))
  }
  /// A line that rests becomes a neat shape.
  @ObservationIgnored private var holding: Task<Void, Never>?

  public init(hasMagnifier: Bool, kept: MarkupKept, strings: Strings, feel: @escaping (Haptic) -> Void) {
    self.hasMagnifier = hasMagnifier
    self.kept = kept
    own = kept.own.map(OwnStickers.init)
    self.strings = strings
    self.feel = feel
  }

  /// What Add offers.
  var added: [MarkupKind] { MarkupDraft.added.filter { $0 != .magnifier || hasMagnifier } }

  /// Another tool: what is being typed is done.
  public func choose(_ tool: MarkupTool) {
    draft.choose(tool)
    feel(.tick)
  }

  /// A signature is the one of this device, or is drawn first.
  public func add(_ kind: MarkupKind) {
    put(kind, text: kind == .text ? strings(S.editor_markup_your_text) : "", signature: kind == .signature ? kept.signature() : nil)
  }

  private func put(_ kind: MarkupKind, text: String = "", signature: Signature?) {
    let (canvas, region) = place()
    draft.add(kind, text: text, signature: signature, in: region, canvas)
    feel(.tick)
  }

  /// Puts an emoji on it, and remembers that it was used.
  public func add(sticker: String) {
    let (canvas, region) = place()
    draft.add(sticker: sticker, in: region, canvas)
    var memory = kept.stickers()
    memory.used(sticker)
    kept.keepStickers(memory)
    feel(.tick)
  }

  /// One that was uploaded and is ready to be drawn.
  func add(picture: String) {
    let (canvas, region) = place()
    draft.add(picture: picture, in: region, canvas)
    feel(.tick)
  }

  /// Keeps what was signed on this device and puts it on the photo.
  public func sign(_ drawn: [[MarkupPoint]]) {
    guard let made = Signature(drawn: drawn) else { return }
    kept.keepSignature(made)
    draft.stopSigning()
    put(.signature, signature: made)
  }

  /// How long a finger rests until its line becomes the shape it looks like.
  public static let hold = Duration.milliseconds(550)
  /// How near a drawing has to be touched, in points, and how near a handle.
  static let slack = 16.0, reach = 22.0

  public func press(_ p: MarkupPoint, _ canvas: MarkupCanvas) { draft.press(p, slack: Self.slack, reach: Self.reach, canvas) }

  public func drag(_ p: MarkupPoint, _ canvas: MarkupCanvas) {
    guard draft.drag(p, slack: Self.slack, canvas) else { return }
    holding?.cancel()
    holding = Task {
      try? await Task.sleep(for: Self.hold)
      if !Task.isCancelled, draft.neaten(canvas) { feel(.tick) }
    }
  }

  public func release() {
    holding?.cancel()
    draft.release()
  }

  /// A second finger came down: the line goes back, and the finger that is still down draws nothing more.
  public func cancel() {
    holding?.cancel()
    draft.cancel()
  }
}
