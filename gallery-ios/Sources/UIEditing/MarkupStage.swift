#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// What is drawn on the photo, over it in its frame: mirrored already, and turned with it.
public struct MarkupLayers: View {
  let marks: [MarkupMark]
  let canvas: MarkupCanvas

  public init(marks: [MarkupMark], canvas: MarkupCanvas) {
    self.marks = marks
    self.canvas = canvas
  }

  public var body: some View {
    ZStack {
      if marks.contains(where: \.darkens) { layer(.highlight).blendMode(.multiply) }
      layer(.ink)
    }
    .allowsHitTesting(false)
    .accessibilityHidden(true)
  }

  private func layer(_ layer: MarkupDrawing.Layer) -> some View {
    Canvas { context, _ in context.withCGContext { MarkupDrawing.draw(marks, canvas, layer, in: $0) } }
  }
}

/// Takes the drawing in the Markup tab, and shows what is selected.
public struct MarkupPad: View {
  let tools: MarkupTools
  let canvas: MarkupCanvas
  /// False also when the system takes the finger away, which ends no gesture.
  @GestureState private var isDown = false
  @State private var isPressed = false
  @FocusState private var isFocused: Bool
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  public init(_ tools: MarkupTools, _ canvas: MarkupCanvas) {
    self.tools = tools
    self.canvas = canvas
  }

  public var body: some View {
    ZStack {
      Color.clear.contentShape(Rectangle())
      if let selected = tools.draft.selected { selection(selected) }
    }
    .gesture(draw)
    .simultaneousGesture(
      SpatialEventGesture().onChanged { fingers in
        if fingers.count(where: { $0.phase == .active }) > 1 { tools.cancel() }
      })
    .onChange(of: isDown) { if !isDown { lift() } }
    .focusable()
    .focusEffectDisabled()
    .focused($isFocused)
    .onKeyPress(keys: [.leftArrow, .rightArrow, .upArrow, .downArrow, .delete], phases: [.down, .repeat], action: key)
    .accessibilityElement()
    .accessibilityLabel(tr(S.editor_markup_canvas))
    .accessibilityAddTraits(.allowsDirectInteraction)
    .accessibilityIdentifier("markup-pad")
  }

  private var draw: some Gesture {
    DragGesture(minimumDistance: 0)
      .updating($isDown) { _, down, _ in down = true }
      .onChanged { g in
        if !isPressed {
          isPressed = true
          isFocused = tools.draft.selected?.kind != .text
          tools.press(MarkupPoint(g.startLocation.x, g.startLocation.y), canvas)
        }
        if g.translation != .zero { tools.drag(MarkupPoint(g.location.x, g.location.y), canvas) }
      }
      .onEnded { _ in lift() }
  }

  private func lift() {
    guard isPressed else { return }
    isPressed = false
    tools.release()
  }

  private func selection(_ mark: MarkupMark) -> some View {
    let b = canvas.box(mark), line = mark.kind.isSized || mark.kind == .lens ? 0 : mark.width * canvas.view.unit
    let outline = RoundedRectangle(cornerRadius: 3)
    return ZStack {
      Group {
        // Seen on a white sky too.
        outline.strokeBorder(Color.black.opacity(0.5), lineWidth: 3)
        outline.strokeBorder(Color.white, style: StrokeStyle(lineWidth: 1.5, dash: [6, 4]))
      }
      .frame(width: b.width + line + 12, height: b.height + line + 12)
      .position(x: b.x + b.width / 2, y: b.y + b.height / 2)
      ForEach(tools.draft.handles(canvas), id: \.index) { handle in
        Circle().fill(accent.color).stroke(Color.white, lineWidth: 2).frame(width: 18, height: 18).position(x: handle.place.x, y: handle.place.y)
      }
    }
    .allowsHitTesting(false)
  }

  private func key(_ press: KeyPress) -> KeyPress.Result {
    guard tools.draft.selected != nil else { return .ignored }
    let step = press.modifiers.contains(.shift) ? 10.0 : 2.0
    switch press.key {
    case .leftArrow: tools.draft.nudge(right: -step, down: 0, canvas)
    case .rightArrow: tools.draft.nudge(right: step, down: 0, canvas)
    case .upArrow: tools.draft.nudge(right: 0, down: -step, canvas)
    case .downArrow: tools.draft.nudge(right: 0, down: step, canvas)
    default: tools.draft.removeSelected()
    }
    return .handled
  }
}

/// Where a signature is drawn. It is kept on this device only.
struct SignaturePad: View {
  let tools: MarkupTools
  @State private var lines: [[MarkupPoint]] = []
  @State private var isDrawing = false
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 10) {
      Text(tr(S.editor_markup_signature_hint)).font(.footnote).foregroundStyle(.secondary)
      // Above the box: the panel does not scroll while a finger signs, and is low on a small phone.
      HStack {
        Button(tr(S.cancel)) { tools.draft.stopSigning() }.button(.secondary)
        Spacer()
        Button(tr(S.clear)) { lines = [] }.button(.secondary).disabled(lines.isEmpty)
        Button(tr(S.editor_markup_signature_use)) { tools.sign(lines) }.button(.main)
          .disabled(Signature(drawn: lines) == nil)
          .accessibilityIdentifier("signature-use")
      }
      Canvas { context, _ in
        for line in lines {
          guard let first = line.first else { continue }
          let path = Path { p in
            p.move(to: CGPoint(x: first.x, y: first.y))
            p.addLine(to: CGPoint(x: first.x + 0.01, y: first.y))
            for q in line.dropFirst() { p.addLine(to: CGPoint(x: q.x, y: q.y)) }
          }
          context.stroke(path, with: .color(.black), style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
        }
      }
      .frame(height: 150)
      .background(Color.white, in: .rect(cornerRadius: 12))
      .contentShape(Rectangle())
      .gesture(
        DragGesture(minimumDistance: 0)
          .onChanged { g in
            if !isDrawing { lines.append([]) }
            isDrawing = true
            lines[lines.count - 1].append(MarkupPoint(g.location.x, g.location.y))
          }
          .onEnded { _ in isDrawing = false }
      )
      .environment(\.layoutDirection, .leftToRight)
      .accessibilityElement()
      .accessibilityLabel(tr(S.editor_markup_signature))
      .accessibilityAddTraits(.allowsDirectInteraction)
      .accessibilityIdentifier("signature-pad")
    }
  }
}
#endif
