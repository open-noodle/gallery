import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// Where a saved creation went.
public enum CreationOutcome: Hashable, Sendable {
  case uploaded(RemoteId)
  /// It is safe on this device and goes up once the server can be had.
  case waiting
}

/// What the creations need of the app.
@MainActor
public struct CreationPorts {
  public let server: any CreationServer
  public let picture: @Sendable (Creation.Photo, CreatePictureSize) async throws -> CGImage
  /// A JPEG file of the user's from now on, with its name.
  public let save: @Sendable (Data, String) async throws -> CreationOutcome
  /// The original stays on top, so the timeline does not change. A stack it is already in is kept whole.
  public let stack: @Sendable (_ original: RemoteId, _ copy: RemoteId) async throws -> Void

  public init(
    server: any CreationServer, picture: @escaping @Sendable (Creation.Photo, CreatePictureSize) async throws -> CGImage,
    save: @escaping @Sendable (Data, String) async throws -> CreationOutcome,
    stack: @escaping @Sendable (_ original: RemoteId, _ copy: RemoteId) async throws -> Void
  ) {
    self.server = server
    self.picture = picture
    self.save = save
    self.stack = stack
  }

  func drawing(_ picture: Creation.Picture) async throws -> (CreationDrawing, [CGImage]) {
    let load = self.picture
    let images = try await withThrowingTaskGroup(of: (Int, CGImage).self) { group in
      for (index, photo) in picture.photos.enumerated() { group.addTask { (index, try await load(photo, .page)) } }
      var images: [Int: CGImage] = [:]
      for try await (index, image) in group { images[index] = image }
      return images.sorted { $0.key < $1.key }.map(\.value)
    }
    guard let drawing = CreationDrawing(picture, sizes: images.map { Collage.Size(Double($0.width), Double($0.height)) })
    else { throw CollageDrawing.NoPicture() }
    return (drawing, images)
  }

  /// As it is seen on a card, or as the preview of a rule.
  func image(_ picture: Creation.Picture, width: Double) async throws -> CGImage {
    let (drawing, images) = try await drawing(picture)
    return try await drawing.image(width: width) { index, _ in images[index] }
  }

  /// In full size. A large picture that cannot be had is no reason to lose the creation.
  func jpeg(_ picture: Creation.Picture) async throws -> Data {
    let (drawing, images) = try await drawing(picture), load = self.picture
    return try await drawing.jpeg { index, side in
      do { return try await load(picture.photos[index], .saved(side: side)) } catch is CancellationError { throw CancellationError() } catch {
        return images[index]
      }
    }
  }
}

/// The suggestions on screen. One that was answered stays with what became of it until the page is left.
@MainActor @Observable
public final class CreationsModel {
  public enum State: Hashable, Sendable {
    case open, saving, failed
    case saved(CreationOutcome, isStacked: Bool)
    /// Not for them. The rule behind it can be turned off.
    case dismissed
  }

  public struct Item: Hashable, Sendable, Identifiable {
    public let creation: Creation
    public fileprivate(set) var state = State.open
    public var id: RemoteId { creation.id }
  }

  public private(set) var items: [Item] = []
  /// The server answered once.
  public private(set) var isLoaded = false
  public private(set) var problem: StringKey?
  /// Each creation as it was drawn.
  public private(set) var images: [RemoteId: CGImage] = [:]
  @ObservationIgnored let ports: CreationPorts
  @ObservationIgnored private let now: @Sendable () -> Date
  @ObservationIgnored private var seen: Set<RemoteId> = []

  public init(_ ports: CreationPorts, now: @escaping @Sendable () -> Date = { Date() }) {
    self.ports = ports
    self.now = now
  }

  /// What is new is added below what is there.
  public func load() async {
    do {
      let creations = try await ports.server.creations()
      items += creations.filter { seen.insert($0.id).inserted }.map { Item(creation: $0) }
      (isLoaded, problem) = (true, nil)
    } catch {
      problem = CreateModel.words(error)
    }
  }

  public func draw(_ creation: Creation, width: Double = 900) async {
    guard images[creation.id] == nil, let image = try? await ports.image(creation.picture, width: width) else { return }
    images[creation.id] = image
  }

  public func save(_ id: RemoteId) async {
    guard let creation = begin(id, as: .saving) else { return }
    do {
      let outcome = try await ports.save(try await ports.jpeg(creation.picture), CollageModel.fileName(now(), of: "creation"))
      set(id, .saved(outcome, isStacked: false))
      guard case let .uploaded(photo) = outcome else { return }
      // It is in their photos now, whatever happens to the rest.
      try? await ports.server.saved(id, as: photo)
      guard creation.picture.photos.count == 1, (try? await ports.stack(creation.picture.photos[0].id, photo)) != nil else { return }
      set(id, .saved(outcome, isStacked: true))
    } catch {
      set(id, .failed)
    }
  }

  public func dismiss(_ id: RemoteId) async {
    guard let creation = begin(id, as: .dismissed) else { return }
    do {
      try await ports.server.dismiss(id)
      if creation.rule == nil { remove(id) }
    } catch AppError.gone {
      remove(id)
    } catch {
      set(id, .failed)
    }
  }

  /// The answer to "do you want more like this?" is no.
  public func turnOff(_ id: RemoteId) async -> Bool {
    guard let rule = items.first(where: { $0.id == id })?.creation.rule else { return false }
    guard (try? await ports.server.turn(rule.id, on: false)) != nil else { return false }
    remove(id)
    return true
  }

  public func remove(_ id: RemoteId) { items.removeAll { $0.id == id } }

  /// Nil when it is being answered, or was.
  private func begin(_ id: RemoteId, as state: State) -> Creation? {
    guard let item = items.first(where: { $0.id == id }), item.state == .open || item.state == .failed else { return nil }
    set(id, state)
    return item.creation
  }

  private func set(_ id: RemoteId, _ state: State) {
    guard let at = items.firstIndex(where: { $0.id == id }) else { return }
    items[at].state = state
  }
}
