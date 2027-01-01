import CoreAPI
import CoreHTTP
import CoreModel

extension PeopleCalls: PeopleCollectionsServer {
  private static var preferences: [String] { ["users", "me", "preferences"] }

  public func collections() async throws -> [PeopleCollection]? {
    let result: CollectionPreferences = try await caller.fetch(ApiRequest(method: "GET", path: Self.preferences))
    return result.people?.collections
  }

  public func saveCollections(_ groups: [PeopleCollection]) async throws -> [PeopleCollection]? {
    let collections = groups.map { DTO.PeopleCollection(name: $0.name, personIds: $0.personIds) }
    let body = try caller.encode(DTO.UserPreferencesUpdateDto(people: DTO.PeopleUpdate(collections: collections)))
    let result: CollectionPreferences = try await caller.fetch(ApiRequest(method: "PATCH", path: Self.preferences, body: body))
    return result.people?.collections
  }

  public func cover(of group: PeopleCollection) async throws -> RemoteId? {
    let query = DTO.MetadataSearchDto(
      order: .desc, page: 1, personIds: group.personIds, size: 1, visibility: .timeline, withSharedSpaces: true)
    let result: CollectionCover = try await caller.fetch(
      ApiRequest(method: "POST", path: ["search", "metadata"], body: try caller.encode(query)))
    return result.assets.items.first?.id
  }
}

private struct CollectionPreferences: Decodable {
  struct People: Decodable { let collections: [PeopleCollection]? }
  let people: People?
}

private struct CollectionCover: Decodable {
  struct Assets: Decodable {
    struct Asset: Decodable { let id: RemoteId }
    let items: [Asset]
  }
  let assets: Assets
}
