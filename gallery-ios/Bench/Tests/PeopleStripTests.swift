import CoreAPI
import CoreModel
@testable import FeaturePeople
@testable import FeatureViewer
@testable import GalleryBench
import GalleryStrings
import SwiftUI
import UIDesign
import XCTest

/// The details' people in the viewer's details, wired as the app wires them. A strip that has nothing yet draws nothing,
/// and still has to ask who is on the photo: on the viewer's own video with two named faces it asked nobody, and the section
/// never came (seen against a test server). Modifiers of an empty group reach no view.
@MainActor final class PeopleStripTests: XCTestCase {
  private struct Rows: ViewerLibrary {
    func row(_ key: RowKey) async throws -> ViewerRow? { nil }
    func rows(_ key: RowKey) -> AsyncThrowingStream<ViewerRow?, any Error> { AsyncThrowingStream { $0.finish() } }
    func facts(_ key: RowKey) async throws -> PhotoDetails? { nil }
    func stack(_ id: RemoteId) async throws -> [ViewerRow] { [] }
    func space(with asset: RemoteId, for user: RemoteId) async throws -> RemoteId? { nil }
  }

  private final class Asked: OwnPeople, PeopleServer, FacePictures, @unchecked Sendable {
    var own: [RemoteId] = []
    var server: [RemoteId] = []
    let anna = Person(PersonRef(RemoteId(high: 2, low: 1)), name: "Anna", birthDate: nil, updatedAt: "v1", photos: nil, isFavorite: false)
    let ben = Person(PersonRef(RemoteId(high: 2, low: 2)), name: "Ben", birthDate: nil, updatedAt: "v1", photos: nil, isFavorite: false)

    func people(of user: RemoteId, minimumFaces: Int) async throws -> [Person] { [] }
    func people(in space: RemoteId, of user: RemoteId, minimumFaces: Int) async throws -> [Person]? { nil }
    func people(on asset: RemoteId) async throws -> [Person] {
      own.append(asset)
      return [anna, ben]
    }
    func everybody(_ filter: PeopleFilter) async throws -> [Person] { [] }
    func people(of space: RemoteId, _ filter: PeopleFilter) async throws -> [Person] { [] }
    func person(_ ref: PersonRef) async throws -> Person { throw AppError.gone }
    func photos(of person: RemoteId, in space: RemoteId) async throws -> [RemoteId] { [] }
    func people(on asset: RemoteId, ownedByViewer: Bool) async throws -> [Person] {
      server.append(asset)
      return [anna, ben]
    }
    func rename(_ ref: PersonRef, to name: String) async throws -> Person? { nil }
    func setBirthday(_ ref: PersonRef, to day: BirthDay) async throws -> Person? { nil }
    func faces(of ref: PersonRef, page: Int) async throws -> PersonFaces { PersonFaces() }
    func face(of ref: PersonRef, on asset: RemoteId) async throws -> RemoteId? { nil }
    func setPicture(_ ref: PersonRef, to face: RemoteId) async throws -> Person? { nil }
    func picture(of ref: PersonRef, version: String?) async -> Data? { nil }
  }

  private var window: UIWindow!
  private let me = RemoteId(high: 1, low: 1)
  private let video = RemoteId(high: 9, low: 9)

  override func setUp() async throws {
    let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    window = UIWindow(windowScene: scene)
    window.makeKeyAndVisible()
  }

  override func tearDown() async throws {
    window.isHidden = true
    window = nil
  }

  private func show(_ asked: Asked, owner: RemoteId?) -> PhotoPeopleModel {
    let strings = StringCatalog.shared.strings(.english)
    var services = PeopleServices(server: asked, own: asked, faces: asked, strings: strings)
    services.user = { [me] in me }
    let strip = PhotoPeopleModel(PeopleBook(services))
    // As `connectDetails` in App/Features.swift.
    let people = ViewerDetailsSection("people", order: 150, shown: { strip.show($0.ref.remote, owner: $0.owner) }) { row, _ in
      AnyView(PhotoPeopleStrip(strip, asset: row.ref.remote, owner: row.owner, takenOn: nil, cameFrom: nil, back: {}))
    }
    let details = DetailsModel(Rows())
    var row = ViewerRow(ref: AssetRef(row: RowKey(low: 7), remote: video)!, createdAt: 0)
    row.isVideo = true
    row.owner = owner
    details.show(row)
    let host = UIHostingController(rootView: DetailsView(
      model: details, text: DetailsText(strings), more: [people], side: false, close: {}
    ).environment(\.strings, strings))
    window.rootViewController = host
    return strip
  }

  private func until(_ what: String, line: UInt = #line, _ so: () -> Bool) async {
    for _ in 0..<300 where !so() { try? await Task.sleep(for: .seconds(0.01)) }
    XCTAssertTrue(so(), what, line: line)
  }

  /// The viewer's own photo: its people come from what was synced, and show.
  func testTheOwnersPhotoAsksWhatWasSyncedAndShowsThePeople() async throws {
    let asked = Asked()
    let strip = show(asked, owner: me)
    await until("asked the database") { asked.own == [video] }
    await until("Anna and Ben") { strip.people.map(\.name) == ["Anna", "Ben"] }
    XCTAssertEqual(asked.server, [])
  }

  /// Someone else's: the server says who is on it.
  func testSomeoneElsesPhotoAsksTheServer() async throws {
    let asked = Asked()
    let strip = show(asked, owner: RemoteId(high: 1, low: 2))
    await until("asked the server") { asked.server == [video] }
    await until("Anna and Ben") { strip.people.map(\.name) == ["Anna", "Ben"] }
    XCTAssertEqual(asked.own, [])
  }
}
