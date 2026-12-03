import AVFoundation
import CoreHTTP
import CoreModel
import GalleryStrings
import ImageIO
import Photos
import ShareHandOver
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Photos and videos shared from another app (31.1). They are copied into the app group as whole upload forms; where the app
/// granted an upload key, the system's background session sends them without the app (spec 7), otherwise the app sends them
/// the next time it runs. Signed out, nothing is copied and the page says to sign in first.
final class ShareViewController: UIViewController {
  private var sharing: Sharing?

  override func viewDidLoad() {
    super.viewDidLoad()
    let info = Bundle.main.infoDictionary ?? [:]
    let group = info["AppGroup"] as? String ?? "", app = info["AppIdentifier"] as? String ?? ""
    let root = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group)
    let grants = root.map { ShareGrants(file: $0.appendingPathComponent("share-grant.json"), vault: KeychainVault(service: "\(app).share", group: group)) }
    let grant = grants?.grant()
    let strings = StringCatalog.shared.strings(
      AppLocale.choose(grant?.language.map { [$0] } ?? Bundle.main.preferredLocalizations, from: StringCatalog.shared.locales))
    let model = SharePageModel()
    let page = UIHostingController(
      rootView: SharePage(model: model, strings: strings)
        .environment(\.layoutDirection, strings.locale.isRightToLeft ? .rightToLeft : .leftToRight)
        .environment(\.locale, strings.locale.locale)
    )
    addChild(page)
    page.view.frame = view.bounds
    page.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
    view.addSubview(page.view)
    page.didMove(toParent: self)
    let providers = (extensionContext?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
    let sharing = Sharing(model, context: extensionContext, app: app, group: group, root: root, grants: grants, grant: grant)
    self.sharing = sharing
    sharing.start(providers)
  }
}

/// One share, from the sheet coming up to it going.
@MainActor
private final class Sharing {
  private let model: SharePageModel
  private weak var context: NSExtensionContext?
  private let app: String
  private let group: String
  private let grants: ShareGrants?
  private let grant: ShareGrant?
  private var draft: ShareDraft?
  private var sender: ShareSender?
  private var loading: Task<Void, Never>?
  /// Rows by item, once copied.
  private var copied: [String: ShareItem] = [:]
  private var mates: [String: [ShareItem]] = [:]

  init(
    _ model: SharePageModel, context: NSExtensionContext?, app: String, group: String, root: URL?, grants: ShareGrants?,
    grant: ShareGrant?
  ) {
    self.model = model
    self.context = context
    self.app = app
    self.group = group
    self.grants = grants
    self.grant = grant
    if let grant, let root {
      let inbox = ShareInbox(root.appendingPathComponent("Share"))
      inbox.sweep()
      draft = try? inbox.draft(grant.account) { Self.freeSpace(root) }
    }
    model.server = grant?.server ?? ""
    model.user = grant?.user ?? ""
    model.onClose = { [weak self] in self?.close() }
    model.onRemove = { [weak self] id in self?.remove(id) }
    model.onUpload = { [weak self] in self?.upload() }
  }

  func start(_ providers: [NSItemProvider]) {
    guard let draft else {
      model.notice = .signIn
      return
    }
    let wanted = providers.filter { Self.kind(of: $0) != nil }
    if wanted.count > ShareLimits.items { model.notice = .tooMany(ShareLimits.items) }
    let taken = Array(wanted.prefix(ShareLimits.items))
    model.rows = taken.enumerated().map { i, provider in
      SharePageModel.Row(
        id: "\(i)", name: provider.suggestedName ?? "", size: nil, isVideo: Self.kind(of: provider) == .video, picture: nil,
        state: .preparing(nil)
      )
    }
    let device = grant?.deviceId ?? ""
    // One at a time: a copy holds no more than a chunk in memory, and the disk is checked before each.
    loading = Task { [weak self] in
      for (i, provider) in taken.enumerated() {
        if Task.isCancelled { return }
        await self?.load(provider, row: "\(i)", draft: draft, device: device)
      }
    }
  }

  // Reading what another app shared

  private static func kind(of provider: NSItemProvider) -> ShareItem.Kind? {
    if provider.canLoadObject(ofClass: PHLivePhoto.self) { return .image }
    if provider.hasItemConformingToTypeIdentifier(UTType.movie.identifier) { return .video }
    if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) { return .image }
    return nil
  }

  private func load(_ provider: NSItemProvider, row: String, draft: ShareDraft, device: String) async {
    guard let kind = Self.kind(of: provider) else { return }
    do {
      var items: [ShareItem] = []
      if kind == .image, provider.canLoadObject(ofClass: PHLivePhoto.self), let pair = try await livePhoto(provider, row, draft, device) {
        items = pair
      } else {
        let type = kind == .video ? UTType.movie : UTType.image, suggested = provider.suggestedName
        items = [try await file(provider, type, row: row) { url in
          try draft.add(
            url, name: Self.name(suggested, url), kind: kind,
            fields: ShareForm.fields(deviceId: device, date: Self.date(url), isPairedVideo: false)
          ) { [weak self] copied in Task { @MainActor in self?.progress(row, copied, of: url) } }
        }]
      }
      mates[row] = items
      guard let shown = items.first(where: { !$0.isPairedVideo }) ?? items.first else { return }
      copied[row] = shown
      if let at = model.rows.firstIndex(where: { $0.id == row }) {
        model.rows[at].name = shown.name
        model.rows[at].size = items.reduce(0) { $0 + $1.size }
        model.rows[at].picture = UIImage(contentsOfFile: draft.inbox.picture(draft.id, shown).path)
        model.rows[at].state = .ready
      }
    } catch let refusal as ShareDraft.Refusal {
      switch refusal {
      case .noSpace: model.notice = .noSpace
      case .tooMany: model.notice = .tooMany(ShareLimits.items)
      default: break
      }
      model.set(row, .failed(nil))
    } catch is CancellationError {
    } catch {
      model.set(row, .failed(nil))
    }
    // What could not be copied is not handed over, and the rest can go.
    if case .failed = model.rows.first(where: { $0.id == row })?.state {
      model.rows.removeAll { $0.id == row }
      if model.rows.isEmpty, model.notice == nil { model.notice = .noSpace }
    }
  }

  private var sizes: [String: Int64] = [:]
  private var observations: [NSKeyValueObservation] = []

  private func progress(_ row: String, _ copied: Int64, of url: URL) {
    let size = sizes[url.path] ?? ((try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value ?? 0)
    sizes[url.path] = size
    if size > 0 { model.set(row, .preparing(Double(copied) / Double(size))) }
  }

  /// The file the provider hands out lives until its handler returns, so it is copied inside it. iCloud brings it first, with
  /// progress.
  private func file(_ provider: NSItemProvider, _ type: UTType, row: String, copy: @escaping @Sendable (URL) throws -> ShareItem)
    async throws -> ShareItem
  {
    let draft = draft
    let made: ShareItem = try await withCheckedThrowingContinuation { continuation in
      let progress = provider.loadFileRepresentation(for: type, openInPlace: false) { url, _, error in
        guard let url else { return continuation.resume(throwing: error ?? ShareDraft.Refusal.unreadable) }
        do {
          let item = try copy(url)
          if let draft { Self.picture(of: url, item, draft) }
          continuation.resume(returning: item)
        } catch {
          continuation.resume(throwing: error)
        }
      }
      // iCloud's download, before the copy has a progress of its own.
      observations.append(progress.observe(\.fractionCompleted) { [weak self] progress, _ in
        let fraction = progress.fractionCompleted
        Task { @MainActor in if self?.sizes.isEmpty == true { self?.model.set(row, .preparing(fraction)) } }
      })
    }
    return made
  }

  /// A Live Photo as its two files, the video first (4.5). Nil when it does not come apart, then the photo goes alone.
  private func livePhoto(_ provider: NSItemProvider, _ row: String, _ draft: ShareDraft, _ device: String) async throws -> [ShareItem]? {
    let live: PHLivePhoto? = await withCheckedContinuation { continuation in
      _ = provider.loadObject(ofClass: PHLivePhoto.self) { object, _ in continuation.resume(returning: object as? PHLivePhoto) }
    }
    guard let live else { return nil }
    let resources = PHAssetResource.assetResources(for: live)
    guard let photo = resources.first(where: { $0.type == .fullSizePhoto }) ?? resources.first(where: { $0.type == .photo }),
          let video = resources.first(where: { $0.type == .fullSizePairedVideo }) ?? resources.first(where: { $0.type == .pairedVideo })
    else { return nil }
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: folder) }
    let name = ShareManifest.cleanName(photo.originalFilename, fallback: "\(row).HEIC")
    var out: [ShareItem] = []
    for (resource, isVideo) in [(video, true), (photo, false)] {
      let url = folder.appendingPathComponent(isVideo ? Self.videoName(name) : name)
      let options = PHAssetResourceRequestOptions()
      options.isNetworkAccessAllowed = true
      try await PHAssetResourceManager.default().writeData(for: resource, toFile: url, options: options)
      let item = try draft.add(
        url, name: url.lastPathComponent, kind: isVideo ? .video : .image, isPairedVideo: isVideo,
        fields: ShareForm.fields(deviceId: device, date: Self.date(url), isPairedVideo: isVideo)
      ) { [weak self] copied in Task { @MainActor in self?.progress(row, copied, of: url) } }
      if !isVideo { Self.picture(of: url, item, draft) }
      out.append(item)
    }
    return out
  }

  private nonisolated static func videoName(_ name: String) -> String {
    guard let dot = name.lastIndex(of: "."), dot != name.startIndex else { return name + ".MOV" }
    return name[..<dot] + ".MOV"
  }

  /// The provider's name for it, with the extension of the file that goes.
  private nonisolated static func name(_ suggested: String?, _ url: URL) -> String {
    let base = suggested.map { ($0 as NSString).deletingPathExtension } ?? url.deletingPathExtension().lastPathComponent
    let ext = url.pathExtension
    return ShareManifest.cleanName(ext.isEmpty ? base : "\(base).\(ext)", fallback: url.lastPathComponent)
  }

  /// When the file says it was made; the server reads the photo's own date where there is one.
  private nonisolated static func date(_ url: URL) -> Date {
    let values = try? url.resourceValues(forKeys: [.creationDateKey, .contentModificationDateKey])
    return values?.creationDate ?? values?.contentModificationDate ?? Date()
  }

  /// Small, decoded from the original by the system, never the whole picture.
  private nonisolated static func picture(of url: URL, _ item: ShareItem, _ draft: ShareDraft) {
    var image: CGImage?
    if item.kind == .image, let source = CGImageSourceCreateWithURL(url as CFURL, nil) {
      let options: [CFString: Any] = [
        kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: 240,
        kCGImageSourceCreateThumbnailWithTransform: true,
      ]
      image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    } else if item.kind == .video {
      let generator = AVAssetImageGenerator(asset: AVURLAsset(url: url))
      generator.appliesPreferredTrackTransform = true
      generator.maximumSize = CGSize(width: 240, height: 240)
      image = try? generator.copyCGImage(at: .zero, actualTime: nil)
    }
    if let image, let jpeg = UIImage(cgImage: image).jpegData(compressionQuality: 0.7) { draft.setPicture(jpeg, of: item) }
  }

  private nonisolated static func freeSpace(_ root: URL) -> Int64 {
    let values = try? root.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
    return values?.volumeAvailableCapacityForImportantUsage ?? 0
  }

  // What the user does

  private func remove(_ row: String) {
    for item in mates.removeValue(forKey: row) ?? [] { draft?.remove(item) }
    copied[row] = nil
  }

  private func upload() {
    guard let draft, let grant, model.canUpload else { return }
    let key = grants?.key(for: grant)
    let canSend = key != nil && ShareSender.canSend(grant.endpoint)
    let manifest: ShareManifest
    do {
      manifest = try draft.commit(isSent: canSend)
    } catch {
      model.notice = .noSpace
      return
    }
    model.phase = .sending
    guard canSend, let key else {
      model.notice = .whenOpened
      for row in model.rows { model.set(row.id, .waiting) }
      model.phase = .over
      return
    }
    let rowOf = Dictionary(mates.flatMap { row, items in items.map { ($0.file, row) } }) { first, _ in first }
    let inbox = draft.inbox, id = manifest.id
    let sender = ShareSender(
      base: app, share: id, group: group, inbox: inbox,
      onSent: { [weak self] file, sent in
        Task { @MainActor in
          guard let self, let row = rowOf[file], let item = manifest.items.first(where: { $0.file == file }) else { return }
          let length = item.formLength(manifest.boundary)
          self.model.set(row, .withTheSystem(length > 0 ? Double(sent) / Double(length) : nil))
        }
      },
      onEnded: { [weak self] file in
        Task { @MainActor in
          guard let self, let row = rowOf[file], let item = manifest.items.first(where: { $0.file == file }) else { return }
          // A Live Photo's row shows its photo; its video ends quietly.
          if item.isPairedVideo { return }
          self.model.set(row, Self.state(inbox.outcome(id, item)))
          // All ended while the page is up: nothing goes on after it closes.
          if self.model.rows.allSatisfy({ if case .withTheSystem = $0.state { false } else { true } }) {
            self.model.phase = .over
            if self.model.notice == .inBackground { self.model.notice = nil }
          }
        }
      }
    )
    self.sender = sender
    let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
    let identity = ClientIdentity(version: version, deviceModel: Self.deviceModel).headers
    if sender.send(manifest, grant, key, identity: identity) {
      model.notice = .inBackground
      for row in model.rows { model.set(row.id, .withTheSystem(nil)) }
    } else {
      model.notice = .whenOpened
      for row in model.rows { model.set(row.id, .waiting) }
      model.phase = .over
    }
  }

  private static func state(_ outcome: ShareOutcome?) -> SharePageModel.RowState {
    switch outcome?.answer {
    case .taken: .uploaded
    case let .refused(message): .failed(message)
    // The app tries again with its own sign-in.
    default: .waiting
    }
  }

  private static var deviceModel: String {
    var system = utsname()
    uname(&system)
    let machine = withUnsafeBytes(of: &system.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    return ProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"] ?? machine
  }

  private func close() {
    loading?.cancel()
    if model.phase == .choosing {
      // Cancelled before it went: nothing of it stays.
      draft?.discard()
      context?.cancelRequest(withError: CocoaError(.userCancelled))
    } else {
      // What the system sends goes on without this process.
      sender?.release()
      context?.completeRequest(returningItems: nil)
    }
  }
}
