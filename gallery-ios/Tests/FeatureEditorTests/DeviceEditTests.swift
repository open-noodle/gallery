import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
import UIDesign
import UITimeline
@testable import FeatureEditor

/// A photo library that remembers what was added to it.
final class LibraryFake: DeviceEditing {
  struct State {
    var file: Data?
    var allowed = true
    var refuses: SaveError?
    var added: [(name: String, jpeg: Data)] = []
    var asked = 0
  }
  let state: Mutex<State>
  init(_ file: Data?) { state = Mutex(State(file: file)) }
  func set(_ change: (inout State) -> Void) { state.withLock { change(&$0) } }
  var added: [(name: String, jpeg: Data)] { state.withLock { $0.added } }

  func file(_ key: DeviceKey) async throws -> Data {
    guard let data = state.withLock({ $0.file }) else { throw AppError.gone }
    return data
  }
  func mayAdd() async -> Bool { state.withLock { $0.asked += 1; return $0.allowed } }
  func add(_ jpeg: Data, name: String) async throws {
    if let no = state.withLock({ $0.refuses }) { throw no }
    state.withLock { $0.added.append((name, jpeg)) }
  }
}

/// Edited on this device: nothing is asked of the server, and a save adds one photo and changes none.
@MainActor struct DeviceEditTests {
  typealias F = EditorFixtures
  static let photo = PhotoHere(key: DeviceKey("d"), name: "IMG_1.HEIC", taken: Date(timeIntervalSince1970: 1_700_000_000))

  func opened(_ photo: PhotoHere = photo, file: Data? = DeviceCopyTests.file(DeviceCopyTests.quarters()), offline: Bool = true)
    async -> (EditorModel, LibraryFake, EditorServerFake, Toasts, F.Flags) {
    let server = EditorServerFake(F.asset()), library = LibraryFake(file), flags = F.Flags()
    flags.offline = offline
    flags.support = .none
    var (services, toasts) = F.services(server, flags)
    services.device = library
    let model = EditorModel(services, photo: photo)
    await model.load()
    return (model, library, server, toasts, flags)
  }

  @Test func itOpensWithEveryToolThatNeedsNoServer() async {
    let (m, _, server, _, _) = await opened()
    #expect(m.phase == .ready && m.tool == .looks && !m.needsServer && !m.hasChanges)
    #expect(m.tools.filter { $0.value != .hidden } == [.looks: .available, .transform: .available, .adjust: .available, .markup: .available])
    #expect(m.support.looks && m.support.straighten && !m.support.portrait)
    #expect(m.transform?.size == PixelSize(width: 80, height: 40))
    #expect(await m.lookPictures().count == Look.allCases.count + 1)
    #expect(m.notes == [S.editor_device_only_note])
    #expect(server.calls.isEmpty)
  }

  @Test func savingAddsOnePhoto() async throws {
    let (m, library, server, toasts, flags) = await opened()
    var closed = false
    m.onClose = { closed = true }
    #expect(await m.save() == false, "nothing changed yet")
    m.adjust.invert = true
    m.transform?.rotate(clockwise: true)
    #expect(m.canSave)
    #expect(await m.save())
    #expect(closed && server.calls.isEmpty && flags.felt.last == .confirm)
    #expect(toasts.current?.text == StringCatalog.shared.strings(.english)(S.editor_device_saved))
    try #require(library.added.count == 1)
    #expect(library.added[0].name == "IMG_1_edited.jpg")
    let (image, _) = DeviceCopyTests.decoded(library.added[0].jpeg)
    #expect(image.width == 40 && image.height == 80)
    // Red, a quarter turn from the left above, is now cyan at the right above.
    let c = DeviceCopyTests.corners(image)[1]
    #expect(c[0] < 40 && c[1] > 215 && c[2] > 215, "\(c)")
  }

  @Test func whatIsDrawnIsOnTheNewPhoto() async throws {
    let (m, library, server, _, _) = await opened()
    m.choose(.pen)
    // A dot in the red quarter.
    let canvas = m.markupCanvas(80, 40)
    m.markup.setColor("#ffffff")
    m.markup.setWidth(200)
    m.pressMarkup(MarkupPoint(20, 10), canvas)
    m.releaseMarkup()
    #expect(m.hasChanges && m.canSave)
    #expect(await m.save() && server.calls.isEmpty)
    let (image, _) = DeviceCopyTests.decoded(try #require(library.added.first).jpeg)
    let corners = DeviceCopyTests.corners(image)
    #expect(corners[0].allSatisfy { $0 > 225 } && corners[1][0] < 40 && corners[2][0] < 40, "\(corners)")
  }

  @Test(arguments: [
    (SaveError.noSpace, S.download_no_space), (.notAllowed, S.download_not_allowed), (.refused, S.editor_edits_applied_error),
  ])
  func aRefusalKeepsTheDraft(_ error: SaveError, _ says: StringKey) async {
    let (m, library, _, toasts, flags) = await opened()
    var closed = false
    m.onClose = { closed = true }
    library.set { if error == .notAllowed { $0.allowed = false } else { $0.refuses = error } }
    m.adjust.exposure = 30
    #expect(await m.save() == false)
    #expect(!closed && m.hasChanges && m.canSave && library.added.isEmpty && flags.felt.last == .reject)
    #expect(toasts.current?.text == StringCatalog.shared.strings(.english)(says))
    library.set { ($0.allowed, $0.refuses) = (true, nil) }
    #expect(await m.save() && closed && library.added.count == 1, "tried again")
  }

  @Test func aFileThatIsGoneCanBeTriedAgainAndOneThatIsNoPictureCannot() async {
    let (gone, library, _, _, _) = await opened(file: nil)
    #expect(gone.phase == .failed)
    library.set { $0.file = DeviceCopyTests.file(DeviceCopyTests.quarters()) }
    await gone.load()
    #expect(gone.phase == .ready)
    #expect(await opened(file: Data("x".utf8)).0.phase == .unsupported(S.editor_unsupported))
  }

  @Test func itSaysWhatASaveDoes() async {
    let both = PhotoHere(key: DeviceKey("d"), name: "a", taken: .now, isOnServer: true, isLive: true)
    #expect(await opened(both).0.notes == [S.editor_device_offline_note, S.editor_device_still_note])
    #expect(EditorModel(F.services(EditorServerFake(F.asset())).0, id: F.photo).notes.isEmpty)
  }

  // MARK: The server turns out to be away

  /// The app has not noticed yet that the server is away, so the editor asks it first.
  func fellBack(_ error: AppError, in call: String = "asset", hasFile: Bool = true, _ change: (inout EditorServerFake.State) -> Void = { _ in }) async -> EditorModel {
    let server = EditorServerFake(F.asset())
    server.set { $0.refuse[call] = error; change(&$0) }
    var services = F.services(server).0
    services.device = LibraryFake(DeviceCopyTests.file(DeviceCopyTests.quarters()))
    let here = PhotoHere(key: DeviceKey("d"), name: "IMG_1.HEIC", taken: .now, isOnServer: true)
    let model = EditorModel(services, id: F.photo, orHere: hasFile ? here : nil)
    await model.load()
    return model
  }

  @Test(arguments: [AppError.offline, .unreachable, .localNetworkNotAllowed, .unverifiedNetwork])
  func aServerThatIsAwayLeavesThePhotoOfThisDevice(_ error: AppError) async {
    for call in ["asset", "adjust"] {
      let m = await fellBack(error, in: call)
      #expect(m.phase == .ready && m.notes == [S.editor_device_offline_note] && !m.needsServer, "\(call)")
      #expect(m.transform?.size == PixelSize(width: 80, height: 40) && !m.hasChanges && !m.offersCopy, "\(call)")
    }
  }

  @Test func onlyAnAbsentServerDoesThatAndOnlyWithTheFile() async {
    for error in [AppError.forbidden, .gone, .unauthorized, .unsupported] { #expect(await fellBack(error).phase == .failed, "\(error)") }
    #expect(await fellBack(.unreachable, hasFile: false).phase == .failed)
  }

  @Test func editsTheServerToldOfAreNotLeftOut() async {
    let m = await fellBack(.unreachable, in: "markup") { $0.adjust = ImageAdjust(exposure: 30) }
    #expect(m.phase == .failed, "the file here lacks them")
  }

  @Test func theFileStandsInOnlyForAPhotoTheServerDidNotEdit() {
    var services = F.services(EditorServerFake(F.asset())).0
    services.device = LibraryFake(nil)
    let entry = EditorEntry(services), id = RemoteId(high: 4, low: 1), key = DeviceKey("d")
    #expect(entry.onDevice(Self.row(id, key)) == nil && entry.fallback(Self.row(id, key))?.isOnServer == true)
    var edited = Self.row(id, key)
    edited.isEdited = true
    #expect(entry.fallback(edited) == nil && entry.fallback(Self.row(id, nil)) == nil)
  }

  // MARK: Where Edit is offered

  static func row(_ remote: RemoteId?, _ device: DeviceKey?) -> ViewerRow {
    var r = ViewerRow(ref: AssetRef(row: RowKey(low: 1), remote: remote, device: device)!, createdAt: 1_700_000_000_000)
    r.name = "IMG_1.HEIC"
    r.owner = remote == nil ? nil : F.me
    return r
  }

  @Test func editWorksOfflineOnlyForAPhotoOfThisDevice() {
    let flags = F.Flags()
    var services = F.services(EditorServerFake(F.asset()), flags).0
    services.device = LibraryFake(nil)
    let entry = EditorEntry(services), id = RemoteId(high: 4, low: 1), key = DeviceKey("d")
    let item = EditorItems.edit(entry) { _ in }
    func subject(_ r: ViewerRow) -> ViewerSubject { ViewerSubject(key: r.ref.row, row: r, context: ViewerActionContext(.remoteOnly)) }
    let server = subject(Self.row(id, nil)), both = subject(Self.row(id, key)), here = subject(Self.row(nil, key))
    #expect(entry.offers(here.row!) && entry.onDevice(here.row!)?.name == "IMG_1.HEIC" && entry.onDevice(here.row!)?.isOnServer == false)
    #expect(entry.offers(both.row!) && entry.onDevice(both.row!) == nil, "the server edits it")
    flags.offline = true
    #expect(item.worksOffline(here) && item.worksOffline(both) && !item.worksOffline(server))
    #expect(item.shows(server), "shown, and disabled")
    #expect(entry.onDevice(both.row!)?.isOnServer == true)
    var edited = both.row!
    edited.isEdited = true
    #expect(entry.onDevice(edited) == nil && !item.worksOffline(subject(edited)), "the file here lacks the server's edits")
    // An app without a photo library to write to offers nothing.
    #expect(!EditorEntry(F.services(EditorServerFake(F.asset()), flags).0).offers(here.row!))
  }
}
