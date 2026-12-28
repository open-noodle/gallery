import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureCreate

/// A server that answers as it is told to.
private final class Rules: CreationServer {
  func photo(of _: Data) async throws -> RemoteId? { nil }
  let list = Shared<[CreationRule]>([])
  let said = Shared<[String]>([])
  let refuses = Shared<AppError?>(nil)
  let photos = Shared(2)

  private func say(_ text: String) throws {
    said.change { $0.append(text) }
    if let error = refuses.value { throw error }
  }

  func creations() async throws -> [Creation] { [] }
  func saved(_: RemoteId, as _: RemoteId?) async throws {}
  func dismiss(_: RemoteId) async throws {}
  func rules() async throws -> [CreationRule] {
    try say("rules")
    return list.value
  }
  func preview(_ recipe: CreationRule.Recipe) async throws -> Creation.Picture {
    try say("preview \(recipe.when.rawValue) \(recipe.words ?? "-") \(recipe.person == nil ? "-" : "person") \(recipe.make.rawValue) \(recipe.look.rawValue)")
    return .init(make: recipe.make, look: recipe.look, photos: (0..<photos.value).map { .init(id: remote(100 + $0), year: 2026) })
  }
  func add(name: String, _ recipe: CreationRule.Recipe, _ often: Creation.Often) async throws -> CreationRule {
    try say("add \(name)")
    return CreationRule(id: remote(9), name: name, recipe: recipe, often: often)
  }
  func change(_ rule: CreationRule) async throws -> CreationRule {
    try say("change \(rule.name)")
    return rule
  }
  func turn(_ rule: RemoteId, on isOn: Bool) async throws -> CreationRule {
    try say("turn \(isOn)")
    return list.value.first { $0.id == rule }.map { var rule = $0; rule.isOn = isOn; return rule }!
  }
  func delete(_: RemoteId) async throws { try say("delete") }
}

/// The same cases as the Android app's `RulesModelTest`.
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct RulesModelTests {
  private let server = Rules()
  private let fixed = CreationRule(id: remote(1), fixedKey: "golden_hour", recipe: .init(when: .words, words: "sunset", make: .styled, look: .golden))
  private let own = CreationRule(id: remote(2), name: "Garden", recipe: .init(when: .words, words: "Flowers", look: .candy), often: .month)

  private var ports: CreationPorts {
    CreationPorts(
      server: server, picture: { _, _ in FeatureCreateTests.picture(40, 30, 0x808080) }, save: { _, _ in .waiting }, stack: { _, _ in },
      saved: SavedCreations(FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)),
      strings: StringCatalog.shared.strings(.english))
  }

  private func rules() async -> RulesModel {
    let list = [fixed, own]
    server.list.change { $0 = list }
    let model = RulesModel(ports)
    #expect(model.rules == nil)
    await model.load()
    return model
  }

  @Test func theUsersOwnAreApartFromTheOnesEverybodyHas() async {
    let model = await rules()
    #expect(model.fixed == [fixed] && model.own == [own] && model.problem == nil)
  }

  @Test func aSwitchThatTheServerDidNotTakeGoesBack() async {
    let model = await rules()
    await model.turn(fixed, on: false)
    #expect(model.fixed.map(\.isOn) == [false])
    server.refuses.change { $0 = .offline }
    await model.turn(model.fixed[0], on: true)
    #expect(model.fixed.map(\.isOn) == [false] && model.problem == S.backup_say_away)
  }

  @Test func deletedElsewhereIsDeleted() async {
    let model = await rules()
    server.refuses.change { $0 = .offline }
    await model.delete(own)
    #expect(model.own == [own] && model.problem == S.backup_say_away)
    server.refuses.change { $0 = .forbidden }
    await model.delete(own)
    #expect(model.own == [own] && model.problem == S.errors_something_went_wrong)
    server.refuses.change { $0 = .gone }
    await model.delete(own)
    #expect(model.own.isEmpty && model.fixed == [fixed] && model.problem == nil)
  }

  @Test func aNewRuleComesFirstAndAChangedOneKeepsItsPlace() async {
    let model = await rules()
    var changed = own
    changed.name = "Roses"
    model.put(changed)
    model.put(CreationRule(id: remote(3), name: "New", recipe: .init(when: .trip)))
    #expect(model.own.map(\.name) == ["New", "Roses"])
  }

  private func editor(_ rule: CreationRule? = nil) -> RuleEditor { RuleEditor(ports, rule, pause: .zero) }

  @Test func aRuleSaysWhatItNeedsBeforeItIsLookedUpOrSaved() async {
    let editor = editor()
    #expect(editor.isNew && editor.canSave && editor.preview == .looking)
    editor.recipe.wait(for: .person)
    #expect(!editor.canSave && editor.wanted == nil && editor.preview == .none)
    await editor.look()
    #expect(await editor.save("When") == nil && server.said.value.isEmpty)
    editor.choose(remote(5), name: "Ada")
    await editor.look()
    #expect(server.said.value == ["preview person - person collage none"] && editor.canSave)
    // Another kind forgets nothing, but asks only for what it needs.
    editor.recipe.words = "  Snow "
    editor.recipe.wait(for: .words)
    await editor.look()
    #expect(server.said.value.last == "preview words Snow - collage none")
  }

  @Test func anotherLookIsDrawnFromTheSamePhotos() async {
    let editor = editor()
    await editor.look()
    editor.recipe.look = .noir
    await editor.look()
    #expect(server.said.value.count == 1)
    guard case let .found(picture) = editor.preview else { return #expect(Bool(false), "\(editor.preview)") }
    #expect(picture.look == .noir && picture.photos.count == 2)
    #expect(await editor.draw(picture, width: 300)?.first.width == 300)
    editor.recipe.make = .strip
    #expect(editor.preview == .looking)
  }

  @Test func aFilmHasNoLook() async {
    let editor = editor()
    editor.recipe.look = .noir
    editor.recipe.make = .film
    await editor.look()
    #expect(!editor.hasLook && server.said.value == ["preview pet - - film none"])
    guard case let .found(picture) = editor.preview else { return #expect(Bool(false), "\(editor.preview)") }
    #expect(picture.make == .film && picture.look == .none)
    #expect(await editor.save("Pets")?.recipe == .init(when: .pet, make: .film, look: .none))
    // Chosen before, and still there for something else.
    editor.recipe.make = .collage
    #expect(editor.hasLook && editor.recipe.look == .noir)
  }

  @Test func onlyWhatTheServerMakesIsOffered() async {
    let model = await rules()
    #expect(model.makes == [.styled], "of what everybody has, not of the user's own")
    let older = RuleEditor(ports, makes: [.collage, .strip, .styled, .thenAndNow])
    #expect(older.makes == [.collage, .strip, .styled])
    #expect(editor().makes == [.collage, .strip, .styled, .film])
    // What a rule makes already stays.
    #expect(RuleEditor(ports, CreationRule(id: remote(3), recipe: .init(when: .pet, make: .film)), makes: [.collage]).makes == [.collage, .film])
  }

  @Test func whatIsNotFoundIsSaidAndWhatFailedIsAskedAgain() async {
    let editor = editor()
    server.refuses.change { $0 = .offline }
    await editor.look()
    #expect(editor.preview == .none)
    server.refuses.change { $0 = nil }
    server.photos.change { $0 = 0 }
    await editor.look()
    #expect(editor.preview == .nothing && server.said.value.count == 2)
  }

  @Test func typingIsLookedUpWhenItPauses() async {
    let editor = RuleEditor(ports, own, pause: .seconds(60))
    let look = Task { await editor.look() }
    await Task.yield()
    look.cancel()
    await look.value
    #expect(server.said.value.isEmpty && editor.preview == .looking)
  }

  @Test func aRuleWithoutANameIsCalledWhatItWaitsFor() {
    let editor = editor()
    #expect(editor.finalName("Pets") == "Pets")
    editor.choose(remote(5), name: "Ada")
    editor.recipe.wait(for: .person)
    #expect(editor.finalName("Person") == "Ada")
    editor.recipe.wait(for: .words)
    editor.recipe.words = " Flowers "
    #expect(editor.finalName("Words") == "Flowers")
    editor.name = " Garden "
    #expect(editor.finalName("Words") == "Garden")
    editor.name = String(repeating: "a", count: 80)
    #expect(editor.finalName("Words").count == 60)
  }

  @Test func savesANewRuleAndAChangedOne() async {
    let new = editor()
    new.often = .day
    #expect(await new.save("Pets") == CreationRule(id: remote(9), name: "Pets", recipe: .init(when: .pet), often: .day))
    let changed = editor(own)
    #expect(!changed.isNew && changed.name == "Garden" && changed.often == .month)
    changed.name = ""
    #expect(await changed.save("Words")?.name == "Flowers")
    server.refuses.change { $0 = .offline }
    #expect(await changed.save("Words") == nil)
    #expect(changed.problem == S.backup_say_away && changed.canSave)
    #expect(server.said.value == ["add Pets", "change Flowers", "change Flowers"])
  }

  @Test func theWords() {
    let words = CreationWords(StringCatalog.shared.strings(.english))
    #expect(words.name(fixed) == "Golden hour" && words.name(own) == "Garden")
    #expect(words.name(CreationRule(id: remote(4), fixedKey: "of_later", recipe: .init(when: .burst))) == "A burst of similar photos")
    #expect(words.line(fixed) == "A sunset in your new photos · Photo with a look · Golden · At most once a week")
    #expect(words.line(own) == "Flowers · Collage · Candy · At most once a month")
    let trip = CreationRule(id: remote(5), fixedKey: "trip_collage", recipe: .init(when: .trip))
    #expect(words.line(trip) == "A trip that just ended · Collage · At most once a week")
    #expect(words.name(CreationRule(id: remote(6), fixedKey: "trip_film", recipe: .init(when: .trip, make: .film))) == "Trip films")
    func creation(_ rule: CreationRule?, _ make: Creation.Make, _ look: CreationLook, place: String? = nil) -> Creation {
      Creation(id: remote(8), rule: rule, when: .trip, picture: .init(make: make, look: look, photos: [], place: place))
    }
    #expect(words.title(creation(fixed, .styled, .golden).picture) == "Golden" && words.title(creation(own, .collage, .candy).picture) == "Collage")
    #expect(words.reason(creation(own, .collage, .none)) == "Your rule “Garden”")
    #expect(words.reason(creation(fixed, .styled, .golden)) == "A sunset in your new photos")
    #expect(words.reason(creation(trip, .collage, .none, place: "Porto")) == "A trip that just ended · Porto")
    #expect(words.reason(creation(nil, .collage, .none)) == "A trip that just ended")
  }

  @Test func everyRuleReadsInEveryLanguage() {
    for tag in ["de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant"] {
      let words = CreationWords(StringCatalog.shared.strings(AppLocale(tag)))
      for when in Creation.When.allCases {
        for make in Creation.Make.allCases {
          let line = words.line(CreationRule(id: remote(1), recipe: .init(when: when, make: make, look: .film)))
          #expect(line.split(separator: " · ").count == 4 && !line.contains("creation_"), "\(tag) \(line)")
        }
      }
    }
  }
}
