import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

// Live Photos whose photo can be read on this device and whose motion cannot: missing or damaged
// here, which is not iCloud, the network or a full disk. They used to be tried for ever and wait for ever. Now they wait for the
// user, as needing attention: a card of the backup screen, as the photos deleted on the server have, and a page with each of
// them, where the user backs them up without their motion, tries again, or doesn't upload them ("Kept off the server"), all of
// them or some.

/// On the backup screen while there are any.
struct NoMotionCard: View {
  let model: BackupModel
  let count: Int
  let open: () -> Void
  @State private var photos: [StandingPhoto] = []
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 12) {
      VStack(alignment: .leading, spacing: 4) {
        Label {
          Text(tr.count(S.backup_no_motion_title, count)).font(.headline)
        } icon: {
          Image(systemName: "livephoto.slash").foregroundStyle(Tone.warn.color(.orange))
        }
        .accessibilityAddTraits(.isHeader)
        Text(tr(S.backup_no_motion_short)).font(.subheadline).foregroundStyle(.secondary)
      }
      .accessibilityElement(children: .combine)
      if !photos.isEmpty {
        HStack(spacing: 6) {
          ForEach(photos.prefix(DeletedOnServerCard.shown), id: \.device) { DeviceThumb(row: $0.row, load: model.ports.thumbnail) }
          if count > DeletedOnServerCard.shown {
            Text("+\((count - DeletedOnServerCard.shown).formatted(.number.locale(tr.locale.locale)))")
              .font(.subheadline.weight(.semibold)).foregroundStyle(.secondary).padding(.leading, 4)
          }
        }
        .accessibilityHidden(true)
      }
      Button(tr(S.backup_review)) { open() }
        .button(.main, wide: true)
        .accessibilityIdentifier("no-motion-review")
    }
    .padding(.vertical, 6)
    .accessibilityIdentifier("no-motion")
    .task(id: count) { photos = await model.noMotion() ?? [] }
  }
}

/// Each of them with its picture, all chosen at first; the user may leave some out before choosing. One alone also has its
/// choices in its menu.
struct NoMotionScreen: View {
  let model: BackupModel
  let openPhoto: (StandingPhoto) -> Void
  var say: (String) -> Void = { _ in }
  @State private var photos: [StandingPhoto]?
  @State private var chosen: Set<DeviceKey> = []
  @State private var seen: Set<DeviceKey> = []
  @State private var isActing = false
  @Environment(\.strings) private var tr

  var body: some View {
    let picked = (photos ?? []).filter { chosen.contains($0.device) }
    List {
      Section { Text(tr(S.backup_no_motion_text)).foregroundStyle(.secondary) }
      Section {
        if let photos {
          if photos.isEmpty { Text(tr(S.backup_nothing_left)).foregroundStyle(.secondary) }
          ForEach(photos, id: \.device) { photo in
            let isChosen = chosen.contains(photo.device)
            Button { toggle(photo.device) } label: { NoMotionRow(photo: photo, isChosen: isChosen, thumbnail: model.ports.thumbnail) }
              .foregroundStyle(.primary)
              .disabled(isActing)
              .accessibilityAddTraits(isChosen ? .isSelected : [])
              .contextMenu {
                Button(tr(S.open), systemImage: "photo") { openPhoto(photo) }
                Button(tr(S.backup_without_motion), systemImage: "icloud.and.arrow.up") { act { await model.withoutMotion([photo]) } }
                Button(tr(S.backup_try_again), systemImage: "arrow.clockwise") { act { await model.retry([photo]) } }
                if !photo.photoIsOnServer {
                  Button(tr(S.backup_keep_off), systemImage: "icloud.slash") { act { await model.leaveOut([photo]) } }
                }
              }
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
          Button(tr(S.backup_without_motion)) { act { await model.withoutMotion(picked) } }
            .button(.main, wide: true)
            .disabled(isActing || picked.isEmpty)
            .accessibilityIdentifier("without-motion-chosen")
          HStack(spacing: 8) {
            Button(tr(S.backup_try_again)) { act { await model.retry(picked) } }
              .button(.secondary, wide: true)
              .disabled(isActing || picked.isEmpty)
              .accessibilityIdentifier("retry-chosen")
            // A photo the server has already cannot be kept off it.
            Button(tr(S.backup_keep_off)) { act { await model.leaveOut(picked) } }
              .button(.secondary, wide: true)
              .disabled(isActing || !picked.contains { !$0.photoIsOnServer })
              .accessibilityIdentifier("keep-off-chosen")
          }
        }
        .padding(.horizontal, 20).padding(.top, 10).padding(.bottom, 8)
        .frame(maxWidth: 600)
        .frame(maxWidth: .infinity)
        .background(.bar)
      }
    }
    .formWidth()
    .navigationTitle(tr(S.backup_no_motion_page))
    .inlineTitle()
    .pageColor()
    .task(id: model.situation.status?.totals) { await reload() }
  }

  private func toggle(_ key: DeviceKey) {
    if chosen.contains(key) { chosen.remove(key) } else { chosen.insert(key) }
  }

  private func act(_ body: @escaping @MainActor () async -> ChoiceOutcome) {
    guard !isActing else { return }
    isActing = true
    Task {
      say(tr.chosen(await body()))
      isActing = false
      await reload()
    }
  }

  /// What is new is chosen; what the user left out stays so.
  private func reload() async {
    guard let found = await model.noMotion() else { return }
    let keys = Set(found.map(\.device))
    chosen = chosen.intersection(keys).union(keys.subtracting(seen))
    seen = keys
    photos = found
  }
}

private struct NoMotionRow: View {
  let photo: StandingPhoto
  let isChosen: Bool
  let thumbnail: @Sendable (RowKey, Int) async -> CGImage?
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    HStack(spacing: 12) {
      DeviceThumb(row: photo.row, load: thumbnail)
      VStack(alignment: .leading, spacing: 2) {
        Text(photo.name).lineLimit(1).truncationMode(.middle)
        Text(Moments(tr: tr).dayAndTime(photo.createdAt)).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
        if !photo.albums.isEmpty {
          Text(photo.albums.joined(separator: " · ")).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
        }
        if photo.photoIsOnServer { Text(tr(S.backup_no_motion_on_server)).font(.footnote).foregroundStyle(.secondary) }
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
