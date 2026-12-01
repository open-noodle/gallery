import CoreModel
import FeaturePhotos
import FeatureShell
import SwiftUI

/// What the features bring to the shell. A place, a row or a destination exists here when its slice does: 17 albums, 18 spaces,
/// 20 library, 21 search, 10 the backup's row and mark, 15 the viewer, 25 the memory lane.
@MainActor
enum Registry {
  static func tabs(_ main: MainModel) -> [ShellTab] {
    [
      ShellTab(
        .photos, hasOwnHeader: true, root: { AnyView(PhotosTab(main.photos, tab: ShellPlace.photos.rawValue)) },
        again: { main.photos.again() }
      )
    ]
  }

  static func destinations(_: MainModel) -> [ShellDestination] { [] }

  static func accountRows(_: MainModel) -> [AccountRow] { [] }

  /// Without a page a link leads nowhere, and is not followed.
  static func hasPage(_ route: Route) -> Bool {
    switch route {
    case .settings, .logs, .preferenceSettings, .gridSettings, .languageSettings, .advancedSettings: true
    default: false
    }
  }

  static let links = AccountLinks(
    documentation: "https://docs.opennoodle.de", source: "https://github.com/open-noodle/gallery",
    releases: "https://github.com/open-noodle/gallery/releases"
  )
}
