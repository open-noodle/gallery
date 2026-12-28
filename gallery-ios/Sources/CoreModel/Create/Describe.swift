import Foundation

/// What the server understood of a sentence, and the photos that fit it.
public struct Described: Hashable, Sendable {
  public enum Kind: String, Hashable, Sendable {
    case person, place, time, favorite, search
  }

  public struct Part: Hashable, Sendable {
    public var kind: Kind
    /// The words it was found in.
    public var text: String
    /// What they were taken for.
    public var label: String
    public var isUsed: Bool
    /// The people it could be, when there is more than one.
    public var options: [String]

    public init(kind: Kind, text: String, label: String, isUsed: Bool = true, options: [String] = []) {
      (self.kind, self.text, self.label, self.isUsed, self.options) = (kind, text, label, isUsed, options)
    }
  }

  /// Empty when nothing was understood.
  public var title: String
  public var parts: [Part]
  public var photos: [CreatePhoto]

  public init(title: String, parts: [Part], photos: [CreatePhoto]) {
    (self.title, self.parts, self.photos) = (title, parts, photos)
  }
}

public protocol DescribeServer: Sendable {
  /// `language` is the one the text is written in. `look` are words of it that say what can be seen, to search for in place
  /// of all that is left of it. Fails with `AppError.unsupported` on a server that cannot do this.
  func describe(_ text: String, language: String?, look: String?) async throws -> Described
}

/// What the device's own language model may add to a sentence: nothing. It picks words out of those the server could not
/// place, and whatever it says beyond them is dropped.
public enum VisibleWords {
  /// Fewer words than this are a search as they are.
  static let fewest = 3

  /// The words the server searched for, when there are enough to pick from.
  public static func toPick(_ found: Described) -> String? {
    guard let part = found.parts.first(where: { $0.kind == .search && $0.isUsed }), words(part.text).count >= fewest else { return nil }
    return part.text
  }

  /// Those of `left` that are in `answer`, in the order and the spelling they were typed in. Nil when there are none, or all.
  public static func picked(_ answer: String, from left: String) -> String? {
    let wanted = Set(words(answer).map(folded)), typed = words(left)
    let kept = typed.filter { wanted.contains(folded($0)) }
    return kept.isEmpty || kept.count == typed.count ? nil : kept.joined(separator: " ")
  }

  private static func words(_ text: String) -> [String] { text.split { !$0.isLetter && !$0.isNumber && !"'’-".contains($0) }.map(String.init) }
  private static func folded(_ word: String) -> String { word.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil) }
}
