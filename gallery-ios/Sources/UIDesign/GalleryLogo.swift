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

  /// Where a tap on the logo goes: the Photos tab, the app's home. The shell sets it.
  public struct GoHome: Sendable {
    public let go: @MainActor @Sendable () -> Void
    public init(_ go: @escaping @MainActor @Sendable () -> Void) { self.go = go }
  }

  extension EnvironmentValues {
    @Entry public var goHome: GoHome? = nil
  }

  /// The logo, and a tap on it goes home.
  public struct HomeLogo: View {
    @Environment(\.goHome) private var home

    public init() {}

    public var body: some View {
      if let home {
        Button { home.go() } label: { GalleryLogo() }.buttonStyle(.plain).accessibilityIdentifier("home-logo")
      } else {
        GalleryLogo()
      }
    }
  }

  /// A tab's name beside the logo, at the top of its first page: the same on every tab, the Photos tab's included.
  public struct HomeTitle: View {
    private let text: String
    public init(_ text: String) { self.text = text }

    public var body: some View {
      Text(text).font(.title2.weight(.bold)).lineLimit(1).minimumScaleFactor(0.7)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .accessibilityAddTraits(.isHeader)
    }
  }

  extension View {
    /// No title of the bar's own: the shell writes the tab's name beside the logo over the page instead. The page keeps
    /// its title for the back button of what opens from it.
    @ViewBuilder public func hidesBarTitle(_ isOn: Bool = true) -> some View {
      if isOn {
        navigationBarTitleDisplayMode(.inline)
          .toolbar { ToolbarItem(placement: .principal) { Color.clear.frame(width: 1, height: 1).accessibilityHidden(true) } }
      } else {
        self
      }
    }

    /// The logo at the leading end of a bar, on no glass of its own. A tap on it goes to the Photos tab.
    @ViewBuilder public func galleryLogoBar(_ isOn: Bool = true) -> some View {
      if isOn {
        toolbar {
          ToolbarItem(placement: .topBarLeading) { HomeLogo() }
            .sharedBackgroundVisibility(.hidden)
        }
      } else {
        self
      }
    }
  }
#endif
