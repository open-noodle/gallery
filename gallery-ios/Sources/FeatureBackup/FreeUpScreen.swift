import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

// Free up space (33): the cutoff, what stays, what was found, and the removal. The confirmation names iCloud and Recently
// Deleted (33.5); the system asks again before anything goes.

struct FreeUpScreen: View {
  let model: BackupModel
  @State private var isAsking = false
  @Environment(\.strings) private var tr

  private var freeUp: FreeUpModel { model.freeUp }

  var body: some View {
    @Bindable var freeUp = self.freeUp
    List {
      Section { Text(tr(S.free_up_space_description)).foregroundStyle(.secondary) }
      Section(tr(S.cutoff_date_description)) {
        ForEach(FreeUpModel.presets, id: \.self) { days in
          Button { freeUp.keep(days: days) } label: {
            HStack {
              Text(Self.preset(days, tr))
              Spacer()
              if freeUp.preset == days { Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityHidden(true) }
            }
          }
          .foregroundStyle(.primary)
          .accessibilityAddTraits(freeUp.preset == days ? .isSelected : [])
          .accessibilityIdentifier("free-up-preset-\(days)")
        }
        DatePicker(tr(S.custom_date), selection: cutoff, in: ...Date(), displayedComponents: .date)
          .accessibilityIdentifier("free-up-date")
      }
      .disabled(freeUp.isBusy)
      Section {
        Toggle(tr(S.keep_favorites), isOn: $freeUp.rules.keepFavorites).accessibilityIdentifier("free-up-favorites")
        Picker(tr(S.keep_on_device), selection: $freeUp.rules.keep) {
          Text("—").tag(FreeUpKeep.nothing)
          Text(tr(S.photos)).tag(FreeUpKeep.photos)
          Text(tr(S.videos)).tag(FreeUpKeep.videos)
        }
        .pickerStyle(.segmented)
        .accessibilityIdentifier("free-up-keep")
        if freeUp.rules.keep != .nothing {
          Text(tr(freeUp.rules.keep == .photos ? S.always_keep_photos_hint : S.always_keep_videos_hint))
            .font(.footnote).foregroundStyle(.secondary)
        }
      } header: {
        Text(tr(S.keep_on_device))
      } footer: {
        Text(tr(S.keep_description))
      }
      .disabled(freeUp.isBusy)
      if !albums.isEmpty {
        Section {
          ForEach(albums) { album in
            Toggle(album.name, isOn: kept(album)).accessibilityIdentifier("free-up-album-\(album.name)")
          }
        } header: {
          Text(freeUp.rules.keptAlbums.isEmpty ? tr(S.keep_albums) : tr.count(S.keep_albums_count, freeUp.rules.keptAlbums.count))
        } footer: {
          Text(tr(S.cleanup_icloud_shared_albums_excluded))
        }
        .disabled(freeUp.isBusy)
      }
      Section { result }
    }
    .formWidth()
    .navigationTitle(tr(S.free_up_space))
    .inlineTitle()
    .pageColor()
    .keepsScreenOn()
    .task(id: albums.count) { freeUp.albumsKnown(albums) }
    .alert(tr(S.cleanup_confirm_prompt_title), isPresented: $isAsking) {
      Button(tr(S.cancel), role: .cancel) {}
      Button(tr(S.delete), role: .destructive) { Task { await freeUp.remove() } }
    } message: {
      Text(tr(S.action_remove_copies_alert))
    }
  }

  /// The user's albums of this device. Recents and smart albums hold everything, iCloud shared albums are never offered.
  private var albums: [DeviceAlbum] { (model.situation.albums ?? []).filter { $0.kind == .user } }

  @ViewBuilder private var result: some View {
    switch freeUp.stage {
    case .choosing:
      Button(tr(S.scan)) { Task { await freeUp.scan() } }
        .button(.main, wide: true)
        .accessibilityIdentifier("free-up-scan")
    case .scanning:
      ProgressView().frame(maxWidth: .infinity)
    case .found(.none):
      Text(tr(S.backup_say_checking)).foregroundStyle(.secondary).accessibilityIdentifier("free-up-checking")
    case let .found(scan?):
      found(scan)
    case let .removing(checked, total):
      ProgressView(value: Double(checked), total: Double(max(total, 1))) {
        Text(tr(S.backup_say_checking))
      }
      .accessibilityIdentifier("free-up-removing")
    case let .done(outcome, skipped):
      VStack(alignment: .leading, spacing: 8) {
        Text(tr.removed(DeviceDeletionOutcome(deleted: outcome.deleted, kept: outcome.keptCount, declined: outcome.declined)))
          .accessibilityIdentifier("free-up-done")
        if skipped.notOnServer > 0 {
          Text(tr.count(S.free_up_space_not_backed_up, skipped.notOnServer)).font(.footnote).foregroundStyle(.secondary)
        }
        if skipped.partsNotUploaded > 0 {
          Text(tr.count(S.free_up_space_parts_kept, skipped.partsNotUploaded)).font(.footnote).foregroundStyle(.secondary)
        }
        if outcome.deleted > 0 { Text(tr(S.free_up_space_recently_deleted)).font(.footnote).foregroundStyle(.secondary) }
      }
      Button(tr(S.scan)) { freeUp.again() }.accessibilityIdentifier("free-up-again")
    }
  }

  @ViewBuilder private func found(_ scan: FreeUpScan) -> some View {
    VStack(alignment: .leading, spacing: 8) {
      if scan.photos.isEmpty {
        Text(tr(S.cleanup_no_assets_found)).foregroundStyle(.secondary)
      } else {
        Text(tr(S.cleanup_found_assets_with_size, [
          "count": .number(scan.photos.count), "size": .text(scan.bytes.formatted(.byteCount(style: .file))),
        ]))
        .font(.headline)
        HStack(spacing: 6) {
          ForEach(scan.photos.prefix(4), id: \.device) { DeviceThumb(row: $0.row, load: model.ports.thumbnail) }
        }
        .accessibilityHidden(true)
      }
      if scan.notOnServer > 0 {
        Text(tr.count(S.free_up_space_not_backed_up, scan.notOnServer)).font(.footnote).foregroundStyle(.secondary)
      }
      if scan.partsNotUploaded > 0 {
        Text(tr.count(S.free_up_space_parts_kept, scan.partsNotUploaded)).font(.footnote).foregroundStyle(.secondary)
      }
    }
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("free-up-found")
    if !scan.photos.isEmpty {
      Button(tr(S.control_bottom_app_bar_delete_from_local)) { isAsking = true }
        .button(.destructive, wide: true)
        .accessibilityIdentifier("free-up-remove")
    }
  }

  private var cutoff: Binding<Date> {
    Binding {
      Date(timeIntervalSince1970: Double(freeUp.rules.before) / 1000)
    } set: {
      freeUp.rules.before = Int64($0.timeIntervalSince1970 * 1000)
    }
  }

  private func kept(_ album: DeviceAlbum) -> Binding<Bool> {
    Binding {
      freeUp.rules.keptAlbums.contains(album.id)
    } set: { isKept in
      if isKept { freeUp.rules.keptAlbums.insert(album.id) } else { freeUp.rules.keptAlbums.remove(album.id) }
    }
  }

  static func preset(_ days: Int, _ tr: Strings) -> String {
    let years = days / 365
    return days >= 365 && days % 365 == 0
      ? "\(years) \(tr(S.cutoff_year, ["count": .number(years)]))" : "\(days) \(tr(S.cutoff_day, ["count": .number(days)]))"
  }
}
