import CoreModel
import Foundation
import GalleryStrings
import UIEditing

extension ImageAdjust.Amount {
  var title: StringKey {
    switch self {
    case .exposure: S.editor_adjust_exposure
    case .contrast: S.editor_adjust_contrast
    case .saturation: S.editor_adjust_saturation
    case .highlights: S.editor_adjust_highlights
    case .shadows: S.editor_adjust_shadows
    case .warmth: S.editor_adjust_warmth
    case .tint: S.editor_adjust_tint
    case .vibrance: S.editor_adjust_vibrance
    case .fade: S.editor_adjust_fade
    case .vignette: S.editor_adjust_vignette
    }
  }
}

extension PortraitLight {
  var title: StringKey {
    switch self {
    case .natural: S.editor_portrait_natural
    case .studio: S.editor_portrait_studio
    case .contour: S.editor_portrait_contour
    case .stage: S.editor_portrait_stage
    case .stageMono: S.editor_portrait_stageMono
    case .highKey: S.editor_portrait_highKey
    }
  }
}

/// How a step is written in the History list: what it was, and how much of it.
struct StepWords: Equatable {
  var name: String
  var amount = ""

  /// Nil is the photo as it was opened.
  init(_ step: EditStep?, _ tr: Strings) {
    let locale = tr.locale.locale
    func signed(_ value: Double, digits: Int = 0) -> String {
      value.formatted(.number.precision(.fractionLength(digits)).sign(strategy: .always(includingZero: false)).locale(locale))
    }
    func percent(_ value: Double) -> String { (value / 100).formatted(.percent.precision(.fractionLength(0)).locale(locale)) }
    let title: StringKey
    switch step {
    case nil: title = S.editor_history_opened
    case .reset: title = S.reset
    case .auto: title = S.editor_auto
    case .original: title = S.editor_look_original
    case let .look(applied):
      title = Look?.some(applied.look).title
      amount = percent(applied.strength)
    case let .amount(of, value):
      title = of.title
      amount = signed(value)
    case .invert: title = S.editor_adjust_invert
    case let .straighten(degrees):
      title = S.editor_adjust_straighten
      amount = signed(degrees, digits: 1) + "°"
    case let .rotate(clockwise): title = clockwise ? S.editor_rotate_right : S.editor_rotate_left
    case let .flip(axis): title = axis == .horizontal ? S.editor_flip_horizontal : S.editor_flip_vertical
    case let .crop(ratio):
      title = S.crop
      amount = ratio.parts.map { "\($0.0):\($0.1)" } ?? ""
    case .trim: title = S.editor_trim
    case let .mark(kind): title = kind.title
    case .sticker: title = S.editor_markup_sticker
    case .markChanged: title = S.editor_markup_changed
    case .markErased: title = S.editor_markup_erased
    case let .light(light):
      title = S.editor_adjust_light
      amount = tr(light.title)
    case let .lightStrength(value):
      title = S.editor_adjust_light
      amount = percent(value)
    case let .blur(value):
      title = S.editor_adjust_blur
      amount = value == 0 ? "0" : Portrait.aperture(value)
    case let .backdrop(value):
      title = S.editor_adjust_backdrop
      amount = signed(value)
    case let .focus(value):
      title = S.editor_adjust_focus
      amount = signed(value)
    }
    name = tr(title)
  }
}
