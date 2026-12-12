import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import UITimeline

/// What the slideshow needs, made by the app for one account: rows, and pictures and videos through the viewer's own
/// loaders, so that nothing is fetched or kept twice and nothing is written to the photo library.
@MainActor public final class SlideshowServices {
  public let rows: @MainActor (RowKey) async -> ViewerRow?
  public let pictures: any ViewerPictures
  public let videos: any ViewerVideos
  public let settingsPort: AppSettingsPort
  public let strings: Strings
  public let words: DateText
  /// Each slide on screen: a receiver that is cast to shows it too.
  public var shown: @MainActor (ViewerRow) -> Void = { _ in }
  /// Told when the slideshow is gone.
  public var ended: @MainActor () -> Void = {}

  public init(
    rows: @escaping @MainActor (RowKey) async -> ViewerRow?, pictures: any ViewerPictures, videos: any ViewerVideos,
    settings: AppSettingsPort, strings: Strings, words: DateText
  ) {
    self.rows = rows
    self.pictures = pictures
    self.videos = videos
    settingsPort = settings
    self.strings = strings
    self.words = words
  }

  public var settings: SlideshowSettings { settingsPort.value.slideshow }
  var startsMuted: Bool { settingsPort.value.videosStartMuted }
}
