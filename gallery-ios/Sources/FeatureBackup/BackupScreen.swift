import CoreAPI
import CoreGraphics
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Where the backup screens lead.
public enum BackupRoute: Hashable, Sendable {
  case albums, options, verify, runs, uploads
  case photos(BackupGroup)
  /// Deleted on the server, still on this device.
  case deletedOnServer
  /// Live Photos whose motion cannot be read on this device.
  case noMotion
  /// Free up space.
  case freeUp
  /// What the app may see of this device's photos, and how to change it.
  case photoAccess
  /// The photos of an album of this device.
  case album(id: String, name: String)
}

/// What the app does for these screens: show an album's or a photo's place elsewhere.
public struct BackupLinks {
  /// The photos of an album of this device, by its id and name: pushed here, so that Back leads to the choice.
  let albumPage: (String, String) -> AnyView
  let openPhoto: (StandingPhoto) -> Void
  let signIn: () -> Void
  let approveNetwork: () -> Void
  /// A toast of the app's, as after a restore from the server's trash.
  let say: (String) -> Void
  /// Closes the screens where they came as a sheet; nil: no Close button.
  let close: (() -> Void)?

  public init(
    albumPage: @escaping (String, String) -> AnyView, openPhoto: @escaping (StandingPhoto) -> Void,
    signIn: @escaping () -> Void = {}, approveNetwork: @escaping () -> Void = {}, say: @escaping (String) -> Void = { _ in },
    close: (() -> Void)? = nil
  ) {
    self.close = close
    self.say = say
    self.albumPage = albumPage
    self.openPhoto = openPhoto
    self.signIn = signIn
    self.approveNetwork = approveNetwork
  }
}

/// Backup, as one sentence that is true, what is in its way, and what there is to look at. For a navigation
/// stack of the app's.
public struct BackupScreen: View {
  @State private var model: BackupModel
  @State private var path: [BackupRoute] = []
  private let links: BackupLinks
  @Environment(\.strings) private var tr

  public init(_ model: BackupModel, links: BackupLinks) {
    _model = State(initialValue: model)
    self.links = links
  }

  public var body: some View {
    NavigationStack(path: $path) {
      content
        .navigationDestination(for: BackupRoute.self) { route in destination(route) }
        .toolbar {
          if let close = links.close {
            ToolbarItem(placement: .cancellationAction) {
              Button(tr(S.close), systemImage: "xmark", role: .cancel, action: close).accessibilityIdentifier("backup-close")
            }
          }
        }
    }
    .task { await model.follow() }
  }

  @ViewBuilder private var content: some View {
    let said = model.said
    if said.kind == .notSetUp {
      FirstRunView(model: model) { path.append(.albums) }
    } else {
      StatusView(model: model, said: said, links: links) { path.append($0) }
    }
  }

  @ViewBuilder private func destination(_ route: BackupRoute) -> some View {
    switch route {
    case .albums:
      AlbumSelectionScreen(model.ports.catalog, AlbumSelectionModel(model.ports.catalog, model.account ?? none)) {
        path.append(.album(id: $0.id, name: $0.name))
      }
        // New choices get their server albums, as when Flutter's page is left.
        .onDisappear { Task { await model.albumsChosen() } }
    case .options: OptionsScreen(model: model)
    case .verify: VerifyScreen(model: model)
    case .runs: RunsScreen(model: model)
    case .uploads: UploadsScreen(model: model)
    case let .photos(group): PhotosScreen(model: model, group: group, openPhoto: links.openPhoto, say: links.say)
    case .deletedOnServer: DeletedOnServerScreen(model: model, say: links.say)
    case .noMotion: NoMotionScreen(model: model, openPhoto: links.openPhoto, say: links.say)
    case .freeUp: FreeUpScreen(model: model)
    case .photoAccess: PhotoAccessScreen(model.ports.catalog)
    case let .album(id, name): links.albumPage(id, name)
    }
  }

  private var none: AccountKey { AccountKey(userId: RemoteId(high: 0, low: 0), local: "") }
}

// The status

struct StatusView: View {
  let model: BackupModel
  let said: Said
  let links: BackupLinks
  let open: (BackupRoute) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    List {
      Section { Hero(model: model, said: said, open: open) }
      ForEach(model.problems, id: \.self) { problem in
        Section { ProblemCard(problem: problem, model: model, links: links) }
      }
      if let deleted = model.situation.status?.totals?.deletedOnServer, deleted > 0,
        ![.noPhotoAccess, .signedOut, .sessionEnded].contains(said.kind)
      {
        Section { DeletedOnServerCard(model: model, count: deleted) { open(.deletedOnServer) } }
      }
      if let motion = model.situation.status?.totals?.noMotion, motion > 0,
        ![.noPhotoAccess, .signedOut, .sessionEnded].contains(said.kind)
      {
        Section { NoMotionCard(model: model, count: motion) { open(.noMotion) } }
      }
      if !(model.situation.status?.running ?? []).isEmpty {
        Section(tr(S.backup_on_their_way)) {
          SteadyUploads(running: model.situation.status?.running ?? [], thumbnail: model.ports.thumbnail)
          Button(tr(S.upload_details)) { open(.uploads) }.accessibilityIdentifier("uploads")
        }
      }
      if let totals = model.situation.status?.totals, ![.noPhotoAccess, .signedOut, .sessionEnded].contains(said.kind) {
        let groups = BackupGroup.allCases.filter { count($0, totals) > 0 }
        if !groups.isEmpty {
          Section {
            ForEach(groups, id: \.self) { group in
              Button { open(.photos(group)) } label: {
                HStack {
                  VStack(alignment: .leading, spacing: 2) {
                    Text(tr.title(group))
                    Text(tr.sub(group)).font(.footnote).foregroundStyle(.secondary)
                  }
                  Spacer(minLength: 8)
                  Text(count(group, totals).formatted(.number.locale(tr.locale.locale))).foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .combine)
              }
              .foregroundStyle(.primary)
              .accessibilityIdentifier("group-\(group.rawValue)")
            }
          }
        }
      }
      Section {
        Button { open(.albums) } label: {
          LabeledContent(tr(S.backup_what), value: albumsLine)
        }
        .foregroundStyle(.primary)
        .accessibilityIdentifier("albums")
        Button { open(.photoAccess) } label: {
          LabeledContent(tr(S.backup_access_title), value: accessLine)
        }
        .foregroundStyle(.primary)
        .accessibilityIdentifier("photo-access")
        Button(tr(S.backup_options)) { open(.options) }.accessibilityIdentifier("options")
        Button(tr(S.backup_check)) { open(.verify) }.accessibilityIdentifier("verify")
        if !model.situation.report.runs.isEmpty { Button(tr(S.backup_runs)) { open(.runs) }.accessibilityIdentifier("runs") }
        if model.freeUp.isOffered { Button(tr(S.free_up_space)) { open(.freeUp) }.accessibilityIdentifier("free-up") }
      }
      if let line = closedLine {
        Section {
          Label(line, systemImage: model.closed == .on ? "arrow.up.circle" : "info.circle")
            .font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("closed")
        }
      }
    }
    .formWidth()
    .navigationTitle(tr(S.backup_controller_page_backup))
    .inlineTitle()
    .pageColor()
    .animation(policy.fade(Motion.base), value: said.kind)
    .keepsScreenOn()
  }

  /// How much of this device's photos the app sees; nothing until that is known or asked.
  private var accessLine: String {
    switch model.situation.index?.access {
    case .full: tr(S.all_photos)
    case .limited: tr(S.selected)
    case .denied, .restricted: tr(S.none)
    case .notAsked, nil: ""
    }
  }

  /// What the upload extension does while the app is closed; nothing where it is not offered or backup says why itself.
  private var closedLine: String? {
    switch model.closed {
    case .none: nil
    case .on: tr(S.backup_closed_on)
    case .oldSystem: tr(S.backup_closed_old_system)
    case .oldServer: tr(S.backup_closed_old_server)
    case .cannotSendHere: tr(S.backup_closed_cannot_send)
    }
  }

  private var albumsLine: String {
    let chosen = model.situation.chosen
    guard let first = chosen.first else { return tr(S.backup_nothing_chosen) }
    return chosen.count == 1 ? first.name : "\(first.name) +\(chosen.count - 1)"
  }
}

extension Tone {
  func color(_ accent: Color) -> Color {
    switch self {
    case .good: .green
    case .busy: accent
    case .quiet: .secondary
    case .warn: .orange
    case .bad: .red
    }
  }
}

extension Said {
  var symbol: String {
    switch kind {
    case .loading, .looking, .checking: "arrow.triangle.2.circlepath.icloud"
    case .signedOut, .sessionEnded: "person.crop.circle.badge.xmark"
    case .notSetUp, .uploading, .handed: "icloud.and.arrow.up"
    case .off, .away, .awayWaiting, .awaySince, .awayDone, .quotaFull, .serverTrouble, .wrongServer: "icloud.slash"
    case .noPhotoAccess, .onlyPicked, .nothingChosen, .empty: "photo.on.rectangle"
    case .deviceFull: "externaldrive.badge.exclamationmark"
    case .localNetwork, .newNetwork: "wifi.router"
    case .cannotRead: "arrow.down.app"
    case .indexFailed, .unread, .failed: "exclamationmark.circle"
    case .noMotion: "livephoto.slash"
    case .wiFi, .partWiFi: "wifi.slash"
    case .stale: "clock.arrow.circlepath"
    case .preparing: "hourglass"
    case .queued: "clock"
    case .inCloud: "icloud.and.arrow.down"
    case .confirming: "checkmark.icloud"
    case .some, .kept, .done, .trashed: "checkmark.circle.fill"
    }
  }
}

private struct Hero: View {
  let model: BackupModel
  let said: Said
  let open: (BackupRoute) -> Void
  @State private var isBusy = false
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent
  @Environment(\.dynamicTypeSize) private var type

  var body: some View {
    let now = model.situation.now
    VStack(spacing: 12) {
      Image(systemName: said.symbol)
        .font(.system(size: 44, weight: .semibold))
        .foregroundStyle(said.kind.tone.color(accent.color))
        .accessibilityHidden(true)
      Text(tr.sentence(said, now))
        .font(.title3.weight(.semibold))
        .multilineTextAlignment(.center)
        .accessibilityIdentifier("sentence")
        .accessibilityAddTraits(.isHeader)
      if let detail = tr.detail(said, now, carriesOn: model.situation.carriesOn) {
        Text(detail).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center).accessibilityIdentifier("detail")
      }
      // On a line of its own, kept while uploading: beside the sentence it wrapped and unwrapped as the number changed, and
      // it came and went whenever the speed fell to nothing for a moment. Either way the card jumped.
      if said.kind == .uploading {
        let speed = speed
        Text(speed > 0 ? tr(S.backup_speed, ["speed": .text(Int64(speed).formatted(.byteCount(style: .file)))]) : " ")
          .font(.subheadline.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1)
          .accessibilityHidden(speed == 0)
          .accessibilityIdentifier("speed")
      }
      if let progress = said.progress, said.kind.tone != .good {
        ProgressView(value: progress).accessibilityLabel(tr.sentence(said, now))
      }
      if let reach = reach(said, model.situation.status) {
        // As many lines for every month, or the page would move from one to the next.
        Text(tr.reach(reach))
          .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
          .lineLimit(type.isAccessibilitySize ? 2 : 1, reservesSpace: true).minimumScaleFactor(0.7)
          .accessibilityIdentifier("reach")
      }
      if let remedy = said.remedy {
        Button {
          Task {
            isBusy = true
            await act(remedy)
            isBusy = false
          }
        } label: {
          Text(tr.label(remedy))
        }
        .button(.main, wide: true)
        .disabled(isBusy)
        .accessibilityIdentifier("remedy-\(remedy.rawValue)")
      }
      if case .inFront = model.begun { Text(tr(S.backup_detail_keep_open)).font(.footnote).foregroundStyle(.secondary) }
    }
    .frame(maxWidth: .infinity)
    .padding(.vertical, 8)
    .accessibilityElement(children: .contain)
  }

  private var speed: Double { model.situation.status?.running.reduce(0) { $0 + $1.speed } ?? 0 }

  private func act(_ remedy: Remedy) async {
    switch remedy {
    case .turnOn: await model.turnOn(true)
    case .backUpNow: await model.backUpNow()
    case .tryNow: await model.tryNow()
    case .chooseAlbums: open(.albums)
    case .options: open(.options)
    case .seeFailed: open(.photos(.failed))
    case .seeTrash: open(.photos(.trash))
    }
  }
}

private struct ProblemCard: View {
  let problem: Problem
  let model: BackupModel
  let links: BackupLinks
  @Environment(\.strings) private var tr

  var body: some View {
    let words = tr.words(problem, model.situation)
    VStack(alignment: .leading, spacing: 6) {
      Notice(words.title, problem.isBad ? .problem : .warning)
        .font(.headline)
      Text(words.text).font(.subheadline).foregroundStyle(.secondary)
      if let button = words.button {
        Button(button) { Task { await fix() } }.accessibilityIdentifier("fix-\(problem.rawValue)")
      }
    }
    .accessibilityIdentifier("problem-\(problem.rawValue)")
  }

  private func fix() async {
    switch problem {
    case .signedOut: links.signIn()
    case .noPhotos: await model.ports.catalog.requestAccess()
    case .onlyPicked: await model.ports.catalog.pickMore()
    case .newNetwork: links.approveNetwork()
    case .server, .storageFull, .index: await model.tryNow()
    case .notices: await model.ports.device.askForNotices()
    case .localNetwork, .backgroundRefresh, .updateApp, .heldPart, .quota: model.ports.device.openSettings()
    case .wrongServer, .lowPower: break
    }
  }
}

/// What is on its way, in rows that keep their places (`UploadSlots`): the list does not move while a backup runs.
struct SteadyUploads: View {
  let running: [RunningUpload]
  let thumbnail: @Sendable (RowKey, Int) async -> CGImage?
  @State private var slots = UploadSlots()

  var body: some View {
    ForEach(slots.slots) { RunningRow(upload: $0.upload, isDone: $0.isDone, thumbnail: thumbnail) }
      .onChange(of: running, initial: true) { slots.show(running) }
  }
}

/// A photo's small picture beside what is said of it; above it where the text is so large that it needs the whole width.
struct PictureRow<Lines: View>: View {
  let row: RowKey?
  let load: @Sendable (RowKey, Int) async -> CGImage?
  @ViewBuilder let lines: Lines
  @Environment(\.dynamicTypeSize) private var type

  var body: some View {
    let layout = type.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 12))
    layout {
      DeviceThumb(row: row, load: load)
      lines
    }
  }
}

/// A picture and always four lines, whatever the step, so that a row does not grow or shrink as its upload goes on.
struct RunningRow: View {
  let upload: RunningUpload
  var isDone = false
  let thumbnail: @Sendable (RowKey, Int) async -> CGImage?
  @Environment(\.strings) private var tr

  var body: some View {
    PictureRow(row: upload.row, load: thumbnail) { lines }.accessibilityElement(children: .combine)
  }

  private var lines: some View {
    VStack(alignment: .leading, spacing: 4) {
      HStack(spacing: 6) {
        Text(upload.name).lineLimit(1).truncationMode(.middle)
        Spacer(minLength: 0)
        if isDone { Image(systemName: "checkmark.circle.fill").foregroundStyle(.green).accessibilityHidden(true) }
      }
      Text(taken).font(.footnote).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
      Group {
        if isDone {
          ProgressView(value: 1.0)
        } else {
          switch upload.step {
          case .preparing: ProgressView().progressViewStyle(LinearProgressViewStyle())
          case let .fetching(fraction): ProgressView(value: fraction)
          case .sending, .sendingVideo: ProgressView(value: upload.total.map { $0 > 0 ? min(1, Double(upload.sent) / Double($0)) : 0 } ?? 0)
          }
        }
      }
      .animation(nil, value: upload.sent)
      Text(status).font(.footnote.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1)
    }
  }

  /// When the photo was taken; blank where that is not known.
  private var taken: String { upload.createdAt.flatMap { $0 == 0 ? nil : Moments(tr: tr).dayAndTime($0) } ?? " " }

  /// Blank rather than gone, for the row to keep its height.
  private var status: String {
    if isDone { return upload.total.map { $0.formatted(.byteCount(style: .file)) } ?? " " }
    switch upload.step {
    case .preparing: return " "
    case .fetching: return tr(S.downloading_from_icloud)
    case .sending, .sendingVideo:
      guard let total = upload.total else { return " " }
      // No speed: between two uploads (`BetweenUploads`), or not started; "Zero kB/s" says nothing.
      guard upload.speed > 0 else { return total.formatted(.byteCount(style: .file)) }
      return "\(total.formatted(.byteCount(style: .file))) · \(Int64(upload.speed).formatted(.byteCount(style: .file)))/s"
    }
  }
}
