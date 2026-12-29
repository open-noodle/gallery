import CoreAPI
import CoreModel
import FeatureActions
@_spi(Bench) import FeatureViewer
import FeatureDetails
import FeaturePeople
import Foundation
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit
import UIMotion
import UITimeline

/// People and the details' edits over the bundled library, with a server that answers as the launch arguments say:
/// -latency 0.4 -refuse 1 -unreachable 1 -offline 1 -readOnly 1 -role viewer -theirs 1 -noSpaces 1 -manyPeople 1 -page people.
@MainActor final class Peopling {
  let book: PeopleBook
  let edits: PhotoEdits
  let strips: Recent<RemoteId?, PhotoPeopleModel>
  private weak var presented: UIViewController?

  init(_ viewing: Viewing, _ acting: Acting?, _ o: Options) {
    let strings = viewing.timeline.model.strings
    let d = UserDefaults.standard
    let role = SpaceRole(wire: d.string(forKey: "role") ?? "editor")
    let spaces = !d.bool(forKey: "noSpaces")
    let server = BenchPeople(latency: o.latency, refuse: o.refuse, unreachable: o.unreachable)
    var p = PeopleServices(server: server, own: server, faces: server, strings: strings)
    p.user = { BenchPeople.me }
    p.capabilities = { Capabilities(spaces ? [.sharedSpaces] : [], loaded: true) }
    p.isOffline = { o.offline }
    p.isReadOnly = { o.readOnly }
    p.role = { _ in role }
    p.feel = { Haptics.shared.play($0) }
    book = PeopleBook(p)
    let book = book
    strips = Recent { _ in PhotoPeopleModel(book) }
    let facts = BenchFacts(latency: o.latency, refuse: o.refuse)
    var s = DetailsServices(server: facts, texts: facts, troubleshoot: facts, strings: strings, toasts: acting?.toasts ?? Toasts())
    s.user = { BenchPeople.me }
    s.preferences = {
      var prefs = UserPreferences()
      prefs.tags = true
      prefs.ratings = true
      return prefs
    }
    s.capabilities = p.capabilities
    s.isOffline = { o.offline }
    s.isReadOnly = { o.readOnly }
    // The space the photo is in, beside its albums (owner's B12).
    s.spaces = { _ in [SpaceMention(id: RemoteId(high: 6, low: 1), name: "Family")] }
    s.troubleshooting = { true }
    s.feel = { Haptics.shared.play($0) }
    edits = PhotoEdits(s)
    edits.hooks.present = { [weak self, weak viewing] view in
      guard let window = viewing?.timeline.model.view?.window else { return }
      var top = window.rootViewController
      while let next = top?.presentedViewController { top = next }
      let host = UIHostingController(rootView: view)
      self?.presented = host
      top?.present(host, animated: true)
    }
    edits.hooks.dismiss = { [weak self] in self?.presented?.dismiss(animated: true) }
    edits.hooks.openTag = { [weak acting] tag in acting?.toasts.say("Search for #\(tag.value)") }
    register(viewing, acting)
  }

  /// What the app would do: the viewer's details and menu, the selection's actions.
  private func register(_ viewing: Viewing, _ acting: Acting?) {
    let s = viewing.services!, edits = edits, strips = strips
    let people = ViewerDetailsSection("people", order: 150, shown: { strips.of($0.ref.remote).show($0.ref.remote, owner: $0.owner) }) { row, _ in
      AnyView(
        PhotoPeopleStrip(
          strips.of(row.ref.remote), asset: row.ref.remote, owner: row.owner, takenOn: dayOf(wallMillis: row.localDateTime ?? row.createdAt),
          cameFrom: nil, back: {}))
    }
    s.details = [people] + edits.parts().map { part in ViewerDetailsSection(part.id, order: part.order, shown: part.shown, content: part.view) }
    s.editDate = { row, facts in
      edits.dateOffer(row, facts).map { ViewerDetailsButton(isEnabled: $0.isEnabled, note: $0.note, perform: $0.perform) }
    }
    s.detailsShown = { edits.load($0) }
    s.detailsLeft = { edits.endWriting() }
    s.overlay = { row in row.ref.remote.map { TextLayer(edits, asset: $0) } }
    s.items.append(
      ViewerItem(.action(.advancedInfo), S.troubleshoot, symbol: "stethoscope", needsServer: false) { subject, _ in
        if let row = subject.shown { edits.troubleshoot(row) }
      })
    let context = s.context
    s.context = { row, tile in
      var c = context(row, tile)
      c.troubleshooting = true
      c.isOwner = row?.owner == BenchPeople.me
      return c
    }
    guard let acting else { return }
    acting.actions.hooks.others[.editDateTime] = { rows, _, done in edits.editDate(rows, done: done) }
    acting.actions.hooks.others[.tag] = { rows, _, done in edits.addTags(rows, done: done) }
    acting.actions.hooks.others[.troubleshoot] = { rows, _, done in
      if let row = rows.first { edits.troubleshoot(row) }
      done()
    }
  }
}

/// The people page, as a tab of the bench: everybody, a person's page, and the shelf.
struct PeopleStandIn: View {
  let book: PeopleBook
  @State private var path: [PersonRef] = []
  @State private var everybody: PeopleModel?
  @State private var shelf: PeopleModel?
  @State private var showsAll = false

  var body: some View {
    NavigationStack(path: $path) {
      Group {
        if showsAll, let everybody {
          PeoplePage(everybody)
        } else if let shelf {
          List { PeopleShelf(shelf) { showsAll = true }.listRowSeparator(.hidden) }.navigationTitle("Library")
        }
      }
      .navigationDestination(for: PersonRef.self) { ref in
        KeptPersonPage(book: book, ref: ref) {
          ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 90), spacing: 2)], spacing: 2) {
              ForEach(0..<24, id: \.self) { n in
                Rectangle().fill(Color(hue: Double(n) / 24, saturation: 0.3, brightness: 0.8)).aspectRatio(1, contentMode: .fill)
              }
            }
          }
          .accessibilityLabel("Photos")
        }
      }
    }
    .onAppear {
      book.hooks.open = { path.append($0) }
      if everybody == nil {
        everybody = PeopleModel(book)
        shelf = PeopleModel(book)
        showsAll = UserDefaults.standard.string(forKey: "page") == "people"
      }
    }
  }
}

/// A person's page whose model lasts as long as the page, as the app's (`Kept` in its registry): a destination is described
/// again whenever the shell changes, and a model made there each time is a new one that was never asked.
struct KeptPersonPage<Photos: View>: View {
  let book: PeopleBook
  let ref: PersonRef
  @ViewBuilder let photos: () -> Photos
  @State private var model: PersonModel?

  var body: some View {
    ZStack { if let model { PersonPage(model, photos: photos) } }
      .onAppear { if model == nil { model = PersonModel(book, ref) } }
  }
}

/// Fourteen people: the viewer's own, a space's and pets, favorites, some without a name or a birthday.
final class BenchPeople: PeopleServer, OwnPeople, FacePictures {
  static let me = RemoteId(high: 1, low: 1)
  static let space = RemoteId(high: 3, low: 3)
  let latency: Double, refuse: Bool, unreachable: Bool

  init(latency: Double, refuse: Bool, unreachable: Bool) {
    self.latency = latency
    self.refuse = refuse
    self.unreachable = unreachable
  }

  static let people: [Person] = {
    let names = ["Ann", "Ben", "", "Clara", "Dmitri", "Élodie", "", "Farah", "Rex", "Gus", "Hana", "Iñigo", "", "Jo"]
    return names.enumerated().map { n, name in
      let spaced = n % 4 == 3
      return Person(
        PersonRef(RemoteId(high: 2, low: UInt64(n + 1)), space: spaced ? space : nil), name: name,
        birthDate: n % 3 == 0 ? BirthDay(year: 1980 + n * 3, month: n % 12 + 1, day: n + 1) : nil, updatedAt: "v1",
        photos: 200 - n * 13, isFavorite: n == 5, isPet: name == "Rex" || name == "Gus")
    }
  }()

  private func wait() async throws {
    try await Task.sleep(for: .seconds(latency))
    if unreachable { throw AppError.unreachable }
  }

  func everybody(_ filter: PeopleFilter) async throws -> [Person] {
    try await wait()
    return Self.people.filter { filter == .all || $0.isPet == (filter == .pets) }
  }

  func people(of space: RemoteId, _ filter: PeopleFilter) async throws -> [Person] {
    try await everybody(filter).filter { $0.ref.space == space }
  }

  func photos(of person: RemoteId, in space: RemoteId) async throws -> [RemoteId] {
    try await wait()
    return []
  }

  func person(_ ref: PersonRef) async throws -> Person {
    try await wait()
    guard let p = Self.people.first(where: { $0.ref == ref }) else { throw AppError.gone }
    return p
  }

  func people(on asset: RemoteId, ownedByViewer: Bool) async throws -> [Person] {
    try await wait()
    return Array(Self.people.dropFirst(Int(asset.low % 5)).prefix(4)).map { var p = $0; p.isOthers = !ownedByViewer; return p }
  }

  func rename(_ ref: PersonRef, to name: String) async throws -> Person? {
    try await wait()
    if refuse { throw AppError.forbidden }
    return nil
  }

  func setBirthday(_ ref: PersonRef, to day: BirthDay) async throws -> Person? {
    try await wait()
    if refuse { throw AppError.forbidden }
    return nil
  }

  func faces(of ref: PersonRef, page: Int) async throws -> PersonFaces {
    try await wait()
    return PersonFaces((1...12).map { PersonFace(RemoteId(high: 8, low: UInt64($0)), isPicture: $0 == 1) })
  }

  func face(of ref: PersonRef, on asset: RemoteId) async throws -> RemoteId? {
    try await wait()
    return RemoteId(high: 8, low: asset.low % 12 + 1)
  }

  func setPicture(_ ref: PersonRef, to face: RemoteId) async throws -> Person? {
    try await wait()
    if refuse { throw AppError.forbidden }
    return nil
  }

  func people(of user: RemoteId, minimumFaces: Int) async throws -> [Person] { Self.people.filter { $0.ref.space == nil } }

  /// -manyPeople 1: more than fit beside each other.
  func people(on asset: RemoteId) async throws -> [Person] {
    Array(Self.people.filter { $0.ref.space == nil }.prefix(UserDefaults.standard.bool(forKey: "manyPeople") ? 9 : 3))
  }

  /// The bench syncs no space people: a space's list is the server's, as against a server without the space people streams.
  func people(in space: RemoteId, of user: RemoteId, minimumFaces: Int) async throws -> [Person]? { nil }

  /// A fixture photo stands for a face, where the fixtures are there.
  func picture(of ref: PersonRef, version: String?) async -> Data? { Self.fixture(Int(ref.id.low) * 7) }
  func picture(ofFace face: RemoteId, of ref: PersonRef) async -> Data? { Self.fixture(Int(face.low) * 5) }

  private static func fixture(_ n: Int) -> Data? { Fixtures.url(n, big: false).flatMap { try? Data(contentsOf: $0) } }
}

/// The details' server: tags, a rating, text in every photo and what troubleshooting lists.
final class BenchFacts: PhotoFactsServer, RecognizedTexts, TroubleshootSource {
  let latency: Double, refuse: Bool
  init(latency: Double, refuse: Bool) {
    self.latency = latency
    self.refuse = refuse
  }

  static let tags = ["Family", "Trips", "Trips/Lisbon", "Food", "Pets/Rex"].enumerated().map {
    PhotoTag(id: RemoteId(high: 6, low: UInt64($0.offset + 1)), value: $0.element)
  }

  private func step() async throws {
    try await Task.sleep(for: .seconds(latency))
    if refuse { throw AppError.forbidden }
  }

  func details(_ asset: RemoteId) async throws -> ServerPhotoDetails {
    try await Task.sleep(for: .seconds(latency))
    return ServerPhotoDetails(rating: Int(asset.low % 6) == 0 ? nil : Int(asset.low % 6), tags: Array(Self.tags.prefix(Int(asset.low % 4))))
  }

  func setDescription(_ asset: RemoteId, _ text: String) async throws { try await step() }
  func setRating(_ asset: RemoteId, _ stars: Int?) async throws { try await step() }
  func setTakenAt(_ assets: [RemoteId], _ at: TakenAt) async throws { try await step() }
  func tags() async throws -> [PhotoTag] {
    try await Task.sleep(for: .seconds(latency))
    return Self.tags
  }
  func createTags(_ values: [String]) async throws -> [PhotoTag] {
    try await step()
    return values.enumerated().map { PhotoTag(id: RemoteId(high: 7, low: UInt64($0.offset + 1)), value: $0.element) }
  }
  func tag(_ assets: [RemoteId], with tags: [RemoteId]) async throws -> Int {
    try await step()
    return assets.count
  }
  func untag(_ assets: [RemoteId], _ tag: RemoteId) async throws -> Int {
    try await step()
    return assets.count
  }
  func albums(with asset: RemoteId) async throws -> [AlbumMention] {
    [AlbumMention(id: RemoteId(high: 5, low: 1), name: "Summer"), AlbumMention(id: RemoteId(high: 5, low: 2), name: "Best of")]
  }

  func text(in asset: RemoteId) async throws -> [RecognizedText] {
    [
      RecognizedText("OPEN", corners: [.init(0.1, 0.1), .init(0.35, 0.1), .init(0.35, 0.18), .init(0.1, 0.18)]),
      RecognizedText("Rua Augusta 24", corners: [.init(0.4, 0.62), .init(0.85, 0.6), .init(0.86, 0.67), .init(0.41, 0.69)]),
    ]
  }

  func facts(_ ref: AssetRef) async throws -> TroubleshootFacts {
    var f = TroubleshootFacts()
    f.remoteId = ref.remote?.description
    f.deviceId = ref.device?.localIdentifier
    f.cloudId = ref.device.map { "\($0.localIdentifier):001:AbC" }
    f.adjustmentTime = "2024-05-01T11:45:00.000Z"
    return f
  }
}
