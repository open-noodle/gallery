import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreREST

/// A server's files, by their paths. A file may break off, or be missing.
private final class Files: FileSource {
  struct State {
    var files: [String: Data] = [:]
    /// How often a file breaks off after half of what was asked for.
    var breaks: [String: Int] = [:]
    var error: (@Sendable (String) -> (any Error)?) = { _ in nil }
    var isRanged = true
    var asked: [String] = []
    var hold: Latch?
  }

  let state = Mutex(State())
  var asked: [String] { state.withLock { $0.asked } }

  init(_ files: [String: String] = [:]) { state.withLock { $0.files = files.mapValues { Data($0.utf8) } } }

  func set(_ change: (inout State) -> Void) { state.withLock { change(&$0) } }

  func part(_ path: [String], query: [(String, [String])], from start: Int64) async throws -> FilePart {
    let text = query.map { "\($0.0)=\($0.1.joined(separator: ","))" }.joined(separator: "&")
    let name = path.joined(separator: "/") + (text.isEmpty ? "" : "?\(text)")
    let (hold, error, file, breaks, ranged) = state.withLock { state in
      state.asked.append(start == 0 ? name : "\(name) from \(start)")
      let breaks = state.breaks[name, default: 0]
      state.breaks[name] = max(0, breaks - 1)
      return (state.hold, state.error(name), state.files[name], breaks, state.isRanged)
    }
    await hold?.wait()
    if let error { throw error }
    guard let file else { throw AppError.gone }
    let from = ranged ? Int(start) : 0
    let rest = file.dropFirst(from)
    let pieces = Mutex<[Data]>(breaks > 0 ? [Data(rest.prefix(max(1, rest.count / 2)))] : [Data(rest.prefix(2)), Data(rest.dropFirst(2))])
    return FilePart(total: Int64(file.count), start: Int64(from), next: {
      let piece = pieces.withLock { $0.isEmpty ? nil : $0.removeFirst() }
      if piece == nil, breaks > 0 { throw URLError(.networkConnectionLost) }
      return piece
    })
  }
}

/// The photo library.
private final class Saver: PhotoSaver {
  struct State {
    var isAllowed = true
    var asked = 0
    var refusesPairs = false
    var error: SaveError?
    var saved: [String] = []
  }

  let state = Mutex(State())
  var saved: [String] { state.withLock { $0.saved } }

  func mayAdd() async -> Bool {
    state.withLock { state in
      state.asked += 1
      return state.isAllowed
    }
  }

  func save(_ media: SavedMedia, name: String) async throws -> DeviceKey? {
    func text(_ url: URL) -> String { (try? String(contentsOf: url, encoding: .utf8)) ?? "nothing" }
    return try state.withLock { state in
      if let error = state.error { throw error }
      switch media {
      case let .image(url): state.saved.append("image \(name): \(text(url)) as \(url.lastPathComponent)")
      case let .video(url): state.saved.append("video \(name): \(text(url))")
      case let .livePhoto(image, video):
        if state.refusesPairs { throw SaveError.refused }
        state.saved.append("pair \(name): \(text(image)) and \(text(video))")
      }
      return DeviceKey("library \(state.saved.count)")
    }
  }
}

private final class Library: DeviceFiles {
  let files = Mutex<[String: String]>([:])
  init(_ files: [String: String]) { self.files.withLock { $0 = files } }
  func write(_ key: DeviceKey, video: Bool, to url: URL, progress: @escaping @Sendable (Double) -> Void) async throws {
    guard let text = files.withLock({ $0[key.localIdentifier + (video ? " video" : "")] }) else { throw CocoaError(.fileNoSuchFile) }
    progress(0.5)
    try Data(text.utf8).write(to: url)
  }
}

private struct Quiet: AppLog {
  func write(_: LogLevel, _: String, _: String, _: (any Error)?) {}
  func setLevel(_: LogLevel) {}
  func read(limit _: Int) async -> [String] { [] }
  func export(about _: [String]) async -> Data { Data() }
  func clear() async {}
}

private func id(_ n: UInt64) -> RemoteId { RemoteId(high: 0, low: n) }

private func row(
  _ n: UInt64, _ name: String = "IMG.HEIC", remote: Bool = true, device: String? = nil, video: Bool = false, motion: UInt64? = nil,
  edited: Bool = false, live: Bool = false
) throws -> ViewerRow {
  let ref = try #require(AssetRef(row: RowKey(low: Int64(n)), remote: remote ? id(n) : nil, device: device.map { DeviceKey($0) }))
  var row = ViewerRow(ref: ref, createdAt: 0)
  row.name = name
  row.isVideo = video
  row.motion = motion.map(id)
  row.isEdited = edited
  row.isDeviceLive = live
  return row
}

private func original(_ n: UInt64, edited: Bool) -> String { "assets/\(id(n))/original?edited=\(edited)" }
private func preview(_ n: UInt64) -> String { "assets/\(id(n))/thumbnail?size=preview&edited=true" }

struct FileFetcherTests {
  private func fetch(_ files: Files, tries: Int = 3) async throws -> String {
    let folder = Folder(), url = folder.url.appendingPathComponent("x")
    try await FileFetcher(source: files, tries: tries, pause: 0).fetch(.original(id(1), edited: true), to: url) { _, _ in }
    return try String(contentsOf: url, encoding: .utf8)
  }

  @Test func aConnectionThatBreaksIsTakenUpWhereItBroke() async throws {
    let files = Files([original(1, edited: true): "0123456789"])
    files.set { $0.breaks = [original(1, edited: true): 2] }
    #expect(try await fetch(files) == "0123456789")
    #expect(files.asked == [original(1, edited: true), "\(original(1, edited: true)) from 5", "\(original(1, edited: true)) from 7"])
  }

  @Test func aServerWithoutPartsStartsAgain() async throws {
    let files = Files([original(1, edited: true): "0123456789"])
    files.set {
      $0.breaks = [original(1, edited: true): 1]
      $0.isRanged = false
    }
    #expect(try await fetch(files) == "0123456789")
  }

  @Test func itIsNotTriedWithoutEndNorWhenTheServerSaysNo() async throws {
    let files = Files([original(1, edited: true): "0123456789"])
    files.set { $0.breaks = [original(1, edited: true): 9] }
    await #expect(throws: URLError.self) { _ = try await fetch(files) }
    #expect(files.asked.count == 3)
    let gone = Files()
    await #expect(throws: AppError.self) { _ = try await fetch(gone) }
    #expect(gone.asked.count == 1)
  }
}

struct ShareFolderTests {
  private let place = Folder()

  private func share(_ files: Files, _ library: [String: String] = [:]) -> ShareFolder {
    ShareFolder(place.url.appendingPathComponent("share"), device: Library(library), log: Quiet()) { files }
  }

  private func texts(_ shared: [SharedFile]) throws -> [String] {
    try shared.map { file in
      let video = try file.video.map { " + \($0.lastPathComponent) \(try String(contentsOf: $0, encoding: .utf8))" } ?? ""
      return "\(file.url.lastPathComponent) \(try String(contentsOf: file.url, encoding: .utf8))\(video)"
    }
  }

  private var left: [String] { (try? FileManager.default.contentsOfDirectory(atPath: place.url.appendingPathComponent("share").path)) ?? [] }

  @Test func whatIsSharedOfWhichPhoto() async throws {
    let files = Files([
      original(1, edited: false): "server 1", original(2, edited: true): "edited 2", original(3, edited: false): "server 3",
      original(30, edited: false): "moving 3", original(5, edited: false): "server 5", original(6, edited: false): "server 6",
    ])
    let library = ["d2": "device 2", "d4": "device 4", "d4 video": "device moving 4"]
    let shared = try await share(files, library).prepare(
      [
        row(1, "a.jpg"), row(2, "b.jpg", device: "d2", edited: true), row(3, "c.HEIC", motion: 30),
        row(4, "d.HEIC", remote: false, device: "d4", live: true), row(5, "e.MOV", device: "no more", video: true),
        row(6, "PXL.MP.jpg", motion: 60),
      ], .original
    ) { _ in }
    #expect(try texts(shared) == [
      "a.jpg server 1", "b.jpg edited 2", "c.HEIC server 3 + c.MOV moving 3", "d.HEIC device 4 + d.MOV device moving 4",
      "e.MOV server 5", "PXL.MP.jpg server 6",
    ])
  }

  @Test func previewsOfPhotosAndWhatThereIsWithoutOne() async throws {
    let files = Files([preview(1): "small 1", original(2, edited: false): "video 2", original(5, edited: true): "never"])
    let library = ["d3": "device 3", "d4": "device 4"]
    let shared = try await share(files, library).prepare(
      [
        row(1, "a.HEIC", device: "d1"), row(2, "b.MOV", video: true), row(3, "c.jpg", device: "d3"),
        row(4, "d.jpg", remote: false, device: "d4"), row(5, "e.jpg", device: "d5", edited: true),
      ], .preview
    ) { _ in }
    #expect(try texts(shared) == ["a-preview.jpg small 1", "b.MOV video 2", "c.jpg device 3", "d.jpg device 4"])
  }

  @Test func sameNamesAreToldApartAlsoAgainstALivePhotosVideoAndNoNameIsAPath() async throws {
    let files = Files((1...5).reduce(into: [:]) { $0[original($1, edited: false)] = "\($1)" })
    files.set { $0.files[original(9, edited: false)] = Data("m".utf8) }
    let shared = try await share(files).prepare(
      [row(1, "a.jpg", motion: 9), row(2, "A.JPG"), row(3, "a.mov", video: true), row(4, "../../x/../y.jpg"), row(5, "")], .original
    ) { _ in }
    #expect(shared.map(\.url.lastPathComponent) == ["a.jpg", "A (1).JPG", "a (2).mov", "_.._x_.._y.jpg", id(5).description])
    let folder = try #require(shared.first).url.deletingLastPathComponent()
    #expect(shared.allSatisfy { $0.url.deletingLastPathComponent() == folder })
  }

  @Test func aNameIsFreeAgainWhenItsPhotoCannotBeHad() async throws {
    let files = Files([original(2, edited: false): "2", preview(4): "4"])
    let shared = try await share(files).prepare([row(1, "a.jpg"), row(2, "a.jpg")], .original) { _ in }
    #expect(try texts(shared) == ["a.jpg 2"])
    // A preview and a video may be called the same.
    files.set { $0.files[original(5, edited: false)] = Data("5".utf8) }
    let both = try await share(files).prepare([row(4, "b.jpg"), row(5, "b-preview.jpg", video: true)], .preview) { _ in }
    #expect(try texts(both) == ["b-preview.jpg 4", "b-preview (1).jpg 5"])
  }

  @Test func onePhotoThatCannotBeHadTakesNoOtherAlongAndNoneIsNone() async throws {
    let files = Files([original(2, edited: false): "2"])
    let folder = share(files)
    #expect(try texts(try await folder.prepare([row(1, "a.jpg"), row(2, "b.jpg")], .original) { _ in }) == ["b.jpg 2"])
    #expect(try await folder.prepare([row(1, "a.jpg")], .original) { _ in }.isEmpty)
    #expect(left.count == 1, "of nothing nothing is left")
  }

  @Test func progressOnlyGrowsAndEndsWhole() async throws {
    let files = Files([original(1, edited: false): "0123456789", original(2, edited: false): "0123456789"])
    let seen = Mutex<[Double]>([])
    _ = try await share(files).prepare([row(1, "a.jpg"), row(2, "b.jpg")], .original) { now in seen.withLock { $0.append(now) } }
    let all = seen.withLock { $0 }
    #expect(all == all.sorted() && all.first == 0 && all.last == 1 && all.contains(0.5))
  }

  @Test func cancelledItLeavesNothingBehind() async throws {
    let files = Files([original(1, edited: false): "1"])
    let hold = Latch()
    files.set { $0.hold = hold }
    let folder = share(files), photos = [try row(1, "a.jpg")]
    let task = Task { try await folder.prepare(photos, .original) { _ in } }
    while files.asked.isEmpty { try await Task.sleep(for: .milliseconds(2)) }
    #expect(left.count == 1)
    task.cancel()
    hold.open()
    await #expect(throws: CancellationError.self) { _ = try await task.value }
    #expect(left.isEmpty)
  }

  @Test func whatWasHandedOutGoesAndSoDoesWhatAnEarlierRunLeft() async throws {
    let files = Files([original(1, edited: false): "1"])
    let folder = share(files), photos = [try row(1, "a.jpg")]
    let first = try await folder.prepare(photos, .original) { _ in }
    _ = try await folder.prepare(photos, .original) { _ in }
    folder.discard(first)
    #expect(left.count == 1)
    // Nothing but its own.
    let other = place.url.appendingPathComponent("other.jpg")
    try Data().write(to: other)
    folder.discard([SharedFile(url: other)])
    #expect(FileManager.default.fileExists(atPath: other.path))
    share(files).sweep()
    #expect(left.isEmpty)
  }
}

struct PhotoDownloadsTests {
  private let place = Folder()
  private let session = Session(account: AccountKey(userId: RemoteId(high: 7, low: 7), local: "here"), generation: 1)

  private func make(_ files: Files, _ saver: Saver, told: Shared<[String]> = Shared([])) -> PhotoDownloads {
    PhotoDownloads(place.url, saver: saver, log: Quiet(), pause: 0, onSaved: { keys in
      told.change { $0 += keys.map(\.localIdentifier) }
    }) { _ in files }
  }

  private func wait(_ downloads: PhotoDownloads, _ fits: @escaping @Sendable ([Download]) -> Bool) async throws {
    let found = Task { await downloads.all.first(where: fits) }
    let limit = Task {
      try await Task.sleep(for: .seconds(20))
      found.cancel()
    }
    defer { limit.cancel() }
    if await found.value == nil {
      Issue.record("\(downloads.all.value)")
      throw CancellationError()
    }
  }

  private func over(_ downloads: PhotoDownloads) async throws {
    try await wait(downloads) { !$0.isEmpty && $0.allSatisfy(\.state.isOver) }
    // Behind what it was doing.
    await downloads.add([])
  }

  private var left: [String] {
    let walk = FileManager.default.enumerator(at: place.url, includingPropertiesForKeys: [.isRegularFileKey])
    return (walk?.allObjects as? [URL] ?? []).filter { (try? $0.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true }
      .map(\.lastPathComponent).filter { $0 != "journal.json" }.sorted()
  }

  @Test func photosVideosAndPairsAreSavedAndHashedAndThoseOnTheDeviceAreNotFetched() async throws {
    let files = Files([
      original(1, edited: true): "one", original(2, edited: true): "two", original(3, edited: true): "three",
      original(30, edited: false): "moving", original(5, edited: true): "five",
    ])
    let saver = Saver(), told = Shared<[String]>([])
    let downloads = make(files, saver, told: told)
    await downloads.begin(session)
    let added = await downloads.add([
      try row(1, "a.jpg"), try row(2, "b.mov", video: true), try row(3, "c.heic", motion: 30), try row(4, "d.jpg", device: "here"),
      try row(5, "PXL.MP.jpg", motion: 50), try row(6, "e.jpg", remote: false, device: "here too"),
    ])
    #expect(added == 4)
    try await over(downloads)
    #expect(Set(saver.saved) == [
      "image a.jpg: one as a.jpg", "video b.mov: two", "pair c.heic: three and moving", "image PXL.MP.jpg: five as PXL.MP.jpg",
    ])
    #expect(downloads.all.value.map(\.state) == Array(repeating: .saved, count: 4))
    #expect(Set(told.value) == ["library 1", "library 2", "library 3", "library 4"])
    #expect(left.isEmpty)
    #expect(saver.state.withLock { $0.asked } == 1, "asked once for all of them")
  }

  @Test func aPairTheLibraryRefusesIsSavedAsItsPicture() async throws {
    let files = Files([original(3, edited: true): "three", original(30, edited: false): "moving"])
    let saver = Saver()
    saver.state.withLock { $0.refusesPairs = true }
    let downloads = make(files, saver)
    await downloads.begin(session)
    await downloads.add([try row(3, "c.heic", motion: 30)])
    try await over(downloads)
    #expect(saver.saved == ["image c.heic: three as c.heic"] && left.isEmpty)
  }

  /// Every reason has a name of its own, and can be tried again.
  @Test(arguments: [
    (SaveError.notAllowed, DownloadProblem.notAllowed), (.noSpace, .noSpace), (.refused, .refused), (.failed("x"), .failed),
  ])
  func whatTheLibraryRefuses(_ error: SaveError, _ problem: DownloadProblem) async throws {
    let files = Files([original(1, edited: true): "one"]), saver = Saver()
    saver.state.withLock { $0.error = error }
    let downloads = make(files, saver)
    await downloads.begin(session)
    await downloads.add([try row(1, "a.jpg")])
    try await over(downloads)
    #expect(downloads.all.value.map(\.state) == [.failed(problem)])
    saver.state.withLock { $0.error = nil }
    await downloads.retry(id(1))
    try await wait(downloads) { $0.map(\.state) == [.saved] }
    #expect(files.asked.count == 1, "what is here whole is not fetched again")
  }

  @Test func whatTheServerDoesNotGive() async throws {
    let files = Files(), saver = Saver()
    let downloads = make(files, saver)
    await downloads.begin(session)
    await downloads.add([try row(1, "a.jpg")])
    try await over(downloads)
    #expect(downloads.all.value.map(\.state) == [.failed(.gone)])
    files.set { $0.error = { _ in AppError.offline } }
    await downloads.retry(id(1))
    try await wait(downloads) { $0.map(\.state) == [.failed(.offline)] }
    #expect(saver.saved.isEmpty)
  }

  @Test func withoutPermissionNothingIsFetchedAndGivenItWorks() async throws {
    let files = Files([original(1, edited: true): "one"]), saver = Saver()
    saver.state.withLock { $0.isAllowed = false }
    let downloads = make(files, saver)
    await downloads.begin(session)
    await downloads.add([try row(1, "a.jpg")])
    try await over(downloads)
    #expect(downloads.all.value.map(\.state) == [.failed(.notAllowed)] && files.asked.isEmpty)
    saver.state.withLock { $0.isAllowed = true }
    await downloads.retry(id(1))
    try await wait(downloads) { $0.map(\.state) == [.saved] }
  }

  @Test func cancelledNothingIsSavedAndNothingIsLeft() async throws {
    let files = Files((1...5).reduce(into: [:]) { $0[original($1, edited: true)] = "\($1)" }), saver = Saver(), hold = Latch()
    files.set { $0.hold = hold }
    let downloads = make(files, saver)
    await downloads.begin(session)
    await downloads.add(try (1...5).map { try row($0, "\($0).jpg") })
    while files.asked.count < 3 { try await Task.sleep(for: .milliseconds(2)) }
    #expect(files.asked.count == 3, "three at once")
    let one = Task { await downloads.cancel(id(1)) }
    let last = Task { await downloads.cancel(id(5)) }
    hold.open()
    await one.value
    await last.value
    try await over(downloads)
    #expect(downloads.all.value.map(\.id) == [id(2), id(3), id(4)])
    #expect(saver.saved.count == 3 && left.isEmpty)
    await downloads.clear()
    #expect(downloads.all.value.isEmpty)
  }

  /// The process ended when both halves were there, and before the library had them.
  @Test func aPairThatWasWholeIsSavedByTheNextRunAndOneInPartsIsSaidToBeInterrupted() async throws {
    let files = Files([
      original(3, edited: true): "three", original(30, edited: false): "moving", original(4, edited: true): "four",
    ])
    let saver = Saver()
    let first = make(files, saver)
    await first.begin(session)
    // As if it had died between the last byte and the library.
    let home = place.url.appendingPathComponent("\(session.account.userId)-here")
    let entry: (UInt64, String, UInt64?) -> String = { n, name, motion in
      #"{"id":"\#(id(n))","name":"\#(name)","isVideo":false\#(motion.map { #","motion":"\#(id($0))""# } ?? "")}"#
    }
    func put(_ n: UInt64, _ path: String, _ text: String) throws {
      let url = home.appendingPathComponent("\(id(n))/\(path)")
      try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
      try Data(text.utf8).write(to: url)
    }
    try put(3, "photo/c.heic", "three")
    try put(3, "moving.mov", "moving")
    try put(4, "photo/d.heic", "four")
    try put(4, "moving.mov.part", "mov")
    try Data("[\(entry(3, "c.heic", 30)),\(entry(4, "d.heic", 40))]".utf8).write(to: home.appendingPathComponent("journal.json"))
    let next = make(files, saver)
    await next.begin(session)
    try await over(next)
    #expect(saver.saved == ["pair c.heic: three and moving"])
    #expect(next.all.value.map(\.state) == [.saved, .failed(.interrupted)])
    #expect(files.asked.isEmpty && left.isEmpty)
  }

  @Test func whatIsWholeWhenTheProcessEndsIsInTheJournalAndWhatFailedIsNot() async throws {
    let files = Files([original(1, edited: true): "one"]), saver = Saver()
    saver.state.withLock { $0.error = .noSpace }
    let downloads = make(files, saver)
    await downloads.begin(session)
    await downloads.add([try row(1, "a.jpg")])
    try await over(downloads)
    let next = make(files, saver)
    await next.begin(session)
    #expect(next.all.value.isEmpty)
  }

  @Test func theEndOfTheSessionStopsItAndTakesTheFilesAndAnotherAccountSeesNothing() async throws {
    let files = Files([original(1, edited: true): "one"]), saver = Saver(), hold = Latch()
    files.set { $0.hold = hold }
    let downloads = make(files, saver)
    await downloads.begin(session)
    await downloads.add([try row(1, "a.jpg")])
    while files.asked.isEmpty { try await Task.sleep(for: .milliseconds(2)) }
    let ending = Task { try await downloads.hook.onEnd(session.account, .signedOut) }
    hold.open()
    try await ending.value
    // What the library took before the end may stay there; nothing is listed and no file is left.
    #expect(downloads.all.value.isEmpty && left.isEmpty)
    #expect(await downloads.add([try row(1, "a.jpg")]) == 0)
    await downloads.begin(Session(account: AccountKey(userId: id(8), local: "there"), generation: 2))
    #expect(downloads.all.value.isEmpty)
  }
}

struct ServerCopyCheckTests {
  private struct Server: HTTPTransport {
    let answers: [String: String]
    let asked = Shared<[String]>([])
    func execute(_ request: ApiRequest) async throws -> Data {
      let path = request.path.joined(separator: "/")
      asked.change { $0.append(path) }
      guard let answer = answers[path] else { throw AppError.gone }
      return Data(answer.utf8)
    }
  }

  private let key = DeviceKey("a")
  private let photo = Data([1, 2, 3]), video = Data([4, 5])

  private func refusal(_ check: String, _ assets: [String: String] = [:], live: Bool = false) async -> CopyRefusal? {
    var answers = assets.reduce(into: [:]) { $0["assets/\($1.key)"] = $1.value }
    answers["assets/bulk-upload-check"] = #"{"results":[\#(check)]}"#
    let server = ServerCopyCheck(ApiCaller(Server(answers: answers)))
    return await server.refusals([key: CopyDigest(photo: photo, video: live ? video : nil)])[key]
  }

  private let duplicate = #"{"id":"0","action":"reject","reason":"duplicate","assetId":"x","isTrashed":false}"#
  private func asset(_ bytes: Data, trashed: Bool = false, video: String? = nil) -> String {
    let video = video.map { #","livePhotoVideoId":"\#($0)""# } ?? ""
    return #"{"checksum":"\#(bytes.base64EncodedString())","isTrashed":\#(trashed)\#(video)}"#
  }

  @Test func onlyAPhotoWithTheseBytesThatIsNotInTheTrashWillDo() async {
    #expect(await refusal(duplicate, ["x": asset(photo)]) == nil)
    #expect(await refusal(#"{"id":"0","action":"accept"}"#) == .notOnServer)
    #expect(await refusal(#"{"id":"0","action":"reject","reason":"unsupported-format"}"#) == .notOnServer)
    #expect(await refusal(#"{"id":"0","action":"reject","reason":"duplicate","assetId":"x","isTrashed":true}"#, ["x": asset(photo)]) == .notOnServer)
    #expect(await refusal(duplicate) == .notOnServer, "it cannot be looked at")
    #expect(await refusal(duplicate, ["x": asset(photo, trashed: true)]) == .notOnServer, "trashed since")
    #expect(await refusal(duplicate, ["x": #"{"checksum":"\#(photo.base64EncodedString())"}"#]) == .notOnServer, "it does not say")
    #expect(await refusal(#"{"id":"9","action":"reject","reason":"duplicate","assetId":"x","isTrashed":false}"#, ["x": asset(photo)]) == .notOnServer)
    #expect(await refusal("nonsense") == .notOnServer)
  }

  /// The server calls the checksum of a resolved duplicate one, too, and keeps another file.
  @Test func aResolvedDuplicateIsAnotherPhoto() async {
    #expect(await refusal(duplicate, ["x": asset(Data([9]))]) == .differs)
  }

  /// The app's check asks as whoever is signed in when it is asked; signed out or ended, no server says anything and every copy
  /// stays.
  @Test func theAppsCheckAsksOnlyASignedInServer() async {
    let state = LiveValue<SessionState>(.signedOut)
    let server = Server(answers: ["assets/bulk-upload-check": #"{"results":[\#(duplicate)]}"#, "assets/x": asset(photo)])
    let check = SessionCopyCheck(state) { _ in server }
    let copies = [key: CopyDigest(photo: photo)]
    #expect(await check.refusals(copies) == [key: .notOnServer] && server.asked.value.isEmpty)
    let account = AccountKey(userId: id(1), local: "here")
    state.set(.active(Session(account: account, generation: 1)))
    #expect(await check.refusals(copies).isEmpty && server.asked.value == ["assets/bulk-upload-check", "assets/x"])
    state.set(.expired(account))
    #expect(await check.refusals(copies) == [key: .notOnServer] && server.asked.value.count == 2)
  }

  @Test func aLivePhotoNeedsItsVideoToo() async {
    #expect(await refusal(duplicate, ["x": asset(photo, video: "y"), "y": asset(video)], live: true) == nil)
    #expect(await refusal(duplicate, ["x": asset(photo)], live: true) == .incomplete)
    #expect(await refusal(duplicate, ["x": asset(photo, video: "y"), "y": asset(Data([9]))], live: true) == .incomplete)
    #expect(await refusal(duplicate, ["x": asset(photo, video: "y")], live: true) == .incomplete)
    #expect(await refusal(duplicate, ["x": asset(photo, video: "y"), "y": asset(video, trashed: true)], live: true) == .incomplete)
  }
}
