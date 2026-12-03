import CoreModel
import CryptoKit
import Foundation
@testable import ShareHandOver
import Testing

private let anna = AccountKey(userId: RemoteId("00000000-0000-0001-0000-000000000001")!, local: "a")
private let ben = AccountKey(userId: RemoteId("00000000-0000-0001-0000-000000000002")!, local: "b")
private let sha = String(repeating: "ab", count: 20)

private final class Place: Sendable {
  let url = FileManager.default.temporaryDirectory.appendingPathComponent("share-tests-\(UUID().uuidString)")
  var inbox: ShareInbox { ShareInbox(url.appendingPathComponent("Share")) }
  init() { try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true) }
  deinit { try? FileManager.default.removeItem(at: url) }

  func file(_ text: String, _ name: String = UUID().uuidString) throws -> URL {
    let url = url.appendingPathComponent(name)
    try Data(text.utf8).write(to: url)
    return url
  }

  var leftovers: [String] { (try? FileManager.default.contentsOfDirectory(atPath: inbox.root.path)) ?? [] }
}

private func item(_ file: String = "0", name: String = "a.jpg", kind: ShareItem.Kind = .image, size: Int64 = 3, paired: Bool = false)
  -> ShareItem
{
  ShareItem(file: file, name: name, kind: kind, size: size, offset: 100, sha1: sha, isPairedVideo: paired)
}

private func manifest(_ items: [ShareItem], id: String = UUID().uuidString, boundary: String = ShareForm.newBoundary())
  -> ShareManifest
{
  ShareManifest(id: id, account: anna, createdAt: 1, boundary: boundary, isSent: false, items: items)
}

/// The manifest is read as from a stranger (31.1): each rule is broken once.
struct ManifestTests {
  @Test func aGoodOneSurvivesBeingWrittenAndRead() throws {
    let good = manifest([item(), item("1", name: "b.mov", kind: .video, paired: true)])
    #expect(try ShareManifest.read(JSONEncoder().encode(good)) == good)
  }

  @Test func everyRuleIsHeld() throws {
    let refusals: [(ShareManifest.Refusal, ShareManifest)] = [
      (.id, manifest([item()], id: "nope")),
      (.id, manifest([item()], id: UUID().uuidString.lowercased())),
      (.boundary, manifest([item()], boundary: "x\r\nContent-Type: evil")),
      (.count, manifest([])),
      (.count, manifest((0...ShareLimits.items).map { item("\($0)") })),
      (.item(0), manifest([item("../manifest.json")])),
      (.item(0), manifest([item("a")])),
      (.item(1), manifest([item(), item()])),
      (.item(0), manifest([item(name: "../../x.jpg")])),
      (.item(0), manifest([item(name: "")])),
      (.item(0), manifest([item(name: "a\u{0}.jpg")])),
      (.item(0), manifest([item(name: String(repeating: "a", count: 256))])),
      (.item(0), manifest([item(size: -1)])),
      (.item(0), manifest([item(size: ShareLimits.fileBytes + 1)])),
      (.item(0), manifest([ShareItem(file: "0", name: "a", kind: .image, size: 1, offset: 0, sha1: sha)])),
      (.item(0), manifest([ShareItem(file: "0", name: "a", kind: .image, size: 1, offset: ShareLimits.headBytes + 1, sha1: sha)])),
      (.item(0), manifest([ShareItem(file: "0", name: "a", kind: .image, size: 1, offset: 1, sha1: sha.uppercased())])),
      (.item(0), manifest([ShareItem(file: "0", name: "a", kind: .image, size: 1, offset: 1, sha1: "ab")])),
      (.item(0), manifest([item(paired: true)])),
      (.pair, manifest([item(kind: .video, paired: true)])),
      (.total, manifest([item(size: ShareLimits.fileBytes), item("1", size: 1)])),
    ]
    for (refusal, manifest) in refusals {
      #expect(throws: refusal) { try ShareManifest.read(JSONEncoder().encode(manifest)) }
    }
    var other = try JSONSerialization.jsonObject(with: JSONEncoder().encode(manifest([item()]))) as? [String: Any] ?? [:]
    other["format"] = 2
    #expect(throws: ShareManifest.Refusal.format) { try ShareManifest.read(JSONSerialization.data(withJSONObject: other)) }
    #expect(throws: ShareManifest.Refusal.unreadable) { try ShareManifest.read(Data("{".utf8)) }
    #expect(throws: ShareManifest.Refusal.unreadable) { try ShareManifest.read(Data((String(repeating: "[", count: 100)).utf8)) }
    #expect(throws: ShareManifest.Refusal.tooLarge) { try ShareManifest.read(Data(count: ShareLimits.manifestBytes + 1)) }
  }

  @Test func namesFromOtherAppsAreMadeSafeAndKeepTheirExtension() {
    #expect(ShareManifest.cleanName("a/b\\c\n.jpg", fallback: "x") == "a_b_c_.jpg")
    #expect(ShareManifest.cleanName("..", fallback: "x.jpg") == "x.jpg")
    let long = ShareManifest.cleanName(String(repeating: "é", count: 300) + ".HEIC", fallback: "x")
    #expect(long.hasSuffix(".HEIC") && long.utf8.count <= ShareLimits.nameBytes && ShareManifest.isName(long))
  }
}

struct InboxTests {
  @Test func aCopyIsTheWholeFormAndItsChecksumIsTheFiles() throws {
    let place = Place()
    let draft = try place.inbox.draft(anna) { .max }
    let fields = ShareForm.fields(deviceId: "dev", date: Date(timeIntervalSince1970: 0), isPairedVideo: false)
    let added = try draft.add(try place.file("abc"), name: "a.jpg", kind: .image, fields: fields)
    let form = try Data(contentsOf: place.inbox.form(draft.id, added))
    let head = ShareForm.head(fields, fileName: "a.jpg", boundary: draft.boundary)
    #expect(form == head + Data("abc".utf8) + ShareForm.tail(draft.boundary))
    #expect(added.offset == Int64(head.count) && added.size == 3 && added.formLength(draft.boundary) == Int64(form.count))
    #expect(added.sha1 == Insecure.SHA1.hash(data: Data("abc".utf8)).map { String(format: "%02x", $0) }.joined())
    #expect(String(decoding: head, as: UTF8.self).contains("1970-01-01T00:00:00.000Z"))
  }

  @Test func nothingIsTheAppsBeforeTheManifestAndAfterItEverything() throws {
    let place = Place()
    let draft = try place.inbox.draft(anna) { .max }
    _ = try draft.add(try place.file("abc"), name: "a.jpg", kind: .image)
    #expect(place.inbox.waiting(anna).isEmpty && place.leftovers == [draft.id])
    let committed = try draft.commit(isSent: false)
    #expect(place.inbox.waiting(anna) == [committed])
  }

  @Test func whatWasRemovedIsGoneAndWhatIsLeftKeepsItsName() throws {
    let place = Place()
    let draft = try place.inbox.draft(anna) { .max }
    let a = try draft.add(try place.file("a"), name: "a.jpg", kind: .image)
    let b = try draft.add(try place.file("b"), name: "b.jpg", kind: .image)
    draft.remove(a)
    #expect(!FileManager.default.fileExists(atPath: place.inbox.form(draft.id, a).path))
    #expect(try draft.commit(isSent: true).items == [b])
    #expect(throws: ShareDraft.Refusal.committed) { try draft.add(try place.file("c"), name: "c.jpg", kind: .image) }
  }

  @Test func nothingIsLeftOfACancelledOneOrOfOneWithNothingInIt() throws {
    let place = Place()
    let draft = try place.inbox.draft(anna) { .max }
    _ = try draft.add(try place.file("a"), name: "a.jpg", kind: .image)
    draft.discard()
    let empty = try place.inbox.draft(anna) { .max }
    #expect(throws: ShareManifest.Refusal.count) { try empty.commit(isSent: false) }
    #expect(place.leftovers.isEmpty)
  }

  @Test func theLimitsHold() throws {
    let place = Place()
    let full = try place.inbox.draft(anna) { ShareLimits.keepFree + 10 }
    #expect(throws: ShareDraft.Refusal.noSpace) { try full.add(try place.file("abc"), name: "a.jpg", kind: .image) }
    let draft = try place.inbox.draft(anna) { .max }
    let huge = place.url.appendingPathComponent("huge")
    FileManager.default.createFile(atPath: huge.path, contents: nil)
    let handle = try FileHandle(forWritingTo: huge)
    try handle.truncate(atOffset: UInt64(ShareLimits.fileBytes + 1))
    try handle.close()
    #expect(throws: ShareDraft.Refusal.tooLarge) { try draft.add(huge, name: "a.mov", kind: .video) }
    #expect(throws: ShareDraft.Refusal.unreadable) { try draft.add(place.url.appendingPathComponent("none"), name: "a", kind: .image) }
    let source = try place.file("x")
    for i in 0..<ShareLimits.items { _ = try draft.add(source, name: "\(i).jpg", kind: .image) }
    #expect(throws: ShareDraft.Refusal.tooMany) { try draft.add(source, name: "one more.jpg", kind: .image) }
    #expect(try draft.commit(isSent: false).items.count == ShareLimits.items)
  }

  @Test func anotherAccountsAnUnreadableAndABrokenOneAreRemoved() throws {
    let place = Place(), inbox = place.inbox
    let others = try inbox.draft(ben) { .max }
    _ = try others.add(try place.file("a"), name: "a.jpg", kind: .image)
    try others.commit(isSent: false)
    let broken = try inbox.draft(anna) { .max }
    let cut = try broken.add(try place.file("abc"), name: "a.jpg", kind: .image)
    try broken.commit(isSent: false)
    let handle = try FileHandle(forWritingTo: inbox.form(broken.id, cut))
    try handle.truncate(atOffset: 10)
    try handle.close()
    let unreadable = inbox.folder(UUID().uuidString)
    try FileManager.default.createDirectory(at: unreadable, withIntermediateDirectories: true)
    try Data("{}".utf8).write(to: unreadable.appendingPathComponent(ShareManifest.fileName))
    let good = try inbox.draft(anna) { .max }
    _ = try good.add(try place.file("b"), name: "b.jpg", kind: .image)
    let kept = try good.commit(isSent: false)
    #expect(inbox.waiting(anna) == [kept])
    #expect(place.leftovers == [good.id])
  }

  @Test func aCopyThatNeverEndedGoesAfterADayAndWhatIsNoHandOverAtOnce() throws {
    let place = Place(), inbox = place.inbox
    let old = try inbox.draft(anna) { .max }, young = try inbox.draft(anna) { .max }
    let done = try inbox.draft(anna) { .max }
    _ = try done.add(try place.file("a"), name: "a.jpg", kind: .image)
    try done.commit(isSent: false)
    try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSinceNow: -90_000)], ofItemAtPath: inbox.folder(old.id).path)
    try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSinceNow: -90_000)], ofItemAtPath: inbox.folder(done.id).path)
    try Data().write(to: inbox.root.appendingPathComponent("stray"))
    inbox.sweep()
    #expect(Set(place.leftovers) == [young.id, done.id])
  }

  @Test func clearingLeavesNothingAtAll() throws {
    let place = Place(), inbox = place.inbox
    let a = try inbox.draft(anna) { .max }
    _ = try a.add(try place.file("a"), name: "a.jpg", kind: .image)
    try a.commit(isSent: true)
    _ = try inbox.draft(ben) { .max }
    inbox.clear()
    #expect(place.leftovers.isEmpty && inbox.isEmpty)
  }

  @Test func outcomesAndEndsBelongToTheirItemAndToNoOtherFile() throws {
    let place = Place(), inbox = place.inbox
    let draft = try inbox.draft(anna) { .max }
    let a = try draft.add(try place.file("a"), name: "a.jpg", kind: .image)
    try draft.commit(isSent: true)
    try inbox.write(ShareOutcome(code: 201, body: Data(#"{"id":"00000000-0000-0001-0000-000000000009"}"#.utf8)), draft.id, file: "0")
    try inbox.write(ShareOutcome(code: 201, body: Data()), draft.id, file: "../../evil")
    try inbox.write(ShareOutcome(code: 201, body: Data()), UUID().uuidString, file: "0")
    #expect(inbox.outcome(draft.id, a)?.answer == .taken(RemoteId("00000000-0000-0001-0000-000000000009")!, isCreated: true))
    try inbox.setEnd(.failed("no"), draft.id, a)
    #expect(inbox.end(draft.id, a) == .failed("no") && place.leftovers == [draft.id])
  }
}

struct AnswerTests {
  @Test func theServersAnswersAreReadAsTheBackupReadsThem() {
    let id = "00000000-0000-0001-0000-000000000009"
    #expect(ShareAnswer.read(201, Data(#"{"id":"\#(id)","status":"created"}"#.utf8)) == .taken(RemoteId(id)!, isCreated: true))
    #expect(ShareAnswer.read(200, Data(#"{"id":"\#(id)","status":"duplicate"}"#.utf8)) == .taken(RemoteId(id)!, isCreated: false))
    #expect(ShareAnswer.read(201, Data("{}".utf8)) == .unknown)
    #expect(ShareAnswer.read(400, Data(#"{"message":"Unsupported file type"}"#.utf8)) == .refused("Unsupported file type"))
    #expect(ShareAnswer.read(400, Data(#"{"message":"Quota has been exceeded!"}"#.utf8)) == .quota)
    #expect(ShareAnswer.read(400, Data("<html>".utf8)) == .unknown)
    #expect(ShareAnswer.read(429, Data("{}".utf8)) == .unknown)
    #expect(ShareAnswer.read(401, Data()) == .unauthorized && ShareAnswer.read(403, Data()) == .unauthorized)
    #expect(ShareAnswer.read(502, Data("{}".utf8)) == .unknown)
  }

  @Test func onlyTheServersOwnAnswerCounts() throws {
    let asked = URL(string: "https://photos.example/api/assets")!
    func response(_ url: String, _ code: Int, _ type: String = "application/json") -> HTTPURLResponse? {
      HTTPURLResponse(url: URL(string: url)!, statusCode: code, httpVersion: nil, headerFields: ["Content-Type": type])
    }
    #expect(ShareSender.code(response("https://photos.example/api/assets", 201), asked) == 201)
    #expect(ShareSender.code(response("https://portal.example/login", 200), asked) == nil)
    #expect(ShareSender.code(response("https://photos.example/api/assets", 200, "text/html"), asked) == nil)
    #expect(ShareSender.code(response("https://photos.example/api/assets", 502), asked) == nil)
    #expect(ShareSender.code(nil, asked) == nil)
  }

  @Test func theExtensionSendsOnlyWhereNobodyNeedsToBeAsked() {
    #expect(ShareSender.canSend("https://photos.example/api") && ShareSender.canSend("http://127.0.0.1:2283/api"))
    #expect(!ShareSender.canSend("http://photos.example/api") && !ShareSender.canSend("http://192.168.1.2/api"))
    #expect(!ShareSender.canSend("https://user:pass@photos.example/api") && !ShareSender.canSend("nonsense"))
  }

  @Test func sessionNamesCarryOnlyAShare() {
    let id = UUID().uuidString
    #expect(ShareSender.share(of: ShareSender.name("app", id), "app") == id)
    #expect(ShareSender.share(of: "app.backup", "app") == nil && ShareSender.share(of: "app.share.../x", "app") == nil)
  }
}
