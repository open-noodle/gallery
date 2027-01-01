#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI

extension MarkupTool {
  var title: StringKey {
    switch self {
    case .pen: S.editor_markup_pen
    case .highlighter: S.editor_markup_highlighter
    case .pencil: S.editor_markup_pencil
    case .eraser: S.editor_markup_eraser
    case .select: S.editor_markup_select
    }
  }

  var symbol: String {
    switch self {
    case .pen: "pencil.tip"
    case .highlighter: "highlighter"
    case .pencil: "pencil"
    case .eraser: "eraser"
    case .select: "hand.point.up.left"
    }
  }
}

extension MarkupKind {
  var title: StringKey {
    switch self {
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

  var symbol: String {
    switch self {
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
}

extension MarkupColor {
  var title: StringKey {
    switch self {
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
}

extension MarkupFont {
  var title: StringKey {
    switch self {
    case .plain: S.editor_markup_font_plain
    case .round: S.editor_markup_font_round
    case .serif: S.editor_markup_font_serif
    case .hand: S.editor_markup_font_hand
    case .typed: S.editor_markup_font_typed
    }
  }
}

extension Color {
  init(hex: String) {
    let c = MarkupColor.parts(hex)
    self.init(.sRGB, red: c.red / 255, green: c.green / 255, blue: c.blue / 255)
  }

  /// `#rrggbb`. A colour from outside sRGB is the nearest in it.
  var markupHex: String {
    let c = resolve(in: EnvironmentValues())
    func byte(_ value: Float) -> String {
      let n = Int((min(max(value, 0), 1) * 255).rounded())
      return (n < 16 ? "0" : "") + String(n, radix: 16)
    }
    return "#" + byte(c.red) + byte(c.green) + byte(c.blue)
  }
}
#endif
