import CoreAPI
import CoreTransferable
import Foundation
import GalleryStrings
import SwiftUI
import UIDesign
import UniformTypeIdentifiers

/// What the sync status page works on (29.2), as `sync_status_and_actions.dart`. Only while somebody is signed in.
public struct SyncTools: Sendable {
  public let device: any DeviceCatalog
  public let sync: any SyncStatusPort
  public let counts: @Sendable () async throws -> StoredCounts
  /// Removes the copies made for sharing, and nothing else.
  public let clearFiles: @Sendable () async throws -> Void
  /// As the account sheet signs out. Throws when the session goes on.
  public let signOut: @Sendable () async throws -> Void
  /// Everything stored, and the app's settings back to their defaults; only after `signOut`.
  public let wipe: @Sendable () async throws -> Void
  /// A copy of the database to share. Offered in debug builds only, as the Flutter app's (`kReleaseMode`); nil in release.
  public var export: (@Sendable () async throws -> URL)?

  public init(
    device: any DeviceCatalog, sync: any SyncStatusPort, counts: @escaping @Sendable () async throws -> StoredCounts,
    clearFiles: @escaping @Sendable () async throws -> Void, signOut: @escaping @Sendable () async throws -> Void,
    wipe: @escaping @Sendable () async throws -> Void
  ) {
    self.device = device
    self.sync = sync
    self.counts = counts
    self.clearFiles = clearFiles
    self.signOut = signOut
    self.wipe = wipe
  }
}

/// A job run by hand, as its icon shows it.
enum JobState: Hashable, Sendable { case idle, running, done, failed }

/// The jobs and actions of the page. Each runs once at a time; a destructive one only after the page asked.
@MainActor @Observable
final class SyncStatusModel {
  enum Job: CaseIterable, Hashable { case device, server, hash }
  enum Message: Hashable { case filesCleared, filesNotCleared, resetFailed }

  private(set) var jobs: [Job: JobState] = [:]
  private(set) var counts: StoredCounts?
  private(set) var countsFailed = false
  private(set) var isResetting = false
  var message: Message?
  @ObservationIgnored let tools: SyncTools

  init(_ tools: SyncTools) { self.tools = tools }

  func state(_ job: Job) -> JobState { jobs[job] ?? .idle }

  func load() async {
    do {
      counts = try await tools.counts()
      countsFailed = false
    } catch {
      countsFailed = true
    }
  }

  func run(_ job: Job) async {
    guard state(job) != .running else { return }
    jobs[job] = .running
    let worked: Bool
    switch job {
    case .device:
      await tools.device.refresh()
      worked = true
    case .server: worked = await tools.sync.sync()
    case .hash: worked = await hash()
    }
    jobs[job] = worked ? .done : .failed
    await load()
  }

  /// Failed photos are tried again, and the job lasts until nothing waits.
  private func hash() async -> Bool {
    do {
      try await tools.device.retryFailed()
    } catch {
      return false
    }
    for await status in tools.device.hashing.values() {
      switch status.phase {
      case .running: continue
      case .upToDate: if status.counts.waiting == 0 { return true }
      case .signedOut, .noAccess: return false
      }
    }
    return false
  }

  func clearFiles() async {
    do {
      try await tools.clearFiles()
      message = .filesCleared
    } catch {
      message = .filesNotCleared
    }
  }

  /// Signs out first; nothing is removed while the session goes on. True when it is all done.
  func reset() async -> Bool {
    guard !isResetting else { return false }
    isResetting = true
    defer { isResetting = false }
    do {
      try await tools.signOut()
      try await tools.wipe()
      return true
    } catch {
      message = .resetFailed
      return false
    }
  }
}

struct SyncStatusScreen: View {
  @State private var model: SyncStatusModel
  @State private var asks: Ask?
  private let onReset: () -> Void
  @Environment(\.strings) private var tr
  @Environment(\.locale) private var locale

  private enum Ask: Identifiable {
    case clearFiles, reset
    var id: Self { self }
    var title: StringKey { self == .clearFiles ? S.clear_file_cache : S.reset_sqlite }
    var message: StringKey { self == .clearFiles ? S.clear_file_cache_confirmation : S.reset_sqlite_confirmation }
  }

  init(_ tools: SyncTools, onReset: @escaping () -> Void) {
    _model = State(initialValue: SyncStatusModel(tools))
    self.onReset = onReset
  }

  var body: some View {
    Form {
      countsSection
      Section(tr(S.jobs)) {
        job(.device, S.sync_local, "arrow.triangle.2.circlepath", "sync-device")
        job(.server, S.sync_remote, "icloud.and.arrow.down", "sync-server")
        job(.hash, S.hash_asset, "number", "hash")
      }
      Section(tr(S.actions)) {
        Button(tr(S.clear_file_cache), systemImage: "trash") { asks = .clearFiles }
          .accessibilityIdentifier("clear-files")
        #if DEBUG
          if let export = model.tools.export {
            ShareLink(item: ExportedDatabase(make: export), preview: SharePreview(tr(S.export_database))) {
              VStack(alignment: .leading) {
                Text(tr(S.export_database))
                Text(tr(S.export_database_description)).font(.footnote).foregroundStyle(.secondary)
              }
            }
            .accessibilityIdentifier("export-database")
          }
        #endif
        Button(role: .destructive) {
          asks = .reset
        } label: {
          HStack {
            Label(tr(S.reset_sqlite), systemImage: "arrow.counterclockwise")
            Spacer()
            if model.isResetting { ProgressView() }
          }
        }
        .disabled(model.isResetting)
        .accessibilityIdentifier("reset-database")
        switch model.message {
        case .filesCleared: Notice(tr(S.clear_file_cache_success), .note)
        case .filesNotCleared: Notice(tr(S.clear_file_cache_error), .problem)
        case .resetFailed: Notice(tr(S.reset_sqlite_error_hint), .problem)
        case nil: EmptyView()
        }
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.sync_status))
    .inlineTitle()
    .task { await model.load() }
    .refreshable { await model.load() }
    .confirmationDialog(
      asks.map { tr($0.title) } ?? "", isPresented: Binding { asks != nil } set: { if !$0 { asks = nil } },
      titleVisibility: .visible, presenting: asks
    ) { ask in
      Button(tr(S.confirm), role: .destructive) {
        switch ask {
        case .clearFiles: Task { await model.clearFiles() }
        case .reset: Task { if await model.reset() { onReset() } }
        }
      }
      Button(tr(S.cancel), role: .cancel) {}
    } message: { ask in
      Text(tr(ask.message))
    }
  }

  @ViewBuilder private var countsSection: some View {
    if let counts = model.counts {
      Section(tr(S.assets)) {
        count(S.local, counts.devicePhotos, "iphone")
        count(S.remote, counts.serverPhotos, "cloud")
      }
      Section(tr(S.albums)) {
        count(S.local, counts.deviceAlbums, "iphone")
        count(S.remote, counts.serverAlbums, "cloud")
      }
      Section(tr(S.other)) {
        count(S.memories, counts.memories, "calendar")
        count(S.hashed_assets, counts.hashed, "number")
      }
    } else if model.countsFailed {
      Section { Notice(tr(S.reset_sqlite_error_hint), .problem) }
    } else {
      Section { ProgressView().frame(maxWidth: .infinity) }
    }
  }

  private func count(_ title: StringKey, _ value: Int, _ symbol: String) -> some View {
    LabeledContent {
      Text(value.formatted(.number.locale(locale))).monospacedDigit()
    } label: {
      Label(tr(title), systemImage: symbol)
    }
  }

  private func job(_ job: SyncStatusModel.Job, _ title: StringKey, _ symbol: String, _ id: String) -> some View {
    let state = model.state(job)
    return Button {
      Task { await model.run(job) }
    } label: {
      HStack {
        Label {
          VStack(alignment: .leading) {
            Text(tr(title)).foregroundStyle(Color.primary)
            Text(tr(S.tap_to_run_job)).font(.footnote).foregroundStyle(.secondary)
          }
        } icon: {
          Image(systemName: symbol)
        }
        Spacer()
        switch state {
        case .idle: EmptyView()
        case .running: ProgressView()
        case .done: Image(systemName: "checkmark.circle").foregroundStyle(.green)
        case .failed: Image(systemName: "exclamationmark.circle").foregroundStyle(.red)
        }
      }
    }
    .disabled(state == .running)
    .accessibilityValue(state.spoken.map { tr($0) } ?? "")
    .accessibilityIdentifier(id)
  }
}

extension JobState {
  /// What VoiceOver says of the icon.
  var spoken: StringKey? {
    switch self {
    case .idle: nil
    case .running: S.running
    case .done: S.completed
    case .failed: S.failed
    }
  }
}

#if DEBUG
  /// The database, copied when it is shared.
  struct ExportedDatabase: Transferable {
    let make: @Sendable () async throws -> URL

    static var transferRepresentation: some TransferRepresentation {
      FileRepresentation(exportedContentType: .data) { SentTransferredFile(try await $0.make()) }
    }
  }
#endif
