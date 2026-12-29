import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

/// Before backup was ever on and while no album is chosen: what it does, what iCloud means, then the choice of albums. With one
/// chosen, `StatusView` takes over and offers to turn it on.
struct FirstRunView: View {
  let model: BackupModel
  let chooseAlbums: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    List {
      Section {
        VStack(spacing: 10) {
          Image(systemName: "icloud.and.arrow.up").font(.system(size: 44, weight: .semibold)).foregroundStyle(.tint)
            .accessibilityHidden(true)
          Text(tr(S.backup_first_title)).font(.title2.weight(.bold)).multilineTextAlignment(.center).accessibilityAddTraits(.isHeader)
          Text(tr(S.backup_first_device_text)).foregroundStyle(.secondary).multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 8)
      }
      // Why the photos are needed, and the system's question when the user says so: not before Backup is opened.
      if let access = model.situation.index?.access, access == .limited || !access.canRead {
        PhotoAccessSections(catalog: model.ports.catalog, access: access)
      }
      Section {
        point("square.on.square", S.backup_point_new, S.backup_point_new_text)
        point("wifi", S.backup_point_wifi, S.backup_point_wifi_text)
        point("icloud", S.backup_point_cloud, S.backup_point_cloud_text)
        point("lock.shield", S.backup_point_device_kept, S.backup_point_kept_text_ios)
      }
      // Without access there are no albums to choose from, and allowing it is the one thing to do.
      if model.situation.index?.access.canRead != false {
        Section { MainButton(tr(S.backup_choose), action: chooseAlbums).accessibilityIdentifier("albums") }
      }
    }
    .formWidth()
    .navigationTitle(tr(S.backup_controller_page_backup))
    .inlineTitle()
    .pageColor()
  }

  private func point(_ symbol: String, _ title: StringKey, _ text: StringKey) -> some View {
    Label {
      VStack(alignment: .leading, spacing: 2) {
        Text(tr(title)).font(.headline)
        Text(tr(text)).font(.subheadline).foregroundStyle(.secondary)
      }
    } icon: {
      Image(systemName: symbol).foregroundStyle(.tint)
    }
    .accessibilityElement(children: .combine)
  }
}

/// On or off, over which network, and device albums to server albums.
struct OptionsScreen: View {
  let model: BackupModel
  @Environment(\.strings) private var tr

  var body: some View {
    let settings = model.settings ?? BackupSettings()
    Form {
      Section {
        Toggle(isOn: Binding { settings.isOn } set: { on in Task { await model.turnOn(on) } }) {
          Text(tr(S.backup_this_device))
          Text(tr(settings.isOn ? S.backup_this_phone_on : S.backup_this_phone_off))
        }
        .accessibilityIdentifier("on")
      }
      Section {
        Toggle(isOn: rule(\.photosOnCellular, settings)) {
          Text(tr(S.network_requirement_photos_upload))
        }
        .accessibilityIdentifier("photos-cellular")
        Toggle(isOn: rule(\.videosOnCellular, settings)) {
          Text(tr(S.network_requirement_videos_upload))
        }
        .accessibilityIdentifier("videos-cellular")
      } header: {
        Text(tr(S.network_requirements))
      } footer: {
        Text(tr(S.backup_cellular_footer))
      }
      Section {
        Toggle(isOn: Binding { model.skipsShared ?? false } set: { skip in Task { await model.skipShared(skip) } }) {
          Text(tr(S.backup_skip_shared))
          Text(tr(S.backup_skip_shared_sub))
        }
        .disabled(model.skipsShared == nil)
        .accessibilityIdentifier("skip-shared")
      }
      if model.ports.albumSync != nil { AlbumSyncSection(model: model, settings: settings) }
    }
    .formWidth()
    .navigationTitle(tr(S.backup_options))
    .inlineTitle()
    .pageColor()
  }

  private func rule(_ path: WritableKeyPath<NetworkRules, Bool>, _ settings: BackupSettings) -> Binding<Bool> {
    Binding {
      settings.rules[keyPath: path]
    } set: { value in
      var new = settings
      new.rules[keyPath: path] = value
      Task { await model.choose(new) }
    }
  }
}

/// Flutter's "Backup Albums Synchronization": the switch, and "Organize into albums" while it is on.
struct AlbumSyncSection: View {
  let model: BackupModel
  let settings: BackupSettings
  @Environment(\.strings) private var tr

  private var isRunning: Bool { model.albumSync == .running }

  var body: some View {
    Section {
      Toggle(isOn: Binding { settings.syncAlbums } set: { on in Task { await model.syncAlbums(on) } }) {
        Text(tr(S.sync_albums))
        Text(tr(S.sync_upload_album_setting_subtitle))
      }
      .accessibilityIdentifier("sync-albums")
      if settings.syncAlbums {
        Button {
          Task { await model.organizeAlbums() }
        } label: {
          HStack {
            VStack(alignment: .leading, spacing: 2) {
              Text(tr(S.organize_into_albums))
              Text(tr(S.organize_into_albums_description)).font(.subheadline).foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            if isRunning {
              ProgressView()
            } else {
              Image(systemName: "arrow.triangle.2.circlepath").foregroundStyle(.secondary).accessibilityHidden(true)
            }
          }
          .contentShape(Rectangle())
        }
        .disabled(model.isAway || isRunning)
        .accessibilityIdentifier("organize")
      }
    } header: {
      Text(tr(S.backup_albums_sync))
    } footer: {
      if let note { Text(note).accessibilityIdentifier("album-sync-note") }
    }
  }

  /// Why it cannot run, or why it did not. A pass that went well says nothing, as in Flutter.
  private var note: String? {
    if model.isAway { return settings.syncAlbums ? tr(S.backup_verify_offline) : nil }
    switch model.albumSync {
    case .refused(.checking): return tr(S.backup_say_checking)
    case .refused(.signedOut), .refused(.signedOutByServer): return nil
    case .refused, .failed(away: true): return tr(S.backup_verify_offline)
    case .failed(away: false): return tr(S.errors_something_went_wrong)
    case .idle, .running, .done: return nil
    }
  }
}

/// "Check every photo". It goes on when the page is left.
struct VerifyScreen: View {
  let model: BackupModel
  @Environment(\.strings) private var tr

  private var total: Int { model.situation.status?.totals.map { $0.total + $0.notSupported + $0.shared } ?? 0 }

  var body: some View {
    List {
      switch model.verify {
      case .idle: before
      case let .refused(reason):
        Section { Notice(tr(S.backup_verify_not_done), .problem); Text(why(reason)).foregroundStyle(.secondary) }
        before
      case let .running(checked):
        Section {
          VStack(spacing: 10) {
            if let checked {
              Text(checked.formatted(.number.locale(tr.locale.locale))).font(.largeTitle.weight(.bold)).monospacedDigit()
              Text(tr.count(S.backup_verify_of, max(total, checked))).foregroundStyle(.secondary)
              ProgressView(value: Double(checked), total: Double(max(total, checked, 1)))
            } else {
              Text(tr(S.backup_verify_syncing))
              ProgressView()
            }
            Text(tr(S.backup_verify_leave)).font(.footnote).foregroundStyle(.secondary)
          }
          .frame(maxWidth: .infinity)
          .accessibilityElement(children: .combine)
        }
      case let .done(result): results(result)
      }
    }
    .formWidth()
    .navigationTitle(tr(S.backup_check))
    .inlineTitle()
    .pageColor()
  }

  @ViewBuilder private var before: some View {
    Section {
      Text(tr(S.backup_verify_lead))
      MainButton(tr(S.backup_verify_start)) { model.startVerify() }.disabled(total == 0).accessibilityIdentifier("start")
    } footer: {
      if total == 0 { Text(tr(S.backup_nothing_chosen)) }
    }
  }

  private func why(_ reason: BackupReason) -> String {
    switch reason {
    case .offline, .serverUnreachable, .notThisServer: tr(S.backup_verify_offline)
    case .noPhotoAccess: tr(S.backup_detail_device_no_access)
    case .cannotReadServer: tr(S.backup_detail_cannot_read)
    default: tr(S.backup_verify_stopped)
    }
  }

  private static let order: [VerifyGroup] = [
    .backedUp, .backedUpOtherVideo, .backedUpNotCheckable, .missing, .unreadable, .notHashed, .needsAttention, .keptAsDuplicate,
    .inServerTrash, .shared, .notSupported,
  ]

  /// How many are backed up, of how many should be.
  static func safe(_ counts: [VerifyGroup: Int]) -> (safe: Int, all: Int) {
    (
      (counts[.backedUp] ?? 0) + (counts[.backedUpNotCheckable] ?? 0),
      counts.values.reduce(0, +) - (counts[.notSupported] ?? 0) - (counts[.shared] ?? 0)
    )
  }

  @ViewBuilder private func results(_ result: VerifyResult) -> some View {
    let (safe, all) = Self.safe(result.counts)
    Section {
      Text(safe == all ? tr.count(S.backup_verify_all, all) : tr(S.backup_verify_some, ["safe": .number(safe), "count": .number(all)]))
        .font(.title3.weight(.semibold))
        .accessibilityIdentifier("result")
      Text(tr(S.backup_detail_checked, ["time": .text(Moments(tr: tr).past(result.checkedAt, model.ports.now()))])).foregroundStyle(.secondary)
    }
    Section {
      ForEach(Self.order.filter { result.counts[$0] != nil }, id: \.self) { group in
        let words = tr.words(group)
        LabeledContent {
          Text((result.counts[group] ?? 0).formatted(.number.locale(tr.locale.locale)))
        } label: {
          Text(words.title)
          Text(words.sub)
        }
        .accessibilityIdentifier("result-\(group.rawValue)")
      }
      if let missing = result.photos[.missing], !missing.isEmpty {
        Button(tr(S.backup_now)) {
          Task { await model.uploadMissing(missing) }
        }
        .accessibilityIdentifier("upload-missing")
      }
    }
    if result.resynced { Section { Text(tr(S.backup_verify_disagreed)).foregroundStyle(.secondary) } }
    Section { Button(tr(S.backup_verify_again)) { model.startVerify() } }
  }
}

/// When backup ran without a screen, and how it ended.
struct RunsScreen: View {
  let model: BackupModel
  @Environment(\.strings) private var tr

  var body: some View {
    let moments = Moments(tr: tr), now = model.ports.now()
    List {
      if let good = model.situation.report.goodAt {
        Section { LabeledContent(tr(S.backup_last_complete), value: moments.past(good, now)) }
      }
      Section {
        ForEach(model.situation.report.runs) { run in
          VStack(alignment: .leading, spacing: 2) {
            Text("\(tr.name(run.kind)): \(tr.how(run.end))")
            Text(moments.past(run.beganAt, now)).font(.footnote).foregroundStyle(.secondary)
            if run.uploaded + run.handed > 0 {
              Text(tr.count(S.backup_photos, run.uploaded + run.handed)).font(.footnote).foregroundStyle(.secondary)
            }
          }
          .accessibilityElement(children: .combine)
        }
      }
    }
    .formWidth()
    .navigationTitle(tr(S.backup_runs))
    .inlineTitle()
    .pageColor()
  }
}

/// What is on its way now, with its progress, and what failed with why.
struct UploadsScreen: View {
  let model: BackupModel
  @Environment(\.strings) private var tr

  var body: some View {
    let running = model.situation.status?.running ?? []
    List {
      Section(tr(S.uploading)) {
        if running.isEmpty { Text(tr(S.backup_nothing_left)).foregroundStyle(.secondary) }
        SteadyUploads(running: running)
      }
      if let totals = model.situation.status?.totals, totals.troubled > 0 {
        Section {
          NavigationLink(value: BackupRoute.photos(.failed)) {
            LabeledContent(tr(S.errors_text), value: totals.troubled.formatted(.number.locale(tr.locale.locale)))
          }
          Button(tr(S.backup_try_all)) { Task { await model.retryFailed() } }.accessibilityIdentifier("try-all")
        }
      }
    }
    .formWidth()
    .navigationTitle(tr(S.upload_details))
    .inlineTitle()
    .pageColor()
    .keepsScreenOn()
  }
}

/// The photos of one group, the newest first, with where they are, when, their checksum and why. Those in the
/// server's trash say which copy is there and can be restored or kept off the server for good, all at once or one by one; those
/// kept off can be let go again, and those others share can be backed up all the same.
struct PhotosScreen: View {
  let model: BackupModel
  let group: BackupGroup
  let openPhoto: (StandingPhoto) -> Void
  var say: (String) -> Void = { _ in }
  @State private var photos: [StandingPhoto]?
  @State private var next: BackupCursor?
  @State private var isEnded = false
  @State private var isActing = false
  /// Of those others share: just asked for, until the list says so.
  @State private var asking = Set<DeviceKey>()
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    List {
      Section { Text(tr.lead(group)).foregroundStyle(.secondary) }
      if group == .failed, (photos?.count ?? 0) > 0 {
        Section { Button(tr(S.backup_try_all)) { Task { await model.retryFailed() } }.accessibilityIdentifier("try-all") }
      }
      if group == .trash, let photos, !photos.isEmpty {
        Section {
          if !trashedAssets(photos).isEmpty {
            MainButton(tr(S.backup_restore_from_trash), isBusy: isActing) { restore(nil) }
              .disabled(isActing || model.isAway)
              .accessibilityIdentifier("restore-all")
          }
          Button(tr(S.backup_keep_off)) { choose { await model.keepOff(nil) } }
            .button(.secondary, wide: true)
            .listRowInsets(EdgeInsets())
            .listRowBackground(Color.clear)
            .disabled(isActing)
            .accessibilityIdentifier("keep-off-all")
        }
      }
      if group == .keptOff, let photos, !photos.isEmpty {
        Section {
          MainButton(tr(S.backup_allow_all_again), isBusy: isActing) { choose { await model.allowAgain(nil) } }
            .disabled(isActing)
            .accessibilityIdentifier("allow-all")
        }
      }
      Section {
        if let photos {
          if photos.isEmpty, isEnded { Text(tr(S.backup_nothing_left)).foregroundStyle(.secondary) }
          ForEach(photos, id: \.device) { photo in
            row(photo)
              .onAppear { if photo.device == photos.last?.device { Task { await more() } } }
              .swipeActions(edge: .trailing) {
                if photo.trashed != nil {
                  Button(tr(S.restore), systemImage: "arrow.uturn.backward") { restore([photo]) }.tint(accent.color)
                }
                if group == .trash {
                  Button(tr(S.backup_keep_off), systemImage: "icloud.slash") { choose { await model.keepOff([photo]) } }
                }
                if group == .keptOff {
                  Button(tr(S.backup_allow_again), systemImage: "icloud.and.arrow.up") {
                    choose { await model.allowAgain([photo]) }
                  }
                  .tint(accent.color)
                }
                if group == .shared, !isAsked(photo) {
                  Button(tr(S.backup_after_all), systemImage: "icloud.and.arrow.up") { upload(photo) }.tint(accent.color)
                }
              }
              .contextMenu {
                if photo.trashed != nil {
                  Button(tr(S.restore), systemImage: "arrow.uturn.backward") { restore([photo]) }
                }
                if group == .trash {
                  Button(tr(S.backup_keep_off), systemImage: "icloud.slash") { choose { await model.keepOff([photo]) } }
                }
                if group == .keptOff {
                  Button(tr(S.backup_allow_again), systemImage: "icloud.and.arrow.up") {
                    choose { await model.allowAgain([photo]) }
                  }
                }
                if group == .shared, !isAsked(photo) {
                  Button(tr(S.backup_after_all), systemImage: "icloud.and.arrow.up") { upload(photo) }
                }
              }
          }
        } else {
          ProgressView().frame(maxWidth: .infinity)
        }
      }
    }
    .formWidth()
    .navigationTitle(tr.title(group))
    .inlineTitle()
    .pageColor()
    .task(id: version) { await reload() }
  }

  private struct Version: Equatable {
    var totals: BackupTotals?
    var isRunning = false
  }

  /// An upload that was asked for and failed changes no total: the end of the run says it.
  private var version: Version {
    let status = model.situation.status
    return Version(totals: status?.totals, isRunning: group == .shared && status?.running.isEmpty == false)
  }

  @ViewBuilder private func row(_ photo: StandingPhoto) -> some View {
    if group == .shared {
      // Two buttons in one row: each needs a style of its own, or a tap anywhere is a tap on both.
      VStack(alignment: .leading, spacing: 8) {
        Button { openPhoto(photo) } label: {
          PhotoRow(photo: photo, asked: isAsked(photo) ? tr.asked(isAway: model.isAway) : [])
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        if !isAsked(photo) {
          Button(tr(S.backup_after_all)) { upload(photo) }
            .buttonStyle(.borderless)
            .tint(accent.color)
            .accessibilityIdentifier("upload:\(photo.name)")
        }
      }
    } else {
      Button { openPhoto(photo) } label: { PhotoRow(photo: photo, showsChecksum: group != .trash) }
        .foregroundStyle(.primary)
    }
  }

  private func isAsked(_ photo: StandingPhoto) -> Bool {
    asking.contains(photo.device) || photo.standing == .shared && photo.reason != nil
  }

  /// Nil: all of the group.
  private func restore(_ chosen: [StandingPhoto]?) {
    guard !isActing else { return }
    isActing = true
    Task {
      let outcome = if let chosen { await model.restore(chosen) } else { await model.restoreAll() }
      say(tr.restored(outcome))
      isActing = false
      await reload()
    }
  }

  /// It leaves the group once the server has it.
  private func upload(_ photo: StandingPhoto) {
    asking.insert(photo.device)
    Task {
      await model.upload([photo])
      await reload()
      asking.remove(photo.device)
    }
  }

  private func choose(_ body: @escaping @MainActor () async -> ChoiceOutcome) {
    guard !isActing else { return }
    isActing = true
    Task {
      say(tr.chosen(await body()))
      isActing = false
      await reload()
    }
  }

  private func reload() async {
    var found: [StandingPhoto] = [], cursor: BackupCursor?
    repeat {
      guard let (page, after) = try? await model.photos(group, after: cursor) else { return }
      found += page
      cursor = after
    } while cursor != nil && found.count < max(photos?.count ?? 0, 30)
    photos = found
    next = cursor
    isEnded = cursor == nil
  }

  /// Until something came: a page may hold none of this group.
  private func more() async {
    while let after = next {
      guard let (page, cursor) = try? await model.photos(group, after: after) else { return }
      next = cursor
      isEnded = cursor == nil
      photos = (photos ?? []) + page
      if !page.isEmpty { return }
    }
  }
}

private struct PhotoRow: View {
  let photo: StandingPhoto
  var showsChecksum = true
  /// The user asked for its upload: what is said of that, instead of a reason.
  var asked: [String] = []
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 2) {
      Text(photo.name).lineLimit(1).truncationMode(.middle)
      Text(([Moments(tr: tr).dayAndTime(photo.createdAt)] + photo.albums).joined(separator: " · "))
        .font(.footnote).foregroundStyle(.secondary)
      ForEach(asked, id: \.self) { Text($0).font(.footnote).foregroundStyle(.secondary) }
      if asked.isEmpty, let reason = photo.reason {
        Text(tr.short(reason)).font(.footnote).foregroundStyle(isQuiet(reason) ? Color.secondary : .red)
        if let long = tr.long(reason) { Text(long).font(.footnote).foregroundStyle(.secondary) }
      }
      if let trashed = photo.trashed { Text(tr.trashed(trashed)).font(.footnote).foregroundStyle(.secondary) }
      if showsChecksum, let sha1 = photo.sha1 {
        Text("SHA-1 " + sha1.map { String(format: "%02x", $0) }.joined())
          .font(.caption2.monospaced()).foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle)
          .environment(\.layoutDirection, .leftToRight)
      }
    }
    .accessibilityElement(children: .combine)
  }

  private func isQuiet(_ reason: PhotoReason) -> Bool {
    switch reason {
    case .next, .video, .hashing, .inCloud: true
    default: false
    }
  }
}
