import CoreModel
import Foundation

// Memories sync for their owner alone, so the server's lists come first: they also hold those made of photos that somebody shares
// with the viewer through a space. What was synced stands in where the server cannot be asked.

/// A photo of a memory. One that is not here yet, or never will be, is shown from what the server said beside its memory.
public struct MemoryPhoto: Hashable, Sendable {
  public var facts: PhotoFacts
  /// The wall clock where it was taken, as if it were UTC (epoch milliseconds).
  public var localDateTime: Int64?

  public init(_ facts: PhotoFacts, localDateTime: Int64? = nil) {
    self.facts = facts
    self.localDateTime = localDateTime
  }

  public var id: RemoteId? { facts.ref.remote }

  /// It has a row here, and so a place in a timeline. No row of the database has a high half.
  public var isHere: Bool { facts.ref.row.high == 0 }

  /// The day it was taken, there.
  public func day(in zone: TimeZone) -> CalendarDay {
    if let localDateTime { return CalendarDay(number: wholeDays(localDateTime)) }
    return CalendarDay(Date(timeIntervalSince1970: Double(facts.createdAt) / 1000), in: zone)
  }
}

/// Days since 1970 of a time that is written as if it were UTC.
func wholeDays(_ milliseconds: Int64) -> Int {
  let day: Int64 = 86_400_000
  return Int(milliseconds >= 0 ? milliseconds / day : (milliseconds - day + 1) / day)
}

public struct Memory: Hashable, Sendable, Identifiable {
  public let id: RemoteId
  public let kind: MemoryKind
  /// What the server wrote about it, as JSON: facts, which the reader's language makes a title of (`MemoryFacts`).
  public let data: Data
  public let isSaved: Bool
  /// The day it is about: a date, kept as its midnight in UTC.
  public let memoryAt: Int64
  /// The first day it is shown, kept the same way.
  public let showAt: Int64?
  /// It was opened, on any device. Only a year recap is ever said to be.
  public let isSeen: Bool
  /// The year it is the recap of. Nil for every other memory.
  public let recapYear: Int?
  /// In the order they were taken. Never empty.
  public let photos: [MemoryPhoto]

  /// Nil without photos: there is nothing to show.
  public init?(
    id: RemoteId, kind: MemoryKind, data: Data, isSaved: Bool = false, memoryAt: Int64 = 0, showAt: Int64? = nil, isSeen: Bool = false,
    photos: [MemoryPhoto]
  ) {
    if photos.isEmpty { return nil }
    self.id = id
    self.kind = kind
    self.data = data
    self.isSaved = isSaved
    self.memoryAt = memoryAt
    self.showAt = showAt
    self.isSeen = isSeen
    recapYear = kind == .rule ? MemoryFacts(json: data).recapYear : nil
    self.photos = photos
  }

  public var cover: MemoryPhoto { photos[0] }
  public var day: CalendarDay { CalendarDay(number: wholeDays(memoryAt)) }

  public func with(data: Data) -> Memory {
    Memory(id: id, kind: kind, data: data, isSaved: isSaved, memoryAt: memoryAt, showAt: showAt, isSeen: isSeen, photos: photos) ?? self
  }

  /// A year recap comes before every other memory until it is opened, for up to a week: the server's rule, which the web and both apps
  /// have too. Its first day is a date, so it is the viewer's day that counts.
  public func isNewRecap(on day: CalendarDay) -> Bool {
    guard recapYear != nil, !isSeen, let showAt else { return false }
    return (0..<7).contains(day.number - wholeDays(showAt))
  }
}

extension [Memory] {
  /// A new year recap first, and the others as they were.
  public func newRecapFirst(on day: CalendarDay) -> [Memory] {
    let new = filter { $0.isNewRecap(on: day) }
    return new.isEmpty ? self : new + filter { !$0.isNewRecap(on: day) }
  }
}

extension MemoryKind {
  /// The server's name for it, or the database's. One of a later server has its photos and whatever title it was given.
  public init(named name: String) {
    switch name {
    case "on_this_day", "onThisDay": self = .onThisDay
    case "birthday": self = .birthday
    default: self = .rule
    }
  }
}

/// What is known here of the photos of memories.
public struct KnownPhotos: Sendable {
  public var shown: [RemoteId: MemoryPhoto]
  /// Locked, archived, hidden or in the trash since.
  public var gone: Set<RemoteId>

  public init(shown: [RemoteId: MemoryPhoto] = [:], gone: Set<RemoteId> = []) {
    self.shown = shown
    self.gone = gone
  }
}

/// Memories as they were synced: the viewer's own.
public protocol SyncedMemories: Sendable {
  /// Those to be shown on `day`.
  func lane(of account: AccountKey, on day: CalendarDay) async throws -> [Memory]
  /// All that were to be shown by `day`.
  func all(of account: AccountKey, by day: CalendarDay, saved: Bool) async throws -> [Memory]
  /// Whatever its day.
  func one(of account: AccountKey, _ id: RemoteId) async throws -> Memory?
  func known(_ photos: [RemoteId]) async throws -> KnownPhotos
  /// A space of `user` that has the photo.
  func space(with photo: RemoteId, for user: RemoteId) async throws -> RemoteId?
  /// Which memories there are, or which photos are in them, has changed.
  func memoryChanges() -> AsyncStream<Void>
  /// Something that `known` reads has changed.
  func photoChanges() -> AsyncStream<Void>
}

/// Where the next page of all memories begins.
public struct MemoryCursor: Hashable, Sendable {
  public let page: Int
  /// Rows of the server's, before it leaves out what the viewer does not want or may not see. Nil where it does not say.
  public let total: Int?
  public let seen: Set<RemoteId>

  public init(page: Int, total: Int?, seen: Set<RemoteId>) {
    self.page = page
    self.total = total
    self.seen = seen
  }
}

public struct MemoryPage: Hashable, Sendable {
  public let memories: [Memory]
  /// Nil: there is no more.
  public let next: MemoryCursor?

  public init(_ memories: [Memory], next: MemoryCursor? = nil) {
    self.memories = memories
    self.next = next
  }
}

public protocol Memories: Sendable {
  /// The user wants them. Until it is known they do, which is the server's default.
  var isOn: LiveValue<Bool> { get }

  /// Today's, empty where there are none. Nil while nothing is known.
  var lane: LiveValue<[Memory]?> { get }

  /// What is shown may be out of date: the app came to the front, or the user asks.
  func refresh()

  /// Everything there is, from the server.
  func page(saved: Bool, after: MemoryCursor?) async throws -> MemoryPage

  /// Without the server: the viewer's own.
  func synced(saved: Bool) async -> [Memory]

  /// One that was synced: a link is never about somebody else's, since the server shows one by its id to its owner alone.
  func one(_ id: RemoteId) async -> Memory?

  /// A year recap was opened: from now on it is a memory like the others. Only the server keeps that, so without it nothing happens.
  func markSeen(_ id: RemoteId) async

  /// Saved ones stay when their days are over. False when that did not happen.
  func setSaved(_ id: RemoteId, _ on: Bool) async -> Bool

  /// The space whose timeline has the photo, where the viewer has it only through one. A photo of their own is in their timeline,
  /// whatever else it is in.
  func space(of photo: MemoryPhoto) async -> RemoteId?
}
