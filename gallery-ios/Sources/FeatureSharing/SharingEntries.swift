import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import UITimeline

/// Where other slices open sharing pages from. Each returns nil where the viewer may not, so a caller shows nothing then.
@MainActor public enum SharingEntries {
  /// A link of photos from a selection or the viewer (26.2). From a space by its owners and editors it covers other members'
  /// photos, which the page says; a space's viewers make a plain one.
  public static func link(
    _ book: SharingBook, rows: [ViewerRow], space: RemoteId? = nil, spaceRole: SpaceRole? = nil
  ) -> NewLinkModel? {
    let viewer = book.viewer
    let inSpace = space.flatMap { book.access(.linkSpace, spaceRole: spaceRole).isOffered ? $0 : nil }
    let draft = LinkDraft.of(rows.map { (id: $0.ref.remote, owner: $0.owner) }, viewer: viewer, space: inSpace)
    guard !draft.assets.isEmpty else { return nil }
    let model = NewLinkModel(book, draft: draft, spaceRole: inSpace == nil ? nil : spaceRole)
    return model.access.isOffered ? model : nil
  }

  /// A link of a whole album from its page (17.6). With `space`, an album of that space by one of its owners or editors.
  public static func link(
    _ book: SharingBook, album: RemoteId, member: AlbumRelation?, space: RemoteId? = nil, spaceRole: SpaceRole? = nil
  ) -> NewLinkModel? {
    let viaSpace = space != nil && book.access(.linkSpace, spaceRole: spaceRole).isOffered
    let model = NewLinkModel(
      book, draft: LinkDraft(album: album, space: viaSpace ? space : nil), spaceRole: viaSpace ? spaceRole : nil,
      albumMember: member)
    // An album's own owner, or a space's editor for an album of the space.
    let allowed = book.access(.linkAlbum, album: member).isOffered || viaSpace
    return allowed ? model : nil
  }

  /// An album's activity (28.1), or one photo's in it (28.2). Nil where the album is not shared, or where the viewer is no member
  /// of it (a space's members who see it through the space). Turned off by its owner, what was said stays to read.
  public static func activity(
    _ book: SharingBook, album: RemoteId, asset: RemoteId? = nil, member: AlbumRelation?, isShared: Bool, isActivityEnabled: Bool,
    albumName: String = ""
  ) -> ActivityModel? {
    guard isShared, member != nil else { return nil }
    let place = ActivityPlace(album: album, asset: asset, member: member, isActivityEnabled: isActivityEnabled, albumName: albumName)
    guard book.access(.comment, place).isOffered else { return nil }
    return ActivityModel(book, place)
  }

  /// The viewer's like of a photo of a shared album (28.3), for `ViewerServices.items`. `place` names the album the viewer is
  /// opened from, nil elsewhere; it shows only there, and only where likes are wanted. A tap gives or takes back the like once
  /// the server has it.
  public static func viewerItems(
    _ book: SharingBook, place: @escaping @MainActor (ViewerSubject) -> ActivityPlace?,
    newLink: (@MainActor (NewLinkModel) -> Void)? = nil
  ) -> [ViewerItem] {
    func photoPlace(_ s: ViewerSubject) -> ActivityPlace? {
      guard var p = place(s), let asset = s.shown?.ref.remote else { return nil }
      p = ActivityPlace(album: p.album, asset: asset, member: p.member, isActivityEnabled: p.isActivityEnabled, albumName: p.albumName)
      return p
    }
    var items = [
      ViewerItem(
        .action(.likeActivity), S.like, symbol: "hand.thumbsup",
        shows: { s in
          guard let p = photoPlace(s), book.access(.like, p) == .allowed else { return false }
          if book.said(p).value == nil { book.refreshActivity(p) }
          return true
        },
        isOn: { s in photoPlace(s).flatMap { book.said($0).value?.like(by: book.viewer, of: $0.asset) } != nil },
        onTitle: S.like
      ) { s, stage in
        guard let p = photoPlace(s) else { return }
        let model = ActivityModel(book, p)
        Task {
          await model.toggleLike()
          if let failure = model.failure { book.hooks.say?(failure) }
          stage.refresh()
        }
      }
    ]
    if let newLink {
      items.append(
        ViewerItem(.action(.shareLink), S.share_link, symbol: "link") { s, _ in
          if let row = s.shown, let model = link(book, rows: [row]) { newLink(model) }
        })
    }
    return items
  }
}
