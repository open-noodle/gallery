import CoreModel
import GalleryStrings

/// What creations and rules are called, the same as the web's `creation-text.ts`.
extension Creation.When {
  var words: StringKey {
    switch self {
    case .trip: S.creation_when_trip
    case .person: S.creation_when_person
    case .pet: S.creation_when_pet
    case .favorite: S.creation_when_favorite
    case .words: S.creation_when_words
    case .burst: S.creation_when_burst
    case .place: S.creation_when_place
    }
  }
}

extension Creation.Make {
  var words: StringKey {
    switch self {
    case .collage: S.creation_make_collage
    case .strip: S.creation_make_strip
    case .flipbook: S.creation_make_flipbook
    case .film: S.creation_make_film
    case .styled: S.creation_make_styled
    case .thenAndNow: S.creation_make_then_and_now
    }
  }
}

extension Creation.Often {
  var words: StringKey {
    switch self {
    case .day: S.creation_often_day
    case .week: S.creation_often_week
    case .month: S.creation_often_month
    }
  }
}

extension CreationLook {
  var words: StringKey {
    switch self {
    case .none: S.creation_look_none
    case .golden: S.creation_look_golden
    case .film: S.creation_look_film
    case .noir: S.creation_look_noir
    case .lively: S.creation_look_lively
    case .candy: S.creation_look_candy
    }
  }
}

struct CreationWords {
  private static let goldenHour = "golden_hour"
  private static let fixed: [String: StringKey] = [
    "trip_collage": S.creation_fixed_trip_collage, "trip_film": S.creation_fixed_trip_film, goldenHour: S.creation_fixed_golden_hour, "favorite_noir": S.creation_fixed_favorite_noir,
    "photo_booth": S.creation_fixed_photo_booth, "flipbook": S.creation_fixed_flipbook, "pet_collage": S.creation_fixed_pet_collage, "then_and_now": S.creation_fixed_then_and_now,
  ]
  let strings: Strings

  init(_ strings: Strings) { self.strings = strings }

  /// The name somebody gave their rule, or the translated one of a rule everybody has.
  func name(_ rule: CreationRule) -> String {
    if let key = rule.fixedKey.flatMap({ Self.fixed[$0] }) { return strings(key) }
    // One of a later server has no name here: what it waits for says enough.
    return rule.name.isEmpty ? strings(rule.recipe.when.words) : rule.name
  }

  /// What a rule does, in one line.
  func line(_ rule: CreationRule) -> String {
    let recipe = rule.recipe, words = recipe.words ?? ""
    let waitsFor = rule.fixedKey == Self.goldenHour ? strings(S.creation_why_golden_hour) : words.isEmpty ? strings(recipe.when.words) : words
    let look = recipe.look == .none ? [] : [strings(recipe.look.words)]
    return ([waitsFor, strings(recipe.make.words)] + look + [strings(rule.often.words)]).joined(separator: " · ")
  }

  func title(_ picture: Creation.Picture) -> String {
    strings(picture.make == .styled && picture.look != .none ? picture.look.words : picture.make.words)
  }

  /// Why this creation exists: every one says so.
  func reason(_ creation: Creation) -> String {
    let reason =
      switch creation.rule {
      case let rule? where rule.fixedKey == nil: strings(S.creation_why_own, ["name": .text(rule.name)])
      case let rule? where rule.fixedKey == Self.goldenHour: strings(S.creation_why_golden_hour)
      default: strings(creation.when.words)
      }
    return [reason, creation.picture.place].compactMap { $0 }.joined(separator: " · ")
  }
}
