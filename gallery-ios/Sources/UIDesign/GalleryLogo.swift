import SwiftUI

#if canImport(UIKit)
  import UIKit

  /// The Gallery mark (branding/assets/logo-mark.svg), the same in light and dark. It stands at the top left of every tab's
  /// first page: in the Photos tab's title at its very top, in the bar of the others.
  public struct GalleryLogo: View {
    /// One size wherever it stands, whatever room it is offered: a toolbar offers little, and drew it tiny.
    public static let side = 32.0

    public init() {}

    public var body: some View {
      Group {
        if let url = Bundle.module.url(forResource: "logo-mark", withExtension: "png", subdirectory: "Logo"),
          let image = UIImage(contentsOfFile: url.path) {
          Image(uiImage: image).resizable().scaledToFit()
        }
      }
      .frame(width: Self.side, height: Self.side)
      .fixedSize()
      .accessibilityLabel("Gallery")
    }
  }

  extension View {
    /// The logo at the leading end of a tab's first page's bar, on no glass of its own.
    @ViewBuilder public func galleryLogoBar(_ isOn: Bool = true) -> some View {
      if isOn {
        toolbar {
          ToolbarItem(placement: .topBarLeading) { GalleryLogo() }
            .sharedBackgroundVisibility(.hidden)
        }
      } else {
        self
      }
    }
  }
#endif
