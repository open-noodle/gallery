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
  /// The faces found of them, a page at a time from 1, for choosing their picture: the web's list.
  func faces(of ref: PersonRef, page: Int) async throws -> PersonFaces
  /// Their face on one photo; nil where there is none.
  func face(of ref: PersonRef, on asset: RemoteId) async throws -> RemoteId?
  /// Makes one of their faces their picture.
  func setPicture(_ ref: PersonRef, to face: RemoteId) async throws -> Person?
  /// Somebody other than `ref` who has the name already, hidden ones among them where the web looks for those too.
  func namesake(of ref: PersonRef, named name: String, in scope: NamesakeScope) async throws -> Person?
  /// `ref` becomes `other`, who keeps their name; `ref` is gone then. `confirmed` answers `needsConfirmation`.
  func merge(_ ref: PersonRef, into other: PersonRef, confirmed: Bool) async throws -> MergeAnswer
}

extension PeopleServer {
  public func namesake(of ref: PersonRef, named name: String, in scope: NamesakeScope) async throws -> Person? { nil }
  public func merge(_ ref: PersonRef, into other: PersonRef, confirmed: Bool) async throws -> MergeAnswer { throw AppError.unsupported }
}

/// What the server says to a merge.
public enum MergeAnswer: Hashable, Sendable {
  case merged
  /// It would merge people of somebody else as well, which the administrator allows only when it is said again.
  case needsConfirmation
  case refused(MergeRefusal)
}

/// Why nothing was merged.
public enum MergeRefusal: Hashable, Sendable {
  /// It would merge people of somebody else as well, which the administrator does not allow.
  case acrossOwners
  case notAccessible
  /// Something changed the same people at the same time.
  case conflict
  case other
}

/// One face of somebody, on one photo.
public struct PersonFace: Hashable, Sendable, Identifiable {
  public let id: RemoteId
  /// The day of the photo, as the server writes it.
  public let takenAt: String?
  /// It is their picture now.
  public let isPicture: Bool

  public init(_ id: RemoteId, takenAt: String? = nil, isPicture: Bool = false) {
    self.id = id
    self.takenAt = takenAt
    self.isPicture = isPicture
  }
}

public struct PersonFaces: Sendable {
  public var faces: [PersonFace]
  public var hasMore: Bool

  public init(_ faces: [PersonFace] = [], hasMore: Bool = false) {
    self.faces = faces
    self.hasMore = hasMore
  }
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
  /// One of their faces, cut out as their picture would be.
  func picture(ofFace face: RemoteId, of ref: PersonRef) async -> Data?
  /// `data` is their picture now, in the version named; one without a version is out of date.
  func keep(_ data: Data, of ref: PersonRef, version: String?)
}

extension FacePictures {
  public func picture(ofFace face: RemoteId, of ref: PersonRef) async -> Data? { nil }
  public func keep(_ data: Data, of ref: PersonRef, version: String?) {}
}
