#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The tools of Markup, after the ones of iOS: pens, an eraser, Select and the ruler, one button for the color and one for how thick
/// and how clear it draws, and what can be put on the photo. What is selected is changed on the photo itself, in `MarkupBar`.
struct MarkupControls: View {
  let model: EditorModel
  @FocusState.Binding var isTyping: Bool
  /// How high the panel is.
  let room: Double
  @State private var typing: TextSelection?
  /// A text was just added; its field may not be on the screen yet.
  @State private var isNew = false
  @State private var showsStroke = false
  @State private var showsShapes = false
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent
  @Environment(\.dynamicTypeSize) private var letters

  var body: some View {
    let markup = model.markup
    VStack(alignment: .leading, spacing: 12) {
      if markup.isSigning {
        SignaturePad(model: model, height: min(max(room - 130, 100), 150))
      } else {
        if !isTyping { tools }
        // As high for every tool, so that nothing under it moves.
        HStack(spacing: 12) {
          if markup.selected?.kind == .text {
            text
            if isTyping {
              Button(tr(S.done)) { isTyping = false }.button(.secondary).accessibilityIdentifier("markup-text-done")
            }
          } else {
            if markup.tool.kind != nil {
              ColorButton(model: model, id: "markup-color")
              StrokeButton(model: model, isOpen: $showsStroke, id: "markup-stroke")
            }
            if !letters.isAccessibilitySize { says }
          }
        }
        .frame(minHeight: 48)
        if !isTyping { add }
        // In large letters it is long, and would push what can be added out of sight.
        if letters.isAccessibilitySize, !isTyping, markup.selected?.kind != .text { says }
      }
    }
    .disabled(model.tools[.markup] != .available)
    .onDisappear { model.markup.choose(model.markup.tool.kind == nil ? .pen : model.markup.tool) }
  }

  // MARK: Tools

  private var tools: some View {
    HStack(spacing: 6) {
      ForEach(MarkupTool.allCases, id: \.self) { tool in
        button(tool.title, tool.symbol, "markup-\(tool.rawValue)", isOn: model.markup.tool == tool) {
          // Once more, a pen says how thick it is, as in iOS.
          if tool.kind != nil, model.markup.tool == tool { showsStroke = true } else { model.choose(tool) }
        }
      }
      button(S.editor_markup_ruler, "ruler", "markup-ruler", isOn: model.markup.isRuler) {
        model.markup.toggleRuler()
        model.services.feel(.toggle)
      }
    }
    .accessibilityElement(children: .contain)
    .accessibilityLabel(tr(S.editor_markup_tools))
  }

  private func button(_ title: StringKey, _ symbol: String, _ id: String, isOn: Bool, _ act: @escaping () -> Void) -> some View {
    Button(action: act) {
      Image(systemName: symbol).font(.title3).frame(maxWidth: .infinity, minHeight: 44)
        .background(isOn ? accent.color.opacity(0.35) : Color.white.opacity(0.08), in: .rect(cornerRadius: 12))
        .overlay { RoundedRectangle(cornerRadius: 12).strokeBorder(isOn ? accent.color : .clear, lineWidth: 2) }
    }
    .buttonStyle(.plain)
    .accessibilityLabel(tr(title))
    .accessibilityAddTraits(isOn ? .isSelected : [])
    .accessibilityIdentifier(id)
  }

  private var says: some View {
    Text(tr(hint)).font(.footnote).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
  }

  private var hint: StringKey {
    switch model.markup.tool {
    case .eraser: S.editor_markup_hint_eraser
    case .select: S.editor_markup_hint_select
    default: model.markup.isRuler ? S.editor_markup_hint_ruler : S.editor_markup_hint_draw
    }
  }

  // MARK: What can be added

  private var add: some View {
    HStack(spacing: 8) {
      thing(S.editor_markup_text, "textformat", "markup-add-text") {
        model.add(.text)
        isNew = true
      }
      thing(S.editor_markup_shapes, "square.on.circle", "markup-shapes") { showsShapes = true }
        .popover(isPresented: $showsShapes) { shapes }
      thing(S.editor_markup_signature, "signature", "markup-add-signature") { model.add(.signature) }
    }
  }

  private func thing(_ title: StringKey, _ symbol: String, _ id: String, _ act: @escaping () -> Void) -> some View {
    Button(action: act) {
      VStack(spacing: 3) {
        Image(systemName: symbol).font(.title3).frame(height: 24)
        Text(tr(title)).font(.caption.weight(.medium)).lineLimit(1).minimumScaleFactor(0.7)
      }
      .padding(.horizontal, 6)
      .frame(maxWidth: .infinity, minHeight: 54)
      .background(Color.white.opacity(0.08), in: .rect(cornerRadius: 12))
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .ignore)
    .accessibilityAddTraits(.isButton)
    .accessibilityLabel(tr(title))
    .accessibilityAction { act() }
    .accessibilityIdentifier(id)
  }

  private static let shapes: [MarkupKind] = [.box, .oval, .star, .bubble, .arrow, .line, .magnifier]

  private var shapes: some View {
    LazyVGrid(columns: Array(repeating: GridItem(.fixed(60), spacing: 8), count: 4), spacing: 8) {
      ForEach(Self.shapes, id: \.self) { kind in
        Button {
          showsShapes = false
          model.add(kind)
        } label: {
          Image(systemName: kind.symbol).font(.title).frame(width: 60, height: 56).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tr(kind.title))
        .accessibilityIdentifier("markup-add-\(kind.rawValue)")
      }
    }
    .padding(16)
    .markupPopover()
  }

  // MARK: Typing

  private var text: some View {
    TextField(
      tr(S.editor_markup_text), text: Binding { model.markup.selected?.text ?? "" } set: { model.markup.setText($0) }, selection: $typing,
      axis: .vertical
    )
    .lineLimit(1...3)
    .focused($isTyping)
    .onAppear { start() }
    // The field of another text is there already and does not appear again.
    .onChange(of: isNew) { start() }
    // Not before: getting the focus puts the cursor somewhere itself.
    .onChange(of: isTyping) {
      start()
      // The system keeps the field in mind otherwise, and brings the keyboard back with the next menu.
      if !isTyping { UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil) }
    }
    .padding(.horizontal, 12).padding(.vertical, 8)
    .frame(minHeight: 44)
    .background(Color.white.opacity(0.1), in: .rect(cornerRadius: 12))
    .accessibilityIdentifier("markup-text")
  }

  /// Typing in a new text: all of its words are selected, so that the first letter takes their place.
  private func start() {
    guard isNew else { return }
    guard isTyping else {
      isTyping = true
      return
    }
    isNew = false
    guard let words = model.markup.selected?.text else { return }
    typing = TextSelection(range: words.startIndex..<words.endIndex)
  }
}

extension View {
  /// Small and beside its button, also on a phone, and as dark as the rest of the editor.
  fileprivate func markupPopover() -> some View {
    presentationCompactAdaptation(.popover).environment(\.colorScheme, .dark).preferredColorScheme(.dark).presentationBackground(.thickMaterial)
  }
}

// MARK: Colors and lines

/// Shows the color, of what is selected or of the tool, and opens the others.
struct ColorButton: View {
  let model: EditorModel
  let id: String
  var opened: (Bool) -> Void = { _ in }
  @State private var isOpen = false
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    let shown = model.markup.shownColor, known = MarkupColor.allCases.first { $0.hex == shown }
    Button { isOpen = true } label: {
      Circle().fill(Color(hex: shown)).strokeBorder(Color.white, lineWidth: 2).frame(width: 28, height: 28).frame(width: 44, height: 44)
        .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .accessibilityLabel(tr(S.color))
    .accessibilityValue(known.map { tr($0.title) } ?? shown)
    .accessibilityIdentifier(id)
    .onChange(of: isOpen) { opened(isOpen) }
    .popover(isPresented: $isOpen) {
      LazyVGrid(columns: Array(repeating: GridItem(.fixed(44), spacing: 6), count: 5), spacing: 6) {
        ForEach(MarkupColor.allCases, id: \.self) { color in
          Button {
            model.markup.setColor(color.hex)
            model.services.feel(.tick)
            isOpen = false
          } label: {
            Circle().fill(Color(hex: color.hex)).strokeBorder(Color.white.opacity(0.4), lineWidth: 1).frame(width: 32, height: 32).padding(4)
              .overlay { Circle().strokeBorder(shown == color.hex ? accent.color : .clear, lineWidth: 2.5) }
              .frame(width: 44, height: 44)
              .contentShape(Rectangle())
          }
          .buttonStyle(.plain)
          .accessibilityLabel(tr(color.title))
          .accessibilityAddTraits(shown == color.hex ? .isSelected : [])
          .accessibilityIdentifier("markup-color-\(color.rawValue)")
        }
        // Moving through the colors is one step back.
        ColorPicker(
          tr(S.editor_markup_any_color), selection: Binding { Color(hex: shown) } set: { model.markup.setColor($0.markupHex) }, supportsOpacity: false
        )
        .labelsHidden()
        .frame(width: 44, height: 44)
        .accessibilityIdentifier("markup-color-any")
      }
      .padding(14)
      .markupPopover()
    }
  }
}

/// Opens how thick, or how large, and how clear it is.
struct StrokeButton: View {
  let model: EditorModel
  @Binding var isOpen: Bool
  let id: String
  @Environment(\.strings) private var tr

  private var isText: Bool { model.markup.selected?.kind == .text }

  var body: some View {
    Button { isOpen = true } label: {
      Image(systemName: isText ? "textformat.size" : "lineweight").font(.title3).frame(width: 44, height: 44).contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .accessibilityLabel(tr(isText ? S.editor_markup_size_opacity : S.editor_markup_thickness_opacity))
    .accessibilityIdentifier(id)
    .popover(isPresented: $isOpen) {
      VStack(spacing: 14) {
        slider(
          isText ? S.editor_markup_size : S.editor_markup_thickness, model.markup.shownWidth, in: isText ? 15...250 : 1...60, id: "markup-width"
        ) { model.markup.setWidth($0, isDone: $1) }
        slider(S.editor_markup_opacity, model.markup.shownOpacity, in: 10...100, isPercent: true, id: "markup-opacity") {
          model.markup.setOpacity($0, isDone: $1)
        }
      }
      .padding(18)
      .frame(width: 300)
      .markupPopover()
    }
  }

  private func slider(
    _ title: StringKey, _ value: Double, in range: ClosedRange<Double>, isPercent: Bool = false, id: String,
    _ change: @escaping (Double, Bool) -> Void
  ) -> some View {
    let number = isPercent
      ? (value / 100).formatted(.percent.precision(.fractionLength(0)).locale(tr.locale.locale)) : Int(value).formatted(.number.locale(tr.locale.locale))
    return VStack(alignment: .leading, spacing: 2) {
      HStack {
        Text(tr(title))
        Spacer()
        Text(number).monospacedDigit().foregroundStyle(.secondary)
      }
      Slider(
        value: Binding { min(max(value, range.lowerBound), range.upperBound) } set: { if $0.rounded() != value { change($0.rounded(), false) } },
        in: range, step: 1
      ) { isMoving in if !isMoving { change(id == "markup-width" ? model.markup.shownWidth : model.markup.shownOpacity, true) } }
        .accessibilityLabel(tr(title))
        .accessibilityValue(number)
        .accessibilityIdentifier(id)
    }
  }
}
#endif
