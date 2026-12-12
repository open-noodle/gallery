#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import Observation
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// A grid's pictures and marks, for as long as someone is signed in.
@MainActor
public protocol SpacePicturing: AnyObject {
  var thumbs: Thumbs { get }
  var tileDetails: (any TimelineDetails)? { get }
  /// `changed` is called when what tiles show beyond the snapshot has come, or changed.
  func listen(_ owner: AnyObject, _ changed: @escaping () -> Void)
}

/// What other slices do with spaces. Without one, what leads to it is not shown.
@MainActor
public struct SpacesHooks {
  /// A photo was tapped. `PhotoPlaces` says where it stands, now and when it comes back (15).
  public var open: (RowKey, CGRect, any PhotoPlaces, RemoteId) -> Void = { _, _, _, _ in }
  public var vanished: (Vanished) -> Void = { _ in }
  /// What can be done with what is selected, where the tab bar was (16). The scene has the space, its policy and removing photos.
  public var selectionBar: ((SpaceScene) -> AnyView)?
  /// The add-to picker of the albums, for photos chosen in a space (17): they are in it already.
  public var addTo: (([AssetRef], _ space: RemoteId, _ done: @escaping @MainActor () -> Void) -> Void)?
  /// Its people (22.4); offered unless face recognition is off for it.
  public var people: ((RemoteId) -> Void)?
  /// Its albums (19): one of them, all of them, and linking one. The shelf on a space's page scrolls inside its grid, under no
  /// navigation stack, so without `openAlbum` it is not shown; the hosts push the routes `spaceAlbum` and `spaceAlbums`.
  /// Without `linkAlbum` the feature opens its own link sheet.
  public var openAlbum: ((_ space: RemoteId, _ album: RemoteId) -> Void)?
  public var allAlbums: ((RemoteId) -> Void)?
  public var linkAlbum: ((RemoteId) -> Void)?
  /// What can be done with what is selected in an album of a space (16), Remove from album among it (19.4); the app's.
  public var albumSelectionBar: ((SpaceAlbumScene) -> AnyView)?
  /// A shared link of the space (26).
  public var shareLink: ((RemoteId) -> Void)?
  /// A link of one of its albums, scoped to the space (#1018, #1387); `role` is the viewer's in the space.
  public var shareAlbumLink: ((_ space: RemoteId, _ album: RemoteId, _ role: SpaceRole?) -> Void)?

  public init() {}
}

/// Spaces, for as long as someone is signed in. Outlives its pages.
@MainActor @Observable
public final class SpacesFeature {
  public let list: SpacesModel
  @ObservationIgnored public var hooks = SpacesHooks()
  @ObservationIgnored let ports: SpacesPorts
  @ObservationIgnored let pictures: any SpacePicturing
  @ObservationIgnored let strings: Strings
  /// Where each page was left, the ones looked at last.
  @ObservationIgnored private var places: [(space: RemoteId, saved: TimelineModel.Saved)] = []
  /// A photo a page is to open at, once: view in timeline (25.3).
  @ObservationIgnored private var targets: [RemoteId: RowKey] = [:]
  private var portraits: [RemoteId: ShellPerson] = [:]
  @ObservationIgnored private var asked: [RemoteId: Int64] = [:]
  /// The page the open viewer was opened from, until `viewerClosed`. A space's albums leave it unset: their photos are an album's.
  @ObservationIgnored weak var viewed: SpacePageModel?

  public init(_ ports: SpacesPorts, _ pictures: any SpacePicturing, strings: Strings) {
    self.ports = ports
    self.pictures = pictures
    self.strings = strings
    list = SpacesModel(ports)
  }

  // MARK: Restoring (4.8)

  public struct Saved: Codable, Equatable, Sendable {
    public var places: [String: TimelineModel.Saved]
    public init(places: [String: TimelineModel.Saved] = [:]) { self.places = places }
  }

  static let mostPlaces = 8

  public var saved: Saved { Saved(places: Dictionary(places.map { ("\($0.space)", $0.saved) }) { a, _ in a }) }

  public func restore(_ saved: Saved) { places = saved.places.compactMap { key, value in RemoteId(key).map { ($0, value) } } }

  func place(of space: RemoteId) -> TimelineModel.Saved? { places.first { $0.space == space }?.saved }

  func keep(_ saved: TimelineModel.Saved, of space: RemoteId) {
    places.removeAll { $0.space == space }
    places.insert((space, saved), at: 0)
    places = Array(places.prefix(Self.mostPlaces))
  }

  /// The page of `space` opens at `photo` the next time it is made: the app pops the viewer, leaves search and only then opens the
  /// page, which is the reverse of the main timeline's order (`view_in_timeline_action.dart`).
  public func aim(_ space: RemoteId, at photo: RowKey) { targets[space] = photo }

  func target(of space: RemoteId) -> RowKey? { targets.removeValue(forKey: space) }

  // MARK: People

  func person(_ user: AlbumUser) -> ShellPerson {
    if user.hasPicture, asked[user.id] != user.pictureChangedAt {
      asked[user.id] = user.pictureChangedAt
      Task { [ports] in
        if let image = await ports.portrait(user) { portraits[user.id] = ShellPerson(name: user.name, color: user.color, image: image) }
      }
    }
    return ShellPerson(name: user.name, color: user.color, image: user.hasPicture ? portraits[user.id]?.image : nil)
  }

  // MARK: Words

  /// "12 photos · 3 members".
  func line(_ space: Space, photos: Int? = nil) -> String {
    let photos = strings(S.memory_assets_count, ["count": .number(photos ?? space.photos)])
    return "\(photos) · \(strings(S.spaces_member_count, ["count": .number(space.members.count)]))"
  }

  func roleName(_ role: SpaceRole?) -> String {
    switch role {
    case .owner: strings(S.owner)
    case .editor: strings(S.role_editor)
    case .viewer: strings(S.role_viewer)
    case nil: ""
    }
  }

  /// What the page with the photos is to be called while the space is not here.
  func title(_ space: Space?) -> String { space?.name ?? strings(S.spaces_space) }

  // MARK: The picker of the albums

  /// The spaces photos can go to, for the add-to picker of the albums (17.7, 18.1). `done` is called with what to say when they
  /// are there; the picker closes itself then.
  public func addSection(_ photos: [AssetRef], except: RemoteId?, query: String, done: @escaping @MainActor (String) -> Void) -> some View {
    SpaceTargetsSection(spaces: self, photos: photos, except: except, query: query, done: done)
  }

  // MARK: Albums of spaces (19)

  /// The server has them and the app was given their port: absent means hidden, never an error.
  public var hasSpaceAlbums: Bool { ports.spaceAlbums != nil }

  /// The page of `Route.spaceAlbums`.
  public func albumsScreen(_ space: RemoteId, folder: RemoteId?) -> some View { SpaceAlbumsScreen(self, space: space, folder: folder) }

  /// The page of `Route.spaceAlbum`.
  public func albumPage(_ space: RemoteId, album: RemoteId) -> some View { SpaceAlbumPage(self, space: space, album: album) }

  /// The sheet behind the albums' "Link to space" (17.6), for `AlbumsHooks.linkToSpace`.
  public func linkToSpace(_ album: RemoteId) -> some View { LinkToSpaceScreen(self, album: album) }

  // MARK: The viewer over a space's page

  /// The viewer closed: what it was opened from is forgotten.
  public func viewerClosed() { viewed = nil }

  /// "Set as space cover" in the viewer opened from a space's page, for its owners and editors, as the web offers it. Without the
  /// server it is disabled. `say` tells how it went.
  public func coverItem(say: @escaping @MainActor (String) -> Void) -> ViewerItem {
    ViewerItem(
      .spaceCover, S.set_as_space_cover, symbol: "photo.badge.checkmark",
      shows: { [weak self] s in (self?.viewed?.coverOffer(s.shown) ?? .hidden) != .hidden }
    ) { [weak self] s, _ in
      guard let self, let model = viewed, let asset = s.shown?.ref.remote else { return }
      let strings = strings
      Task {
        let error = await model.setCover(asset: asset)
        if error != nil { Haptics.shared.play(.reject) }
        say(strings(error == nil ? S.space_cover_updated : S.errors_unable_to_update_space_cover))
      }
    }
  }
}

/// One space's page as it is while it is open: its model, and where its grid stands.
@MainActor @Observable
public final class SpaceScene {
  public let model: SpacePageModel
  public let grid: TimelineModel
  @ObservationIgnored private let spaces: SpacesFeature

  init(_ id: RemoteId, _ spaces: SpacesFeature) {
    self.spaces = spaces
    model = SpacePageModel(id, spaces.ports)
    model.known = spaces.list.all.first { $0.id == id }
    let words = DateText(locale: spaces.strings.locale.locale)
    grid = TimelineModel(spaces.pictures.thumbs, details: spaces.pictures.tileDetails, strings: spaces.strings, words: words)
    let settings = spaces.ports.settings.value
    grid.headings = settings.dayHeadings
    // A space's own tiles carry no space badge: every one of them is in it.
    grid.badgeRules = BadgeRules(notBackedUp: settings.storageIndicator, spaces: false)
    if let target = spaces.target(of: id) {
      grid.restore(.init(place: GridPlace(key: target, y: Approved.Hero.height), density: TimelineModel.openingDensity(kept: settings.density) ?? Density.initial, mode: .all))
    } else if settings.rememberPlaces, let place = spaces.place(of: id) {
      // Where it was left only when asked; else at its top (owner, 2026-12-06).
      grid.restore(place)
    } else if let density = TimelineModel.openingDensity(kept: settings.density) {
      grid.restore(.init(place: nil, density: density, mode: .all))
    }
    spaces.pictures.listen(self) { [weak grid] in grid?.detailsChanged() }
    model.onIndex = { [weak grid] index, isOther in grid?.update(index, fresh: isOther) }
  }

  func keep() { spaces.keep(grid.saved, of: model.id) }

  public var chosen: Set<RowKey> { grid.view?.chosen ?? [] }
  public func clearSelection() { grid.view?.clearSelection() }
}

extension SpacesFeature {
  // MARK: From the search field (search spec 6.7.1, C8)

  /// Photos into a space named by a row of search's field: what the space picker does, in its words. Photos it would refuse
  /// whole are not sent, and why is said.
  public func add(_ photos: [AssetRef], toSpace id: RemoteId) async -> (text: String, isDone: Bool) {
    await SpaceAdding.add(photos, to: id, via: ports.spaces, timelines: ports.timelines, viewer: ports.viewer(), strings)
  }
}
#endif
