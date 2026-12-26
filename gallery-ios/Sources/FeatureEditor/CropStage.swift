#if canImport(UIKit)
import CoreGraphics
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIEditing
import UIMotion

/// The photo as it will be: straightened, turned, mirrored and in its new colours, drawn here from the unedited original, with
/// the crop on top. A photo is never mirrored for right to left; its handles stay where they are on it.
struct CropStage: View {
  @Bindable var model: EditorModel
  @State private var shown: Shown?
  /// Quarter turns as they were turned, so a turn from 270 to 0 goes on clockwise instead of back.
  @State private var spin = 0
  @State private var dragging = false
  @Environment(\.motionPolicy) private var policy
  @State private var preview = AdjustPreview()
  /// The same on a smaller copy: a blur takes too long to follow a finger at full size.
  @State private var draft = AdjustPreview()
  /// The portrait last drawn at full size, which a change of colour does not draw again.
  @State private var drawn: (portrait: Portrait, degrees: Double)?
  /// What the lenses bend and the magnifiers show, for the picture and the marks it was made of.
  @State private var magnified: (image: CGImage, of: Magnified)?

  private struct Shown {
    let image: CGImage
    /// Already straightened by this much; the rest is turned on screen.
    let straightened: Double
  }

  /// What the drawn picture depends on. Without a vignette the photo is straightened on screen, which keeps up with a finger.
  private struct Look: Equatable {
    var adjust: ImageAdjust
    var region = UnitRect.whole
    var picture: ObjectIdentifier?
    var hasDepth = false
    var showsDepth = false
  }

  private struct Magnified: Equatable {
    var picture: ObjectIdentifier?
    var bends: [LensBend]
    var loupes: [Loupe]
  }

  private var magnifiers: Magnified {
    let marks = model.showsDepth ? [] : model.markup.marks, width = Double(model.picture?.width ?? 1), height = Double(model.picture?.height ?? 1)
    return Magnified(
      picture: shown.map { ObjectIdentifier($0.image) }, bends: MarkupDrawing.bends(marks, width: width, height: height),
      loupes: MarkupDrawing.loupes(marks, width: width, height: height))
  }

  private var look: Look {
    var adjust = model.adjust
    let picture = model.picture.map(ObjectIdentifier.init), hasDepth = model.depthMap != nil
    if hasDepth, model.showsDepth {
      return Look(adjust: ImageAdjust(straighten: adjust.straighten), picture: picture, hasDepth: true, showsDepth: true)
    }
    // A portrait is worked out on the straightened photo, as on the server.
    if adjust[.vignette] == 0, !(hasDepth && adjust.portrait.isActive) {
      adjust.straighten = 0
      return Look(adjust: adjust, picture: picture, hasDepth: hasDepth)
    }
    return Look(adjust: adjust, region: adjust[.vignette] == 0 ? .whole : model.crop, picture: picture, hasDepth: hasDepth)
  }

  var body: some View {
    GeometryReader { geo in
      if let draft = model.transform ?? model.transformBase ?? model.picture.map({ TransformDraft(size: PixelSize(width: $0.width, height: $0.height)) }) {
        let box = fit(draft, in: geo.size)
        ZStack {
          picture(draft, box)
          CropOverlay(model: model, draft: draft, box: box, dragging: $dragging, editing: model.tool == .transform)
          if model.tool == .portrait { PortraitTap(model: model, box: box) }
        }
        .frame(width: geo.size.width, height: geo.size.height)
      }
    }
    .environment(\.layoutDirection, .leftToRight)
    .padding(16)
    .task(id: look) { await render(look) }
    .task(id: magnifiers) { await magnify(magnifiers) }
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
        let degrees = model.adjust.straighten - shown.straightened
        Image(decorative: bent ?? shown.image, scale: 1).resizable()
          .scaleEffect(degrees == 0 ? 1 : Straighten.zoom(width: w, height: h, degrees: degrees))
          .rotationEffect(.degrees(degrees))
          .colorMultiply(kept)
      } else {
        Color(white: 0.12)
      }
    }
    .frame(width: w, height: h)
    .clipped()
    .scaleEffect(x: draft.turn.mirrored ? -1 : 1, y: 1)
    .accessibilityHidden(true)
    .overlay { if !model.markup.marks.isEmpty, !(model.showsDepth && model.depthMap != nil) { MarkupLayers(marks: model.markup.marks, canvas: model.markupCanvas(w, h)) } }
    // The highlighter darkens the photo, not what is behind it.
    .compositingGroup()
    .overlay { if model.tool == .markup || model.tool == .lenses { MarkupPad(model.drawing, model.markupCanvas(w, h)).disabled(model.tools[model.tool] != .available) } }
    .rotationEffect(.degrees(Double(spin) * 90))
    .position(x: box.midX, y: box.midY)
  }

  /// A face that is pulled at stays bent as it was until the next picture of it is there.
  private var bent: CGImage? {
    let wanted = magnifiers
    guard let magnified, magnified.of == wanted || magnified.of.picture == wanted.picture && !wanted.bends.isEmpty else { return nil }
    return magnified.image
  }

  /// Taken out of the photo alone, not of what is drawn on it.
  private var kept: Color {
    func part(_ channel: ToneChannel) -> Double { model.missingTones.contains(channel) ? 0 : 1 }
    return Color(red: part(.red), green: part(.green), blue: part(.blue))
  }

  private func magnify(_ wanted: Magnified) async {
    guard !wanted.loupes.isEmpty || !wanted.bends.isEmpty, let shown else {
      magnified = nil
      return
    }
    guard let made = await preview.magnified(shown.image, wanted.bends, wanted.loupes, degrees: shown.straightened) else { return }
    // One that came late is still nearer to the finger than the one before.
    if Task.isCancelled, wanted.bends.isEmpty { return }
    magnified = (made, wanted)
  }

  private func render(_ look: Look) async {
    guard let source = model.picture else { return }
    let depth = model.depthMap, portrait = look.adjust.portrait, degrees = look.adjust.straighten
    if look.showsDepth, let depth {
      guard let made = await draft.depthPicture(model.draft ?? source, depth, straightened: degrees), !Task.isCancelled else { return }
      shown = Shown(image: made, straightened: degrees)
      return
    }
    if depth != nil, portrait.isActive {
      if let small = model.draft, drawn?.portrait != portrait || drawn?.degrees != degrees {
        guard let made = await draft.image(small, look.adjust, region: look.region, depth: depth), !Task.isCancelled else { return }
        shown = Shown(image: made, straightened: degrees)
        // At full size once the finger rests.
        try? await Task.sleep(for: .milliseconds(150))
        if Task.isCancelled { return }
      }
      guard let made = await preview.image(source, look.adjust, region: look.region, depth: depth), !Task.isCancelled else { return }
      shown = Shown(image: made, straightened: degrees)
      drawn = (portrait, degrees)
      return
    }
    // Nil when a later value came first: a slower picture never replaces a later one.
    guard let made = await preview.image(source, look.adjust, region: look.region), !Task.isCancelled else { return }
    shown = Shown(image: made, straightened: look.adjust.straighten)
  }
}

/// Lies over the photo in Portrait: a tap chooses what stays sharp. For VoiceOver the Focus slider does the same.
private struct PortraitTap: View {
  let model: EditorModel
  let box: CGRect
  @State private var isMarked = false
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    Color.clear.contentShape(Rectangle())
      .frame(width: box.width, height: box.height)
      .gesture(SpatialTapGesture().onEnded { tap in
        model.tap(UnitPoint2(x: tap.location.x / max(box.width, 1), y: tap.location.y / max(box.height, 1)))
      })
      .overlay {
        if let tapped = model.tapped {
          RoundedRectangle(cornerRadius: 4).strokeBorder(Color.yellow, lineWidth: 2).frame(width: 64, height: 64)
            .position(x: tapped.place.x * box.width, y: tapped.place.y * box.height)
            .opacity(isMarked ? 1 : 0)
            .allowsHitTesting(false)
        }
      }
      .position(x: box.midX, y: box.midY)
      .disabled(model.tools[.portrait] != .available)
      .accessibilityHidden(true)
      .task(id: model.tapped) {
        guard model.tapped != nil else { return }
        isMarked = true
        try? await Task.sleep(for: .seconds(1))
        if !Task.isCancelled { withAnimation(policy.fade()) { isMarked = false } }
      }
  }
}

/// The crop on the turned photo: dimmed outside, guide lines, corner and edge handles. With a shape chosen only the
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
          .overlay { guide }
          .contentShape(Rectangle())
          .gesture(drag { dx, dy in model.transform?.move(by: dx, dy) })
          .accessibilityHidden(true)
        ForEach(handles, id: \.self) { handle(_: $0) }
        if model.isDrawing {
          Color.clear.contentShape(Rectangle()).frame(width: box.width, height: box.height).position(x: box.midX, y: box.midY)
            .gesture(draw)
            .accessibilityHidden(true)
        }
      }
    }
    .disabled(model.tools[.transform] != .available)
  }

  private var handles: [TransformDraft.Handle] {
    draft.lockedAspect == nil ? TransformDraft.Handle.corners + TransformDraft.Handle.edges : TransformDraft.Handle.corners
  }

  private var guide: some View {
    let shown = model.guide.shown(isMoving: dragging, isStraightening: model.isStraightening)
    let path = guidePath(shown, turn: model.guide.turn, in: rect)
    return ZStack {
      // Seen on a white sky too.
      path.stroke(Color.black.opacity(0.4), lineWidth: 2)
      path.stroke(Color.white.opacity(0.7), lineWidth: 0.8)
    }
    .allowsHitTesting(false)
  }

  /// A box from where the finger went down to where it is. A tap is not a box.
  private var draw: some Gesture {
    DragGesture(minimumDistance: 8)
      .onChanged { g in
        if !dragging {
          model.services.feel(.dragStart)
          model.hold(true)
        }
        dragging = true
        model.transform?.draw(
          from: (g.startLocation.x / max(box.width, 1), g.startLocation.y / max(box.height, 1)),
          to: (g.location.x / max(box.width, 1), g.location.y / max(box.height, 1)),
          least: (50 / max(box.width, 1), 50 / max(box.height, 1)))
      }
      .onEnded { _ in
        dragging = false
        model.isDrawing = false
        model.hold(false)
      }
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
        if !dragging {
          model.services.feel(.dragStart)
          model.hold(true)
        }
        dragging = true
        let dx = (g.translation.width - last.width) / max(box.width, 1)
        let dy = (g.translation.height - last.height) / max(box.height, 1)
        last = g.translation
        moved(dx, dy)
      }
      .onEnded { _ in
        last = .zero
        dragging = false
        model.hold(false)
      }
  }
}

/// A guide laid over the crop; the ones that can lie four ways are mirrored for it.
func guidePath(_ guide: CropGuide, turn: Int, in rect: CGRect) -> Path {
  let turn = guide.canTurn ? turn : 0
  func at(_ p: CropGuide.Point) -> CGPoint {
    CGPoint(
      x: turn % 2 == 0 ? rect.minX + p.x : rect.maxX - p.x, y: turn < 2 ? rect.minY + p.y : rect.maxY - p.y)
  }
  return Path { path in
    var here = CropGuide.Point(0, 0), arcs = 0
    // How far a cubic's handles reach to draw a quarter of an ellipse.
    let k = 0.5523
    for step in guide.steps(width: rect.width, height: rect.height) {
      switch step {
      case let .move(p):
        path.move(to: at(p))
        here = p
      case let .line(p):
        path.addLine(to: at(p))
        here = p
      case let .arc(p):
        let corner = arcs % 2 == 0 ? CropGuide.Point(here.x, p.y) : CropGuide.Point(p.x, here.y)
        func toward(_ from: CropGuide.Point) -> CGPoint {
          at(CropGuide.Point(from.x + (corner.x - from.x) * k, from.y + (corner.y - from.y) * k))
        }
        path.addCurve(to: at(p), control1: toward(here), control2: toward(p))
        here = p
        arcs += 1
      case .close: path.closeSubpath()
      }
    }
  }
}
#endif
