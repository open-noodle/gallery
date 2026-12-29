#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// "Your preferences": each switch saves at once, and goes back with a message when the server refuses.
struct PreferencesScreen: View {
  @State private var model: PreferencesModel
  @State private var failure: String?
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  init(_ model: PreferencesModel) { _model = State(initialValue: model) }

  var body: some View {
    NavigationStack {
      List {
        if let failure { Section { Notice(failure, .problem) } }
        Section {
          ForEach(model.choices, id: \.self) { row($0) }
        } footer: {
          Text(tr(model.status.context.isOnline ? S.spaces_your_preferences_description : S.sharing_changes_need_server))
        }
      }
      .pageColor()
      .navigationTitle(tr(S.spaces_your_preferences))
      .inlineTitle()
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button(tr(S.close), systemImage: "xmark", role: .cancel) { dismiss() } }
      }
    }
    .task { await model.run() }
  }

  private func row(_ choice: PreferencesModel.Choice) -> some View {
    Toggle(isOn: Binding { model.isOn(choice) } set: { set(choice, $0) }) {
      VStack(alignment: .leading, spacing: 2) {
        Text(tr(title(choice)))
        Text(tr(about(choice))).font(.footnote).foregroundStyle(.secondary)
      }
    }
    .disabled(model.isBusy || model.access != .allowed)
    .accessibilityIdentifier("preference-\(choice)")
  }

  private func title(_ choice: PreferencesModel.Choice) -> StringKey {
    switch choice {
    case .timeline: S.spaces_show_on_timeline
    case .personNames: S.spaces_share_person_metadata
    case .favorites: S.spaces_share_favorites
    }
  }

  private func about(_ choice: PreferencesModel.Choice) -> StringKey {
    switch choice {
    case .timeline: S.spaces_show_on_timeline_description
    case .personNames: S.spaces_share_person_metadata_description
    case .favorites: S.spaces_share_favorites_description
    }
  }

  private func refusal(_ choice: PreferencesModel.Choice) -> StringKey {
    switch choice {
    case .timeline: S.space_album_timeline_update_failed
    case .personNames: S.errors_unable_to_update_person_metadata_sharing
    case .favorites: S.errors_unable_to_update_favorites_sharing
    }
  }

  private func set(_ choice: PreferencesModel.Choice, _ on: Bool) {
    failure = nil
    Task {
      guard await model.set(choice, on) != nil else { return Haptics.shared.play(.confirm) }
      Haptics.shared.play(.reject)
      failure = tr(refusal(choice))
    }
  }
}
#endif
