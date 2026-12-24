#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Somebody's picture in a circle, or their first letter.
struct Avatar: View {
  let book: SharingBook
  let user: SharingUser
  let side: CGFloat
  @State private var picture: CGImage?
  @Environment(\.displayScale) private var scale

  var body: some View {
    ZStack {
      Circle().fill(.tint.opacity(0.25))
      if let picture {
        Image(decorative: picture, scale: 1).resizable().scaledToFill()
      } else {
        Text(user.name.prefix(1).uppercased()).font(.system(size: side * 0.42, weight: .semibold))
      }
    }
    .frame(width: side, height: side)
    .clipShape(Circle())
    .accessibilityHidden(true)
    .task(id: "\(user.id)\(user.pictureChangedAt)") {
      guard user.hasPicture else { return }
      picture = await book.services.avatar(user, Int(side * scale))
    }
  }
}

/// Partners: who the viewer shares with, to remove, and who shares with them, to open.
public struct PartnersPage: View {
  @Bindable var model: PartnersModel
  @Environment(\.strings) private var strings
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 44
  @State private var choosing = false
  @State private var leaving: Partner?
  @Environment(ShellContext.self) private var shell: ShellContext?
  @State private var now = Int64(Date().timeIntervalSince1970 * 1000)

  public init(_ model: PartnersModel) { self.model = model }

  private var text: SharingText { SharingText(strings: strings) }

  public var body: some View {
    content
      .navigationTitle(strings(S.partners))
      .toolbar {
        if model.access.isOffered {
          ToolbarItem(placement: .primaryAction) {
            Button(strings(S.add_partner), systemImage: "person.badge.plus") { choosing = true }
              .disabled(model.access != .allowed)
          }
        }
      }
      .refreshable { model.appear() }
      .task {
        now = model.book.services.now()
        model.appear()
      }
      .sheet(isPresented: $choosing) { NavigationStack { PartnerPicker(model: model) { choosing = false } } }
      .confirmationDialog(
        strings(S.stop_photo_sharing), isPresented: Binding { leaving != nil } set: { if !$0 { leaving = nil } },
        titleVisibility: .visible, presenting: leaving
      ) { partner in
        Button(strings(S.remove), role: .destructive) { Task { await model.remove(partner.id) } }
      } message: { partner in
        Text(strings(S.partner_page_stop_sharing_content, ["partner": .text(partner.user.name)]))
      }
      .alert(model.failure ?? "", isPresented: Binding { model.failure != nil } set: { if !$0 { model.dismissFailure() } }) {
        Button(strings(S.done)) {}
      }
  }

  private var typed: String { shell?.typed(on: Route.partners) ?? "" }

  @ViewBuilder private var content: some View {
    let said = model.partners
    if let partners = said.value {
      List {
        if model.access == .disabled(.offline) { Notice(strings(S.sharing_changes_need_server), .note) }
        Section(strings(S.shared_by_you)) {
          if partners.sharedWith.isEmpty { Text(strings(S.partner_page_empty_message)).foregroundStyle(.secondary) }
          ForEach(SharingText.matching(partners.sharedWith, typed)) { partner in
            HStack(spacing: 12) {
              Avatar(book: model.book, user: partner.user, side: side)
              names(partner.user)
              Spacer(minLength: 0)
              if model.access.isOffered {
                Button(strings(S.remove), systemImage: "person.badge.minus", role: .destructive) { leaving = partner }
                  .labelStyle(.iconOnly).buttonStyle(.borderless).frame(minWidth: 44, minHeight: 44)
                  .disabled(model.access != .allowed || model.busy.contains(partner.id))
              }
            }
            .accessibilityElement(children: .combine)
          }
        }
        Section(strings(S.shared_with_me)) {
          ForEach(SharingText.matching(partners.sharedBy, typed)) { partner in
            Button {
              model.book.hooks.openPartner?(partner)
            } label: {
              HStack(spacing: 12) {
                Avatar(book: model.book, user: partner.user, side: side)
                names(partner.user)
                Spacer(minLength: 0)
                if partner.inTimeline {
                  Image(systemName: "photo.on.rectangle").foregroundStyle(.secondary)
                    .accessibilityLabel(strings(S.show_in_timeline))
                }
              }
              .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(model.book.hooks.openPartner == nil)
            .accessibilityElement(children: .combine)
          }
        }
      }
      .pageColor()
    } else if said.isMissing {
      ContentUnavailableView {
        Label(strings(S.partners), systemImage: "person.2.slash")
      } description: {
        if let why = text.needs(said.error) { Text(why) }
      } actions: {
        Button(strings(S.retry)) { model.appear() }.button(.secondary)
      }
    } else {
      ProgressView().accessibilityLabel(strings(S.loading))
    }
  }

  private func names(_ user: SharingUser) -> some View {
    VStack(alignment: .leading, spacing: 2) {
      Text(user.name).font(.headline)
      if !user.email.isEmpty {
        Text(user.email).font(.subheadline).foregroundStyle(.secondary).environment(\.layoutDirection, .leftToRight)
      }
    }
  }
}

/// Whom to begin to share with: everybody who is not shared with yet, by name.
struct PartnerPicker: View {
  let model: PartnersModel
  let done: () -> Void
  @Environment(\.strings) private var strings
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 40

  var body: some View {
    Group {
      switch model.candidates {
      case nil: ProgressView().accessibilityLabel(strings(S.loading))
      case let .failure(error)?:
        ContentUnavailableView {
          Label(strings(S.errors_unable_to_add_partners), systemImage: "person.2.slash")
        } description: {
          if let why = SharingText(strings: strings).needs(error) { Text(why) }
        } actions: {
          Button(strings(S.retry)) { Task { await model.loadCandidates() } }.button(.secondary)
        }
      case let .success(users)?:
        if users.isEmpty {
          ContentUnavailableView(strings(S.partner_page_no_more_users), systemImage: "person.2")
        } else {
          List(users) { user in
            Button {
              Task {
                await model.add(user)
                if model.failure == nil { done() }
              }
            } label: {
              HStack(spacing: 12) {
                Avatar(book: model.book, user: user, side: side)
                VStack(alignment: .leading) {
                  Text(user.name)
                  Text(user.email).font(.subheadline).foregroundStyle(.secondary)
                }
              }
            }
            .disabled(model.busy.contains(user.id) || model.access != .allowed)
          }
          .pageColor()
        }
      }
    }
    .navigationTitle(strings(S.partner_page_select_partner))
    .inlineTitle()
    .toolbar { CancelButton(action: done) }
    .task { await model.loadCandidates() }
  }
}

/// A partner's photos: the switch to show them in the timeline above whatever grid the host gives. The grid and its
/// selection (share, download, add to albums: `ActionSurface.partner`) are the host's.
public struct PartnerPage<Photos: View>: View {
  let model: PartnerModel
  let photos: (_ header: AnyView) -> Photos
  @Environment(\.strings) private var strings

  public init(_ model: PartnerModel, @ViewBuilder photos: @escaping (_ header: AnyView) -> Photos) {
    self.model = model
    self.photos = photos
  }

  public var body: some View {
    Group {
      if model.isGone {
        ContentUnavailableView(strings(S.partner_gone), systemImage: "person.crop.circle.badge.xmark")
      } else {
        photos(AnyView(PartnerSwitch(model: model)))
      }
    }
    .navigationTitle(model.partner.map { strings(S.partner_list_user_photos, ["user": .text($0.user.name)]) } ?? "")
    .task { model.appear() }
  }
}

/// Switched when the server has confirmed it, and not before.
public struct PartnerSwitch: View {
  let model: PartnerModel
  @Environment(\.strings) private var strings

  public init(model: PartnerModel) { self.model = model }

  public var body: some View {
    let access = model.access
    if access.isOffered, let partner = model.partner {
      VStack(alignment: .leading, spacing: 6) {
        Toggle(isOn: Binding(get: { partner.inTimeline }, set: { on in Task { await model.show(on) } })) {
          VStack(alignment: .leading, spacing: 2) {
            Text(strings(S.show_in_timeline)).font(.headline)
            Text(strings(access == .allowed ? S.show_in_timeline_setting_description : S.sharing_changes_need_server))
              .font(.subheadline).foregroundStyle(.secondary)
          }
        }
        .disabled(access != .allowed || model.isBusy)
        if let failure = model.failure { Notice(failure, .problem) }
      }
      .padding()
      .background(.background.secondary, in: RoundedRectangle(cornerRadius: Corner.large))
      .padding(.horizontal)
    }
  }
}
#endif
