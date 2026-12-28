import CoreModel
import GalleryStrings

/// The three ways the histogram is drawn.
public enum ToneView: String, CaseIterable, Hashable, Sendable {
  case colors, brightness, separate

  var title: StringKey {
    switch self {
    case .colors: S.editor_histogram_colors
    case .brightness: S.editor_histogram_brightness
    case .separate: S.editor_histogram_separate
    }
  }
}

#if canImport(UIKit)
import SwiftUI
import UIDesign

struct TonesButton: View {
  let model: EditorModel
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    Button {
      model.showsTones.toggle()
      model.services.feel(.tick)
    } label: {
      Label(tr(S.editor_histogram), systemImage: "chart.bar.xaxis").lineLimit(1)
    }
    .button(.secondary)
    .overlay { Capsule().strokeBorder(model.showsTones ? accent.color : .clear, lineWidth: 2).allowsHitTesting(false) }
    .accessibilityAddTraits(model.showsTones ? .isSelected : [])
    .accessibilityIdentifier("editor-tones")
  }
}

/// The histogram of the photo as it looks now, and the switches for its three colours (`ToneChart.svelte` of the web).
struct ToneChart: View {
  @Bindable var model: EditorModel
  @State private var tones: Tones?
  @Environment(\.strings) private var tr
  @ScaledMetric(relativeTo: .caption) private var dot: CGFloat = 10

  private var kept: [ToneChannel] { ToneChannel.allCases.filter { !model.missingTones.contains($0) } }

  var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      chart
        .frame(height: 64)
        .padding(8)
        .background(Color.white.opacity(0.06), in: .rect(cornerRadius: Corner.small))
        // Dark on the left in every language.
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityElement()
        .accessibilityLabel(tr(S.editor_histogram))
        .accessibilityValue(tr(model.toneView.title))
        .accessibilityIdentifier("editor-histogram")
      HStack(spacing: 8) {
        ForEach(ToneChannel.allCases, id: \.self) { toggle($0) }
        Spacer(minLength: 0)
        Menu {
          Picker(tr(S.editor_histogram_view), selection: $model.toneView) {
            ForEach(ToneView.allCases, id: \.self) { Text(tr($0.title)).tag($0) }
          }
        } label: {
          Image(systemName: "ellipsis.circle").font(.title3).frame(minWidth: 44, minHeight: 36).accessibilityLabel(tr(S.editor_histogram_view))
        }
        .accessibilityValue(tr(model.toneView.title))
        .accessibilityIdentifier("editor-histogram-view")
      }
      if !model.missingTones.isEmpty { Text(tr(S.editor_channels_hint)).font(.footnote).foregroundStyle(.secondary) }
    }
    .task(id: model.adjust) {
      let made = await model.tones(model.adjust)
      if !Task.isCancelled { tones = made }
    }
  }

  @ViewBuilder private var chart: some View {
    if let tones {
      switch model.toneView {
      case .colors:
        let highest = Tones.highest(kept.map { tones[$0] })
        // Where the colours lie on each other they add up, to white.
        ToneBars(rows: [kept.map { (Tones.heights(tones[$0], highest: highest), color($0)) }])
      case .brightness:
        ToneBars(rows: [[(Tones.heights(tones.brightness, highest: Tones.highest([tones.brightness])), Color(white: 0.84))]])
      case .separate:
        ToneBars(rows: kept.map { [(Tones.heights(tones[$0], highest: Tones.highest([tones[$0]])), color($0))] })
      }
    } else {
      Color.clear
    }
  }

  private func toggle(_ channel: ToneChannel) -> some View {
    let isOn = !model.missingTones.contains(channel)
    return Button { model.toggle(channel) } label: {
      HStack(spacing: 6) {
        Circle().fill(color(channel)).frame(width: dot, height: dot)
        Text(tr(title(channel))).font(.footnote).lineLimit(1).minimumScaleFactor(0.7)
      }
      .padding(.horizontal, 10).frame(minHeight: 36)
      .overlay { Capsule().strokeBorder(Color.white.opacity(isOn ? 0.5 : 0.2), lineWidth: 1) }
      .opacity(isOn ? 1 : 0.5)
      .contentShape(.capsule)
    }
    .buttonStyle(.plain)
    .accessibilityAddTraits(isOn ? .isSelected : [])
    .accessibilityIdentifier("editor-channel-\(channel.rawValue)")
  }

  private func title(_ channel: ToneChannel) -> StringKey {
    switch channel {
    case .red: S.editor_channel_red
    case .green: S.editor_channel_green
    case .blue: S.editor_channel_blue
    }
  }

  private func color(_ channel: ToneChannel) -> Color {
    switch channel {
    case .red: Color(red: 208 / 255, green: 44 / 255, blue: 44 / 255)
    case .green: Color(red: 31 / 255, green: 154 / 255, blue: 53 / 255)
    case .blue: Color(red: 45 / 255, green: 95 / 255, blue: 224 / 255)
    }
  }
}

/// Filled outlines, one row under another.
private struct ToneBars: View {
  let rows: [[(heights: [Double], color: Color)]]

  var body: some View {
    Canvas { context, size in
      let height = size.height / Double(max(rows.count, 1))
      for (row, curves) in rows.enumerated() {
        let bottom = height * Double(row + 1), room = height - (rows.count > 1 ? 2 : 0)
        context.blendMode = .screen
        for curve in curves {
          context.fill(
            Path { p in
              p.move(to: CGPoint(x: 0, y: bottom))
              for (tone, part) in curve.heights.enumerated() {
                p.addLine(to: CGPoint(x: size.width * Double(tone) / 255, y: bottom - part * room))
              }
              p.addLine(to: CGPoint(x: size.width, y: bottom))
              p.closeSubpath()
            }, with: .color(curve.color))
        }
      }
    }
  }
}
#endif
