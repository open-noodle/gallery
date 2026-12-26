import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation
import SwiftUI

/// What the creations need of the app.
@MainActor
public struct CreationPorts {
  public let server: any CreationServer
  public let picture: @Sendable (Creation.Photo, CreatePictureSize) async throws -> CGImage
  /// A file of the user's from now on, with its name.
  public let save: @Sendable (Data, String) async throws -> CollageOutcome
  /// The original stays on top, so the timeline does not change. A stack it is already in is kept whole.
  public let stack: @Sendable (_ original: RemoteId, _ copy: RemoteId) async throws -> Void
  public let saved: SavedCreations
  public let strings: Strings
  /// The user's own people and pets, for a rule about one of them.
  public var people: @Sendable () async throws -> [Person] = { [] }
  /// A face of this many points across.
  public var face: @MainActor (Person, Double) -> AnyView = { _, _ in AnyView(EmptyView()) }
  /// A photo in the viewer.
  public var open: @MainActor (RemoteId) -> Void = { _ in }
  /// A word above the bar.
  public var say: @MainActor (String) -> Void = { _ in }
  /// What the film maker needs. Nil without films.
  public var create: @MainActor () -> CreatePorts? = { nil }
  /// Without memories nothing is suggested.
  public var hasMemories: @MainActor () -> Bool = { true }

  public init(
    server: any CreationServer, picture: @escaping @Sendable (Creation.Photo, CreatePictureSize) async throws -> CGImage,
    save: @escaping @Sendable (Data, String) async throws -> CollageOutcome,
    stack: @escaping @Sendable (_ original: RemoteId, _ copy: RemoteId) async throws -> Void, saved: SavedCreations, strings: Strings
  ) {
    self.server = server
    self.picture = picture
    self.save = save
    self.stack = stack
    self.saved = saved
    self.strings = strings
  }

  func drawing(_ picture: Creation.Picture) async throws -> (CreationDrawing, [CGImage]) {
    let load = self.picture
    let images = try await withThrowingTaskGroup(of: (Int, CGImage).self) { group in
      for (index, photo) in picture.drawn.enumerated() { group.addTask { (index, try await load(photo, .page)) } }
      var images: [Int: CGImage] = [:]
      for try await (index, image) in group { images[index] = image }
      return images.sorted { $0.key < $1.key }.map(\.value)
    }
    guard let drawing = CreationDrawing(picture, sizes: images.map { Collage.Size(Double($0.width), Double($0.height)) })
    else { throw CollageDrawing.NoPicture() }
    return (drawing, images)
  }

  /// As it is seen on a card, or as the preview of a rule.
  func image(_ picture: Creation.Picture, width: Double) async throws -> DrawnCreation {
    let (drawing, images) = try await drawing(picture)
    if picture.make == .flipbook { return DrawnCreation(frames: try await drawing.frames { index, _ in images[index] }) }
    return DrawnCreation(frames: [try await drawing.image(width: width) { index, _ in images[index] }])
  }

  /// In full size, with the ending of its name. A large picture that cannot be had is no reason to lose the creation.
  func file(_ picture: Creation.Picture) async throws -> (data: Data, ending: String) {
    let (drawing, images) = try await drawing(picture), load = self.picture
    // The pictures of a page have more pixels than a flipbook needs.
    if picture.make == .flipbook { return (try await CreationDrawing.gif(try await drawing.frames { index, _ in images[index] }), "gif") }
    let data = try await drawing.jpeg { index, side in
      do { return try await load(picture.photos[index], .saved(side: side)) } catch is CancellationError { throw CancellationError() } catch {
        return images[index]
      }
    }
    return (data, "jpg")
  }
}

/// A creation as it is seen: one picture, or those of a flipbook.
public struct DrawnCreation: Equatable, Sendable {
  public let frames: [CGImage]
  public var first: CGImage { frames[0] }
}

/// The suggestions on screen. One that was answered stays with what became of it until the page is left.
@MainActor @Observable
public final class CreationsModel {
  public enum State: Hashable, Sendable {
    case open, saving, failed
    /// As this photo. Nil while its file is on this device only.
    case saved(RemoteId?, isStacked: Bool)
    /// The server makes its film.
    case filmed
    /// Not for them. The rule behind it can be turned off.
    case dismissed
  }

  public struct Item: Hashable, Sendable, Identifiable {
    public let creation: Creation
    public fileprivate(set) var state = State.open
    public var id: RemoteId { creation.id }

    var isUnanswered: Bool {
      switch state {
      case .open, .saving, .failed: true
      case .saved, .filmed, .dismissed: false
      }
    }
    fileprivate var isAnsweredOrBeing: Bool { !isUnanswered || state == .saving }
  }

  public private(set) var items: [Item] = []
  /// The server answered once.
  public private(set) var isLoaded = false
  public private(set) var problem: StringKey?
  /// Each creation as it was drawn.
  public private(set) var images: [RemoteId: DrawnCreation] = [:]
  @ObservationIgnored let ports: CreationPorts
  @ObservationIgnored private let now: @Sendable () -> Date
  @ObservationIgnored private var seen: Set<RemoteId> = []

  public init(_ ports: CreationPorts, now: @escaping @Sendable () -> Date = { Date() }) {
    self.ports = ports
    self.now = now
  }

  /// For a row of cards: what can still be answered, once it is drawn.
  public struct Suggestion: Equatable, Sendable, Identifiable {
    public let id: RemoteId
    public let title: String
    /// Why it is there.
    public let reason: String
    /// Of a flipbook the first: a row of cards that all move is hard to look at.
    public let image: CGImage
  }

  public var suggestions: [Suggestion] {
    let words = CreationWords(ports.strings)
    return items.compactMap { item in
      guard item.isUnanswered, let image = images[item.id] else { return nil }
      return Suggestion(id: item.id, title: words.title(item.creation.picture), reason: words.reason(item.creation), image: image.first)
    }
  }

  /// What is new is added below what is there; what the server no longer suggests goes, unless it was answered here.
  public func load() async {
    await ports.saved.settle(ports, now: now())
    do {
      let creations = try await ports.server.creations(), waiting = ports.saved.ids
      let ids = Set(creations.map(\.id))
      for gone in items where !gone.isAnsweredOrBeing && !ids.contains(gone.id) {
        remove(gone.id)
        seen.remove(gone.id)
      }
      items += creations.filter { !waiting.contains($0.id) && seen.insert($0.id).inserted }.map { Item(creation: $0) }
      (isLoaded, problem) = (true, nil)
    } catch {
      problem = CreateModel.words(error)
    }
  }

  /// All that is there, one after the other: each needs up to six photos.
  public func drawAll() async {
    for item in items where !Task.isCancelled { await draw(item.creation) }
  }

  public func draw(_ creation: Creation, width: Double = 900) async {
    guard images[creation.id] == nil, let image = try? await ports.image(creation.picture, width: width) else { return }
    images[creation.id] = image
  }

  /// The film maker, where everything can still be changed. The suggestion is answered once the film is sent. Nil when it is no film.
  public func film(_ creation: Creation) -> FilmStart? {
    guard creation.picture.make == .film else { return nil }
    return FilmStart(creation.picture.photos.map(\.forFilm), title: creation.picture.place ?? "", suggestion: creation.id)
  }

  /// Its film was sent. One that was answered elsewhere meanwhile needs no answer.
  public func filmed(_ id: RemoteId) async {
    guard begin(id, as: .filmed) != nil else { return }
    try? await ports.server.saved(id, as: nil)
  }

  public func save(_ id: RemoteId) async {
    guard items.first(where: { $0.id == id })?.creation.picture.make != .film, let creation = begin(id, as: .saving) else { return }
    do {
      let (file, ending) = try await ports.file(creation.picture), entry = SavedCreations.Entry(creation, file, at: now())
      let outcome = try await ports.save(file, CollageModel.fileName(now(), of: "creation", ending: ending))
      // It is theirs now, whatever happens to the rest.
      ports.saved.add(entry)
      set(id, .saved(nil, isStacked: false))
      guard outcome == .uploaded, let settled = try? await ports.saved.settle(entry, ports) else { return }
      set(id, .saved(settled.photo, isStacked: settled.isStacked))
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

  /// What is saved, or was not for them, has been seen.
  public func clearAnswered() {
    for item in items where !item.isUnanswered { remove(item.id) }
  }

  public func remove(_ id: RemoteId) {
    items.removeAll { $0.id == id }
    images[id] = nil
  }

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
