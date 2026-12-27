import CoreModel
import Foundation

// The backup facade: what screens and background runs may ask and say. Nothing here deletes or changes a photo.

/// What the user chose, for one account.
public struct BackupSettings: Hashable, Codable, Sendable {
  public var isOn: Bool
  public var rules: NetworkRules
  /// Each selected device album has a server album, and what is uploaded of it goes there too (Flutter's `syncAlbums`).
  public var syncAlbums: Bool

  public init(isOn: Bool = false, rules: NetworkRules = NetworkRules(), syncAlbums: Bool = false) {
    self.isOn = isOn
    self.rules = rules
    self.syncAlbums = syncAlbums
  }

  private enum CodingKeys: String, CodingKey { case isOn, rules, syncAlbums }

  /// What was written before 32 has no `syncAlbums`: off.
  public init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    isOn = try c.decode(Bool.self, forKey: .isOn)
    rules = try c.decode(NetworkRules.self, forKey: .rules)
    syncAlbums = try c.decodeIfPresent(Bool.self, forKey: .syncAlbums) ?? false
  }
}

/// Which types may go over a network that is not plain Wi-Fi.
public struct NetworkRules: Hashable, Codable, Sendable {
  public var photosOnCellular: Bool
  public var videosOnCellular: Bool

  public init(photosOnCellular: Bool = false, videosOnCellular: Bool = false) {
    self.photosOnCellular = photosOnCellular
    self.videosOnCellular = videosOnCellular
  }

  public func allow(_ type: DeviceAssetType, on network: DeviceNetwork) -> Bool {
    network.isFree || (type == .video ? videosOnCellular : photosOnCellular)
  }
}

/// What the device's network costs. Wi-Fi is not enough: a personal hotspot is expensive, and Low Data Mode constrains.
public struct DeviceNetwork: Hashable, Sendable {
  public var isConnected: Bool
  public var isCellular: Bool
  public var isExpensive: Bool
  public var isConstrained: Bool

  public init(isConnected: Bool = true, isCellular: Bool = false, isExpensive: Bool = false, isConstrained: Bool = false) {
    self.isConnected = isConnected
    self.isCellular = isCellular
    self.isExpensive = isExpensive
    self.isConstrained = isConstrained
  }

  public var isFree: Bool { isConnected && !isCellular && !isExpensive && !isConstrained }
}

/// Why nothing is uploaded, for all photos at once. In the order they are asked: the first that holds is the reason, so that the
/// user is told of what has to be put right first.
public enum BackupReason: String, CaseIterable, Sendable {
  case signedOut
  /// The server ended the session. Backup goes on when the same user signs in.
  case signedOutByServer
  case off
  case noPhotoAccess
  /// The journal cannot be written.
  case deviceFull
  case localNetworkNotAllowed
  /// The server's address is a private one, and the user has not said that this network is the server's.
  case networkNotApproved
  case offline
  /// Something else answers at the server's address.
  case notThisServer
  case serverUnreachable
  /// Part of what the server says about the user's photos cannot be read. Update the app.
  case cannotReadServer
  /// No complete sync in this session yet: every photo would look missing.
  case checking
  /// The server fails at one photo after the other.
  case serverTrouble
  case quotaFull
  case noWiFi
}

/// Who wants an upload. What the user asked for goes before everything else and over any network.
public enum UploadKind: String, CaseIterable, Sendable { case automatic, manual }

/// Why the last try of a photo did not work.
public enum UploadError: String, CaseIterable, Sendable {
  /// It was edited while it was read or sent, or is not what it was hashed as.
  case changed
  /// The library does not have it any more.
  case gone
  case unreadable
  /// It is only in iCloud, which did not give it.
  case cloud
  /// A proxy or the server takes no request of its size.
  case tooLarge
  case rejected
  /// The connection or the server failed.
  case failed
  /// A Live Photo whose photo can be read on this device and whose video cannot: it is missing or damaged, which is not iCloud,
  /// the network or a full disk. Nothing of it is sent until the user chooses, or the video can be read again.
  case noMotion
}

/// Why one photo waits, when nothing is in the way of all of them.
public enum PhotoReason: Hashable, Sendable {
  /// Nothing is in its way.
  case next
  /// The server has the photo of a Live Photo and not its video, which goes next.
  case video
  case hashing
  /// Only in iCloud; fetched when its turn comes.
  case inCloud
  /// Only in iCloud, or too large to be prepared: less would stay free on the device than has to.
  case noSpace
  case unreadable
  case changed(retryAt: Int64)
  case cloud(retryAt: Int64)
  case tooLarge(retryAt: Int64)
  /// The account has less room left than it needs.
  case noRoom
  /// `message` is the server's own.
  case rejected(message: String?, retryAt: Int64)
  case failed(retryAt: Int64)
}

/// The table "what backed up means", as on Android.
public enum PhotoStanding: String, CaseIterable, Sendable {
  case backedUp
  /// In the locked folder, so it cannot be looked at.
  case backedUpNotCheckable
  /// The server took it and no sync has said so yet.
  case confirming
  /// Its own copy is in the server's trash, or the copy the server keeps instead of it is.
  case inServerTrash
  /// The server keeps another asset instead, as the user decided there.
  case keptAsDuplicate
  /// Also a Live Photo whose video the server lacks: the video is sent and attached by itself.
  case waiting
  /// In the server's trash, or deleted there for good, and the user chose that it is never uploaded again.
  case keptOff
  case unreadable
  /// A Live Photo whose video cannot be read on this device, while its photo can (`UploadError.noMotion`): it waits for the
  /// user, who backs it up without its motion, tries again, or keeps it off the server. Looked at again once a day meanwhile.
  case noMotion
  /// Outside the totals.
  case notSupported
}

/// Photos of the albums selected for backup. `total` is the sum of `backedUp`, `inServerTrash`, `confirming`, `keptAsDuplicate`,
/// `waiting`, `unreadable`, `noMotion`, `keptOff` and `heldForAnswer`; `notSupported` are outside it.
public struct BackupTotals: Hashable, Sendable {
  public var total = 0
  public var backedUp = 0
  /// Of `backedUp`: by a checksum that came by iCloud id and not from the bytes.
  public var inherited = 0
  public var inServerTrash = 0
  public var confirming = 0
  public var keptAsDuplicate = 0
  /// Of `waiting`: Live Photos whose video the server lacks, which is sent and attached.
  public var lacksVideo = 0
  public var waiting = 0
  /// Of `waiting`.
  public var hashing = 0
  /// Of `waiting`: only in iCloud.
  public var inCloud = 0
  /// Of `waiting`: the system sends them, whether the app runs or not.
  public var handed = 0
  /// Of `waiting`: they were tried and wait for another try.
  public var failing: [UploadError: Int] = [:]
  public var unreadable = 0
  /// Live Photos whose video cannot be read here, waiting for the user: not in `waiting`.
  public var noMotion = 0
  public var notSupported = 0
  /// Never uploaded again, as the user chose: neither in the server's trash nor waiting any more.
  public var keptOff = 0
  /// Outside the sum, and some of them in `inServerTrash` or `heldForAnswer` too: what `Backup.deletedOnServer` lists.
  public var deletedOnServer = 0
  /// Of `deletedOnServer`, those deleted there for good: not uploaded until the user answers, and in no other count.
  public var heldForAnswer = 0

  public init() {}

  /// Of `waiting`: can be sent now.
  public var ready: Int { max(0, waiting - hashing - inCloud - handed - failing.values.reduce(0, +)) }
}

/// One photo on its way. `sent` and `total` are bytes; `total` is nil until it is known.
public struct RunningUpload: Hashable, Sendable {
  public enum Step: Hashable, Sendable {
    /// Read from the library.
    case preparing
    /// From iCloud, from 0 to 1.
    case fetching(Double)
    /// The video of a Live Photo, which goes first.
    case sendingVideo
    case sending
  }

  public let device: DeviceKey
  public let row: RowKey?
  public let name: String
  /// When the photo was taken, in epoch milliseconds. Nil where nobody said so.
  public let createdAt: Int64?
  public let kind: UploadKind
  public var step: Step
  public var sent: Int64
  public var total: Int64?
  /// Bytes per second, over the last seconds.
  public var speed: Double

  public init(
    device: DeviceKey, row: RowKey?, name: String, createdAt: Int64? = nil, kind: UploadKind, step: Step, sent: Int64 = 0,
    total: Int64? = nil, speed: Double = 0
  ) {
    self.device = device
    self.row = row
    self.name = name
    self.createdAt = createdAt
    self.kind = kind
    self.step = step
    self.sent = sent
    self.total = total
    self.speed = speed
  }
}

/// What a tile shows of a manual or automatic upload. A row without one shows what sync says.
public enum TileUpload: Hashable, Sendable {
  case queued
  /// From 0 to 1.
  case sending(Double)
  case uploaded
  case failed
}

/// The one true sentence, as facts. The words are the screen's.
public enum BackupSentence: Hashable, Sendable {
  /// Nothing is uploaded and nothing can be said about photos.
  case blocked(BackupReason)
  case noAlbumSelected
  /// `left` photos are still to come, some of them now.
  case uploading(left: Int)
  /// `left` photos wait for `reason`; nil: only for each other, or for being prepared.
  case waiting(left: Int, reason: BackupReason?)
  /// None can be uploaded now, and these could not be.
  case failed(Int)
  /// The server took everything, and no sync has said so yet of these.
  case confirming(Int)
  /// Nothing is left to upload, and these are not simply backed up.
  case attention(Int)
  /// The server has all that can be seen. `onlyPicked`: that is only what the user picked, so it is never "all".
  case backedUp(Int, onlyPicked: Bool)
}

/// `reason` is in the way of all; where it is nil, `photos` or `videos` may have one of their own. `totals` is nil while nothing
/// is known. `checkedAt` is the end of the last complete sync of this session.
public struct BackupStatus: Hashable, Sendable {
  public var sentence: BackupSentence
  public var reason: BackupReason?
  public var photos: BackupReason?
  public var videos: BackupReason?
  public var totals: BackupTotals?
  public var onlyPicked: Bool
  public var running: [RunningUpload]
  public var checkedAt: Int64?
  /// Parts of the server's data this version cannot read.
  public var held: Set<String>
  /// When the newest photo was taken that is not on the server and has nothing of its own in its way. Left out is what failed,
  /// does not fit, waits for the user or may not go over this network, and during a run what is newer than all the run has begun
  /// with: it comes to that after what it has in hand. The newest go first, but photos in iCloud and photos on the device go side
  /// by side, so older ones may be there already: it says where the backup is, not that all before it is done. Nil when none is
  /// left.
  public var newestLeft: Int64?
  /// None is left of the kind that may go now: `newestLeft` is one that waits, as videos do for Wi-Fi while photos may use mobile
  /// data.
  public var newestLeftWaits: Bool

  public init(
    sentence: BackupSentence, reason: BackupReason?, photos: BackupReason?, videos: BackupReason?, totals: BackupTotals?,
    onlyPicked: Bool, running: [RunningUpload], checkedAt: Int64?, held: Set<String>, newestLeft: Int64? = nil, newestLeftWaits: Bool = false
  ) {
    self.newestLeft = newestLeft
    self.newestLeftWaits = newestLeftWaits
    self.sentence = sentence
    self.reason = reason
    self.photos = photos
    self.videos = videos
    self.totals = totals
    self.onlyPicked = onlyPicked
    self.running = running
    self.checkedAt = checkedAt
    self.held = held
  }
}

/// A photo that is not simply backed up.
public struct StandingPhoto: Hashable, Sendable {
  public let device: DeviceKey
  public let row: RowKey
  public let name: String
  public let createdAt: Int64
  public let sha1: Data?
  public let standing: PhotoStanding
  /// Of one that waits.
  public let reason: PhotoReason?
  /// The selected albums it is in.
  public var albums: [String] = []
  /// Of one in the server's trash: what restoring brings back. Nil where sync has not brought it.
  public var trashed: TrashedAsset?
  /// Of one whose motion cannot be read: the server has its photo already, without the video, so it cannot be kept off.
  public var photoIsOnServer = false

  public init(
    device: DeviceKey, row: RowKey, name: String, createdAt: Int64, sha1: Data?, standing: PhotoStanding, reason: PhotoReason?,
    albums: [String] = [], trashed: TrashedAsset? = nil, photoIsOnServer: Bool = false
  ) {
    self.albums = albums
    self.trashed = trashed
    self.photoIsOnServer = photoIsOnServer
    self.device = device
    self.row = row
    self.name = name
    self.createdAt = createdAt
    self.sha1 = sha1
    self.standing = standing
    self.reason = reason
  }
}

/// The asset in the server's trash that stands for a photo.
public enum TrashedAsset: Hashable, Sendable {
  /// The photo's own copy.
  case own(RemoteId)
  /// The copy the server kept instead of it, as a duplicate.
  case keptInstead(RemoteId)

  public var id: RemoteId {
    switch self {
    case let .own(id), let .keptInstead(id): id
    }
  }
}

/// A page may be short; `next` is nil on the last.
public struct StandingPage: Sendable {
  public let photos: [StandingPhoto]
  public let next: BackupCursor?

  public init(photos: [StandingPhoto], next: BackupCursor?) {
    self.photos = photos
    self.next = next
  }
}

/// What the user asked to upload.
public struct ManualUpload: Hashable, Sendable, Identifiable {
  public enum State: Hashable, Sendable {
    case waiting
    case failed(UploadError, message: String?)
  }

  public let id: Int64
  public let device: DeviceKey
  public let name: String
  public let state: State

  public init(id: Int64, device: DeviceKey, name: String, state: State) {
    self.id = id
    self.device = device
    self.name = name
    self.state = state
  }
}

/// What the server itself says about a photo, and for the last three what is known without asking it.
public enum VerifyGroup: String, CaseIterable, Sendable {
  case backedUp
  /// It has the photo, and another video than the Live Photo's. Never enough to free the copy.
  case backedUpOtherVideo
  case backedUpNotCheckable
  case inServerTrash
  case keptAsDuplicate
  case needsAttention
  case missing
  case notHashed
  case unreadable
  case notSupported
}

public struct VerifyResult: Sendable {
  public let counts: [VerifyGroup: Int]
  /// Of every group that is not simply backed up.
  public let photos: [VerifyGroup: [DeviceKey]]
  public let checkedAt: Int64
  /// The server did not agree with what was synced, so everything is synced again: it may have been restored from a backup.
  public let resynced: Bool

  public init(counts: [VerifyGroup: Int], photos: [VerifyGroup: [DeviceKey]], checkedAt: Int64, resynced: Bool) {
    self.counts = counts
    self.photos = photos
    self.checkedAt = checkedAt
    self.resynced = resynced
  }
}

public enum VerifyOutcome: Sendable {
  case checked(VerifyResult)
  case notPossible(BackupReason)
}

/// Who runs the uploader.
public enum RunReason: Hashable, Sendable {
  /// The app is in front.
  case front
  /// "Back up now", which goes on when the app is left.
  case continued
  /// A background task with minutes.
  case background
  /// One with seconds: what is prepared in them is handed to the system, which sends it when the app may not run. Where the
  /// system cannot, it is sent here.
  case handOver
}

/// How much a run may do. Nil is as much as there is.
public struct RunBudget: Sendable {
  public var uploads: Int?
  public var time: Duration?

  public init(uploads: Int? = nil, time: Duration? = nil) {
    self.uploads = uploads
    self.time = time
  }
}

public enum RunStop: Hashable, Sendable {
  /// Nothing is left that could go now.
  case done
  case budget
  case blocked(BackupReason)
  case sessionOver
}

/// `retryAt` is when something that failed may be tried again, or has to be looked at.
public struct RunResult: Sendable {
  public let stop: RunStop
  public let uploaded: Int
  public let failed: Int
  public let retryAt: Int64?
  /// Files the system sends from now on.
  public let handed: Int

  public init(stop: RunStop, uploaded: Int = 0, failed: Int = 0, retryAt: Int64? = nil, handed: Int = 0) {
    self.stop = stop
    self.uploaded = uploaded
    self.failed = failed
    self.retryAt = retryAt
    self.handed = handed
  }
}

/// What runs while no screen is up.
public enum RunKind: String, CaseIterable, Sendable {
  /// The app was left, and has some seconds.
  case left
  /// The system woke it, for seconds.
  case refresh
  /// The same for minutes, mostly at night.
  case processing
  /// "Back up now".
  case continued
  /// The system has sent what it was handed.
  case woken
}

public enum RunEnded: String, CaseIterable, Sendable {
  /// Nothing is left to do now.
  case done
  /// Something is in the way of all photos. `detail` is the `BackupReason`.
  case blocked
  /// The system ended it.
  case expired
  /// The user ended it.
  case cancelled
  /// The process ended under it.
  case died
  case signedOut
  case failed
}

public struct RunEnd: Hashable, Sendable {
  public let why: RunEnded
  public let detail: String?

  public init(_ why: RunEnded, _ detail: String? = nil) {
    self.why = why
    self.detail = detail
  }

  public init(of stop: RunStop) {
    switch stop {
    case .done, .budget: self.init(.done)
    case let .blocked(reason): self.init(.blocked, reason.rawValue)
    case .sessionOver: self.init(.signedOut)
    }
  }
}

/// `end` is nil while it runs. `conditions` is what the device was like when it began.
public struct BackgroundRun: Hashable, Sendable, Identifiable {
  public let id: Int64
  public let kind: RunKind
  public let beganAt: Int64
  public let conditions: String
  public let endedAt: Int64?
  public let end: RunEnd?
  public let uploaded: Int
  public let handed: Int
  public let failed: Int

  public init(
    id: Int64, kind: RunKind, beganAt: Int64, conditions: String, endedAt: Int64?, end: RunEnd?, uploaded: Int, handed: Int,
    failed: Int
  ) {
    self.id = id
    self.kind = kind
    self.beganAt = beganAt
    self.conditions = conditions
    self.endedAt = endedAt
    self.end = end
    self.uploaded = uploaded
    self.handed = handed
    self.failed = failed
  }

  /// It found nothing it could do, so doing the same again soon would not either.
  public var wasFruitless: Bool { end?.why == .blocked && uploaded + handed == 0 }
}

/// Backup while no screen is up, as far as anybody can know it. `goodAt` is when all that is selected was last backed up.
public struct BackgroundReport: Hashable, Sendable {
  public var runs: [BackgroundRun]
  public var goodAt: Int64?
  public var onSince: Int64?

  public init(runs: [BackgroundRun] = [], goodAt: Int64? = nil, onSince: Int64? = nil) {
    self.runs = runs
    self.goodAt = goodAt
    self.onSince = onSince
  }
}

/// How far "Back up now" goes on when the app is left.
public enum BackUpNowBegun: Hashable, Sendable {
  /// Until it is done, as long as the system lets it.
  case continued
  /// The system said no: what is prepared when the app is left goes on.
  case inFront
  case nothing
}

/// The half of backup that has to do with the system, for screens.
public protocol BackgroundBackups: Sendable {
  var report: LiveValue<BackgroundReport> { get }

  /// Everything that waits, what failed too. Only while the app is in front.
  func backUpNow() async -> BackUpNowBegun
}

/// What something else than the app uploaded, such as the upload extension.
public struct UploadOutcome: Sendable {
  public let account: AccountKey
  public let device: DeviceKey
  public let version: DeviceVersion
  public let sha1: Data
  /// Whoever uploaded it digested the bytes on this device. Else the server did, and they count as read only once the hasher has.
  public let isRead: Bool
  public let remote: RemoteId
  public let finishedAt: Int64

  public init(
    account: AccountKey, device: DeviceKey, version: DeviceVersion, sha1: Data, isRead: Bool, remote: RemoteId, finishedAt: Int64
  ) {
    self.account = account
    self.device = device
    self.version = version
    self.sha1 = sha1
    self.isRead = isRead
    self.remote = remote
    self.finishedAt = finishedAt
  }
}

public protocol Backup: Sendable {
  /// Computed anew whenever something it is about changes. Nil until it was computed once.
  var status: LiveValue<BackupStatus?> { get }

  var running: LiveValue<[RunningUpload]> { get }

  var tiles: LiveValue<[RowKey: TileUpload]> { get }

  /// How the last run ended.
  var lastRun: LiveValue<RunStop?> { get }

  func settings(_ account: AccountKey) async throws -> BackupSettings

  /// Takes effect at once, on what is on its way too.
  func choose(_ account: AccountKey, _ settings: BackupSettings) async throws

  /// Uploads until nothing is left that can go now, whoever else runs it meanwhile. Cancelling the last one that runs it stops
  /// what is on its way; the journal knows.
  func run(_ reason: RunReason, _ budget: RunBudget) async throws -> RunResult

  /// Uploads photos of the library, whatever album they are in, with backup off and over any network, before everything else.
  /// Those that are not on this device are left out.
  func upload(_ photos: [AssetRef]) async throws -> [ManualUpload]

  func manualUploads() async throws -> [ManualUpload]

  /// What is on its way for them stops, unless automatic backup wants it too.
  func cancel(_ uploads: [Int64]) async throws

  /// Everything that failed, at once.
  func retryFailed() async throws

  /// Photos selected for backup that are not simply backed up, the newest first, each with why.
  func notBackedUp(after: BackupCursor?, limit: Int) async throws -> StandingPage

  /// Takes assets out of the server's trash, as the trash's own restore does, and returns once what backup believes of them
  /// is up to date, or the sync that tells it could not be had. Fails with `AppError` when the server did not restore them.
  func restore(_ assets: [RemoteId]) async throws

  /// Never uploaded again, also once the server has forgotten them, until `allowAgain`. Only for photos the server has in its
  /// trash or no more: what it has otherwise stays as it is.
  func keepOff(_ photos: [DeviceKey]) async throws

  /// They are backed up again as any other photo.
  func allowAgain(_ photos: [DeviceKey]) async throws

  /// Live Photos whose video cannot be read here go without it: the photo alone, or the one the server has already counts as
  /// backed up, and nothing more is tried for the video. For the photo as it is now: an edit goes whole again. A video that can
  /// be read by the time the photo goes is sent all the same.
  func withoutMotion(_ photos: [DeviceKey]) async throws

  /// What failed of these is tried again now, as `retryFailed` does for all.
  func retry(_ photos: [DeviceKey]) async throws

  /// Photos deleted on the server that are still on this device, for the offer to delete them here too: `BackupFacts`'
  /// `deletedOnServer`, without those the user keeps off the server and those on their way to it again. Empty while checking.
  func deletedOnServer() async throws -> [DeletedOnServer]

  /// The bytes the server has of these assets of the user's, as synced: read before a deletion's sync arrives, they find the
  /// copies of this device among `deletedOnServer` afterwards, even where the server keeps no trash.
  func checksums(of assets: [RemoteId]) async throws -> Set<Data>

  /// Asks the server about every selected photo, whatever is believed of it.
  func verify(progress: @escaping @Sendable (Int) -> Void) async -> VerifyOutcome

  /// Takes over what others uploaded. Before any sync after a start or a return: a server row that arrives before the checksum
  /// makes a second row of the same photo. When it returns they may be forgotten; until then they may be absorbed again.
  func absorb(_ outcomes: [UploadOutcome]) async throws
}
