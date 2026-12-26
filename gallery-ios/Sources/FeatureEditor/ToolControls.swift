#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Rotate and mirror, and the crop's shapes, as Flutter lays them out.
struct CropControls: View {
  @Bindable var model: EditorModel
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy
  @Environment(\.accent) private var accent
  /// Every button the same size: each took its symbol's, and the mirror ones are wider than the turning ones.
  @ScaledMetric(relativeTo: .title3) private var side: CGFloat = 28

  var body: some View {
    let on = model.tools[.transform] == .available
    VStack(spacing: 12) {
      HStack(spacing: 8) {
        icon(S.editor_rotate_left, "rotate.left", "rotate-left") { model.transform?.rotate(clockwise: false) }
        icon(S.editor_rotate_right, "rotate.right", "rotate-right") { model.transform?.rotate(clockwise: true) }
        Spacer()
        icon(S.editor_flip_horizontal, "arrow.left.and.right.righttriangle.left.righttriangle.right", "flip-h") {
          model.transform?.flip(.horizontal)
        }
        icon(S.editor_flip_vertical, "arrow.up.and.down.righttriangle.up.righttriangle.down", "flip-v") {
          model.transform?.flip(.vertical)
        }
      }
      ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: 8) {
          ForEach(CropRatio.allCases, id: \.self) { ratio in chip(ratio) }
        }
      }
      if model.support.straighten { straighten }
      HStack {
        Button(tr(S.editor_draw_box), systemImage: "rectangle.dashed") {
          model.isDrawing.toggle()
          model.services.feel(.tick)
        }
        .button(model.isDrawing ? .main : .secondary)
        .accessibilityAddTraits(model.isDrawing ? .isSelected : [])
        .accessibilityIdentifier("editor-draw-box")
        Spacer()
        guides
      }
      if model.isDrawing { hint(S.editor_draw_box_hint) }
    }
    .disabled(!on)
  }

  @ViewBuilder private var straighten: some View {
    @Bindable var model = model
    VStack(alignment: .leading, spacing: 2) {
      HStack {
        Text(tr(S.editor_adjust_straighten))
        Spacer()
        Text(model.shownDegrees.formatted(.number.precision(.fractionLength(1)).locale(tr.locale.locale)) + "°")
          .monospacedDigit().foregroundStyle(.secondary)
      }
      Slider(value: $model.shownDegrees, in: ImageAdjust.straightenRange, step: 0.1) { model.isStraightening = $0 }
        .accessibilityLabel(tr(S.editor_adjust_straighten))
        .accessibilityIdentifier("adjust-straighten")
    }
    .contentShape(Rectangle())
    .onTapGesture(count: 2) { model.shownDegrees = 0 }
    HStack {
      Button(tr(S.editor_straighten_auto), systemImage: "level") { Task { await model.straightenAutomatically() } }
        .button(.secondary)
        .accessibilityIdentifier("editor-straighten-auto")
      Spacer()
    }
    if let said = model.straightened { hint(said == .already ? S.editor_straighten_already : S.editor_straighten_unclear) }
  }

  private var guides: some View {
    Menu {
      Picker(tr(S.editor_guides), selection: $model.guide.guide) {
        ForEach(CropGuide.allCases, id: \.self) { guide in Text(tr(name(guide))).tag(guide) }
      }
      if model.guide.guide.canTurn {
        Button(tr(S.editor_guide_turn), systemImage: "arrow.triangle.2.circlepath") {
          model.guide = CropGuideChoice(model.guide.guide, turn: model.guide.turn + 1)
        }
      }
    } label: {
      Label(tr(S.editor_guides), systemImage: "grid")
    }
    .button(.secondary)
    .accessibilityValue(tr(name(model.guide.guide)))
    .accessibilityIdentifier("editor-guides")
  }

  private func hint(_ text: StringKey) -> some View {
    Text(tr(text)).font(.footnote).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
  }

  private func name(_ guide: CropGuide) -> StringKey {
    switch guide {
    case .thirds: S.editor_guide_thirds
    case .golden: S.editor_guide_golden
    case .squares: S.editor_guide_squares
    case .center: S.editor_guide_center
    case .diagonal: S.editor_guide_diagonal
    case .triangle: S.editor_guide_triangle
    case .spiral: S.editor_guide_spiral
    case .none: S.editor_guide_none
    }
  }

  private func icon(_ title: StringKey, _ symbol: String, _ id: String, _ act: @escaping () -> Void) -> some View {
    Button {
      // The photo, its box and the crop move together.
      withAnimation(policy.move(Motion.photo)) { act() }
      model.services.feel(.tick)
    } label: {
      Image(systemName: symbol).font(.title3).frame(width: side, height: side).accessibilityLabel(tr(title))
    }
    .photoButton()
    .accessibilityIdentifier("editor-\(id)")
  }

  private func chip(_ ratio: CropRatio) -> some View {
    let chosen = model.transform?.ratio == ratio
    return Button {
      withAnimation(policy.move(Motion.snappy)) { model.transform?.choose(ratio) }
      model.services.feel(.tick)
    } label: {
      Text(name(ratio)).font(.subheadline.weight(chosen ? .semibold : .regular)).padding(.horizontal, 12).padding(.vertical, 6)
        .background(chosen ? accent.color.opacity(0.3) : Color.white.opacity(0.08), in: .capsule)
    }
    .buttonStyle(.plain)
    .accessibilityAddTraits(chosen ? .isSelected : [])
    .accessibilityIdentifier("ratio-\(name(ratio))")
  }

  private func name(_ ratio: CropRatio) -> String {
    switch ratio {
    case .free: tr(S.crop_aspect_ratio_free)
    case .original: tr(S.crop_aspect_ratio_original)
    default: ratio.parts.map { "\($0.0):\($0.1)" } ?? ""
    }
  }
}

/// Auto and the one-tap looks, each shown on the photo itself.
struct LooksControls: View {
  @Bindable var model: EditorModel
  @State private var pictures: [Look?: CGImage] = [:]
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(spacing: 12) {
      ScrollView(.horizontal, showsIndicators: false) {
        HStack(alignment: .top, spacing: 10) {
          button(nil)
          ForEach(Look.allCases, id: \.self) { button($0) }
        }
        .padding(2)
      }
      if let look = model.look {
        VStack(alignment: .leading, spacing: 2) {
          HStack {
            Text(tr(S.editor_strength))
            Spacer()
            Text((model.lookStrength / 100).formatted(.percent.precision(.fractionLength(0)).locale(tr.locale.locale)))
              .monospacedDigit().foregroundStyle(.secondary)
          }
          Slider(value: Binding { model.lookStrength } set: { model.choose(look, strength: $0) }, in: 10...100, step: 1)
            .accessibilityLabel(tr(S.editor_strength))
            .accessibilityIdentifier("look-strength")
        }
      }
      HStack {
        AutoButton(model: model)
        Spacer()
      }
    }
    .disabled(model.tools[.looks] != .available)
    .task(id: model.adjust.invert) { pictures = await model.lookPictures() }
  }

  private func button(_ look: Look?) -> some View {
    let chosen = look == nil ? model.look == nil && model.isOriginal : model.look == look
    return PictureTile(picture: pictures[look], title: tr(name(look)), isChosen: chosen, id: "look-\(look?.rawValue ?? "original")") {
      model.choose(look)
      model.services.feel(.tick)
    }
  }

  private func name(_ look: Look?) -> StringKey {
    switch look {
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

/// A choice shown on a small picture of the photo.
struct PictureTile: View {
  let picture: CGImage?
  let title: String
  let isChosen: Bool
  let id: String
  let choose: () -> Void
  @ScaledMetric(relativeTo: .caption) private var side: CGFloat = 68
  @Environment(\.accent) private var accent

  var body: some View {
    Button(action: choose) {
      VStack(spacing: 4) {
        Group {
          if let picture {
            Image(decorative: picture, scale: 1).resizable().scaledToFill()
          } else {
            Color.white.opacity(0.08)
          }
        }
        .frame(width: side, height: side)
        .clipShape(.rect(cornerRadius: 12))
        .overlay { RoundedRectangle(cornerRadius: 12).strokeBorder(isChosen ? accent.color : .clear, lineWidth: 2.5) }
        Text(title).font(.caption.weight(isChosen ? .semibold : .regular)).lineLimit(1)
      }
      .frame(minWidth: side)
    }
    .buttonStyle(.plain)
    .accessibilityAddTraits(isChosen ? .isSelected : [])
    .accessibilityIdentifier(id)
  }
}

private struct AutoButton: View {
  let model: EditorModel
  @Environment(\.strings) private var tr

  var body: some View {
    Button(tr(S.editor_auto), systemImage: "wand.and.stars") { model.applyAuto() }
      .button(.secondary)
      .accessibilityIdentifier("editor-auto")
  }
}

/// The colour sliders and invert, previewed at once (the web's Everything panel). An older server knows only the first three.
struct AdjustControls: View {
  @Bindable var model: EditorModel
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(spacing: 10) {
      if model.support.looks {
        HStack {
          AutoButton(model: model)
          Spacer()
        }
        group(S.editor_light, [.exposure, .contrast, .highlights, .shadows])
        group(S.color, [.saturation, .vibrance, .warmth, .tint])
        group(S.editor_effects, [.fade, .vignette])
      } else {
        ForEach([ImageAdjust.Amount.exposure, .contrast, .saturation], id: \.self) { slider($0) }
      }
      Toggle(tr(S.editor_adjust_invert), isOn: $model.adjust.invert).accessibilityIdentifier("adjust-invert")
    }
    .disabled(model.tools[.adjust] != .available)
  }

  @ViewBuilder private func group(_ title: StringKey, _ amounts: [ImageAdjust.Amount]) -> some View {
    Text(tr(title)).font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity, alignment: .leading).padding(.top, 6)
      .accessibilityAddTraits(.isHeader)
    ForEach(amounts, id: \.self) { slider($0) }
  }

  private func name(_ amount: ImageAdjust.Amount) -> StringKey {
    switch amount {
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

  private func slider(_ amount: ImageAdjust.Amount) -> some View {
    let title = name(amount)
    let value = Binding { model.adjust[amount] } set: { model.set(amount, $0) }
    let number = Int(model.adjust[amount])
    return VStack(alignment: .leading, spacing: 2) {
      HStack {
        Text(tr(title))
        Spacer()
        Text(number.formatted(.number.sign(strategy: .always(includingZero: false)).locale(tr.locale.locale)))
          .monospacedDigit().foregroundStyle(.secondary)
      }
      Slider(value: value, in: amount.range, step: 1)
        .accessibilityLabel(tr(title))
        .accessibilityIdentifier("adjust-\(amount.rawValue)")
    }
    // A double tap on its name puts one back, as a double click does on the web.
    .contentShape(Rectangle())
    .onTapGesture(count: 2) { model.set(amount, 0) }
  }
}
#endif
