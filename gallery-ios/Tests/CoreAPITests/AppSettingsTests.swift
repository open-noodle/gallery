import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreAPI

struct AppSettingsTests {
  final class Store: SettingsStore {
    private let text: Mutex<String?>
    init(_ text: String? = nil) { self.text = Mutex(text) }
    func read() -> String? { text.withLock { $0 } }
    func write(_ new: String) { text.withLock { $0 = new } }
  }

  @Test func everyChoiceSurvivesARestart() {
    let store = Store(), settings = AppSettingsPort(store)
    settings.change {
      $0.theme = .dark
      $0.accent = .cyan
      $0.colorful = true
      $0.haptics = false
      $0.bar = ["photos", "people", "library", "search"]
      $0.barWide = ["photos", "albums", "spaces", "people", "places", "library", "search"]
      $0.readOnly = true
      $0.libraryView = .spaces
      $0.dayHeadings = true
      $0.memoryLane = false
      $0.rememberPlaces = true
      $0.density = 4
      $0.preferRemote = true
      $0.storageIndicator = false
      $0.spaceBadges = false
      $0.thumbnailLimit = .five
      $0.previewLimit = .two
      $0.albumSort = .title
      $0.albumSortReverse = true
      $0.albumGrid = false
      $0.spaceSort = .name
      $0.spaceSortReverse = true
      $0.spaceAlbumSort = .oldestPhoto
      $0.spaceAlbumSortReverse = true
      $0.cleanupPrefs = #"{"sort":"largest"}"#
      $0.loadOriginal = true
      $0.tapToNavigate = true
      $0.autoplay = false
      $0.loopVideos = false
      $0.originalVideo = true
      $0.dataSaver = false
      $0.videosStartMuted = true
      $0.liveText = false
      $0.viewsHDR = true
      $0.mapsApp = .google
      $0.slideshowRepeat = false
      $0.slideshowSeconds = 20
      $0.slideshowLook = .cover
      $0.slideshowDirection = .shuffle
      $0.troubleshooting = true
      $0.whatsNewSeen = "5.6.0"
      $0.libraryPins = [#"{"album":{"_0":"x"}}"#, ""]
      $0.libraryPinsOf = "alice"
      $0.searchLayout = #"{"v":1,"widgets":[],"hidden":[],"quick":["tags"]}"#
      $0.searchPeopleSort = "name"
      $0.searchPlacesSort = "name"
      $0.searchPeopleType = "pets"
      $0.signInAddress = "https://photos.test"
      $0.freeUp = #"{"days":30}"#
      $0.cropGuide = "spiral 1"
      $0.keep(Signature(strokes: [[0, 0, 1, 0.5]], ratio: 2.5), of: "alice")
      $0.stickers = StickerMemory(recent: ["🐶"], tone: 2)
    }
    let made = settings.value
    #expect(AppSettingsPort(store).value == made)
    // A field that is left out of the coding, above or in the type, is found here.
    let keys = Set((try? JSONSerialization.jsonObject(with: Data((store.read() ?? "").utf8)) as? [String: Any])?.keys.map { $0 } ?? [])
    #expect(keys == Set(Mirror(reflecting: made).children.compactMap(\.label)))
    let standard = AppSettings()
    for (a, b) in zip(Mirror(reflecting: made).children, Mirror(reflecting: standard).children) {
      #expect("\(a.value)" != "\(b.value)", "\(a.label ?? "") has its default here")
    }
  }

  @Test func whatOneAccountPinnedIsTheDefaultForAnother() {
    var settings = AppSettings()
    settings.libraryPins = ["mine"]
    #expect(settings.pins(of: "bob") == ["mine"], "kept before whose they are was")
    settings.libraryPinsOf = "alice"
    #expect(settings.pins(of: "alice") == ["mine"])
    #expect(settings.pins(of: "bob") == nil)
  }

  @Test func aSignatureIsOnlyForWhoDrewIt() {
    var settings = AppSettings()
    let made = Signature(strokes: [[0, 0, 1, 1]], ratio: 2)
    settings.keep(made, of: "alice")
    #expect(settings.signature(of: "alice") == made && settings.signature(of: "bob") == nil)
    settings.signatureOf = nil
    #expect(settings.signature(of: "alice") == nil)
  }

  @Test func theLastStickersSurviveARestart() {
    let store = Store(), settings = AppSettingsPort(store)
    #expect(settings.value.stickers == StickerMemory())
    settings.change {
      $0.stickers.used("🐶")
      $0.stickers.tone = 3
    }
    #expect(AppSettingsPort(store).value.stickers == StickerMemory(recent: ["🐶"], tone: 3))
    #expect(AppSettingsPort(Store(#"{"stickers":7,"readOnly":true}"#)).value.stickers == StickerMemory())
  }

  /// The search pickers' sorts survive a restart; one that cannot be read is its default and takes no other with it.
  @Test func thePickersSortsSurviveARestart() {
    let store = Store(), settings = AppSettingsPort(store)
    #expect(settings.value.searchSheetPrefs == SearchSheetPrefs())
    var prefs = SearchSheetPrefs()
    prefs.peopleSort = .name
    prefs.peopleType = .pets
    settings.change { $0.searchSheetPrefs = prefs }
    #expect(AppSettingsPort(store).value.searchSheetPrefs == prefs)
    let damaged = AppSettingsPort(Store(#"{"searchPeopleSort":"weird","searchPlacesSort":"name"}"#)).value.searchSheetPrefs
    #expect(damaged.peopleSort == .count && damaged.placesSort == .name && damaged.peopleType == .all)
  }

  @Test func whatCannotBeReadIsTheDefaultAndTakesNothingWithIt() {
    let kept = AppSettingsPort(Store(#"{"theme":"sepia","accent":"pink","haptics":"no","libraryView":"theirs","density":2}"#)).value
    #expect(kept.theme == .system && kept.accent == .pink && kept.haptics && kept.libraryView == .both && kept.density == 2)
    #expect(AppSettingsPort(Store("{")).value == AppSettings())
    #expect(AppSettingsPort(Store()).value == AppSettings())
  }

  /// Apple Maps for who never chose, and where a later version wrote an app this one does not know.
  @Test func placesOpenInAppleMapsUntilChosenOtherwise() {
    #expect(AppSettingsPort(Store(#"{"theme":"dark"}"#)).value.mapsApp == .apple)
    #expect(AppSettingsPort(Store(#"{"mapsApp":"google"}"#)).value.mapsApp == .google)
    let later = AppSettingsPort(Store(#"{"mapsApp":"another","theme":"dark"}"#)).value
    #expect(later.mapsApp == .apple && later.theme == .dark)
  }

  /// Albums and spaces open at their top unless asked to remember where they were, also for settings
  /// saved before there was a choice; once chosen, it is kept.
  @Test func albumsAndSpacesOpenAtTheirTopUntilAskedToRemember() throws {
    #expect(!AppSettings().rememberPlaces)
    #expect(!AppSettingsPort(Store(#"{"dayHeadings":true}"#)).value.rememberPlaces)
    var on = AppSettings()
    on.rememberPlaces = true
    let text = String(decoding: try JSONEncoder().encode(on), as: UTF8.self)
    #expect(AppSettingsPort(Store(text)).value.rememberPlaces)
  }

  /// Settings saved before there was a choice show memories on the timeline, as a new install does.
  @Test func memoriesShowOnTheTimelineUntilHidden() {
    #expect(AppSettings().memoryLane)
    #expect(AppSettingsPort(Store(#"{"dayHeadings":true}"#)).value.memoryLane)
  }

  /// Flutter's defaults for 29's settings, and each damaged one falls back alone.
  @Test func theSettingsOf29StartAsFluttersAndADamagedOneIsItsDefault() {
    let standard = AppSettings()
    #expect(!standard.loadOriginal && !standard.tapToNavigate && standard.autoplay && standard.loopVideos)
    #expect(!standard.originalVideo && standard.dataSaver && !standard.videosStartMuted && !standard.troubleshooting)
    #expect(standard.whatsNewSeen == nil)
    let kept = AppSettingsPort(Store(
      #"{"autoplay":"yes","loopVideos":false,"troubleshooting":1,"tapToNavigate":true,"whatsNewSeen":5,"videosStartMuted":null}"#
    )).value
    #expect(kept.autoplay && !kept.loopVideos && !kept.troubleshooting && kept.tapToNavigate)
    #expect(kept.whatsNewSeen == nil && !kept.videosStartMuted)
  }

  /// Live Text starts on, and what cannot be read of it is on; what was turned off stays off.
  @Test func liveTextStartsOnAndStaysAsChosen() {
    #expect(AppSettings().liveText && ViewerSettings().liveText)
    #expect(AppSettingsPort(Store(#"{"liveText":"no"}"#)).value.liveText)
    #expect(!AppSettingsPort(Store(#"{"liveText":false}"#)).value.liveText)
    let store = Store(), settings = AppSettingsPort(store)
    settings.change { $0.liveText = false }
    #expect(!AppSettingsPort(store).value.liveText && !AppSettingsPort(store).value.viewer.liveText)
  }

  /// HDR at full brightness is chosen, never assumed: settings saved before it, and what cannot be read of it, are off.
  @Test func fullHDRIsOffUntilChosen() {
    #expect(!AppSettings().viewsHDR && !ViewerSettings().hdr)
    #expect(!AppSettingsPort(Store(#"{"liveText":true}"#)).value.viewsHDR)
    #expect(!AppSettingsPort(Store(#"{"viewsHDR":"yes"}"#)).value.viewsHDR)
    let store = Store(), settings = AppSettingsPort(store)
    settings.change { $0.viewsHDR = true }
    #expect(AppSettingsPort(store).value.viewsHDR && AppSettingsPort(store).value.viewer.hdr)
  }

  @Test func theViewerReadsEveryOneOfItsSettings() {
    var settings = AppSettings()
    settings.loadOriginal = true
    settings.tapToNavigate = true
    settings.autoplay = false
    settings.loopVideos = false
    settings.originalVideo = true
    settings.dataSaver = false
    settings.preferRemote = true
    settings.videosStartMuted = true
    settings.liveText = false
    settings.viewsHDR = true
    let viewer = settings.viewer
    #expect(viewer.loadOriginal && viewer.tapToNavigate && !viewer.autoplay && !viewer.loop && viewer.originalVideo)
    #expect(!viewer.dataSaver && viewer.preferRemote && viewer.startsMuted && !viewer.liveText && viewer.hdr)
    // Nothing of the viewer's is left at its default by the mapping.
    for (a, b) in zip(Mirror(reflecting: viewer).children, Mirror(reflecting: ViewerSettings()).children) {
      #expect("\(a.value)" != "\(b.value)", "\(a.label ?? "")")
    }
    #expect(AppSettings().viewer == ViewerSettings())
  }

  /// The slideshow: Flutter's defaults, each damaged one its default alone, and seconds only those the slider offers.
  @Test func theSlideshowStartsAsFluttersAndKeepsToItsSteps() {
    let standard = AppSettings().slideshow
    #expect(standard.repeats && standard.seconds == 5 && standard.look == .blurred && standard.direction == .forward)
    let kept = AppSettingsPort(Store(
      #"{"slideshowRepeat":false,"slideshowSeconds":"ten","slideshowLook":"sepia","slideshowDirection":"backward"}"#
    )).value.slideshow
    #expect(!kept.repeats && kept.seconds == 5 && kept.look == .blurred && kept.direction == .backward)
    for (written, read) in [(0, 5), (-40, 5), (7, 5), (8, 10), (29, 30), (300, 30), (15, 15)] {
      let kept = AppSettingsPort(Store("{\"slideshowSeconds\":\(written)}")).value
      // Read in, and read out: what the settings screen shows is one of its steps too.
      #expect(kept.slideshowSeconds == read && kept.slideshow.seconds == read, "\(written)")
    }
    var settings = AppSettings()
    settings.slideshowRepeat = false
    settings.slideshowSeconds = 25
    settings.slideshowLook = .contain
    settings.slideshowDirection = .shuffle
    // Nothing of the slideshow's is left at its default by the mapping.
    for (a, b) in zip(Mirror(reflecting: settings.slideshow).children, Mirror(reflecting: SlideshowSettings()).children) {
      #expect("\(a.value)" != "\(b.value)", "\(a.label ?? "")")
    }
  }

  @Test func whatChangesNothingWritesNothing() {
    let store = Store(), settings = AppSettingsPort(store)
    settings.change { $0.haptics = true }
    #expect(store.read() == nil)
  }

  @Test func ofManyChangesAtOnceTheLastMadeIsTheLastWritten() async {
    let store = Store(), settings = AppSettingsPort(store)
    await withTaskGroup(of: Void.self) { group in
      for i in 0..<200 { group.addTask { settings.change { $0.density = i } } }
    }
    #expect(AppSettingsPort(store).value == settings.value)
  }
}

struct EmptyTimelineTests {
  private func status(running: Bool = false, completed: Bool = false) -> SyncStatus {
    var status = SyncStatus()
    status.isRunning = running
    status.completedAt = completed ? 1 : nil
    return status
  }

  private func why(
    _ status: SyncStatus?, _ view: LibraryView = .both, reachable: Bool = true, access: PhotoAccess = .full
  ) -> EmptyTimeline { EmptyTimeline(.main(view), status, reachable: reachable, access: access) }

  @Test func nothingIsCalledEmptyWhileItMayOnlyNotHaveArrived() {
    #expect(why(status(running: true)) == .arriving)
    #expect(why(status(running: true, completed: true)) == .arriving)
    #expect(why(status()) == .arriving)
    #expect(why(status(), reachable: false) == .unreachable)
    #expect(why(status(completed: true)) == .nothingHere)
    #expect(why(status(completed: true), reachable: false) == .nothingHere)
    #expect(why(nil) == .nothingHere)
  }

  @Test func aNarrowedViewCountsBeforeARunningSync() {
    #expect(why(status(running: true), .personal) == .nothingInView)
    #expect(why(status(completed: true), .spaces) == .nothingInView)
  }

  @Test func withoutAccessThePhotosOfThisDeviceMayBeMissing() {
    for access in [PhotoAccess.notAsked, .denied, .restricted] { #expect(why(status(completed: true), access: access) == .noAccess) }
    #expect(why(status(completed: true), access: .limited) == .nothingHere)
    #expect(why(status(running: true), access: .denied) == .arriving)
    #expect(EmptyTimeline(.deviceAlbum("x"), status(), reachable: true, access: .denied) == .noAccess)
    #expect(EmptyTimeline(.deviceAlbum("x"), status(running: true), reachable: true, access: .full) == .nothingHere)
  }
}
