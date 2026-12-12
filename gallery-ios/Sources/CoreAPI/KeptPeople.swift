import CoreModel
import Foundation

/// A list of people as the server gave it last, and when it was asked.
public struct KeptPeopleList: Hashable, Sendable, Codable {
  public var people: [Person]
  /// In milliseconds.
  public var readAt: Int64

  public init(_ people: [Person], readAt: Int64) {
    self.people = people
    self.readAt = readAt
  }
}

/// The last answer of each people list, on the device and for one account: a page opens with it and asks the server behind it
/// (owner, 2026-12-03). The server's people are not synced (person and face sync is the owner's only), so this is all of them
/// the device has. It goes with the account's other caches when its session ends.
public protocol KeptPeople: Sendable {
  /// Nil where none was kept, or it cannot be read.
  func list(_ space: RemoteId?, _ filter: PeopleFilter) async -> KeptPeopleList?
  /// Nothing is kept once the session is over.
  func keep(_ list: KeptPeopleList, _ space: RemoteId?, _ filter: PeopleFilter) async
  /// The server will not say it any more: a space the viewer left, or that is gone.
  func forget(_ space: RemoteId?, _ filter: PeopleFilter) async
}
