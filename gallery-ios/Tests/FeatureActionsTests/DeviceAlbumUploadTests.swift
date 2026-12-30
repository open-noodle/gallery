import CoreAPI
import CoreModel
import Testing
@testable import FeatureActions

@MainActor struct DeviceAlbumUploadTests {
  @Test func uploadOnTheBarSendsTheSelectedLocalPhotosTogetherAndSkipsServerCopies() async throws {
    let world: World = World()
    let place: ActionPlace = ActionPlace(.deviceAlbum)
    let uploads: LiveValue<[[AssetRef]]> = LiveValue([])
    world.actions.hooks.upload = { refs in uploads.update { $0.append(refs) } }

    func offer(_ rows: [ViewerRow]) -> SelectionOffer {
      let photos: [ActionPhoto] = world.actions.photos(rows, in: place)
      return SelectionOffer(photos, in: place, world.actions.policy(place), can: world.actions.can)
    }

    let first: AssetRef = try #require(AssetRef(row: RowKey(low: 1), device: DeviceKey("first")))
    let last: AssetRef = try #require(AssetRef(row: RowKey(low: 3), device: DeviceKey("last")))
    let synced: ViewerRow = world.row(2, device: true)
    let selected: [ViewerRow] = [ViewerRow(ref: first, createdAt: 0), synced, ViewerRow(ref: last, createdAt: 0)]
    let mixed: SelectionOffer = offer(selected)
    #expect(mixed.bar.contains(.action(.upload)))
    #expect(!mixed.menu.contains(.action(.upload)))
    #expect(await world.actions.upload(selected))
    #expect(uploads.value.count == 1)
    #expect(uploads.value.first?.sorted { $0.row.low < $1.row.low } == [first, last])

    let backedUp: SelectionOffer = offer([synced])
    #expect(!(backedUp.bar + backedUp.menu).contains(.action(.upload)))
  }
}
