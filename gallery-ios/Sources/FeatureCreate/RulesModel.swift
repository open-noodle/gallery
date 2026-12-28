import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// The rules everybody has, and the user's own.
@MainActor @Observable
public final class RulesModel {
  /// Nil until the server answered once.
  public private(set) var rules: [CreationRule]?
  public private(set) var problem: StringKey?
  @ObservationIgnored let ports: CreationPorts

  public init(_ ports: CreationPorts) { self.ports = ports }

  public var own: [CreationRule] { (rules ?? []).filter { $0.fixedKey == nil } }
  public var fixed: [CreationRule] { (rules ?? []).filter { $0.fixedKey != nil } }

  /// What this server can make: every kind has a rule that everybody has.
  public var makes: Set<Creation.Make> { Set(fixed.map(\.recipe.make)) }

  public func load() async {
    await attempt { self.rules = try await self.ports.server.rules() }
  }

  /// The switch moves at once, and back when the server did not take it.
  public func turn(_ rule: CreationRule, on isOn: Bool) async {
    var turned = rule
    turned.isOn = isOn
    put(turned)
    if await !attempt({ self.put(try await self.ports.server.turn(rule.id, on: isOn)) }) { put(rule) }
  }

  public func delete(_ rule: CreationRule) async {
    await attempt {
      // Deleted elsewhere is deleted.
      do { try await self.ports.server.delete(rule.id) } catch AppError.gone {}
      self.rules?.removeAll { $0.id == rule.id }
    }
  }

  /// One that was changed takes its place; a new one comes first.
  public func put(_ rule: CreationRule) {
    if let at = rules?.firstIndex(where: { $0.id == rule.id }) { rules?[at] = rule } else { rules = [rule] + (rules ?? []) }
  }

  @discardableResult
  private func attempt(_ work: () async throws -> Void) async -> Bool {
    do {
      try await work()
      problem = nil
      return true
    } catch is CancellationError {
      return false
    } catch {
      problem = CreateModel.words(error, or: S.errors_something_went_wrong)
      return false
    }
  }
}

/// One rule while it is written, with what it would make now.
@MainActor @Observable
public final class RuleEditor {
  public enum Preview: Hashable, Sendable {
    /// The rule does not say yet what it needs, or the server cannot be had.
    case none
    case looking
    /// Nothing from the last year fits.
    case nothing
    case found(Creation.Picture)
  }

  public var name: String
  public var recipe: CreationRule.Recipe
  public var often: Creation.Often
  /// Of the chosen person, for the rule's own name.
  public private(set) var personName: String?
  public private(set) var isSaving = false
  public private(set) var problem: StringKey?
  /// What was found, by the recipe it was found for: changing the look asks for nothing again.
  private var found: (recipe: CreationRule.Recipe, picture: Creation.Picture?)?
  @ObservationIgnored private let ports: CreationPorts
  @ObservationIgnored private let rule: CreationRule?
  @ObservationIgnored private let pause: Duration
  @ObservationIgnored private let known: Set<Creation.Make>

  /// `makes` is what the server can make.
  public init(
    _ ports: CreationPorts, _ rule: CreationRule? = nil, makes: Set<Creation.Make> = Set(Creation.Make.allCases), pause: Duration = .milliseconds(600)
  ) {
    (self.ports, self.rule, self.pause) = (ports, rule, pause)
    known = makes.union(rule.map { [$0.recipe.make] } ?? [])
    (name, recipe, often) = (rule?.name ?? "", rule?.recipe ?? .init(when: .pet), rule?.often ?? .week)
  }

  public var isNew: Bool { rule == nil }
  /// What can be made of the photos it waits for.
  public var makes: [Creation.Make] { Creation.Make.of(recipe.when).filter(known.contains) }
  /// A film shows its photos as they are.
  public var hasLook: Bool { recipe.make != .film }
  private var drawnLook: CreationLook { hasLook ? recipe.look : .none }
  public var canSave: Bool { recipe.isComplete && !isSaving }

  public func choose(_ person: RemoteId, name: String?) {
    recipe.person = person
    personName = Self.trimmed(name)
  }

  /// What has to be looked up. The look changes only the drawing. Nil while something is missing.
  public var wanted: CreationRule.Recipe? {
    guard recipe.isComplete else { return nil }
    return .init(
      when: recipe.when, person: recipe.when == .person ? recipe.person : nil, words: recipe.when == .words ? Self.trimmed(recipe.words) : nil,
      make: recipe.make)
  }

  public var preview: Preview {
    guard let wanted else { return .none }
    guard let found, found.recipe == wanted else { return .looking }
    guard var picture = found.picture else { return .none }
    guard !picture.photos.isEmpty else { return .nothing }
    picture.look = drawnLook
    return .found(picture)
  }

  /// Looks up `wanted`. Start it again whenever that changed: words are looked up once the typing pauses, not letter by letter.
  public func look() async {
    guard let asked = wanted, found?.recipe != asked || found?.picture == nil else { return }
    if asked.when == .words {
      do { try await Task.sleep(for: pause) } catch { return }
    }
    let picture = try? await ports.server.preview(asked)
    if !Task.isCancelled { found = (asked, picture) }
  }

  public func draw(_ picture: Creation.Picture, width: Double = 900) async -> DrawnCreation? { try? await ports.image(picture, width: width) }

  /// Left empty, a rule is called what it waits for; `when` is the words for that.
  public func finalName(_ when: String) -> String {
    let waitsFor: String? =
      switch recipe.when {
      case .words: Self.trimmed(recipe.words)
      case .person: personName
      default: nil
      }
    return String((Self.trimmed(name) ?? waitsFor ?? when).prefix(CreationRule.longestName))
  }

  /// Nil when it could not be saved; the page stays open then.
  public func save(_ when: String) async -> CreationRule? {
    guard canSave else { return nil }
    isSaving = true
    defer { isSaving = false }
    do {
      let name = finalName(when), saved: CreationRule
      var recipe = recipe
      recipe.look = drawnLook
      if var rule {
        (rule.name, rule.recipe, rule.often) = (name, recipe, often)
        saved = try await ports.server.change(rule)
      } else {
        saved = try await ports.server.add(name: name, recipe, often)
      }
      problem = nil
      return saved
    } catch {
      if !(error is CancellationError) { problem = CreateModel.words(error, or: S.errors_something_went_wrong) }
      return nil
    }
  }

  private static func trimmed(_ text: String?) -> String? {
    let text = (text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
    return text.isEmpty ? nil : text
  }
}
