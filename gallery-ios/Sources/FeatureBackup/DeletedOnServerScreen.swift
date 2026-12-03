import CoreAPI
import CoreGraphics
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

// Photos deleted on the server that are still on this device (owner, 2026-12-03). A card of the backup screen, never a popup
// and never the account picture's "!": nothing is wrong. The user deletes them here too, all at once or some of them, or keeps
// them here and off the server for good (the "Kept off the server" group, where that is undone). The system asks before
// anything is deleted, once for all of them.

/// What the card and the page do, and the toast that says how it ended.
@MainActor
struct DeletedOnServerActions {
  let model: BackupModel
  let tr: Strings
  let say: (String) -> Void

  /// Nil: all of them.
  func delete(_ chosen: Set<DeviceKey>?) async { say(tr.removed(await model.deleteFromDevice(chosen))) }

  /// Nil: all of them.
  func keep(_ chosen: Set<DeviceKey>?) async { say(tr.chosen(await model.keepOnDevice(chosen))) }
}

/// On the backup screen while there are any.
struct DeletedOnServerCard: View {
  let model: BackupModel
  let count: Int
  let say: (String) -> Void
  let open: () -> Void
  @State private var isActing = false
  @Environment(\.strings) private var tr

  var body: some View {
    let actions = DeletedOnServerActions(model: model, tr: tr, say: say)
    VStack(alignment: .leading, spacing: 6) {
      Label {
        Text(tr.count(S.backup_deleted_on_server_title, count)).font(.headline)
      } icon: {
        Image(systemName: "trash").foregroundStyle(.secondary)
      }
      .accessibilityAddTraits(.isHeader)
      Text(tr(S.backup_deleted_on_server_text)).font(.subheadline).foregroundStyle(.secondary)
    }
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("deleted-on-server")
    Button(tr(S.control_bottom_app_bar_delete_from_local)) { act { await actions.delete(nil) } }
      .button(.destructive, wide: true)
      .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
      .listRowBackground(Color.clear)
      .disabled(isActing)
      .accessibilityIdentifier("deleted-on-server-delete")
    Button(tr(S.backup_keep_on_device)) { act { await actions.keep(nil) } }
      .button(.secondary, wide: true)
      .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
      .listRowBackground(Color.clear)
      .disabled(isActing)
      .accessibilityIdentifier("deleted-on-server-keep")
    Button(tr(S.view_all)) { open() }
      .disabled(isActing)
      .accessibilityHint(tr(S.backup_trash_own))
      .accessibilityIdentifier("deleted-on-server-see")
  }

  private func act(_ body: @escaping @MainActor () async -> Void) {
    guard !isActing else { return }
    isActing = true
    Task {
      await body()
      isActing = false
    }
  }
}

/// Each of them with its picture, all chosen at first; the user may leave some out before deleting or keeping them.
struct DeletedOnServerScreen: View {
  let model: BackupModel
  var say: (String) -> Void = { _ in }
  @State private var photos: [DeletedOnServer]?
  @State private var chosen: Set<DeviceKey> = []
  @State private var seen: Set<DeviceKey> = []
  @State private var isActing = false
  @Environment(\.strings) private var tr

  var body: some View {
    let actions = DeletedOnServerActions(model: model, tr: tr, say: say)
    let picked = (photos ?? []).map(\.device).filter(chosen.contains)
    List {
      Section { Text(tr(S.backup_deleted_on_server_text)).foregroundStyle(.secondary) }
      if let photos, !photos.isEmpty {
        Section {
          Button(tr(S.control_bottom_app_bar_delete_from_local)) { act { await actions.delete(Set(picked)) } }
            .button(.destructive, wide: true)
            .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
            .listRowBackground(Color.clear)
            .disabled(isActing || picked.isEmpty)
            .accessibilityIdentifier("delete-chosen")
          Button(tr(S.backup_keep_on_device)) { act { await actions.keep(Set(picked)) } }
            .button(.secondary, wide: true)
            .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
            .listRowBackground(Color.clear)
            .disabled(isActing || picked.isEmpty)
            .accessibilityIdentifier("keep-chosen")
        } footer: {
          Text(tr(S.selected_count, ["count": .number(picked.count)]))
        }
      }
      Section {
        if let photos {
          if photos.isEmpty { Text(tr(S.backup_nothing_left)).foregroundStyle(.secondary) }
          ForEach(photos, id: \.device) { photo in
            let isChosen = chosen.contains(photo.device)
            Button { toggle(photo.device) } label: { DeletedRow(photo: photo, isChosen: isChosen, thumbnail: model.ports.thumbnail) }
              .foregroundStyle(.primary)
              .disabled(isActing)
              .accessibilityAddTraits(isChosen ? .isSelected : [])
          }
        } else {
          ProgressView().frame(maxWidth: .infinity)
        }
      } header: {
        if let photos, !photos.isEmpty {
          Button(picked.count == photos.count ? tr(S.deselect_all) : tr(S.select_all)) {
            chosen = picked.count == photos.count ? [] : Set(photos.map(\.device))
          }
          .font(.subheadline)
          .disabled(isActing)
          .accessibilityIdentifier("choose-all")
        }
      }
    }
    .formWidth()
    .navigationTitle(tr(S.backup_trash_own))
    .inlineTitle()
    .pageColor()
    .task(id: model.situation.status?.totals) { await reload() }
  }

  private func toggle(_ key: DeviceKey) {
    if chosen.contains(key) { chosen.remove(key) } else { chosen.insert(key) }
  }

  private func act(_ body: @escaping @MainActor () async -> Void) {
    guard !isActing else { return }
    isActing = true
    Task {
      await body()
      isActing = false
      await reload()
    }
  }

  /// What is new is chosen; what the user left out stays so.
  private func reload() async {
    guard let found = await model.deletedOnServer() else { return }
    let keys = Set(found.map(\.device))
    chosen = chosen.intersection(keys).union(keys.subtracting(seen))
    seen = keys
    photos = found
  }
}

private struct DeletedRow: View {
  let photo: DeletedOnServer
  let isChosen: Bool
  let thumbnail: @Sendable (RowKey, Int) async -> CGImage?
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    HStack(spacing: 12) {
      DeviceThumb(row: photo.row, load: thumbnail)
      VStack(alignment: .leading, spacing: 2) {
        Text(photo.name).lineLimit(1).truncationMode(.middle)
        Text(Moments(tr: tr).dayAndTime(photo.createdAt)).font(.footnote).foregroundStyle(.secondary)
        Text(tr(photo.isInTrash ? S.backup_group_trash : S.backup_deleted_for_good)).font(.footnote).foregroundStyle(.secondary)
      }
      Spacer(minLength: 8)
      Image(systemName: isChosen ? "checkmark.circle.fill" : "circle")
        .font(.title2)
        .foregroundStyle(isChosen ? accent.color : Color.secondary)
        .accessibilityHidden(true)
    }
    .accessibilityElement(children: .combine)
  }
}

private struct DeviceThumb: View {
  let row: RowKey
  let load: @Sendable (RowKey, Int) async -> CGImage?
  @State private var image: CGImage?
  @Environment(\.displayScale) private var scale

  var body: some View {
    RoundedRectangle(cornerRadius: Corner.small)
      .fill(.quaternary)
      .overlay {
        if let image { Image(decorative: image, scale: 1).resizable().scaledToFill() }
      }
      .frame(width: 56, height: 56)
      .clipShape(RoundedRectangle(cornerRadius: Corner.small))
      .accessibilityHidden(true)
      .task(id: row) { image = await load(row, Int(56 * scale)) }
  }
}
