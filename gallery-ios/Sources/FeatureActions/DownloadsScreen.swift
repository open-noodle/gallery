import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// The downloads, for the page and for notifications (16.6).
@MainActor @Observable public final class DownloadsModel {
  public private(set) var all: [Download] = []
  @ObservationIgnored private let downloads: any Downloads
  @ObservationIgnored private let notices: (any DownloadNotices)?
  @ObservationIgnored private var told: Set<RemoteId> = []

  public init(_ downloads: any Downloads, notices: (any DownloadNotices)? = nil) {
    self.downloads = downloads
    self.notices = notices
    all = downloads.all.value
  }

  /// Until it is cancelled. The app runs it for as long as it runs, or nobody is told of what ends.
  public func run() async {
    for await now in downloads.all.values() {
      all = now
      told.formIntersection(now.filter(\.state.isOver).map(\.id))
      for download in now where download.state.isOver && !told.contains(download.id) {
        told.insert(download.id)
        await notices?.ended(download)
      }
    }
  }

  public var isRunning: Bool { all.contains { !$0.state.isOver } }
  public func cancel(_ id: RemoteId) { Task { await downloads.cancel(id) } }
  public func retry(_ id: RemoteId) { Task { await downloads.retry(id) } }
  public func clear() { Task { await downloads.clear() } }

  /// What a row says.
  nonisolated static func text(_ state: Download.State, _ tr: Strings) -> String {
    switch state {
    case .waiting: tr(S.download_enqueue)
    case .running, .saving: tr(S.downloading)
    case .saved: tr(S.download_saved)
    case let .failed(problem): text(problem, tr)
    }
  }

  nonisolated static func text(_ problem: DownloadProblem, _ tr: Strings) -> String {
    switch problem {
    case .notAllowed: tr(S.download_not_allowed)
    case .noSpace: tr(S.download_no_space)
    case .offline: tr(S.offline)
    case .gone: tr(S.download_gone)
    case .refused: tr(S.download_refused)
    case .interrupted: tr(S.download_interrupted)
    case .failed: tr(S.download_failed)
    }
  }
}

/// Tells of downloads that ended while the app was not in front.
@MainActor public protocol DownloadNotices: AnyObject {
  func ended(_ download: Download) async
}

#if canImport(UIKit)
import SwiftUI
import UIDesign
import UIKit
import UserNotifications

public struct DownloadsScreen: View {
  private let model: DownloadsModel
  @Environment(\.strings) private var tr

  public init(_ model: DownloadsModel) { self.model = model }

  public var body: some View {
    List {
      ForEach(model.all) { download in
        row(download).accessibilityIdentifier("download-\(download.id)")
      }
    }
    .overlay { if model.all.isEmpty { ContentUnavailableView(tr(S.downloads_empty), systemImage: "arrow.down.circle") } }
    .pageColor()
    .navigationTitle(tr(S.download))
    .toolbar {
      if !model.all.isEmpty { ToolbarItem(placement: .topBarTrailing) { Button(tr(S.clear_all)) { model.clear() } } }
    }
  }

  private func row(_ download: Download) -> some View {
    HStack(spacing: 14) {
      symbol(download.state).frame(width: 28)
      VStack(alignment: .leading, spacing: 4) {
        Text(download.name).lineLimit(1).truncationMode(.middle)
        if case let .running(fraction) = download.state {
          if let fraction { ProgressView(value: fraction) } else { ProgressView().progressViewStyle(LinearProgressViewStyle()) }
        } else {
          Text(DownloadsModel.text(download.state, tr)).font(.footnote).foregroundStyle(.secondary)
        }
      }
      .accessibilityElement(children: .combine)
      Spacer(minLength: 0)
      switch download.state {
      case .waiting, .running, .saving:
        Button(tr(S.cancel), systemImage: "xmark.circle.fill") { model.cancel(download.id) }
          .labelStyle(.iconOnly).buttonStyle(.borderless).frame(minWidth: 44, minHeight: 44)
      case .failed:
        Button(tr(S.retry), systemImage: "arrow.clockwise") { model.retry(download.id) }
          .labelStyle(.iconOnly).buttonStyle(.borderless).frame(minWidth: 44, minHeight: 44)
      case .saved: EmptyView()
      }
    }
  }

  @ViewBuilder private func symbol(_ state: Download.State) -> some View {
    switch state {
    case .waiting: Image(systemName: "clock").foregroundStyle(.secondary)
    case .running, .saving: Image(systemName: "arrow.down.circle").foregroundStyle(.tint)
    case .saved: Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
    case .failed: Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.red)
    }
  }
}

/// One notification for each file that ended, as the Flutter app has them. Never asks for permission: that is the backup's (10).
@MainActor public final class SystemDownloadNotices: DownloadNotices {
  private let strings: Strings
  public init(strings: Strings) { self.strings = strings }

  public func ended(_ download: Download) async {
    guard UIApplication.shared.applicationState != .active else { return }
    let center = UNUserNotificationCenter.current()
    guard await center.notificationSettings().authorizationStatus == .authorized else { return }
    let content = UNMutableNotificationContent()
    if case let .failed(problem) = download.state {
      content.title = strings(S.download_failed)
      content.body = "\(download.name): \(DownloadsModel.text(problem, strings))"
    } else {
      content.title = strings(S.download_finished)
      content.body = download.name
    }
    content.threadIdentifier = "downloads"
    try? await center.add(UNNotificationRequest(identifier: "download-\(download.id)", content: content, trigger: nil))
  }

  /// At the end of a session: the file names in them are not left for the next user to see.
  public nonisolated static func removeDelivered() async {
    let center = UNUserNotificationCenter.current()
    let ids = await center.deliveredNotifications().map(\.request.identifier).filter { $0.hasPrefix("download-") }
    center.removeDeliveredNotifications(withIdentifiers: ids)
  }
}
#endif
