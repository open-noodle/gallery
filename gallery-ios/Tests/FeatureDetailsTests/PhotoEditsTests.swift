import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
import UIDesign
@testable import FeatureDetails

/// Changes of a photo's facts: nothing claims success before the server, a refusal puts it back and says why, offline nothing
/// is sent.
@MainActor struct PhotoEditsTests {
  final class Server: PhotoFactsServer {
    struct State {
      var refuse: AppError?
      var calls: [String] = []
      var descriptions: [RemoteId: String] = [:]
      var details = ServerPhotoDetails()
      var albums: [AlbumMention] = []
    }
    let state = Mutex(State())
    private func call(_ text: String) throws {
      try state.withLock { s in
        s.calls.append(text)
        if let e = s.refuse { throw e }
      }
    }
    var calls: [String] { state.withLock { $0.calls } }

    func details(_ asset: RemoteId) async throws -> ServerPhotoDetails { try call("details"); return state.withLock { $0.details } }
    func setDescription(_ asset: RemoteId, _ text: String) async throws {
      try call("description \(text)")
      state.withLock { $0.descriptions[asset] = text }
    }
    func setRating(_ asset: RemoteId, _ stars: Int?) async throws { try call("rating \(stars.map(String.init) ?? "none")") }
    func setTakenAt(_ assets: [RemoteId], _ at: TakenAt) async throws { try call("date \(assets.count) \(at.wire)") }
    func tags() async throws -> [PhotoTag] { try call("tags"); return [] }
    func createTags(_ values: [String]) async throws -> [PhotoTag] {
      try call("create \(values)")
      return values.map { PhotoTag(id: RemoteId(high: 8, low: UInt64($0.count)), value: $0) }
    }
    func tag(_ assets: [RemoteId], with tags: [RemoteId]) async throws -> Int { try call("tag \(assets.count) \(tags.count)"); return assets.count }
    func untag(_ assets: [RemoteId], _ tag: RemoteId) async throws -> Int { try call("untag"); return 1 }
    func albums(with asset: RemoteId) async throws -> [AlbumMention] { try call("albums"); return state.withLock { $0.albums } }
  }

  struct Texts: RecognizedTexts {
    func text(in asset: RemoteId) async throws -> [RecognizedText] { [RecognizedText("Exit \(asset.low)", corners: [])] }
  }

  final class Flags: @unchecked Sendable {
    var offline = false
    var readOnly = false
  }

  static let me = RemoteId(high: 1, low: 1)
  static let tag = PhotoTag(id: RemoteId(high: 6, low: 6), value: "Trips")

  static func row(_ n: UInt64, owner: RemoteId? = me) -> ViewerRow {
    var r = ViewerRow(ref: AssetRef(row: RowKey(low: Int64(n)), remote: RemoteId(high: 4, low: n))!, createdAt: 0)
    r.owner = owner
    return r
  }

  func edits(_ server: Server, _ flags: Flags = Flags()) -> (PhotoEdits, Toasts) {
    let toasts = Toasts()
    var s = DetailsServices(server: server, texts: Texts(), troubleshoot: nil, strings: StringCatalog.shared.strings(.english), toasts: toasts)
    s.user = { Self.me }
    s.isOffline = { flags.offline }
    s.isReadOnly = { flags.readOnly }
    s.preferences = {
      var p = UserPreferences()
      p.tags = true
      p.ratings = true
      return p
    }
    return (PhotoEdits(s), toasts)
  }

  @Test func aDescriptionShowsOnlyOnceTheServerTookIt() async {
    let server = Server()
    let (edits, toasts) = edits(server)
    let row = Self.row(1)
    server.state.withLock { $0.refuse = .forbidden }
    #expect(await edits.setDescription(row, " A day ", was: "") == false)
    #expect(edits.description(row, nil) == "", "put back")
    #expect(toasts.current?.text == "Error updating description")
    server.state.withLock { $0.refuse = nil }
    #expect(await edits.setDescription(row, " A day ", was: ""))
    #expect(edits.description(row, nil) == "A day")
    #expect(server.calls == ["description A day", "description A day"])
    #expect(await edits.setDescription(row, "A day", was: "A day"), "the same text is no change")
    #expect(server.calls.count == 2)
  }

  /// The field and the viewer both end an edit, and the details may be gone before the field hears of it.
  @Test func whatWasWrittenIsSentOnceWhoeverEndsIt() async {
    let server = Server()
    let (edits, _) = edits(server)
    let row = Self.row(1)
    edits.write(row, "La", was: "") { _ in Issue.record("put back") }
    edits.write(row, "Lake", was: "") { _ in Issue.record("put back") }
    #expect(server.calls.isEmpty, "not with each letter")
    edits.endWriting()
    edits.write(row, "Lake", was: "") { _ in Issue.record("put back") }
    edits.endWriting()
    await edits.sending?.value
    #expect(server.calls == ["description Lake"])
    #expect(edits.description(row, nil) == "Lake")
  }

  @Test func aDescriptionIsSavedOnTheOriginalPhotoWhenTheNextOneIsRead() async throws {
    let server = Server()
    let (edits, _) = edits(server)
    let original = Self.row(1), next = Self.row(2)
    let id = try #require(original.ref.remote)
    edits.write(original, "ab c", was: "") { _ in Issue.record("put back") }
    await edits.readShown(next)
    edits.endWriting()
    await edits.sending?.value
    let saved = server.state.withLock { $0.descriptions }
    #expect(saved == [id: "ab c"])
    #expect(edits.description(original, nil) == "ab c")
    #expect(edits.description(next, nil) == "")
  }

  @Test func aWordCorrectedAtTheEndIsSentAfterWhatWasThere() async {
    let server = Server()
    let (edits, _) = edits(server)
    edits.write(Self.row(1), "At teh", was: "") { _ in }
    edits.endWriting()
    edits.write(Self.row(1), "At the", was: "") { _ in }
    edits.endWriting()
    await edits.sending?.value
    #expect(server.calls == ["description At teh", "description At the"])
    #expect(edits.description(Self.row(1), nil) == "At the")
  }

  /// The keyboard puts back the very word that was mistyped, after the mistyped one went out.
  @Test func correctedToWhatWasThereItIsSentAsWell() async {
    let server = Server()
    let (edits, _) = edits(server)
    for text in ["Lakr", "Lake"] {
      edits.write(Self.row(1), text, was: "Lake") { _ in }
      edits.endWriting()
    }
    await edits.sending?.value
    #expect(server.calls == ["description Lakr", "description Lake"])
  }

  @Test func aRefusalLeavesWhatIsBeingWrittenMeanwhile() async {
    let server = Server()
    let (edits, _) = edits(server)
    server.state.withLock { $0.refuse = .forbidden }
    var back: [String] = []
    edits.write(Self.row(1), "Lake", was: "") { back.append($0) }
    edits.endWriting()
    edits.write(Self.row(1), "Lake two", was: "") { back.append($0) }
    await edits.sending?.value
    #expect(back.isEmpty)
    server.state.withLock { $0.refuse = nil }
    edits.endWriting()
    await edits.sending?.value
    #expect(edits.description(Self.row(1), nil) == "Lake two")
  }

  @Test func aRefusedOneIsPutBackAndCanBeWrittenAgain() async {
    let server = Server()
    let (edits, _) = edits(server)
    server.state.withLock { $0.refuse = .forbidden }
    var back: [String] = []
    for _ in 0..<2 {
      edits.write(Self.row(1), "Lake", was: "Sea") { back.append($0) }
      edits.endWriting()
      await edits.sending?.value
    }
    #expect(back == ["Sea", "Sea"])
    #expect(server.calls == ["description Lake", "description Lake"])
  }

  /// #1471: the Done key of the description adds a line, which is how it is known.
  @Test func returnEndsTheDescriptionAndKeepsWhatWasWritten() {
    #expect(endedByReturn("A day", "A day\n") == "A day")
    #expect(endedByReturn("", "\n") == "")
    #expect(endedByReturn("A day", "A\n day") == "A day", "in the middle")
    #expect(endedByReturn("One\nTwo", "One\nTwo\n") == "One\nTwo", "lines that were there stay")
    #expect(endedByReturn("One\n", "One\n\n") == "One\n")
    #expect(endedByReturn("A long day", "A \nday") == "A long day", "over a selection")
    #expect(endedByReturn("At teh", "At the\n") == "At the", "a word corrected by the same key")
  }

  @Test func anythingButReturnGoesOnWithTheDescription() {
    #expect(endedByReturn("A da", "A day") == nil)
    #expect(endedByReturn("One\nTwo", "OneTwo") == nil, "a line taken out")
    #expect(endedByReturn("", "One\nTwo") == nil, "pasted lines")
    #expect(endedByReturn("", "One\nTwo\n") == nil)
    #expect(endedByReturn("One\n", "One\nTwo") == nil)
    #expect(endedByReturn("Same\n", "Same\n") == nil)
  }

  @Test func aRatingIsTheServersOrWhatWasThere() async {
    let server = Server()
    let (edits, toasts) = edits(server)
    let row = Self.row(1)
    var facts = PhotoDetails()
    facts.rating = 2
    server.state.withLock { $0.refuse = .unreachable }
    #expect(await edits.setRating(row, 5) == false)
    #expect(edits.rating(row, facts) == 2)
    #expect(toasts.current?.text == "The rating could not be saved")
    server.state.withLock { $0.refuse = nil }
    #expect(await edits.setRating(row, nil))
    #expect(edits.rating(row, facts) == nil, "cleared, though the synced facts still say 2")
  }

  /// Offline the control is disabled; a change that gets here anyway is not sent and not kept.
  @Test func offlineNothingIsSent() async {
    let server = Server()
    let flags = Flags()
    flags.offline = true
    let (edits, toasts) = edits(server, flags)
    let row = Self.row(1)
    #expect(edits.access(.description, row) == .disabled(.offline))
    #expect(await edits.setDescription(row, "x", was: "") == false)
    #expect(await edits.setRating(row, 3) == false)
    #expect(await edits.setTakenAt([row], TakenAt(year: 2020, month: 1, day: 1, hour: 0, minute: 0, offset: 0)) == false)
    #expect(await edits.tag([row], chosen: [Self.tag], new: []) == false)
    #expect(server.calls.isEmpty)
    #expect(toasts.current?.text.hasSuffix("Offline") == true)
    edits.load(row)
    #expect(server.calls.isEmpty, "nothing is read either")
  }

  /// Somebody else's photo: nothing is offered and nothing is sent, whatever asks.
  @Test func anothersPhotoIsNotChanged() async {
    let server = Server()
    let (edits, _) = edits(server)
    let theirs = Self.row(2, owner: RemoteId(high: 7, low: 7))
    for edit in [FactEdit.description, .dateTime, .rating, .addTag, .removeTag, .location] {
      #expect(edits.access(edit, theirs) == .hidden, "\(edit)")
    }
    #expect(await edits.setDescription(theirs, "x", was: "") == false)
    #expect(await edits.setRating(theirs, 1) == false)
    #expect(await edits.setTakenAt([theirs], TakenAt(year: 2020, month: 1, day: 1, hour: 0, minute: 0, offset: 0)) == false)
    #expect(await edits.tag([theirs], chosen: [Self.tag], new: []) == false)
    #expect(server.calls.isEmpty)
  }

  /// From a selection only the viewer's own are changed, as Flutter's `ownedAssetsActionProvider` leaves the others out.
  @Test func aSelectionChangesOnlyTheViewersOwn() async {
    let server = Server()
    let (edits, toasts) = edits(server)
    let rows = [Self.row(1), Self.row(2, owner: RemoteId(high: 7, low: 7)), Self.row(3)]
    #expect(await edits.setTakenAt(rows, TakenAt(year: 2020, month: 1, day: 2, hour: 3, minute: 4, offset: 3600)))
    #expect(server.calls == ["date 2 2020-01-02T03:04:00+01:00"])
    #expect(toasts.current?.text == "2 date and time edited")
    #expect(await edits.tag(rows, chosen: [Self.tag], new: ["New"]))
    #expect(server.calls.suffix(2) == [#"create ["New"]"#, "tag 2 2"])
    #expect(edits.tags(rows[0])?.map(\.value) == ["New", "Trips"])
  }

  @Test func aRemovedTagGoesOnlyWhenTheServerSaysSo() async {
    let server = Server()
    server.state.withLock { $0.details = ServerPhotoDetails(tags: [Self.tag]) }
    let (edits, _) = edits(server)
    let row = Self.row(1)
    edits.load(row)
    for _ in 0..<100 where edits.tags(row) == nil { await Task.yield() }
    server.state.withLock { $0.refuse = .forbidden }
    #expect(await edits.removeTag(row, Self.tag) == false)
    #expect(edits.tags(row) == [Self.tag])
    server.state.withLock { $0.refuse = nil }
    #expect(await edits.removeTag(row, Self.tag))
    #expect(edits.tags(row)?.isEmpty == true)
  }

  @Test func readOnlyHidesEveryChange() {
    let flags = Flags()
    flags.readOnly = true
    let (edits, _) = edits(Server(), flags)
    for edit in FactEdit.allCases { #expect(edits.access(edit, Self.row(1)) == .hidden) }
  }

  /// The text and albums sections draw nothing until they have something, so they cannot ask for it themselves: the details tell
  /// the edits of each photo shown, and the sections draw what was read for theirs.
  @Test func showingAPhotoReadsItsTextAndAlbums() async {
    let server = Server()
    server.state.withLock { $0.albums = [AlbumMention(id: RemoteId(high: 9, low: 2), name: "b"), AlbumMention(id: RemoteId(high: 9, low: 1), name: "A")] }
    let flags = Flags()
    let (edits, _) = edits(server, flags)
    #if canImport(UIKit)
      #expect(edits.parts().filter { $0.shown != nil }.map(\.id) == ["text"], "the app passes it on as the section's shown")
    #endif
    func shown(_ n: UInt64) -> PhotoEdits.Shown? { Self.row(n).ref.remote.flatMap { edits.shown[$0] } }
    await edits.readShown(Self.row(3))
    #expect(shown(3)?.text.map(\.text) == ["Exit 3"])
    #expect(shown(3)?.albums.map(\.name) == ["A", "b"])
    flags.offline = true
    await edits.readShown(Self.row(4))
    #expect(shown(4)?.text.map(\.text) == ["Exit 4"])
    #expect(shown(4)?.albums == [], "offline the albums are not asked for, and are not the other photo's")
    #expect(server.calls.filter { $0 == "albums" }.count == 1)
    // One swipes back and forth: what was read of the photo beside it is still there. Not of all that were ever shown.
    #expect(shown(3)?.text.map(\.text) == ["Exit 3"])
    for n in 5...8 { await edits.readShown(Self.row(UInt64(n))) }
    #expect(shown(3) == nil && shown(4) != nil)
  }

}
