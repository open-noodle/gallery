import Foundation
import Synchronization

public struct StringKey: Hashable, Sendable {
  let index: Int
  init(_ index: Int) { self.index = index }
}

/// Text with the tags of its translation, `<b>` or `<link>`, around parts of it. What a tag looks like is the screen's.
public struct RichText: Hashable, Sendable, CustomStringConvertible {
  public struct Part: Hashable, Sendable {
    public let text: String
    public let tags: [String]
  }

  public let parts: [Part]
  public var description: String { parts.map(\.text).joined() }
}

/// The strings of one locale, in English where it has none. A translation that cannot be parsed falls back the same way;
/// no string can take a screen down.
public final class Strings: Sendable {
  public let locale: AppLocale
  private let translated: [String?]
  private let english: [String?]
  private let rules: PluralRules
  private let englishRules: PluralRules
  private let cache = Mutex<[Int: Entry]>([:])

  init(locale: AppLocale, translated: [String?], english: [String?], rules: PluralRules, englishRules: PluralRules) {
    self.locale = locale
    self.translated = translated
    self.english = english
    self.rules = rules
    self.englishRules = englishRules
  }

  /// Plain text: tags are left out. An argument the message wants and does not get stays visible as `{name}`.
  public func callAsFunction(_ key: StringKey, _ arguments: KeyValuePairs<String, Argument> = [:]) -> String {
    rich(key, arguments).description
  }

  /// For arguments named as data (the widgets' texts): plain text, as `callAsFunction`.
  public func text(_ key: StringKey, _ arguments: [String: Argument]) -> String {
    rich(key, arguments.map { ($0.key, $0.value) }).description
  }

  public func rich(_ key: StringKey, _ arguments: KeyValuePairs<String, Argument> = [:]) -> RichText {
    rich(key, arguments.map { ($0.key, $0.value) })
  }

  private func rich(_ key: StringKey, _ arguments: [(String, Argument)]) -> RichText {
    let entry = entry(key)
    guard let message = entry.message else { return RichText(parts: [.init(text: entry.plain, tags: [])]) }
    var safe: [String: Argument] = [:]
    for (name, value) in arguments {
      if case let .text(t) = value { safe[name] = .text(Self.unmark(t)) } else { safe[name] = value }
    }
    let own = entry.isEnglish
    let text = message.format(safe, own ? englishRules : rules, own ? AppLocale.english.locale : locale.locale)
    return Self.parse(text, entry.tags)
  }

  private struct Entry: Sendable {
    var plain = ""
    var message: Message?
    var tags: [String] = []
    var isEnglish = false
  }

  private func entry(_ key: StringKey) -> Entry {
    if let known = cache.withLock({ $0[key.index] }) { return known }
    func text(_ list: [String?]) -> String? { list.indices.contains(key.index) ? list[key.index] : nil }
    var made = text(translated).flatMap { Self.compile($0) }
    if made == nil {
      made = text(english).flatMap { Self.compile($0) } ?? Entry(plain: "?")
      made?.isEnglish = true
    }
    let entry = made ?? Entry(plain: "?")
    cache.withLock { $0[key.index] = entry }
    return entry
  }

  private static func compile(_ pattern: String) -> Entry? {
    guard pattern.contains(where: { $0 == "{" || $0 == "<" || $0 == "'" }) else { return Entry(plain: pattern) }
    var tags: [String] = []
    // Tags become private-use characters before formatting, so text in an argument can never be read as one.
    let marked = unmark(pattern).replacing(/<(\/?)([A-Za-z][A-Za-z0-9_-]*)>/) { match in
      let name = String(match.2)
      let index = tags.firstIndex(of: name) ?? { tags.append(name); return tags.count - 1 }()
      let base = match.1.isEmpty ? open : close
      return Unicode.Scalar(base + UInt32(min(index, 0xFF))).map { String(Character($0)) } ?? ""
    }
    guard let message = Message(marked) else { return nil }
    return Entry(message: message, tags: tags)
  }

  private static func parse(_ text: String, _ tags: [String]) -> RichText {
    if tags.isEmpty { return RichText(parts: [.init(text: text, tags: [])]) }
    var parts: [RichText.Part] = [], stack: [String] = [], run = String.UnicodeScalarView()
    func flush() {
      if !run.isEmpty { parts.append(.init(text: String(run), tags: stack)) }
      run = String.UnicodeScalarView()
    }
    for scalar in text.unicodeScalars {
      let v = scalar.value, count = UInt32(tags.count)
      if v >= open, v < open + count {
        flush()
        stack.append(tags[Int(v - open)])
      } else if v >= close, v < close + count {
        flush()
        if let last = stack.lastIndex(of: tags[Int(v - close)]) { stack.remove(at: last) }
      } else {
        run.append(scalar)
      }
    }
    flush()
    return RichText(parts: parts)
  }

  private static func unmark(_ text: String) -> String {
    guard text.unicodeScalars.contains(where: { (open...end).contains($0.value) }) else { return text }
    return String(String.UnicodeScalarView(text.unicodeScalars.filter { !(open...end).contains($0.value) }))
  }

  private static let open: UInt32 = 0xE100
  private static let close: UInt32 = 0xE200
  private static let end: UInt32 = 0xE2FF
}

/// The locales the app ships and their strings.
public struct StringCatalog: Sendable {
  public let locales: [AppLocale]
  private let folder: URL?
  private let rules: [String: [String]]
  private let english: [String?]
  /// Each key's position, by its name in en.json.
  let positions: [String: Int]

  public static let shared = StringCatalog()

  init() {
    folder = Bundle.module.url(forResource: "strings", withExtension: nil)
    locales = (Self.read(folder, "locales", [String].self) ?? ["en"]).map { AppLocale($0) }
    rules = Self.read(folder, "plurals", [String: [String]].self) ?? [:]
    english = Self.read(folder, "en", [String?].self) ?? []
    positions = Dictionary((Self.read(folder, "keys", [String].self) ?? []).enumerated().map { ($1, $0) }) { a, _ in a }
  }

  public func strings(_ locale: AppLocale) -> Strings {
    Strings(
      locale: locale, translated: raw(locale), english: english, rules: pluralRules(locale), englishRules: pluralRules(.english)
    )
  }

  func raw(_ locale: AppLocale) -> [String?] { Self.read(folder, locale.tag, [String?].self) ?? [] }
  func pluralRules(_ locale: AppLocale) -> PluralRules { PluralRules(rules[locale.tag] ?? []) }

  private static func read<T: Decodable>(_ folder: URL?, _ name: String, _: T.Type) -> T? {
    guard let url = folder?.appendingPathComponent("\(name).json"), let data = try? Data(contentsOf: url) else { return nil }
    return try? JSONDecoder().decode(T.self, from: data)
  }
}

/// A locale the app ships, by the BCP-47 tag its translations are stored under.
public struct AppLocale: Hashable, Sendable {
  public let tag: String
  public init(_ tag: String) { self.tag = tag }

  public var locale: Locale { Locale(identifier: tag) }
  public static let english = AppLocale("en")

  /// By script, or by the languages that are written right to left without naming one.
  public var isRightToLeft: Bool {
    let parts = tag.split(separator: "-")
    if parts.contains(where: { $0 == "Arab" || $0 == "Hebr" }) { return true }
    return !parts.contains { $0.count == 4 } && ["ar", "he", "fa", "ur", "ps", "yi", "ckb", "dv"].contains(parts.first ?? "")
  }

  /// The first of the user's languages we have. An exact tag wins, then the script a Chinese or Serbian region implies,
  /// then the language alone, then any region of it. Languages are tried in the user's order.
  public static func choose(_ wanted: [String], from shipped: [AppLocale]) -> AppLocale {
    let tags = shipped.map(\.tag)
    for w in wanted { if let found = find(w, tags) { return found } }
    return .english
  }

  private static func find(_ wanted: String, _ tags: [String]) -> AppLocale? {
    let plain = wanted.replacing("_", with: "-")
    let core = plain.range(of: "-u-").map { String(plain[..<$0.lowerBound]) } ?? plain
    let parts = core.split(separator: "-").map(String.init)
    guard let first = parts.first?.lowercased() else { return nil }
    let language = canonical[first] ?? first
    let script = parts.dropFirst().first { $0.count == 4 }?.lowercased().capitalized
    let region = parts.dropFirst().first { $0.count == 2 || ($0.count == 3 && $0.first?.isNumber == true) }?.uppercased()
    let implied = script ?? {
      switch language {
      case "zh": ["TW", "HK", "MO"].contains(region ?? "") ? "Hant" : "Hans"
      case "yue": "Hant"
      case "sr": "Cyrl"
      default: nil
      }
    }()
    let candidates = [region.map { "\(language)-\($0)" }, implied.map { "\(language)-\($0)" }, language].compactMap(\.self)
    // Bokmål is stored with its region, so "nb" has to find "nb-NO"; Norwegian without a form means Bokmål.
    let found = candidates.first { tags.contains($0) } ?? (implied == nil ? tags.first { $0.hasPrefix("\(language)-") } : nil)
    return found.map { AppLocale($0) }
  }

  private static let canonical = ["iw": "he", "in": "id", "ji": "yi", "no": "nb", "nn": "nb"]
}

extension S {
  /// A key by its name in en.json, for what names its strings as data rather than in code (search's widget catalogue keeps
  /// string keys). Nil for a name en.json does not have.
  public static func named(_ name: String) -> StringKey? { StringCatalog.shared.positions[name].map(StringKey.init) }
}
