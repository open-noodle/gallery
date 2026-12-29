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
  /// Search's layer over the page, given the open search; drawn always, so that it sees a search end.
  private let search: (SearchSession?) -> AnyView
  /// A list's search at the bottom, given the list searched and whether its page is on top; drawn always, so
  /// that it sees the search end.
  private let listSearch: (ListSearchOpen?, _ shown: Bool) -> AnyView
  @Environment(ShellContext.self) private var shell
  @Environment(GridStage.self) private var stage
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.strings) private var tr
  /// The status bar's height, from the top of the screen: where a first page's backdrop begins.
  @State private var statusTop: CGFloat = 0

  public init(
    _ model: ShellModel, tabs: [ShellTab], destinations: [ShellDestination],
    search: @escaping (SearchSession?) -> AnyView = { _ in AnyView(EmptyView()) },
    listSearch: @escaping (ListSearchOpen?, _ shown: Bool) -> AnyView = { _, _ in AnyView(EmptyView()) }
  ) {
    self.model = model
    self.tabs = tabs
    self.destinations = destinations
    self.search = search
    self.listSearch = listSearch
  }

  public var body: some View {
    ZStack {
      bar
      search(model.search)
      listSearch(model.listSearch, model.isListSearchShown)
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
          // Read-only mode: Photos alone, and the others shown off rather than refusing a tap.
          .disabled(model.bar.readOnly && place != .photos)
        }
      }
    }
    .modifier(GridBar(model: model, stage: stage, isWide: width == .regular))
    // The logo, wherever it stands, goes to the Photos tab.
    .environment(\.goHome, GoHome { [model] in model.select(.photos) })
    // At the bottom on a tablet too: glass over photos that folds away, instead of a row of its own at the top.
    .environment(\.horizontalSizeClass, .compact)
  }

  private func page(_ tab: ShellTab) -> some View {
    Group {
      if tab.hasOwnStack {
        tab.root()
      } else {
        NavigationStack(path: Binding { model.paths[tab.place] ?? [] } set: { model.paths[tab.place] = $0 }) {
          tab.root()
            // Behind the header once the page has gone under it. Part of the page, under the bar: over the whole stack it
            // covered the bar's own buttons, a page's plus and sort among them.
            .overlayPreferenceValue(HeaderScrolledKey.self, alignment: .top) { isUnder in
              if !tab.hasOwnHeader { HeaderBackdrop(isOn: isUnder, top: statusTop) }
            }
            .toolbarVisibility(tab.hasOwnHeader ? .hidden : .automatic, for: .navigationBar)
            .hidesBarTitle(!tab.hasOwnHeader)
            .modifier(BackToPhotos(isOn: tab.place != .photos) {
              // On the page a search is open on, the first way back ends the search.
              if model.search?.place == tab.place.rawValue || model.listSearch?.place == tab.place.rawValue {
                model.back(in: tab.place)
              } else {
                model.select(.photos)
              }
            })
            .modifier(SearchHidesBar(isOn: { hidesBar(tab.place) }))
            .navigationDestination(for: Route.self) { route in
              (destinations.lazy.compactMap { $0(route) }.first ?? AnyView(EmptyMessage("questionmark", tr(S.nothing_here_yet), "")))
                .modifier(SearchBack(model: model, route: route, tab: tab.place))
                .modifier(SearchHidesBar(isOn: { hidesBar(tab.place) }))
            }
        }
        .onGeometryChange(for: CGFloat.self) { $0.safeAreaInsets.top } action: { statusTop = $0 }
        // On the first page only: deeper pages have their own bar.
        .overlayPreferenceValue(HeaderItemsKey.self, alignment: .top) { wanted in
          if !tab.hasOwnHeader && (model.paths[tab.place] ?? []).isEmpty {
            // While a search is open here, its count stands in place of the tab's name.
            let search = model.search?.place == tab.place.rawValue ? stage.grid(of: tab.place.rawValue)?.searchHeader : nil
            HeaderRow(title: tr(tab.place.title), items: wanted, search: search?(.title))
          }
        }
      }
    }
    .environment(\.horizontalSizeClass, width)
    // Pages register their grids under the place they stand in, for the grouping row of the bar.
    .environment(\.shellPlace, tab.place.rawValue)
  }

  /// While searching the bar gives its place to the field, and while selecting to the selection's bar.
  /// Said here, on every page of the stack: a page's own `toolbarVisibility` under these was overruled by them.
  private func hidesBar(_ place: ShellPlace) -> Bool {
    model.search != nil || model.isListSearchShown || stage.grid(of: place.rawValue)?.selecting == true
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

/// While searching, the tab bar gives its place to the field; while selecting, to the selection's bar.
/// Read in its own body, not in the shell's: a selection starting on one page then draws this again, not every tab.
private struct SearchHidesBar: ViewModifier {
  let isOn: () -> Bool
  func body(content: Content) -> some View {
    content.toolbarVisibility(isOn() ? .hidden : .automatic, for: .tabBar)
  }
}

/// What the bar takes from the grid of the tab shown. Read in its own body, not in the shell's, so that a selection starting
/// or a way back up draws this again and not every tab.
private struct GridBar: ViewModifier {
  let model: ShellModel
  let stage: GridStage
  let isWide: Bool

  func body(content: Content) -> some View {
    let grid = stage.grid(of: model.place.rawValue)
    content
      // On a tablet the bar is small enough to stay; folded, the system would send its ends to the corners. The system folds
      // it on the way down and opens it only at the top: a way back up asks for it, just until it is open
      // (`TimelineModel.opensBar`).
      .tabBarMinimizeBehavior(isWide || grid?.opensBar == true ? .never : .onScrollDown)
      // Opened that way the bar snaps open; it unfolds instead, as Android's dock does.
      .onChange(of: grid?.opensBar == true) { _, opens in if opens { BarUnfold.run() } }
      // While searching the row is gone with the bar: the count's menu has its choice.
      .tabViewBottomAccessory(isEnabled: accessory(grid) != nil) { if let grid = accessory(grid) { GroupingRow(grid) } }
  }

  private func accessory(_ grid: TimelineModel?) -> TimelineModel? {
    // On a tablet the system stretches the whole bar for this row, and resizes it again on tabs without one.
    guard !isWide, model.search == nil, let grid, grid.grouped else { return nil }
    return grid
  }
}

/// On the page a search started on, back ends the search and the page stays; the next back leaves it (selection, then search, then the page).
/// The system's back button stays and only does something else: one of ours in its place is drawn anew as search opens, which showed.
private struct SearchBack: ViewModifier {
  let model: ShellModel
  let route: Route
  let tab: ShellPlace
  @Environment(\.strings) private var tr

  func body(content: Content) -> some View {
    let model = model, tab = tab
    content.background {
      BackAction(title: tr(S.back), action: model.isSearchStart(route, in: tab) ? { model.back(in: tab) } : nil)
        .accessibilityHidden(true)
    }
  }
}

/// What the back button of the page around it does, when that is not leaving the page. The stack's back swipes do not leave it then
/// either; a page that zoomed open keeps its own.
private struct BackAction: UIViewControllerRepresentable {
  let title: String
  let action: (() -> Void)?

  func makeUIViewController(context: Context) -> Host { Host() }

  func updateUIViewController(_ host: Host, context: Context) {
    host.label = title
    host.action = action
    host.apply()
  }

  final class Host: UIViewController {
    var label = ""
    var action: (() -> Void)?
    private weak var stack: UINavigationController?

    override func didMove(toParent parent: UIViewController?) {
      super.didMove(toParent: parent)
      if parent == nil { swipes(true) } else { apply() }
    }

    override func viewIsAppearing(_ animated: Bool) {
      super.viewIsAppearing(animated)
      apply()
    }

    /// The stack is shared: a page opened over this one is left as any other.
    override func viewWillDisappear(_ animated: Bool) {
      super.viewWillDisappear(animated)
      swipes(true)
    }

    func apply() {
      var page: UIViewController = self
      while let parent = page.parent, !(parent is UINavigationController) { page = parent }
      guard page !== self, let stack = page.parent as? UINavigationController else { return }
      if (page.navigationItem.backAction != nil) != (action != nil) {
        page.navigationItem.backAction = action == nil ? nil : UIAction(title: label) { [weak self] _ in self?.action?() }
      }
      guard stack.topViewController === page else { return }
      self.stack = stack
      swipes(action == nil)
    }

    private func swipes(_ isOn: Bool) {
      for swipe in [stack?.interactivePopGestureRecognizer, stack?.interactiveContentPopGestureRecognizer] { swipe?.isEnabled = isOn }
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
  /// Search's count, in place of the logo and the name.
  let search: AnyView?

  var body: some View {
    HStack(alignment: .center, spacing: 10) {
      if let search {
        search.transition(.opacity)
      } else {
        HStack(spacing: 10) {
          HomeLogo()
          HomeTitle(title)
        }
        .padding(.leading, 4)
        .transition(.opacity)
      }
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

/// A blur behind the header, as the system's bar has behind its own: full to just under the logo and the tab's name, then
/// fading out, so that what scrolls under them never stands in the way of reading them. Nothing at the top of the page.
private struct HeaderBackdrop: View {
  let isOn: Bool
  /// The status bar's height: the backdrop reaches the top of the screen, which the page it lies on does not.
  let top: CGFloat
  @Environment(\.motionPolicy) private var policy

  /// From the top of the safe area to just under the header row's words, and the fade after it.
  static let solid = 64 - titleLift + 4, fade = 28.0

  var body: some View {
    // From the very top of the screen: the status bar's height comes on top of the header's, it is not part of it.
    let h = top + Self.solid + Self.fade
    Rectangle().fill(.bar)
      .mask(LinearGradient(
        stops: [.init(color: .black, location: 0), .init(color: .black, location: (h - Self.fade) / h), .init(color: .clear, location: 1)],
        startPoint: .top, endPoint: .bottom
      ))
      .frame(height: h)
      .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
      .ignoresSafeArea(edges: .top)
    .opacity(isOn ? 1 : 0)
    .animation(policy.fade(Motion.quick), value: isOn)
    .allowsHitTesting(false)
    .accessibilityHidden(true)
  }
}

extension View {
  /// The header's items on a page with the system's own bar. The account's picture only where the account is at home: the
  /// Photos tab draws its own, and the Library asks for it; Spaces, Albums and the others have their own buttons there.
  public func shellToolbar(avatar: Bool = false) -> some View { modifier(ShellToolbar(avatar: avatar)) }
}
#endif
