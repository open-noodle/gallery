import CoreModel
import Foundation
import Testing

/// Members and their roles, the cards and what may be shared. Who is offered what in a space is the cases of
/// `gallery-android/fixtures/collection_access` (`CollectionAccessFixtureTests`).
struct SpacePolicyTests {
  private static let roles: [SpaceRole?] = [.owner, .editor, .viewer, nil]
  private static let all = Capabilities([.sharedSpaces, .spaceAlbums], loaded: true)

  /// The page's own way in to linking an album, which the shared cases do not name: as `SpaceAlbumOperation.link`.
  @Test func anAlbumIsLinkedByWhoeverMayWriteWhereTheServerHasThem() {
    let context = SpaceContext(Self.all)
    #expect(Self.roles.map { spaceAccess(.linkAlbum, $0, context) } == [.allowed, .allowed, .hidden, .hidden])
    #expect(spaceAccess(.linkAlbum, .owner, SpaceContext(Self.all, isOnline: false)) == .offline)
    #expect(spaceAccess(.linkAlbum, .owner, SpaceContext(Capabilities([.sharedSpaces], loaded: true))) == .hidden)
  }

  /// `2026-10-24-space-editor-member-management-design.md`: an editor gets the space's setting, or the server's where the space has
  /// none; owners always; viewers and outsiders never. Every combination, each role.
  @Test func editorsManageMembersOnlyAsTheOwnerAndTheServerLet() {
    let bools = [true, false], tri: [Bool?] = [nil, true, false]
    for role in Self.roles {
      for add in tri {
        for change in tri {
          for serverAdd in bools {
            for serverChange in bools {
              // What the server sends for this role, from the design's words.
              let isEditor = role == .editor, isOwner = role == .owner
              let mayAdd = isOwner || isEditor && (add ?? serverAdd)
              let mayChange = isOwner || isEditor && (change ?? serverChange)
              let management = MemberManagement(
                editorsCanAddMembers: add, editorsCanChangeRoles: change, serverEditorsCanAddMembers: serverAdd,
                serverEditorsCanChangeRoles: serverChange, canAddMembers: mayAdd, canChangeRoles: mayChange
              )
              let at = "\(String(describing: role)) space \(String(describing: add))/\(String(describing: change)) server \(serverAdd)/\(serverChange)"
              func allowed(_ operation: SpaceOperation, online: Bool = true) -> Bool {
                spaceAccess(operation, role, SpaceContext(Self.all, isOnline: online), management: management) == .allowed
              }
              #expect(allowed(.addMembers) == mayAdd, "\(at)")
              #expect(allowed(.changeRoles) == mayChange, "\(at)")
              #expect(allowed(.setMemberPermissions) == isOwner, "\(at)")
              #expect(allowed(.removeMembers) == isOwner, "\(at)")
              for operation in [SpaceOperation.addMembers, .changeRoles, .setMemberPermissions, .removeMembers] {
                #expect(!allowed(operation, online: false), "\(at) offline")
              }
              for operation in SpaceOperation.allCases where ![.addMembers, .changeRoles, .setMemberPermissions].contains(operation) {
                #expect(allowed(operation) == (spaceAccess(operation, role, SpaceContext(Self.all)) == .allowed), "\(at) \(operation)")
              }
              #expect(management.setting(.editorsAddMembers) == add && management.setting(.editorsChangeRoles) == change)
              #expect(management.serverDefault(.editorsAddMembers) == serverAdd && management.serverDefault(.editorsChangeRoles) == serverChange)
            }
          }
        }
      }
    }
  }

  @Test func whatAServerSaidForAnotherRoleIsNotTakenForThisOne() {
    let stale = MemberManagement(canAddMembers: true, canChangeRoles: true)
    for role in [SpaceRole.viewer, nil] {
      #expect(spaceAccess(.addMembers, role, SpaceContext(Self.all), management: stale) == .hidden)
      #expect(spaceAccess(.changeRoles, role, SpaceContext(Self.all), management: stale) == .hidden)
    }
    let none = MemberManagement()
    #expect(spaceAccess(.addMembers, .owner, SpaceContext(Self.all), management: none) == .allowed, "owners always")
  }

  /// Who looks, and the role of whom they tap: the creator, another owner, an editor, a viewer, a role of a later server, themselves.
  @Test func whatTappingAMemberOffersForEveryPairOfRoles() {
    let change: Set<MemberAction> = [.makeEditor, .makeViewer], remove: Set<MemberAction> = [.remove], leave: Set<MemberAction> = [.leave]
    let off = MemberManagement(), on = MemberManagement(canAddMembers: true, canChangeRoles: true)
    func id(_ n: UInt64) -> RemoteId { RemoteId(high: 1, low: n) }
    let me = id(9), creator = id(1)
    let targets: [(RemoteId, SpaceRole?)] = [(creator, .viewer), (id(2), .owner), (id(3), .editor), (id(4), .viewer), (id(5), nil)]
    let cases: [(SpaceRole?, MemberManagement?, [Set<MemberAction>], Set<MemberAction>)] = [
      (.owner, nil, [[], [], change.union(remove), change.union(remove), []], []),
      (.owner, off, [[], [], change.union(remove), change.union(remove), []], []),
      (.editor, nil, [[], [], [], [], []], leave),
      (.editor, off, [[], [], [], [], []], leave),
      (.editor, on, [[], [], change, change, []], leave),
      (.viewer, on, [[], [], [], [], []], leave),
      (nil, on, [[], [], [], [], []], []),
    ]
    for (role, management, wants, own) in cases {
      for ((member, memberRole), want) in zip(targets, wants) {
        let got = memberActions(
          member: member, memberRole: memberRole, viewer: me, viewerRole: role, createdBy: creator, management: management, context: SpaceContext(Self.all)
        )
        #expect(got == want, "\(String(describing: role)) on \(member)")
        for context in [SpaceContext(Self.all, isOnline: false), SpaceContext(Self.all, readOnly: true)] {
          #expect(memberActions(
            member: member, memberRole: memberRole, viewer: me, viewerRole: role, createdBy: creator, management: management, context: context
          ).isEmpty)
        }
      }
      let mine = memberActions(member: me, memberRole: role, viewer: me, viewerRole: role, createdBy: creator, management: management, context: SpaceContext(Self.all))
      #expect(mine == own, "\(String(describing: role)) on themselves")
    }
  }

  @Test func whoeverMadeASpaceOwnsIt() {
    let me = RemoteId(high: 1, low: 1), other = RemoteId(high: 1, low: 2)
    for member in SpaceRole.allCases + [nil] {
      #expect(spaceRole(createdBy: me, member: member, viewer: me) == .owner)
      #expect(spaceRole(createdBy: other, member: member, viewer: me) == member)
      #expect(spaceRole(createdBy: me, member: member, viewer: nil) == nil, "nobody signed in")
    }
    #expect(SpaceRole(wire: "admin") == nil && SpaceRole(wire: nil) == nil && SpaceRole(wire: "editor") == .editor)
  }

  @Test func aViewerGetsNoMenuOnACard() {
    let context = SpaceContext(Self.all)
    #expect(spaceCardActions(.owner, context) == [.edit, .delete])
    #expect(spaceCardActions(.editor, context) == [.edit])
    #expect(spaceCardActions(.viewer, context).isEmpty && spaceCardActions(nil, context).isEmpty)
    #expect(spaceCardActions(.editor, SpaceContext(Self.all, isOnline: false)) == [.edit], "shown, disabled")
  }

  /// `selection_targets_test.dart`.
  @Test func photosGoIntoASpaceOnlyWhenEveryOneIsTheViewersAndNoneIsLocked() {
    let me = RemoteId(high: 1, low: 1), other = RemoteId(high: 1, low: 2)
    #expect(spacePickProblem([(owner: me, isLocked: false), (owner: nil, isLocked: false)], viewer: me) == nil, "what is only here is uploaded as theirs")
    #expect(spacePickProblem([(owner: me, isLocked: false), (owner: other, isLocked: false)], viewer: me) == .notYours)
    #expect(spacePickProblem([(owner: me, isLocked: true), (owner: other, isLocked: false)], viewer: me) == .locked)
    #expect(spacePickProblem([(owner: nil, isLocked: false)], viewer: nil) == .notYours, "nobody signed in: nothing can")
    #expect(spacePickProblem([], viewer: nil) == nil)
    let limit = Array(repeating: (owner: Optional(me), isLocked: false), count: maxSpaceAssets)
    #expect(spacePickProblem(limit, viewer: me) == nil, "the limit itself is fine")
    #expect(spacePickProblem(limit + [(owner: me, isLocked: false)], viewer: me) == .tooMany)
  }
}
