#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// What the selected drawing can be changed to, floating beside it on the photo as in iOS. It goes while the drawing is moved.
struct MarkupBar: View {
  let model: EditorModel
  /// Where the drawing is on the stage.
  let mark: CGRect
  let stage: CGSize
  @State private var size = CGSize.zero
  @State private var showsStroke = false
  /// Where it was when something opened from it: it stays there while the drawing grows.
  @State private var kept: CGPoint?
  @Environment(\.strings) private var tr

  /// Clear of the handles, which reach out of the drawing's corners.
  private static let gap = 14.0, edge = 8.0

  var body: some View {
    if let selected = model.markup.selected {
      HStack(spacing: 0) {
        ColorButton(model: model, id: "markup-bar-color", opened: keep)
        StrokeButton(model: model, isOpen: $showsStroke, id: "markup-bar-stroke").onChange(of: showsStroke) { keep(showsStroke) }
        if selected.kind == .text { fonts(selected) }
        if selected.kind.canBeFilled { fill(selected) }
        if selected.kind == .signature {
          button(S.editor_markup_new_signature, "signature", "markup-sign-again") { model.markup.signAgain() }
        }
        button(S.delete, "trash", "markup-delete") {
          model.markup.removeSelected()
          model.services.feel(.tick)
        }
      }
      .padding(.horizontal, 6)
      // Read on a white sky too.
      .glassEffect(.regular.tint(Color.black.opacity(0.6)), in: .capsule)
      .fixedSize()
      .onGeometryChange(for: CGSize.self) { $0.size } action: { size = $0 }
      .position(kept ?? place)
      .opacity(model.markup.isMoving || size == .zero ? 0 : 1)
      .allowsHitTesting(!model.markup.isMoving)
      .disabled(model.tools[.markup] != .available)
      .accessibilityElement(children: .contain)
      .accessibilityIdentifier("markup-bar")
    }
  }

  /// Above the drawing, under it when there is no room, and over it when there is none there either.
  private var place: CGPoint {
    let half = CGSize(width: size.width / 2, height: size.height / 2), above = mark.minY - Self.gap - half.height
    let below = mark.maxY + Self.gap + half.height, top = half.height + Self.edge, bottom = stage.height - half.height - Self.edge
    let left = half.width + Self.edge, right = max(stage.width - half.width - Self.edge, left)
    return CGPoint(x: min(max(mark.midX, left), right), y: above >= top ? min(above, bottom) : below <= bottom ? max(below, top) : top)
  }

  private func keep(_ isOpen: Bool) { kept = isOpen ? place : nil }

  private func fonts(_ mark: MarkupMark) -> some View {
    Menu {
      Picker(tr(S.editor_markup_font), selection: Binding { mark.font ?? .plain } set: { model.markup.setFont($0) }) {
        ForEach(MarkupFont.allCases, id: \.self) { font in
          Text(tr(font.title)).tag(font).accessibilityIdentifier("markup-font-\(font.rawValue)")
        }
      }
    } label: {
      icon("textformat")
    }
    .buttonStyle(.plain)
    .accessibilityLabel(tr(S.editor_markup_font))
    .accessibilityValue(tr((mark.font ?? .plain).title))
    .accessibilityIdentifier("markup-font")
  }

  private func fill(_ mark: MarkupMark) -> some View {
    let symbol = mark.kind == .text ? "a.square" : "square"
    return button(
      mark.kind == .text ? S.editor_markup_text_background : S.editor_markup_fill, mark.filled ? symbol + ".fill" : symbol, "markup-filled"
    ) {
      model.markup.setFilled(!mark.filled)
      model.services.feel(.tick)
    }
    .accessibilityAddTraits(mark.filled ? .isSelected : [])
  }

  private func button(_ title: StringKey, _ symbol: String, _ id: String, _ act: @escaping () -> Void) -> some View {
    Button(action: act) { icon(symbol) }.buttonStyle(.plain).accessibilityLabel(tr(title)).accessibilityIdentifier(id)
  }

  private func icon(_ symbol: String) -> some View {
    Image(systemName: symbol).font(.title3).frame(width: 44, height: 44).contentShape(Rectangle())
  }
}
#endif
