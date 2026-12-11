// The order of people (22), the same on the web, in the database and in the Flutter app's `people_sort.dart`.

public enum PeopleSort: String, CaseIterable, Sendable { case photoCount, name }

public struct PersonOrder: Hashable, Sendable {
  public let id: String
  public let name: String
  public let isFavorite: Bool
  /// Nil where it is not known, which counts as none.
  public let photoCount: Int?
  public init(id: String, name: String, isFavorite: Bool, photoCount: Int?) {
    self.id = id
    self.name = name
    self.isFavorite = isFavorite
    self.photoCount = photoCount
  }
}

/// Favorites, then those with a name, then by name or by photos, the other of the two next. The id decides at last, so the
/// order is total.
public func peopleOrder(_ a: PersonOrder, _ b: PersonOrder, by sort: PeopleSort) -> Bool {
  if a.isFavorite != b.isFavorite { return a.isFavorite }
  let names = (dartTrim(a.name), dartTrim(b.name))
  if names.0.isEmpty != names.1.isEmpty { return !names.0.isEmpty }
  let name = utf16Order(names.0.lowercased(), names.1.lowercased())
  // Most first.
  let count = (b.photoCount ?? 0) - (a.photoCount ?? 0)
  for order in sort == .name ? [name, count] : [count, name] where order != 0 { return order < 0 }
  return utf16Order(a.id, b.id) < 0
}

public func sortedPeople<T>(_ people: [T], by sort: PeopleSort, _ order: (T) -> PersonOrder) -> [T] {
  people.map { (item: $0, order: order($0)) }.sorted { peopleOrder($0.order, $1.order, by: sort) }.map(\.item)
}
