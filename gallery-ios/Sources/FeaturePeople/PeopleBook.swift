import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIMotion
import UITimeline

/// What people pages ask of the rest. The app makes one.
@MainActor public struct PeopleServices {
  public let server: any PeopleServer
  /// What was synced, for when the server cannot be asked. Nil where there is no database yet.
  public let own: (any OwnPeople)?
  public let faces: any FacePictures
  public let strings: Strings
  public var collections: PeopleCollections?
  /// The lists as the server gave them last, kept on the device for this account. Nil keeps nothing.
  public var kept: (any KeptPeople)?
  public var user: () -> RemoteId? = { nil }
  /// From the user's preferences on the server.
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
  public var search: ((SearchStart) -> Void)?
  public init() {}
}

/// Everything the people pages share while the app runs: what the server said last, per list, and what was changed since. It is
/// for one account: the app makes another at a change of account. Each list's last answer is also kept on the device
/// (`PeopleServices.kept`): a page opens with it at once, marked where the server cannot be asked, and the server's new answer
/// takes its place.
@MainActor @Observable public final class PeopleBook {
  @ObservationIgnored public let services: PeopleServices
  @ObservationIgnored public var hooks = PeopleHooks()
  /// Per space (nil for everybody) and filter.
  private(set) var said: [ListKey: ServerSaid<[Person]>] = [:]
  private(set) var edits: [PersonRef: PersonEdit] = [:]
  /// What a person's own page read.
  private(set) var known: [PersonRef: Person] = [:]
  @ObservationIgnored private var reading: [ListKey: Task<Void, Never>] = [:]
  /// The device's copy of a list, read once per list.
  @ObservationIgnored private var restoring: [ListKey: Task<Void, Never>] = [:]
  /// Pictures of faces, files and as drawn, for `FaceView`; whoever else draws faces of this account can share them.
  @ObservationIgnored public let faces: Faces
  /// What is typed in the field of the People list's search. The shell opens it on the page on top, and
  /// every people page reads it.
  public var search = ""
  /// The list's search is open.
  public private(set) var isSearching = false

  struct ListKey: Hashable {
    let space: RemoteId?
    let filter: PeopleFilter
  }

  public init(_ services: PeopleServices) {
    self.services = services
    faces = Faces(services.faces)
  }

  var strings: Strings { services.strings }

  public func startSearch() { isSearching = true }

  /// ✕: nothing typed; the page is as before the search.
  public func endSearch() {
    isSearching = false
    search = ""
  }

  var hasSpaces: Bool { services.capabilities().contains(.sharedSpaces) }

  var collectionPeople: [Person] {
    peopleList(space: nil, query: PeopleQuery(), server: list(nil, .all), everybody: nil, own: nil, edits: edits).people
  }

  func list(_ space: RemoteId?, _ filter: PeopleFilter) -> ServerSaid<[Person]> { said[ListKey(space: space, filter: filter)] ?? ServerSaid() }

  /// Reads it again unless it is being read; first, once, what the device kept of it.
  func refresh(_ space: RemoteId?, _ filter: PeopleFilter) {
    let key = ListKey(space: space, filter: filter)
    restore(key)
    if reading[key] != nil { return }
    var now = said[key] ?? ServerSaid()
    if services.isOffline() {
      // Nothing is asked without the server; what was said stays.
      now.error = .offline
      now.isRefreshing = false
      said[key] = now
      return
    }
    now.isRefreshing = true
    said[key] = now
    let server = services.server, kept = services.kept, at = services.now()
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
      case let .success(people):
        // Only what changed is drawn again: the page keeps its place, and faces already shown stay.
        said[key] = ServerSaid(people, readAt: at)
        await kept?.keep(KeptPeopleList(people, readAt: at), space, filter)
      case let .failure(error):
        var kept = said[key] ?? ServerSaid()
        kept.isRefreshing = false
        kept.error = error
        // Not shown any more, not even as it was: the viewer left the space, or it is gone.
        let isOver = space != nil && Self.isOver(error)
        if isOver { kept.value = nil }
        said[key] = kept
        if isOver { await services.kept?.forget(space, filter) }
      }
    }
  }

  /// What the device kept of a list, unless the server answered first.
  private func restore(_ key: ListKey) {
    guard restoring[key] == nil, said[key]?.value == nil, let kept = services.kept else { return }
    restoring[key] = Task { [weak self] in
      guard let found = await kept.list(key.space, key.filter), let self, said[key]?.value == nil,
        !(key.space != nil && said[key]?.error.map(Self.isOver) == true)
      else { return }
      var now = said[key] ?? ServerSaid()
      now.value = found.people
      now.readAt = found.readAt
      now.isKept = true
      said[key] = now
    }
  }

  static func isOver(_ error: AppError) -> Bool {
    switch error {
    case .forbidden, .gone: true
    default: false
    }
  }

  /// Returns once what the device kept of the list was read, if it is being read.
  func restored(_ space: RemoteId?, _ filter: PeopleFilter) async {
    await restoring[ListKey(space: space, filter: filter)]?.value
  }

  /// Read again when somebody looks: the user came back to where they are listed.
  public func again() {
    for key in said.keys { refresh(key.space, key.filter) }
  }

  func edited(_ ref: PersonRef) -> PersonEdit? { edits[ref] }

  /// The person as far as it is known: their page, else any list, with what the server confirmed since.
  public func best(_ ref: PersonRef) -> Person? {
    let listed = said.values.lazy.compactMap { $0.value?.first { $0.ref == ref } }.first
    guard let found = known[ref] ?? listed else { return nil }
    return edits[ref].map { $0.on(found) } ?? found
  }

  /// Ids of the seven people updated last, newest first, of everybody's list as it was read last: search's Recent row.
  /// ISO dates of one form order as text.
  public func recentlyUpdated() -> [String] {
    let everybody = list(nil, .all).value ?? []
    return PeopleSheet.recentIds(everybody.map { (id: $0.ref.id.description, updated: $0.updatedAt) })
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

  /// One of their faces becomes their picture, drawn everywhere at once from `data`, its file where that is at hand.
  func setPicture(_ person: Person, _ face: RemoteId, data: Data? = nil) async -> AppError? {
    var picture = data
    if picture == nil, !services.isOffline() { picture = await faces.face(face, of: person.ref) }
    var version = person.updatedAt
    let error = await change(person) {
      let answered = try await self.services.server.setPicture(person.ref, to: face)
      version = answered?.updatedAt ?? version
      return answered
    }
    if error == nil, let picture { faces.choose(person.ref, picture, version: version) }
    return error
  }

  /// Their face on this photo becomes their picture.
  func setPicture(_ person: Person, from asset: RemoteId) async -> AppError? {
    if services.isOffline() { return .offline }
    do {
      guard let face = try await services.server.face(of: person.ref, on: asset) else { return .gone }
      return await setPicture(person, face)
    } catch let error as AppError {
      return error
    } catch {
      return .bug(error)
    }
  }

  private func change(
    _ person: Person, _ send: () async throws -> Person?, edit: ((Int64) -> PersonEdit)? = nil
  ) async -> AppError? {
    if services.isOffline() { return .offline }
    let at = services.now()
    do {
      let answered = try await send()
      if let made = edit?(at) { edits[person.ref] = edits[person.ref].map { $0.then(made) } ?? made }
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

