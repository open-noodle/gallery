import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
import UITimeline
@testable import FeatureActions

/// A photo opened from one of the Library's lists is opened as that list's: its bars, its origin, its actions (15.8, 15.9, 20.3).
struct ListViewerTests {
  private func mine(_ opening: ViewerOpening) -> ViewerActionContext {
    var context = ViewerActionContext(.remoteOnly)
    context.isOwner = true
    return opening.context(context)
  }

  @Test func aPhotoOfTheTrashOpensAsTheTrashsWithRestore() {
    let trash = ViewerOpening.list(.trash)
    #expect(trash.kind == .trash && trash.origin == .trash && trash.place.surface == .trash)
    #expect(mine(trash).shows(.restoreTrash))
    #expect(!mine(trash).shows(.viewInTimeline))
  }

  @Test func eachListOpensAsItself() {
    let expected: [LibraryList: (ActionSurface, ViewerActionContext.Origin, ViewerSurfaceKind)] = [
      .favorites: (.favorites, .other, .normal),
      .videos: (.videos, .other, .normal),
      .recentlyAdded: (.recentlyAdded, .other, .normal),
      .recentlyTaken: (.recentlyTaken, .other, .normal),
      .archive: (.archive, .archive, .normal),
      .trash: (.trash, .trash, .trash),
    ]
    for list in LibraryList.allCases {
      let opening = ViewerOpening.list(list), want = expected[list]
      #expect(want != nil, "\(list) has an answer")
      #expect(opening.place.surface == want?.0 && opening.origin == want?.1 && opening.kind == want?.2, "\(list)")
    }
  }

  /// Flutter's `TimelineOrigin`: the main timeline, the trash, the locked folder, the archive and a device album are named; every
  /// other page is `other`, which alone offers View in timeline.
  @Test func theOriginFollowsThePlace() {
    let named: [ActionSurface: ViewerActionContext.Origin] = [
      .photos: .main, .trash: .trash, .locked: .locked, .archive: .archive, .deviceAlbum: .deviceAlbum,
    ]
    for surface in ActionSurface.allCases {
      let opening = ViewerOpening(ActionPlace(surface))
      #expect(opening.origin == named[surface] ?? .other, "\(surface)")
      #expect(opening.kind == (surface == .trash ? .trash : surface == .locked ? .locked : .normal), "\(surface)")
    }
    #expect(ViewerOpening.main.origin == .main && ViewerOpening.main.place.surface == .photos)
    #expect(mine(ViewerOpening(ActionPlace(.ownAlbum))).shows(.viewInTimeline))
    #expect(!mine(.main).shows(.viewInTimeline) && !mine(.main).shows(.restoreTrash))
    // A page with no surface of its own, such as a folder, says so.
    #expect(ViewerOpening(ActionPlace(.photos), origin: .other).origin == .other)
  }
}
