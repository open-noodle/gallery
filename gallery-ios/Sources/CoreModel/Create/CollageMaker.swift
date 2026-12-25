import Foundation

/// A photo to make something of: its shape is known before its picture is. For a film it can be a video.
public struct CreatePhoto: Hashable, Sendable, Identifiable {
  public let id: RemoteId
  public var size: Collage.Size
  public var thumbHash: [UInt8]?
  /// How long a video is. Nil for a photo.
  public var seconds: Double?

  /// A server that does not say the size gives a square.
  public init(id: RemoteId, width: Int? = nil, height: Int? = nil, thumbHash: [UInt8]? = nil, seconds: Double? = nil) {
    self.id = id
    self.seconds = seconds
    if let width, let height, width > 0, height > 0 { size = Collage.Size(Double(width), Double(height)) } else { size = Collage.Size(1, 1) }
    self.thumbHash = thumbHash
  }
}

/// One collage while it is made: which photo is in which frame, and how the page looks. The web's is
/// `web/src/lib/gallery/create/collage-editor.svelte.ts`.
public struct CollageMaker: Hashable, Sendable {
  /// Photos to choose from in one collage.
  public static let maxCandidates = 24
  /// Photos on the page when nobody chose how many.
  public static let startCount = 4

  public struct Design: Hashable, Sendable {
    public var layout = Collage.Layout.grid1
    public var ratio = Collage.shapes[0].ratio
    public var gap = 14.0
    public var corners = 0.0
    public var background = Collage.backgrounds[0]
    public var title = ""

    public init() {}
    public var page: Collage.Page {
      Collage.Page(ratio: ratio, gap: gap, hasTitle: !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
    }
  }

  public let photos: [CreatePhoto]
  /// Ids in the order of the frames.
  public private(set) var chosen: [RemoteId] = []
  public private(set) var selected: Int?
  public var design = Design()
  private var views: [RemoteId: Collage.View] = [:]

  /// Nil with fewer photos than a collage has. `count` of them start out on the page; the others are there to choose from.
  public init?(_ photos: [CreatePhoto], count: Int = Collage.maxPhotos, title: String = "") {
    var seen: Set<RemoteId> = []
    self.photos = Array(photos.filter { seen.insert($0.id).inserted }.prefix(Self.maxCandidates))
    if self.photos.count < Collage.minPhotos { return nil }
    design.title = title
    let start = Array(self.photos.prefix(min(Collage.maxPhotos, max(Collage.minPhotos, count))))
    let found = Collage.suggest(start.map(\.size), page: design.page)
    design.layout = found.layout
    chosen = found.order.map { start[$0].id }
  }

  public var frames: [Collage.Frame] { Collage.frames(design.layout, count: chosen.count, page: design.page) }
  public var canAdd: Bool { chosen.count < Collage.maxPhotos }
  public var canRemove: Bool { chosen.count > Collage.minPhotos }

  public func view(of id: RemoteId) -> Collage.View { views[id] ?? .start }

  public mutating func setLayout(_ layout: Collage.Layout) {
    design.layout = layout
    arrange(chosen)
  }

  public mutating func select(_ index: Int) {
    selected = selected == index || !chosen.indices.contains(index) ? nil : index
  }

  /// A tap in the strip: puts the photo in the selected frame, or else adds it to the page or takes it off.
  public mutating func choose(_ id: RemoteId) {
    guard photos.contains(where: { $0.id == id }) else { return }
    let from = chosen.firstIndex(of: id)
    if let to = selected, from != to {
      if let from { chosen[from] = chosen[to] }
      chosen[to] = id
      selected = nil
    } else if let from {
      remove(at: from)
    } else if canAdd {
      arrange(chosen + [id])
    }
  }

  public mutating func remove(at index: Int) {
    guard canRemove, chosen.indices.contains(index) else { return }
    var rest = chosen
    rest.remove(at: index)
    arrange(rest)
  }

  /// The zoom stays with the photo, not with the frame.
  public mutating func zoom(at index: Int, to zoom: Double) {
    guard chosen.indices.contains(index) else { return }
    var view = view(of: chosen[index])
    view.zoom = min(Collage.maxZoom, max(1, zoom))
    views[chosen[index]] = view
  }

  /// Moves the photo inside its frame, by units of the page.
  public mutating func drag(at index: Int, by dx: Double, _ dy: Double) {
    guard chosen.indices.contains(index) else { return }
    let id = chosen[index]
    views[id] = Collage.drag(size(of: id), in: frames[index], view(of: id), by: dx, dy)
  }

  private func size(of id: RemoteId) -> Collage.Size { photos.first { $0.id == id }?.size ?? Collage.Size(1, 1) }

  private mutating func arrange(_ ids: [RemoteId]) {
    let frames = Collage.frames(design.layout, count: ids.count, page: design.page)
    chosen = Collage.arrange(ids.map(size), in: frames).order.map { ids[$0] }
    selected = nil
  }
}
