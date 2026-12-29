import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureActions

/// The shared selection bar on an album's page: what it offers the album's owner and its other members, and the cover, which is the
/// album's own. Removing is in `SpaceAlbumRemovalTests`.
@MainActor struct AlbumSelectionBarTests {
  private func offered(_ surface: ActionSurface, _ photos: [ViewerRow], _ w: World) -> [SelectionItem] {
    let place = ActionPlace(surface)
    let offer = SelectionOffer(w.actions.photos(photos, in: place), in: place, w.actions.policy(place), can: w.actions.can)
    return offer.bar + offer.menu
  }

  private func wired() -> World {
    let w = World()
    w.actions.hooks.addTo = { _, _, _, done in done() }
    for action in [PhotoAction.removeFromAlbum, .setAlbumCover, .shareLink] { w.actions.hooks.others[action] = { _, _, done in done() } }
    return w
  }

  @Test func theOwnerHasWhatPhotosOffersAndTheAlbumsOwn() {
    let w = wired()
    let one = offered(.ownAlbum, [w.row(1)], w)
    for action in [PhotoAction.share, .download, .favorite, .archive, .delete, .shareLink, .removeFromAlbum, .setAlbumCover] {
      #expect(one.contains(.action(action)), "\(action)")
    }
    #expect(one.contains(.addTo))
    let two = offered(.ownAlbum, [w.row(1), w.row(2)], w)
    #expect(two.contains(.action(.removeFromAlbum)) && !two.contains(.action(.setAlbumCover)), "a cover is one photo")
  }

  @Test func otherMembersShareAndDownloadAndChangeNothing() {
    let w = wired()
    let items = offered(.otherAlbum, [w.row(1, mine: false)], w)
    #expect(items.contains(.action(.share)) && items.contains(.action(.download)) && items.contains(.addTo))
    for action in [PhotoAction.removeFromAlbum, .setAlbumCover, .delete, .archive] { #expect(!items.contains(.action(action)), "\(action)") }
  }

  @Test func theCoverIsSaidAndARefusedOneToo() async {
    let w = World()
    #expect(await w.actions.setAlbumCover { nil })
    #expect(w.toasts.current?.text == english(S.album_cover_updated))
    let refused = World()
    #expect(await !refused.actions.setAlbumCover { .offline })
    #expect(refused.toasts.current?.text == english(S.errors_unable_to_update_album_cover))
  }
}
