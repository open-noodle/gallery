import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIEditing

/// One collage on screen: the maker, its pictures, and saving it.
@MainActor @Observable
public final class CollageModel {
  public enum Saving: Hashable, Sendable {
    case none, busy, failed
    case done(CollageOutcome)
  }

  /// What is changed.
  public enum Tab: CaseIterable, Hashable, Sendable { case design, looks, markup }

  public private(set) var maker: CollageMaker
  public private(set) var tab = Tab.design
  /// What is drawn on the page. The marks are the page's: they stay where they are when a photo moves.
  public let drawing: MarkupTools
  private var lastSaving = Saving.none
  /// The page `lastSaving` is about.
  private var asked: Page?
  /// For the page.
  public private(set) var pictures: [RemoteId: CGImage] = [:]
  /// For the strip.
  public private(set) var small: [RemoteId: CGImage] = [:]
  @ObservationIgnored let ports: CreatePorts
  @ObservationIgnored private var loading: Set<RemoteId> = []
  @ObservationIgnored private let now: @Sendable () -> Date

  /// Nil with fewer photos than a collage has.
  public init?(_ ports: CreatePorts, _ start: CollageStart, now: @escaping @Sendable () -> Date = { Date() }) {
    guard let maker = CollageMaker(start.photos, count: start.count, title: start.title) else { return nil }
    self.ports = ports
    self.maker = maker
    self.now = now
    drawing = MarkupTools(hasMagnifier: false, kept: ports.markup, strings: ports.strings, feel: ports.feel)
    drawing.place = { [unowned self] in
      let height = Collage.pageWidth / self.maker.design.ratio
      return (Self.canvas(Collage.pageWidth, height), MarkupBox(x: 0, y: 0, width: Collage.pageWidth, height: height))
    }
  }

  public func change(_ change: (inout CollageMaker) -> Void) { change(&maker) }

  /// Drawing goes over the photos, so none stays selected under it.
  public func open(_ tab: Tab) {
    self.tab = tab
    if tab == .markup { maker.deselect() } else { drawing.draft.finishText() }
  }

  /// Everything that can be seen on the page.
  private struct Page: Equatable {
    let chosen: [RemoteId]
    let design: CollageMaker.Design
    let views: [Collage.View]
    let looks: [CollageMaker.LookChoice]
    let marks: [MarkupMark]
  }

  private var page: Page {
    Page(
      chosen: maker.chosen, design: maker.design, views: maker.chosen.map(maker.view), looks: maker.chosen.map(maker.look), marks: seenMarks)
  }

  /// A text without a word is a mark nobody can see.
  private var seenMarks: [MarkupMark] { drawing.draft.marks.filter { $0.text?.contains { !$0.isWhitespace } ?? true } }

  /// A changed page is another collage, which can be saved again. Selecting a frame changes nothing of it.
  public var saving: Saving {
    switch lastSaving {
    case .none, .busy: lastSaving
    case .failed, .done: asked == page ? lastSaving : .none
    }
  }

  /// The page as something to draw on.
  nonisolated static func canvas(_ width: Double, _ height: Double) -> MarkupCanvas { MarkupDrawing.canvas(MarkupView(width: width, height: height)) }

  /// The looks on the selected photo, or else on the first one that is here.
  public func lookPictures() async -> [Look?: CGImage] {
    let shown = maker.selected.map { [maker.chosen[$0]] } ?? maker.chosen
    guard let image = shown.lazy.compactMap({ self.pictures[$0] }).first else { return [:] }
    return await Self.lookPictures(of: image)
  }

  /// The middle of the photo, small.
  @concurrent private static func lookPictures(of image: CGImage) async -> [Look?: CGImage] {
    let edge = Double(min(image.width, image.height)), side = 192
    let middle = CGRect(x: (Double(image.width) - edge) / 2, y: (Double(image.height) - edge) / 2, width: edge, height: edge)
    guard let sample = PhotoCanvas.part(image, middle, width: side, height: side, .neutral) else { return [:] }
    var made: [Look?: CGImage] = [nil: sample]
    for look in Look.allCases {
      made[look] = PhotoCanvas.part(sample, CGRect(x: 0, y: 0, width: side, height: side), width: side, height: side, look.adjust(strength: 100))
    }
    return made
  }

  /// The pictures of the photos on the page that are not here yet. One that cannot be had is a gray place until it is asked for again.
  public func load() async {
    let wanted = maker.photos.filter { maker.chosen.contains($0.id) && pictures[$0.id] == nil && loading.insert($0.id).inserted }
    let picture = ports.picture
    await withTaskGroup(of: (RemoteId, CGImage?).self) { group in
      for photo in wanted { group.addTask { (photo.id, try? await picture(photo, .page)) } }
      for await (id, image) in group {
        loading.remove(id)
        if let image { pictures[id] = image }
      }
    }
  }

  public func loadSmall(_ photo: CreatePhoto) async {
    if small[photo.id] == nil, let image = try? await ports.picture(photo, .small) { small[photo.id] = image }
  }

  /// `yyyy-MM-dd-HHmmss` in the calendar photos have, whatever the device's is.
  static func fileName(_ date: Date, in zone: TimeZone = .current) -> String {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = zone
    let part = calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: date)
    func two(_ number: Int?) -> String { String(format: "%02d", locale: Locale(identifier: "en_US_POSIX"), number ?? 0) }
    let year = String(format: "%04d", locale: Locale(identifier: "en_US_POSIX"), part.year ?? 0)
    return "collage-\(year)-\(two(part.month))-\(two(part.day))-\(two(part.hour))\(two(part.minute))\(two(part.second)).jpg"
  }

  public func save() async {
    guard lastSaving != .busy else { return }
    drawing.draft.finishText()
    lastSaving = .busy
    // What is changed meanwhile is not saved yet.
    asked = page
    let picture = ports.picture
    do {
      let data = try await CollageDrawing.jpeg(maker, seenMarks) { photo, side in
        // A large picture that cannot be had is no reason to lose the collage.
        do { return try await picture(photo, .saved(side: side)) } catch is CancellationError { throw CancellationError() } catch {
          return try await picture(photo, .page)
        }
      }
      lastSaving = .done(try await ports.save(data, Self.fileName(now())))
    } catch {
      // That is said, also when the page was changed meanwhile.
      asked = page
      lastSaving = .failed
    }
  }
}
