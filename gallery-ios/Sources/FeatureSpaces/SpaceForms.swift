#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// A new space: its name, a description, its color and, as a new album has, its first photos (18b). It opens once the
/// server has made it.
struct CreateSpaceScreen: View {
  private let spaces: SpacesFeature
  private let made: (RemoteId) -> Void
  @State private var model: CreateSpaceModel
  @State private var failure: String?
  @State private var picking = false
  @FocusState private var isNaming: Bool
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy
  @Environment(ShellContext.self) private var shell

  init(_ spaces: SpacesFeature, made: @escaping (RemoteId) -> Void) {
    self.spaces = spaces
    self.made = made
    _model = State(initialValue: CreateSpaceModel(spaces.ports))
  }

  var body: some View {
    NavigationStack {
      Form {
        if let failure { Section { Notice(failure, .problem) } }
        Section {
          TextField(tr(S.name), text: $model.name, prompt: Text(tr(S.spaces_create_name_hint)))
            .font(.title2.weight(.bold)).focused($isNaming).submitLabel(.next).accessibilityIdentifier("space-name")
          TextField(tr(S.spaces_create_description_label), text: $model.description, prompt: Text(tr(S.spaces_create_description_hint)), axis: .vertical)
            .lineLimit(1...4).accessibilityIdentifier("space-description")
        } footer: {
          Text(tr(S.spaces_create_description))
        }
        Section(tr(S.color)) { SpaceColorPicker(selection: $model.color) }
        Section {
          if !model.photos.isEmpty { chosen }
          Button(tr(model.photos.isEmpty ? S.create_shared_album_page_share_select_photos : S.add_photos), systemImage: "photo.badge.plus") {
            isNaming = false
            picking = true
          }
          .accessibilityIdentifier("choose-photos")
        } header: {
          if !model.photos.isEmpty { Text(tr(S.memory_assets_count, ["count": .number(model.photos.count)])).textCase(nil) }
        }
      }
      .formWidth()
      .pageColor()
      .navigationTitle(tr(S.spaces_create))
      .inlineTitle()
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(tr(S.cancel), systemImage: "xmark", role: .cancel) { dismiss() }.disabled(model.isCreating)
        }
        ToolbarItem(placement: .confirmationAction) {
          if model.isCreating { ProgressView() } else {
            Button(tr(S.create), role: .confirm, action: create).disabled(!model.canCreate).accessibilityIdentifier("create")
          }
        }
      }
    }
    .presentationDetents([.medium, .large])
    .interactiveDismissDisabled(model.isCreating || !model.name.trimmed.isEmpty || !model.photos.isEmpty)
    .onAppear { isNaming = true }
    .fullScreenCover(isPresented: $picking) {
      // What was chosen before stays chosen, and is not asked for twice.
      SpacePhotoPicker(spaces, locked: { [photos = model.photos] in Set(photos.map(\.row)) }) { model.add($0) }
    }
  }

  private var chosen: some View {
    LazyVGrid(columns: [GridItem(.adaptive(minimum: 72), spacing: 2)], spacing: 2) {
      ForEach(model.photos, id: \.row) { photo in
        Button {
          withAnimation(policy.move(Motion.snappy)) { model.remove(photo) }
        } label: {
          PhotoCover(spaces.pictures.thumbs, photo.row, color: 0).aspectRatio(1, contentMode: .fill)
            .overlay(alignment: .topTrailing) {
              Image(systemName: "xmark.circle.fill").symbolRenderingMode(.palette).foregroundStyle(.white, .black.opacity(0.5)).padding(4)
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tr(S.remove))
      }
    }
    .clipShape(.rect(cornerRadius: Corner.medium, style: .continuous))
    .listRowInsets(EdgeInsets())
  }

  private func create() {
    failure = nil
    Task {
      guard let result = await model.create() else { return }
      guard result.error == nil, let id = result.created else {
        Haptics.shared.play(.reject)
        // What was typed stays: the server said no, or could not be asked.
        failure = tr(S.errors_failed_to_create_space)
        return
      }
      Haptics.shared.play(.confirm)
      // The space is there whatever became of its photos; what did not go in is said, as on its page.
      if let added = model.added {
        let message = SpaceAddMessage(added)
        if !message.isDone { shell.say(message.text(tr)) }
      }
      made(id)
      dismiss()
    }
  }
}

/// Name, description and color (18b). Stays open with what was typed when the server says no.
struct EditSpaceScreen: View {
  @State private var model: EditSpaceModel
  @State private var failure: String?
  private let saved: () -> Void
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  init(_ model: EditSpaceModel, saved: @escaping () -> Void) {
    _model = State(initialValue: model)
    self.saved = saved
  }

  var body: some View {
    NavigationStack {
      Form {
        if let failure { Section { Notice(failure, .problem) } }
        Section {
          TextField(tr(S.name), text: $model.name).font(.title3.weight(.semibold)).accessibilityIdentifier("space-name")
          TextField(tr(S.description), text: $model.description, axis: .vertical).lineLimit(1...4).accessibilityIdentifier("space-description")
        }
        Section(tr(S.color)) { SpaceColorPicker(selection: $model.color) }
      }
      .formWidth()
      .pageColor()
      .navigationTitle(tr(S.spaces_edit))
      .inlineTitle()
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(tr(S.cancel), systemImage: "xmark", role: .cancel) { dismiss() }.disabled(model.isSaving)
        }
        ToolbarItem(placement: .confirmationAction) {
          if model.isSaving { ProgressView() } else {
            Button(tr(S.save), role: .confirm, action: save).disabled(!model.canSave).accessibilityIdentifier("save")
          }
        }
      }
    }
    .presentationDetents([.medium, .large])
    .interactiveDismissDisabled(model.isSaving)
  }

  private func save() {
    failure = nil
    Task {
      if await model.commit() != nil {
        Haptics.shared.play(.reject)
        failure = tr(S.errors_unable_to_update_space)
        return
      }
      saved()
      dismiss()
    }
  }
}

/// The colors of a space, on creating it and editing it alike.
struct SpaceColorPicker: View {
  @Binding var selection: SpaceColor
  @Environment(\.strings) private var tr

  var body: some View {
    LazyVGrid(columns: [GridItem(.adaptive(minimum: 44), spacing: 10)], spacing: 10) {
      ForEach(SpaceColor.allCases, id: \.self) { color in
        let isChosen = selection == color
        Button {
          selection = color
        } label: {
          Circle().fill(LinearGradient(colors: [Color(rgb: color.light), Color(rgb: color.dark)], startPoint: .topLeading, endPoint: .bottomTrailing))
            .overlay { if isChosen { Image(systemName: "checkmark").font(.system(size: 18, weight: .bold)).foregroundStyle(.white) } }
            .frame(width: 44, height: 44)
            .contentShape(.circle)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tr(color.label))
        .accessibilityAddTraits(isChosen ? .isSelected : [])
        .accessibilityIdentifier("color-\(color)")
      }
    }
    .padding(.vertical, 6)
  }
}
#endif
