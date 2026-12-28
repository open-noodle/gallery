#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

// MARK: the list

/// The viewer's links. The host gives it a navigation stack, and pushes `EditLinkPage` for a `SharedLink.ID` it is handed.
public struct SharedLinksPage: View {
  let book: SharingBook
  let edit: (RemoteId) -> Void
  @Environment(\.strings) private var strings
  @State private var asking: SharedLink?
  @State private var failure: String?
  @State private var now = Int64(Date().timeIntervalSince1970 * 1000)
  @Environment(ShellContext.self) private var shell: ShellContext?

  public init(_ book: SharingBook, edit: @escaping (RemoteId) -> Void) {
    self.book = book
    self.edit = edit
  }

  private var text: SharingText { SharingText(strings: strings) }

  public var body: some View {
    content
      .navigationTitle(strings(S.shared_link_app_bar_title))
      .refreshable { book.refreshLinks() }
      .task {
        now = book.services.now()
        book.refreshLinks()
      }
      .confirmationDialog(
        strings(S.delete_shared_link_dialog_title), isPresented: Binding { asking != nil } set: { if !$0 { asking = nil } },
        titleVisibility: .visible, presenting: asking
      ) { link in
        Button(strings(S.delete), role: .destructive) {
          Task {
            if let error = await book.delete(link.id) {
              failure = text.needs(error) ?? strings(S.errors_unable_to_delete_shared_link)
            }
          }
        }
      } message: { _ in Text(strings(S.confirm_delete_shared_link)) }
      .alert(failure ?? "", isPresented: Binding { failure != nil } set: { if !$0 { failure = nil } }) {
        Button(strings(S.done)) {}
      }
  }

  @ViewBuilder private var content: some View {
    let said = book.links
    let access = book.access(.deleteLink)
    if let links = said.value {
      List {
        if said.isStale, let last = text.lastKnown(said.readAt, now: now) { Notice(last, .note) }
        if links.isEmpty {
          ContentUnavailableView(strings(S.you_dont_have_any_shared_links), systemImage: "link")
        }
        let shown = text.matching(links, shell?.typed(on: Route.sharedLinks) ?? "")
        if shown.isEmpty, !links.isEmpty { ContentUnavailableView(strings(S.no_results), systemImage: "magnifyingglass") }
        ForEach(shown) { link in
          LinkRow(book: book, link: link, now: now, edit: { edit(link.id) }, delete: access == .allowed ? { asking = link } : nil)
        }
      }
      .pageColor()
    } else if said.isMissing {
      ContentUnavailableView {
        Label(strings(S.shared_links_load_failed), systemImage: "link.badge.plus")
      } description: {
        if let why = text.needs(said.error) { Text(why) }
      } actions: {
        Button(strings(S.retry)) { book.refreshLinks() }.button(.secondary)
      }
    } else {
      ProgressView().accessibilityLabel(strings(S.loading))
    }
  }
}

/// A link: what it is of, what may be done with it and how long it is good for. Copied by its menu, a long press or a screen
/// reader's action; shared from the menu.
struct LinkRow: View {
  let book: SharingBook
  let link: SharedLink
  let now: Int64
  let edit: () -> Void
  let delete: (() -> Void)?
  @Environment(\.strings) private var strings
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 56

  private var text: SharingText { SharingText(strings: strings) }

  var body: some View {
    let address = book.address(link)
    let expiry = text.expiry(Expiry.of(link.options.expiresAt, now: now))
    Button(action: edit) {
      HStack(spacing: 12) {
        Thumb(book: book, asset: link.thumbnail, side: side)
        VStack(alignment: .leading, spacing: 4) {
          Text(text.title(link)).font(.headline).lineLimit(2)
          Text(expiry).font(.subheadline).foregroundStyle(link.isExpired(now: now) ? Color.red : .secondary)
          chips
        }
        Spacer(minLength: 0)
      }
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .combine)
    .contextMenu {
      if let address {
        Button(strings(S.copy_link), systemImage: "doc.on.doc") { copy(address) }
        ShareLink(item: address) { Label(strings(S.share), systemImage: "square.and.arrow.up") }
      }
      Button(strings(S.edit_link), systemImage: "pencil", action: edit)
      if let delete { Button(strings(S.delete), systemImage: "trash", role: .destructive, action: delete) }
    }
    .swipeActions(edge: .trailing) {
      if let delete { Button(strings(S.delete), systemImage: "trash", role: .destructive, action: delete) }
    }
    .accessibilityActions {
      if let address { Button(strings(S.copy_link)) { copy(address) } }
      if let delete { Button(strings(S.delete), action: delete) }
    }
  }

  private func copy(_ address: String) {
    book.services.copy(address)
    book.services.feel(.confirm)
    AccessibilityNotification.Announcement(strings(S.shared_link_clipboard_copied_massage)).post()
  }

  /// What a visitor may do, in Flutter's order.
  private var chips: some View {
    let o = link.options
    let names = [
      o.allowUpload ? strings(S.upload) : nil, o.mayDownload ? strings(S.download) : nil,
      o.showMetadata ? strings(S.shared_link_info_chip_metadata) : nil, o.password.isEmpty ? nil : strings(S.password),
    ].compactMap { $0 }
    return Text(names.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary)
  }
}

/// A small picture of a photo of the server, or a plain symbol.
struct Thumb: View {
  let book: SharingBook
  let asset: RemoteId?
  let side: CGFloat
  @State private var picture: CGImage?
  @Environment(\.displayScale) private var scale

  var body: some View {
    ZStack {
      RoundedRectangle(cornerRadius: Corner.small).fill(.quaternary)
      if let picture {
        Image(decorative: picture, scale: 1).resizable().scaledToFill()
      } else {
        Image(systemName: "photo.on.rectangle").foregroundStyle(.secondary)
      }
    }
    .frame(width: side, height: side)
    .clipShape(RoundedRectangle(cornerRadius: Corner.small))
    .accessibilityHidden(true)
    .task(id: asset) {
      guard let asset else { return }
      picture = await book.services.photo(asset, Int(side * scale))
    }
  }
}

// MARK: the form

/// Description, password, custom address, what visitors may do and when it expires.
struct LinkForm: View {
  let options: LinkOptions
  let isEnabled: Bool
  let slugTaken: Bool
  let now: Int64
  let change: (LinkOptions) -> Void
  @Environment(\.strings) private var strings
  /// Which choice was made here: the time alone does not say.
  @State private var preset: ExpiryPreset?
  @State private var picking = false

  private var text: SharingText { SharingText(strings: strings) }

  private func bind<T>(_ path: WritableKeyPath<LinkOptions, T>) -> Binding<T> {
    Binding(get: { options[keyPath: path] }, set: { value in
      var next = options
      next[keyPath: path] = value
      change(next)
    })
  }

  var body: some View {
    Section {
      TextField(strings(S.description), text: bind(\.description), prompt: Text(strings(S.shared_link_edit_description_hint)), axis: .vertical)
      PlainField(strings(S.password), text: bind(\.password), content: .password, prompt: strings(S.shared_link_edit_password_hint))
    }
    .disabled(!isEnabled)
    Section {
      HStack(spacing: 2) {
        if !options.slug.isEmpty { Text("/s/").foregroundStyle(.secondary).accessibilityHidden(true) }
        PlainField(strings(S.shared_link_custom_url_title), text: bind(\.slug), content: .text)
      }
      .environment(\.layoutDirection, .leftToRight)
    } header: {
      Text(strings(S.shared_link_custom_url_title))
    } footer: {
      if slugTaken {
        Text(strings(S.shared_link_slug_taken)).foregroundStyle(.red)
      } else if options.slug.contains("/") {
        Text(strings(S.shared_link_custom_url_warning)).foregroundStyle(.orange)
      } else {
        Text(strings(S.shared_link_custom_url_description))
      }
    }
    .disabled(!isEnabled)
    Section {
      Toggle(strings(S.show_metadata), isOn: bind(\.showMetadata))
      // No download without metadata: an original shows all of it.
      Toggle(strings(S.allow_public_user_to_download), isOn: Binding(get: { options.mayDownload }, set: { on in
        var next = options
        next.allowDownload = on
        change(next)
      }))
      .disabled(!options.showMetadata)
      Toggle(strings(S.allow_public_user_to_upload), isOn: bind(\.allowUpload))
    }
    .disabled(!isEnabled)
    Section(strings(S.expire_after)) {
      Picker(strings(S.expire_after), selection: Binding(get: { preset }, set: { chosen in
        preset = chosen
        if let chosen {
          var next = options
          next.expiresAt = chosen.expiresAt(now: now)
          change(next)
        }
      })) {
        if preset == nil { Text(options.expiresAt.map(text.dayAndTime) ?? strings(S.never)).tag(ExpiryPreset?.none) }
        ForEach(ExpiryPreset.allCases, id: \.self) { p in Text(text.preset(p)).tag(Optional(p)) }
      }
      Text(options.expiresAt.map(text.dayAndTime) ?? strings(S.shared_link_expires_never))
        .foregroundStyle(options.expiresAt.map { $0 <= now } == true ? Color.red : .secondary)
      DatePicker(
        strings(S.edit_date_and_time),
        selection: Binding(
          get: { Date(timeIntervalSince1970: Double(options.expiresAt ?? now + 7 * 86_400_000) / 1000) },
          set: { date in
            preset = nil
            var next = options
            next.expiresAt = expiryChosen(Int64(date.timeIntervalSince1970 * 1000), now: now)
            change(next)
          }),
        in: Date(timeIntervalSince1970: Double(now) / 1000)...Date(timeIntervalSince1970: Double(now + 730 * 86_400_000) / 1000))
    }
    .disabled(!isEnabled)
    .onAppear { if preset == nil && options.expiresAt == nil { preset = .never } }
  }
}

/// An address to copy by touching it, or to share.
struct AddressCard: View {
  let address: String
  let copy: () -> Void
  @Environment(\.strings) private var strings

  var body: some View {
    VStack(alignment: .leading, spacing: 12) {
      Text(address).font(.body.monospaced()).textSelection(.enabled).environment(\.layoutDirection, .leftToRight)
      HStack {
        Button(strings(S.copy_link), systemImage: "doc.on.doc", action: copy).button(.secondary)
        ShareLink(item: address) { Label(strings(S.share), systemImage: "square.and.arrow.up") }.button(.secondary)
      }
    }
    .accessibilityElement(children: .contain)
  }
}

// MARK: making one

/// A new link of photos, an album or a space. The host presents it in a navigation stack; `done` closes it.
public struct NewLinkPage: View {
  @Bindable var model: NewLinkModel
  let done: () -> Void
  @Environment(\.strings) private var strings

  public init(_ model: NewLinkModel, done: @escaping () -> Void) {
    self.model = model
    self.done = done
  }

  public var body: some View {
    Form {
      if let made = model.made {
        Section {
          AddressCard(address: made) { model.book.services.copy(made) }
        } footer: {
          Text(strings(S.shared_link_clipboard_copied_massage))
        }
        Section { MainButton(strings(S.done), action: done) }
      } else if model.madeWithoutAddress {
        Notice(strings(S.shared_link_error_server_url_fetch), .warning)
        Section { MainButton(strings(S.done), action: done) }
      } else {
        form
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(strings(S.create_link_to_share))
    .inlineTitle()
    .toolbar { ToolbarItem(placement: .cancellationAction) { Button(strings(S.close), systemImage: "xmark", role: .cancel, action: done) } }
    .onChange(of: model.access == .hidden, initial: true) { _, hidden in if hidden { done() } }
  }

  @ViewBuilder private var form: some View {
    Section {
      Text(strings(model.draft.album != nil ? S.album_with_link_access : S.create_link_to_share_description))
      switch model.warning {
      case let .contributed(n)?: Notice(strings(S.shared_link_includes_contributed_assets, ["count": .number(n)]), .warning)
      case .contributedToAlbum?: Notice(strings(S.shared_link_album_includes_contributed_assets), .warning)
      case let .othersLeftOut(n)?: Notice(strings(S.shared_link_excludes_other_owners, ["count": .number(n)]), .note)
      case .nothingOwned?: Notice(strings(S.shared_link_nothing_owned_to_share), .problem)
      case nil: EmptyView()
      }
    }
    LinkForm(
      options: model.options, isEnabled: !model.isBusy && model.warning != .nothingOwned, slugTaken: model.slugTaken,
      now: model.book.services.now(), change: model.change)
    if let error = model.error, !model.slugTaken {
      Notice(SharingText(strings: strings).needs(error) ?? strings(S.shared_link_create_error), .problem)
    }
    if model.access == .disabled(.offline) { Notice(strings(S.sharing_changes_need_server), .note) }
    Section {
      MainButton(strings(S.create_link), isBusy: model.isBusy) { Task { await model.create() } }
        .disabled(!model.canCreate)
    }
  }
}

// MARK: changing one

public struct EditLinkPage: View {
  @Bindable var model: EditLinkModel
  let done: () -> Void
  @Environment(\.strings) private var strings
  @State private var asking = false

  public init(_ model: EditLinkModel, done: @escaping () -> Void) {
    self.model = model
    self.done = done
  }

  public var body: some View {
    content
      .navigationTitle(strings(S.edit_link))
      .inlineTitle()
      .task { model.appear() }
      .onChange(of: model.isDone) { _, isDone in if isDone { done() } }
      .onChange(of: model.access == .hidden, initial: true) { _, hidden in if hidden { done() } }
      .confirmationDialog(strings(S.delete_shared_link_dialog_title), isPresented: $asking, titleVisibility: .visible) {
        Button(strings(S.delete), role: .destructive) { Task { await model.delete() } }
      } message: {
        Text(strings(S.confirm_delete_shared_link))
      }
  }

  @ViewBuilder private var content: some View {
    if let link = model.link {
      let online = model.access == .allowed
      Form {
        Section {
          VStack(alignment: .leading, spacing: 4) {
            Text(SharingText(strings: strings).title(link)).font(.title3.bold()).accessibilityAddTraits(.isHeader)
            if link.isOfAlbum {
              Text(strings(S.public_album)).foregroundStyle(.secondary)
            } else if let photos = link.photos {
              Text(strings(S.items_count, ["count": .number(photos)])).foregroundStyle(.secondary)
            }
          }
          if let address = model.book.address(link) {
            AddressCard(address: address) {
              model.book.services.copy(address)
              AccessibilityNotification.Announcement(strings(S.shared_link_clipboard_copied_massage)).post()
            }
          }
        }
        if !online { Notice(strings(S.sharing_changes_need_server), .note) }
        LinkForm(
          options: model.options, isEnabled: online && !model.isBusy, slugTaken: model.slugTaken, now: model.book.services.now(),
          change: model.change)
        if let error = model.error, !model.slugTaken {
          Notice(
            SharingText(strings: strings).needs(error)
              ?? strings(model.failedTo == .edit ? S.errors_failed_to_edit_shared_link : S.errors_unable_to_delete_shared_link),
            .problem)
        }
        Section {
          MainButton(strings(S.shared_link_edit_submit_button), isBusy: model.isBusy) { Task { await model.save() } }
            .disabled(!online || model.isBusy)
        }
        Section {
          Button(strings(S.delete), systemImage: "trash", role: .destructive) { asking = true }
            .disabled(!online || model.isBusy)
        }
      }
      .formWidth()
      .pageColor()
    } else if model.isGone {
      ContentUnavailableView(strings(S.shared_link_gone), systemImage: "link")
    } else if model.book.links.isMissing {
      ContentUnavailableView {
        Label(strings(S.shared_links_load_failed), systemImage: "link")
      } actions: {
        Button(strings(S.retry)) { model.book.refreshLinks() }.button(.secondary)
      }
    } else {
      ProgressView().accessibilityLabel(strings(S.loading))
    }
  }
}
#endif
