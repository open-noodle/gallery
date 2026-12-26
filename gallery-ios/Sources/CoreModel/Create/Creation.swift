import Foundation

/// A suggestion the server made of new photos, by a rule. It is a recipe: the app draws it, and it becomes a photo only when
/// it is saved. The web's is `web/src/lib/gallery/creations`, and both replay `gallery-android/fixtures/creations`.
/// Design: `specs/2026-12-24-creations-design.md`.
public struct Creation: Hashable, Sendable, Identifiable {
  /// What a rule waits for.
  public enum When: String, CaseIterable, Sendable {
    case trip, person, pet, favorite, words, burst, place
  }

  public enum Make: String, CaseIterable, Sendable {
    case collage, strip, styled
    case thenAndNow = "then_and_now"
    case flipbook, film

    /// A then and now compares one person, or one place. A flipbook needs photos of one moment, and a film more than that.
    public static func of(_ when: When) -> [Make] {
      allCases.filter { make in
        switch make {
        case .thenAndNow: when == .person || when == .place
        case .flipbook: when == .burst
        case .film: when != .burst
        default: true
        }
      }
    }
  }

  /// A burst that moves, saved as an animated GIF.
  public enum Flipbook {
    /// Hundredths of a second one of its photos stands.
    public static let delay = 14
    /// Pixels on the longer side: a GIF is a large file for what it shows.
    private static let side = 800.0

    /// It has the shape of its first photo; the others are cut to it.
    public static func size(_ first: Collage.Size) -> (width: Int, height: Int) {
      let scale = side / max(first.width, first.height)
      func pixels(_ length: Double) -> Int { max(1, Int((length * scale + 0.5).rounded(.down))) }
      return (pixels(first.width), pixels(first.height))
    }

    /// There and back again, so nothing jumps where it starts over.
    public static func order(_ count: Int) -> [Int] { Array(0..<count) + (count > 2 ? (1..<count - 1).reversed() : []) }
  }

  public enum Often: String, CaseIterable, Sendable {
    case day, week, month
  }

  public struct Photo: Hashable, Sendable, Identifiable {
    public let id: RemoteId
    /// The year on the clock where it was taken.
    public let year: Int
    public let thumbHash: [UInt8]?
    /// For the film maker. A server that makes no films does not say the size.
    public let forFilm: CreatePhoto

    /// `seconds` is how long a video is.
    public init(id: RemoteId, year: Int, thumbHash: [UInt8]? = nil, width: Int? = nil, height: Int? = nil, seconds: Double? = nil) {
      (self.id, self.year, self.thumbHash) = (id, year, thumbHash)
      forFilm = CreatePhoto(id: id, width: width, height: height, thumbHash: thumbHash, seconds: seconds)
    }
  }

  public let id: RemoteId
  /// Nil when it was deleted since.
  public let rule: CreationRule?
  public let when: When
  public let picture: Picture

  public init(id: RemoteId, rule: CreationRule?, when: When, picture: Picture) {
    (self.id, self.rule, self.when, self.picture) = (id, rule, when, picture)
  }

  /// What is needed to draw one, or the preview of a rule.
  public struct Picture: Hashable, Sendable {
    public var make: Make
    public var look: CreationLook
    public var photos: [Photo]
    /// A city or country.
    public var place: String?

    public init(make: Make, look: CreationLook, photos: [Photo], place: String? = nil) {
      (self.make, self.look, self.photos, self.place) = (make, look, photos, place)
    }

    /// What a drawing shows: of a film only the first.
    public var drawn: [Photo] { make == .film ? Array(photos.prefix(1)) : photos }

    /// How the photos are laid out once their sizes are known, and the photos in the order of the frames. Nil for a single photo, a
    /// flipbook and a film, which have no page.
    public func design(_ sizes: [Collage.Size]) -> (design: CollageMaker.Design, order: [Int])? {
      var design = CollageMaker.Design(), order = Array(sizes.indices)
      switch make {
      case .styled, .flipbook, .film: return nil
      case .strip:
        design.layout = .booth
        design.background = 0xF6C9C4
      case .thenAndNow:
        // Wide photos above each other, others side by side: the page stays about square.
        let isStacked = sizes.allSatisfy { $0.width > $0.height }
        design.layout = isStacked ? .grid2 : .grid1
        design.ratio = isStacked ? 4.0 / 5 : 6.0 / 5
      case .collage:
        design.title = place ?? ""
        let found = Collage.suggest(sizes, page: design.page)
        design.layout = found.layout
        order = found.order
      }
      return (design, order)
    }
  }
}

/// "When there is this, make that, with this look, at most this often."
public struct CreationRule: Hashable, Sendable, Identifiable {
  /// What it finds and makes.
  public struct Recipe: Hashable, Sendable {
    public var when: Creation.When
    /// For `person`: one of the user's own people or pets.
    public var person: RemoteId?
    /// For `words`: what the photos show.
    public var words: String?
    public var make: Creation.Make
    public var look: CreationLook

    public init(when: Creation.When, person: RemoteId? = nil, words: String? = nil, make: Creation.Make = .collage, look: CreationLook = .none) {
      (self.when, self.person, self.words, self.make, self.look) = (when, person, words, make, look)
    }

    /// It says all that its kind needs.
    public var isComplete: Bool {
      switch when {
      case .person: person != nil
      case .words: !(words ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
      default: true
      }
    }

    /// Another kind of photos can rule out what was to be made of them.
    public mutating func wait(for when: Creation.When) {
      self.when = when
      if !Creation.Make.of(when).contains(make) { make = .collage }
    }
  }

  public static let longestName = 60
  public static let longestWords = 100

  public let id: RemoteId
  /// Which of the rules everybody has. Of those only the switch changes. Nil for one the user wrote.
  public let fixedKey: String?
  /// Empty for a rule everybody has.
  public var name: String
  public var recipe: Recipe
  public var often: Creation.Often
  public var isOn: Bool

  public init(id: RemoteId, fixedKey: String? = nil, name: String = "", recipe: Recipe, often: Creation.Often = .week, isOn: Bool = true) {
    (self.id, self.fixedKey, self.name, self.recipe, self.often, self.isOn) = (id, fixedKey, name, recipe, often, isOn)
  }
}

/// The looks as plain arithmetic on the pixels, the same on every client: what is saved is what was seen.
public enum CreationLook: String, CaseIterable, Sendable {
  case none, golden, film, noir, lively, candy

  private struct Values {
    /// 1 leaves the colours, 0 is black and white.
    let saturation: Double
    /// Around the middle grey.
    let contrast: Double
    let gain, lift: (Double, Double, Double)
  }

  private var values: Values? {
    switch self {
    case .none: nil
    case .golden: Values(saturation: 1.15, contrast: 1.02, gain: (1.08, 1.01, 0.82), lift: (8, 3, 0))
    case .film: Values(saturation: 0.8, contrast: 0.88, gain: (1.02, 1, 0.94), lift: (10, 9, 12))
    case .noir: Values(saturation: 0, contrast: 1.22, gain: (1, 1, 1), lift: (0, 0, 0))
    case .lively: Values(saturation: 1.4, contrast: 1.06, gain: (1, 1, 1), lift: (2, 2, 2))
    case .candy: Values(saturation: 1.3, contrast: 0.97, gain: (1.05, 0.98, 1.07), lift: (14, 6, 14))
    }
  }

  /// Changes red, green, blue and alpha in place; the alpha stays.
  public func apply(_ pixels: UnsafeMutableBufferPointer<UInt8>) {
    guard let values else { return }
    let (saturation, contrast, gain, lift) = (values.saturation, values.contrast, values.gain, values.lift)
    for at in stride(from: 0, to: pixels.count - 3, by: 4) {
      let red = Double(pixels[at]), green = Double(pixels[at + 1]), blue = Double(pixels[at + 2])
      let gray = red * 0.299 + green * 0.587 + blue * 0.114
      func shade(_ value: Double, _ gain: Double, _ lift: Double) -> UInt8 {
        let colored = gray + (value - gray) * saturation
        // A half goes to the even number, as in a browser's pixels.
        return UInt8(min(255, max(0, ((colored - 128) * contrast + 128) * gain + lift)).rounded(.toNearestOrEven))
      }
      pixels[at] = shade(red, gain.0, lift.0)
      pixels[at + 1] = shade(green, gain.1, lift.1)
      pixels[at + 2] = shade(blue, gain.2, lift.2)
    }
  }
}

/// The suggestions and the rules behind them. Everything fails with `AppError.unsupported` on a server without them.
public protocol CreationServer: Sendable {
  func creations() async throws -> [Creation]
  /// It became this photo, so that nothing is made of it again. Nil for a film: the server knows its own.
  func saved(_ creation: RemoteId, as photo: RemoteId?) async throws
  func dismiss(_ creation: RemoteId) async throws
  /// The user's photo with this SHA-1. Nil when the server has none, or only in the trash.
  func photo(of checksum: Data) async throws -> RemoteId?
  func rules() async throws -> [CreationRule]
  /// What a rule would make now of the last year's photos. No photos when nothing fits.
  func preview(_ recipe: CreationRule.Recipe) async throws -> Creation.Picture
  func add(name: String, _ recipe: CreationRule.Recipe, _ often: Creation.Often) async throws -> CreationRule
  /// Everything but the switch of a rule the user wrote.
  func change(_ rule: CreationRule) async throws -> CreationRule
  func turn(_ rule: RemoteId, on isOn: Bool) async throws -> CreationRule
  func delete(_ rule: RemoteId) async throws
}
