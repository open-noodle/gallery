#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Blur and light by how near things are. It opens once the server has the photo's depth map, which it makes the first time.
struct PortraitControls: View {
  @Bindable var model: EditorModel
  @State private var pictures: [PortraitLight: CGImage] = [:]
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(spacing: 10) {
      switch model.depth {
      case .none, .loading:
        HStack(spacing: 12) {
          ProgressView()
          Text(tr(S.editor_depth_loading)).foregroundStyle(.secondary)
          Spacer()
        }
        .padding(.vertical, 12)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("editor-depth-loading")
      case .failed:
        VStack(alignment: .leading, spacing: 12) {
          Text(tr(S.editor_depth_failed))
          Button(tr(S.retry)) { Task { await model.loadDepth() } }.button(.secondary).accessibilityIdentifier("editor-depth-retry")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
      case .ready: ready
      }
    }
    .disabled(model.tools[.portrait] != .available)
    .task { await model.loadDepth() }
  }

  @ViewBuilder private var ready: some View {
    let portrait = model.adjust.portrait
    Text(tr(S.editor_portrait_hint)).font(.footnote).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
    Text(tr(S.editor_light)).font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity, alignment: .leading)
      .accessibilityAddTraits(.isHeader)
    ScrollView(.horizontal, showsIndicators: false) {
      HStack(alignment: .top, spacing: 10) {
        ForEach(PortraitLight.allCases, id: \.self) { light in
          PictureTile(picture: pictures[light], title: tr(name(light)), isChosen: portrait.light == light, id: "light-\(light.rawValue)") {
            model.choose(light)
          }
        }
      }
      .padding(2)
    }
    .task(id: aim) {
      let made = await model.lightPictures()
      if !Task.isCancelled { pictures = made }
    }
    if portrait.hasLight {
      ValueSlider(
        S.editor_strength, portrait.lightStrength, in: 10...100,
        shown: (portrait.lightStrength / 100).formatted(.percent.precision(.fractionLength(0)).locale(tr.locale.locale)), id: "light-strength",
        hold: model.hold
      ) { model.set(\.lightStrength, to: $0) }
    }
    ValueSlider(
      S.editor_adjust_blur, portrait.blur, in: 0...100, shown: portrait.blur == 0 ? "0" : Portrait.aperture(portrait.blur), id: "portrait-blur",
      hold: model.hold
    ) { model.set(\.blur, to: $0) }
    ValueSlider(S.editor_adjust_backdrop, portrait.backdrop, in: -100...100, isSigned: true, id: "portrait-backdrop", hold: model.hold) {
      model.set(\.backdrop, to: $0)
    }
    ValueSlider(S.editor_adjust_focus, model.focusShown, in: 0...100, id: "portrait-focus", hold: model.hold) { model.set(\.focus, to: $0) }
      .disabled(!portrait.isActive)
    HStack {
      Button(tr(S.editor_depth_show), systemImage: "cube.transparent") {
        model.showsDepth.toggle()
        model.services.feel(.tick)
      }
      .button(model.showsDepth ? .main : .secondary)
      .accessibilityAddTraits(model.showsDepth ? .isSelected : [])
      .accessibilityIdentifier("editor-depth-show")
      Spacer()
    }
  }

  /// Only what is lit decides what the pictures show.
  private var aim: Portrait? {
    model.lightAim.map { Portrait(focus: $0.focus, lightX: $0.lightX, lightY: $0.lightY, lightSize: $0.lightSize) }
  }

  private func name(_ light: PortraitLight) -> StringKey {
    switch light {
    case .natural: S.editor_portrait_natural
    case .studio: S.editor_portrait_studio
    case .contour: S.editor_portrait_contour
    case .stage: S.editor_portrait_stage
    case .stageMono: S.editor_portrait_stageMono
    case .highKey: S.editor_portrait_highKey
    }
  }
}

/// A slider with its name and its value over it.
private struct ValueSlider: View {
  private let title: StringKey
  private let value: Double
  private let range: ClosedRange<Double>
  private let isSigned: Bool
  private let shown: String?
  private let id: String
  private let hold: (Bool) -> Void
  private let change: (Double) -> Void
  @Environment(\.strings) private var tr

  init(
    _ title: StringKey, _ value: Double, in range: ClosedRange<Double>, isSigned: Bool = false, shown: String? = nil, id: String,
    hold: @escaping (Bool) -> Void, change: @escaping (Double) -> Void
  ) {
    self.title = title
    self.value = value
    self.range = range
    self.isSigned = isSigned
    self.shown = shown
    self.id = id
    self.hold = hold
    self.change = change
  }

  var body: some View {
    let number = shown ?? Int(value).formatted(.number.sign(strategy: isSigned ? .always(includingZero: false) : .automatic).locale(tr.locale.locale))
    VStack(alignment: .leading, spacing: 2) {
      HStack {
        Text(tr(title))
        Spacer()
        Text(number).monospacedDigit().foregroundStyle(.secondary)
      }
      Slider(value: Binding { value } set: { if $0.rounded() != value { change($0) } }, in: range, step: 1, onEditingChanged: hold)
        .accessibilityLabel(tr(title))
        .accessibilityValue(number)
        .accessibilityIdentifier(id)
    }
  }
}
#endif
