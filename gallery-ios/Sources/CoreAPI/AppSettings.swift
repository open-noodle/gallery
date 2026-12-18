import CoreModel
import Foundation
import Synchronization

public enum AppTheme: String, CaseIterable, Codable, Sendable { case system, light, dark }

/// The ten of the Flutter app (`constants/colors.dart`).
public enum AppAccent: String, CaseIterable, Codable, Sendable {
  case indigo, deepPurple, pink, red, orange, yellow, lime, green, cyan, slateGray
}

/// The most a cache of pictures takes of this device, in megabytes.
public enum CacheLimit: Int, CaseIterable, Codable, Sendable {
  case half = 500, one = 1_000, two = 2_000, five = 5_000, ten = 10_000

  public static let standard = CacheLimit.one
  public var bytes: Int { rawValue * 1_000_000 }
}

/// What the user chose on this device, whoever is signed in: per app, as the Flutter app keeps its settings (`Store`). A choice
/// this version cannot read is the default and takes no other with it.
public struct AppSettings: Hashable, Sendable {
  public var theme = AppTheme.system
  public var accent = AppAccent.indigo
  /// Pages behind lists and forms take a little of the accent color.
  public var colorful = false
  public var haptics = true
  /// The places of the bar as the user arranged them, each by its name, in their order. Nil: never arranged. A name this version
  /// does not know is left out of the bar and kept here.
  public var bar: [String]?
  /// The same for a wide window (a tablet's), arranged apart. Nil: never arranged.
  public var barWide: [String]?
  public var readOnly = false

  public var libraryView = LibraryView.both
  public var dayHeadings = false
  /// Memories above the first day of the timeline. Their own page stays either way; the account's switch turns both off.
  public var memoryLane = true
  /// An album or a space opens where it was left. Off, as the owner chose: each opens at its top.
  public var rememberPlaces = false
  /// Nil: as it comes.
  public var density: Int?
  public var preferRemote = false
  public var storageIndicator = true
  public var spaceBadges = true
  public var thumbnailLimit = CacheLimit.standard
  public var previewLimit = CacheLimit.standard

  public var albumSort = AlbumSortMode.mostRecent
  public var albumSortReverse = false
  /// Cards; a list otherwise.
  public var albumGrid = true

  /// Recent activity first, as the Flutter app starts (`settings_key.dart`).
  public var spaceSort = SpaceSortMode.recentActivity
  public var spaceSortReverse = false

  /// Recently linked first, as the Flutter app starts (`space_albums_config.dart`).
  public var spaceAlbumSort = SpaceAlbumSortMode.recentlyLinked
  public var spaceAlbumSortReverse = false

  /// Cleanup's remembered choices as its own text (`CleanupPrefs.saved`, Flutter's StoreKey 90007). Nil: none yet.
  public var cleanupPrefs: String?
  // The viewer, with the Flutter app's defaults (`app_settings.service.dart`).
  public var loadOriginal = false
  public var tapToNavigate = false
  public var autoplay = true
  public var loopVideos = true
  public var originalVideo = false
  /// Smaller videos on mobile data, where the server makes them.
  public var dataSaver = true
  /// Videos start muted until the sound button is used; otherwise they follow the silent switch.
  public var videosStartMuted = false
  /// Live Text on photos. Flutter has none; on, as in the system's Photos app.
  public var liveText = true
  /// HDR photos at their full brightness (not in Flutter). Off: their highlights went far brighter than the rest of the screen.
  public var viewsHDR = false

  // The slideshow, with the Flutter app's defaults.
  public var slideshowRepeat = true
  public var slideshowSeconds = 5
  public var slideshowLook = SlideshowLook.blurred
  public var slideshowDirection = SlideshowDirection.forward

  /// Offers the troubleshooting page of a photo; off, as in the Flutter app.
  public var troubleshooting = false
  /// The release of the last What's new shown or skipped. Nil: none was.
  public var whatsNewSeen: String?
  /// What the user pinned to the top of the Library, each page as its own text. Nil: never changed.
  public var libraryPins: [String]?
  /// Whose `libraryPins` they are: another account that signs in here has the default ones. Nil: as they were before it was kept.
  public var libraryPinsOf: String?
  /// The Filters page's widgets and the quick filters, as `SearchLayout` writes them: one per device,
  /// for every account. Nil: never arranged.
  public var searchLayout: String?
  /// The search pickers' sorts and People's kind (`SearchSheetPrefs`), as Flutter keeps them (StoreKey 90003-90005). Nil: the
  /// default.
  public var searchPeopleSort: String?
  public var searchPlacesSort: String?
  public var searchPeopleType: String?
  /// The server address typed on the sign-in form, without a password, until somebody signs in: the system drops a scene's own
  /// state when the app is closed from the switcher.
  public var signInAddress: String?
  /// Free up space's choices, as `FreeUpModel` writes them. Nil: never chosen.
  public var freeUp: String?

  // Notifications of this device. Gallery's own are let in between these minutes of the day, memories at the last.
  public var noticeFrom = NoticeTimes.standard.from
  public var noticeUntil = NoticeTimes.standard.until
  public var noticeMemoryAt = NoticeTimes.standard.memoryAt
  /// Backup's notices: that it has not finished for long, or that the server ended the session; and that a run in the
  /// background sent photos.
  public var backupFailedNotice = true
  public var backupCompletedNotice = false
  /// The card that says what Gallery now notifies about was shown, or the system's question was asked here.
  public var noticeCardSeen = false
  /// The system's full question was asked at a moment of value.
  public var noticesAsked = false

  public init() {}

  public var noticeTimes: NoticeTimes { NoticeTimes(from: noticeFrom, until: noticeUntil, memoryAt: noticeMemoryAt) }

  /// `libraryPins` for [owner]: nil, the default, when they are another account's.
  public func pins(of owner: String) -> [String]? { libraryPinsOf == nil || libraryPinsOf == owner ? libraryPins : nil }
}

extension AppSettings: Codable {
  private enum Keys: String, CodingKey {
    case theme, accent, colorful, haptics, bar, barWide, readOnly, libraryView, dayHeadings, density, preferRemote
    case memoryLane, rememberPlaces
    case storageIndicator, spaceBadges, thumbnailLimit, previewLimit, albumSort, albumSortReverse, albumGrid, spaceSort, spaceSortReverse
    case spaceAlbumSort, spaceAlbumSortReverse, cleanupPrefs
    case loadOriginal, tapToNavigate, autoplay, loopVideos, originalVideo, dataSaver, videosStartMuted, liveText, viewsHDR
    case slideshowRepeat, slideshowSeconds, slideshowLook, slideshowDirection
    case troubleshooting, whatsNewSeen, libraryPins, libraryPinsOf, searchLayout, searchPeopleSort, searchPlacesSort, searchPeopleType
    case signInAddress, freeUp
    case noticeFrom, noticeUntil, noticeMemoryAt, backupFailedNotice, backupCompletedNotice, noticeCardSeen, noticesAsked
  }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: Keys.self)
    func read<T: Decodable>(_ key: Keys, _ otherwise: T) -> T { ((try? box.decodeIfPresent(T.self, forKey: key)) ?? nil) ?? otherwise }
    let standard = AppSettings()
    theme = read(.theme, standard.theme)
    accent = read(.accent, standard.accent)
    colorful = read(.colorful, standard.colorful)
    haptics = read(.haptics, standard.haptics)
    bar = read(.bar, standard.bar)
    barWide = read(.barWide, standard.barWide)
    readOnly = read(.readOnly, standard.readOnly)
    libraryView = LibraryView(rawValue: read(.libraryView, "")) ?? standard.libraryView
    dayHeadings = read(.dayHeadings, standard.dayHeadings)
    memoryLane = read(.memoryLane, standard.memoryLane)
    rememberPlaces = read(.rememberPlaces, standard.rememberPlaces)
    density = read(.density, standard.density)
    preferRemote = read(.preferRemote, standard.preferRemote)
    storageIndicator = read(.storageIndicator, standard.storageIndicator)
    spaceBadges = read(.spaceBadges, standard.spaceBadges)
    thumbnailLimit = read(.thumbnailLimit, standard.thumbnailLimit)
    previewLimit = read(.previewLimit, standard.previewLimit)
    albumSort = AlbumSortMode(rawValue: read(.albumSort, "")) ?? standard.albumSort
    albumSortReverse = read(.albumSortReverse, standard.albumSortReverse)
    albumGrid = read(.albumGrid, standard.albumGrid)
    spaceSort = SpaceSortMode(rawValue: read(.spaceSort, "")) ?? standard.spaceSort
    spaceSortReverse = read(.spaceSortReverse, standard.spaceSortReverse)
    spaceAlbumSort = SpaceAlbumSortMode(rawValue: read(.spaceAlbumSort, "")) ?? standard.spaceAlbumSort
    spaceAlbumSortReverse = read(.spaceAlbumSortReverse, standard.spaceAlbumSortReverse)
    cleanupPrefs = read(.cleanupPrefs, standard.cleanupPrefs)
    loadOriginal = read(.loadOriginal, standard.loadOriginal)
    tapToNavigate = read(.tapToNavigate, standard.tapToNavigate)
    autoplay = read(.autoplay, standard.autoplay)
    loopVideos = read(.loopVideos, standard.loopVideos)
    originalVideo = read(.originalVideo, standard.originalVideo)
    dataSaver = read(.dataSaver, standard.dataSaver)
    videosStartMuted = read(.videosStartMuted, standard.videosStartMuted)
    liveText = read(.liveText, standard.liveText)
    viewsHDR = read(.viewsHDR, standard.viewsHDR)
    slideshowRepeat = read(.slideshowRepeat, standard.slideshowRepeat)
    slideshowSeconds = SlideshowSettings.offered(read(.slideshowSeconds, standard.slideshowSeconds))
    slideshowLook = SlideshowLook(rawValue: read(.slideshowLook, "")) ?? standard.slideshowLook
    slideshowDirection = SlideshowDirection(rawValue: read(.slideshowDirection, "")) ?? standard.slideshowDirection
    troubleshooting = read(.troubleshooting, standard.troubleshooting)
    // What's new takes a release it cannot read as none seen.
    whatsNewSeen = read(.whatsNewSeen, standard.whatsNewSeen)
    libraryPins = read(.libraryPins, standard.libraryPins)
    libraryPinsOf = read(.libraryPinsOf, standard.libraryPinsOf)
    searchLayout = read(.searchLayout, standard.searchLayout)
    searchPeopleSort = read(.searchPeopleSort, standard.searchPeopleSort)
    searchPlacesSort = read(.searchPlacesSort, standard.searchPlacesSort)
    searchPeopleType = read(.searchPeopleType, standard.searchPeopleType)
    signInAddress = read(.signInAddress, standard.signInAddress)
    freeUp = read(.freeUp, standard.freeUp)
    noticeFrom = read(.noticeFrom, standard.noticeFrom)
    noticeUntil = read(.noticeUntil, standard.noticeUntil)
    noticeMemoryAt = read(.noticeMemoryAt, standard.noticeMemoryAt)
    backupFailedNotice = read(.backupFailedNotice, standard.backupFailedNotice)
    backupCompletedNotice = read(.backupCompletedNotice, standard.backupCompletedNotice)
    noticeCardSeen = read(.noticeCardSeen, standard.noticeCardSeen)
    noticesAsked = read(.noticesAsked, standard.noticesAsked)
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.container(keyedBy: Keys.self)
    try box.encode(theme, forKey: .theme)
    try box.encode(accent, forKey: .accent)
    try box.encode(colorful, forKey: .colorful)
    try box.encode(haptics, forKey: .haptics)
    try box.encodeIfPresent(bar, forKey: .bar)
    try box.encodeIfPresent(barWide, forKey: .barWide)
    try box.encode(readOnly, forKey: .readOnly)
    try box.encode(libraryView.rawValue, forKey: .libraryView)
    try box.encode(dayHeadings, forKey: .dayHeadings)
    try box.encode(memoryLane, forKey: .memoryLane)
    try box.encode(rememberPlaces, forKey: .rememberPlaces)
    try box.encodeIfPresent(density, forKey: .density)
    try box.encode(preferRemote, forKey: .preferRemote)
    try box.encode(storageIndicator, forKey: .storageIndicator)
    try box.encode(spaceBadges, forKey: .spaceBadges)
    try box.encode(thumbnailLimit, forKey: .thumbnailLimit)
    try box.encode(previewLimit, forKey: .previewLimit)
    try box.encode(albumSort.rawValue, forKey: .albumSort)
    try box.encode(albumSortReverse, forKey: .albumSortReverse)
    try box.encode(albumGrid, forKey: .albumGrid)
    try box.encode(spaceSort.rawValue, forKey: .spaceSort)
    try box.encode(spaceSortReverse, forKey: .spaceSortReverse)
    try box.encode(spaceAlbumSort.rawValue, forKey: .spaceAlbumSort)
    try box.encode(spaceAlbumSortReverse, forKey: .spaceAlbumSortReverse)
    try box.encodeIfPresent(cleanupPrefs, forKey: .cleanupPrefs)
    try box.encode(loadOriginal, forKey: .loadOriginal)
    try box.encode(tapToNavigate, forKey: .tapToNavigate)
    try box.encode(autoplay, forKey: .autoplay)
    try box.encode(loopVideos, forKey: .loopVideos)
    try box.encode(originalVideo, forKey: .originalVideo)
    try box.encode(dataSaver, forKey: .dataSaver)
    try box.encode(videosStartMuted, forKey: .videosStartMuted)
    try box.encode(liveText, forKey: .liveText)
    try box.encode(viewsHDR, forKey: .viewsHDR)
    try box.encode(slideshowRepeat, forKey: .slideshowRepeat)
    try box.encode(slideshowSeconds, forKey: .slideshowSeconds)
    try box.encode(slideshowLook.rawValue, forKey: .slideshowLook)
    try box.encode(slideshowDirection.rawValue, forKey: .slideshowDirection)
    try box.encode(troubleshooting, forKey: .troubleshooting)
    try box.encodeIfPresent(whatsNewSeen, forKey: .whatsNewSeen)
    try box.encodeIfPresent(libraryPins, forKey: .libraryPins)
    try box.encodeIfPresent(libraryPinsOf, forKey: .libraryPinsOf)
    try box.encodeIfPresent(searchLayout, forKey: .searchLayout)
    try box.encodeIfPresent(searchPeopleSort, forKey: .searchPeopleSort)
    try box.encodeIfPresent(searchPlacesSort, forKey: .searchPlacesSort)
    try box.encodeIfPresent(searchPeopleType, forKey: .searchPeopleType)
    try box.encodeIfPresent(signInAddress, forKey: .signInAddress)
    try box.encodeIfPresent(freeUp, forKey: .freeUp)
    try box.encode(noticeFrom, forKey: .noticeFrom)
    try box.encode(noticeUntil, forKey: .noticeUntil)
    try box.encode(noticeMemoryAt, forKey: .noticeMemoryAt)
    try box.encode(backupFailedNotice, forKey: .backupFailedNotice)
    try box.encode(backupCompletedNotice, forKey: .backupCompletedNotice)
    try box.encode(noticeCardSeen, forKey: .noticeCardSeen)
    try box.encode(noticesAsked, forKey: .noticesAsked)
  }
}

extension AppSettings {
  /// The search pickers' sorts as they were left: what cannot be read is the default.
  public var searchSheetPrefs: SearchSheetPrefs {
    get { SearchSheetPrefs(peopleSort: searchPeopleSort, placesSort: searchPlacesSort, peopleType: searchPeopleType) }
    set {
      searchPeopleSort = newValue.peopleSort.rawValue
      searchPlacesSort = newValue.placesSort.rawValue
      searchPeopleType = newValue.peopleType.rawValue
    }
  }
}

extension AppSettings {
  /// What the viewer reads of them, at every photo, so that a change counts from the next one.
  public var viewer: ViewerSettings {
    var viewer = ViewerSettings()
    viewer.loadOriginal = loadOriginal
    viewer.tapToNavigate = tapToNavigate
    viewer.autoplay = autoplay
    viewer.loop = loopVideos
    viewer.originalVideo = originalVideo
    viewer.dataSaver = dataSaver
    viewer.preferRemote = preferRemote
    viewer.startsMuted = videosStartMuted
    viewer.liveText = liveText
    viewer.hdr = viewsHDR
    return viewer
  }
}

extension AppSettings {
  /// What the slideshow reads of them, at every photo, so that a change counts from the next one.
  public var slideshow: SlideshowSettings {
    var slideshow = SlideshowSettings()
    slideshow.repeats = slideshowRepeat
    slideshow.seconds = SlideshowSettings.offered(slideshowSeconds)
    slideshow.look = slideshowLook
    slideshow.direction = slideshowDirection
    return slideshow
  }
}

/// Where the settings are kept, as text.
public protocol SettingsStore: Sendable {
  func read() -> String?
  func write(_ text: String)
}

/// The settings, read once and written with every change.
public final class AppSettingsPort: Sendable {
  public let state: LiveValue<AppSettings>
  private let store: any SettingsStore
  /// One change at a time, or the last written would not be the last made.
  private let writing = Mutex(())

  public init(_ store: any SettingsStore) {
    self.store = store
    let kept = store.read().flatMap { try? JSONDecoder().decode(AppSettings.self, from: Data($0.utf8)) }
    state = LiveValue(kept ?? AppSettings())
  }

  public var value: AppSettings { state.value }

  public func change(_ edit: (inout AppSettings) -> Void) {
    writing.withLock { _ in
      let before = state.value
      state.update(edit)
      let now = state.value
      guard now != before, let data = try? JSONEncoder().encode(now) else { return }
      store.write(String(decoding: data, as: UTF8.self))
    }
  }
}

/// In the app's own defaults, which are removed with the app's data.
public struct DefaultsStore: SettingsStore {
  private let key: String
  public init(_ key: String = "settings") { self.key = key }
  public func read() -> String? { UserDefaults.standard.string(forKey: key) }
  public func write(_ text: String) { UserDefaults.standard.set(text, forKey: key) }
}
