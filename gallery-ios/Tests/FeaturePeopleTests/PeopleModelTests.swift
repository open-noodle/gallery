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
      var faceOn: RemoteId?
      var namesake: Result<Person?, AppError> = .success(nil)
      var merge: Result<MergeAnswer, AppError> = .success(.merged)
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
    func faces(of ref: PersonRef, page: Int) async throws -> PersonFaces { PersonFaces() }
    func face(of ref: PersonRef, on asset: RemoteId) async throws -> RemoteId? {
      state.withLock { s in
        s.calls.append("face \(ref.write) \(asset)")
        return s.faceOn
      }
    }
    func setPicture(_ ref: PersonRef, to face: RemoteId) async throws -> Person? {
      try state.withLock { s in
        s.calls.append("picture \(ref.write) \(face)")
        if let e = s.write { throw e }
        return Person(ref, name: "Ann", updatedAt: "2026-02-02T00:00:00.000Z")
      }
    }
    func namesake(of ref: PersonRef, named name: String, in scope: NamesakeScope) async throws -> Person? {
      try state.withLock { s in
        s.calls.append("namesake \(name) \(scope)")
        return try s.namesake.get()
      }
    }
    func merge(_ ref: PersonRef, into other: PersonRef, confirmed: Bool) async throws -> MergeAnswer {
      try state.withLock { s in
        s.calls.append("merge \(ref.write) into \(other.write) \(confirmed)")
        return try s.merge.get()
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

  static let rex = Person(PersonRef(RemoteId(high: 4, low: 4)), name: "", photos: 1, isPet: true)

  /// Everybody's list read, and the pets' where the page looks for them.
  private func looked(_ model: PeopleModel) async {
    model.appear()
    await settle { model.list.origin == .server && !model.list.isRefreshing }
    guard model.looksForPets else { return }
    model.lookForPets()
    await settle { !model.book.list(model.space, .pets).isRefreshing }
  }

  @Test func peopleAndPetsAreToldApartWhileThereIsAPetOrAChoiceToUndo() async {
    let server = Server()
    server.state.withLock { $0.everybody = .success([Self.ann]) }
    let model = PeopleModel(book(server))
    #expect(!model.canFilter, "not known yet")
    // Asked for pets this server answers with everybody, as an older one does.
    await looked(model)
    #expect(server.calls == ["everybody all", "everybody pets"])
    #expect(!model.canFilter, "nobody of them is a pet")
    for chosen in [PeopleFilter.pets, .people] {
      model.filter(chosen)
      #expect(model.canFilter && !model.looksForPets, "\(chosen) can be left again")
      model.filter(.all)
      #expect(!model.canFilter)
    }
  }

  @Test func aPetInTheListIsEnoughAndNothingMoreIsAsked() async {
    let server = Server()
    server.state.withLock { $0.everybody = .success([Self.ann, Self.rex]) }
    let model = PeopleModel(book(server))
    await looked(model)
    #expect(model.canFilter && !model.looksForPets)
    #expect(server.calls == ["everybody all"])
  }

  @Test func aPetOnlyThePetsListHasIsFoundOnASpacesPageToo() async {
    for space in [nil, RemoteId(high: 3, low: 3)] {
      let server = Server()
      server.state.withLock { $0.everybody = .success([Self.ann]); $0.space = .success([Self.ann]) }
      let model = PeopleModel(book(server), space: space)
      model.appear()
      await settle { model.looksForPets }
      #expect(!model.canFilter)
      server.state.withLock { $0.everybody = .success([Self.rex]); $0.space = .success([Self.rex]) }
      model.lookForPets()
      await settle { model.canFilter }
      #expect(model.canFilter)
    }
  }

  @Test func petsAreNotLookedForWithoutSpacesNorBeforeTheServerSaidWhoThereIs() async {
    let server = Server()
    let flags = Flags()
    flags.offline = true
    let away = PeopleModel(book(server, own: [Self.ann], flags: flags))
    away.appear()
    await settle { away.list.origin == .device }
    #expect(!away.looksForPets && !away.canFilter)
    flags.offline = false
    flags.spaces = false
    server.state.withLock { $0.everybody = .success([Self.ann]) }
    let stock = PeopleModel(book(server, flags: flags))
    await looked(stock)
    #expect(!stock.looksForPets && !stock.canFilter)
    #expect(server.calls == ["everybody all"])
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

  static let face = RemoteId(high: 6, low: 6)
  static let photo = RemoteId(high: 9, low: 9)

  @Test func aPictureGoesToTheEndpointOfTheProfileAndOnlyWhenTheServerCanBeAsked() async {
    let server = Server(), flags = Flags()
    let book = book(server, flags: flags)
    #expect(Self.text(await book.setPicture(Self.spaced, Self.face)) == "none")
    #expect(server.calls == ["picture \(Self.spaced.ref.write) \(Self.face)"])
    server.state.withLock { $0.write = .forbidden }
    #expect(Self.text(await book.setPicture(Self.ann, Self.face)) == "forbidden")
    flags.offline = true
    server.state.withLock { $0.calls = [] }
    #expect(Self.text(await book.setPicture(Self.ann, Self.face)) == "offline")
    #expect(Self.text(await book.setPicture(Self.ann, from: Self.photo)) == "offline")
    #expect(server.calls.isEmpty)
  }

  /// "Set as featured photo": their face on the photo, and nothing where they are not on it.
  @Test func aPhotosFaceOfThemBecomesTheirPicture() async {
    let server = Server()
    let book = book(server)
    #expect(Self.text(await book.setPicture(Self.ann, from: Self.photo)) == "gone")
    server.state.withLock { $0.faceOn = Self.face; $0.calls = [] }
    #expect(Self.text(await book.setPicture(Self.ann, from: Self.photo)) == "none")
    #expect(server.calls == ["face \(Self.ann.ref.write) \(Self.photo)", "picture \(Self.ann.ref.write) \(Self.face)"])
  }

  /// A name changed before is not laid over a list again because of a picture chosen after that list was read.
  @Test func aPictureDoesNotRenewAnEarlierName() async {
    let server = Server()
    let book = book(server)
    _ = await book.rename(Self.ann, "Anna")
    let before = book.edited(Self.ann.ref)
    _ = await book.setPicture(Self.ann, Self.face)
    #expect(book.edited(Self.ann.ref) == before)
  }

  @Test func whoMayNameThemMayChooseTheirPictureOnAGalleryServer() {
    var facts = EditFacts(person: Self.spaced, spaceRole: .viewer, hasSpaces: true)
    #expect(editAccess(.personPicture, facts) == .hidden)
    facts.spaceRole = .editor
    #expect(editAccess(.personPicture, facts) == .allowed)
    facts.isOnline = false
    #expect(editAccess(.personPicture, facts) == .disabled(.offline))
    facts = EditFacts(person: Self.ann, hasSpaces: true)
    #expect(editAccess(.personPicture, facts) == .allowed)
    facts.isReadOnly = true
    #expect(editAccess(.personPicture, facts) == .hidden)
    #expect(editAccess(.personPicture, EditFacts(person: Self.ann)) == .hidden, "stock Immich lists no faces of a person")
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

  // MARK: a name somebody has already

  static let mira = Person(PersonRef(RemoteId(high: 6, low: 6)), name: "Mira", photos: 9)

  /// Whoever had the name stays; who was named is in no list any more, also not in one that was asked for before.
  @Test func whoWasMergedIsGoneFromEveryListAndTheOtherStays() async throws {
    let server = Server()
    server.state.withLock { $0.everybody = .success([Self.ann, Self.mira]); $0.person = .success(Self.mira) }
    let book = book(server, own: [Self.ann, Self.mira]), model = PeopleModel(book)
    model.appear()
    await settle { model.list.origin == .server }
    let strip = PhotoPeopleModel(book)
    strip.show(RemoteId(high: 7, low: 7), owner: Self.user)
    await settle { !strip.present.isEmpty }
    #expect(strip.present.map(\.name) == ["Ann", "Mira"])
    #expect(try await book.merge(Self.ann, into: Self.mira, confirmed: false).get() == .merged)
    #expect(model.list.people.map(\.ref) == [Self.mira.ref])
    await settle { !book.list(nil, .all).isRefreshing }
    #expect(model.list.people.map(\.ref) == [Self.mira.ref], "the server's list was from before")
    #expect(strip.present.map(\.ref) == [Self.mira.ref], "synced still as it was, and shown once")
    #expect(book.best(Self.ann.ref) == nil && book.survivor(Self.ann.ref) == Self.mira.ref)
  }

  @Test func nothingChangesHereWhereTheServerDidNotMerge() async {
    let server = Server()
    server.state.withLock { $0.everybody = .success([Self.ann, Self.mira]) }
    let book = book(server), model = PeopleModel(book)
    model.appear()
    await settle { model.list.origin == .server }
    for answer in [Result<MergeAnswer, AppError>.success(.needsConfirmation), .success(.refused(.acrossOwners)), .failure(.unreachable)] {
      server.state.withLock { $0.merge = answer }
      _ = await book.merge(Self.ann, into: Self.mira, confirmed: false)
      #expect(model.list.people.count == 2 && book.survivor(Self.ann.ref) == Self.ann.ref, "\(answer)")
    }
    #expect(!server.calls.contains { $0.hasPrefix("rename") })
  }

  /// As on the web: a look-up that fails must not lose the name.
  @Test func withoutAnAnswerNobodyHasTheName() async {
    let server = Server(), flags = Flags(), book = book(server, flags: flags)
    server.state.withLock { $0.namesake = .success(Self.mira) }
    #expect(await book.namesake(of: Self.ann, named: "Mira", in: .everybody)?.ref == Self.mira.ref)
    #expect(await book.namesake(of: Self.ann, named: "", in: .everybody) == nil, "no name is nobody's")
    server.state.withLock { $0.namesake = .failure(.unreachable) }
    #expect(await book.namesake(of: Self.ann, named: "Mira", in: .everybody) == nil)
    flags.offline = true
    let asked = server.calls.count
    #expect(await book.namesake(of: Self.ann, named: "Mira", in: .everybody) == nil && server.calls.count == asked)
  }

  @Test func aNameIsLookedForWhereThePageIs() {
    let book = book(Server()), space = RemoteId(high: 3, low: 3)
    #expect(PeopleModel(book).namesakes == .everybody && PeopleModel(book, space: space).namesakes == .space(space))
    #expect(PersonModel(book, Self.spaced.ref).namesakes == .everybody)
  }
}
