#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// A new album: its name, its description, and what it begins with.
struct CreateAlbumScreen: View {
  private let albums: AlbumsFeature
  private let made: (RemoteId) -> Void
  @State private var model: CreateAlbumModel
  @State private var picking = false
  @State private var asksToClose = false
  @State private var failure: String?
  @FocusState private var isNaming: Bool
  @Environment(\.motionPolicy) private var policy
  @Environment(\.dismiss) private var dismiss
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr

  init(_ albums: AlbumsFeature, photos: [AssetRef] = [], made: @escaping (RemoteId) -> Void) {
    self.albums = albums
    self.made = made
    _model = State(initialValue: CreateAlbumModel(albums.ports, photos: photos))
  }

  var body: some View {
    NavigationStack {
      Form {
        if model.isOffline { Section { Notice(tr(S.album_needs_server)) } }
        if let failure { Section { Notice(failure, .problem) } }
        Section {
          TextField(tr(S.album_name), text: $model.name).font(.title2.weight(.bold)).focused($isNaming).accessibilityIdentifier("album-name")
          TextField(tr(S.add_a_description), text: $model.description, axis: .vertical).lineLimit(1...3)
            .accessibilityIdentifier("album-description")
        }
        Section {
          if !model.photos.isEmpty { chosen }
          Button(tr(model.photos.isEmpty ? S.create_shared_album_page_share_select_photos : S.add_photos), systemImage: "photo.badge.plus") {
            isNaming = false
            picking = true
          }
          .accessibilityIdentifier("choose-photos")
        } header: {
          if !model.photos.isEmpty { Text(tr(S.memory_assets_count, ["count": .number(model.photos.count)])).textCase(nil) }
        }
      }
      .formWidth()
      .pageColor()
      .navigationTitle(tr(S.create_album))
      .inlineTitle()
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(tr(S.cancel), systemImage: "xmark", role: .cancel) { if isBegun { asksToClose = true } else { dismiss() } }
            .confirmationDialog(tr(S.workflow_navigation_prompt), isPresented: $asksToClose, titleVisibility: .visible) {
              Button(tr(S.editor_discard_edits_confirm), role: .destructive) { dismiss() }
            }
        }
        ToolbarItem(placement: .confirmationAction) {
          if model.isCreating { ProgressView() } else {
            Button(tr(S.create), role: .confirm, action: create).disabled(!model.canCreate).accessibilityIdentifier("create")
          }
        }
      }
    }
    .interactiveDismissDisabled(isBegun)
    .task { await model.run() }
    .onAppear { isNaming = true }
    .fullScreenCover(isPresented: $picking) {
      // What was chosen before stays chosen, and is not asked for twice.
      PhotoPickerScreen(albums, locked: { [photos = model.photos] in Set(photos.map(\.row)) }) { model.add($0) }
    }
  }

  private var isBegun: Bool { model.isCreating || !model.name.trimmed.isEmpty || !model.description.trimmed.isEmpty || !model.photos.isEmpty }

  private var chosen: some View {
    LazyVGrid(columns: [GridItem(.adaptive(minimum: 72), spacing: 2)], spacing: 2) {
      ForEach(model.photos, id: \.row) { photo in
        Button {
          withAnimation(policy.move(Motion.snappy)) { model.remove(photo) }
        } label: {
          PhotoCover(albums.pictures.thumbs, photo.row, color: 0).aspectRatio(1, contentMode: .fill)
            .overlay(alignment: .topTrailing) {
              Image(systemName: "xmark.circle.fill").symbolRenderingMode(.palette).foregroundStyle(.white, .black.opacity(0.5)).padding(4)
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tr(S.remove))
      }
    }
    .clipShape(.rect(cornerRadius: Corner.medium, style: .continuous))
    .listRowInsets(EdgeInsets())
  }

  private func create() {
    isNaming = false
    failure = nil
    Task {
      guard let result = await model.create() else { return }
      guard result.error == nil else {
        Haptics.shared.play(.reject)
        failure = tr(S.errors_failed_to_create_album)
        return
      }
      Haptics.shared.play(.confirm)
      if result.notUploading > 0 { shell.say(tr(S.add_to_album_bottom_sheet_some_local_assets)) }
      if let album = result.created { made(album) }
      dismiss()
    }
  }
}

/// Name, description, date.
struct EditAlbumScreen: View {
  @State private var model: EditAlbumModel
  @State private var failure: String?
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  init(_ model: EditAlbumModel) { _model = State(initialValue: model) }

  var body: some View {
    NavigationStack {
      Form {
        if let failure { Section { Notice(failure, .problem) } }
        Section {
          TextField(tr(S.album_name), text: $model.name).accessibilityIdentifier("album-name")
        } header: {
          Text(tr(S.album_name)).textCase(nil)
        } footer: {
          if !model.isNamed { Text(tr(S.name_required)).foregroundStyle(.red) }
        }
        Section {
          TextField(tr(S.add_a_description), text: $model.description, axis: .vertical).lineLimit(2...6).accessibilityIdentifier("album-description")
        } header: {
          Text(tr(S.description)).textCase(nil)
        }
        Section { DatePicker(tr(S.date_created), selection: $model.date).accessibilityIdentifier("album-date") }
      }
      .formWidth()
      .pageColor()
      .navigationTitle(tr(S.edit_album))
      .inlineTitle()
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(tr(S.cancel), systemImage: "xmark", role: .cancel) { dismiss() }.disabled(model.isSaving)
        }
        ToolbarItem(placement: .confirmationAction) {
          if model.isSaving { ProgressView() } else {
            Button(tr(S.save), role: .confirm, action: save).disabled(!model.isNamed).accessibilityIdentifier("save")
          }
        }
      }
    }
    .interactiveDismissDisabled(model.hasChanged || model.isSaving)
    .presentationDetents([.medium, .large])
  }

  private func save() {
    failure = nil
    Task {
      switch await model.commit() {
      case nil:
        Haptics.shared.play(.confirm)
        dismiss()
      case .unsupported:
        // It took the rest.
        Haptics.shared.play(.reject)
        failure = tr(S.errors_unable_to_change_date)
      case .some:
        Haptics.shared.play(.reject)
        failure = tr(S.errors_unable_to_update_album_info)
      }
    }
  }
}

/// Likes and comments, who is in it, the spaces it is in.
struct AlbumOptionsScreen: View {
  private let albums: AlbumsFeature
  private let left: () -> Void
  @State private var model: AlbumOptionsModel
  @State private var inviting = false
  @State private var leaving = false
  @State private var removing: AlbumUser?
  @State private var unlinking: AlbumSpaceLink?
  @State private var failure: String?
  @Environment(\.dismiss) private var dismiss
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr

  init(_ albums: AlbumsFeature, _ model: AlbumOptionsModel, left: @escaping () -> Void) {
    self.albums = albums
    self.left = left
    _model = State(initialValue: model)
  }

  var body: some View {
    NavigationStack {
      List {
        if !model.status.context.isOnline { Section { Notice(tr(S.album_needs_server)) } }
        if let failure { Section { Notice(failure, .problem) } }
        activity
        people
        spaces
      }
      .formWidth()
      .pageColor()
      .navigationTitle(tr(S.options))
      .inlineTitle()
      .toolbar { ConfirmButton { dismiss() } }
      .navigationDestination(isPresented: $inviting) {
        InviteScreen(albums, InviteModel(model.id, albums.ports), isPushed: true) { shell.say(tr(S.users_added_to_album_count, ["count": .number($0)])) }
      }
    }
    .task { await model.run() }
    .confirmationDialog(tr(S.leave_album), isPresented: $leaving, titleVisibility: .visible) {
      Button(tr(S.leave_album), role: .destructive) { run(S.shared_album_section_people_action_error, then: left) { await model.leave() } }
      Button(tr(S.cancel), role: .cancel) {}
    } message: {
      Text(tr(S.album_leave_confirmation_ios, ["album": .text(model.details?.album.name ?? "")]))
    }
    .confirmationDialog(
      tr(S.album_remove_user), isPresented: Binding { removing != nil } set: { if !$0 { removing = nil } }, titleVisibility: .visible,
      presenting: removing
    ) { user in
      Button(tr(S.remove_user), role: .destructive) { run(S.shared_album_section_people_action_error) { await model.remove(user) } }
      Button(tr(S.cancel), role: .cancel) {}
    } message: { user in
      Text(tr(S.album_remove_user_confirmation, ["user": .text(user.name)]))
    }
    .confirmationDialog(
      unlinking.map { tr(S.unlink_album_from_space, ["space": .text($0.name)]) } ?? "",
      isPresented: Binding { unlinking != nil } set: { if !$0 { unlinking = nil } }, titleVisibility: .visible, presenting: unlinking
    ) { link in
      Button(tr(S.spaces_linked_albums_unlink), role: .destructive) { run(S.spaces_linked_albums_error_unlink) { await model.unlink(link) } }
      Button(tr(S.cancel), role: .cancel) {}
    } message: { link in
      Text(tr(S.unlink_album_from_space_confirmation, ["space": .text(link.name)]))
    }
  }

  @ViewBuilder private var activity: some View {
    let access = model.access(.setActivity)
    if access != .hidden {
      Section {
        Toggle(isOn: Binding { model.isActivityOn } set: { on in run(S.errors_unable_to_update_album_info) { await model.setActivity(on) } }) {
          Text(tr(S.comments_and_likes))
          Text(tr(S.let_others_respond))
        }
        .disabled(access == .offline || model.activity != nil)
        .accessibilityIdentifier("activity")
      }
    }
  }

  private var people: some View {
    Section {
      if model.access(.addUsers) != .hidden {
        Button(tr(S.invite_people), systemImage: "person.badge.plus") { inviting = true }
          .disabled(model.access(.addUsers) == .offline).accessibilityIdentifier("invite")
      }
      ForEach(model.details?.members ?? []) { member in
        PersonRow(albums: albums, user: member.user) {
          if member.role == .owner { Text(tr(S.owner)).foregroundStyle(.secondary) } else { menu(member) }
        }
      }
      if model.access(.leave) != .hidden {
        Button(tr(S.leave_album), systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { leaving = true }
          .disabled(model.access(.leave) == .offline).accessibilityIdentifier("leave")
      }
    } header: {
      Text(tr(S.people)).textCase(nil)
    }
  }

  @ViewBuilder private func menu(_ member: AlbumMember) -> some View {
    if model.busy.contains(member.id) {
      ProgressView()
    } else if model.access(.removeUsers) != .hidden {
      Button(tr(S.remove_user), systemImage: "person.badge.minus", role: .destructive) { removing = member.user }
        .labelStyle(.iconOnly).buttonStyle(.borderless).frame(minWidth: 44, minHeight: 44)
        .disabled(model.access(.removeUsers) == .offline)
    }
  }

  @ViewBuilder private var spaces: some View {
    if let links = model.links, !links.isEmpty {
      Section {
        ForEach(links) { link in
          HStack {
            VStack(alignment: .leading, spacing: 2) {
              Text(link.name)
              if !link.showsInTimeline { Text(tr(S.space_albums_hidden_from_space_photos)).font(.footnote).foregroundStyle(.secondary) }
            }
            Spacer(minLength: 0)
            if model.busy.contains(link.space) { ProgressView() } else {
              Button(tr(S.spaces_linked_albums_unlink), systemImage: "personalhotspot.slash", role: .destructive) { unlinking = link }
                .labelStyle(.iconOnly).buttonStyle(.borderless).frame(minWidth: 44, minHeight: 44)
                .disabled(model.access(.unlinkFromSpace) == .offline)
            }
          }
          .accessibilityElement(children: .contain)
        }
      } header: {
        Text(tr(S.linked_spaces)).textCase(nil)
      }
    }
  }

  private func run(_ failed: StringKey, then: (() -> Void)? = nil, _ work: @escaping () async -> AppError?) {
    failure = nil
    Task {
      if await work() == nil { then?() } else {
        Haptics.shared.play(.reject)
        failure = tr(failed)
      }
    }
  }
}

struct PersonRow<Trailing: View>: View {
  let albums: AlbumsFeature
  let user: AlbumUser
  @ViewBuilder let trailing: Trailing

  var body: some View {
    HStack(spacing: 12) {
      PersonCircle(albums.person(user), size: 40).accessibilityHidden(true)
      VStack(alignment: .leading, spacing: 1) {
        Text(user.name).font(.body.weight(.medium))
        Text(user.email).font(.footnote).foregroundStyle(.secondary)
      }
      Spacer(minLength: 0)
      trailing
    }
    .accessibilityElement(children: .combine)
  }
}

/// Whom to invite.
struct InviteScreen: View {
  private let albums: AlbumsFeature
  private let isPushed: Bool
  private let invited: (Int) -> Void
  @State private var model: InviteModel
  @State private var failure: String?
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  init(_ albums: AlbumsFeature, _ model: InviteModel, isPushed: Bool = false, invited: @escaping (Int) -> Void) {
    self.albums = albums
    self.isPushed = isPushed
    self.invited = invited
    _model = State(initialValue: model)
  }

  var body: some View {
    if isPushed { page } else { NavigationStack { page } }
  }

  private var page: some View {
    List {
      if let failure { Section { Notice(failure, .problem) } }
      if let users = model.users {
        if users.isEmpty { Section { Text(tr(S.album_share_no_users)).foregroundStyle(.secondary) } } else {
          Section {
            ForEach(model.shown) { user in row(user) }
            if model.shown.isEmpty { Text(tr(S.no_results)).foregroundStyle(.secondary) }
          } header: {
            Text(tr(S.suggestions)).textCase(nil)
          }
        }
      } else if model.hasFailed {
        Section { Notice(tr(S.scaffold_body_error_occurred), .problem) }
      } else {
        Section { ProgressView().frame(maxWidth: .infinity) }
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.invite_to_album))
    .inlineTitle()
    .searchable(text: $model.query)
    .interactiveDismissDisabled(model.isSending || !model.chosen.isEmpty)
    .toolbar {
      if !isPushed { CancelButton { dismiss() } }
      ToolbarItem(placement: .confirmationAction) {
        if model.isSending { ProgressView() } else {
          Button(tr(S.add), role: .confirm, action: send).disabled(model.chosen.isEmpty).accessibilityIdentifier("add-users")
        }
      }
    }
    .task { await model.read() }
  }

  private func row(_ user: AlbumUser) -> some View {
    let on = model.chosen.contains(user)
    return Button {
      Haptics.shared.play(.toggle)
      model.toggle(user)
    } label: {
      PersonRow(albums: albums, user: user) {
        Image(systemName: on ? "checkmark.circle.fill" : "circle").font(.title3).foregroundStyle(on ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityAddTraits(on ? .isSelected : [])
  }

  private func send() {
    failure = nil
    Task {
      let count = model.chosen.count
      if await model.send() == nil {
        Haptics.shared.play(.confirm)
        invited(count)
        dismiss()
      } else {
        Haptics.shared.play(.reject)
        failure = tr(S.errors_unable_to_add_album_users)
      }
    }
  }
}

// MARK: Uploads on their way into an album (17.4)

struct PendingPill: View {
  let summary: PendingSummary
  let open: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    Button(action: open) {
      HStack(spacing: 10) {
        if summary.failed == summary.count {
          Image(systemName: "exclamationmark.circle").foregroundStyle(.red)
        } else if summary.fraction > 0 {
          ProgressView(value: summary.fraction).progressViewStyle(.circular).controlSize(.small)
        } else {
          ProgressView().controlSize(.small)
        }
        Text(text).font(.subheadline.weight(.medium)).monospacedDigit().lineLimit(1)
        if summary.failed > 0, summary.failed < summary.count { Image(systemName: "exclamationmark.circle").foregroundStyle(.red) }
        Image(systemName: "chevron.up").font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
      }
      .padding(.horizontal, 16)
      .frame(minHeight: 44)
      .contentShape(.capsule)
    }
    .buttonStyle(.plain)
    .glassEffect(.regular.interactive(), in: .capsule)
    .dynamicTypeSize(...DynamicTypeSize.accessibility2)
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("pending-uploads")
  }

  private var text: String {
    let done = summary.fraction > 0 ? " · \(summary.fraction.formatted(.percent.precision(.fractionLength(0)).locale(tr.locale.locale)))" : ""
    return "\(tr(S.uploading)) \(summary.count.formatted(.number.locale(tr.locale.locale)))\(done)"
  }
}

struct PendingUploadsScreen: View {
  private let albums: AlbumsFeature
  private let model: AlbumPageModel
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  init(_ albums: AlbumsFeature, _ model: AlbumPageModel) {
    self.albums = albums
    self.model = model
  }

  var body: some View {
    let summary = PendingSummary(model.pending)
    NavigationStack {
      List {
        ForEach(model.pending) { one in row(one) }
        if let summary, summary.failed > 0 {
          Button(tr(S.clear_failed_count, ["count": .number(summary.failed)]), systemImage: "xmark.circle", role: .destructive) {
            Task { await model.clearFailedUploads() }
          }
          .accessibilityIdentifier("clear-failed")
        }
      }
      .pageColor()
      .navigationTitle("\(tr(S.uploading)) (\(model.pending.count))")
      .inlineTitle()
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button(tr(S.close), systemImage: "xmark", role: .cancel) { dismiss() } }
        if summary?.canCancel == true {
          ToolbarItem(placement: .destructiveAction) {
            Button(tr(S.cancel), systemImage: "stop.circle") { Task { await model.cancelUploads() } }.labelStyle(.titleOnly)
              .accessibilityIdentifier("cancel-uploads")
          }
        }
      }
    }
    .presentationDetents([.medium, .large])
    // Nothing is left to say.
    .onChange(of: model.pending.isEmpty) { _, empty in if empty { dismiss() } }
  }

  private func row(_ one: PendingUpload) -> some View {
    HStack(spacing: 12) {
      VStack(alignment: .leading, spacing: 4) {
        Text(one.name).lineLimit(1).truncationMode(.middle)
        if one.isFailed {
          Text(one.reason ?? tr(S.timeline_tile_upload_failed)).font(.footnote).foregroundStyle(.red)
        } else if one.fraction > 0 {
          ProgressView(value: min(max(one.fraction, 0), 1))
        }
      }
      Spacer(minLength: 0)
      if one.isFailed { Image(systemName: "exclamationmark.circle").foregroundStyle(.red).accessibilityHidden(true) }
    }
    .accessibilityElement(children: .combine)
    .accessibilityValue(one.isFailed ? "" : one.fraction.formatted(.percent.precision(.fractionLength(0)).locale(tr.locale.locale)))
  }
}
#endif
