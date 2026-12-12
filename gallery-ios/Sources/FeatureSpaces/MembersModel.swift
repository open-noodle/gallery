import CoreAPI
import CoreModel
import Foundation
import Observation

/// Who is in a space and what can be done about them (18b). Reads only while `run` does.
@MainActor @Observable
public final class MembersModel {
  public let id: RemoteId
  public private(set) var space: Space?
  public private(set) var status = SpacesStatus.unknown
  /// Roles that were asked for and not answered yet, shown at once.
  public private(set) var asked: [RemoteId: SpaceRole] = [:]
  /// Members being removed: out of the list until the server has answered.
  public private(set) var removing: Set<RemoteId> = []
  /// The settings asked for and not answered yet. `.some(nil)` is the server's default.
  public private(set) var permitting: [MemberPermission: Bool?] = [:]
  public private(set) var isBusy = false

  @ObservationIgnored let ports: SpacesPorts

  public init(_ id: RemoteId, _ ports: SpacesPorts) {
    self.id = id
    self.ports = ports
  }

  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.ports.spaces.space(self.id) { await self.set(now) } }
      group.addTask { for await now in self.ports.status() { await self.set(now) } }
    }
  }

  private func set(_ now: Space?) { if space != now { space = now } }
  private func set(_ now: SpacesStatus) { if status != now { status = now } }

  public var members: [SpaceMember] {
    (space?.members ?? []).filter { !removing.contains($0.id) }.map { member in
      var shown = member
      if let role = asked[member.id] { shown.role = role }
      return shown
    }
  }

  public var viewer: RemoteId? { ports.viewer() }

  public func access(_ operation: SpaceOperation) -> AlbumAccess {
    spaceAccess(operation, space?.role, status.context, management: space?.management, hasPeople: space?.hasPeople ?? true)
  }

  public func actions(_ member: SpaceMember) -> Set<MemberAction> {
    guard let space, asked[member.id] == nil, !removing.contains(member.id) else { return [] }
    return memberActions(
      member: member.id, memberRole: member.role, viewer: viewer, viewerRole: space.role, createdBy: space.createdBy,
      management: space.management, context: status.context
    )
  }

  /// The creator, who keeps their role whatever their row says.
  public func role(of member: SpaceMember) -> SpaceRole? {
    guard let space else { return member.role }
    return spaceRole(createdBy: space.createdBy, member: member.role, viewer: member.id)
  }

  /// What the owner chose, unless a change is on its way.
  public func setting(_ permission: MemberPermission) -> Bool? {
    if let asked = permitting[permission] { return asked }
    return space?.management?.setting(permission)
  }

  // MARK: What the user does. Each returns why the server did not do it, or nil.

  public func setRole(_ member: SpaceMember, _ role: SpaceRole) async -> AppError? {
    asked[member.id] = role
    defer { asked[member.id] = nil }
    return await start(.setRole(id, user: member.id, role))
  }

  public func remove(_ member: SpaceMember) async -> AppError? {
    removing.insert(member.id)
    defer { removing.remove(member.id) }
    return await start(.removeMember(id, member.id))
  }

  public func leave() async -> AppError? { await start(.leave(id)) }

  public func permit(_ permission: MemberPermission, _ allowed: Bool?) async -> AppError? {
    permitting[permission] = .some(allowed)
    defer { permitting[permission] = nil }
    return await start(.permit(id, permission, allowed))
  }

  private func start(_ change: SpaceChange) async -> AppError? {
    isBusy = true
    defer { isBusy = false }
    return await ports.spaces.start(change).value.error
  }
}

/// Who can be invited into a space: everybody synced who is not in it (`space_member_selection.page.dart`).
@MainActor @Observable
public final class InviteModel {
  public let id: RemoteId
  public private(set) var users: [AlbumUser]?
  public var chosen: Set<RemoteId> = []
  public private(set) var isAdding = false
  public private(set) var hasFailed = false

  @ObservationIgnored let ports: SpacesPorts
  @ObservationIgnored private let members: Set<RemoteId>

  public init(_ id: RemoteId, members: Set<RemoteId>, _ ports: SpacesPorts) {
    self.id = id
    self.members = members
    self.ports = ports
  }

  public func load() async {
    do {
      users = try await ports.spaces.users().filter { !members.contains($0.id) }
      hasFailed = false
    } catch {
      hasFailed = true
      users = users ?? []
    }
  }

  public func toggle(_ user: AlbumUser) {
    if chosen.contains(user.id) { chosen.remove(user.id) } else { chosen.insert(user.id) }
  }

  public var canAdd: Bool { !chosen.isEmpty && !isAdding }

  /// In the order of the list. Those the server took are no longer chosen.
  public func add() async -> SpaceResult {
    isAdding = true
    defer { isAdding = false }
    let order = (users ?? []).map(\.id).filter { chosen.contains($0) }
    let result = await ports.spaces.start(.addMembers(id, order)).value
    chosen.subtract(result.done)
    return result
  }
}
