import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

// What the upload extension decides, without PhotoKit, so `swift test` holds it. The extension's own file only reads the
// library and asks the system.

/// The kinds of files of a photo the extension looks at, by PhotoKit's names.
public enum JobResourceKind: Hashable, Sendable {
  case photo, video, alternatePhoto, fullSizePhoto, fullSizeVideo, pairedVideo, fullSizePairedVideo, other
}

/// Which file goes, as the app's hasher picks it (CoreDevice's `Resources`, which `JobResourcesTests` holds equal). The
/// extension cannot ask the library which file is current, so where the app would ask, it takes the edited one. Should the two
/// ever pick differently, the outcome names another version than the app's: the photo is looked at again and the server's
/// checksum check finds what was sent, so nothing goes twice.
public enum JobResources {
  /// For the extension, which sees CoreAPI only through this module.
  public static func current(_ kinds: [JobResourceKind], isVideo: Bool) -> Int? { current(kinds, isVideo ? .video : .image) }
  public static func name(_ kinds: [JobResourceKind], _ names: [String], isVideo: Bool) -> String? {
    name(kinds, names, isVideo ? .video : .image)
  }

  public static func current(_ kinds: [JobResourceKind], _ type: DeviceAssetType) -> Int? {
    let wanted: Set<JobResourceKind> = type == .image ? [.photo, .alternatePhoto, .fullSizePhoto] : [.video, .fullSizeVideo, .fullSizePairedVideo]
    let found = kinds.indices.filter { wanted.contains(kinds[$0]) }
    if found.count < 2 { return found.first }
    let edited: JobResourceKind = type == .image ? .fullSizePhoto : .fullSizeVideo
    if let index = found.first(where: { kinds[$0] == edited }) { return index }
    return found.first { kinds[$0] == (type == .image ? .photo : .video) }
  }

  /// The video of a Live Photo; the edited one of an edited photo.
  public static func pairedVideo(_ kinds: [JobResourceKind]) -> Int? {
    kinds.firstIndex(of: .fullSizePairedVideo) ?? kinds.firstIndex(of: .pairedVideo)
  }

  /// What the photo uploads as: the name it was taken under, with the extension of the file that is sent.
  public static func name(_ kinds: [JobResourceKind], _ names: [String], _ type: DeviceAssetType) -> String? {
    guard kinds.count == names.count, let current = current(kinds, type) else { return nil }
    let original = kinds.firstIndex(of: type == .image ? .photo : .video).map { names[$0] } ?? names[current]
    let name = [original, names[current]].first { !$0.isEmpty } ?? ""
    let end = ending(names[current])
    if end.isEmpty { return name }
    return String(name.dropLast(ending(name).count)) + end
  }

  /// A Live Photo's video, named after its photo.
  public static func videoName(_ name: String) -> String {
    guard let dot = name.lastIndex(of: "."), dot != name.startIndex else { return name + ".MOV" }
    return name[..<dot] + ".MOV"
  }

  private static func ending(_ name: String) -> Substring {
    guard let dot = name.lastIndex(of: "."), dot != name.startIndex, name.index(after: dot) != name.endIndex else { return "" }
    return name[dot...]
  }
}

/// A photo of the library the extension may make jobs for, as it read it.
public struct JobCandidate: Hashable, Sendable {
  public let device: DeviceKey
  public let version: DeviceVersion
  public let type: DeviceAssetType
  /// Device albums it is in.
  public let albums: Set<String>
  /// In an iCloud shared album, not in the library itself.
  public let isShared: Bool

  public init(device: DeviceKey, version: DeviceVersion, type: DeviceAssetType, albums: Set<String>, isShared: Bool) {
    self.device = device
    self.version = version
    self.type = type
    self.albums = albums
    self.isShared = isShared
  }

  /// As the extension reads it, which sees CoreAPI only through this module. Times are epoch milliseconds.
  public init(
    device: DeviceKey, isVideo: Bool, adjustedAt: Int64?, createdAt: Int64, width: Int?, height: Int?, resourceName: String,
    albums: Set<String>, isShared: Bool
  ) {
    self.init(
      device: device,
      version: DeviceVersion(adjustedAt: adjustedAt, createdAt: createdAt, width: width, height: height, resourceName: resourceName),
      type: isVideo ? .video : .image, albums: albums, isShared: isShared
    )
  }

  public var isVideo: Bool { type == .video }
}

public enum JobPlan {
  /// SHA-1 of no bytes. A file the library reads as empty gets no job: the server refuses it, and the app says why.
  public static let emptyChecksum = "da39a3ee5e6b4b0d3255bfef95601890afd80709"

  /// Whether the rules want this photo sent by the extension now. `pending` are versions that already have a job.
  public static func wants(_ candidate: JobCandidate, _ rules: UploadRules, pending: Set<String>) -> Bool {
    if !candidate.albums.isDisjoint(with: rules.excluded) { return false }
    // A shared album's photo goes only where its album was chosen, as the app does it.
    let isChosen = !candidate.albums.isDisjoint(with: rules.albums) || rules.everything && !candidate.isShared
    guard isChosen else { return false }
    let id = UploadVersion.id(candidate.device, candidate.version)
    return !rules.known.contains(id) && !pending.contains(id)
  }

  /// How many jobs may be added: the system counts every job it was not told it may forget. A Live Photo needs room for two.
  public static func room(limit: Int, unacknowledged: Int) -> Int { max(0, limit - unacknowledged) }

  /// Whether a job running now should be cancelled: the app has the version, or the rules are gone or another session's.
  public static func cancels(_ record: UploadJobRecord?, _ rules: UploadRules?) -> Bool {
    guard let rules, let record else { return true }
    if record.account != rules.account || record.generation != rules.generation { return true }
    return rules.known.contains(record.versionId)
  }
}

/// The request a job sends: `POST /assets/raw` with the bare file as its body (the server's `rawUpload`).
public enum JobRequest {
  public struct Fields: Hashable, Sendable {
    public var fileName: String
    public var createdAt: Date
    public var modifiedAt: Date
    public var durationMs: Int64?
    public var isFavorite: Bool
    public var isHidden: Bool
    public var livePhotoVideoId: RemoteId?
    /// The photo's iCloud id and the like, on the photo only.
    public var metadata: [String: String]

    public init(
      fileName: String, createdAt: Date, modifiedAt: Date, durationMs: Int64? = nil, isFavorite: Bool = false, isHidden: Bool = false,
      livePhotoVideoId: RemoteId? = nil, metadata: [String: String] = [:]
    ) {
      self.fileName = fileName
      self.createdAt = createdAt
      self.modifiedAt = modifiedAt
      self.durationMs = durationMs
      self.isFavorite = isFavorite
      self.isHidden = isHidden
      self.livePhotoVideoId = livePhotoVideoId
      self.metadata = metadata
    }
  }

  /// Nil where the extension may not send there (as for the share extension: https, no user or password in the address).
  public static func make(
    _ record: UploadJobRecord, _ fields: Fields, grant: ShareGrant, key: ShareKey, identity: [(String, String)]
  ) -> URLRequest? {
    guard ShareSender.canSend(grant.endpoint), let server = ServerURL(grant.endpoint),
          var parts = URLComponents(string: server.appending(["assets", "raw"]).clean.text)
    else { return nil }
    var query = [
      URLQueryItem(name: "filename", value: fields.fileName),
      URLQueryItem(name: "fileCreatedAt", value: ShareForm.timestamp(fields.createdAt)),
      URLQueryItem(name: "fileModifiedAt", value: ShareForm.timestamp(fields.modifiedAt)),
      URLQueryItem(name: "isFavorite", value: fields.isFavorite ? "true" : "false"),
    ]
    if let duration = fields.durationMs { query.append(URLQueryItem(name: "duration", value: String(max(0, duration)))) }
    if fields.isHidden { query.append(URLQueryItem(name: "visibility", value: "hidden")) }
    if let video = fields.livePhotoVideoId { query.append(URLQueryItem(name: "livePhotoVideoId", value: "\(video)")) }
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
    if !fields.metadata.isEmpty, let json = try? encoder.encode([MetadataItem(key: "mobile-app", value: fields.metadata)]),
       let text = String(data: json, encoding: .utf8)
    {
      query.append(URLQueryItem(name: "metadata", value: text))
    }
    // The server ignores it; it ties the job to its record.
    query.append(URLQueryItem(name: "job", value: record.id))
    parts.queryItems = query
    // `+` is a space to the server's query parser.
    parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
    guard let url = parts.url else { return nil }
    var request = URLRequest(url: url)
    request.httpMethod = "POST"
    for (name, value) in identity { request.setValue(value, forHTTPHeaderField: name) }
    for header in key.headers { request.setValue(header.value, forHTTPHeaderField: header.name) }
    request.setValue(key.secret, forHTTPHeaderField: "x-api-key")
    if let sha1 = record.sha1 { request.setValue(sha1, forHTTPHeaderField: "x-immich-checksum") }
    request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
    return request
  }

  /// The record a job's request names.
  public static func jobId(_ request: URLRequest?) -> String? {
    guard let url = request?.url, let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
    let id = parts.queryItems?.last { $0.name == "job" }?.value
    return id.flatMap { UploadJobsFolder.isId($0) ? $0 : nil }
  }

  private struct MetadataItem: Encodable {
    let key: String
    let value: [String: String]
  }
}

/// What a finished job heard, from the headers of the server's answer: the system shows nothing else of it.
public enum JobAnswer {
  public static func read(succeeded: Bool, headers: [String: String]?) -> UploadJobOutcome.Answer {
    let headers = Dictionary((headers ?? [:]).map { ($0.key.lowercased(), $0.value) }) { first, _ in first }
    if let reason = headers["x-gallery-upload-error"] { return .refused(String(reason.prefix(200))) }
    guard succeeded, let id = headers["x-gallery-asset-id"].flatMap(RemoteId.init), let sha1 = headers["x-gallery-checksum"],
          sha1.utf8.count == 40, sha1.allSatisfy(\.isHexDigit)
    else { return .failed }
    return .taken(id: "\(id)", sha1: sha1.lowercased(), isCreated: headers["x-gallery-asset-status"] != "duplicate")
  }

  /// A failure the system may try once more: the server never said no.
  public static func isWorthRetrying(_ answer: UploadJobOutcome.Answer, _ record: UploadJobRecord) -> Bool {
    answer == .failed && !record.isRetried
  }
}
