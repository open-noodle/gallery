#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// What was said and liked about an album, or one photo in it (28.1 to 28.4). The newest is at the bottom, where the hand is;
/// one's own comment brings the page to it, another's does not take it away from who reads above.
public struct ActivityPage: View {
  @Bindable var model: ActivityModel
  /// The photo's name on a photo's page.
  let photoName: String?
  @Environment(\.strings) private var strings
  @Environment(\.accessibilityReduceMotion) private var reduced
  @State private var removing: Activity?
  @State private var atBottom = true
  @FocusState private var typing: Bool

  public init(_ model: ActivityModel, photoName: String? = nil) {
    self.model = model
    self.photoName = photoName
  }

  private var text: SharingText { SharingText(strings: strings) }

  public var body: some View {
    VStack(spacing: 0) {
      content
      if model.access.isOffered { box }
    }
    .navigationTitle(model.place.albumName.isEmpty ? strings(S.activity) : model.place.albumName)
    .navigationSubtitle(photoName ?? "")
    .toolbar {
      if model.access.isOffered {
        ToolbarItem(placement: .primaryAction) { likeButton }
      }
    }
    .task { model.appear() }
    .refreshable { model.appear() }
    .confirmationDialog(
      strings(S.shared_album_activity_remove_title), isPresented: Binding { removing != nil } set: { if !$0 { removing = nil } },
      titleVisibility: .visible, presenting: removing
    ) { one in
      Button(strings(S.delete), role: .destructive) { Task { await model.remove(one) } }
    } message: { _ in Text(strings(S.shared_album_activity_remove_content)) }
  }

  private var likeButton: some View {
    let liked = model.liked != nil
    return Button {
      Task { await model.toggleLike() }
    } label: {
      Image(systemName: liked ? "hand.thumbsup.fill" : "hand.thumbsup")
        .symbolEffect(.bounce, value: reduced ? false : liked)
    }
    .accessibilityLabel(strings(S.like))
    .accessibilityAddTraits(liked ? .isSelected : [])
    .disabled(!model.canLike)
  }

  @ViewBuilder private var content: some View {
    let said = model.said
    if let all = said.value {
      if all.isEmpty {
        ContentUnavailableView(
          strings(S.activity_empty), systemImage: "bubble.left.and.bubble.right",
          description: Text(strings(S.activity_empty_description))
        )
        .frame(maxHeight: .infinity)
      } else {
        conversation(all, stale: said.isStale ? text.lastKnown(said.readAt, now: model.book.services.now()) : nil)
      }
    } else if said.isMissing {
      ContentUnavailableView {
        Label(
          said.error.map { if case .gone = $0 { true } else { false } } == true
            ? strings(S.activity_album_gone) : strings(S.spaces_error_loading_activities),
          systemImage: "bubble.left.and.exclamationmark.bubble.right")
      } description: {
        if let why = text.needs(said.error) { Text(why) }
      } actions: {
        Button(strings(S.retry)) { model.appear() }.button(.secondary)
      }
      .frame(maxHeight: .infinity)
    } else {
      ProgressView().accessibilityLabel(strings(S.loading)).frame(maxHeight: .infinity)
    }
  }

  private func conversation(_ all: [Activity], stale: String?) -> some View {
    ScrollViewReader { reader in
      List {
        if let stale { Notice(stale, .note) }
        ForEach(all) { one in
          Bubble(book: model.book, one: one, ofAlbum: model.place.asset == nil, isOwn: one.user?.id == model.viewer)
            .id(one.id)
            .listRowSeparator(.hidden)
            .swipeActions(edge: .trailing) {
              if model.mayRemove(one) {
                Button(strings(S.delete), systemImage: "trash", role: .destructive) { removing = one }
              }
            }
            .contextMenu {
              if model.mayRemove(one) {
                Button(strings(S.delete), systemImage: "trash", role: .destructive) { removing = one }
              }
            }
            .accessibilityActions {
              if model.mayRemove(one) { Button(strings(S.delete)) { removing = one } }
              if model.place.asset == nil, let asset = one.asset, let open = model.book.hooks.openPhoto {
                Button(strings(S.view)) { open(asset, model.place.album) }
              }
            }
            .onAppear { if one.id == all.last?.id { atBottom = true } }
            .onDisappear { if one.id == all.last?.id { atBottom = false } }
        }
      }
      .listStyle(.plain)
      .defaultScrollAnchor(.bottom)
      .onChange(of: all.last?.id) { _, newest in
        guard let newest else { return }
        let own = all.last?.user?.id == model.viewer
        guard own || atBottom else { return }
        withAnimation(MotionPolicy(reduced: reduced).move(Motion.gentle)) { reader.scrollTo(newest, anchor: .bottom) }
      }
    }
  }

  private var box: some View {
    VStack(alignment: .leading, spacing: 6) {
      if let failure = model.failure { Notice(failure, .problem) }
      HStack(alignment: .bottom, spacing: 8) {
        TextField(
          model.access == .disabled(.turnedOff) ? strings(S.shared_album_activities_input_disable) : strings(S.say_something),
          text: $model.draft, axis: .vertical
        )
        .lineLimit(1...5)
        .focused($typing)
        .submitLabel(.send)
        .onSubmit { Task { await model.send() } }
        .disabled(model.access != .allowed)
        Button {
          Task { await model.send() }
        } label: {
          Image(systemName: "arrow.up.circle.fill").font(.title2)
        }
        .accessibilityLabel(strings(S.send_message))
        .disabled(!model.canSend)
      }
      if model.access == .disabled(.offline) {
        Text(strings(S.sharing_changes_need_server)).font(.footnote).foregroundStyle(.secondary)
      }
    }
    .padding(.horizontal)
    .padding(.vertical, 8)
    .background(.bar)
  }
}

/// How many comments and likes there are (28.5), for an album's page or a photo's details: a button to the activity page.
/// Nothing until the server said; a disabled album still shows what was said.
public struct ActivitySummary: View {
  let model: ActivityModel
  let open: () -> Void
  @Environment(\.strings) private var strings

  public init(_ model: ActivityModel, open: @escaping () -> Void) {
    self.model = model
    self.open = open
  }

  public var body: some View {
    Button(action: open) {
      HStack(spacing: 12) {
        Label(strings(S.comments_and_likes), systemImage: "bubble.left.and.bubble.right")
        if let counts = model.counts {
          Spacer(minLength: 0)
          Label("\(counts.comments)", systemImage: "text.bubble").labelStyle(.titleAndIcon).monospacedDigit()
          Label("\(counts.likes)", systemImage: "hand.thumbsup").labelStyle(.titleAndIcon).monospacedDigit()
        }
      }
    }
    // Aloud the two numbers in the words' order: comments, then likes.
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(strings(S.comments_and_likes))
    .accessibilityValue(model.counts.map { "\($0.comments), \($0.likes)" } ?? "")
    .accessibilityAddTraits(.isButton)
    .task { model.appear() }
  }
}

/// One like or comment: others' at the start, one's own at the end. A tap does nothing; deleting is by swipe, menu or a
/// screen reader's action.
struct Bubble: View {
  let book: SharingBook
  let one: Activity
  let ofAlbum: Bool
  let isOwn: Bool
  @Environment(\.strings) private var strings
  @Environment(\.accent) private var accent
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 32
  @ScaledMetric(relativeTo: .body) private var photo: CGFloat = 120

  var body: some View {
    let text = SharingText(strings: strings)
    let now = book.services.now()
    HStack(alignment: .top, spacing: 10) {
      if isOwn { Spacer(minLength: 40) }
      if !isOwn, let user = one.user { Avatar(book: book, user: user, side: side) }
      VStack(alignment: isOwn ? .trailing : .leading, spacing: 6) {
        if ofAlbum, let asset = one.asset {
          Button {
            book.hooks.openPhoto?(asset, one.album)
          } label: {
            Thumb(book: book, asset: asset, side: photo)
              .overlay(alignment: .bottomTrailing) { if one.kind == .like { likeMark.padding(6) } }
          }
          .buttonStyle(.plain)
          .disabled(book.hooks.openPhoto == nil)
        } else if one.kind == .like {
          likeMark
        }
        if !one.text.isEmpty {
          Text(one.text)
            .padding(.horizontal, 14).padding(.vertical, 10)
            .background(isOwn ? accent.color.opacity(0.2) : Color.secondary.opacity(0.15), in: RoundedRectangle(cornerRadius: Corner.large))
        }
        Text("\(one.user?.name ?? "") · \(text.ago(one.createdAt, now: now))").font(.caption).foregroundStyle(.secondary)
      }
      if !isOwn { Spacer(minLength: 40) }
    }
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(text.aloud(one, now: now))
  }

  private var likeMark: some View {
    Image(systemName: "hand.thumbsup.fill").foregroundStyle(.tint).padding(6).background(.regularMaterial, in: Circle())
  }
}
#endif
