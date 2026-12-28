import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// One collage on screen: the maker, its pictures, and saving it.
@MainActor @Observable
public final class CollageModel {
  public enum Saving: Hashable, Sendable {
    case none, busy, failed
    case done(CollageOutcome)
  }

  public private(set) var maker: CollageMaker
  public private(set) var saving = Saving.none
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
  }

  /// A changed page is another collage, which can be saved again. Selecting a frame changes nothing of it.
  public func change(_ change: (inout CollageMaker) -> Void) {
    var next = maker
    change(&next)
    let isSame = Self.looksSame(next, maker)
    maker = next
    if !isSame, saving != .busy { saving = .none }
  }

  private static func looksSame(_ a: CollageMaker, _ b: CollageMaker) -> Bool {
    a.chosen == b.chosen && a.design == b.design && a.chosen.allSatisfy { a.view(of: $0) == b.view(of: $0) }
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
  static func fileName(_ date: Date, of kind: String = "collage", ending: String = "jpg", in zone: TimeZone = .current) -> String {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = zone
    let part = calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: date)
    func two(_ number: Int?) -> String { String(format: "%02d", locale: Locale(identifier: "en_US_POSIX"), number ?? 0) }
    let year = String(format: "%04d", locale: Locale(identifier: "en_US_POSIX"), part.year ?? 0)
    return "\(kind)-\(year)-\(two(part.month))-\(two(part.day))-\(two(part.hour))\(two(part.minute))\(two(part.second)).\(ending)"
  }

  public func save() async {
    guard saving != .busy else { return }
    saving = .busy
    let wanted = maker, picture = ports.picture
    do {
      let data = try await CollageDrawing.jpeg(wanted) { photo, side in
        // A large picture that cannot be had is no reason to lose the collage.
        do { return try await picture(photo, .saved(side: side)) } catch is CancellationError { throw CancellationError() } catch {
          return try await picture(photo, .page)
        }
      }
      let outcome = try await ports.save(data, Self.fileName(now()))
      // What was changed meanwhile is not saved yet.
      saving = Self.looksSame(maker, wanted) ? .done(outcome) : .none
    } catch {
      saving = .failed
    }
  }
}
