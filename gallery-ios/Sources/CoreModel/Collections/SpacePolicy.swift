// Who may do what in a space. Pure: the server decides in the end, and this only says what is offered. What is not known, a
// role, a capability or what the server says of members, grants nothing beyond what an owner always has.

public enum SpaceOperation: CaseIterable, Sendable {
  /// To look at: what was known last is there without the server.
  case viewMembers, viewPeople, viewAlbums
  case showInTimeline, setPreferences, leave
  case edit, addPhotos, removePhotos, linkAlbum
  /// Choosing the photo that stands for it: what the server lets editors do with its name.
  case setCover
  /// Members cannot be changed without the server, so these are hidden then rather than disabled.
  case addMembers, changeRoles, setMemberPermissions, removeMembers
  case delete
}

/// The two owner settings that let editors manage members, and what the server makes of them for the viewer
/// (`space-member-management.ts`). Absent on servers before them: then owners alone manage members.
public struct MemberManagement: Hashable, Sendable, Codable {
  /// Nil: the server's default.
  public var editorsCanAddMembers: Bool?
  public var editorsCanChangeRoles: Bool?
  public var serverEditorsCanAddMembers: Bool
  public var serverEditorsCanChangeRoles: Bool
  /// For the viewer, as the server worked it out.
  public var canAddMembers: Bool
  public var canChangeRoles: Bool

  public init(
    editorsCanAddMembers: Bool? = nil, editorsCanChangeRoles: Bool? = nil, serverEditorsCanAddMembers: Bool = false,
    serverEditorsCanChangeRoles: Bool = false, canAddMembers: Bool = false, canChangeRoles: Bool = false
  ) {
    self.editorsCanAddMembers = editorsCanAddMembers
    self.editorsCanChangeRoles = editorsCanChangeRoles
    self.serverEditorsCanAddMembers = serverEditorsCanAddMembers
    self.serverEditorsCanChangeRoles = serverEditorsCanChangeRoles
    self.canAddMembers = canAddMembers
    self.canChangeRoles = canChangeRoles
  }

  public func setting(_ permission: MemberPermission) -> Bool? {
    permission == .editorsAddMembers ? editorsCanAddMembers : editorsCanChangeRoles
  }

  public func serverDefault(_ permission: MemberPermission) -> Bool {
    permission == .editorsAddMembers ? serverEditorsCanAddMembers : serverEditorsCanChangeRoles
  }
}

public enum MemberPermission: String, CaseIterable, Sendable {
  case editorsAddMembers = "editorsCanAddMembers"
  case editorsChangeRoles = "editorsCanChangeRoles"
}

/// Everything but the role that spaces depend on.
public struct SpaceContext: Hashable, Sendable {
  public var hasSpaces: Bool
  public var hasSpaceAlbums: Bool
  public var hasAlbumFolders: Bool
  public var hasAlbumHiding: Bool
  public var hasPersonAutoAdd: Bool
  public var hasFacialRecognition: Bool
  public var readOnly: Bool
  public var isOnline: Bool

  public init(_ capabilities: Capabilities = .unknown, readOnly: Bool = false, isOnline: Bool = true) {
    hasSpaces = capabilities.contains(.sharedSpaces)
    hasSpaceAlbums = capabilities.contains(.spaceAlbums)
    hasAlbumFolders = hasSpaceAlbums && capabilities.contains(.spaceAlbumFolders)
    hasAlbumHiding = hasSpaceAlbums && capabilities.contains(.spaceAlbumHiding)
    hasPersonAutoAdd = hasSpaces && capabilities.contains(.spacePersonAutoAdd)
    hasFacialRecognition = capabilities.contains(.facialRecognition)
    self.readOnly = readOnly
    self.isOnline = isOnline
  }
}

/// Whoever made a space owns it, also where their own membership has not arrived (`space_permissions.dart`). Nobody signed in has
/// no role.
public func spaceRole(createdBy: RemoteId, member: SpaceRole?, viewer: RemoteId?) -> SpaceRole? {
  guard let viewer else { return nil }
  return createdBy == viewer ? .owner : member
}

/// What is offered to `role`. `management` is nil where the server has none or it has not been read; `hasPeople` is false only where
/// the space has face recognition turned off.
public func spaceAccess(
  _ operation: SpaceOperation, _ role: SpaceRole?, _ context: SpaceContext, management: MemberManagement? = nil, hasPeople: Bool = true
) -> AlbumAccess {
  guard let role, context.hasSpaces else { return .hidden }
  let isOwner = role == .owner, isEditor = isOwner || role == .editor
  func looking(_ offered: Bool) -> AlbumAccess { offered && !context.readOnly ? .allowed : .hidden }
  func doing(_ offered: Bool) -> AlbumAccess { !offered || context.readOnly ? .hidden : context.isOnline ? .allowed : .offline }
  func managing(_ offered: Bool) -> AlbumAccess { offered && context.isOnline && !context.readOnly ? .allowed : .hidden }
  return switch operation {
  case .viewMembers: looking(true)
  case .viewPeople: looking(hasPeople)
  case .viewAlbums: looking(context.hasSpaceAlbums)
  case .showInTimeline, .setPreferences: doing(true)
  case .leave: doing(!isOwner)
  case .edit, .setCover, .addPhotos, .removePhotos: doing(isEditor)
  case .linkAlbum: doing(isEditor && context.hasSpaceAlbums)
  // What the server says is for the role it was said to; a viewer is never given it, whatever was kept.
  case .addMembers: managing(isOwner || role == .editor && management?.canAddMembers == true)
  case .changeRoles: managing(isOwner || role == .editor && management?.canChangeRoles == true)
  case .setMemberPermissions: managing(isOwner && management != nil)
  case .removeMembers: managing(isOwner)
  case .delete: doing(isOwner)
  }
}

public enum MemberAction: CaseIterable, Sendable { case makeEditor, makeViewer, remove, leave }

/// What tapping a member offers (`space_members.page.dart`). An owner is never touched here, nor somebody whose role is not known.
public func memberActions(
  member: RemoteId, memberRole: SpaceRole?, viewer: RemoteId?, viewerRole: SpaceRole?, createdBy: RemoteId, management: MemberManagement?,
  context: SpaceContext
) -> Set<MemberAction> {
  func allowed(_ operation: SpaceOperation) -> Bool { spaceAccess(operation, viewerRole, context, management: management) == .allowed }
  var out = Set<MemberAction>()
  let target = spaceRole(createdBy: createdBy, member: memberRole, viewer: member)
  if member != viewer, target == .editor || target == .viewer {
    if allowed(.changeRoles) { out.formUnion([.makeEditor, .makeViewer]) }
    if allowed(.removeMembers) { out.insert(.remove) }
  }
  if member == viewer, allowed(.leave) { out.insert(.leave) }
  return out
}

/// A long press on a space's card. A viewer gets no menu: it would be empty (`spaces.page.dart`).
public func spaceCardActions(_ role: SpaceRole?, _ context: SpaceContext) -> [SpaceOperation] {
  [.edit, .delete].filter { spaceAccess($0, role, context) != .hidden }
}

public enum SpacePickProblem: Hashable, Sendable {
  /// One of them is somebody else's: the server takes a request only when every photo of it is the sender's to share.
  case notYours
  case locked
  /// More than one request takes.
  case tooMany
}

/// Of one request, as the server has it (`kMaxSpaceAssetsPerRequest`).
public let maxSpaceAssets = 50_000

/// Why photos cannot go into any space, or nil when they can (`selection_targets.dart`). `owner` is nil for what is only on this
/// device, which is uploaded as the viewer's. Nobody signed in: nothing can.
public func spacePickProblem(_ photos: [(owner: RemoteId?, isLocked: Bool)], viewer: RemoteId?) -> SpacePickProblem? {
  if photos.contains(where: \.isLocked) { return .locked }
  if photos.contains(where: { photo in viewer == nil || photo.owner.map { $0 != viewer } ?? false }) { return .notYours }
  return photos.count > maxSpaceAssets ? .tooMany : nil
}
