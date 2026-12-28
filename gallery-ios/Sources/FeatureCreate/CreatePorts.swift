import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings

/// How large a picture is wanted.
public enum CreatePictureSize: Hashable, Sendable {
  /// Among others in a strip.
  case small
  /// On the page while it is made.
  case page
  /// For the photo that is saved: at least this many pixels on the shorter side, if it has them.
  case saved(side: Int)
}

/// Where a collage went.
public enum CollageOutcome: Hashable, Sendable {
  case uploaded
  /// It is safe on this device and goes up once the server can be had.
  case waiting
}

/// What Create needs of the app.
@MainActor
public struct CreatePorts {
  public typealias PickWords = @Sendable (_ words: String, _ language: String) async -> String?
  public typealias Picture = @Sendable (CreatePhoto, CreatePictureSize) async throws -> CGImage

  public let describe: any DescribeServer
  public let memories: any Memories
  public let picture: Picture
  /// A JPEG file of the user's from now on, with its name.
  public let save: @Sendable (Data, String) async throws -> CollageOutcome
  public let strings: Strings
  /// The title a memory has elsewhere in the app.
  public let title: @MainActor (Memory) -> String
  /// The device's own language model, where there is one: which of these words, in this language, can be seen on a photo?
  public var pick: PickWords? = PhoneModel.pick
  /// The Photos tab, where photos are picked.
  public var openPhotos: @MainActor () -> Void = {}
  /// The suggestions. Nil where the server makes none.
  public var creations: CreationsModel?
  /// To play in the preview of a film. Nil when there is nothing to play now.
  public var video: @Sendable (CreatePhoto) async -> CreateVideo? = { _ in nil }
  /// Nil without films.
  public var films: FilmShelf?
  /// The film of this suggestion was sent.
  public var filmed: @MainActor (RemoteId) -> Void = { _ in }
  /// A film that is ready, in the viewer.
  public var openPhoto: @MainActor (RemoteId) -> Void = { _ in }

  public init(
    describe: any DescribeServer, memories: any Memories, picture: @escaping Picture,
    save: @escaping @Sendable (Data, String) async throws -> CollageOutcome, strings: Strings, title: @escaping @MainActor (Memory) -> String
  ) {
    self.describe = describe
    self.memories = memories
    self.picture = picture
    self.save = save
    self.strings = strings
    self.title = title
  }
}

/// What a collage starts from.
public struct CollageStart: Hashable, Sendable, Identifiable {
  public let id = UUID()
  public let photos: [CreatePhoto]
  public let title: String
  public let count: Int

  /// `count` photos start out on the page: all that fit, when somebody picked them.
  public init(_ photos: [CreatePhoto], title: String = "", count: Int = Collage.maxPhotos) {
    self.photos = photos
    self.title = title
    self.count = count
  }
}

extension CreatePhoto {
  /// Nil for videos, unless they are wanted too, and for what is not on the server.
  public init?(_ facts: PhotoFacts, orVideo: Bool = false) {
    guard facts.kind == .image || orVideo && facts.kind == .video, !facts.isLocked, let id = facts.ref.remote else { return nil }
    self.init(
      id: id, width: facts.width, height: facts.height, thumbHash: facts.thumbHash,
      seconds: facts.kind == .video ? Double(facts.milliseconds ?? 0) / 1_000 : nil)
  }
}
