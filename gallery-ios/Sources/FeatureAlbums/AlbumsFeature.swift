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
public protocol GridPicturing: AnyObject {
  var thumbs: Thumbs { get }
  var tileDetails: (any TimelineDetails)? { get }
  /// `changed` is called when what tiles show beyond the snapshot has come, or changed.
  func listen(_ owner: AnyObject, _ changed: @escaping () -> Void)
}

/// What other slices do with albums. Without one, what leads to it is not shown.
@MainActor
public struct AlbumsHooks {
  /// A photo was tapped. `PhotoPlaces` says where it stands, now and when it comes back.
  public var open: (RowKey, CGRect, any PhotoPlaces, RemoteId) -> Void = { _, _, _, _ in }
  public var vanished: (Vanished) -> Void = { _ in }
  /// What can be done with what is selected, where the tab bar was. The scene has the album, its policy, and removing photos
  /// and choosing a cover.
  public var selectionBar: ((AlbumScene) -> AnyView)?
  /// 26, 19, 28, 37.
  public var shareLink: ((RemoteId) -> Void)?
  public var linkToSpace: ((RemoteId) -> Void)?
  public var activity: ((RemoteId) -> Void)?
  public var slideshow: ((AlbumScene) -> Void)?
  /// The albums with this tag.
  public var openTag: ((PhotoTag) -> Void)?
  /// The photos' tag picker, over `tags`; `apply` takes what was chosen and what is new, and says whether it was done.
  public var pickTags: ((_ tags: [PhotoTag], _ apply: @escaping @MainActor ([PhotoTag], [String]) async -> Bool) -> Void)?
  /// The spaces photos can go to, above the albums of the picker. Told what is typed, and calls back with what to say when
  /// they are there.
  public var spacesSection: ((AddToRequest, _ query: String, _ added: @escaping @MainActor (String) -> Void) -> AnyView)?

  public init() {}
}

/// Albums, for as long as someone is signed in. Outlives its pages.
@MainActor @Observable
public final class AlbumsFeature {
  public let list: AlbumsModel
  @ObservationIgnored public var hooks = AlbumsHooks()
  @ObservationIgnored let ports: AlbumsPorts
  @ObservationIgnored let pictures: any GridPicturing
  @ObservationIgnored let strings: Strings
  /// Where each page was left, the ones looked at last.
  @ObservationIgnored private var places: [(album: RemoteId, saved: TimelineModel.Saved)] = []
  private var portraits: [RemoteId: ShellPerson] = [:]
  @ObservationIgnored private var asked: [RemoteId: Int64] = [:]
  /// The page the open viewer was opened from, until `viewerClosed`.
  @ObservationIgnored weak var viewed: AlbumPageModel?

  public init(_ ports: AlbumsPorts, _ pictures: any GridPicturing, strings: Strings) {
    self.ports = ports
    self.pictures = pictures
    self.strings = strings
    list = AlbumsModel(ports)
  }

  // MARK: Restoring

  public struct Saved: Codable, Equatable, Sendable {
    public var places: [String: TimelineModel.Saved]
    public init(places: [String: TimelineModel.Saved] = [:]) { self.places = places }
  }

  static let mostPlaces = 8

  public var saved: Saved { Saved(places: Dictionary(places.map { ("\($0.album)", $0.saved) }) { a, _ in a }) }

  public func restore(_ saved: Saved) { places = saved.places.compactMap { key, value in RemoteId(key).map { ($0, value) } } }

  func place(of album: RemoteId) -> TimelineModel.Saved? { places.first { $0.album == album }?.saved }

  func keep(_ saved: TimelineModel.Saved, of album: RemoteId) {
    places.removeAll { $0.album == album }
    places.insert((album, saved), at: 0)
    places = Array(places.prefix(Self.mostPlaces))
  }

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

  func counted(_ n: Int) -> String { strings(S.items_count, ["count": .number(n)]) }

  /// "12 items · Owned", as the Flutter app has it.
  func line(_ album: Album) -> String {
    let whose = album.isOwned
      ? strings(album.isShared ? S.shared : S.owned)
      : album.owner.map { strings(S.shared_by_user, ["user": .text($0.name)]) } ?? strings(S.shared)
    return "\(counted(album.photos)) · \(whose)"
  }

  /// From the first photo to the last, by the wall clock where they were taken.
  func dates(_ album: Album) -> String? {
    guard let first = album.firstAt, let last = album.lastAt else { return nil }
    let a = Date(timeIntervalSince1970: Double(first) / 1000), b = Date(timeIntervalSince1970: Double(last) / 1000)
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    let locale = strings.locale.locale
    if calendar.isDate(a, inSameDayAs: b) || b < a {
      return a.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted, locale: locale, calendar: calendar, timeZone: .gmt))
    }
    return (a..<b).formatted(Date.IntervalFormatStyle(date: .abbreviated, time: .omitted, locale: locale, calendar: calendar, timeZone: .gmt))
  }
}

// MARK: The viewer over an album's page

extension AlbumsFeature {
  /// The album whose page the open viewer was opened from; nil elsewhere.
  public var viewerAlbum: Album? { viewed?.album }

  /// The viewer closed: what it was opened from is forgotten.
  public func viewerClosed() { viewed = nil }

  /// "Set as album cover" in the viewer opened from an album's page, for whoever may choose its cover (`album_action_test.dart`).
  /// Without the server it is disabled. `say` tells how it went.
  public func coverItem(say: @escaping @MainActor (String) -> Void) -> ViewerItem {
    ViewerItem(
      .action(.setAlbumCover), S.set_as_album_cover, symbol: "photo.badge.checkmark",
      shows: { [weak self] s in (self?.viewed?.coverOffer(s.shown) ?? .hidden) != .hidden }
    ) { [weak self] s, _ in
      guard let self, let model = viewed, let asset = s.shown?.ref.remote else { return }
      let strings = strings
      Task {
        let error = await model.setCover(asset: asset)
        if error != nil { Haptics.shared.play(.reject) }
        say(strings(error == nil ? S.album_cover_updated : S.errors_unable_to_update_album_cover))
      }
    }
  }
}

/// One album's page as it is while it is open: its model, and where its grid stands.
@MainActor @Observable
public final class AlbumScene {
  public let model: AlbumPageModel
  public let grid: TimelineModel
  @ObservationIgnored private let albums: AlbumsFeature

  init(_ id: RemoteId, _ albums: AlbumsFeature) {
    self.albums = albums
    model = AlbumPageModel(id, albums.ports)
    model.known = albums.list.all.first { $0.id == id }
    let words = DateText(locale: albums.strings.locale.locale)
    grid = TimelineModel(albums.pictures.thumbs, details: albums.pictures.tileDetails, strings: albums.strings, words: words)
    let settings = albums.ports.settings.value
    grid.headings = settings.dayHeadings
    grid.badgeRules = BadgeRules(notBackedUp: settings.storageIndicator, spaces: settings.spaceBadges)
    if settings.rememberPlaces, let place = albums.place(of: id) {
      // Where it was left only when asked; else at its top.
      grid.restore(place)
    } else if let density = TimelineModel.openingDensity(kept: settings.density) {
      grid.restore(.init(place: nil, density: density, mode: .all))
    }
    albums.pictures.listen(self) { [weak grid] in grid?.detailsChanged() }
    model.onIndex = { [weak grid] index, isOther in grid?.update(index, fresh: isOther) }
  }

  func keep() { albums.keep(grid.saved, of: model.id) }

  public var chosen: Set<RowKey> { grid.view?.chosen ?? [] }
  public func clearSelection() { grid.view?.clearSelection() }
}

extension AlbumsFeature {
  // MARK: From the search field

  /// Photos into an album named by a row of search's field: what the add-to picker does, in its words.
  public func add(_ photos: [AssetRef], toAlbum id: RemoteId) async -> (text: String, isDone: Bool) {
    await AlbumAdding.add(photos, to: id, named: list.all.first { $0.id == id }?.name, via: ports.albums, strings)
  }

  /// A new album named by the text typed in search's field, with the photos.
  public func create(_ name: String, with photos: [AssetRef]) async -> (text: String, isDone: Bool) {
    await AlbumAdding.create(name, with: photos, via: ports.albums, strings)
  }
}
#endif
