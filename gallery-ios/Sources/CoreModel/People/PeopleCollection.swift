import Foundation

public struct PeopleCollection: Codable, Hashable, Sendable {
  public static let limit = 100
  public static let members = 2...20
  public static let nameLimit = 100

  public let name: String
  public let personIds: [String]

  public init(name: String, personIds: [String]) {
    self.name = dartTrim(name)
    self.personIds = personIds
  }

  private static func key(_ token: String) -> String {
    String(token.lowercased().trimmingPrefix(SearchPerson.personToken))
  }

  private var keys: Set<String> { Set(personIds.map(Self.key)) }

  public func isDuplicate(in existing: [PeopleCollection]) -> Bool {
    let selected = keys
    return existing.contains { $0.keys == selected }
  }

  public func canAdd(to existing: [PeopleCollection]?) -> Bool {
    guard let existing, existing.count < Self.limit, (1...Self.nameLimit).contains(name.utf16.count),
      Self.members.contains(personIds.count), keys.count == personIds.count
    else { return false }
    return personIds.allSatisfy { token in
      let id = token.trimmingPrefix(token.hasPrefix(SearchPerson.personToken) ? SearchPerson.personToken : SearchPerson.spacePersonToken)
      return RemoteId(String(id)) != nil
    } && !isDuplicate(in: existing)
  }

  func filters(_ people: [Person]) -> [SearchPerson] {
    let names = Dictionary(people.map { (Self.key($0.collectionFilterId), $0) }, uniquingKeysWith: { first, _ in first })
    return personIds.map { id in
      let person = names[Self.key(id)]
      let isSpace = id.hasPrefix(SearchPerson.spacePersonToken)
      let profile = PersonProfile(
        id: String(Self.key(id).trimmingPrefix(SearchPerson.spacePersonToken)), kind: isSpace ? .spacePerson : .person,
        space: isSpace ? person?.ref.space?.description : nil)
      return SearchPerson(filterId: id, name: person?.name ?? "", profile: profile)
    }
  }
}

extension SearchStart {
  public static func collection(_ group: PeopleCollection, people: [Person]) -> SearchStart {
    var state = SearchState()
    state.filters.people = group.filters(people)
    var start = SearchStart(state)
    start.isPeopleCollection = true
    return start
  }
}
