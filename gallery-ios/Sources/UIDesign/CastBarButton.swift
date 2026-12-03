import GalleryStrings
import SwiftUI

/// The mark of every main bar while a receiver shows the photos (37.2, e: `immich_sliver_app_bar.dart`); it opens the list
/// of receivers. Nothing in read-only mode, nor while nothing is cast.
public struct CastBarButton: View {
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr

  public init() {}

  public var body: some View {
    if shell.isCasting, !shell.readOnly {
      Button { shell.openCast() } label: { Image(systemName: "tv.fill") }
        .accessibilityLabel(tr(S.cast))
        .accessibilityIdentifier("cast-mark")
    }
  }
}
