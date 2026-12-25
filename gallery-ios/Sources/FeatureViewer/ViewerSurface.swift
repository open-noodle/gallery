#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import Observation
import UIKit
import UIMotion
import UITimeline

/// What the viewer is over: the list it pages through, and where its photos stand on screen, if they do.
@MainActor public protocol ViewerSurface: AnyObject {
  var index: TimelineIndex { get }
  var thumbs: Thumbs { get }
  /// Where a photo's tile is in the window now. Nil when it is on no screen, or there are no tiles.
  func rect(_ key: RowKey) -> CGRect?
  /// Radius of a tile.
  var corner: CGFloat { get }
  /// Brings a photo's tile on screen.
  func reveal(_ key: RowKey)
  /// The photo that is out of its tile.
  func veil(_ key: RowKey?)
  /// While something flies, nothing is decoded behind it.
  func hold(_ on: Bool)
  /// The viewer closed on this photo: the focus of VoiceOver goes back to it.
  func returned(to key: RowKey)
  /// Called when the list changed.
  var onChange: () -> Void { get set }
}

/// A timeline's list.
@MainActor public final class TimelineSurface: ViewerSurface {
  private let model: TimelineModel
  public var onChange: () -> Void = {}

  public init(_ model: TimelineModel) {
    self.model = model
    watch()
  }

  private func watch() {
    withObservationTracking {
      _ = model.index
    } onChange: { [weak self] in
      DispatchQueue.main.async {
        MainActor.assumeIsolated {
          guard let self else { return }
          self.watch()
          self.onChange()
        }
      }
    }
  }

  public var index: TimelineIndex { model.index }
  public var thumbs: Thumbs { model.thumbs }
  public func rect(_ key: RowKey) -> CGRect? { model.mode == .all ? model.view?.rect(key) : nil }
  public var corner: CGFloat { model.view?.corner ?? 8 }
  public func reveal(_ key: RowKey) { if model.mode == .all { model.view?.reveal(key) } }
  public func veil(_ key: RowKey?) { model.view?.open = key }
  public func hold(_ on: Bool) { model.view?.hold = on }
  public func returned(to key: RowKey) { model.view?.focusAccessibility(on: key) }
}

/// A list without tiles: a widget, a link, a notification.
@MainActor public final class LooseSurface: ViewerSurface {
  public let index: TimelineIndex
  public let thumbs: Thumbs
  public var onChange: () -> Void = {}

  public init(_ index: TimelineIndex, _ thumbs: Thumbs) {
    self.index = index
    self.thumbs = thumbs
  }

  public func rect(_ key: RowKey) -> CGRect? { nil }
  public var corner: CGFloat { 0 }
  public func reveal(_ key: RowKey) {}
  public func veil(_ key: RowKey?) {}
  public func hold(_ on: Bool) {}
  public func returned(to key: RowKey) {}
}

/// Rows that were read, for what has to be known in the frame it is asked.
@MainActor public final class ViewerRows {
  private let library: any ViewerLibrary
  private var kept: [RowKey: ViewerRow] = [:]
  private var order: [RowKey] = []

  public init(_ library: any ViewerLibrary) { self.library = library }

  public func peek(_ key: RowKey) -> ViewerRow? { kept[key] }

  public func keep(_ row: ViewerRow) {
    let key = row.ref.row
    if kept.updateValue(row, forKey: key) == nil { order.append(key) }
    if order.count > 600 {
      for k in order.prefix(200) { kept[k] = nil }
      order.removeFirst(200)
    }
  }

  public func load(_ key: RowKey) async -> ViewerRow? {
    if let row = kept[key] { return row }
    guard let row = (try? await library.row(key)) ?? nil else { return nil }
    keep(row)
    return row
  }

  /// Until the caller's task ends. A photo that is not there for a moment keeps what it had.
  func follow(_ key: RowKey, _ change: (ViewerRow) -> Void) async {
    do {
      for try await row in library.rows(key) {
        if Task.isCancelled { return }
        guard let row else { continue }
        keep(row)
        change(row)
      }
    } catch {}
  }
}

/// Everything the viewer asks for. The app makes one.
@MainActor public final class ViewerServices {
  public let library: any ViewerLibrary
  public let rows: ViewerRows
  public let pictures: any ViewerPictures
  public let videos: any ViewerVideos
  public let strings: Strings
  public let words: DateText
  public var settings: () -> ViewerSettings = { ViewerSettings() }
  public var isOffline: () -> Bool = { false }
  /// Read-only mode: nothing can be done but looking.
  public var isReadOnly: () -> Bool = { false }
  /// Registered by the slices that do them.
  public var items: [ViewerItem] = []
  /// What decides what is offered, beyond the photo itself: whose it is, the album, where the viewer was opened from.
  public var context: (ViewerRow?, TileFlags) -> ViewerActionContext = { row, tile in ViewerServices.plain(row, tile) }
  /// The photos of a stack. An album may want only its own.
  public var stack: (ViewerRow) async -> [ViewerRow]
  /// The photo library's Live Photo, a `PHLivePhoto`, in a box of so many pixels.
  public var livePhoto: ((ViewerRow, CGSize) async -> LivePhotoBox?)?
  /// More sections of the details. One with the id of the viewer's own ("description") takes its place.
  public var details: [ViewerDetailsSection] = []
  /// The pencil beside the date; nil where nothing is offered.
  public var editDate: (@MainActor (ViewerRow, PhotoDetails?) -> ViewerDetailsButton?)?
  /// Told when the details show a photo, so that what only the server knows is read then.
  public var detailsShown: (@MainActor (ViewerRow) -> Void)?
  /// Told when the details are about to go, or another photo's come: what is being written in them is saved now.
  public var detailsLeft: (@MainActor () -> Void)?
  /// Laid over a photo and zoomed with it, such as the text the server read in it.
  public var overlay: (@MainActor (ViewerRow) -> UIView?)?
  /// Draws the photo in its place while the user asks for it, above what is laid over it, zoomed with it.
  public var scene: (@MainActor (ViewerRow) -> UIView?)?
  /// Whether the details' switch asks for the text in the photo to be shown. Where Live Text owns the photo it marks
  /// its lines instead.
  public var showsServerText: (@MainActor () -> Bool)?
  /// Apple's text recognition; nil where the device has none.
  public var liveText: (any LiveTextReader)? = LiveTextLayer.reader()
  /// The photo on screen, whenever the bars are set for it: casting follows it.
  public var shown: (@MainActor (ViewerRow?) -> Void)?
  /// Videos play elsewhere, on a receiver, and not here.
  public var playsElsewhere: () -> Bool = { false }
  public var clock: any ViewerClock = SystemClock()
  public var player: () -> any ViewerPlayer = { SystemPlayer() }
  public var surroundings: any PlaybackSurroundings = SystemSurroundings()
  /// Of every video, until the app ends.
  var sound = ViewerSound.automatic

  public init(
    library: any ViewerLibrary, pictures: any ViewerPictures, videos: any ViewerVideos, strings: Strings, words: DateText
  ) {
    self.library = library
    rows = ViewerRows(library)
    self.pictures = pictures
    self.videos = videos
    self.strings = strings
    self.words = words
    stack = { row in
      guard let id = row.stack else { return [] }
      return (try? await library.stack(id)) ?? []
    }
  }

  /// Without an account or an album, such as before those slices.
  public static func plain(_ row: ViewerRow?, _ tile: TileFlags) -> ViewerActionContext {
    let remote = row.map { $0.ref.remote != nil } ?? tile.contains(.onServer)
    let device = row.map { $0.ref.device != nil } ?? tile.contains(.onDevice)
    var c = ViewerActionContext(remote ? (device ? .remoteWithDeviceCopy : .remoteOnly) : .deviceOnly)
    c.isArchived = row?.visibility == .archive
    c.isInLockedView = row?.visibility == .locked
    c.isStacked = row?.stack != nil
    return c
  }
}

/// What tiles need to be opened without waiting: a small whole picture and the row of everything on screen, read while the grid
/// rests. Flights decode nothing.
@MainActor public final class ViewerReadiness {
  private let surface: any ViewerSurface
  private let rows: ViewerRows
  private var task: Task<Void, Never>?
  /// Of more tiles on screen than this, those nearest the middle.
  static let most = 80

  public init(_ surface: any ViewerSurface, _ rows: ViewerRows) {
    self.surface = surface
    self.rows = rows
  }

  public func prepare(_ keys: [RowKey]) {
    task?.cancel()
    let mid = keys.count / 2
    let keys = keys.indices.sorted { abs($0 - mid) < abs($1 - mid) }.prefix(Self.most).map { keys[$0] }
    let covers = surface.thumbs.covers, rows = rows
    task = Task {
      for key in keys {
        if Task.isCancelled { return }
        _ = await rows.load(key)
        if covers.peek(key, .small) == nil { _ = await covers.load(key, .small) }
      }
    }
  }
}

extension UIColor {
  /// The color of a photo, dark enough to be behind it.
  static func backdrop(_ argb: UInt32) -> UIColor {
    func part(_ shift: UInt32) -> CGFloat { CGFloat((argb >> shift) & 255) / 255 }
    var h: CGFloat = 0, s: CGFloat = 0, v: CGFloat = 0, a: CGFloat = 0
    UIColor(red: part(16), green: part(8), blue: part(0), alpha: 1).getHue(&h, saturation: &s, brightness: &v, alpha: &a)
    return UIColor(hue: h, saturation: s * 0.8, brightness: v * 0.28, alpha: 1)
  }
}
#endif
