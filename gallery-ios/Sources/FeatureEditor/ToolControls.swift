#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Rotate and mirror (34.2, 34.3), and the crop's shapes (34.1), as Flutter lays them out.
struct CropControls: View {
  @Bindable var model: EditorModel
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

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
    }
    .disabled(!on)
  }

  private func icon(_ title: StringKey, _ symbol: String, _ id: String, _ act: @escaping () -> Void) -> some View {
    Button {
      // The photo, its box and the crop move together.
      withAnimation(policy.move(Motion.photo)) { act() }
      model.services.feel(.tick)
    } label: {
      Label(tr(title), systemImage: symbol).labelStyle(.iconOnly).font(.title3).frame(minWidth: 44, minHeight: 44)
    }
    .buttonStyle(.borderless)
    .accessibilityIdentifier("editor-\(id)")
  }

  private func chip(_ ratio: CropRatio) -> some View {
    let chosen = model.transform?.ratio == ratio
    return Button {
      withAnimation(policy.move(Motion.snappy)) { model.transform?.choose(ratio) }
      model.services.feel(.tick)
    } label: {
      Text(name(ratio)).font(.subheadline.weight(chosen ? .semibold : .regular)).padding(.horizontal, 12).padding(.vertical, 6)
        .background(chosen ? Color.accentColor.opacity(0.3) : Color.white.opacity(0.08), in: .capsule)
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

/// Exposure, contrast, saturation and invert, previewed at once (the web's Adjust panel).
struct AdjustControls: View {
  @Bindable var model: EditorModel
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(spacing: 10) {
      slider(S.editor_adjust_exposure, \.exposure, "exposure")
      slider(S.editor_adjust_contrast, \.contrast, "contrast")
      slider(S.editor_adjust_saturation, \.saturation, "saturation")
      Toggle(tr(S.editor_adjust_invert), isOn: $model.adjust.invert).accessibilityIdentifier("adjust-invert")
    }
    .disabled(model.tools[.adjust] != .available)
  }

  private func slider(_ title: StringKey, _ key: WritableKeyPath<ImageAdjust, Double>, _ id: String) -> some View {
    let value = Binding { model.adjust[keyPath: key] } set: { model.adjust[keyPath: key] = ($0).rounded() }
    let number = Int(model.adjust[keyPath: key])
    return VStack(alignment: .leading, spacing: 2) {
      HStack {
        Text(tr(title))
        Spacer()
        Text(number.formatted(.number.sign(strategy: .always(includingZero: false)).locale(tr.locale.locale)))
          .monospacedDigit().foregroundStyle(.secondary)
      }
      Slider(value: value, in: ImageAdjust.range, step: 1)
        .accessibilityLabel(tr(title))
        .accessibilityIdentifier("adjust-\(id)")
    }
    // A double tap on its name puts one back, as a double click does on the web.
    .contentShape(Rectangle())
    .onTapGesture(count: 2) { model.adjust[keyPath: key] = 0 }
  }
}
#endif
