import CoreModel
import GalleryStrings

extension MarkupKind {
  public var title: StringKey {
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
    case .picture: S.editor_markup_picture
    case .lens: S.editor_markup_lens
    }
  }
}

extension Look? {
  /// None of them is the photo's own colours.
  public var title: StringKey {
    switch self {
    case nil: S.editor_look_original
    case .vivid: S.editor_look_vivid
    case .warm: S.editor_look_warm
    case .cool: S.editor_look_cool
    case .golden: S.editor_look_golden
    case .soft: S.editor_look_soft
    case .film: S.editor_look_film
    case .faded: S.editor_look_faded
    case .dramatic: S.editor_look_dramatic
    case .mono: S.editor_look_mono
    case .noir: S.editor_look_noir
    }
  }
}
