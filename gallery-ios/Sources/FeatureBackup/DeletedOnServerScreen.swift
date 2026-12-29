import CoreAPI
import CoreGraphics
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

// Photos deleted on the server that are still on this device. A card of the backup screen, never a popup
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
  let open: () -> Void
  @State private var photos: [DeletedOnServer] = []
  @Environment(\.strings) private var tr

  /// Pictures shown on the card; the rest are a number.
  static let shown = 4

  var body: some View {
    VStack(alignment: .leading, spacing: 12) {
      VStack(alignment: .leading, spacing: 4) {
        Label {
          Text(tr.count(S.backup_deleted_on_server_title, count)).font(.headline)
        } icon: {
          Image(systemName: "trash").foregroundStyle(Tone.warn.color(.orange))
        }
        .accessibilityAddTraits(.isHeader)
        Text(tr(S.backup_deleted_on_server_short)).font(.subheadline).foregroundStyle(.secondary)
      }
      .accessibilityElement(children: .combine)
      if !photos.isEmpty {
        HStack(spacing: 6) {
          ForEach(photos.prefix(Self.shown), id: \.device) { DeviceThumb(row: $0.row, load: model.ports.thumbnail) }
          if count > Self.shown {
            Text("+\((count - Self.shown).formatted(.number.locale(tr.locale.locale)))")
              .font(.subheadline.weight(.semibold)).foregroundStyle(.secondary).padding(.leading, 4)
          }
        }
        .accessibilityHidden(true)
      }
      Button(tr(S.backup_review)) { open() }
        .button(.main, wide: true)
        .accessibilityIdentifier("deleted-on-server-review")
    }
    .padding(.vertical, 6)
    .accessibilityIdentifier("deleted-on-server")
    .task(id: count) { photos = await model.deletedOnServer() ?? [] }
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
    .safeAreaInset(edge: .bottom) {
      if let photos, !photos.isEmpty {
        VStack(spacing: 8) {
          Text(tr(S.selected_count, ["count": .number(picked.count)])).font(.footnote).foregroundStyle(.secondary)
          Button(tr(S.control_bottom_app_bar_delete_from_local)) { act { await actions.delete(Set(picked)) } }
            .button(.destructive, wide: true)
            .disabled(isActing || picked.isEmpty)
            .accessibilityIdentifier("delete-chosen")
          Button(tr(S.backup_keep_on_device)) { act { await actions.keep(Set(picked)) } }
            .button(.secondary, wide: true)
            .disabled(isActing || picked.isEmpty)
            .accessibilityIdentifier("keep-chosen")
        }
        .padding(.horizontal, 20).padding(.top, 10).padding(.bottom, 8)
        .frame(maxWidth: 600)
        .frame(maxWidth: .infinity)
        .background(.bar)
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

/// Always the same size, whether there is a picture yet or not. Never fetches a photo from iCloud: one that is only there shows
/// the small picture the library keeps of it.
struct DeviceThumb: View {
  let row: RowKey?
  let load: @Sendable (RowKey, Int) async -> CGImage?
  /// Whose it is: a row that takes the next photo (`UploadSlots`) must not show the last one's beside its name.
  @State private var loaded: (row: RowKey, image: CGImage)?
  @Environment(\.displayScale) private var scale

  var body: some View {
    RoundedRectangle(cornerRadius: Corner.small)
      .fill(.quaternary)
      .overlay {
        if let loaded, loaded.row == row { Image(decorative: loaded.image, scale: 1).resizable().scaledToFill() }
      }
      .frame(width: 56, height: 56)
      .clipShape(RoundedRectangle(cornerRadius: Corner.small))
      .accessibilityHidden(true)
      .task(id: row) {
        guard let row, let image = await load(row, Int(56 * scale)), !Task.isCancelled else { return }
        loaded = (row, image)
      }
  }
}
