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
  /// `language` is the one the text is written in. Fails with `AppError.unsupported` on a server that cannot do this.
  func describe(_ text: String, language: String?) async throws -> Described
}
