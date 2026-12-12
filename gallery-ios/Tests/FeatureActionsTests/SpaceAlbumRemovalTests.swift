import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureActions

/// Remove from album on the shared selection bar of a space's album (19.4): only an owner or editor of the space has it, and it
/// asks first, as the album's page did.
@MainActor struct SpaceAlbumRemovalTests {
  private func offer(_ w: World, _ role: SpaceRole?) -> SelectionOffer {
    let place = ActionPlace(.spaceAlbum, role: role)
    let photos = w.actions.photos([w.row(1, mine: false), w.row(2)], in: place)
    return SelectionOffer(photos, in: place, w.actions.policy(place), can: w.actions.can)
  }

  private func registered() -> World {
    let w = World()
    w.actions.hooks.others[.removeFromAlbum] = { _, _, done in done() }
    return w
  }

  @Test func ownersAndEditorsOfTheSpaceMayRemoveViewersMayNot() {
    let w = registered()
    for role in [SpaceRole.owner, .editor] {
      #expect((offer(w, role).bar + offer(w, role).menu).contains(.action(.removeFromAlbum)), "\(role)")
    }
    for role in [SpaceRole.viewer, nil] {
      #expect(!(offer(w, role).bar + offer(w, role).menu).contains(.action(.removeFromAlbum)), "\(String(describing: role))")
    }
    #expect(!(offer(World(), .editor).bar + offer(World(), .editor).menu).contains(.action(.removeFromAlbum)), "nobody does it")
  }

  @Test func itAsksFirstAndSaysWhatWasRemoved() async {
    let w = World()
    var sent: [[RowKey]] = []
    let worked = await w.actions.removeFromAlbum([w.row(1), w.row(2)]) { rows in
      sent.append(rows.map(\.ref.row))
      return RemoveResult(removed: [id(1), id(2)])
    }
    #expect(worked && sent == [[RowKey(low: 1), RowKey(low: 2)]])
    #expect(w.screen.asked.count == 1)
    let (question, texts) = w.screen.asked[0]
    #expect(question.title == S.remove_from_album && question.button == S.remove && question.isDestructive)
    #expect(texts == ["Are you sure you want to remove 2 assets from the album?"])
    #expect(w.toasts.current?.text == "2 removed from the album")
  }

  @Test func declinedNothingIsSent() async {
    let w = World()
    w.screen.answer = false
    var sent = 0
    let worked = await w.actions.removeFromAlbum([w.row(1)]) { _ in
      sent += 1
      return RemoveResult(removed: [id(1)])
    }
    #expect(!worked && sent == 0 && w.toasts.current == nil)
  }

  @Test func whatTheServerKeptIsSaidAndStaysSelected() async {
    let w = World()
    let worked = await w.actions.removeFromAlbum([w.row(1), w.row(2)]) { _ in
      RemoveResult(removed: [id(1)], failed: [id(2): .forbidden])
    }
    #expect(!worked && w.felt == [.reject] && w.toasts.current?.text == "1 photo could not be changed")
    let offline = World()
    _ = await offline.actions.removeFromAlbum([offline.row(1), offline.row(2)]) { _ in RemoveResult(error: .offline) }
    #expect(offline.toasts.current?.text == "2 photos could not be changed")
  }
}
