import CoreAPI
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The receivers, the one cast to, and the controls of a video on it (Flutter's `CastDialog`, with the video controls
/// that Flutter puts in its viewer).
public struct CastSheet: View {
  private let model: CastModel
  private let done: () -> Void
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent
  @State private var scrubbing: Double?

  public init(_ model: CastModel, done: @escaping () -> Void) {
    self.model = model
    self.done = done
  }

  public var body: some View {
    List {
      if let receiver = model.receiver {
        Section(tr(S.connected_device)) {
          row(receiver)
          if model.isCasting, model.isVideo { controls }
        }
      }
      let others = model.devices.filter { $0.id != model.receiver?.id }
      if !others.isEmpty {
        Section(tr(S.discovered_devices)) { ForEach(others) { row($0) } }
      } else if model.receiver == nil {
        if model.isSearching {
          HStack { Spacer(); ProgressView(); Spacer() }.listRowBackground(Color.clear)
        } else {
          Text(tr(S.no_cast_devices_found)).foregroundStyle(.secondary)
        }
      }
    }
    .pageColor()
    .navigationTitle(tr(S.cast))
    .inlineTitle()
    .toolbar {
      ToolbarItem(placement: .cancellationAction) { Button(tr(S.close), systemImage: "xmark", role: .cancel, action: done) }
      if model.receiver != nil {
        ToolbarItem(placement: .destructiveAction) {
          Button(tr(S.stop_casting), role: .destructive) { model.disconnect() }.accessibilityIdentifier("stop-casting")
        }
      }
    }
    .onAppear { model.search(true) }
    .onDisappear { model.search(false) }
  }

  private func row(_ device: CastDevice) -> some View {
    let isCurrent = model.receiver?.id == device.id
    return Button {
      // A second tap while it connects does nothing; on the connected one it leaves it, as Flutter's list does.
      if isCurrent { if model.isCasting { model.disconnect() } } else { model.connect(device) }
    } label: {
      HStack {
        Label(device.name, systemImage: CastModel.symbol(isCasting: isCurrent && model.isCasting))
          .foregroundStyle(isCurrent ? accent.color : Color.primary)
        Spacer()
        if isCurrent, model.isCasting {
          Image(systemName: "checkmark").foregroundStyle(.tint)
        } else if isCurrent {
          ProgressView()
        }
      }
    }
    .accessibilityAddTraits(isCurrent && model.isCasting ? .isSelected : [])
  }

  /// Play, pause and where it is, for the video on the receiver.
  private var controls: some View {
    let media = model.media, length = max(media.duration ?? 0, 0)
    let at = scrubbing ?? min(media.position ?? 0, length)
    return HStack(spacing: 12) {
      Button {
        model.toggle()
      } label: {
        Image(systemName: media.state == .playing || media.state == .buffering ? "pause.fill" : "play.fill")
      }
      .buttonStyle(.borderless)
      .accessibilityLabel(tr(media.state == .playing ? S.pause : S.play))
      Slider(
        value: Binding { at } set: { scrubbing = $0 }, in: 0...max(length, 1)
      ) { editing in
        if !editing, let to = scrubbing {
          model.seek(to: to)
          scrubbing = nil
        }
      }
      .disabled(length <= 0)
      Text(Self.clock(at) + " / " + Self.clock(length)).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
    }
  }

  static func clock(_ seconds: Double) -> String {
    Duration.seconds(Int(seconds.rounded(.down))).formatted(.time(pattern: seconds >= 3600 ? .hourMinuteSecond : .minuteSecond))
  }
}

/// The bars' mark while casting (37.2, e): every main page shows it, and it opens the list.
public struct CastMark: View {
  private let open: () -> Void
  @Environment(\.strings) private var tr

  public init(open: @escaping () -> Void) { self.open = open }

  public var body: some View {
    Button(action: open) { Image(systemName: CastModel.symbol(isCasting: true)) }
      .accessibilityLabel(tr(S.cast))
      .accessibilityIdentifier("cast-mark")
  }
}
