#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// What the Photos tab hands on. Later slices fill it.
@MainActor
public struct PhotosHooks {
  /// A photo was tapped. `PhotoPlaces` says where it stands, now and when it comes back (15).
  public var open: (RowKey, CGRect, any PhotoPlaces) -> Void = { _, _, _ in }
  /// The photo that is open went, and the one that took its place (15.7).
  public var vanished: (Vanished) -> Void = { _ in }
  /// What can be done with what is selected, where the tab bar was (16).
  public var selectionBar: ((TimelineModel) -> AnyView)?
  /// Above the first day, and how high it is (25).
  public var lane: (view: () -> UIView, height: Double)?
  /// Backup screens (10).
  public var setUpBackup: (() -> Void)?

  public init() {}
}

/// The Photos tab's page as it outlives its views: where it stands, what is selected.
@MainActor @Observable
public final class PhotosPage {
  public let model: PhotosModel
  public let grid: TimelineModel
  @ObservationIgnored public var hooks = PhotosHooks()
  @ObservationIgnored fileprivate var lane: UIView?
  @ObservationIgnored private var hasWaved = false
  @ObservationIgnored private let pictures: GridPictures

  public init(_ model: PhotosModel, _ pictures: GridPictures, strings: Strings) {
    self.model = model
    self.pictures = pictures
    grid = TimelineModel(pictures.thumbs, details: pictures, strings: strings, words: DateText(locale: strings.locale.locale))
    grid.headings = model.settings.dayHeadings
    if let density = model.settings.density { grid.restore(.init(place: nil, density: density, mode: .all)) }
    pictures.listen(self) { [weak grid] in grid?.detailsChanged() }
    model.onIndex = { [weak self] index, isOther in self?.show(index, isOther) }
  }

  private func show(_ index: TimelineIndex, _ isOther: Bool) {
    let isFirst = grid.index.size == 0 && index.size > 0
    grid.update(index, fresh: isOther)
    // Once, when photos first stand there.
    if isFirst, !hasWaved {
      hasWaved = true
      DispatchQueue.main.async { [grid] in grid.view?.wave() }
    }
  }

  // MARK: Restoring (4.8)

  public var saved: TimelineModel.Saved { grid.saved }

  /// Before the first photos.
  public func restore(_ saved: TimelineModel.Saved) {
    grid.restore(saved)
  }

  public func keepDensity() { if let view = grid.view { model.keep(density: view.settled) } }

  // MARK: The shell's

  /// The tab was tapped while it shows: All first, then the top.
  public func again() { if grid.mode == .all { grid.view?.toTop() } else { grid.go(.all) } }
}

/// The Photos tab: every photo, and why there is none.
public struct PhotosTab: View {
  private let page: PhotosPage
  private let tab: String
  @Environment(ShellContext.self) private var shell
  @Environment(GridStage.self) private var stage
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.verticalSizeClass) private var height
  @Environment(\.layoutDirection) private var direction
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase

  public init(_ page: PhotosPage, tab: String) {
    self.page = page
    self.tab = tab
  }

  public var body: some View {
    let grid = page.grid, model = page.model
    GeometryReader { geo in
      let top = geo.safeAreaInsets.top
      ZStack(alignment: .top) {
        TimelineLayers(
          grid, head: top + Approved.Shell.head, foot: geo.safeAreaInsets.bottom + Approved.Shell.foot + (width == .regular ? GroupingPill.height : 0),
          overviewHead: top + Approved.Shell.overviewHead, rtl: direction == .rightToLeft
        ) { lane($0) }
        switch model.content {
        case .loading: GridSkeleton(head: top + Approved.Shell.head).transition(.opacity)
        case .photos: EmptyView()
        case .failed, .empty: EmptyPhotos(page: page).padding(.top, Approved.Shell.head).transition(.opacity)
        }
        Scrim(height: top + Approved.Shell.scrim).ignoresSafeArea()
        if grid.selecting {
          SelectionHeader(grid).transition(.opacity)
        } else {
          header(grid).transition(.opacity)
        }
        SyncLine().padding(.top, 2)
        GroupingPill(grid)
        if grid.selecting, let bar = page.hooks.selectionBar { bar(grid) }
      }
    }
    .toolbarVisibility(grid.selecting ? .hidden : .automatic, for: .tabBar)
    .onAppear {
      prepare()
      stage.appear(grid, in: tab)
    }
    .onDisappear { stage.disappear(grid, in: tab) }
    .onChange(of: rules, initial: true) { grid.badgeRules = rules }
    .onChange(of: model.settings.dayHeadings, initial: true) { _, on in grid.headings = on }
    .onChange(of: model.view, initial: true) { grid.isNarrowed = model.view != .both }
    .onChange(of: shell.readOnly, initial: true) { _, on in
      grid.selectable = !on
      if on { grid.view?.clearSelection() }
    }
    // What nobody looks at is not read, and where the grid stands is kept before the app may end.
    .task(id: phase == .background) { if phase != .background { await model.run() } }
    .onChange(of: phase) { if phase == .background { page.keepDensity() } }
    .task { if model.access == .notAsked { await model.requestAccess() } }
  }

  private var rules: BadgeRules {
    BadgeRules(notBackedUp: page.model.settings.storageIndicator, spaces: page.model.settings.spaceBadges)
  }

  private func header(_ grid: TimelineModel) -> some View {
    RollingTitle(grid, name: tr(S.photos)) {
      // Lying down, a phone's row is folded into the bar and has no room for it.
      if height == .compact, width != .regular, grid.grouped, let menu = grid.menu { GridMenuButton(grid, menu) }
      OfflineMark()
      AvatarButton()
    }
  }

  private func prepare() {
    let grid = page.grid
    grid.menu = { [page] in AnyView(DisplayMenu(page: page)) }
    grid.onOpen = { [page] key, rect in if let view = page.grid.view { page.hooks.open(key, rect, view) } }
    grid.onVanished = { [page] gone in page.hooks.vanished(gone) }
  }

  /// Memories sit above the first day, unless the list is narrowed.
  private func lane(_ view: GridView) {
    guard let lane = page.hooks.lane else { return }
    if page.model.view != .both || page.grid.index.size == 0 { return view.banner = nil }
    if page.lane == nil { page.lane = lane.view() }
    view.bannerHeight = lane.height
    view.banner = page.lane
  }
}

/// What is shown, and how.
private struct DisplayMenu: View {
  let page: PhotosPage
  @Environment(\.strings) private var tr

  var body: some View {
    let model = page.model
    if model.canChooseView {
      Picker(
        page.grid.strings(S.library_view_assets_shown), selection: Binding { model.view } set: { model.choose($0) }
      ) {
        Label(page.grid.strings(S.library_view_show_everything), systemImage: "photo.stack").tag(LibraryView.both)
        Label(page.grid.strings(S.library_view_show_personal), systemImage: "person").tag(LibraryView.personal)
        Label(page.grid.strings(S.library_view_show_spaces), systemImage: "person.2").tag(LibraryView.spaces)
      }
    }
    Section {
      Toggle(
        page.grid.strings(S.timeline_day_headings), systemImage: "list.bullet.below.rectangle",
        isOn: Binding { model.settings.dayHeadings } set: { model.showHeadings($0) }
      )
    }
  }
}

/// Why there are no photos.
private struct EmptyPhotos: View {
  let page: PhotosPage
  @Environment(\.strings) private var tr
  @Environment(\.openURL) private var openURL

  var body: some View {
    let model = page.model
    switch model.content {
    case .failed:
      EmptyMessage(
        "exclamationmark.triangle", tr(S.timeline_failed_title), tr(S.timeline_failed_subtitle), action: (tr(S.retry), { model.retry() })
      )
      .accessibilityIdentifier("empty-failed")
    case let .empty(why, received):
      Group {
        switch why {
        case .arriving:
          EmptyMessage(
            "photo.stack", tr(S.timeline_arriving_title), tr(S.timeline_arriving_subtitle, ["count": .number(received)])
          )
        case .unreachable:
          EmptyMessage("icloud.slash", tr(S.timeline_unreachable_title), tr(S.timeline_unreachable_subtitle))
        case .nothingInView:
          EmptyMessage(
            model.view == .personal ? "person" : "person.2", tr(S.timeline_empty_filtered_title),
            tr(model.view == .personal ? S.library_view_personal_description : S.library_view_spaces_description),
            action: (tr(S.library_view_show_everything), { model.choose(.both) })
          )
        case .noAccess: noAccess(model)
        case .nothingHere:
          EmptyMessage(
            "photo.badge.plus", tr(S.timeline_empty_title), tr(S.timeline_empty_subtitle),
            action: page.hooks.setUpBackup.map { (tr(S.backup), $0) }
          )
        }
      }
      .accessibilityIdentifier("empty-\(why)")
    case .loading, .photos: EmptyView()
    }
  }

  private func noAccess(_ model: PhotosModel) -> some View {
    switch model.access {
    case .restricted: EmptyMessage("lock", tr(S.timeline_empty_title), tr(S.backup_access_restricted))
    case .denied:
      EmptyMessage(
        "lock", tr(S.timeline_empty_title), tr(S.backup_access_denied),
        action: (tr(S.manage_media_access_settings), { if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) } })
      )
    case .notAsked, .limited, .full:
      EmptyMessage(
        "photo.badge.plus", tr(S.timeline_empty_title), tr(S.backup_access_explain),
        action: (tr(S.backup_access_allow), { Task { await model.requestAccess() } })
      )
    }
  }
}
#endif
