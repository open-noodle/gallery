import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIMotion

/// What people pages ask of the rest. The app makes one.
@MainActor public struct PeopleServices {
  public let server: any PeopleServer
  /// What was synced, for when the server cannot be asked. Nil where there is no database yet.
  public let own: (any OwnPeople)?
  public let faces: any FacePictures
  public let strings: Strings
  public var user: () -> RemoteId? = { nil }
  /// From the user's preferences on the server (Android spec 4.4, rule 10).
  public var minimumFaces: () -> Int = { 3 }
  public var capabilities: () -> Capabilities = { .unknown }
  public var isOffline: () -> Bool = { false }
  public var isReadOnly: () -> Bool = { false }
  /// The viewer's role in a space, nil while it is not known: then the server decides (`driftSpaceEditableProvider`).
  public var role: (RemoteId) async -> SpaceRole? = { _ in nil }
  /// Sort and filter, as the user left them.
  public var query: () -> PeopleQuery = { PeopleQuery() }
  public var setQuery: (PeopleQuery) -> Void = { _ in }
  public var now: () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
  public var feel: (Haptic) -> Void = { _ in }

  public init(server: any PeopleServer, own: (any OwnPeople)?, faces: any FacePictures, strings: Strings) {
    self.server = server
    self.own = own
    self.faces = faces
    self.strings = strings
  }
}

/// What other slices do from people. Without one, its control is not shown.
@MainActor public struct PeopleHooks {
  public var open: ((PersonRef) -> Void)?
  /// Search with this person chosen (21).
  public var search: ((Person) -> Void)?
  public init() {}
}

/// Everything the people pages share while the app runs: what the server said last, per list, and what was changed since.
/// Nothing of it is kept on disk, and it is for one account: the app makes another at a change of account.
@MainActor @Observable public final class PeopleBook {
  @ObservationIgnored public let services: PeopleServices
  @ObservationIgnored public var hooks = PeopleHooks()
  /// Per space (nil for everybody) and filter.
  private(set) var said: [ListKey: ServerSaid<[Person]>] = [:]
  private(set) var edits: [PersonRef: PersonEdit] = [:]
  /// What a person's own page read.
  private(set) var known: [PersonRef: Person] = [:]
  @ObservationIgnored private var reading: [ListKey: Task<Void, Never>] = [:]
  @ObservationIgnored let pictures: FaceCache

  struct ListKey: Hashable {
    let space: RemoteId?
    let filter: PeopleFilter
  }

  public init(_ services: PeopleServices) {
    self.services = services
    pictures = FaceCache(services.faces)
  }

  var strings: Strings { services.strings }
  var hasSpaces: Bool { services.capabilities().contains(.sharedSpaces) }

  func list(_ space: RemoteId?, _ filter: PeopleFilter) -> ServerSaid<[Person]> { said[ListKey(space: space, filter: filter)] ?? ServerSaid() }

  /// Reads it again unless it is being read.
  func refresh(_ space: RemoteId?, _ filter: PeopleFilter) {
    let key = ListKey(space: space, filter: filter)
    if reading[key] != nil { return }
    var now = said[key] ?? ServerSaid()
    if services.isOffline() {
      // Nothing is asked without the server (4.12); what was said stays.
      now.error = .offline
      now.isRefreshing = false
      said[key] = now
      return
    }
    now.isRefreshing = true
    said[key] = now
    let server = services.server, at = services.now()
    reading[key] = Task { [weak self] in
      let result: Result<[Person], AppError>
      do {
        if let space {
          result = .success(try await server.people(of: space, filter))
        } else {
          result = .success(try await server.everybody(filter))
        }
      } catch let error as AppError {
        result = .failure(error)
      } catch {
        result = .failure(.bug(error))
      }
      guard let self else { return }
      reading[key] = nil
      switch result {
      case let .success(people): said[key] = ServerSaid(people, readAt: at)
      case let .failure(error):
        var kept = said[key] ?? ServerSaid()
        kept.isRefreshing = false
        kept.error = error
        said[key] = kept
      }
    }
  }

  /// Read again when somebody looks: the user came back to where they are listed.
  public func again() {
    for key in said.keys { refresh(key.space, key.filter) }
  }

  func edited(_ ref: PersonRef) -> PersonEdit? { edits[ref] }

  /// The person as far as it is known: their page, else any list, with what the server confirmed since.
  func best(_ ref: PersonRef) -> Person? {
    let listed = said.values.lazy.compactMap { $0.value?.first { $0.ref == ref } }.first
    guard let found = known[ref] ?? listed else { return nil }
    return edits[ref].map { $0.on(found) } ?? found
  }

  func remember(_ person: Person) { known[person.ref] = person }

  // MARK: Changes

  /// Nil when the server did it. Nothing is changed here before it did, and nothing is kept to send later.
  func rename(_ person: Person, _ name: String) async -> AppError? {
    await change(person) { try await self.services.server.rename(person.ref, to: name) } edit: { PersonEdit(at: $0, name: name) }
  }

  func setBirthday(_ person: Person, _ day: BirthDay) async -> AppError? {
    await change(person) { try await self.services.server.setBirthday(person.ref, to: day) } edit: {
      PersonEdit(at: $0, birthDate: day)
    }
  }

  private func change(
    _ person: Person, _ send: () async throws -> Person?, edit: (Int64) -> PersonEdit
  ) async -> AppError? {
    if services.isOffline() { return .offline }
    let at = services.now()
    do {
      let answered = try await send()
      let made = edit(at)
      edits[person.ref] = edits[person.ref].map { $0.then(made) } ?? made
      if let answered { known[person.ref] = answered }
      services.feel(.confirm)
      return nil
    } catch let error as AppError {
      services.feel(.reject)
      return error
    } catch {
      services.feel(.reject)
      return .bug(error)
    }
  }
}

/// Pictures of faces, decoded, while the app runs. Few: a page shows dozens.
actor FaceCache {
  private let faces: any FacePictures
  private var kept: [String: Data] = [:]
  private var order: [String] = []
  static let most = 300

  init(_ faces: any FacePictures) { self.faces = faces }

  func data(_ ref: PersonRef, _ version: String?) async -> Data? {
    let key = "\(ref.space?.description ?? "")/\(ref.id)/\(version ?? "")"
    if let data = kept[key] { return data }
    guard let data = await faces.picture(of: ref, version: version) else { return nil }
    kept[key] = data
    order.append(key)
    if order.count > Self.most { kept[order.removeFirst()] = nil }
    return data
  }
}
