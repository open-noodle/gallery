import CoreAPI
import GalleryStrings
import Observation
import SwiftUI
import UIDesign

/// The slideshow's settings, from its own bar (37.1 "jump to its settings"), in the order of `slideshow_settings.dart`.
/// The app's viewer settings carry the same rows.
public struct SlideshowSettingsForm: View {
  @State private var model: Model
  private let done: (() -> Void)?
  @Environment(\.strings) private var tr
  @Environment(\.locale) private var locale

  public init(_ port: AppSettingsPort, done: (() -> Void)? = nil) {
    _model = State(initialValue: Model(port))
    self.done = done
  }

  @MainActor @Observable final class Model {
    private(set) var value: AppSettings
    @ObservationIgnored private let port: AppSettingsPort
    init(_ port: AppSettingsPort) {
      self.port = port
      value = port.value
    }
    func run() async { for await now in port.state.values() { value = now } }
    func binding<T: Equatable>(_ path: WritableKeyPath<AppSettings, T> & Sendable) -> Binding<T> {
      Binding { self.value[keyPath: path] } set: { new in
        self.value[keyPath: path] = new
        self.port.change { $0[keyPath: path] = new }
      }
    }
  }

  public var body: some View {
    Form {
      Section {
        Toggle(isOn: model.binding(\.slideshowRepeat)) {
          VStack(alignment: .leading) {
            Text(tr(S.slideshow_repeat))
            Text(tr(S.slideshow_repeat_description)).font(.footnote).foregroundStyle(.secondary)
          }
        }
        .accessibilityIdentifier("slideshow-repeat")
        Picker(tr(S.duration), selection: model.binding(\.slideshowSeconds)) {
          ForEach(SlideshowSettings.steps, id: \.self) { Text(Self.seconds($0, locale)).tag($0) }
        }
        .accessibilityIdentifier("slideshow-seconds")
      }
      Section(tr(S.look)) {
        Picker(tr(S.look), selection: model.binding(\.slideshowLook)) {
          Text(tr(S.contain)).tag(SlideshowLook.contain)
          Text(tr(S.cover)).tag(SlideshowLook.cover)
          Text(tr(S.blurred_background)).tag(SlideshowLook.blurred)
        }
        .pickerStyle(.inline)
        .labelsHidden()
        .accessibilityIdentifier("slideshow-look")
      }
      Section(tr(S.direction)) {
        Picker(tr(S.direction), selection: model.binding(\.slideshowDirection)) {
          Text(tr(S.forward)).tag(SlideshowDirection.forward)
          Text(tr(S.backward)).tag(SlideshowDirection.backward)
          Text(tr(S.shuffle)).tag(SlideshowDirection.shuffle)
        }
        .pickerStyle(.inline)
        .labelsHidden()
        .accessibilityIdentifier("slideshow-direction")
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.slideshow_settings))
    .inlineTitle()
    .toolbar {
      if let done {
        ToolbarItem(placement: .confirmationAction) {
          Button(tr(S.done), systemImage: "checkmark", role: .confirm, action: done).accessibilityIdentifier("slideshow-settings-done")
        }
      }
    }
    .task { await model.run() }
  }

  /// "5 s" in the app's language, without a string of our own.
  static func seconds(_ n: Int, _ locale: Locale) -> String {
    Duration.seconds(n).formatted(.units(allowed: [.seconds], width: .abbreviated).locale(locale))
  }
}
