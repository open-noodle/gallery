import SwiftUI

#if canImport(UIKit)
  import UIKit

  /// The Gallery wordmark (branding/assets/logo-inline-*), as the theme of where it is drawn wants it. It stands at the top
  /// left of every tab's first page: in the Photos tab's title at its very top, in the bar of the others.
  public struct GalleryLogo: View {
    /// One size wherever it stands, whatever room it is offered: a toolbar offers little, and drew it tiny.
    public static let height = 30.0
    /// The wordmark's own proportions (984 × 282).
    public static let width = height * 984 / 282
    @Environment(\.colorScheme) private var scheme

    public init() {}

    public var body: some View {
      let name = scheme == .dark ? "logo-dark" : "logo-light"
      Group {
        if let url = Bundle.module.url(forResource: name, withExtension: "png", subdirectory: "Logo"),
          let image = UIImage(contentsOfFile: url.path) {
          Image(uiImage: image).resizable().scaledToFit()
        }
      }
      .frame(width: Self.width, height: Self.height)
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
