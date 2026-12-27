import CoreAPI
import CoreModel
import Foundation

/// Everything the screens are told about backup. Nil is what is not known yet.
public struct Situation: Hashable, Sendable {
  public var status: BackupStatus?
  public var settings: BackupSettings?
  public var albums: [DeviceAlbum]?
  public var index: IndexStatus?
  public var hashing: HashStatus?
  public var link: ServerLink?
  public var report: BackgroundReport
  /// Epoch milliseconds.
  public var now: Int64
  /// Uploads go on when the app is left.
  public var carriesOn: Bool

  public init(
    status: BackupStatus? = nil, settings: BackupSettings? = nil, albums: [DeviceAlbum]? = nil, index: IndexStatus? = nil,
    hashing: HashStatus? = nil, link: ServerLink? = nil, report: BackgroundReport = BackgroundReport(), now: Int64 = 0,
    carriesOn: Bool = false
  ) {
    self.status = status
    self.settings = settings
    self.albums = albums
    self.index = index
    self.hashing = hashing
    self.link = link
    self.report = report
    self.now = now
    self.carriesOn = carriesOn
  }

  public var chosen: [DeviceAlbum] { albums?.filter { $0.selection == .selected } ?? [] }
}

/// How things are. Only `good` may look like success.
public enum Tone: CaseIterable, Sendable { case good, busy, quiet, warn, bad }

/// What the screen says: exactly one of them is true at a time, the first that applies.
public enum Case: String, CaseIterable, Sendable {
  case loading, signedOut, sessionEnded, notSetUp, off, noPhotoAccess, nothingChosen, deviceFull, localNetwork, newNetwork
  /// The server cannot be reached, and what is to be backed up is not known.
  case away
  /// The server cannot be reached.
  case awayWaiting
  /// For a day or more.
  case awaySince
  /// The server cannot be reached, and everything had been backed up.
  case awayDone
  case wrongServer, cannotRead, checking, looking, indexFailed, serverTrouble, quotaFull, wiFi
  /// Only the videos, or only the photos.
  case partWiFi
  /// Something of the above has been in the way for days.
  case stale
  case uploading
  /// The system has them.
  case handed
  case queued, preparing, unread
  /// Only in iCloud, and their turn has not come, or may not.
  case inCloud
  case confirming, failed, trashed, empty
  /// Live Photos whose motion cannot be read wait for the user.
  case noMotion
  /// All the photos the user lets us see.
  case onlyPicked
  /// Nothing is left to do, and yet not all of them are there as they are here.
  case some
  /// The server keeps another copy of every one.
  case kept
  case done

  public var tone: Tone {
    switch self {
    case .loading, .notSetUp, .away, .awayDone, .wiFi, .partWiFi, .queued, .inCloud, .empty: .quiet
    case .checking, .looking, .uploading, .handed, .preparing, .confirming: .busy
    case .off, .nothingChosen, .localNetwork, .newNetwork, .awayWaiting, .indexFailed, .unread, .onlyPicked: .warn
    case .signedOut, .sessionEnded, .noPhotoAccess, .deviceFull, .awaySince, .wrongServer, .cannotRead, .serverTrouble, .quotaFull,
      .stale, .failed: .bad
    // Nothing failed: the user has a choice to make.
    case .noMotion: .warn
    // In the server's trash is where the user put them (Cleanup does): what is backed up is, and nothing is to be fixed.
    case .some, .kept, .done, .trashed: .good
    }
  }

  /// Says of something that it is backed up, or was.
  var isSuccess: Bool { [.awayDone, .onlyPicked, .some, .kept, .done].contains(self) }
}

/// What the user can do about it, as the one button under the sentence.
public enum Remedy: String, CaseIterable, Sendable { case turnOn, chooseAlbums, options, seeFailed, seeTrash, tryNow, backUpNow }

/// `count` is how many the sentence is about, `safe` how many are backed up, `since` a moment it names. `cause` is why, where it
/// is `.stale`. `progress` is how much of all is on the server, nil where that is not known.
public struct Said: Hashable, Sendable {
  public var kind: Case
  public var count = 0
  public var safe = 0
  public var since: Int64?
  public var cause: Case?
  public var progress: Double?
  public var remedy: Remedy?
  public var kept = 0
  /// Kept off the server, as the user chose.
  public var keptOff = 0
  /// Whether `count` and `safe` are known.
  public var isKnown = false

  public init(_ kind: Case) { self.kind = kind }
}

extension BackupTotals {
  /// What has not come to its end: none of it is backed up, and none of it is for the user to settle.
  var pending: Int { waiting + confirming }
  var failingInAll: Int { failing.values.reduce(0, +) }
  /// They need somebody to look at them.
  var troubled: Int { failingInAll + unreadable }

  /// Of all that is chosen. What is on its way counts as far as it is.
  func progress(_ sent: Double) -> Double? {
    total == 0 ? nil : min(1, max(0, (Double(backedUp + keptAsDuplicate + keptOff + heldForAnswer) + min(sent, Double(waiting))) / Double(total)))
  }
}

/// After so long without everything backed up, the reason alone does not say enough.
let staleAfter: Int64 = 3 * day
let day: Int64 = 86_400_000

/// The sentence. Pure: everything it says follows from the situation and nothing else.
public func say(_ s: Situation) -> Said {
  guard let status = s.status else { return Said(.loading) }
  let totals = status.totals, reason = status.reason
  let sending = status.running.reduce(0.0) { $0 + min(1, Double($1.sent) / Double(max($1.total ?? .max, 1))) }
  func said(_ kind: Case, _ count: Int? = nil, since: Int64? = nil, _ remedy: Remedy? = nil) -> Said {
    var said = Said(kind)
    said.count = count ?? totals?.pending ?? 0
    said.safe = totals?.backedUp ?? 0
    said.since = since
    said.progress = totals?.progress(sending)
    said.remedy = remedy
    said.isKnown = totals != nil
    return said
  }
  func only(_ kind: Case, _ remedy: Remedy? = nil) -> Said {
    var said = Said(kind)
    said.remedy = remedy
    return said
  }
  // In the way of everything, whatever there is.
  if reason == .signedOut { return only(.signedOut) }
  if reason == .signedOutByServer { return only(.sessionEnded) }
  guard s.albums != nil else { return Said(.loading) }
  if reason == .off { return s.chosen.isEmpty ? only(.notSetUp, .chooseAlbums) : said(.off, nil, .turnOn) }
  if reason == .noPhotoAccess { return only(.noPhotoAccess) }
  if s.chosen.isEmpty { return only(.nothingChosen, .chooseAlbums) }
  switch reason {
  case .deviceFull: return said(.deviceFull, nil, .tryNow)
  case .localNetworkNotAllowed: return said(.localNetwork)
  case .networkNotApproved: return said(.newNetwork)
  case .offline, .serverUnreachable: return away(s, totals, said)
  case .notThisServer: return said(.wrongServer)
  case .cannotReadServer: return said(.cannotRead)
  case .checking: return only(.checking)
  default: break
  }
  guard let totals else { return only(.checking) }
  if case .failed = s.index?.phase { return said(.indexFailed) }
  if !deviceIsKnown(s) { return said(.looking) }
  // What follows is in the way of what waits: with nothing that waits it is in nobody's way.
  let open = totals.waiting - totals.failingInAll
  if open > 0 {
    switch reason {
    case .serverTrouble: return stale(s, said(.serverTrouble, open, .tryNow))
    case .quotaFull: return stale(s, said(.quotaFull, open))
    case .noWiFi: return stale(s, said(.wiFi, open, .options))
    default: break
    }
  }
  if !status.running.isEmpty { return said(.uploading, totals.pending) }
  if totals.ready > 0 {
    // A video may wait while a photo goes.
    if status.photos == .noWiFi || status.videos == .noWiFi { return stale(s, said(.partWiFi, totals.ready, .options)) }
    return totals.handed > 0 ? said(.handed, totals.pending) : stale(s, said(.queued, open, .backUpNow))
  }
  if totals.handed > 0 { return said(.handed, totals.pending) }
  if totals.hashing > 0 {
    return hashingIsStuck(s.hashing) ? said(.unread, totals.hashing, .tryNow) : said(.preparing, totals.hashing)
  }
  if totals.inCloud > 0 { return stale(s, said(.inCloud, totals.inCloud, .backUpNow)) }
  if totals.confirming > 0 { return said(.confirming, totals.confirming) }
  return settled(s, totals)
}

/// Whether what is on this device is known as of this start of the app.
func deviceIsKnown(_ s: Situation) -> Bool {
  guard let index = s.index, index.completedAt != nil else { return false }
  if case .failed = index.phase { return false }
  return true
}

/// Photos have no checksum because they cannot be read for now. The hasher has nothing else left to do.
func hashingIsStuck(_ hashing: HashStatus?) -> Bool { hashing.map { $0.phase == .upToDate && $0.counts.waiting == 0 } ?? false }

private func away(_ s: Situation, _ totals: BackupTotals?, _ said: (Case, Int?, Int64?, Remedy?) -> Said) -> Said {
  let contact = s.status?.checkedAt
  guard let totals, let contact, deviceIsKnown(s) else { return said(.away, 0, contact, .tryNow) }
  let left = totals.pending + totals.unreadable + totals.noMotion
  if left > 0 {
    return s.now - contact >= day ? said(.awaySince, left, contact, nil) : said(.awayWaiting, left, contact, .tryNow)
  }
  let last = settled(s, totals)
  return last.kind == .done ? said(.awayDone, last.count, contact, .tryNow) : said(.away, 0, contact, .tryNow)
}

private func stale(_ s: Situation, _ said: Said) -> Said {
  guard let good = [s.report.goodAt, s.report.onSince].compactMap(\.self).max(), s.now - good >= staleAfter else { return said }
  var stale = said
  stale.cause = said.kind
  stale.kind = .stale
  stale.since = good
  return stale
}

/// Nothing is on its way any more. What is left is for the user, or there is nothing.
private func settled(_ s: Situation, _ totals: BackupTotals) -> Said {
  func said(_ kind: Case, _ count: Int, _ remedy: Remedy? = nil) -> Said {
    var said = Said(kind)
    said.count = count
    said.safe = totals.backedUp
    said.since = s.status?.checkedAt
    said.progress = totals.progress(0)
    said.remedy = remedy
    said.kept = totals.keptAsDuplicate
    said.keptOff = totals.keptOff
    said.isKnown = true
    return said
  }
  if totals.troubled > 0 { return said(.failed, totals.troubled, .seeFailed) }
  // No button: their card has the choices.
  if totals.noMotion > 0 { return said(.noMotion, totals.noMotion) }
  // No button: what there is to do about them is the one card of photos still on this device.
  if totals.inServerTrash > 0 { return said(.trashed, totals.inServerTrash) }
  if totals.backedUp == 0, totals.keptAsDuplicate == 0, totals.keptOff == 0 { return said(.empty, 0) }
  if totals.backedUp == 0, totals.keptOff == 0 { return said(.kept, totals.keptAsDuplicate) }
  if s.status?.onlyPicked == true { return said(.onlyPicked, totals.backedUp) }
  // Not all of them are there, and that is as the user wanted.
  return totals.keptAsDuplicate + totals.keptOff > 0 ? said(.some, totals.backedUp) : said(.done, totals.backedUp)
}

/// What the account's picture shows. Never a check mark while anything is pending.
public enum BackupMark: Hashable, Sendable {
  case off
  /// Nil: not known how far.
  case working(Double?)
  case waiting, attention, failing, done
}

/// Nil while nothing is known, and where the picture has nothing to add.
public func mark(_ said: Said) -> BackupMark? {
  switch said.kind {
  // Photos in the server's trash are where the user put them (Cleanup puts them there): no "!" for them, and no check either,
  // which would say they are backed up.
  case .loading, .looking, .away, .empty, .trashed: nil
  case .notSetUp, .off, .nothingChosen: .off
  case .uploading, .handed: .working(said.progress)
  case .checking, .preparing, .confirming: .working(nil)
  case .awayWaiting, .wiFi, .partWiFi, .queued, .inCloud: .waiting
  case .noPhotoAccess, .localNetwork, .newNetwork, .wrongServer, .cannotRead, .indexFailed, .unread, .onlyPicked: .attention
  case .signedOut, .sessionEnded, .deviceFull, .awaySince, .serverTrouble, .quotaFull, .stale, .failed: .failing
  case .noMotion: .attention
  case .awayDone, .some, .kept, .done: .done
  }
}

/// Where the backup is, as the month of the newest photo that is left (`BackupStatus.newestLeft`). Never that all of that month
/// or after it is backed up: photos that failed or wait for the user are in none of these.
public enum Reach: Hashable, Sendable {
  /// It is among those that go now.
  case working(Int64)
  /// It goes first when what is in the way is not any more.
  case next(Int64)
}

/// Nil where nothing is left to send, where nothing would go by itself, and while it is not known.
func reach(_ said: Said, _ status: BackupStatus?) -> Reach? {
  // Of a photo without a date nothing is said.
  guard let at = status?.newestLeft, at != 0 else { return nil }
  switch said.kind {
  // The last photo may still be on the page when only videos are left, and those do not go yet.
  case .uploading, .handed, .preparing: return status?.newestLeftWaits == true ? .next(at) : .working(at)
  case .deviceFull, .localNetwork, .newNetwork, .awayWaiting, .awaySince, .serverTrouble, .quotaFull, .wiFi, .partWiFi, .stale,
    .queued, .inCloud: return .next(at)
  case .loading, .signedOut, .sessionEnded, .notSetUp, .off, .noPhotoAccess, .nothingChosen, .away, .awayDone, .wrongServer,
    .cannotRead, .checking, .looking, .indexFailed, .unread, .confirming, .failed, .trashed, .empty, .noMotion, .onlyPicked, .some,
    .kept, .done: return nil
  }
}

// What gets in the way, or will

public enum NoticeAccess: CaseIterable, Sendable { case allowed, notAsked, denied }

/// What the device says about the app. Read whenever a screen returns to the front: settings change behind its back.
public struct SystemFacts: Hashable, Sendable {
  public var backgroundRefresh: Bool
  public var lowPower: Bool
  public var notices: NoticeAccess

  public init(backgroundRefresh: Bool = true, lowPower: Bool = false, notices: NoticeAccess = .allowed) {
    self.backgroundRefresh = backgroundRefresh
    self.lowPower = lowPower
    self.notices = notices
  }
}

/// Each has a card with its own words and its own button.
public enum Problem: String, CaseIterable, Sendable {
  case signedOut, noPhotos, storageFull, localNetwork, newNetwork, wrongServer, server, updateApp, quota, onlyPicked
  /// Part of the server's data cannot be read. It decides nothing about backup.
  case heldPart
  case index, backgroundRefresh, lowPower, notices

  public var isBad: Bool { ![.newNetwork, .heldPart, .index, .backgroundRefresh, .lowPower, .notices].contains(self) }
}

/// The one the sentence is about first, then what the device does, then what may come.
public func problemsOf(_ s: Situation, _ system: SystemFacts) -> [Problem] {
  guard let status = s.status else { return [] }
  let said = say(s), reason = status.reason
  if [.loading, .notSetUp].contains(said.kind) { return [] }
  if reason == .signedOut || reason == .signedOutByServer { return [.signedOut] }
  var out: [Problem] = []
  switch reason {
  case .noPhotoAccess: out.append(.noPhotos)
  case .deviceFull: out.append(.storageFull)
  case .localNetworkNotAllowed: out.append(.localNetwork)
  case .networkNotApproved: out.append(.newNetwork)
  case .notThisServer: out.append(.wrongServer)
  // Without any network there is nothing to tell about the server.
  case .serverUnreachable where s.link?.offline != true && said.kind == .awaySince: out.append(.server)
  case .cannotReadServer: out.append(.updateApp)
  default: break
  }
  if reason != .cannotReadServer, !status.held.isEmpty { out.append(.heldPart) }
  if said.kind == .quotaFull || said.cause == .quotaFull { out.append(.quota) }
  if status.onlyPicked { out.append(.onlyPicked) }
  if reason == .off { return out }
  if said.kind == .indexFailed { out.append(.index) }
  if !system.backgroundRefresh { out.append(.backgroundRefresh) }
  if system.lowPower { out.append(.lowPower) }
  if system.notices != .allowed { out.append(.notices) }
  return out
}
