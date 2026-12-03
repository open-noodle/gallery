#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Who is in a space, and what the viewer may do about them (18b, `space_members.page.dart`). Leaving closes it and the space's page
/// without asking for either again.
struct MembersScreen: View {
  private let spaces: SpacesFeature
  private let leave: () async -> AppError?
  @State private var model: MembersModel
  @State private var acting: SpaceMember?
  @State private var confirming: Confirm?
  @State private var inviting = false
  @Environment(ShellContext.self) private var shell
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  private enum Confirm: Identifiable {
    case remove(SpaceMember), leave
    var id: String {
      switch self {
      case let .remove(member): "remove-\(member.id)"
      case .leave: "leave"
      }
    }
  }

  init(_ spaces: SpacesFeature, _ model: MembersModel, leave: @escaping () async -> AppError?) {
    self.spaces = spaces
    self.leave = leave
    _model = State(initialValue: model)
  }

  var body: some View {
    NavigationStack {
      List {
        if model.access(.setMemberPermissions) == .allowed, let management = model.space?.management {
          Section { ForEach(MemberPermission.allCases, id: \.self) { choice($0, management) } }
        }
        Section {
          ForEach(model.members) { row($0) }
        } footer: {
          if !model.status.context.isOnline { Text(tr(S.sharing_changes_need_server)) }
        }
      }
      .pageColor()
      .navigationTitle(tr(S.members))
      .inlineTitle()
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button(tr(S.close), systemImage: "xmark", role: .cancel) { dismiss() } }
        if model.access(.addMembers) == .allowed {
          ToolbarItem(placement: .primaryAction) {
            Button(tr(S.spaces_add_members), systemImage: "person.badge.plus") { inviting = true }.accessibilityIdentifier("add-members")
          }
        }
      }
      .navigationDestination(isPresented: $inviting) {
        InviteScreen(spaces, InviteModel(model.id, members: Set(model.members.map(\.id)), spaces.ports))
      }
      .confirmationDialog(acting?.user.name ?? "", isPresented: Binding { acting != nil } set: { if !$0 { acting = nil } }, titleVisibility: .visible, presenting: acting) { member in
        actions(member)
      }
      .alert(
        confirmTitle, isPresented: Binding { confirming != nil } set: { if !$0 { confirming = nil } }, presenting: confirming
      ) { confirm in
        switch confirm {
        case let .remove(member): Button(tr(S.remove), role: .destructive) { remove(member) }
        case .leave: Button(tr(S.leave), role: .destructive) { leaveSpace() }
        }
        Button(tr(S.cancel), role: .cancel) {}
      } message: { confirm in
        switch confirm {
        case let .remove(member): Text(tr(S.spaces_remove_member_confirmation, ["name": .text(member.user.name)]))
        case .leave: Text(tr(S.spaces_leave_confirmation, ["name": .text(model.space?.name ?? "")]))
        }
      }
    }
    .task { await model.run() }
  }

  private var confirmTitle: String {
    switch confirming {
    case .remove: tr(S.spaces_remove_member)
    case .leave, nil: tr(S.spaces_leave)
    }
  }

  // MARK: The owner's two settings, each server default, on or off

  private func choice(_ permission: MemberPermission, _ management: MemberManagement) -> some View {
    let title = tr(permission == .editorsAddMembers ? S.spaces_editors_can_add_members : S.spaces_editors_can_change_roles)
    let standard = tr(management.serverDefault(permission) ? S.spaces_member_permission_server_default_on : S.spaces_member_permission_server_default_off)
    return Picker(title, selection: Binding { Choice(model.setting(permission)) } set: { permit(permission, $0.value) }) {
      Text(standard).tag(Choice.standard)
      Text(tr(S.spaces_member_permission_on)).tag(Choice.on)
      Text(tr(S.spaces_member_permission_off)).tag(Choice.off)
    }
    .pickerStyle(.menu)
    .disabled(model.isBusy)
    .accessibilityIdentifier("permission-\(permission.rawValue)")
  }

  private enum Choice: Hashable {
    case standard, on, off
    init(_ value: Bool?) { self = value.map { $0 ? .on : .off } ?? .standard }
    var value: Bool? { self == .standard ? nil : self == .on }
  }

  private func permit(_ permission: MemberPermission, _ allowed: Bool?) {
    Task {
      if await model.permit(permission, allowed) != nil { refused(S.errors_unable_to_update_space) }
    }
  }

  // MARK: Members

  private func row(_ member: SpaceMember) -> some View {
    let actions = model.actions(member), isSelf = member.id == model.viewer
    return Button {
      if !actions.isEmpty { acting = member }
    } label: {
      HStack(spacing: 12) {
        PersonCircle(spaces.person(member.user), size: 40)
        VStack(alignment: .leading, spacing: 2) {
          Text(member.user.name.isEmpty ? member.user.email : member.user.name).font(.body.weight(.medium)).lineLimit(2)
          if !member.user.email.isEmpty { Text(member.user.email).font(.footnote).foregroundStyle(.secondary).lineLimit(1) }
        }
        Spacer(minLength: 8)
        let role = spaces.roleName(model.role(of: member))
        if !role.isEmpty {
          Text(role).font(.caption.weight(.semibold)).padding(.horizontal, 10).padding(.vertical, 4).background(.fill.secondary, in: .capsule)
        }
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    // Not dimmed: who cannot be acted on is still to be read.
    .allowsHitTesting(!actions.isEmpty)
    .accessibilityElement(children: .combine)
    .accessibilityRemoveTraits(actions.isEmpty ? .isButton : [])
    .accessibilityHint(isSelf ? tr(S.spaces_leave) : "")
    .accessibilityIdentifier("member")
  }

  @ViewBuilder private func actions(_ member: SpaceMember) -> some View {
    let actions = model.actions(member), role = model.role(of: member)
    if actions.contains(.makeEditor) {
      Button(tr(S.role_editor) + (role == .editor ? " ✓" : "")) { setRole(member, .editor) }.disabled(role == .editor)
    }
    if actions.contains(.makeViewer) {
      Button(tr(S.role_viewer) + (role == .viewer ? " ✓" : "")) { setRole(member, .viewer) }.disabled(role == .viewer)
    }
    if actions.contains(.remove) { Button(tr(S.remove_from_space), role: .destructive) { confirming = .remove(member) } }
    if actions.contains(.leave) { Button(tr(S.spaces_leave), role: .destructive) { confirming = .leave } }
  }

  private func setRole(_ member: SpaceMember, _ role: SpaceRole) {
    Task {
      if await model.setRole(member, role) != nil { return refused(S.errors_error_updating_member_role) }
      shell.say(tr(S.spaces_changed_role, ["name": .text(member.user.name), "role": .text(spaces.roleName(role))]))
    }
  }

  private func remove(_ member: SpaceMember) {
    Task {
      if await model.remove(member) != nil { return refused(S.errors_error_removing_member) }
      shell.say(tr(S.spaces_activity_was_removed, ["name": .text(member.user.name)]))
    }
  }

  private func leaveSpace() {
    Task {
      if await leave() != nil { return refused(S.spaces_leave_failed) }
      dismiss()
    }
  }

  private func refused(_ text: StringKey) {
    Haptics.shared.play(.reject)
    shell.say(tr(text))
  }
}

/// Everybody who can be invited, chosen in turn (`space_member_selection.page.dart`). They come in as viewers.
private struct InviteScreen: View {
  private let spaces: SpacesFeature
  @State private var model: InviteModel
  @State private var failure: String?
  @Environment(ShellContext.self) private var shell
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  init(_ spaces: SpacesFeature, _ model: InviteModel) {
    self.spaces = spaces
    _model = State(initialValue: model)
  }

  var body: some View {
    List {
      if let failure { Section { Notice(failure, .problem) } }
      if model.hasFailed { Section { Notice(tr(S.spaces_add_members_failed), .problem) } }
      Section(tr(S.suggestions)) {
        if model.users == nil { ProgressView().frame(maxWidth: .infinity) }
        if let users = model.users, users.isEmpty { Text(tr(S.spaces_no_users_to_add)).foregroundStyle(.secondary) }
        ForEach(model.users ?? []) { user in
          let isChosen = model.chosen.contains(user.id)
          Button { model.toggle(user) } label: {
            HStack(spacing: 12) {
              PersonCircle(spaces.person(user), size: 36)
              VStack(alignment: .leading, spacing: 2) {
                Text(user.name).font(.body.weight(.medium))
                Text(user.email).font(.footnote).foregroundStyle(.secondary)
              }
              Spacer(minLength: 8)
              Image(systemName: isChosen ? "checkmark.circle.fill" : "circle").foregroundStyle(isChosen ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
                .font(.title3).accessibilityHidden(true)
            }
            .contentShape(.rect)
          }
          .buttonStyle(.plain)
          .accessibilityElement(children: .combine)
          .accessibilityAddTraits(isChosen ? .isSelected : [])
          .accessibilityIdentifier("user")
        }
      }
    }
    .pageColor()
    .navigationTitle(tr(S.spaces_add_members))
    .inlineTitle()
    .toolbar {
      ToolbarItem(placement: .confirmationAction) {
        if model.isAdding { ProgressView() } else {
          Button(tr(S.add), role: .confirm, action: add).disabled(!model.canAdd).accessibilityIdentifier("add")
        }
      }
    }
    .task { await model.load() }
  }

  /// Those the server took stay in; the rest stays chosen, with the reason.
  private func add() {
    failure = nil
    Task {
      let result = await model.add()
      if !result.done.isEmpty { shell.say(tr(S.spaces_added_members, ["count": .number(result.done.count)])) }
      if result.error != nil {
        Haptics.shared.play(.reject)
        failure = tr(S.spaces_add_members_failed)
        return
      }
      Haptics.shared.play(.confirm)
      dismiss()
    }
  }
}
#endif
