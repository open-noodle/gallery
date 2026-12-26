import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
import UIMotion
@testable import FeatureCreate
@testable import UIEditing

private final class Lane: Memories {
  let isOn = LiveValue(true)
  let lane = LiveValue<[Memory]?>(nil)
  func refresh() {}
  func page(saved _: Bool, after _: MemoryCursor?) async throws -> MemoryPage { MemoryPage([]) }
  func synced(saved _: Bool) async -> [Memory] { [] }
  func one(_: RemoteId) async -> Memory? { nil }
  func space(of _: MemoryPhoto) async -> RemoteId? { nil }
}

/// Answers each sentence as it is told to; one that is held waits for `release`.
private final class Server: DescribeServer {
  let asked = Mutex<[String]>([])
  let answers = Mutex<[String: Result<Described, AppError>]>([:])
  let held = Mutex<[String: CheckedContinuation<Void, Never>]>([:])
  let holds = Mutex<Set<String>>([])

  func describe(_ text: String, language: String?, look: String?) async throws -> Described {
    asked.withLock { $0.append("\(text) \(language ?? "-")" + (look.map { " look:\($0)" } ?? "")) }
    if holds.withLock({ $0.contains(text) }) { await withCheckedContinuation { waiting in held.withLock { $0[text] = waiting } } }
    return try answers.withLock { $0[look.map { "\(text)|\($0)" } ?? text] ?? .failure(.gone) }.get()
  }

  func release(_ text: String) { held.withLock { $0.removeValue(forKey: text) }?.resume() }
}

@MainActor private func until(_ done: () -> Bool) async { for _ in 0..<3_000 where !done() { try? await Task.sleep(for: .milliseconds(1)) } }

private func photos(_ numbers: ClosedRange<Int>) -> [CreatePhoto] { numbers.map { CreatePhoto(id: remote($0), width: 400, height: 300) } }

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct CreateModelTests {
  private let server = Server(), lane = Lane()

  private func ports(
    picture: @escaping CreatePorts.Picture = { _, _ in FeatureCreateTests.picture(40, 30, 0x808080) },
    save: @escaping @Sendable (Data, String) async throws -> CollageOutcome = { _, _ in .uploaded }, pick: CreatePorts.PickWords? = nil
  ) -> CreatePorts {
    var ports = CreatePorts(
      describe: server, memories: lane, picture: picture, save: save, strings: StringCatalog.shared.strings(.english), title: { _ in "A day" })
    ports.pick = pick
    return ports
  }

  @Test func aSentenceBecomesACollage() async throws {
    let model = CreateModel(ports())
    await model.find()
    #expect(server.asked.withLock { $0 }.isEmpty, "nothing was typed")
    server.answers.withLock { $0["Iceland"] = .success(Described(title: "Iceland", parts: [], photos: photos(1...9))) }
    model.text = "Iceland"
    await model.find()
    #expect(server.asked.withLock { $0 } == ["Iceland en"])
    let start = try #require(model.collage)
    #expect(start.title == "Iceland" && start.photos.count == 9 && start.count == 4)
    #expect(CollageModel(model.ports, start)?.maker.chosen.count == 4)
    server.answers.withLock { $0["one"] = .success(Described(title: "One", parts: [], photos: photos(1...1))) }
    model.text = "one"
    await model.find()
    #expect(model.found != nil && model.collage == nil, "one photo is no collage")
  }

  @Test func theDevicesModelPicksTheWordsThatCanBeSeen() async {
    let text = "that time in Iceland when it snowed the whole time", left = "time when it snowed the whole time"
    let part = Described.Part(kind: .search, text: left, label: left)
    server.answers.withLock {
      $0[text] = .success(Described(title: "all of it", parts: [part], photos: photos(1...3)))
      $0["\(text)|snowed"] = .success(Described(title: "Iceland, snowed", parts: [], photos: photos(4...9)))
    }
    let given = Mutex<[String]>([])
    let model = CreateModel(ports(pick: { words, language in
      given.withLock { $0.append("\(words) \(language)") }
      return "Snowed, mountains"
    }))
    model.text = text
    await model.find()
    #expect(given.withLock { $0 } == ["\(left) en"], "only what the server could not place")
    #expect(server.asked.withLock { $0 } == ["\(text) en", "\(text) en look:snowed"], "and nothing that was not typed")
    #expect(model.found?.title == "Iceland, snowed")
  }

  @Test(arguments: [nil, "", "mountains", "time when it snowed the whole time", "snowed"])
  func withoutHelpFromTheModelTheServersAnswerStands(_ said: String?) async {
    let left = "time when it snowed the whole time", part = Described.Part(kind: .search, text: left, label: left)
    let answer = Described(title: "all of it", parts: [part], photos: photos(1...3))
    // With "snowed" the server finds a single photo: too few for a collage.
    server.answers.withLock { ($0[left], $0["\(left)|snowed"]) = (.success(answer), .success(Described(title: "one", parts: [], photos: photos(1...1)))) }
    let model = CreateModel(ports(pick: { _, _ in said }))
    model.text = left
    await model.find()
    #expect(model.found == answer && model.problem == nil)
  }

  @Test func theModelIsNotAskedAboutFewWordsOrUnusedOnes() async {
    server.answers.withLock {
      $0["red car"] = .success(Described(title: "", parts: [.init(kind: .search, text: "red car", label: "red car")], photos: photos(1...3)))
      $0["the red car we had"] = .success(
        Described(title: "", parts: [.init(kind: .search, text: "the red car we had", label: "x", isUsed: false)], photos: photos(1...3)))
    }
    let asked = Mutex(0)
    let model = CreateModel(ports(pick: { _, _ in asked.withLock { $0 += 1 }; return "red" }))
    for text in ["red car", "the red car we had"] {
      model.text = text
      await model.find()
    }
    #expect(asked.withLock { $0 } == 0)
  }

  @Test func aModelThatTakesTooLongIsNotWaitedFor() async {
    let late = await PhoneModel.first(within: .milliseconds(20)) { try await Task.sleep(for: .seconds(30)); return "late" }
    let failed = await PhoneModel.first(within: .seconds(30)) { () async throws -> String in throw AppError.offline }
    let answered = await PhoneModel.first(within: .seconds(30)) { "snow" }
    #expect(late == nil && failed == nil && answered == "snow")
  }

  @Test func aNameOfSeveralPeopleIsAskedAbout() async {
    let unclear = Described.Part(kind: .person, text: "Ben", label: "Ben", isUsed: false, options: ["Ben Meyer", "Ben Roth"])
    server.answers.withLock {
      $0["Ben at the beach"] = .success(Described(title: "", parts: [unclear], photos: []))
      $0["Ben Roth at the beach"] = .success(Described(title: "Ben Roth", parts: [], photos: photos(1...3)))
    }
    let model = CreateModel(ports())
    model.text = "Ben at the beach"
    await model.find()
    #expect(model.unclear == [unclear])
    await model.choose("Ben Roth", for: unclear)
    #expect(model.text == "Ben Roth at the beach" && model.unclear.isEmpty && model.found?.photos.count == 3)
  }

  @Test func theLastSentenceCounts() async {
    server.holds.withLock { $0 = ["slow"] }
    server.answers.withLock {
      $0["slow"] = .success(Described(title: "Slow", parts: [], photos: []))
      $0["fast"] = .success(Described(title: "Fast", parts: [], photos: []))
    }
    let model = CreateModel(ports())
    model.text = "slow"
    let first = Task { await model.find() }
    await until { server.held.withLock { !$0.isEmpty } }
    model.text = "fast"
    await model.find()
    server.release("slow")
    await first.value
    #expect(model.found?.title == "Fast" && !model.isFinding)
  }

  @Test(arguments: [(AppError.unsupported, S.actions_reason_unsupported), (.offline, S.backup_say_away), (.forbidden, S.failed_to_load_assets)])
  func whyThereAreNoPhotosIsSaid(_ error: AppError, _ words: StringKey) async {
    server.answers.withLock { $0["x"] = .failure(error) }
    let model = CreateModel(ports())
    model.text = "x"
    await model.find()
    #expect(model.problem == words && model.found == nil && !model.isFinding)
  }

  @Test func todaysMemoriesWithTwoPhotosAreMoments() async throws {
    func photo(_ number: Int, _ kind: PhotoKind = .image, locked: Bool = false) throws -> MemoryPhoto {
      let ref = try #require(AssetRef(row: RowKey(server: remote(number)), remote: remote(number)))
      return MemoryPhoto(PhotoFacts(ref: ref, kind: kind, width: 400, height: 300, isLocked: locked))
    }
    func memory(_ number: Int, _ photos: [MemoryPhoto]) throws -> Memory {
      try #require(Memory(id: remote(number), kind: MemoryKind(named: "on_this_day"), data: Data("{}".utf8), isSaved: false, memoryAt: 0, photos: photos))
    }
    let model = CreateModel(ports())
    let running = Task { await model.run() }
    lane.lane.set([
      try memory(100, [photo(1), photo(2, .video), photo(3)]), try memory(101, [photo(4), photo(5, .video)]),
      try memory(102, [photo(6), photo(7, locked: true)]),
    ])
    await until { !model.moments.isEmpty }
    #expect(model.moments.map(\.id) == [remote(100)])
    #expect(model.moments[0].photos.map(\.id) == [remote(1), remote(3)] && model.moments[0].title == "A day")
    lane.lane.set(nil)
    await until { model.moments.isEmpty }
    #expect(model.moments.isEmpty, "nothing of another account's stays")
    running.cancel()
  }

  // MARK: The collage

  @Test func aLookOrADrawingIsAnotherCollageToSave() async throws {
    let saved = Mutex<[Data]>([])
    let ports = ports(save: { data, _ in
      saved.withLock { $0.append(data) }
      return .uploaded
    })
    let model = try #require(CollageModel(ports, CollageStart(photos(1...3))))
    await model.save()
    #expect(model.saving == .done(.uploaded))
    model.change { $0.select(0) }
    model.open(.looks)
    #expect(model.saving == .done(.uploaded), "looking around changes nothing")
    model.change { $0.setLook(CollageMaker.LookChoice(.noir)) }
    #expect(model.saving == .none)
    await model.save()
    #expect(model.saving == .done(.uploaded))
    // Drawing goes over the photos: none stays selected.
    model.open(.markup)
    #expect(model.maker.selected == nil && model.saving == .done(.uploaded))
    model.drawing.add(.text)
    #expect(model.drawing.draft.selected?.text == "Your text" && model.saving == .none)
    model.drawing.draft.setText(" ")
    #expect(model.saving == .done(.uploaded), "a text nobody can see")
    model.drawing.add(sticker: "🐶")
    #expect(model.saving == .none && model.drawing.draft.marks.count == 1)
    await model.save()
    #expect(model.saving == .done(.uploaded))
    model.drawing.draft.undo()
    #expect(model.saving == .none)
    let sizes = saved.withLock { $0 }
    #expect(sizes.count == 3 && Set(sizes).count == 3)
  }

  @Test func whatIsAddedGoesToTheMiddleOfThePageAndIsRemembered() async throws {
    var memory = StickerMemory(), felt = 0
    var ports = ports()
    ports.markup.stickers = { memory }
    ports.markup.keepStickers = { memory = $0 }
    ports.feel = { _ in felt += 1 }
    let model = try #require(CollageModel(ports, CollageStart(photos(1...2))))
    #expect(!model.drawing.added.contains(.magnifier), "it shows the pixels of one photo")
    model.open(.markup)
    model.drawing.add(sticker: "👍🏽")
    let mark = try #require(model.drawing.draft.selected)
    #expect(mark.points == [0.5, 0.5] && mark.isSticker && memory.recent == ["👍🏽"] && felt == 1)
    // It keeps its place in parts of the page when that gets another shape.
    model.change { $0.design.ratio = 1 }
    #expect(model.drawing.draft.marks == [mark])
  }

  @Test func theLooksAreShownOnTheSelectedPhoto() async throws {
    let ports = ports(picture: { photo, _ in FeatureCreateTests.picture(400, 300, photo.id == remote(1) ? 0xC02020 : 0x2040C0) })
    let model = try #require(CollageModel(ports, CollageStart(photos(1...2))))
    #expect(await model.lookPictures().isEmpty, "nothing is here yet")
    await model.load()
    func red(_ picture: CGImage?) throws -> Int {
      let image = try #require(picture), data = try #require(image.dataProvider?.data) as Data
      #expect(image.width == image.height)
      return Int(data[image.bytesPerRow * 50 + 200])
    }
    let of = try #require(model.maker.chosen.firstIndex(of: remote(1)))
    model.change { $0.select(of) }
    let one = await model.lookPictures()
    model.change { $0.select(1 - of) }
    let other = await model.lookPictures()
    #expect(one.count == Look.allCases.count + 1)
    #expect(try red(one[nil]) > 150 && red(other[nil]) < 80)
    #expect(try red(one[.mono]) < 130)
  }

  @Test func savesItUnderItsTimeAndOnceUntilItChanges() async throws {
    let names = Shared<[String]>([])
    let ports = ports(save: { data, name in
      names.change { $0.append(name) }
      #expect(data.starts(with: [0xFF, 0xD8]))
      return names.value.count == 1 ? .uploaded : .waiting
    })
    let noon: @Sendable () -> Date = { Date(timeIntervalSince1970: 1_766_577_845) }
    let model = try #require(CollageModel(ports, CollageStart(photos(1...4)), now: noon))
    await model.save()
    #expect(model.saving == .done(.uploaded))
    model.change { $0.select(0) }
    #expect(model.saving == .done(.uploaded), "selecting a frame changes nothing of it")
    model.change { $0.design.title = "Iceland" }
    #expect(model.saving == .none)
    await model.save()
    #expect(model.saving == .done(.waiting) && names.value.count == 2)
    #expect(CollageModel.fileName(Date(timeIntervalSince1970: 1_766_577_845), in: TimeZone(identifier: "UTC")!) == "collage-2025-12-24-120405.jpg")
  }

  @Test func aLargePictureThatCannotBeHadIsReplacedAndNoPictureAtAllFails() async throws {
    let asked = Shared<[CreatePictureSize]>([])
    let small = ports(picture: { _, size in
      asked.change { $0.append(size) }
      if case .saved = size { throw AppError.gone }
      return FeatureCreateTests.picture(40, 30, 0x808080)
    })
    let model = try #require(CollageModel(small, CollageStart(photos(1...2))))
    await model.save()
    #expect(model.saving == .done(.uploaded) && asked.value.filter { $0 == .page }.count == 2)
    let offline = ports(picture: { _, _ in throw AppError.offline }), full = ports(save: { _, _ in throw AppError.quota })
    let none = try #require(CollageModel(offline, CollageStart(photos(1...2))))
    await none.save()
    #expect(none.saving == .failed)
    let refused = try #require(CollageModel(full, CollageStart(photos(1...2))))
    await refused.save()
    #expect(refused.saving == .failed)
  }

  @Test func loadsThePicturesOfThePageAndAsksAgainForOneThatFailed() async throws {
    let asked = Shared<[RemoteId]>([]), isBroken = Shared(true)
    let ports = ports(picture: { photo, _ in
      asked.change { $0.append(photo.id) }
      if isBroken.value, photo.id == remote(1) { throw AppError.offline }
      return FeatureCreateTests.picture(40, 30, 0x808080)
    })
    let model = try #require(CollageModel(ports, CollageStart(photos(1...8), count: 4)))
    await model.load()
    #expect(Set(asked.value) == Set((1...4).map(remote)) && model.pictures.count == 3)
    isBroken.change { $0 = false }
    await model.load()
    #expect(asked.value.count == 5 && model.pictures.count == 4)
    #expect(CollageModel(ports, CollageStart(photos(1...1))) == nil)
  }
}
