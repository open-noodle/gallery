import CoreGraphics
import CoreModel
import Foundation

/// A widget's size, by the system's name of its family. One this build does not know draws as small.
public enum HomeWidgetSize: String, Hashable, Sendable, CaseIterable {
  case small, medium, large, extraLarge

  public init(family: String) {
    switch family {
    case "systemMedium": self = .medium
    case "systemLarge": self = .large
    case "systemExtraLarge": self = .extraLarge
    default: self = .small
    }
  }

  /// Wide enough for a badge and whose a photo is.
  public var isWide: Bool { self != .small }
  public var hasControls: Bool { self == .large || self == .extraLarge }
}

/// What a photo frame says under its photo (`specs/2026-12-15-native-widgets-design.md`, "1. Photo frame").
public enum WidgetCaptionMode: String, Hashable, Sendable, CaseIterable {
  case off, placeAndDate, collectionName

  public static func resolve(_ chosen: WidgetCaptionMode?, showAlbumName: Bool) -> WidgetCaptionMode {
    chosen ?? (showAlbumName ? .collectionName : .off)
  }
}

/// A source's badge, top-left from medium up.
public struct WidgetBadge: Hashable, Sendable {
  public enum Kind: String, Hashable, Sendable { case favorites, album, space, person, memories }
  public var kind: Kind
  public var name: String?
  /// A Space's colour, as the server names it.
  public var color: String?

  public init(kind: Kind, name: String? = nil, color: String? = nil) {
    self.kind = kind
    self.name = name
    self.color = color
  }
}

/// A large photo frame's buttons.
public enum WidgetStep: String, Hashable, Sendable, CaseIterable {
  case previous, next, shuffle
}

extension WidgetState {
  /// Next and previous move one photo; shuffle takes another order from where it is.
  public func stepped(_ step: WidgetStep, seed: UInt64) -> WidgetState {
    var state = self
    switch step {
    case .next: state.offset += 1
    case .previous: state.offset -= 1
    case .shuffle: state.seed = seed
    }
    return state
  }
}

extension ShelfFolder {
  /// What a large frame's button does, in the extension: the state moves, and the system builds the timeline again from it.
  @discardableResult
  public func step(_ key: WidgetStateKey, _ step: WidgetStep, now: Int64, seed: () -> UInt64 = WidgetState.newSeed) throws -> WidgetState {
    let state = widgetState(key, now: now, seed: seed).stepped(step, seed: seed())
    try setWidgetState(state, for: key)
    return state
  }
}

extension WidgetPlanner {
  public static func frame(
    _ source: WidgetSource?, caption: WidgetCaptionMode, size: HomeWidgetSize, shelf contents: ShelfContents, pixels: CGSize, now: Date,
    state: WidgetState
  ) -> WidgetTimelinePlan {
    var plan = random(source, showAlbumName: caption == .collectionName, shelf: contents, pixels: pixels, now: now, state: state)
    guard case let .ready(shelf) = contents else { return plan }
    let source = source ?? .all
    let collection = shelf.collection(source)
    var badge: WidgetBadge?
    if size.isWide, caption != .collectionName {
      switch source {
      case .favorites: badge = WidgetBadge(kind: .favorites)
      case .album: badge = collection.map { WidgetBadge(kind: .album, name: $0.name) }
      case .space: badge = collection.map { WidgetBadge(kind: .space, name: $0.name, color: shelf.facts[source.identity]?.color) }
      case .person, .spacePerson: badge = collection.map { WidgetBadge(kind: .person, name: $0.name) }
      default: break
      }
    }
    for at in plan.entries.indices {
      guard let photo = plan.entries[at].photo else { continue }
      switch caption {
      case .off: plan.entries[at].caption = nil
      case .placeAndDate:
        plan.entries[at].caption = photo.place
        plan.entries[at].captionDate = photo.takenAt
      case .collectionName: break
      }
      // Someone else's photo of a Space says whose, where there is room; a Space person's photos are of the person.
      if size.isWide, caption != .off, case .space = source { plan.entries[at].from = photo.ownerName }
      plan.entries[at].badge = badge
      plan.entries[at].controls = size.hasControls
    }
    return plan
  }
}

/// One choice of a photo frame's picker. `name` of all photos and favorites is a key of the extension's strings.
public struct WidgetChoice: Hashable, Sendable {
  public var id: String
  public var name: String
  public var subtitle: String?

  public init(id: String, name: String, subtitle: String? = nil) {
    self.id = id
    self.name = name
    self.subtitle = subtitle
  }
}

public struct WidgetChoiceSection: Hashable, Sendable {
  /// A key of the extension's strings.
  public var title: String
  public var choices: [WidgetChoice]

  public init(title: String, choices: [WidgetChoice]) {
    self.title = title
    self.choices = choices
  }
}

public enum WidgetChoices {
  /// All photos and favorites, then the albums, Spaces and people the app listed, each in the app's order. Empty ones go.
  public static func sections(_ shelf: Shelf?) -> [WidgetChoiceSection] {
    let collections = shelf?.collections ?? []
    func choices(_ family: ShelfCollection.Family) -> [WidgetChoice] {
      collections.filter { $0.family == family }.compactMap { one in
        switch one.source {
        // By its bare id, as the first widgets stored an album: a widget set then finds it again.
        case let .album(id): WidgetChoice(id: id.description, name: one.name)
        case .space, .person: WidgetChoice(id: one.identity, name: one.name)
        case .spacePerson: WidgetChoice(id: one.identity, name: one.name, subtitle: one.section)
        default: nil
        }
      }
    }
    let all = [
      WidgetChoiceSection(title: "library", choices: [WidgetChoice(id: "all", name: "all_photos"), WidgetChoice(id: "favorites", name: "favorites")]),
      WidgetChoiceSection(title: "albums", choices: choices(.album)),
      WidgetChoiceSection(title: "spaces", choices: choices(.space)),
      WidgetChoiceSection(title: "people", choices: choices(.person)),
    ]
    return all.filter { !$0.choices.isEmpty }
  }

  /// Those whose name or subtitle holds `text`, whatever its case and accents. The first section's names are keys: the extension
  /// matches them by what they say (`said`).
  public static func matching(
    _ text: String, _ sections: [WidgetChoiceSection], said: (String) -> String = { $0 }
  ) -> [WidgetChoiceSection] {
    let wanted = fold(text)
    guard !wanted.isEmpty else { return sections }
    return sections.compactMap { section in
      let kept = section.choices.filter { choice in
        let name = section.title == "library" ? said(choice.name) : choice.name
        return fold(name).contains(wanted) || choice.subtitle.map { fold($0).contains(wanted) } == true
      }
      return kept.isEmpty ? nil : WidgetChoiceSection(title: section.title, choices: kept)
    }
  }

  private static func fold(_ text: String) -> String {
    text.trimmingCharacters(in: .whitespacesAndNewlines).folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
  }
}
