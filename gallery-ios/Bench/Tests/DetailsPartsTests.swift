import CoreAPI
import CoreModel
@testable import FeatureDetails
@testable import FeatureViewer
@testable import GalleryBench
import GalleryStrings
import SwiftUI
import UIDesign
import XCTest

/// The text in a photo and the albums and spaces it is in, in the viewer's details, wired as the app wires them. Each section draws
/// nothing until it has read something, so, like the people strip, it cannot ask for it itself: before the details told the
/// edits of the photo shown, neither ever came.
@MainActor final class DetailsPartsTests: XCTestCase {
  private struct Rows: ViewerLibrary {
    func row(_ key: RowKey) async throws -> ViewerRow? { nil }
    func rows(_ key: RowKey) -> AsyncThrowingStream<ViewerRow?, any Error> { AsyncThrowingStream { $0.finish() } }
    func facts(_ key: RowKey) async throws -> PhotoDetails? { nil }
    func stack(_ id: RemoteId) async throws -> [ViewerRow] { [] }
    func space(with asset: RemoteId, for user: RemoteId) async throws -> RemoteId? { nil }
  }

  private final class Asked: PhotoFactsServer, RecognizedTexts, @unchecked Sendable {
    var albums: [RemoteId] = []
    var texts: [RemoteId] = []
    var descriptions: [String] = []

    func details(_ asset: RemoteId) async throws -> ServerPhotoDetails { ServerPhotoDetails() }
    func setDescription(_ asset: RemoteId, _ text: String) async throws { descriptions.append(text) }
    func setRating(_ asset: RemoteId, _ stars: Int?) async throws {}
    func setTakenAt(_ assets: [RemoteId], _ at: TakenAt) async throws {}
    func tags() async throws -> [PhotoTag] { [] }
    func createTags(_ values: [String]) async throws -> [PhotoTag] { [] }
    func tag(_ assets: [RemoteId], with tags: [RemoteId]) async throws -> Int { 0 }
    func untag(_ assets: [RemoteId], _ tag: RemoteId) async throws -> Int { 0 }
    func albums(with asset: RemoteId) async throws -> [AlbumMention] {
      albums.append(asset)
      return [AlbumMention(id: RemoteId(high: 3, low: 1), name: "Summer")]
    }
    func text(in asset: RemoteId) async throws -> [RecognizedText] {
      texts.append(asset)
      return [RecognizedText("Exit", corners: [])]
    }
  }

  private var window: UIWindow!
  private let photo = RemoteId(high: 9, low: 4)

  override func setUp() async throws {
    let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    window = UIWindow(windowScene: scene)
    window.makeKeyAndVisible()
  }

  override func tearDown() async throws {
    window.isHidden = true
    window = nil
  }

  private func until(_ what: String, line: UInt = #line, _ so: () -> Bool) async {
    for _ in 0..<300 where !so() { try? await Task.sleep(for: .seconds(0.01)) }
    XCTAssertTrue(so(), what, line: line)
  }

  /// #1471: Return, which the keyboard shows as Done, ends the edit and saves it, and adds no line.
  func testReturnEndsTheDescriptionAndSavesIt() async throws {
    let asked = Asked(), me = RemoteId(high: 1, low: 1)
    let strings = StringCatalog.shared.strings(.english)
    var services = DetailsServices(server: asked, texts: asked, troubleshoot: nil, strings: strings, toasts: Toasts())
    services.user = { me }
    let edits = PhotoEdits(services)
    let sections = edits.parts().map { ViewerDetailsSection($0.id, order: $0.order, shown: $0.shown, content: $0.view) }
    var row = ViewerRow(ref: AssetRef(row: RowKey(low: 4), remote: photo)!, createdAt: 0)
    row.owner = me
    let details = DetailsModel(Rows())
    details.show(row)
    window.rootViewController = UIHostingController(rootView: DetailsView(
      model: details, text: DetailsText(strings), more: sections, close: {}
    ).environment(\.strings, strings))
    func field(_ view: UIView) -> UITextView? { view as? UITextView ?? view.subviews.lazy.compactMap(field).first }
    await until("the field is there") { field(window) != nil }
    let description = try XCTUnwrap(field(window))
    XCTAssertTrue(description.becomeFirstResponder())
    // SwiftUI hears of the focus and of each change one update later, as between the keys of a person who types.
    try await Task.sleep(for: .seconds(0.5))
    description.insertText("Lake")
    await until("written") { description.text == "Lake" }
    try await Task.sleep(for: .seconds(0.5))
    description.insertText("\n")
    await until("the edit is over") { !description.isFirstResponder }
    await until("saved") { asked.descriptions == ["Lake"] }
    await until("no line was added") { field(window)?.text == "Lake" }
  }

  func testTheDetailsAskForTheTextAndTheAlbumsOfThePhotoShown() async throws {
    let asked = Asked()
    let strings = StringCatalog.shared.strings(.english)
    var services = DetailsServices(server: asked, texts: asked, troubleshoot: nil, strings: strings, toasts: Toasts())
    services.capabilities = { Capabilities([.sharedSpaces], loaded: true) }
    var spacesAsked: [RemoteId] = []
    services.spaces = { id in
      spacesAsked.append(id)
      return [SpaceMention(id: RemoteId(high: 4, low: 1), name: "Family")]
    }
    let edits = PhotoEdits(services)
    // As `connectDetails` in App/Features.swift.
    let sections = edits.parts().map { ViewerDetailsSection($0.id, order: $0.order, shown: $0.shown, content: $0.view) }
    let details = DetailsModel(Rows())
    details.show(ViewerRow(ref: AssetRef(row: RowKey(low: 4), remote: photo)!, createdAt: 0))
    window.rootViewController = UIHostingController(rootView: DetailsView(
      model: details, text: DetailsText(strings), more: sections, close: {}
    ).environment(\.strings, strings))
    await until("asked for the text") { asked.texts == [photo] }
    await until("asked for the albums") { asked.albums == [photo] }
    await until("asked for the spaces") { spacesAsked == [photo] }
    await until("read for this photo") {
      let shown = edits.shown[photo]
      return shown?.text.map(\.text) == ["Exit"] && shown?.albums.map(\.name) == ["Summer"] && shown?.spaces.map(\.name) == ["Family"]
    }
  }
}
