import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UITimeline

/// A page of people: everybody, or with `space` that space's.
@MainActor @Observable public final class PeopleModel {
  @ObservationIgnored public let book: PeopleBook
  public let space: RemoteId?
  private(set) var query: PeopleQuery
  /// What was synced: the viewer's own, read only where the server's list is missing, or with `space` that space's.
  private(set) var own: [Person]?
  private(set) var roles: [RemoteId: SpaceRole] = [:]
  @ObservationIgnored private var readingOwn = false

  public init(_ book: PeopleBook, space: RemoteId? = nil) {
    self.book = book
    self.space = space
    query = book.services.query()
  }

  /// What was chosen on another server must not reach one that has no pets.
  var asked: PeopleQuery { book.hasSpaces ? query : PeopleQuery(sort: query.sort, filter: .all) }
  /// People and pets apart: only while there is a pet or a choice to undo, as in search.
  var canFilter: Bool { book.hasSpaces && (asked.filter != .all || Self.hasPet(book.list(space, .pets).value) || hasPetInAll) }
  private var hasPetInAll: Bool { Self.hasPet(book.list(space, .all).value) || Self.hasPet(own) }
  /// They are looked at: an older server answers with everybody when asked for pets.
  private static func hasPet(_ people: [Person]?) -> Bool { people?.contains(where: \.isPet) == true }

  /// The list of everybody leaves out a pet without a name on few photos, which the pets' own list has. That one is asked for
  /// only where the first, as the server said it, shows no pet: otherwise nothing would lead to them.
  var looksForPets: Bool {
    let said = book.list(space, .all)
    return book.hasSpaces && asked.filter == .all && said.value != nil && (!said.isKept || said.error != nil) && !hasPetInAll
  }

  /// The page asks when `looksForPets` becomes true, a shelf never.
  func lookForPets() { if looksForPets { book.refresh(space, .pets) } }

  var list: PeopleList {
    let server = book.list(space, asked.filter)
    // A space the viewer left, or that is gone, shows nothing of it any more, not even what was synced before the stream says so.
    let isOver = space != nil && server.error.map(PeopleBook.isOver) == true
    return peopleList(
      space: space, query: asked, server: server, everybody: asked.filter == .all ? nil : book.list(space, .all),
      own: isOver ? nil : own?.filter { book.merges[$0.ref] == nil }, edits: book.edits)
  }

  /// Typed in the list's search, which the shell's field drives.
  public var search: String { book.search }
  /// The list's search is open on the page on top: the filter row shows.
  var isSearching: Bool { book.isSearching }

  /// By fuzzy matching, in the page's sort.
  var shown: [Person] { peopleMatching(list.people, search) }

  public func appear() {
    book.refresh(space, asked.filter)
    readOwnIfNeeded()
    readRoles()
  }

  public func retry() {
    book.refresh(space, asked.filter)
    lookForPets()
    readOwnIfNeeded()
  }

  func sort(_ sort: PeopleSort) { choose(PeopleQuery(sort: sort, filter: query.filter)) }
  func filter(_ filter: PeopleFilter) { choose(PeopleQuery(sort: query.sort, filter: filter)) }

  private func choose(_ q: PeopleQuery) {
    query = q
    book.services.setQuery(q)
    book.refresh(space, asked.filter)
    readOwnIfNeeded()
  }

  /// Reading every face is work: only while the server's list is missing. A space's people as synced are read again at each
  /// look while the server has not answered in this run, since they beat the device's copy of an earlier answer.
  private func readOwnIfNeeded() {
    if let space {
      readSpaceIfNeeded(space)
      return
    }
    guard own == nil, !readingOwn, book.list(nil, asked.filter).value == nil,
      let db = book.services.own, let user = book.services.user()
    else { return }
    readingOwn = true
    let minimum = book.services.minimumFaces(), filter = asked.filter, book = book
    Task { [weak self] in
      // What the device kept of the server's list is better, and cheaper.
      await book.restored(nil, filter)
      if book.list(nil, filter).value != nil {
        self?.readingOwn = false
        return
      }
      let people = try? await db.people(of: user, minimumFaces: minimum)
      self?.own = people ?? []
      self?.readingOwn = false
    }
  }

  /// Nil stays nil where the server syncs no people of spaces: then the page is as it was, the server's list or its copy.
  private func readSpaceIfNeeded(_ space: RemoteId) {
    let said = book.list(space, asked.filter)
    guard !readingOwn, said.value == nil || said.isKept, let db = book.services.own, let user = book.services.user() else { return }
    readingOwn = true
    let minimum = book.services.minimumFaces()
    Task { [weak self] in
      let people = try? await db.people(in: space, of: user, minimumFaces: minimum)
      self?.own = people ?? nil
      self?.readingOwn = false
    }
  }

  private func readRoles() {
    let spaces = Set((space.map { [$0] } ?? []) + list.people.compactMap(\.ref.space))
    for s in spaces where roles[s] == nil {
      Task { [weak self] in
        guard let self, let role = await book.services.role(s) else { return }
        roles[s] = role
      }
    }
  }

  /// Among whom a typed name is looked for.
  var namesakes: NamesakeScope { space.map { .space($0) } ?? .everybody }

  func access(_ edit: FactEdit, _ person: Person) -> EditAccess {
    editAccess(edit, facts(person, book, roles))
  }
}

@MainActor func facts(_ person: Person, _ book: PeopleBook, _ roles: [RemoteId: SpaceRole]) -> EditFacts {
  EditFacts(
    person: person, spaceRole: person.ref.space.flatMap { roles[$0] }, isOnline: !book.services.isOffline(),
    isReadOnly: book.services.isReadOnly(), hasSpaces: book.hasSpaces)
}

/// Somebody's page. A link does not say whose profile it is about; the server's answer names it.
@MainActor @Observable public final class PersonModel {
  @ObservationIgnored public let book: PeopleBook
  public let ref: PersonRef
  private(set) var error: AppError?
  private(set) var isLoading = false
  private(set) var roles: [RemoteId: SpaceRole] = [:]

  /// Among whom a typed name is looked for: the space's people where the page was opened in the space.
  let namesakes: NamesakeScope

  public init(_ book: PeopleBook, _ ref: PersonRef, namesakes: NamesakeScope = .everybody) {
    self.book = book
    self.ref = ref
    self.namesakes = namesakes
  }

  public var person: Person? { book.best(ref) }

  /// The viewer's role in the person's space, for what `access` says.
  public func readRole() {
    guard let space = ref.space, roles[space] == nil else { return }
    Task { [weak self] in
      guard let self, let role = await book.services.role(space) else { return }
      roles[space] = role
    }
  }

  /// "Set as featured photo" in the viewer opened from a person's page, for whoever may name them, as on the web. `person` is
  /// whose page it is, nil elsewhere; `say` tells how it went.
  public static func pictureItem(_ person: @escaping @MainActor () -> PersonModel?, say: @escaping @MainActor (String) -> Void) -> ViewerItem {
    ViewerItem(
      .personPicture, S.set_as_featured_photo, symbol: "person.crop.circle.badge.checkmark",
      shows: { s in s.shown?.ref.remote != nil && person()?.access(.personPicture).isOffered == true }
    ) { s, _ in
      guard let model = person(), let who = model.person, let asset = s.shown?.ref.remote else { return }
      Task {
        let error = await model.book.setPicture(who, from: asset)
        say(model.book.strings(error == nil ? S.feature_photo_updated : S.errors_unable_to_set_feature_photo))
      }
    }
  }

  public func appear() {
    readRole()
    guard !isLoading else { return }
    if book.services.isOffline() {
      if person == nil { error = .offline }
      return
    }
    isLoading = true
    let server = book.services.server, ref = ref, book = book
    Task { [weak self] in
      do {
        let read = try await server.person(ref)
        // The book's, not this page's: a page described again has another model by now, which reads the person from the book.
        book.remember(read)
        self?.error = nil
      } catch let error as AppError {
        self?.error = error
      } catch {
        self?.error = .bug(error)
      }
      self?.isLoading = false
    }
  }

  func access(_ edit: FactEdit) -> EditAccess {
    guard let person else { return .hidden }
    return editAccess(edit, facts(person, book, roles))
  }

  var isGone: Bool {
    guard person == nil, let error else { return false }
    switch error {
    case .gone, .forbidden, .unsupported: return true
    default: return false
    }
  }
}

/// Who is on one photo: from what was synced for the viewer's own, from the server for anyone else's, read-only there.
@MainActor @Observable public final class PhotoPeopleModel {
  @ObservationIgnored public let book: PeopleBook
  private(set) var people: [Person] = []
  private(set) var asset: RemoteId?
  private(set) var owned = false
  private(set) var failed = false
  @ObservationIgnored private var task: Task<Void, Never>?

  public init(_ book: PeopleBook) { self.book = book }

  public func show(_ asset: RemoteId?, owner: RemoteId?) {
    let owned = owner != nil && owner == book.services.user()
    // Shown again, it is read again, and keeps what it has until then.
    if asset != self.asset || owned != self.owned {
      self.asset = asset
      self.owned = owned
      people = []
      failed = false
    }
    task?.cancel()
    guard let asset else { return }
    let services = book.services
    task = Task { [weak self] in
      var read: [Person]?
      if owned, let db = services.own {
        read = try? await db.people(on: asset)
      } else if !services.isOffline() {
        read = try? await services.server.people(on: asset, ownedByViewer: owned)
      }
      guard let self, !Task.isCancelled, self.asset == asset else { return }
      people = read ?? people
      failed = read == nil && people.isEmpty && !owned && !services.isOffline()
    }
  }

  func access(_ person: Person) -> EditAccess {
    editAccess(
      .nameOnPhoto,
      EditFacts(
        ownsPhoto: owned, person: person, isOnline: !book.services.isOffline(), isReadOnly: book.services.isReadOnly(),
        hasSpaces: book.hasSpaces))
  }

  func shown(_ person: Person) -> Person { book.edited(person.ref).map { $0.on(person) } ?? person }

  /// Who is on it now: whoever was merged since it was read is the one who stayed, once.
  var present: [Person] {
    var refs = Set<PersonRef>()
    return people.compactMap { person in
      let ref = book.survivor(person.ref)
      guard refs.insert(ref).inserted else { return nil }
      if ref == person.ref { return shown(person) }
      return book.best(ref)
    }
  }
}
