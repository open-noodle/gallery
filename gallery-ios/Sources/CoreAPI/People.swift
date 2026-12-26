import CoreModel
import Foundation

/// People as the server knows them. Hidden people are in no list. Every call goes to the server; only lists are kept, by
/// `KeptPeople`, to be shown while the server is asked again.
public protocol PeopleServer: Sendable {
  /// The viewer's own and those of spaces that show in the timeline, as the web's People page asks (`withSharedSpaces`).
  func everybody(_ filter: PeopleFilter) async throws -> [Person]
  /// The people of one space.
  func people(of space: RemoteId, _ filter: PeopleFilter) async throws -> [Person]
  func person(_ ref: PersonRef) async throws -> Person
  /// The photos of `space` somebody of it is on, for where their faces were not synced.
  func photos(of person: RemoteId, in space: RemoteId) async throws -> [RemoteId]
  /// Who is on a photo, as the server resolves them: a space's people where it reached the viewer through a space.
  func people(on asset: RemoteId, ownedByViewer: Bool) async throws -> [Person]
  /// To the endpoint `ref.write` names. Returns the person as the server now has them.
  func rename(_ ref: PersonRef, to name: String) async throws -> Person?
  func setBirthday(_ ref: PersonRef, to day: BirthDay) async throws -> Person?
}

/// The viewer's own people, as they were synced: for when the server cannot be asked.
public protocol OwnPeople: Sendable {
  func people(of user: RemoteId, minimumFaces: Int) async throws -> [Person]
  /// On one of the viewer's own photos.
  func people(on asset: RemoteId) async throws -> [Person]
  /// The people of `space` as its list on the server has them, built from what the space people streams synced for `user`
  /// (specs/2026-12-04-space-people-sync-design.md). Nil where the last stream did not bring them in full: an older server, one
  /// whose lines could not all be read, or another account's database.
  func people(in space: RemoteId, of user: RemoteId, minimumFaces: Int) async throws -> [Person]?
}

/// The picture of a face. Nil where there is none, or it cannot be had.
public protocol FacePictures: Sendable {
  func picture(of ref: PersonRef, version: String?) async -> Data?
}
