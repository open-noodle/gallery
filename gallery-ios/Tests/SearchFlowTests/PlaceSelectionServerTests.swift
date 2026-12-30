import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import CoreREST
import CoreSync
import FeatureActions
import FeatureAlbums
import FeaturePhotos
import Foundation
import Testing
@testable import UITimeline

extension SearchActionFlowServerTests {
  @Test func addSelectedPlaceAndMapPhotosToAlbums() async throws {
    let address = SearchFlowServerTests.address(24811)
    let user = try await SearchFlowServerTests.newUser(address, "Maya")
    let device = try await Device(user: user.id)
    defer { Task { await device.close() } }
    let sessions = try await SessionManager.restore(Store(), hooks: []) { Issue.record($0) }
    let session = try await sessions.signIn(
      device.session.account, SessionSecret(endpoint: address, token: user.token, user: SignedInUser(name: "Maya", email: "maya@test.local")))
    #expect(session == device.session)
    let log = FileLog(folder: device.folder.appendingPathComponent("log"), redactor: Redactor())
    let albums = SyncedAlbums(sessions, device.db, log: log, transport: { _ in user }) {}
    let server = PhotoFactsCalls(ApiCaller(user))
    var ids: [RemoteId] = []
    for day in 1...3 {
      let name = "view-\(day).png", date = "2024-06-0\(day)T10:00:00.000Z"
      let id = try await user.upload(name, at: date)
      try await device.synced(id, owner: user.id, name: name, at: date)
      try await device.db.write { sql in
        try sql.upsert(.remoteExif, id, "Lisbon", nil, "Portugal", nil, "", nil, nil, nil, nil, nil, nil, 38.7, -9.1, nil, nil, nil, nil, nil, nil, nil, nil)
      }
      ids.append(id)
    }

    for surface in [ActionSurface.place, .map] {
      try #require(ListPhotos.canSelect(on: surface, readOnly: false))
      let source = device.timelines.open(.main(.both)) { viewer in
        if surface == .place { return PlaceTimeline(viewer: viewer, city: "Lisbon") }
        return MapTimeline(viewer: viewer, options: MapOptions(), bounds: .world, now: 0)
      }
      let snapshot = try #require(await states(of: source) { $0.count == 3 }.last)
      let index = TimelineIndex(snapshot)
      var selected = GridSelection()
      _ = selected.toggle(index.key(0))
      _ = selected.toggle(index.key(2))
      let facts = SelectionFacts(DatabaseViewerLibrary(device.db))
      let rows = await facts.all(selected.chosen)
      let photos = rows.map { ActionPhoto($0, viewer: user.id) }
      let policy = ActionPolicy(tagsEnabled: true, trashEnabled: true)
      let offer = SelectionOffer(photos, in: ActionPlace(surface), policy) { _ in true }
      #expect(offer == SelectionOffer(photos, in: ActionPlace(.photos), policy) { _ in true })
      try #require(offer.bar.contains(.addTo) && offer.bar.contains(.action(.share)))
      let name = "From \(surface)"
      let result = await AlbumAdding.create(name, with: rows.map(\.ref), via: albums, en)
      try #require(result.isDone, "\(result.text)")
      for id in ids {
        let found = try await server.albums(with: id)
        #expect(found.contains { $0.name == name } == (id != ids[1]))
      }
    }
  }
}
