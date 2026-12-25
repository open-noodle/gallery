import CoreAPI
import CoreModel
import CoreREST
import FeatureMoments
import FeatureSpatial
import FeatureViewer
import GalleryImages
import SwiftUI
import UIKit

/// Spatial Scene and video moments: the switch in the viewer's menu and the scene over the photo; a video's moments in its
/// details, which pause the open video. Both objects live as long as the account's viewer services.
extension Features {
  func connectScenes() {
    let connection = core.connection, session = session, facts = core.facts.state, link = connection.link
    let toasts = toasts, strings = main.strings
    let calls = SceneCalls(ApiCaller(connection.transport(session)), media: ServerSceneMedia(connection, session).get)

    let spatial = SpatialScenes(calls)
    spatial.hooks.isEnabled = { facts.value.features?.spatialScene == true }
    spatial.hooks.reduced = { UIAccessibility.isReduceMotionEnabled }
    spatial.hooks.changed = { [weak self] in self?.open?.refresh() }
    spatial.hooks.say = { toasts.say(strings($0)) }
    let pictures = ViewerServerPictures(connection, session)
    spatial.hooks.preview = { id, hash in
      guard let file = try? await pictures.preview(id, hash: hash) else { return nil }
      return await Task.detached(priority: .userInitiated) { file.decode(long: 2048) }.value
    }
    viewer.items.append(spatial.item())
    viewer.scene = { row in SpatialSceneView(spatial, row: row) }
    // After the slideshow's: the cast follows the photo in front too.
    let shown = viewer.shown
    viewer.shown = { row in
      shown?(row)
      spatial.shown(row)
    }

    var hooks = MomentsHooks()
    hooks.isOffline = { link.value?.isAvailable != true }
    hooks.seek = { [weak self] video, m in
      self?.open?.showMoment(of: video, at: m.time, box: CGRect(x: m.box.x1, y: m.box.y1, width: m.box.x2 - m.box.x1, height: m.box.y2 - m.box.y1))
    }
    hooks.clear = { [weak self] video in self?.open?.clearMoment(of: video) }
    let faces = ServerFacePictures(connection, session)
    hooks.face = { person in
      guard let data = await faces.picture(of: PersonRef(person), version: nil) else { return nil }
      return await Task.detached(priority: .userInitiated) { PictureFile(data).decode(long: 96) }.value
    }
    // Of the video in front, and of those beside it.
    let moments = Recent { [hooks] (_: RemoteId?) -> VideoMoments in
      let m = VideoMoments(calls)
      m.hooks = hooks
      return m
    }
    forgets.append { moments.clear() }
    viewer.details.append(ViewerDetailsSection("moments", order: 155) { row, _ in AnyView(MomentsSection(moments.of(row.ref.remote), video: row.ref.remote)) })
    let detailsShown = viewer.detailsShown
    viewer.detailsShown = { row in
      detailsShown?(row)
      moments.of(row.ref.remote).show(row)
    }
  }
}
