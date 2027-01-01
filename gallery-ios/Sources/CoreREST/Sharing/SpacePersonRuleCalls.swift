import CoreModel

public struct SpacePersonProfile: Hashable, Sendable {
  public let personGroupId: RemoteId
  public let name: String

  init(_ profile: DTO.SpacePersonProfileDto) throws {
    guard let id = RemoteId(profile.personGroupId) else { throw AppError.gone }
    personGroupId = id
    name = profile.name
  }
}

public struct SpacePersonProfiles: Sendable {
  public let items: [SpacePersonProfile]
  public let nextCursor: String?
}

public struct SpacePersonRule: Sendable {
  public let state: DTO.SpacePersonState
  public let revision: RemoteId?
  public let mode: DTO.SpacePersonMode
  public let profile: SpacePersonProfile?
  public let supportsIncludeExisting: Bool
  public let existingRemaining: Int

  init(_ rule: DTO.SpacePersonRuleDto) throws {
    state = rule.state
    mode = rule.mode
    revision = rule.revision.valueOrNil.flatMap(RemoteId.init)
    guard state.isKnown, mode.isKnown, (state == .off) == (revision == nil) else { throw AppError.unsupported }
    profile = try rule.profile.valueOrNil.map(SpacePersonProfile.init)
    supportsIncludeExisting = rule.supportsIncludeExisting == true
    existingRemaining = rule.existingRemaining ?? 0
  }
}

public struct SpacePersonRuleCalls: Sendable {
  private let api: SharedSpacesAPI
  public init(_ caller: ApiCaller) { api = SharedSpacesAPI(caller) }

  public func get(_ space: RemoteId) async throws -> SpacePersonRule {
    try await SpacePersonRule(api.getSpacePersonRule(spaceId: space.description))
  }

  public func people(_ space: RemoteId, search: String, cursor: String?) async throws -> SpacePersonProfiles {
    let page = try await api.listSpacePersonProfiles(spaceId: space.description, cursor: cursor, search: search.isEmpty ? nil : search)
    return try SpacePersonProfiles(items: page.items.map(SpacePersonProfile.init), nextCursor: page.nextCursor.valueOrNil)
  }

  public func save(
    _ space: RemoteId, rule: SpacePersonRule, person: RemoteId, includeExisting: Bool = false
  ) async throws -> SpacePersonRule {
    try await activate(space, rule, person, .automatic, includeExisting)
  }

  public func resume(_ space: RemoteId, rule: SpacePersonRule) async throws -> SpacePersonRule {
    guard rule.state == .paused, let person = rule.profile else { throw AppError.gone }
    return try await activate(space, rule, person.personGroupId, rule.mode, false)
  }

  private func activate(
    _ space: RemoteId, _ rule: SpacePersonRule, _ person: RemoteId, _ mode: DTO.SpacePersonMode, _ includeExisting: Bool
  ) async throws -> SpacePersonRule {
    let body = DTO.SpacePersonRuleSetDto(
      mode: mode, personGroupId: person.description, state: .active,
      expectedRevision: rule.revision.map { .value($0.description) } ?? .null,
      includeExisting: rule.supportsIncludeExisting ? includeExisting : nil
    )
    return try await SpacePersonRule(api.setSpacePersonRule(spaceId: space.description, body: body))
  }

  public func pause(_ space: RemoteId, revision: RemoteId) async throws -> SpacePersonRule {
    try await SpacePersonRule(api.pauseSpacePersonRule(spaceId: space.description, body: .init(expectedRevision: revision.description)))
  }

  public func delete(_ space: RemoteId, revision: RemoteId) async throws -> SpacePersonRule {
    try await SpacePersonRule(api.deleteSpacePersonRule(spaceId: space.description, body: .init(expectedRevision: revision.description)))
  }
}
