#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Layout, shape, background, spacing, corners and title.
struct CollageControls: View {
  let model: CollageModel
  let isNaming: FocusState<Bool>.Binding
  @Environment(\.self) private var surroundings
  /// The web's, in its order.
  private static let titleColors: [UInt32] = [0xFFFFFF, 0x18191C, 0xC2410C, 0xB91C1C, 0x1D4ED8, 0x15803D]
  @Environment(\.strings) private var tr

  var body: some View {
    let design = model.maker.design
    VStack(alignment: .leading, spacing: 22) {
      section(S.collage_layout) {
        ForEach(Array(Collage.Layout.allCases.enumerated()), id: \.element) { index, layout in
          chip(isOn: design.layout == layout, tr(S.collage_layout_number, ["number": .number(index + 1)]), "collage-layout-\(layout.rawValue)") {
            model.change { $0.setLayout(layout) }
          } label: {
            LayoutPicture(layout: layout, count: model.maker.chosen.count, page: design.page)
          }
        }
      }
      section(S.collage_shape) {
        ForEach(Collage.shapes, id: \.label) { shape in
          chip(isOn: design.ratio == shape.ratio, shape.label, "collage-shape-\(shape.label)") {
            model.change { $0.design.ratio = shape.ratio }
          } label: {
            VStack(spacing: 5) {
              RoundedRectangle(cornerRadius: 3).stroke(lineWidth: 2).aspectRatio(shape.ratio, contentMode: .fit).frame(width: 26, height: 26)
              Text(shape.label).font(.caption2.monospacedDigit())
            }
          }
        }
      }
      section(S.collage_background) {
        ForEach(Array(Collage.backgrounds.enumerated()), id: \.element) { index, background in
          swatch(
            background, isOn: design.background == background, tr(S.collage_background_number, ["number": .number(index + 1)]),
            "collage-background-\(index)"
          ) { model.change { $0.design.background = background } }
        }
        anyColor(design.background, isOn: !Collage.backgrounds.contains(design.background), "collage-background-any") { color in
          model.change { $0.design.background = color }
        }
      }
      slider(S.collage_spacing, 0...40, design.gap) { gap in model.change { $0.design.gap = gap } }
      slider(S.collage_corners, 0...80, design.corners) { corners in model.change { $0.design.corners = corners } }
      VStack(alignment: .leading, spacing: 8) {
        Text(tr(S.collage_title)).font(.headline).accessibilityHidden(true)
        TextField(tr(S.collage_title), text: Binding { design.title } set: { title in model.change { $0.design.title = String(title.prefix(80)) } })
          .submitLabel(.done).focused(isNaming)
          .padding(.horizontal, 14).padding(.vertical, 12)
          .background(.fill.tertiary, in: .rect(cornerRadius: 14))
          .accessibilityIdentifier("collage-title")
      }
      .padding(.horizontal, 18)
      if design.hasTitle { title(design) }
    }
  }

  @ViewBuilder private func title(_ design: CollageMaker.Design) -> some View {
    row {
      ForEach(Collage.TitlePlace.allCases, id: \.self) { place in
        word(tr(placeName(place)), .body, isOn: design.titlePlace == place, "collage-title-\(place.rawValue)") {
          model.change { $0.design.titlePlace = place }
        }
      }
    }
    slider(S.collage_title_size, Collage.titleSizes, design.titleSize) { size in model.change { $0.design.titleSize = size } }
    row {
      ForEach(CollageMaker.TitleFont.allCases, id: \.self) { font in
        word(tr(fontName(font)), Font(CollageDrawing.font(font, 17)), isOn: design.titleFont == font, "collage-font-\(font.rawValue)") {
          model.change { $0.design.titleFont = font }
        }
      }
    }
    section(S.collage_title_color) {
      word(tr(S.collage_color_auto), .body, isOn: design.titleColor == nil, "collage-color-auto") { model.change { $0.design.titleColor = nil } }
      ForEach(Array(Self.titleColors.enumerated()), id: \.element) { index, color in
        swatch(color, isOn: design.titleColor == color, tr(S.collage_color_number, ["number": .number(index + 1)]), "collage-color-\(index)") {
          model.change { $0.design.titleColor = color }
        }
      }
      anyColor(
        design.titleColor ?? CollageDrawing.ink(on: design.background), isOn: design.titleColor.map { !Self.titleColors.contains($0) } ?? false,
        "collage-color-any"
      ) { color in model.change { $0.design.titleColor = color } }
    }
  }

  private func placeName(_ place: Collage.TitlePlace) -> StringKey {
    switch place {
    case .below: S.collage_title_below
    case .above: S.collage_title_above
    case .free: S.collage_title_free
    }
  }

  private func fontName(_ font: CollageMaker.TitleFont) -> StringKey {
    switch font {
    case .plain: S.collage_font_plain
    case .serif: S.collage_font_serif
    case .hand: S.collage_font_hand
    case .typed: S.collage_font_typed
    }
  }

  private func row(@ViewBuilder _ content: () -> some View) -> some View {
    ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 10) { content() }.padding(.horizontal, 18) }
  }

  private func word(_ label: String, _ font: Font, isOn: Bool, _ id: String, action: @escaping () -> Void) -> some View {
    Button {
      Haptics.shared.play(.tick)
      action()
    } label: {
      Text(label).font(font).foregroundStyle(.primary).padding(.horizontal, 14).frame(minHeight: 44)
        .background(.fill.tertiary, in: .rect(cornerRadius: 12))
        .overlay { if isOn { RoundedRectangle(cornerRadius: 12).strokeBorder(.tint, lineWidth: 3) } }
    }
    .buttonStyle(PressStyle())
    .accessibilityAddTraits(isOn ? .isSelected : [])
    .accessibilityIdentifier(id)
  }

  private func swatch(_ color: UInt32, isOn: Bool, _ label: String, _ id: String, action: @escaping () -> Void) -> some View {
    Button {
      Haptics.shared.play(.tick)
      action()
    } label: {
      Circle().fill(Color(cgColor: CollageDrawing.color(color)))
        .overlay { Circle().strokeBorder(.separator) }
        .frame(width: 34, height: 34)
        .padding(5)
        .overlay { if isOn { Circle().strokeBorder(.tint, lineWidth: 3) } }
    }
    .buttonStyle(PressStyle())
    .accessibilityLabel(label)
    .accessibilityAddTraits(isOn ? .isSelected : [])
    .accessibilityIdentifier(id)
  }

  private func anyColor(_ color: UInt32, isOn: Bool, _ id: String, _ set: @escaping (UInt32) -> Void) -> some View {
    let picked = Binding { Color(cgColor: CollageDrawing.color(color)) } set: { (color: Color) in set(Self.rgb(color.resolve(in: surroundings))) }
    return ColorPicker(tr(S.collage_any_color), selection: picked, supportsOpacity: false).labelsHidden()
      .frame(width: 44, height: 44)
      .overlay { if isOn { Circle().strokeBorder(.tint, lineWidth: 3) } }
      .accessibilityIdentifier(id)
  }

  /// A color of a wider space than a file's is brought back into it.
  private static func rgb(_ color: Color.Resolved) -> UInt32 {
    [color.red, color.green, color.blue].reduce(0) { $0 << 8 | UInt32((min(1, max(0, $1)) * 255).rounded()) }
  }

  private func section(_ title: StringKey, @ViewBuilder _ content: () -> some View) -> some View {
    VStack(alignment: .leading, spacing: 8) {
      Text(tr(title)).font(.headline).padding(.horizontal, 18).accessibilityAddTraits(.isHeader)
      row(content)
    }
  }

  private func chip(
    isOn: Bool, _ label: String, _ id: String, action: @escaping () -> Void, @ViewBuilder label picture: () -> some View
  ) -> some View {
    Button {
      Haptics.shared.play(.tick)
      action()
    } label: {
      picture()
        .foregroundStyle(.primary)
        .frame(width: 62, height: 62)
        .background(.fill.tertiary, in: .rect(cornerRadius: 12))
        .overlay { if isOn { RoundedRectangle(cornerRadius: 12).strokeBorder(.tint, lineWidth: 3) } }
    }
    .buttonStyle(PressStyle())
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(label)
    .accessibilityAddTraits(isOn ? [.isButton, .isSelected] : .isButton)
    .accessibilityIdentifier(id)
  }

  private func slider(_ title: StringKey, _ range: ClosedRange<Double>, _ value: Double, _ set: @escaping (Double) -> Void) -> some View {
    VStack(alignment: .leading, spacing: 4) {
      Text(tr(title)).font(.headline).accessibilityHidden(true)
      Slider(value: Binding { value } set: { set($0) }, in: range) { Text(tr(title)) }
    }
    .padding(.horizontal, 18)
  }
}

private struct LayoutPicture: View {
  let layout: Collage.Layout, count: Int, page: Collage.Page

  var body: some View {
    // The layout alone: without the title's room and what was pulled.
    let frames = Collage.frames(layout, count: count, page: Collage.Page(ratio: page.ratio, gap: 30, hasTitle: false))
    return Canvas { context, size in
      let scale = size.width / Collage.pageWidth
      for frame in frames {
        var turned = context
        turned.translateBy(x: (frame.box.x + frame.box.width / 2) * scale, y: (frame.box.y + frame.box.height / 2) * scale)
        turned.rotate(by: .degrees(frame.turn))
        let box = CGRect(
          x: -frame.box.width * scale / 2, y: -frame.box.height * scale / 2, width: frame.box.width * scale, height: frame.box.height * scale)
        if let rim = frame.rim {
          var around = turned
          around.blendMode = .destinationOut
          around.fill(Path(ellipseIn: box.insetBy(dx: -rim * scale, dy: -rim * scale)), with: .color(.black))
        }
        if let outline = frame.outline {
          turned.fill(Corners(outline, of: frame.box).path(in: box), with: .foreground)
          continue
        }
        turned.fill(frame.isRound ? Path(ellipseIn: box) : Path(roundedRect: box, cornerRadius: 1.5), with: .foreground)
      }
    }
    .aspectRatio(page.ratio, contentMode: .fit)
    .frame(maxWidth: 46, maxHeight: 46)
    .opacity(0.7)
  }
}

/// Four corners in parts of a box.
struct Corners: Shape {
  let points: [CGPoint]

  init(_ outline: [Collage.Point], of box: Collage.Box) {
    points = outline.map { CGPoint(x: ($0.x - box.x) / box.width, y: ($0.y - box.y) / box.height) }
  }

  func path(in rect: CGRect) -> Path {
    var path = Path()
    path.addLines(points.map { CGPoint(x: rect.minX + $0.x * rect.width, y: rect.minY + $0.y * rect.height) })
    path.closeSubpath()
    return path
  }
}
#endif
