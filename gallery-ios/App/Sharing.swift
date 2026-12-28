import AVFoundation
import CoreAPI
import CoreBackup
import CoreHTTP
import CoreModel
import Foundation
import GalleryPhotos
import ImageIO
import ShareHandOver
import SwiftUI
import Synchronization
import UIKit
import UniformTypeIdentifiers

/// What the share extension and "Open in" need of the app: where hand-overs lie, the extension's grant, and who sends.
struct SharingParts: Sendable {
  let group: String?
  let inbox: ShareInbox
  let grants: ShareGrants
  let opened: OpenedFiles
  /// The upload extension's rules, jobs and outcomes.
  let uploadJobs: UploadJobsFolder
  let watched = WatchedShares()

  init() {
    let group = AppBase.info("AppGroup")
    let root = group.flatMap { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) }
    // Without the group, as in a build without entitlements, hand-overs never come; the folder is the app's own.
    let place = root ?? AppBase.folder.appendingPathComponent("share")
    self.group = root == nil ? nil : group
    inbox = ShareInbox(place.appendingPathComponent("Share"))
    grants = ShareGrants(
      file: place.appendingPathComponent("share-grant.json"),
      vault: KeychainVault(service: "\(Bundle.main.bundleIdentifier ?? "gallery").share", group: root == nil ? nil : group)
    )
    opened = OpenedFiles(AppBase.folder.appendingPathComponent("opened"))
    uploadJobs = UploadJobsFolder(place.appendingPathComponent("Upload"))
  }
}

/// Hand-overs a page of its own says the end of, such as a collage's: the page for shared files leaves them out. Only while this
/// process runs: later that page is the only one left to say it.
final class WatchedShares: Sendable {
  private let ids = Mutex(Set<String>())

  func insert(_ id: String) { ids.withLock { _ = $0.insert(id) } }
  func remove(_ id: String) { ids.withLock { _ = $0.remove(id) } }
  func contains(_ id: String) -> Bool { ids.withLock { $0.contains(id) } }
}

/// Files opened in the app from elsewhere, kept in the app's own folder until somebody is signed in and uploads or
/// cancels them.
final class OpenedFiles: Sendable {
  struct File: Hashable, Sendable {
    let id: String
    let url: URL
    let isVideo: Bool
  }

  let folder: URL

  init(_ folder: URL) { self.folder = folder }

  /// False for what is neither a photo nor a video.
  func receive(_ url: URL) -> Bool {
    guard let type = UTType(filenameExtension: url.pathExtension), type.conforms(to: .image) || type.conforms(to: .movie) else {
      return false
    }
    let place = folder.appendingPathComponent(UUID().uuidString)
    let name = ShareManifest.cleanName(url.lastPathComponent, fallback: "file.\(url.pathExtension)")
    do {
      try FileManager.default.createDirectory(at: place, withIntermediateDirectories: true)
      let isScoped = url.startAccessingSecurityScopedResource()
      defer { if isScoped { url.stopAccessingSecurityScopedResource() } }
      // The system's copy in the app's inbox is the app's to move; anything else is copied.
      let inbox = URL.documentsDirectory.appendingPathComponent("Inbox").standardizedFileURL.path
      if url.standardizedFileURL.path.hasPrefix(inbox + "/") {
        try FileManager.default.moveItem(at: url, to: place.appendingPathComponent(name))
      } else {
        try FileManager.default.copyItem(at: url, to: place.appendingPathComponent(name))
      }
      return true
    } catch {
      try? FileManager.default.removeItem(at: place)
      return false
    }
  }

  var all: [File] {
    let ids = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.creationDateKey])) ?? []
    return ids.sorted { $0.lastPathComponent < $1.lastPathComponent }.compactMap { place in
      guard let url = try? FileManager.default.contentsOfDirectory(at: place, includingPropertiesForKeys: nil).first else {
        try? FileManager.default.removeItem(at: place)
        return nil
      }
      return File(id: place.lastPathComponent, url: url, isVideo: UTType(filenameExtension: url.pathExtension)?.conforms(to: .movie) == true)
    }
  }

  func remove(_ id: String) { try? FileManager.default.removeItem(at: folder.appendingPathComponent(id)) }
  func removeAll() { try? FileManager.default.removeItem(at: folder) }
}

/// Keeps the grant true and takes up hand-overs whenever something changes that could let them go, and shows the upload page
/// for opened files and for what failed.
@MainActor @Observable
final class SharingWiring {
  let page = SharePageModel()
  private(set) var isShowing = false
  @ObservationIgnored private let core: AppCore
  @ObservationIgnored private var watching: [Task<Void, Never>] = []
  /// Hand-overs made from opened files; their rows show until the page closes.
  @ObservationIgnored private var mine = Set<String>()

  init(_ core: AppCore) {
    self.core = core
    page.onClose = { [weak self] in self?.close() }
    page.onRemove = { [weak self] id in self?.core.sharingParts.opened.remove(id) }
    page.onUpload = { [weak self] in self?.upload() }
  }

  func start() {
    guard watching.isEmpty else { return }
    let core = core
    let refresh: @Sendable () async -> Void = {
      await core.shareGrants.refresh()
      // After the grant: the upload extension sends with its key.
      await core.extensionUploads.refresh()
      await core.shared.run()
    }
    watching = [
      Task { for await _ in core.sessions.state.values() { await refresh() } },
      Task { for await up in core.foreground.values() where up { await refresh() } },
      Task { for await _ in core.connection.link.values() { await core.shared.run() } },
      Task { for await _ in core.extensionMoves() { await core.extensionUploads.refresh() } },
      Task { [weak self] in for await now in core.shared.uploads.values() { self?.show(now) } },
      Task { [weak self] in for await _ in core.sessions.state.values() { self?.offerOpened() } },
    ]
  }

  /// A file from "Open in".
  func open(_ url: URL) {
    if core.sharingParts.opened.receive(url) { offerOpened() }
  }

  private var isSignedIn: Bool { if case .active = core.sessions.state.value { true } else { false } }

  private func offerOpened() {
    let files = core.sharingParts.opened.all
    guard isSignedIn, !files.isEmpty, page.phase == .choosing || !isShowing else {
      if !isSignedIn { isShowing = false }
      return
    }
    page.phase = .choosing
    page.notice = nil
    page.server = core.sessions.secret.flatMap { ServerURL($0.endpoint)?.forDisplay } ?? ""
    page.user = core.sessions.secret?.user.email ?? ""
    page.rows = files.map { file in
      let size = (try? FileManager.default.attributesOfItem(atPath: file.url.path)[.size] as? NSNumber)?.int64Value
      return SharePageModel.Row(
        id: file.id, name: file.url.lastPathComponent, size: size, isVideo: file.isVideo, picture: Self.picture(file.url, file.isVideo),
        state: .ready
      )
    }
    isShowing = true
  }

  private func upload() {
    guard case let .active(session) = core.sessions.state.value, page.canUpload else { return }
    let parts = core.sharingParts, files = parts.opened.all, device = parts.grants.grant()?.deviceId ?? ""
    page.phase = .sending
    Task.detached { [core] in
      var made: ShareManifest?
      do {
        let draft = try parts.inbox.draft(session.account) { freeSpace() }
        for file in files {
          let item = try draft.add(
            file.url, name: file.url.lastPathComponent, kind: file.isVideo ? .video : .image,
            fields: ShareForm.fields(deviceId: device, date: Date(), isPairedVideo: false)
          )
          if let jpeg = Self.picture(file.url, file.isVideo)?.jpegData(compressionQuality: 0.7) { draft.setPicture(jpeg, of: item) }
        }
        made = try draft.commit(isSent: false)
        parts.opened.removeAll()
      } catch {
        core.log.error("share", "opened files", error)
      }
      await MainActor.run { [weak self] in
        if let made { self?.mine.insert(made.id) } else { self?.page.notice = .noSpace }
      }
      await core.shared.run()
    }
  }

  private func show(_ uploads: [SharedUpload]) {
    let watched = core.sharingParts.watched
    let shown = uploads.filter { !watched.contains($0.share) }.filter { mine.contains($0.share) || { if case .failed = $0.state { true } else { false } }($0) }
    guard !shown.isEmpty, page.phase != .choosing || !isShowing else { return }
    page.phase = shown.allSatisfy { $0.state == .uploaded || { if case .failed = $0.state { true } else { false } }($0) } ? .over : .sending
    page.notice = nil
    page.rows = shown.filter { !$0.item.isPairedVideo }.map { upload in
      SharePageModel.Row(
        id: upload.id, name: upload.item.name, size: upload.item.size, isVideo: upload.item.kind == .video,
        picture: UIImage(contentsOfFile: core.sharingParts.inbox.picture(upload.share, upload.item).path)
          ?? page.rows.first { $0.id == upload.id }?.picture,
        state: Self.state(upload)
      )
    }
    isShowing = isSignedIn
  }

  private static func state(_ upload: SharedUpload) -> SharePageModel.RowState {
    switch upload.state {
    case .waiting: .waiting
    case .withTheSystem: .withTheSystem(nil)
    case let .sending(sent): .withTheSystem(upload.item.size > 0 ? Double(sent) / Double(upload.item.size) : nil)
    case .uploaded: .uploaded
    case let .failed(message): .failed(message)
    }
  }

  private func close() {
    if page.phase == .choosing { core.sharingParts.opened.removeAll() }
    isShowing = false
    mine = []
    page.rows = []
    page.phase = .choosing
    Task { await core.shared.forgetEnded() }
  }

  func dismissed() { if isShowing { close() } }

  nonisolated static func picture(_ url: URL, _ isVideo: Bool) -> UIImage? {
    if isVideo {
      let generator = AVAssetImageGenerator(asset: AVURLAsset(url: url))
      generator.appliesPreferredTrackTransform = true
      generator.maximumSize = CGSize(width: 240, height: 240)
      return (try? generator.copyCGImage(at: .zero, actualTime: nil)).map { UIImage(cgImage: $0) }
    }
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
    let options: [CFString: Any] = [
      kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: 240,
      kCGImageSourceCreateThumbnailWithTransform: true,
    ]
    return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary).map { UIImage(cgImage: $0) }
  }
}
