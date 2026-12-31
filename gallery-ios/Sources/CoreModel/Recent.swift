/// A model for each of the last few things shown, for a screen that shows several at once: the details of a photo and of those beside
/// it, each with its own people.
@MainActor public final class Recent<Key: Hashable, Model: AnyObject> {
  private var kept: [(key: Key, model: Model)] = []
  private let most: Int
  private let make: @MainActor (Key) -> Model

  public init(_ most: Int = 5, make: @escaping @MainActor (Key) -> Model) {
    self.most = most
    self.make = make
  }

  /// The one of `key`, made if it is not kept.
  public func of(_ key: Key) -> Model {
    if let i = kept.firstIndex(where: { $0.key == key }) {
      kept.append(kept.remove(at: i))
    } else {
      kept.append((key, make(key)))
      if kept.count > most { kept.removeFirst() }
    }
    return kept[kept.count - 1].model
  }

  /// Nothing is kept of what was shown.
  public func clear() { kept = [] }
}
