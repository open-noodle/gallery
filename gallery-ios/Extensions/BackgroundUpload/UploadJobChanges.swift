import CoreHTTP
import CoreModel
import CryptoKit
import Foundation
import Photos
import ShareHandOver
import Synchronization
import WidgetKit

/// Set once the system says the extension's time is over.
final class StopFlag: Sendable {
  private let value = Mutex(false)
  func set() { value.withLock { $0 = true } }
  var isSet: Bool { value.withLock { $0 } }
}

/// One call of the system: what finished is written down and acknowledged, what the app has or may no longer send is
/// cancelled, and new photos of the rules get jobs up to the system's limit. The only file of the extension that changes
/// anything in the photo library, and only upload jobs.
struct UploadJobs {
  let folder: UploadJobsFolder
  let grants: ShareGrants
  let identity: [(String, String)]
  let stop: StopFlag
  /// The widgets' folder, for the Backup widget's count of what the server accepted since the app last wrote.
  var widgets: URL?
  private let began = ContinuousClock.now
  /// The system gives an extension little time; what is left waits for its next call.
  private static let budget: Duration = .seconds(20)

  static func make(_ stop: StopFlag) -> UploadJobs? {
    let info = Bundle.main.infoDictionary ?? [:]
    guard let group = info["AppGroup"] as? String, let app = info["AppIdentifier"] as? String,
          let root = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group)
    else { return nil }
    // The share extension's grant and key, where the app keeps them.
    let grants = ShareGrants(
      file: root.appendingPathComponent("share-grant.json"), vault: KeychainVault(service: "\(app).share", group: group)
    )
    let version = info["CFBundleShortVersionString"] as? String ?? "0"
    var jobs = UploadJobs(
      folder: UploadJobsFolder(root.appendingPathComponent("Upload")), grants: grants,
      identity: ClientIdentity(version: version, deviceModel: deviceModel).headers, stop: stop
    )
    jobs.widgets = root.appendingPathComponent(UploadProgress.folderName, isDirectory: true)
    return jobs
  }

  private static var deviceModel: String {
    var system = utsname()
    uname(&system)
    return withUnsafeBytes(of: &system.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
  }

  /// Who sends, when the rules, the grant and the key are of one session.
  private struct Sender {
    let rules: UploadRules
    let grant: ShareGrant
    let key: ShareKey

    func owns(_ record: UploadJobRecord) -> Bool { record.account == rules.account && record.generation == rules.generation }
  }

  private var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
  private var isOutOfTime: Bool { stop.isSet || ContinuousClock.now - began > Self.budget }

  func process() async throws -> PHBackgroundResourceUploadProcessingResult {
    // Under limited access the extension would see only what was picked: the app's own paths do it then.
    guard PHPhotoLibrary.authorizationStatus(for: .readWrite) == .authorized else { return .completed }
    let rules = folder.rules()
    var sender: Sender?
    if let rules, let grant = grants.grant(), grant.account == rules.account, grant.generation == rules.generation,
       let key = grants.key(for: grant)
    {
      sender = Sender(rules: rules, grant: grant, key: key)
    }
    try await finished(sender)
    try await cancelOvertaken(sender?.rules)
    if let sender, !isOutOfTime { try await create(sender) }
    let open = Self.jobs(.process).count + Self.jobs(.acknowledge).count
    return open > 0 ? .processing : .completed
  }

  // What finished

  private func finished(_ sender: Sender?) async throws {
    var accepted = 0
    defer { if accepted > 0 { WidgetCenter.shared.reloadTimelines(ofKind: Self.backupWidget) } }
    for job in Self.jobs(.acknowledge) {
      let record = JobRequest.jobId(job.destination).flatMap { folder.record($0) }
      let answer: UploadJobOutcome.Answer =
        job.state == .cancelled ? .cancelled : JobAnswer.read(succeeded: job.state == .succeeded, headers: job.responseHeaderFields)
      if var record, let sender, sender.owns(record), record.part != .download, JobAnswer.isWorthRetrying(answer, record) {
        // Once, as the system allows: nothing of the server's said no.
        record.isRetried = true
        try folder.add(record)
        try await Self.change { PHAssetResourceUploadJobChangeRequest(for: job)?.retry(destination: nil) }
        continue
      }
      if let record {
        if record.part == .download {
          try folder.removeRecord(record.id)
        } else {
          // Written before the system may forget the job: a death in between writes it again.
          try folder.write(UploadJobOutcome(record: record, answer: answer, finishedAt: now))
          if let sender, sender.owns(record), case let .taken(id, _, _) = answer {
            // A Live Photo's video comes first: the photo is the upload.
            if !record.hasPhoto, noteAccepted() { accepted += 1 }
            if record.hasPhoto, let video = RemoteId(id) { try await photo(after: record, video, sender) }
            if record.sha1 == nil, sender.rules.fetchesFromCloud { try await fetch(record) }
          }
        }
      }
      try await Self.change { PHAssetResourceUploadJobChangeRequest(for: job)?.acknowledge() }
    }
  }

  /// The Backup widget's kind (`WidgetKinds.backup`): its counts move with what is accepted here.
  static let backupWidget = "backup"

  /// Never the shelf, which is the app's; a file that cannot be written costs the widget a count, never the upload.
  private func noteAccepted() -> Bool {
    guard let widgets else { return false }
    do {
      try FileManager.default.createDirectory(at: widgets, withIntermediateDirectories: true)
      try UploadProgress.note(now, in: widgets)
      return true
    } catch {
      return false
    }
  }

  /// What the app has or sends now, and everything once the rules are gone or another session's.
  private func cancelOvertaken(_ rules: UploadRules?) async throws {
    for job in Self.jobs(.process) {
      let record = JobRequest.jobId(job.destination).flatMap { folder.record($0) }
      guard JobPlan.cancels(record, rules) else { continue }
      // Only a job that has not started can be cancelled; one that has ends by itself and is acknowledged.
      try? await Self.change { PHAssetResourceUploadJobChangeRequest(for: job)?.cancel() }
      if let record, record.part != .download {
        try folder.write(UploadJobOutcome(record: record, answer: .cancelled, finishedAt: now))
      }
    }
  }

  // New photos

  private func create(_ sender: Sender) async throws {
    let rules = sender.rules, library = PHPhotoLibrary.shared(), current = library.currentChangeToken
    let mine = folder.state().flatMap { $0.rulesWrittenAt == rules.writtenAt && $0.generation == rules.generation ? $0.token : nil }
    guard let since = Self.token(mine ?? rules.since) else { return }
    var ids = Set<String>()
    do {
      for change in try library.fetchPersistentChanges(since: since) {
        let details = try change.changeDetails(for: .asset)
        ids.formUnion(details.insertedLocalIdentifiers)
        ids.formUnion(details.updatedLocalIdentifiers)
      }
    } catch let error as PHPhotosError where error.code == .persistentChangeTokenExpired || error.code == .persistentChangeDetailsUnavailable {
      // The history does not reach back so far: the app's full pass finds what is missing.
      try save(current, rules)
      return
    }
    let fetched = PHAsset.fetchAssets(withLocalIdentifiers: Array(ids), options: nil)
    var assets: [PHAsset] = []
    fetched.enumerateObjects { asset, _, _ in assets.append(asset) }
    assets.sort { ($0.creationDate ?? .distantPast) > ($1.creationDate ?? .distantPast) }
    var room = JobPlan.room(limit: PHAssetResourceUploadJob.jobLimit, unacknowledged: Self.jobs(.process).count + Self.jobs(.acknowledge).count)
    let pending = folder.pending(rules.account, now: now)
    var isWhole = true
    for asset in assets {
      if isOutOfTime || room < 1 {
        isWhole = false
        break
      }
      guard let photo = Photo(asset), JobPlan.wants(photo.candidate, rules, pending: pending) else { continue }
      do {
        try await send(photo, sender)
        room -= 1
      } catch let error as PHPhotosError where error.code == .limitExceeded {
        isWhole = false
        break
      }
    }
    if isWhole { try save(current, rules) }
  }

  private func save(_ token: PHPersistentChangeToken, _ rules: UploadRules) throws {
    let data = try NSKeyedArchiver.archivedData(withRootObject: token, requiringSecureCoding: true)
    try folder.write(UploadJobsState(rulesWrittenAt: rules.writtenAt, generation: rules.generation, token: data))
  }

  private static func token(_ data: Data) -> PHPersistentChangeToken? {
    try? NSKeyedUnarchiver.unarchivedObject(ofClass: PHPersistentChangeToken.self, from: data)
  }

  /// A Live Photo's video goes first and hidden; its photo follows once the server has the video.
  private func send(_ photo: Photo, _ sender: Sender) async throws {
    if let video = photo.pairedVideo {
      let record = UploadJobRecord(
        id: UUID().uuidString, account: sender.rules.account, generation: sender.rules.generation, device: photo.candidate.device,
        version: photo.candidate.version, part: .pairedVideo, sha1: await Self.sha1(video), hasPhoto: true, createdAt: now
      )
      var fields = photo.fields(isPhoto: false)
      fields.fileName = JobResources.videoName(fields.fileName)
      fields.isHidden = true
      return try await submit(record, fields, video, sender)
    }
    let record = UploadJobRecord(
      id: UUID().uuidString, account: sender.rules.account, generation: sender.rules.generation, device: photo.candidate.device,
      version: photo.candidate.version, part: photo.candidate.isVideo ? .video : .photo, sha1: await Self.sha1(photo.current),
      createdAt: now
    )
    try await submit(record, photo.fields(isPhoto: true), photo.current, sender)
  }

  private func photo(after video: UploadJobRecord, _ id: RemoteId, _ sender: Sender) async throws {
    guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [video.device.localIdentifier], options: nil).firstObject,
          let photo = Photo(asset), photo.candidate.version == video.version
    else { return }
    let record = UploadJobRecord(
      id: UUID().uuidString, account: video.account, generation: video.generation, device: video.device, version: video.version,
      part: .photo, sha1: await Self.sha1(photo.current), createdAt: now
    )
    var fields = photo.fields(isPhoto: true)
    fields.livePhotoVideoId = id
    try await submit(record, fields, photo.current, sender)
  }

  /// A photo sent from iCloud is fetched to this device, so the app's hasher can confirm it.
  private func fetch(_ sent: UploadJobRecord) async throws {
    guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [sent.device.localIdentifier], options: nil).firstObject,
          let photo = Photo(asset), photo.candidate.version == sent.version
    else { return }
    let record = UploadJobRecord(
      id: UUID().uuidString, account: sent.account, generation: sent.generation, device: sent.device, version: sent.version,
      part: .download, sha1: nil, createdAt: now
    )
    try folder.add(record)
    nonisolated(unsafe) let resource = photo.current
    do {
      try await Self.change { _ = PHAssetResourceUploadJobChangeRequest.creationRequestForDownloadJob(resource: resource) }
    } catch {
      try? folder.removeRecord(record.id)
    }
  }

  /// The record first: the job's request names it, and a job without one is cancelled.
  private func submit(_ record: UploadJobRecord, _ fields: JobRequest.Fields, _ resource: PHAssetResource, _ sender: Sender) async throws {
    guard let request = JobRequest.make(record, fields, grant: sender.grant, key: sender.key, identity: identity) else { return }
    try folder.add(record)
    nonisolated(unsafe) let resource = resource
    do {
      try await Self.change { _ = PHAssetResourceUploadJobChangeRequest.creationRequestForJob(destination: request, resource: resource) }
    } catch {
      try? folder.removeRecord(record.id)
      throw error
    }
  }

  // PhotoKit

  private static func jobs(_ action: PHAssetResourceUploadJob.Action) -> [PHAssetResourceUploadJob] {
    var out: [PHAssetResourceUploadJob] = []
    PHAssetResourceUploadJob.fetchJobs(action: action, options: nil).enumerateObjects { job, _, _ in out.append(job) }
    return out
  }

  private static func change(_ body: @escaping @Sendable () -> Void) async throws {
    try await PHPhotoLibrary.shared().performChanges(body)
  }

  /// The bytes on this device, read as the app's hasher reads them; nil for a file only in iCloud, which the server digests.
  private static func sha1(_ resource: PHAssetResource) async -> String? {
    let options = PHAssetResourceRequestOptions()
    options.isNetworkAccessAllowed = false
    let digest = Mutex(Insecure.SHA1())
    nonisolated(unsafe) let resource = resource
    let isRead: Bool = await withCheckedContinuation { done in
      PHAssetResourceManager.default().requestData(for: resource, options: options) { data in
        digest.withLock { $0.update(data: data) }
      } completionHandler: { error in
        done.resume(returning: error == nil)
      }
    }
    guard isRead else { return nil }
    return digest.withLock { $0.finalize() }.map { String(format: "%02x", $0) }.joined()
  }
}

/// A photo of the library as the extension needs it.
private struct Photo {
  let candidate: JobCandidate
  let current: PHAssetResource
  /// A Live Photo's video, where there is one.
  let pairedVideo: PHAssetResource?
  let name: String
  let asset: PHAsset

  init?(_ asset: PHAsset) {
    guard asset.mediaType == .image || asset.mediaType == .video else { return nil }
    let isVideo = asset.mediaType == .video
    let resources = PHAssetResource.assetResources(for: asset), kinds = resources.map { Self.kind($0.type) }
    guard let index = JobResources.current(kinds, isVideo: isVideo) else { return nil }
    // `originalFilename`, deprecated in 27, is what the app's version is made of (GalleryPhotos' Facts): the same field, or the
    // two would name the same version differently.
    let names = resources.map(\.originalFilename)
    current = resources[index]
    pairedVideo = !isVideo && asset.mediaSubtypes.contains(.photoLive) ? JobResources.pairedVideo(kinds).map { resources[$0] } : nil
    name = JobResources.name(kinds, names, isVideo: isVideo).flatMap { $0.isEmpty ? nil : $0 } ?? "\(UUID().uuidString).\(isVideo ? "MOV" : "JPG")"
    self.asset = asset
    var albums = Set<String>()
    for kind in [PHAssetCollectionType.album, .smartAlbum] {
      PHAssetCollection.fetchAssetCollectionsContaining(asset, with: kind, options: nil).enumerateObjects { album, _, _ in
        albums.insert(album.localIdentifier)
      }
    }
    candidate = JobCandidate(
      device: DeviceKey(asset.localIdentifier), isVideo: isVideo, adjustedAt: asset.adjustmentTimestamp.map(Self.milliseconds),
      createdAt: asset.creationDate.map(Self.milliseconds) ?? 0, width: asset.pixelWidth == 0 ? nil : asset.pixelWidth,
      height: asset.pixelHeight == 0 ? nil : asset.pixelHeight, resourceName: current.originalFilename, albums: albums,
      isShared: asset.sourceType.contains(.typeCloudShared)
    )
  }

  /// As the app sends them (UploadFields); the iCloud id and the rest of the metadata on the photo only.
  func fields(isPhoto: Bool) -> JobRequest.Fields {
    let created = asset.creationDate ?? Date(timeIntervalSince1970: 0)
    var fields = JobRequest.Fields(
      fileName: name, createdAt: created, modifiedAt: asset.modificationDate ?? created,
      durationMs: candidate.isVideo ? Int64((asset.duration * 1000).rounded()) : 0, isFavorite: asset.isFavorite
    )
    guard isPhoto else { return fields }
    let found = PHPhotoLibrary.shared().cloudIdentifierMappings(forLocalIdentifiers: [asset.localIdentifier])
    // A whole one is "GUID:ID:HASH"; until the library knows the rest it is not sent, as in the app.
    if case let .success(cloud)? = found[asset.localIdentifier], !cloud.stringValue.hasSuffix(":") {
      var value = ["iCloudId": cloud.stringValue, "createdAt": ShareForm.timestamp(created)]
      value["adjustmentTime"] = asset.adjustmentTimestamp.map(ShareForm.timestamp)
      value["latitude"] = asset.location.map { "\($0.coordinate.latitude)" }
      value["longitude"] = asset.location.map { "\($0.coordinate.longitude)" }
      fields.metadata = value
    }
    return fields
  }

  /// As the app rounds them (CoreDevice's `milliseconds`).
  static func milliseconds(_ date: Date) -> Int64 { Int64((date.timeIntervalSince1970 * 1000 + 0.001).rounded(.down)) }

  static func kind(_ type: PHAssetResourceType) -> JobResourceKind {
    switch type {
    case .photo: .photo
    case .video: .video
    case .alternatePhoto: .alternatePhoto
    case .fullSizePhoto: .fullSizePhoto
    case .fullSizeVideo: .fullSizeVideo
    case .pairedVideo: .pairedVideo
    case .fullSizePairedVideo: .fullSizePairedVideo
    default: .other
    }
  }
}
