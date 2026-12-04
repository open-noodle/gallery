#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// A place of the bar and what it shows. Each feature brings its own (`App/Registry.swift`).
@MainActor
public struct ShellTab {
  public let place: ShellPlace
  /// Its own page draws its title, and no navigation bar.
  public let hasOwnHeader: Bool
  /// Its page brings its own navigation stack, for pages that are not routes (cleanup's): the shell's holds routes alone.
  public let hasOwnStack: Bool
  public let root: () -> AnyView
  /// Tapped while its first page shows.
  public let again: () -> Void
  /// Tapped at all: what it shows comes from the server and is read again.
  public let tapped: () -> Void

  public init(
    _ place: ShellPlace, hasOwnHeader: Bool = false, hasOwnStack: Bool = false, root: @escaping () -> AnyView,
    again: @escaping () -> Void = {}, tapped: @escaping () -> Void = {}
  ) {
    self.place = place
    self.hasOwnHeader = hasOwnHeader
    self.hasOwnStack = hasOwnStack
    self.root = root
    self.again = again
    self.tapped = tapped
  }
}

/// The page of a destination. Nil for one this feature has none for.
public typealias ShellDestination = @MainActor (Route) -> AnyView?

/// The tabs, what is opened in them, and what lies over all of them.
public struct ShellView: View {
  private let model: ShellModel
  private let tabs: [ShellTab]
  private let destinations: [ShellDestination]
  @Environment(ShellContext.self) private var shell
  @Environment(GridStage.self) private var stage
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.strings) private var tr

  public init(_ model: ShellModel, tabs: [ShellTab], destinations: [ShellDestination]) {
    self.model = model
    self.tabs = tabs
    self.destinations = destinations
  }

  public var body: some View {
    ZStack {
      bar
      ToastView()
    }
    .onAppear(perform: connect)
    .onChange(of: width, initial: true) { setWidth() }
    .onChange(of: shell.readOnly) { setReadOnly() }
  }

  private var bar: some View {
    TabView(selection: Binding { model.place } set: { model.select($0) }) {
      ForEach(model.bar.places) { place in
        if let tab = tabs.first(where: { $0.place == place }) {
          Tab(tr(place.title), systemImage: place.symbol, value: place, role: place == .search ? .search : nil) {
            page(tab)
          }
        }
      }
    }
    // On a tablet the bar is small enough to stay; folded, the system would send its ends to the corners. The system folds it on
    // the way down and opens it only at the top: a way back up asks for it, just until it is open (`TimelineModel.opensBar`).
    .tabBarMinimizeBehavior(width == .regular || stage.grid(of: model.place.rawValue)?.opensBar == true ? .never : .onScrollDown)
    // Opened that way the bar snaps open; it unfolds instead, as Android's dock does.
    .onChange(of: stage.grid(of: model.place.rawValue)?.opensBar == true) { _, opens in if opens { BarUnfold.run() } }
    .tabViewBottomAccessory(isEnabled: accessory != nil) { if let grid = accessory { GroupingRow(grid) } }
    // The logo, wherever it stands, goes to the Photos tab.
    .environment(\.goHome, GoHome { [model] in model.select(.photos) })
    // At the bottom on a tablet too: glass over photos that folds away, instead of a row of its own at the top.
    .environment(\.horizontalSizeClass, .compact)
  }

  private var accessory: TimelineModel? {
    // On a tablet the system stretches the whole bar for this row, and resizes it again on tabs without one.
    guard width != .regular, let grid = stage.grid(of: model.place.rawValue), grid.grouped else { return nil }
    return grid
  }

  private func page(_ tab: ShellTab) -> some View {
    Group {
      if tab.hasOwnStack {
        tab.root()
      } else {
        NavigationStack(path: Binding { model.paths[tab.place] ?? [] } set: { model.paths[tab.place] = $0 }) {
          tab.root()
            .toolbarVisibility(tab.hasOwnHeader ? .hidden : .automatic, for: .navigationBar)
            .hidesBarTitle(!tab.hasOwnHeader)
            .modifier(BackToPhotos(isOn: tab.place != .photos) { model.select(.photos) })
            .navigationDestination(for: Route.self) { route in
              destinations.lazy.compactMap { $0(route) }.first ?? AnyView(EmptyMessage("questionmark", tr(S.nothing_here_yet), ""))
            }
        }
        // On the first page only: deeper pages have their own bar.
        .overlayPreferenceValue(HeaderItemsKey.self, alignment: .top) { wanted in
          if !tab.hasOwnHeader && (model.paths[tab.place] ?? []).isEmpty {
            HeaderRow(title: tr(tab.place.title), items: wanted).transition(.opacity)
          }
        }
      }
    }
    .environment(\.horizontalSizeClass, width)
    // Pages register their grids under the place they stand in, for the grouping row of the bar.
    .environment(\.shellPlace, tab.place.rawValue)
  }

  private func connect() {
    for tab in tabs {
      model.onAgain[tab.place] = tab.again
      model.onTap[tab.place] = tab.tapped
    }
    model.onRefused = { Haptics.shared.play(.reject) }
    setWidth()
    setReadOnly()
  }

  private func setWidth() {
    var bar = model.bar
    bar.isWide = width == .regular
    model.set(bar)
  }

  private func setReadOnly() {
    var bar = model.bar
    bar.readOnly = shell.readOnly
    model.set(bar)
  }
}

/// On the first page of Library, Spaces and the others, a swipe in from the edge leaves it as a back swipe would: to Photos,
/// where the app starts. Deeper pages keep the system's back swipe; this is on their stack's first page only.
private struct BackToPhotos: ViewModifier {
  let isOn: Bool
  let leave: () -> Void
  @Environment(\.layoutDirection) private var direction

  /// Where a swipe must start, from the edge, and how far it must go.
  static let edge = 28.0, far = 80.0

  func body(content: Content) -> some View {
    if isOn {
      content.simultaneousGesture(
        DragGesture(minimumDistance: 20, coordinateSpace: .global).onEnded { drag in
          let x = drag.startLocation.x, screen = UIScreen.main.bounds.width
          let fromEdge = direction == .rightToLeft ? screen - x < Self.edge : x < Self.edge
          let along = direction == .rightToLeft ? -drag.translation.width : drag.translation.width
          guard fromEdge, along > Self.far, abs(drag.translation.height) < along / 2 else { return }
          Haptics.shared.play(.tick)
          leave()
        }
      )
    } else {
      content
    }
  }
}

private struct ShellToolbar: ViewModifier {
  let avatar: Bool
  @Environment(ShellContext.self) private var shell

  func body(content: Content) -> some View {
    if avatar {
      // The shell draws these over the page, where the Photos tab's title has them: the bar puts its items elsewhere on
      // each phone, and scales their symbols.
      content.preference(key: HeaderItemsKey.self, value: true)
    } else {
      content.toolbar {
        // An item without anything in it would be an empty piece of glass.
        if shell.isOffline { ToolbarItem(placement: .topBarTrailing) { OfflineMark(isShort: true) } }
        if shell.isCasting, !shell.readOnly { ToolbarItem(placement: .topBarTrailing) { CastBarButton() } }
      }
    }
  }
}

/// A page's first page asks for the account's picture and its marks where the Photos tab has them.
struct HeaderItemsKey: PreferenceKey {
  static let defaultValue = false
  static func reduce(value: inout Bool, nextValue: () -> Bool) { value = value || nextValue() }
}

/// The marks and the picture at the top trailing corner, laid out as the Photos tab's title lays out what stands beside it.
/// The top of a tab's first page, laid out as the Photos tab's title is: the logo and the tab's name, and where the page
/// asks for them the marks and the account's picture. Drawn over the page and not by the bar, which sets its items at an
/// inset of its own on each phone. What lies between them lets touches through to the bar's own buttons.
private struct HeaderRow: View {
  let title: String
  let items: Bool

  var body: some View {
    HStack(alignment: .center, spacing: 10) {
      HStack(spacing: 10) {
        HomeLogo()
        HomeTitle(title)
      }
      .padding(.leading, 4)
      Spacer(minLength: 0)
      if items {
        OfflineMark()
        CastBarButton()
        AvatarButton()
      }
    }
    .frame(height: 64)
    .padding(.horizontal, 18)
    .padding(.top, 2 - titleLift)
    .containerCornerOffset(.horizontal, sizeToFit: true)
  }
}

extension View {
  /// The header's items on a page with the system's own bar. The account's picture only where the account is at home: the
  /// Photos tab draws its own, and the Library asks for it; Spaces, Albums and the others have their own buttons there.
  public func shellToolbar(avatar: Bool = false) -> some View { modifier(ShellToolbar(avatar: avatar)) }
}
#endif
