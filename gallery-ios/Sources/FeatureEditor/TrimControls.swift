#if canImport(UIKit)
import CoreGraphics
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The frame of the original at the handle that moved last.
struct TrimPreview: View {
  @Bindable var model: EditorModel
  @State private var frame: CGImage?
  /// No frame could be read: the strip still trims, the preview shows a plain sign.
  @State private var missing = false

  var body: some View {
    Group {
      if let frame {
        Image(decorative: frame, scale: 1).resizable().aspectRatio(contentMode: .fit)
      } else if missing || model.services.frames == nil {
        Image(systemName: "film").font(.largeTitle).foregroundStyle(.secondary)
      } else {
        ProgressView()
      }
    }
    .padding(16)
    .accessibilityHidden(true)
    .task(id: model.focus) {
      // Only where the finger rests: a frame is a seek into the video.
      try? await Task.sleep(for: .milliseconds(150))
      guard !Task.isCancelled, let frames = model.services.frames, let id = model.id else { return }
      let shown = try? await frames.frames(id, at: [model.focus], height: 720).first ?? nil
      if Task.isCancelled { return }
      if let shown { frame = shown } else { missing = frame == nil }
    }
  }
}

/// The trim strip (web's trim tool): frames of the whole original, the kept part between two handles, In, Out and how long
/// what is kept is. Time runs left to right in every language, as a video's does.
struct TrimControls: View {
  @Bindable var model: EditorModel
  @State private var frames: [CGImage?] = []
  @Environment(\.strings) private var tr
  @Environment(\.displayScale) private var scale
  private static let height = 56.0

  var body: some View {
    if let trim = model.trim {
      VStack(spacing: 12) {
        GeometryReader { geo in strip(trim, width: geo.size.width) }
          .frame(height: Self.height)
          .environment(\.layoutDirection, .leftToRight)
          .accessibilityElement(children: .contain)
          .accessibilityLabel(tr(S.editor_trim_timeline_label))
        HStack {
          time(S.editor_trim_in, trim.start)
          Spacer()
          time(S.editor_trim_trimmed_duration, trim.kept)
          Spacer()
          time(S.editor_trim_out, trim.end)
        }
        .font(.footnote)
      }
      .disabled(model.tools[.trim] != .available)
      .task(id: Int(trim.duration * 1000)) { await load(trim.duration) }
    }
  }

  private func strip(_ trim: TrimRange, width: Double) -> some View {
    let x0 = width * trim.start / max(trim.duration, 0.001), x1 = width * trim.end / max(trim.duration, 0.001)
    return ZStack(alignment: .leading) {
      HStack(spacing: 0) {
        ForEach(frames.indices, id: \.self) { i in
          Group {
            if let f = frames[i] { Image(decorative: f, scale: scale).resizable().aspectRatio(contentMode: .fill) } else { Color(white: 0.15) }
          }
          .frame(width: width / Double(max(frames.count, 1)), height: Self.height)
          .clipped()
        }
      }
      .clipShape(.rect(cornerRadius: Corner.small))
      // What is cut away is dimmed.
      Color.black.opacity(0.6).frame(width: max(x0, 0)).allowsHitTesting(false)
      Color.black.opacity(0.6).frame(width: max(width - x1, 0)).offset(x: x1).allowsHitTesting(false)
      RoundedRectangle(cornerRadius: Corner.small).strokeBorder(Color.yellow, lineWidth: 3).frame(width: max(x1 - x0, 0)).offset(x: x0)
        .allowsHitTesting(false)
      handle(start: true, trim, at: x0, width: width)
      handle(start: false, trim, at: x1, width: width)
    }
    .coordinateSpace(.named("strip"))
  }

  private func handle(start: Bool, _ trim: TrimRange, at x: Double, width: Double) -> some View {
    let step = trim.duration >= 60 ? 1.0 : 0.5
    return Capsule().fill(Color.yellow).frame(width: 12, height: Self.height + 8)
      .frame(width: 44, height: Self.height + 8)
      .contentShape(Rectangle())
      .offset(x: x - 22)
      .gesture(
        DragGesture(minimumDistance: 0, coordinateSpace: .named("strip")).onChanged { g in
          let t = min(max(g.location.x / max(width, 1), 0), 1) * trim.duration
          model.hold(true)
          if start { model.trim?.setStart(t) } else { model.trim?.setEnd(t) }
        }
        .onEnded { _ in model.hold(false) }
      )
      .accessibilityElement()
      .accessibilityLabel(tr(start ? S.editor_trim_handle_start : S.editor_trim_handle_end))
      .accessibilityValue(clock(start ? trim.start : trim.end))
      .accessibilityAdjustableAction { direction in
        let d = direction == .increment ? step : -step
        if start { model.trim?.setStart(trim.start + d) } else { model.trim?.setEnd(trim.end + d) }
      }
      .accessibilityIdentifier(start ? "trim-start" : "trim-end")
  }

  private func time(_ title: StringKey, _ seconds: Double) -> some View {
    VStack(spacing: 2) {
      Text(tr(title)).foregroundStyle(.secondary)
      Text(clock(seconds)).monospacedDigit()
    }
    .accessibilityElement(children: .combine)
  }

  private func clock(_ seconds: Double) -> String {
    let (m, s) = TrimRange.clock(seconds)
    let locale = tr.locale.locale
    let tenths = s.formatted(.number.precision(.integerAndFractionLength(integer: 2, fraction: 1)).locale(locale))
    return "\(m.formatted(.number.locale(locale))):\(tenths)"
  }

  private func load(_ duration: Double) async {
    guard let source = model.services.frames, let id = model.id, duration > 0 else { return }
    let count = 10
    let times = (0..<count).map { (Double($0) + 0.5) * duration / Double(count) }
    frames = Array(repeating: nil, count: count)
    if let read = try? await source.frames(id, at: times, height: Int(Self.height * scale)) { frames = read }
  }
}
#endif
