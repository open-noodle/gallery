import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeaturePeople

/// What the people pages do with the server and without it.
@MainActor struct PeopleModelTests {
  final class Server: PeopleServer {
    struct State {
      var everybody: Result<[Person], AppError> = .success([])
      var space: Result<[Person], AppError> = .success([])
      var write: AppError?
      var person: Result<Person, AppError> = .failure(.gone)
      var calls: [String] = []
    }
    let state = Mutex(State())

    func everybody(_ filter: PeopleFilter) async throws -> [Person] {
      try state.withLock { $0.calls.append("everybody \(filter)"); return try $0.everybody.get() }
    }
    func people(of space: RemoteId, _ filter: PeopleFilter) async throws -> [Person] {
      try state.withLock { $0.calls.append("space \(filter)"); return try $0.space.get() }
    }
    func person(_ ref: PersonRef) async throws -> Person { try state.withLock { try $0.person.get() } }
    func photos(of person: RemoteId, in space: RemoteId) async throws -> [RemoteId] { throw AppError.gone }
    func people(on asset: RemoteId, ownedByViewer: Bool) async throws -> [Person] {
      state.withLock { $0.calls.append("on \(ownedByViewer)") }
      return [Person(PersonRef(RemoteId(high: 5, low: 5)), name: "Theirs", isOthers: !ownedByViewer)]
    }
    func rename(_ ref: PersonRef, to name: String) async throws -> Person? {
      try state.withLock { s in
        s.calls.append("rename \(ref.write)")
        if let e = s.write { throw e }
        return nil
      }
    }
    func setBirthday(_ ref: PersonRef, to day: BirthDay) async throws -> Person? {
      try state.withLock { s in
        s.calls.append("birthday \(ref.write) \(day.wire)")
        if let e = s.write { throw e }
        return nil
      }
    }
    var calls: [String] { state.withLock { $0.calls } }
  }

  struct Own: OwnPeople {
    var people: [Person]
    /// A space's people as synced; nil where they are not.
    var inSpace: [Person]?
    func people(of user: RemoteId, minimumFaces: Int) async throws -> [Person] { people }
    func people(on asset: RemoteId) async throws -> [Person] { people }
    func people(in space: RemoteId, of user: RemoteId, minimumFaces: Int) async throws -> [Person]? { inSpace }
  }

  struct NoFaces: FacePictures { func picture(of ref: PersonRef, version: String?) async -> Data? { nil } }

  static let user = RemoteId(high: 1, low: 1)
  static func text(_ e: AppError?) -> String { e.map { "\($0)" } ?? "none" }
  static let ann = Person(PersonRef(RemoteId(high: 2, low: 2)), name: "Ann", photos: 3)
  static let spaced = Person(PersonRef(RemoteId(high: 2, low: 2), space: RemoteId(high: 3, low: 3)), name: "Spaced")

  final class Flags: @unchecked Sendable {
    var offline = false
    var spaces = true
    var role: SpaceRole?
  }

  func book(_ server: Server, own: [Person] = [], flags: Flags = Flags()) -> PeopleBook {
    var s = PeopleServices(server: server, own: Own(people: own), faces: NoFaces(), strings: StringCatalog.shared.strings(.english))
    s.user = { Self.user }
    s.isOffline = { flags.offline }
    s.capabilities = { Capabilities(flags.spaces ? [.sharedSpaces] : [], loaded: true) }
    s.role = { _ in flags.role }
    return PeopleBook(s)
  }

  /// Waits for what the model started; nothing here sleeps for longer than it must.
  func settle(_ done: () -> Bool) async {
    for _ in 0..<200 where !done() { await Task.yield() }
  }

  @Test func theServersListIsShownAndItsFilterSentOnlyWhereThereArePets() async {
    let server = Server()
    server.state.withLock { $0.everybody = .success([Self.ann]) }
    let flags = Flags()
    let model = PeopleModel(book(server, flags: flags))
    model.filter(.pets)
    model.appear()
    await settle { model.list.origin == .server }
    #expect(model.list.people.map(\.name) == ["Ann"])
    #expect(server.calls.contains("everybody pets"))
    flags.spaces = false
    let stock = PeopleModel(book(server, flags: flags))
    stock.filter(.pets)
    #expect(stock.asked.filter == .all, "a stock server has no pets to filter by")
  }

  @Test func withoutTheServerTheViewersOwnAreShownAndNothingIsAsked() async {
    let server = Server()
    let flags = Flags()
    flags.offline = true
    let model = PeopleModel(book(server, own: [Self.ann], flags: flags))
    model.appear()
    await settle { model.list.origin == .device }
    #expect(model.list.origin == .device && model.list.people.map(\.name) == ["Ann"])
    #expect(server.calls.isEmpty)
  }

  @Test func aRefusedNameChangesNothingAndSaysWhy() async {
    let server = Server()
    server.state.withLock { $0.everybody = .success([Self.ann]); $0.write = .forbidden }
    let book = book(server)
    let model = PeopleModel(book)
    model.appear()
    await settle { model.list.origin == .server }
    #expect(Self.text(await book.rename(Self.ann, "Anna")) == "forbidden")
    #expect(model.list.people.map(\.name) == ["Ann"], "put back: it never changed")
    server.state.withLock { $0.write = nil }
    #expect(Self.text(await book.rename(Self.ann, "Anna")) == "none")
    #expect(model.list.people.map(\.name) == ["Anna"], "shown once the server took it")
  }

  @Test func offlineNothingIsSentAndNothingKeptForLater() async {
    let server = Server()
    let flags = Flags()
    flags.offline = true
    let book = book(server, flags: flags)
    #expect(Self.text(await book.rename(Self.ann, "Anna")) == "offline")
    #expect(Self.text(await book.setBirthday(Self.ann, BirthDay(year: 2000, month: 1, day: 1))) == "offline")
    flags.offline = false
    #expect(server.calls.isEmpty)
    #expect(book.edited(Self.ann.ref) == nil)
  }

  /// Flutter's `updateName`/`updateBirthday` routing, through the page: a space's person to its space.
  @Test func editsGoToTheEndpointOfTheProfile() async {
    let server = Server()
    let book = book(server)
    _ = await book.rename(Self.spaced, "S")
    _ = await book.setBirthday(Self.ann, BirthDay(year: 2001, month: 2, day: 3))
    #expect(server.calls == ["rename \(Self.spaced.ref.write)", "birthday \(Self.ann.ref.write) 2001-02-03"])
    #expect(Self.spaced.ref.write == .space(RemoteId(high: 3, low: 3), RemoteId(high: 2, low: 2)))
  }

  @Test func aSpacesViewerSeesItsPeopleReadOnly() async {
    let server = Server()
    let flags = Flags()
    flags.role = .viewer
    let model = PersonModel(book(server, flags: flags), Self.spaced.ref)
    model.book.remember(Self.spaced)
    model.appear()
    await settle { model.access(.personName) == .hidden }
    #expect(model.access(.personName) == .hidden && model.access(.personBirthday) == .hidden)
    flags.role = .editor
    let editor = PersonModel(book(server, flags: flags), Self.spaced.ref)
    editor.book.remember(Self.spaced)
    #expect(editor.access(.personName) == .allowed, "before the role is known the server decides")
  }

  /// A host that makes the page's model where it describes the page makes another each time it is described again, and the
  /// page loads only the first: the answer to that one's read is the book's, so the model that took its place shows the person
  /// instead of loading for ever (the bench's shell described it again while Ann's page was still asking).
  @Test func aPersonsReadReachesTheBookAfterItsPageWasDescribedAgain() async {
    let server = Server()
    server.state.withLock { $0.person = .success(Self.ann) }
    let book = book(server)
    var asked: PersonModel? = PersonModel(book, Self.ann.ref)
    asked?.appear()
    asked = nil
    let shown = PersonModel(book, Self.ann.ref)
    await settle { shown.person != nil }
    #expect(shown.person?.name == "Ann")
  }

  /// The strip reads what was synced for the viewer's own photo, the server for anyone else's, and offers names only on its own.
  @Test func whoIsOnAPhotoComesFromWhereItCan() async {
    let server = Server()
    let model = PhotoPeopleModel(book(server, own: [Self.ann]))
    model.show(RemoteId(high: 9, low: 9), owner: Self.user)
    await settle { !model.people.isEmpty }
    #expect(model.people.map(\.name) == ["Ann"] && server.calls.isEmpty)
    #expect(model.access(Self.ann) == .allowed)
    model.show(RemoteId(high: 9, low: 8), owner: RemoteId(high: 7, low: 7))
    await settle { model.people.first?.name == "Theirs" }
    #expect(server.calls == ["on false"])
    #expect(model.access(model.people[0]) == .hidden, "read-only on another's photo")
  }
}
