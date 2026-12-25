#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The tools of Markup, after the one of iOS: pens, an eraser, Select and the ruler, and Add for everything else.
public struct MarkupControls: View {
  @Bindable var tools: MarkupTools
  @State private var typing: TextSelection?
  @FocusState private var isTyping: Bool
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  public init(_ tools: MarkupTools) { self.tools = tools }

  public var body: some View {
    let markup = tools.draft
    VStack(alignment: .leading, spacing: 12) {
      if markup.isSigning {
        SignaturePad(tools: tools)
      } else {
        HStack(spacing: 8) {
          step(S.undo, "arrow.uturn.backward", "undo", markup.canUndo) { tools.draft.undo() }
          step(S.redo, "arrow.uturn.forward", "redo", markup.canRedo) { tools.draft.redo() }
          Spacer()
          stickers
          add
        }
        kinds
        if let hint { Text(tr(hint)).font(.footnote).foregroundStyle(.secondary) }
        if let selected = markup.selected, selected.kind == .text, !selected.isSticker { text(selected) }
        if markup.selected != nil || markup.tool.kind != nil {
          // An emoji has its own colours.
          if markup.selected?.isSticker != true { colors }
          sliders
        }
        if let selected = markup.selected { change(selected) }
      }
    }
    .onDisappear { tools.draft.choose(tools.draft.tool.kind == nil ? .pen : tools.draft.tool) }
  }

  // MARK: Tools

  private var kinds: some View {
    HStack(spacing: 6) {
      ForEach(MarkupTool.allCases, id: \.self) { tool in
        button(name(tool), symbol(tool), "markup-\(tool.rawValue)", isOn: tools.draft.tool == tool) { tools.choose(tool) }
      }
      button(S.editor_markup_ruler, "ruler", "markup-ruler", isOn: tools.draft.isRuler) {
        tools.draft.toggleRuler()
        tools.feel(.toggle)
      }
    }
    .accessibilityElement(children: .contain)
    .accessibilityLabel(tr(S.editor_markup_tools))
  }

  private func button(_ title: StringKey, _ symbol: String, _ id: String, isOn: Bool, _ act: @escaping () -> Void) -> some View {
    Button(action: act) {
      Image(systemName: symbol).font(.title3).frame(maxWidth: .infinity, minHeight: 44)
        .background(isOn ? accent.color.opacity(0.35) : Color.primary.opacity(0.08), in: .rect(cornerRadius: 12))
        .overlay { RoundedRectangle(cornerRadius: 12).strokeBorder(isOn ? accent.color : .clear, lineWidth: 2) }
    }
    .buttonStyle(.plain)
    .accessibilityLabel(tr(title))
    .accessibilityAddTraits(isOn ? .isSelected : [])
    .accessibilityIdentifier(id)
  }

  private func step(_ title: StringKey, _ symbol: String, _ id: String, _ isPossible: Bool, _ act: @escaping () -> Void) -> some View {
    Button {
      act()
      tools.feel(.tick)
    } label: {
      Image(systemName: symbol).accessibilityLabel(tr(title))
    }
    .button(.secondary)
    .disabled(!isPossible)
    .accessibilityIdentifier("markup-\(id)")
  }

  private var stickers: some View {
    Button { tools.draft.isPickingSticker = true } label: { Image(systemName: "face.smiling").accessibilityLabel(tr(S.editor_markup_sticker)) }
      .button(.secondary)
      .accessibilityIdentifier("markup-stickers")
      .sheet(isPresented: $tools.draft.isPickingSticker) { StickerSheet(tools: tools) }
  }

  private var add: some View {
    Menu {
      ForEach(tools.added, id: \.self) { kind in
        Button(tr(name(kind)), systemImage: symbol(kind)) {
          tools.add(kind)
          if kind == .text { type() }
        }
        .accessibilityIdentifier("markup-add-\(kind.rawValue)")
      }
    } label: {
      Label(tr(S.add), systemImage: "plus")
    }
    .button(.secondary)
    .accessibilityIdentifier("markup-add")
  }

  private var hint: StringKey? {
    switch tools.draft.tool {
    case .eraser: S.editor_markup_hint_eraser
    case .select: tools.draft.selected == nil ? S.editor_markup_hint_select : nil
    default: tools.draft.isRuler ? S.editor_markup_hint_ruler : S.editor_markup_hint_draw
    }
  }

  // MARK: What they draw with

  private var colors: some View {
    let shown = tools.draft.shownColor
    return ScrollView(.horizontal, showsIndicators: false) {
      HStack(spacing: 10) {
        ForEach(MarkupColor.allCases, id: \.self) { color in
          Button {
            tools.draft.setColor(color.hex)
            tools.feel(.tick)
          } label: {
            Circle().fill(Color(hex: color.hex)).strokeBorder(Color.primary.opacity(0.4), lineWidth: 1).frame(width: 32, height: 32).padding(4)
              .overlay { Circle().strokeBorder(shown == color.hex ? accent.color : .clear, lineWidth: 2.5) }
          }
          .buttonStyle(.plain)
          .accessibilityLabel(tr(name(color)))
          .accessibilityAddTraits(shown == color.hex ? .isSelected : [])
          .accessibilityIdentifier("markup-color-\(color.rawValue)")
        }
        // Moving through the colours is one step back.
        ColorPicker(
          tr(S.editor_markup_any_color), selection: Binding { Color(hex: shown) } set: { tools.draft.setColor($0.markupHex) }, supportsOpacity: false
        )
        .labelsHidden()
        .accessibilityIdentifier("markup-color-any")
      }
      .padding(.horizontal, 2)
    }
  }

  @ViewBuilder private var sliders: some View {
    let isText = tools.draft.selected?.kind == .text
    slider(
      isText ? S.editor_markup_size : S.editor_markup_thickness, tools.draft.shownWidth, in: isText ? MarkupMark.textSizes : 1...60, id: "markup-width"
    ) { tools.draft.setWidth($0, isDone: $1) }
    slider(S.editor_markup_opacity, tools.draft.shownOpacity, in: 10...100, isPercent: true, id: "markup-opacity") {
      tools.draft.setOpacity($0, isDone: $1)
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
      ) { isMoving in if !isMoving { change(id == "markup-width" ? tools.draft.shownWidth : tools.draft.shownOpacity, true) } }
        .accessibilityLabel(tr(title))
        .accessibilityValue(number)
        .accessibilityIdentifier(id)
    }
  }

  // MARK: What is selected

  @ViewBuilder private func text(_ mark: MarkupMark) -> some View {
    TextField(
      tr(S.editor_markup_text), text: Binding { tools.draft.selected?.text ?? "" } set: { tools.draft.setText($0) }, selection: $typing,
      axis: .vertical
    )
    .lineLimit(1...3)
    .focused($isTyping)
    .padding(.horizontal, 12).padding(.vertical, 8)
    .background(Color.primary.opacity(0.1), in: .rect(cornerRadius: 12))
    .accessibilityIdentifier("markup-text")
    ScrollView(.horizontal, showsIndicators: false) {
      HStack(spacing: 8) {
        ForEach(MarkupFont.allCases, id: \.self) { font in
          let isOn = (mark.font ?? .plain) == font
          Button { tools.draft.setFont(font) } label: {
            Text(tr(name(font))).font(Font(MarkupDrawing.font(font, 16))).padding(.horizontal, 12).padding(.vertical, 7)
              .background(isOn ? accent.color.opacity(0.35) : Color.primary.opacity(0.08), in: .capsule)
          }
          .buttonStyle(.plain)
          .accessibilityAddTraits(isOn ? .isSelected : [])
          .accessibilityIdentifier("markup-font-\(font.rawValue)")
        }
      }
    }
  }

  /// All of the words are selected, so that the first letter takes their place.
  private func type() {
    guard let words = tools.draft.selected?.text else { return }
    isTyping = true
    typing = TextSelection(range: words.startIndex..<words.endIndex)
  }

  @ViewBuilder private func change(_ mark: MarkupMark) -> some View {
    if mark.kind.canBeFilled, !mark.isSticker {
      Toggle(tr(mark.kind == .text ? S.editor_markup_text_background : S.editor_markup_fill), isOn: Binding { mark.filled } set: { tools.draft.setFilled($0) })
        .accessibilityIdentifier("markup-filled")
    }
    HStack {
      Button(tr(S.delete), systemImage: "trash") {
        tools.draft.removeSelected()
        tools.feel(.tick)
      }
      .button(.secondary)
      .accessibilityIdentifier("markup-delete")
      Spacer()
      if mark.kind == .signature {
        Button(tr(S.editor_markup_new_signature), systemImage: "signature") { tools.draft.signAgain() }.button(.secondary)
      }
    }
  }

  // MARK: Names

  private func name(_ tool: MarkupTool) -> StringKey {
    switch tool {
    case .pen: S.editor_markup_pen
    case .highlighter: S.editor_markup_highlighter
    case .pencil: S.editor_markup_pencil
    case .eraser: S.editor_markup_eraser
    case .select: S.editor_markup_select
    }
  }

  private func symbol(_ tool: MarkupTool) -> String {
    switch tool {
    case .pen: "pencil.tip"
    case .highlighter: "highlighter"
    case .pencil: "pencil"
    case .eraser: "eraser"
    case .select: "hand.point.up.left"
    }
  }

  private func name(_ kind: MarkupKind) -> StringKey {
    switch kind {
    case .pen: S.editor_markup_pen
    case .highlighter: S.editor_markup_highlighter
    case .pencil: S.editor_markup_pencil
    case .line: S.editor_markup_line
    case .arrow: S.editor_markup_arrow
    case .box: S.editor_markup_box
    case .oval: S.editor_markup_oval
    case .star: S.editor_markup_star
    case .bubble: S.editor_markup_bubble
    case .text: S.editor_markup_text
    case .signature: S.editor_markup_signature
    case .magnifier: S.editor_markup_magnifier
    }
  }

  private func symbol(_ kind: MarkupKind) -> String {
    switch kind {
    case .pen: "pencil.tip"
    case .highlighter: "highlighter"
    case .pencil: "pencil"
    case .line: "line.diagonal"
    case .arrow: "arrow.up.right"
    case .box: "square"
    case .oval: "circle"
    case .star: "star"
    case .bubble: "bubble.left"
    case .text: "textformat"
    case .signature: "signature"
    case .magnifier: "plus.magnifyingglass"
    }
  }

  private func name(_ color: MarkupColor) -> StringKey {
    switch color {
    case .red: S.editor_markup_red
    case .orange: S.editor_markup_orange
    case .yellow: S.editor_markup_yellow
    case .green: S.editor_markup_green
    case .blue: S.editor_markup_blue
    case .purple: S.editor_markup_purple
    case .white: S.editor_markup_white
    case .black: S.editor_markup_black
    }
  }

  private func name(_ font: MarkupFont) -> StringKey {
    switch font {
    case .plain: S.editor_markup_font_plain
    case .round: S.editor_markup_font_round
    case .serif: S.editor_markup_font_serif
    case .hand: S.editor_markup_font_hand
    case .typed: S.editor_markup_font_typed
    }
  }
}

extension Color {
  fileprivate init(hex: String) {
    let c = MarkupColor.parts(hex)
    self.init(.sRGB, red: c.red / 255, green: c.green / 255, blue: c.blue / 255)
  }

  /// `#rrggbb`. A colour from outside sRGB is the nearest in it.
  fileprivate var markupHex: String {
    let c = resolve(in: EnvironmentValues())
    func byte(_ value: Float) -> String {
      let n = Int((min(max(value, 0), 1) * 255).rounded())
      return (n < 16 ? "0" : "") + String(n, radix: 16)
    }
    return "#" + byte(c.red) + byte(c.green) + byte(c.blue)
  }
}
#endif
