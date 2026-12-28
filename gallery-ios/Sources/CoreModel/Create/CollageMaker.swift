import Foundation

/// A photo to make something of: its shape is known before its picture is.
public struct CreatePhoto: Hashable, Sendable, Identifiable {
  public let id: RemoteId
  public var size: Collage.Size
  public var thumbHash: [UInt8]?

  /// A server that does not say the size gives a square.
  public init(id: RemoteId, width: Int? = nil, height: Int? = nil, thumbHash: [UInt8]? = nil) {
    self.id = id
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

  /// `plain` is the font of the app. The others are the device's.
  public enum TitleFont: String, CaseIterable, Sendable { case plain, serif, hand, typed }

  public struct Design: Hashable, Sendable {
    public var layout = Collage.Layout.grid1
    public var ratio = Collage.shapes[0].ratio
    public var gap = 14.0
    public var corners = 0.0
    public var background = Collage.backgrounds[0]
    public var title = ""
    public var titlePlace = Collage.TitlePlace.below
    /// The middle of a title that is anywhere, in parts of the page.
    public var titleAt = Collage.Point(x: 0.5, y: 0.82)
    public var titleSize = Collage.titleStart
    public var titleFont = TitleFont.plain
    /// Whatever can be read there when there is none.
    public var titleColor: UInt32?
    public var cuts: Collage.Cuts = [:]

    public init() {}
    public var hasTitle: Bool { !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    public var page: Collage.Page {
      Collage.Page(ratio: ratio, gap: gap, hasTitle: hasTitle, titlePlace: titlePlace, titleSize: titleSize, cuts: cuts)
    }
  }

  /// A one-tap look of the photo editor, and how strong it is.
  public struct LookChoice: Hashable, Sendable {
    /// Nil is the photo as it was taken.
    public let look: Look?
    /// In percent.
    public let strength: Double
    public static let none = LookChoice(nil)

    public init(_ look: Look?, strength: Double = 100) {
      self.look = look
      self.strength = look == nil ? 100 : strength
    }

    public var adjust: ImageAdjust { look?.adjust(strength: strength) ?? .neutral }
  }

  public let photos: [CreatePhoto]
  /// Ids in the order of the frames.
  public private(set) var chosen: [RemoteId] = []
  public private(set) var selected: Int?
  /// Of every photo that has none of its own.
  private var sharedLook = LookChoice.none
  /// Also of the ones that are to stay as they were taken.
  private var ownLooks: [RemoteId: LookChoice] = [:]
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
  public var lines: [Collage.Line] { Collage.lines(design.layout, count: chosen.count, page: design.page) }
  public var canAdd: Bool { chosen.count < Collage.maxPhotos }
  public var canRemove: Bool { chosen.count > Collage.minPhotos }

  public func view(of id: RemoteId) -> Collage.View { views[id] ?? .start }

  public mutating func setLayout(_ layout: Collage.Layout) {
    design.layout = layout
    design.cuts = [:]
    arrange(chosen)
  }

  public func look(of id: RemoteId) -> LookChoice { ownLooks[id] ?? sharedLook }

  /// Of the selected photo, or what all of them share.
  public var look: LookChoice { selected.map { look(of: chosen[$0]) } ?? sharedLook }

  /// Gives the selected photo a look, or all of them when none is selected.
  public mutating func setLook(_ look: LookChoice) {
    if let selected {
      ownLooks[chosen[selected]] = look
    } else {
      sharedLook = look
      ownLooks = [:]
    }
  }

  public mutating func deselect() { selected = nil }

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

  /// How near its place a moved line or title returns to it, in parts of the page.
  private static let snap = 0.015

  /// Moves a line of the grid, held where a photo beside it would get too narrow.
  public mutating func move(_ line: Collage.Line, to: Double) {
    design.cuts[line.id] = abs(to - line.start) < Self.snap ? line.start : min(line.max, max(line.min, to))
  }

  /// Puts the middle of the title at a point of the page, in parts of it. From then on it is on the photos.
  public mutating func moveTitle(to at: Collage.Point) {
    func hold(_ value: Double) -> Double { abs(value - 0.5) < Self.snap ? 0.5 : min(0.96, max(0.04, value)) }
    design.titlePlace = .free
    design.titleAt = Collage.Point(x: hold(at.x), y: hold(at.y))
  }

  private func size(of id: RemoteId) -> Collage.Size { photos.first { $0.id == id }?.size ?? Collage.Size(1, 1) }

  private mutating func arrange(_ ids: [RemoteId]) {
    // Another number of photos has other lines.
    if ids.count != chosen.count { design.cuts = [:] }
    let frames = Collage.frames(design.layout, count: ids.count, page: design.page)
    chosen = Collage.arrange(ids.map(size), in: frames).order.map { ids[$0] }
    selected = nil
  }
}
