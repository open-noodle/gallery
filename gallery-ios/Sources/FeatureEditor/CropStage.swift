#if canImport(UIKit)
import CoreGraphics
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The photo as it will be: turned, mirrored and in its new colours, drawn here (Core Image) from the unedited original, with
/// the crop on top. A photo is never mirrored for right to left; its handles stay where they are on it.
struct CropStage: View {
  @Bindable var model: EditorModel
  @State private var shown: CGImage?
  /// Quarter turns as they were turned, so a turn from 270 to 0 goes on clockwise instead of back.
  @State private var spin = 0
  @State private var dragging = false
  @Environment(\.motionPolicy) private var policy
  private nonisolated static let preview = AdjustPreview()

  var body: some View {
    GeometryReader { geo in
      if let draft = model.transform ?? model.transformBase ?? model.picture.map({ TransformDraft(size: PixelSize(width: $0.width, height: $0.height)) }) {
        let box = fit(draft, in: geo.size)
        ZStack {
          picture(draft, box)
          CropOverlay(model: model, draft: draft, box: box, dragging: $dragging, editing: model.tool == .transform)
        }
        .frame(width: geo.size.width, height: geo.size.height)
      }
    }
    .environment(\.layoutDirection, .leftToRight)
    .padding(16)
    .task(id: model.adjust) { await render() }
    .task(id: model.picture.map(ObjectIdentifier.init)) { await render() }
    .onAppear { spin = model.transform?.turn.quarterTurns ?? 0 }
    .onChange(of: model.transform?.turn) { old, new in
      guard let old, let new else { return }
      // The shorter way round, so the photo turns the way the button says. A mirror changes how the same way is written
      // down, so it does not spin.
      var delta = (new.quarterTurns - old.quarterTurns + 4) % 4
      if delta == 3 { delta = -1 }
      if old.mirrored == new.mirrored { withAnimation(policy.move(Motion.photo)) { spin += delta } } else { spin += delta }
    }
  }

  /// The turned photo's box, as large as fits.
  private func fit(_ draft: TransformDraft, in size: CGSize) -> CGRect {
    let aspect = draft.shownAspect
    var w = size.width, h = w / aspect
    if h > size.height {
      h = size.height
      w = h * aspect
    }
    return CGRect(x: (size.width - w) / 2, y: (size.height - h) / 2, width: w, height: h)
  }

  @ViewBuilder private func picture(_ draft: TransformDraft, _ box: CGRect) -> some View {
    // Unturned it lies with its own sides; turning makes it fill the box.
    let sideways = draft.turn.isSideways
    let w = sideways ? box.height : box.width, h = sideways ? box.width : box.height
    Group {
      if let shown {
        Image(decorative: shown, scale: 1).resizable()
      } else {
        Color(white: 0.12)
      }
    }
    .frame(width: w, height: h)
    .scaleEffect(x: draft.turn.mirrored ? -1 : 1, y: 1)
    .rotationEffect(.degrees(Double(spin) * 90))
    .position(x: box.midX, y: box.midY)
    .accessibilityHidden(true)
  }

  private func render() async {
    guard let source = model.picture else { return }
    let adjust = model.adjust
    let made = await Task.detached(priority: .userInitiated) { Self.preview.image(source, adjust) }.value ?? source
    // A slower one for an earlier value never replaces a later one.
    if model.adjust == adjust { shown = made }
  }
}

/// The crop on the turned photo: dimmed outside, thirds while dragging, corner and edge handles. With a shape chosen only the
/// corners resize. VoiceOver moves each handle in steps.
private struct CropOverlay: View {
  @Bindable var model: EditorModel
  let draft: TransformDraft
  let box: CGRect
  @Binding var dragging: Bool
  /// Off in the colour tool: only what is kept shows.
  let editing: Bool
  @State private var last: CGSize = .zero
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  private var rect: CGRect {
    let c = draft.shownCrop
    return CGRect(x: box.minX + c.x * box.width, y: box.minY + c.y * box.height, width: c.width * box.width, height: c.height * box.height)
  }

  var body: some View {
    ZStack {
      Path { p in
        p.addRect(box.insetBy(dx: -2, dy: -2))
        p.addRect(rect)
      }
      .fill(Color.black.opacity(editing ? 0.55 : 1), style: FillStyle(eoFill: true))
      .animation(policy.fade(), value: editing)
      .allowsHitTesting(false)
      if editing {
        Rectangle().strokeBorder(Color.white, lineWidth: 1.5).frame(width: rect.width, height: rect.height)
          .position(x: rect.midX, y: rect.midY)
          .overlay { if dragging { thirds } }
          .contentShape(Rectangle())
          .gesture(drag { dx, dy in model.transform?.move(by: dx, dy) })
          .accessibilityHidden(true)
        ForEach(handles, id: \.self) { handle(_: $0) }
      }
    }
    .disabled(model.tools[.transform] != .available)
  }

  private var handles: [TransformDraft.Handle] {
    draft.lockedAspect == nil ? TransformDraft.Handle.corners + TransformDraft.Handle.edges : TransformDraft.Handle.corners
  }

  private var thirds: some View {
    Path { p in
      for i in 1...2 {
        let x = rect.minX + rect.width * Double(i) / 3, y = rect.minY + rect.height * Double(i) / 3
        p.move(to: CGPoint(x: x, y: rect.minY))
        p.addLine(to: CGPoint(x: x, y: rect.maxY))
        p.move(to: CGPoint(x: rect.minX, y: y))
        p.addLine(to: CGPoint(x: rect.maxX, y: y))
      }
    }
    .stroke(Color.white.opacity(0.5), lineWidth: 0.5)
    .allowsHitTesting(false)
  }

  private func point(_ h: TransformDraft.Handle) -> CGPoint {
    CGPoint(x: h.x < 0 ? rect.minX : h.x > 0 ? rect.maxX : rect.midX, y: h.y < 0 ? rect.minY : h.y > 0 ? rect.maxY : rect.midY)
  }

  private func handle(_ h: TransformDraft.Handle) -> some View {
    let at = point(h)
    return Group {
      if h.isCorner {
        Path { p in
          let l = 18.0, sx = Double(-h.x), sy = Double(-h.y)
          p.move(to: CGPoint(x: 22 + sx * l, y: 22))
          p.addLine(to: CGPoint(x: 22, y: 22))
          p.addLine(to: CGPoint(x: 22, y: 22 + sy * l))
        }
        .stroke(Color.white, style: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round))
      } else {
        Capsule().fill(Color.white).frame(width: h.x == 0 ? 28 : 4, height: h.y == 0 ? 28 : 4)
      }
    }
    .frame(width: 44, height: 44)
    .contentShape(Rectangle())
    .position(at)
    .gesture(drag { dx, dy in model.transform?.drag(h, by: dx, dy) })
    .accessibilityElement()
    .accessibilityLabel(label(h))
    .accessibilityAdjustableAction { direction in
      // Outwards grows the crop, inwards shrinks it, by a fiftieth of the photo.
      let step = (direction == .increment ? 1.0 : -1.0) * 0.02
      model.transform?.drag(h, by: Double(h.x) * step, Double(h.y) * step)
    }
    .accessibilityIdentifier("crop-\(h.x)-\(h.y)")
  }

  private func label(_ h: TransformDraft.Handle) -> String {
    if h.isCorner {
      let corner = (h.y < 0 ? "top" : "bottom") + "_" + (h.x < 0 ? "left" : "right")
      return tr(S.editor_handle_corner, ["corner": .text(corner)])
    }
    let edge = h.y < 0 ? "top" : h.y > 0 ? "bottom" : h.x < 0 ? "left" : "right"
    return tr(S.editor_handle_edge, ["edge": .text(edge)])
  }

  /// A finger's moves, in units of the photo's sides.
  private func drag(_ moved: @escaping (Double, Double) -> Void) -> some Gesture {
    DragGesture(minimumDistance: 0)
      .onChanged { g in
        if !dragging { model.services.feel(.dragStart) }
        dragging = true
        let dx = (g.translation.width - last.width) / max(box.width, 1)
        let dy = (g.translation.height - last.height) / max(box.height, 1)
        last = g.translation
        moved(dx, dy)
      }
      .onEnded { _ in
        last = .zero
        dragging = false
      }
  }
}
#endif
