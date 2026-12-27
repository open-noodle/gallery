import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeaturePeople

/// A people page opens with the list the device kept and reads the server behind it.
@MainActor struct KeptPeopleTests {
  /// Answers once it is let go, with what it holds then.
  final class Server: PeopleServer {
    struct State {
      var answer: Result<[Person], AppError> = .success([])
      var isOpen = true
      var waiting: [CheckedContinuation<Void, Never>] = []
      var calls = 0
    }
    let state = Mutex(State())

    func hold() { state.withLock { $0.isOpen = false } }
    func open() {
      let waiting = state.withLock { s in
        s.isOpen = true
        defer { s.waiting = [] }
        return s.waiting
      }
      for one in waiting { one.resume() }
    }

    private func answer() async throws -> [Person] {
      await withCheckedContinuation { c in
        let now = state.withLock { s in
          s.calls += 1
          if !s.isOpen { s.waiting.append(c) }
          return s.isOpen
        }
        if now { c.resume() }
      }
      return try state.withLock { try $0.answer.get() }
    }

    func everybody(_ filter: PeopleFilter) async throws -> [Person] { try await answer() }
    func people(of space: RemoteId, _ filter: PeopleFilter) async throws -> [Person] { try await answer() }
    func faces(of ref: PersonRef, page: Int) async throws -> PersonFaces { throw AppError.gone }
    func face(of ref: PersonRef, on asset: RemoteId) async throws -> RemoteId? { nil }
    func setPicture(_ ref: PersonRef, to face: RemoteId) async throws -> Person? { nil }
    func person(_ ref: PersonRef) async throws -> Person { throw AppError.gone }
    func photos(of person: RemoteId, in space: RemoteId) async throws -> [RemoteId] { throw AppError.gone }
    func people(on asset: RemoteId, ownedByViewer: Bool) async throws -> [Person] { [] }
    func rename(_ ref: PersonRef, to name: String) async throws -> Person? { nil }
    func setBirthday(_ ref: PersonRef, to day: BirthDay) async throws -> Person? { nil }
    var calls: Int { state.withLock { $0.calls } }
  }

  /// The device's lists of every account, as `ServerCache` keeps them: by account, then by list.
  final class Device: Sendable {
    let lists = Mutex<[String: KeptPeopleList]>([:])
    /// Reads wait while it is held.
    let held = Mutex<(isHeld: Bool, waiting: [CheckedContinuation<Void, Never>])>((false, []))
    func of(_ account: String) -> Kept { Kept(device: self, account: account) }
    func hold() { held.withLock { $0.isHeld = true } }
    func open() {
      let waiting = held.withLock { h in
        defer { h = (false, []) }
        return h.waiting
      }
      for one in waiting { one.resume() }
    }
    func pass() async {
      await withCheckedContinuation { c in
        let now = held.withLock { h in
          if h.isHeld { h.waiting.append(c) }
          return !h.isHeld
        }
        if now { c.resume() }
      }
    }
  }

  struct Kept: KeptPeople {
    let device: Device
    let account: String
    func key(_ space: RemoteId?, _ filter: PeopleFilter) -> String { "\(account) \(space?.description ?? "-") \(filter)" }
    /// What was there when it was asked, however late it comes.
    func list(_ space: RemoteId?, _ filter: PeopleFilter) async -> KeptPeopleList? {
      let found = device.lists.withLock { $0[key(space, filter)] }
      await device.pass()
      return found
    }
    func keep(_ list: KeptPeopleList, _ space: RemoteId?, _ filter: PeopleFilter) async {
      device.lists.withLock { $0[key(space, filter)] = list }
    }
    func forget(_ space: RemoteId?, _ filter: PeopleFilter) async { device.lists.withLock { $0[key(space, filter)] = nil } }
  }

  final class Own: OwnPeople {
    let reads = Mutex(0)
    /// A space's people as synced; nil where the server syncs none.
    let spaced: [Person]?
    init(spaced: [Person]? = nil) { self.spaced = spaced }
    func people(of user: RemoteId, minimumFaces: Int) async throws -> [Person] {
      reads.withLock { $0 += 1 }
      return [Person(PersonRef(RemoteId(high: 8, low: 8)), name: "Synced")]
    }
    func people(on asset: RemoteId) async throws -> [Person] { [] }
    func people(in space: RemoteId, of user: RemoteId, minimumFaces: Int) async throws -> [Person]? { spaced }
  }

  struct NoFaces: FacePictures { func picture(of ref: PersonRef, version: String?) async -> Data? { nil } }

  final class Flags: @unchecked Sendable { var offline = false }

  static let space = RemoteId(high: 3, low: 3)
  static func person(_ n: UInt64, _ name: String, space: RemoteId? = KeptPeopleTests.space) -> Person {
    Person(PersonRef(RemoteId(high: 2, low: n), space: space), name: name, photos: Int(n))
  }
  static let before = [person(1, "Ann"), person(2, "Ben")]
  static let after = [person(1, "Anna"), person(2, "Ben"), person(3, "Cleo")]

  func book(_ server: Server, _ kept: Kept?, own: Own = Own(), flags: Flags = Flags(), now: Int64 = 5_000) -> PeopleBook {
    var s = PeopleServices(server: server, own: own, faces: NoFaces(), strings: StringCatalog.shared.strings(.english))
    s.user = { RemoteId(high: 1, low: 1) }
    s.isOffline = { flags.offline }
    s.capabilities = { Capabilities([.sharedSpaces], loaded: true) }
    s.now = { now }
    s.kept = kept
    return PeopleBook(s)
  }

  func settle(_ done: () -> Bool) async {
    for _ in 0..<500 where !done() { await Task.yield() }
  }

  @Test func theKeptListIsShownAtOnceAndTheServersReplacesIt() async {
    let device = Device(), server = Server()
    await device.of("anna").keep(KeptPeopleList(Self.before, readAt: 1_000), Self.space, .all)
    server.hold()
    server.state.withLock { $0.answer = .success(Self.after) }
    let model = PeopleModel(book(server, device.of("anna")), space: Self.space)
    model.appear()
    await settle { model.list.origin == .server }
    var list = model.list
    #expect(list.origin == .server && list.isRefreshing, "shown while the server is asked")
    #expect(list.people.map(\.name).sorted() == ["Ann", "Ben"] && list.readAt == 1_000)
    #expect(!list.isStale, "nothing failed: no mark")
    #expect(server.calls == 1)
    server.open()
    await settle { model.list.people.count == 3 }
    list = model.list
    #expect(list.people.map(\.name).sorted() == ["Anna", "Ben", "Cleo"] && !list.isRefreshing && list.readAt == 5_000)
    await settle { device.lists.withLock { $0.values.first?.people.count == 3 } }
    #expect(await device.of("anna").list(Self.space, .all) == KeptPeopleList(Self.after, readAt: 5_000), "kept for the next opening")
  }

  @Test func anAnswerBeforeTheDeviceReadIsNotPutBack() async {
    let device = Device(), server = Server()
    await device.of("anna").keep(KeptPeopleList(Self.before, readAt: 1_000), Self.space, .all)
    server.state.withLock { $0.answer = .success(Self.after) }
    device.hold()
    let book = book(server, device.of("anna"))
    let model = PeopleModel(book, space: Self.space)
    model.appear()
    await settle { !model.list.isRefreshing }
    #expect(model.list.people.map(\.name).sorted() == ["Anna", "Ben", "Cleo"])
    device.open()
    await book.restored(Self.space, .all)
    #expect(model.list.people.map(\.name).sorted() == ["Anna", "Ben", "Cleo"], "the older list does not come back")
    #expect(model.list.readAt == 5_000)
  }

  @Test func anotherAccountSeesNoneOfIt() async {
    let device = Device(), server = Server()
    await device.of("anna").keep(KeptPeopleList(Self.before, readAt: 1_000), Self.space, .all)
    server.hold()
    let book = book(server, device.of("ben"))
    let model = PeopleModel(book, space: Self.space)
    model.appear()
    await book.restored(Self.space, .all)
    #expect(model.list.origin == .nowhere && model.list.people.isEmpty && model.list.isRefreshing, "loading, not Anna's people")
    server.open()
  }

  @Test func whenTheServerFailsTheKeptListStaysAndSaysSo() async {
    let device = Device(), server = Server()
    await device.of("anna").keep(KeptPeopleList(Self.before, readAt: 1_000), Self.space, .all)
    server.state.withLock { $0.answer = .failure(.unreachable) }
    let book = book(server, device.of("anna"))
    let model = PeopleModel(book, space: Self.space)
    model.appear()
    await book.restored(Self.space, .all)
    await settle { !model.list.isRefreshing }
    let list = model.list
    #expect(list.people.map(\.name).sorted() == ["Ann", "Ben"] && list.isStale && list.readAt == 1_000)
    #expect(PeopleText(strings: book.strings).stale(list, filter: .all) != nil, "the offline mark, with the time of the list")
    #expect(await device.of("anna").list(Self.space, .all) == KeptPeopleList(Self.before, readAt: 1_000), "nothing lost")
  }

  @Test func offlineTheKeptListIsShownAndNothingAsked() async {
    let device = Device(), server = Server(), flags = Flags()
    flags.offline = true
    await device.of("anna").keep(KeptPeopleList(Self.before, readAt: 1_000), nil, .all)
    let own = Own()
    let book = book(server, device.of("anna"), own: own, flags: flags)
    let model = PeopleModel(book)
    model.appear()
    await book.restored(nil, .all)
    await settle { model.list.origin == .server }
    #expect(model.list.people.map(\.name).sorted() == ["Ann", "Ben"] && model.list.isStale)
    #expect(server.calls == 0)
    await settle { false }
    #expect(own.reads.withLock { $0 } == 0, "the synced faces are not read where a kept list is better")
  }

  @Test func withoutAKeptListTheSyncedOnesAreStillReadOffline() async {
    let device = Device(), server = Server(), flags = Flags()
    flags.offline = true
    let own = Own()
    let model = PeopleModel(book(server, device.of("anna"), own: own, flags: flags))
    model.appear()
    await settle { model.list.origin == .device }
    #expect(model.list.people.map(\.name) == ["Synced"])
  }

  @Test func aSpaceTheViewerLeftShowsNothingOfItAnyMore() async {
    let device = Device(), server = Server()
    await device.of("anna").keep(KeptPeopleList(Self.before, readAt: 1_000), Self.space, .all)
    server.hold()
    server.state.withLock { $0.answer = .failure(.forbidden) }
    let book = book(server, device.of("anna"))
    let model = PeopleModel(book, space: Self.space)
    model.appear()
    await book.restored(Self.space, .all)
    server.open()
    await settle { !model.list.isRefreshing }
    #expect(model.list.people.isEmpty && model.list.isMissing)
    await settle { device.lists.withLock { $0.isEmpty } }
    #expect(await device.of("anna").list(Self.space, .all) == nil)
  }

  // MARK: A space's people as synced

  static let synced = [person(4, "Zoe"), Person(PersonRef(RemoteId(high: 2, low: 5), space: space), name: "Rex", isPet: true)]

  @Test func aSpacesPeopleSyncedHereShowAtOnceOverTheKeptListAndTheServersAnswerReplacesThem() async {
    let device = Device(), server = Server()
    await device.of("anna").keep(KeptPeopleList(Self.before, readAt: 1_000), Self.space, .all)
    server.hold()
    server.state.withLock { $0.answer = .success(Self.after) }
    let book = book(server, device.of("anna"), own: Own(spaced: Self.synced))
    let model = PeopleModel(book, space: Self.space)
    model.appear()
    await book.restored(Self.space, .all)
    await settle { model.list.origin == .device }
    let list = model.list
    #expect(list.origin == .device && list.isRefreshing && list.people.map(\.name).sorted() == ["Rex", "Zoe"])
    #expect(PeopleText(strings: book.strings).stale(list, filter: .all, space: Self.space) == nil, "they are the space's: no mark")
    server.open()
    await settle { model.list.origin == .server }
    #expect(model.list.people.map(\.name).sorted() == ["Anna", "Ben", "Cleo"] && !model.list.isRefreshing)
  }

  @Test func whereTheServerSyncsNoPeopleOfSpacesTheKeptListIsShownAsBefore() async {
    let device = Device(), server = Server()
    await device.of("anna").keep(KeptPeopleList(Self.before, readAt: 1_000), Self.space, .all)
    server.hold()
    let book = book(server, device.of("anna"), own: Own(spaced: nil))
    let model = PeopleModel(book, space: Self.space)
    model.appear()
    await book.restored(Self.space, .all)
    await settle { model.list.origin == .server }
    #expect(model.list.people.map(\.name).sorted() == ["Ann", "Ben"] && model.list.readAt == 1_000)
    server.open()
  }

  @Test func offlineASpacesSyncedPeopleShowSayingOnlyThatTheServerCannotBeAskedAndUnderAFilterByKind() async {
    let device = Device(), server = Server(), flags = Flags()
    flags.offline = true
    await device.of("anna").keep(KeptPeopleList(Self.before, readAt: 1_000), Self.space, .all)
    let book = book(server, device.of("anna"), own: Own(spaced: Self.synced), flags: flags)
    let model = PeopleModel(book, space: Self.space)
    model.appear()
    await book.restored(Self.space, .all)
    await settle { model.list.origin == .device }
    #expect(model.list.people.map(\.name).sorted() == ["Rex", "Zoe"])
    #expect(PeopleText(strings: book.strings).stale(model.list, filter: .all, space: Self.space) == "Offline")
    model.filter(.pets)
    await settle { model.list.people.map(\.name) == ["Rex"] }
    #expect(model.list.people.map(\.name) == ["Rex"] && model.list.origin == .device)
    #expect(server.calls == 0)
  }

  @Test func aSpaceTheViewerLeftShowsNothingOfItEvenWhatWasSynced() async {
    let device = Device(), server = Server()
    server.state.withLock { $0.answer = .failure(.forbidden) }
    let book = book(server, device.of("anna"), own: Own(spaced: Self.synced))
    let model = PeopleModel(book, space: Self.space)
    model.appear()
    await settle { !model.list.isRefreshing && model.list.error != nil }
    #expect(model.list.people.isEmpty && model.list.isMissing)
  }
}
