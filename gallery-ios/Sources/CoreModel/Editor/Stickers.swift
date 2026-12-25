import Foundation

/// The parts of the emoji keyboard, in its order.
public enum EmojiGroup: String, CaseIterable, Hashable, Sendable {
  case smileys, people, animals, food, travel, activities, objects, symbols, flags
}

/// One emoji to choose from, as `emoji.ts` of the web has it.
public struct Emoji: Hashable, Sendable {
  public let emoji: String
  /// In English: Unicode's translations are far larger than the rest of the editor.
  public let name: String
  public let hasTone: Bool
  /// New enough that this device may not have it.
  public let isRecent: Bool

  /// From light to dark. The first is an emoji's own yellow.
  public static let tones = ["", "\u{1F3FB}", "\u{1F3FC}", "\u{1F3FD}", "\u{1F3FE}", "\u{1F3FF}"]

  public init(_ emoji: String, name: String = "", hasTone: Bool = false, isRecent: Bool = false) {
    self.emoji = emoji
    self.name = name
    self.hasTone = hasTone
    self.isRecent = isRecent
  }

  /// `👋+ waving hand`
  private init(entry: Substring) {
    let space = entry.firstIndex(of: " ") ?? entry.endIndex
    let marks = entry[..<space].unicodeScalars
    self.init(
      String(String.UnicodeScalarView(marks.filter { $0 != "+" && !($0 == "*" && $0 == marks.last) })), name: String(entry[space...].dropFirst()),
      hasTone: marks.contains("+"), isRecent: marks.last == "*")
  }

  private static let all: [EmojiGroup: [Emoji]] = EmojiList.entries.mapValues { $0.split(separator: "|").map(Emoji.init(entry:)) }

  /// Every one of a part, also those this device may not have.
  public static func all(_ group: EmojiGroup) -> [Emoji] { all[group] ?? [] }

  /// Whether its English name has all the words, or it is what was typed.
  public func matches(_ query: String) -> Bool {
    let typed = query.trimmingCharacters(in: .whitespacesAndNewlines)
    return typed == emoji || typed.lowercased().split(whereSeparator: \.isWhitespace).allSatisfy { name.contains($0) }
  }

  /// With a tone for everyone who can have one, but not for the hands between two people: with one, the picture falls apart.
  public func with(tone: Int) -> String {
    guard hasTone, Self.tones.indices.contains(tone), tone > 0 else { return emoji }
    var out = String.UnicodeScalarView(), before: Unicode.Scalar?, isToned = false
    for scalar in emoji.unicodeScalars {
      defer { before = scalar }
      // The tone takes the place of what asks for a colourful picture.
      if isToned, scalar == "\u{FE0F}" {
        isToned = false
        continue
      }
      out.append(scalar)
      isToned = EmojiList.has(EmojiList.bases, scalar) && !(scalar == "\u{1F91D}" && before == "\u{200D}")
      if isToned { out.append(contentsOf: Self.tones[tone].unicodeScalars) }
    }
    return String(out)
  }

  /// One emoji and nothing else: a flag, a key, or a picture with its skin tone and whatever is joined to it.
  public static func isOne(_ text: String) -> Bool {
    let all = Array(text.unicodeScalars)
    guard let first = all.first else { return false }
    func isFlagLetter(_ s: Unicode.Scalar) -> Bool { (0x1F1E6...0x1F1FF).contains(s.value) }
    if all.count == 2, all.allSatisfy(isFlagLetter) { return true }
    if ("0"..."9").contains(first) || first == "#" || first == "*" {
      return all.count > 1 && all[1...].elementsEqual(all.count == 3 ? ["\u{FE0F}", "\u{20E3}"] : ["\u{20E3}"])
    }
    var i = 0
    /// A picture, then a tone or what asks for a colourful one.
    func picture() -> Bool {
      guard i < all.count, EmojiList.has(EmojiList.pictures, all[i]) else { return false }
      i += 1
      if i < all.count, all[i] == "\u{FE0F}" || (0x1F3FB...0x1F3FF).contains(all[i].value) { i += 1 }
      return true
    }
    guard picture() else { return false }
    // The letters of England, Scotland and Wales.
    while i < all.count, (0xE0020...0xE007F).contains(all[i].value) { i += 1 }
    while i < all.count {
      guard all[i] == "\u{200D}" else { return false }
      i += 1
      guard picture() else { return false }
    }
    return true
  }
}

extension EmojiList {
  static func has(_ ranges: [ClosedRange<UInt32>], _ scalar: Unicode.Scalar) -> Bool {
    var low = 0, high = ranges.count
    while low < high {
      let middle = (low + high) / 2
      if ranges[middle].upperBound < scalar.value { low = middle + 1 } else { high = middle }
    }
    return low < ranges.count && ranges[low].contains(scalar.value)
  }
}

/// The stickers used last on this device, the newest first, and the skin tone they are shown in.
public struct StickerMemory: Codable, Hashable, Sendable {
  static let most = 16
  public var recent: [String]
  public var tone: Int

  public init(recent: [String] = [], tone: Int = 0) {
    self.recent = recent
    self.tone = tone
  }

  public mutating func used(_ emoji: String) { recent = Array(([emoji] + recent.filter { $0 != emoji }).prefix(Self.most)) }
}

/// The server's calls for the stickers someone uploaded. `list` throws on a server that does not know them.
public struct StickerCalls: Sendable {
  /// Their ids, the newest first.
  public let list: @Sendable () async throws -> [String]
  public let picture: @Sendable (_ id: String) async throws -> Data
  /// Takes a PNG and gives its id.
  public let add: @Sendable (_ png: Data) async throws -> String
  public let remove: @Sendable (_ id: String) async throws -> Void

  public init(
    list: @escaping @Sendable () async throws -> [String], picture: @escaping @Sendable (_ id: String) async throws -> Data,
    add: @escaping @Sendable (_ png: Data) async throws -> String, remove: @escaping @Sendable (_ id: String) async throws -> Void
  ) {
    self.list = list
    self.picture = picture
    self.add = add
    self.remove = remove
  }
}

/// What the drawing tools keep on this device.
@MainActor public struct MarkupKept {
  /// The one that was last drawn, by whoever is signed in.
  public var signature: () -> Signature? = { nil }
  public var keepSignature: (Signature) -> Void = { _ in }
  public var stickers: () -> StickerMemory = { StickerMemory() }
  public var keepStickers: (StickerMemory) -> Void = { _ in }
  /// Nil without a server.
  public var own: StickerCalls?

  public init() {}
}
