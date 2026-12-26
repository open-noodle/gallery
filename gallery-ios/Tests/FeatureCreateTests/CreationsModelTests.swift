import CoreGraphics
import CoreModel
import CryptoKit
import Foundation
import GalleryStrings
import ImageIO
import Testing
@testable import FeatureCreate

private final class Creations: CreationServer {
  let list = Shared<Result<[Creation], AppError>>(.success([]))
  let said = Shared<[String]>([])
  let refuses = Shared<AppError?>(nil)
  let has = Shared<[Data: RemoteId]>([:])

  private func say(_ text: String) throws {
    if let error = refuses.value { throw error }
    said.change { $0.append(text) }
  }

  func creations() async throws -> [Creation] { try list.value.get() }
  func saved(_ creation: RemoteId, as photo: RemoteId?) async throws { try say("saved \(short(creation)) as \(photo.map(short) ?? "-")") }
  func dismiss(_ creation: RemoteId) async throws { try say("dismiss \(short(creation))") }
  func photo(of checksum: Data) async throws -> RemoteId? { has.value[checksum] }
  func rules() async throws -> [CreationRule] { [] }
  func preview(_ recipe: CreationRule.Recipe) async throws -> Creation.Picture { .init(make: recipe.make, look: recipe.look, photos: []) }
  func add(name _: String, _ recipe: CreationRule.Recipe, _: Creation.Often) async throws -> CreationRule { CreationRule(id: remote(9), recipe: recipe) }
  func change(_ rule: CreationRule) async throws -> CreationRule { rule }
  func turn(_ rule: RemoteId, on isOn: Bool) async throws -> CreationRule {
    try say("turn \(short(rule)) \(isOn)")
    return CreationRule(id: rule, recipe: .init(when: .trip), isOn: isOn)
  }
  func delete(_: RemoteId) async throws {}
}

private func sha1(_ data: Data) -> Data { Data(Insecure.SHA1.hash(data: data)) }
private func short(_ id: RemoteId) -> String { String(Int(id.description.suffix(12)) ?? -1) }

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct CreationsModelTests {
  private let server = Creations(), files = Shared<[String]>([]), stacked = Shared<[String]>([])
  /// What was saved while the server was away.
  private let kept = Shared<[Data]>([])
  private let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
  private let begin = Date(timeIntervalSince1970: 1_766_577_600)

  private func creation(_ n: Int, photos: Int = 1, rule: Int? = nil) -> Creation {
    let list = (0..<photos).map { Creation.Photo(id: remote(100 + $0), year: 2026) }
    return Creation(
      id: remote(n), rule: rule.map { CreationRule(id: remote($0), recipe: .init(when: .trip)) }, when: .trip,
      picture: .init(make: photos == 1 ? .styled : .collage, look: .film, photos: list))
  }

  private func model(
    _ creations: [Creation], outcome: CollageOutcome = .uploaded, isLargeGone: Bool = false, cannotSave: Bool = false,
    cannotStack: AppError? = nil, after: TimeInterval = 0
  ) async -> CreationsModel {
    server.list.change { $0 = .success(creations) }
    let files = files, stacked = stacked, kept = kept, server = server, now = begin.addingTimeInterval(after)
    let ports = CreationPorts(
      server: server,
      picture: { _, size in
        if isLargeGone, case .saved = size { throw AppError.gone }
        return FeatureCreateTests.picture(40, 30, 0x808080)
      },
      save: { data, name in
        if cannotSave { throw AppError.offline }
        files.change { $0.append("\(name) \(data.isEmpty ? "empty" : "full")") }
        if outcome == .uploaded { server.has.change { $0[sha1(data)] = remote(50) } } else { kept.change { $0.append(data) } }
        return outcome
      },
      stack: { original, copy in
        if let cannotStack { throw cannotStack }
        stacked.change { $0.append("\(short(original)) over \(short(copy))") }
      }, saved: SavedCreations(folder.appendingPathComponent("saved")), strings: StringCatalog.shared.strings(.english))
    let model = CreationsModel(ports, now: { now })
    await model.load()
    return model
  }

  @Test func aSinglePhotoIsSavedAndStackedWithItsOriginal() async {
    let model = await model([creation(1)])
    #expect(model.isLoaded && model.items.map(\.state) == [.open])
    await model.save(remote(1))
    #expect(model.items.map(\.state) == [.saved(remote(50), isStacked: true)])
    #expect(server.said.value == ["saved 1 as 50"] && stacked.value == ["100 over 50"])
    #expect(files.value.count == 1 && files.value[0].hasPrefix("creation-2025-12-24-") && files.value[0].hasSuffix(".jpg full"))
    await model.save(remote(1))
    #expect(files.value.count == 1, "it is saved once")
  }

  @Test func aFlipbookIsSavedAsAGifThatMoves() async throws {
    let photos = (0..<5).map { Creation.Photo(id: remote(100 + $0), year: 2026) }
    let flipbook = Creation(id: remote(1), rule: nil, when: .burst, picture: .init(make: .flipbook, look: .none, photos: photos))
    let model = await model([flipbook], outcome: .waiting)
    await model.draw(flipbook)
    #expect(model.images[remote(1)]?.frames.count == 5 && model.suggestions.count == 1)
    await model.save(remote(1))
    #expect(model.items.map(\.state) == [.saved(nil, isStacked: false)] && stacked.value.isEmpty)
    #expect(files.value.count == 1 && files.value[0].hasSuffix(".gif full"))
    let data = try #require(kept.value.first), file = try #require(CGImageSourceCreateWithData(data as CFData, nil))
    #expect(CGImageSourceGetCount(file) == 8, "there and back again")
  }

  @Test func aFilmIsMadeInTheFilmMakerAndAnsweredOnceItIsSent() async throws {
    let photos = (0..<9).map { Creation.Photo(id: remote(100 + $0), year: 2026, width: 30, height: 40, seconds: $0 == 3 ? 12 : nil) }
    let film = Creation(id: remote(1), rule: nil, when: .trip, picture: .init(make: .film, look: .none, photos: photos, place: "Oslo"))
    let model = await model([film, creation(2)])
    await model.drawAll()
    #expect(model.suggestions.map(\.title) == ["Film", "Film"], "one is a film, the other a look of that name")
    let start = try #require(model.film(film))
    #expect(start.photos.map(\.id) == photos.map(\.id) && start.title == "Oslo" && start.suggestion == remote(1))
    #expect(start.photos[3].seconds == 12 && start.photos[0].seconds == nil && start.photos[0].size == Collage.Size(30, 40))
    #expect(model.film(creation(2)) == nil)
    await model.save(remote(1))
    #expect(files.value.isEmpty && model.items.map(\.state) == [.open, .open], "there is no picture to save")
    await model.filmed(remote(1))
    await model.filmed(remote(1))
    #expect(model.items.map(\.state) == [.filmed, .open] && server.said.value == ["saved 1 as -"])
    #expect(model.suggestions.map(\.id) == [remote(2)])
    server.list.change { $0 = .success([]) }
    await model.load()
    #expect(model.items.map(\.id) == [remote(1)], "it says what became of it until the page is left")
    model.clearAnswered()
    #expect(model.items.isEmpty)
  }

  @Test func aCollageHasNoOriginalToBeStackedWith() async {
    let model = await model([creation(1, photos: 3)])
    await model.save(remote(1))
    #expect(model.items.map(\.state) == [.saved(remote(50), isStacked: false)] && stacked.value.isEmpty)
  }

  @Test func whatIsSavedStaysSavedWhenTheRestFails() async {
    let model = await model([creation(1)], cannotStack: .forbidden)
    await model.save(remote(1))
    #expect(model.items.map(\.state) == [.saved(remote(50), isStacked: false)])
    _ = await self.model([])
    #expect(server.said.value == ["saved 1 as 50"], "a no is not asked for twice")
  }

  @Test func aFileThatWaitsIsReportedAndStackedOnceItWentUp() async {
    let list = [creation(1), creation(2, photos: 3), creation(3)]
    let first = await model(list, outcome: .waiting)
    await first.save(remote(1))
    await first.save(remote(2))
    #expect(first.items.map(\.state) == [.saved(nil, isStacked: false), .saved(nil, isStacked: false), .open])
    #expect(server.said.value.isEmpty && stacked.value.isEmpty)
    #expect(await model(list).items.map(\.id) == [remote(3)], "it is not suggested again meanwhile")
    let file = kept.value[0], collage = kept.value[1]
    server.has.change { $0 = [sha1(file): remote(60), sha1(collage): remote(61)] }
    _ = await model([])
    #expect(server.said.value == ["saved 1 as 60", "saved 2 as 61"] && stacked.value == ["100 over 60"])
    _ = await model([])
    #expect(server.said.value.count == 2, "it is told once")
  }

  @Test func whatCouldNotBeToldIsToldLater() async {
    let first = await model([creation(1)], cannotStack: .unreachable)
    await first.save(remote(1))
    #expect(first.items.map(\.state) == [.saved(remote(50), isStacked: false)] && stacked.value.isEmpty)
    // It was reported by then, which the server says when it is again.
    server.refuses.change { $0 = .gone }
    _ = await model([])
    #expect(stacked.value == ["100 over 50"])
  }

  @Test func aFileThatNeverWentUpIsForgottenAfterAMonth() async {
    await model([creation(1)], outcome: .waiting).save(remote(1))
    #expect(await model([creation(1)], after: 29 * 86400).items.isEmpty)
    #expect(await model([creation(1)], after: 31 * 86400).items.map(\.state) == [.open])
  }

  @Test func aSmallPictureStandsInForALargeOne() async {
    let model = await model([creation(1)], isLargeGone: true)
    await model.save(remote(1))
    #expect(files.value.count == 1)
  }

  @Test func aFailedSaveCanBeTriedAgain() async {
    let model = await model([creation(1)], cannotSave: true)
    await model.save(remote(1))
    #expect(model.items.map(\.state) == [.failed])
    await model.dismiss(remote(1))
    #expect(model.items.isEmpty && server.said.value == ["dismiss 1"])
  }

  @Test func notForMeAsksAboutTheRule() async {
    let model = await model([creation(1, rule: 7), creation(2)])
    await model.dismiss(remote(1))
    await model.dismiss(remote(2))
    #expect(model.items.map(\.id) == [remote(1)] && model.items[0].state == .dismissed, "one without a rule has nothing to ask")
    #expect(await model.turnOff(remote(1)))
    #expect(model.items.isEmpty && server.said.value == ["dismiss 1", "dismiss 2", "turn 7 false"])
  }

  @Test func whatWasAnsweredElsewhereGoesAway() async {
    let model = await model([creation(1, rule: 7), creation(2, rule: 7)])
    server.refuses.change { $0 = .gone }
    await model.dismiss(remote(1))
    #expect(model.items.map(\.id) == [remote(2)])
    server.refuses.change { $0 = .offline }
    await model.dismiss(remote(2))
    #expect(model.items.map(\.state) == [.failed])
  }

  @Test func newOnesAreAddedAndAnsweredOnesStay() async {
    let model = await model([creation(1)])
    await model.save(remote(1))
    let next = [creation(2)]
    server.list.change { $0 = .success(next) }
    await model.load()
    #expect(model.items.map(\.id) == [remote(1), remote(2)])
    server.list.change { $0 = .failure(.unsupported) }
    await model.load()
    #expect(model.problem == S.actions_reason_unsupported && model.items.count == 2)
  }

  @Test func theAnsweredOnesGoWhenThePageIsLeft() async {
    let model = await model([creation(1), creation(2, rule: 7), creation(3)])
    await model.save(remote(1))
    await model.dismiss(remote(2))
    model.clearAnswered()
    #expect(model.items.map(\.id) == [remote(3)])
    await model.load()
    #expect(model.items.map(\.id) == [remote(3)], "they do not come back")
  }

  @Test func drawsEachOnce() async {
    let model = await model([creation(1)])
    await model.draw(model.items[0].creation, width: 400)
    let image = model.images[remote(1)]?.first
    #expect(image?.width == 400 && image?.height == 300)
    await model.draw(model.items[0].creation, width: 800)
    #expect(model.images[remote(1)]?.first.width == 400)
  }

  @Test func theRowHasWhatIsDrawnAndUnanswered() async {
    let model = await model([creation(1, photos: 2), creation(2)])
    await model.load()
    #expect(model.suggestions.isEmpty, "nothing is drawn yet")
    await model.drawAll()
    #expect(model.suggestions.map(\.id) == [remote(1), remote(2)] && model.suggestions.allSatisfy { !$0.title.isEmpty && !$0.reason.isEmpty })
    await model.save(remote(2))
    #expect(model.suggestions.map(\.id) == [remote(1)] && model.items.count == 2, "the page still says what became of it")
    model.clearAnswered()
    #expect(model.items.map(\.id) == [remote(1)] && model.images.keys.map { $0 } == [remote(1)])
  }

  @Test func whatTheServerNoLongerSuggestsGoes() async {
    let model = await model([creation(1), creation(2), creation(3)])
    await model.load()
    await model.save(remote(2))
    let third = [creation(3)], all = [creation(1), creation(2), creation(3)]
    server.list.change { $0 = .success(third) }
    await model.load()
    #expect(model.items.map(\.id) == [remote(2), remote(3)], "the answered one stays until the page is left")
    server.list.change { $0 = .success(all) }
    await model.load()
    #expect(model.items.map(\.id) == [remote(2), remote(3), remote(1)], "one that is back is shown, an answered one is not suggested again")
  }
}
