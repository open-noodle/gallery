import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureCreate

private final class Creations: CreationServer {
  let list = Shared<Result<[Creation], AppError>>(.success([]))
  let said = Shared<[String]>([])
  let refuses = Shared<AppError?>(nil)

  private func say(_ text: String) throws {
    if let error = refuses.value { throw error }
    said.change { $0.append(text) }
  }

  func creations() async throws -> [Creation] { try list.value.get() }
  func saved(_ creation: RemoteId, as photo: RemoteId) async throws { try say("saved \(short(creation)) as \(short(photo))") }
  func dismiss(_ creation: RemoteId) async throws { try say("dismiss \(short(creation))") }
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

private func short(_ id: RemoteId) -> String { String(Int(id.description.suffix(12)) ?? -1) }

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct CreationsModelTests {
  private let server = Creations(), files = Shared<[String]>([]), stacked = Shared<[String]>([])

  private func creation(_ n: Int, photos: Int = 1, rule: Int? = nil) -> Creation {
    let list = (0..<photos).map { Creation.Photo(id: remote(100 + $0), year: 2026) }
    return Creation(
      id: remote(n), rule: rule.map { CreationRule(id: remote($0), recipe: .init(when: .trip)) }, when: .trip,
      picture: .init(make: photos == 1 ? .styled : .collage, look: .film, photos: list))
  }

  private func model(
    _ creations: [Creation], outcome: CreationOutcome = .uploaded(remote(50)), isLargeGone: Bool = false, cannotSave: Bool = false,
    cannotStack: Bool = false
  ) async -> CreationsModel {
    server.list.change { $0 = .success(creations) }
    let files = files, stacked = stacked
    let ports = CreationPorts(
      server: server,
      picture: { _, size in
        if isLargeGone, case .saved = size { throw AppError.gone }
        return FeatureCreateTests.picture(40, 30, 0x808080)
      },
      save: { data, name in
        if cannotSave { throw AppError.offline }
        files.change { $0.append("\(name) \(data.isEmpty ? "empty" : "full")") }
        return outcome
      },
      stack: { original, copy in
        if cannotStack { throw AppError.forbidden }
        stacked.change { $0.append("\(short(original)) over \(short(copy))") }
      })
    let model = CreationsModel(ports, now: { Date(timeIntervalSince1970: 1_766_577_600) })
    await model.load()
    return model
  }

  @Test func aSinglePhotoIsSavedAndStackedWithItsOriginal() async {
    let model = await model([creation(1)])
    #expect(model.isLoaded && model.items.map(\.state) == [.open])
    await model.save(remote(1))
    #expect(model.items.map(\.state) == [.saved(.uploaded(remote(50)), isStacked: true)])
    #expect(server.said.value == ["saved 1 as 50"] && stacked.value == ["100 over 50"])
    #expect(files.value.count == 1 && files.value[0].hasPrefix("creation-2025-12-24-") && files.value[0].hasSuffix(".jpg full"))
    await model.save(remote(1))
    #expect(files.value.count == 1, "it is saved once")
  }

  @Test func aCollageHasNoOriginalToBeStackedWith() async {
    let model = await model([creation(1, photos: 3)])
    await model.save(remote(1))
    #expect(model.items.map(\.state) == [.saved(.uploaded(remote(50)), isStacked: false)] && stacked.value.isEmpty)
  }

  @Test func whatIsSavedStaysSavedWhenTheRestFails() async {
    let model = await model([creation(1)], cannotStack: true)
    await model.save(remote(1))
    #expect(model.items.map(\.state) == [.saved(.uploaded(remote(50)), isStacked: false)])
  }

  @Test func aFileThatWaitsIsNeitherReportedNorStacked() async {
    let model = await model([creation(1)], outcome: .waiting)
    await model.save(remote(1))
    #expect(model.items.map(\.state) == [.saved(.waiting, isStacked: false)] && server.said.value.isEmpty && stacked.value.isEmpty)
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

  @Test func drawsEachOnce() async {
    let model = await model([creation(1)])
    await model.draw(model.items[0].creation, width: 400)
    let image = model.images[remote(1)]
    #expect(image?.width == 400 && image?.height == 300)
    await model.draw(model.items[0].creation, width: 800)
    #expect(model.images[remote(1)]?.width == 400)
  }
}
