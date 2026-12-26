import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// The editor's calls, in the server's words. Decoded by hand: stock Immich and older Gallery lack fields the
/// generated types require, and an edit action this app does not know must be seen, not dropped.
public struct EditorCalls: EditorServer {
  private let caller: ApiCaller

  public init(_ caller: ApiCaller) { self.caller = caller }

  public func asset(_ id: RemoteId) async throws -> EditableAsset {
    let a: WireEditableAsset = try await caller.fetch(ApiRequest(method: "GET", path: ["assets", id.description]))
    return a.editable(id)
  }

  public func edits(_ id: RemoteId) async throws -> EditList {
    let read: WireEdits = try await caller.fetch(ApiRequest(method: "GET", path: ["assets", id.description, "edits"]))
    return EditList(read.edits.compactMap(\.value?.edit), hasUnknown: read.edits.contains { $0.value?.edit == nil })
  }

  public func setEdits(_ id: RemoteId, _ edits: [AssetEdit]) async throws {
    let body = try caller.encode(JSONValue.object(["edits": .array(edits.map(Self.wire))]))
    try await caller.send(ApiRequest(method: "PUT", path: ["assets", id.description, "edits"], body: body))
  }

  public func removeEdits(_ id: RemoteId) async throws {
    try await caller.send(ApiRequest(method: "DELETE", path: ["assets", id.description, "edits"]))
  }

  public func adjust(_ id: RemoteId) async throws -> AdjustRead {
    let answer: [String: JSONValue] = try await caller.fetch(ApiRequest(method: "GET", path: ["assets", id.description, "adjust"]))
    return adjustRead(answer)
  }

  public func setAdjust(_ id: RemoteId, _ adjust: ImageAdjust, _ support: AdjustSupport) async throws {
    let body = try caller.encode(JSONValue.object(Self.wire(adjust, support)))
    try await caller.send(ApiRequest(method: "PUT", path: ["assets", id.description, "adjust"], body: body))
  }

  public func removeAdjust(_ id: RemoteId) async throws {
    try await caller.send(ApiRequest(method: "DELETE", path: ["assets", id.description, "adjust"]))
  }

  /// The server answers 404 when it knows no drawings.
  public func markup(_ id: RemoteId) async throws -> MarkupRead? {
    do {
      let read: WireMarkup = try await caller.fetch(ApiRequest(method: "GET", path: ["assets", id.description, "markup"]))
      let marks = read.marks.compactMap { $0.value?.mark }
      let pictures: [String: Data] = (read.pictures ?? []).reduce(into: [:]) { $0[$1.id] = Data(base64Encoded: $1.data) }
      return MarkupRead(marks, hasUnknown: marks.count < read.marks.count, pictures: pictures)
    } catch AppError.gone {
      return nil
    }
  }

  public func setMarkup(_ id: RemoteId, _ markup: MarkupUpload) async throws {
    let body = try caller.encode(JSONValue.object(Self.wire(markup)))
    try await caller.send(ApiRequest(method: "PUT", path: ["assets", id.description, "markup"], body: body))
  }

  public func removeMarkup(_ id: RemoteId) async throws {
    try await caller.send(ApiRequest(method: "DELETE", path: ["assets", id.description, "markup"]))
  }

  public func eyes(_ id: RemoteId) async throws -> [[Double]] {
    let read: WireLensFaces = try await caller.fetch(ApiRequest(method: "GET", path: ["assets", id.description, "markup", "faces"]))
    return read.faces.map(\.eyes).filter { $0.count == 4 }
  }

  public func saveCopy(
    _ id: RemoteId, _ edits: [AssetEdit], _ adjust: ImageAdjust?, _ support: AdjustSupport, _ markup: MarkupUpload?
  ) async throws -> EditCopy {
    var values: [String: JSONValue] = [:]
    // The server refuses an empty list.
    if !edits.isEmpty { values["edits"] = .array(edits.map(Self.wire)) }
    if let adjust { values["adjust"] = .object(Self.wire(adjust, support)) }
    if let markup { values["markup"] = .object(Self.wire(markup)) }
    let made: WireEditCopy = try await caller.fetch(
      ApiRequest(method: "POST", path: ["assets", id.description, "edits", "copy"], body: try caller.encode(JSONValue.object(values))))
    guard let copy = RemoteId(made.id) else { throw AppError.unsupported }
    return EditCopy(id: copy, isStacked: made.stackId != nil)
  }

  public func faces(_ id: RemoteId) async throws -> [UnitRect] {
    let all: [Tolerant<WireFaceBox>] = try await caller.fetch(ApiRequest(method: "GET", path: ["faces"], query: [("id", [id.description])]))
    return all.compactMap { $0.value?.box }
  }

  /// The server answers 404 for a video that is not trimmed.
  public func trim(_ id: RemoteId) async throws -> TrimRead? {
    do {
      let t: WireTrim = try await caller.fetch(ApiRequest(method: "GET", path: ["assets", id.description, "trim"]))
      guard let start = t.startTime, let end = t.endTime, let whole = t.originalDuration else { return nil }
      return TrimRead(start: start, end: end, originalDuration: whole)
    } catch AppError.gone {
      return nil
    }
  }

  public func setTrim(_ id: RemoteId, start: Double, end: Double) async throws {
    let body = try caller.encode(JSONValue.object(["startTime": .double(start), "endTime": .double(end)]))
    try await caller.send(ApiRequest(method: "PUT", path: ["assets", id.description, "trim"], body: body))
  }

  public func removeTrim(_ id: RemoteId) async throws {
    try await caller.send(ApiRequest(method: "DELETE", path: ["assets", id.description, "trim"]))
  }

  public func editable(_ ids: [RemoteId]) async throws -> Set<RemoteId> {
    guard !ids.isEmpty else { return [] }
    let body = try caller.encode(JSONValue.object(["assetIds": .array(ids.map { .string($0.description) })]))
    let read: WireEditable = try await caller.fetch(ApiRequest(method: "POST", path: ["assets", "editable"], body: body))
    // Only what was asked about: an answer naming another photo grants nothing.
    return Set(read.editableAssetIds.compactMap(RemoteId.init)).intersection(ids)
  }

  /// Only what the server knows.
  private static func wire(_ adjust: ImageAdjust, _ support: AdjustSupport) -> [String: JSONValue] {
    var values: [String: JSONValue] = ["invert": .bool(adjust.invert)]
    for amount in ImageAdjust.Amount.allCases where amount.isFirst || support.looks { values[amount.rawValue] = .double(adjust[amount]) }
    if support.straighten { values["straighten"] = .double(adjust.straighten) }
    if support.portrait { values.merge(wire(adjust.portrait)) { $1 } }
    return values
  }

  private static func wire(_ p: Portrait) -> [String: JSONValue] {
    [
      "blur": .double(p.blur), "backdrop": .double(p.backdrop), "focus": .double(p.focus), "light": .string(p.light.rawValue),
      "lightStrength": .double(p.lightStrength), "lightX": .double(p.lightX), "lightY": .double(p.lightY), "lightSize": .double(p.lightSize),
    ]
  }

  private static func wire(_ markup: MarkupUpload) -> [String: JSONValue] {
    var values: [String: JSONValue] = [
      "marks": .array(markup.marks.enumerated().map { i, mark in .object(wire(mark, markup.bends.indices.contains(i) ? markup.bends[i] : [])) }),
      "ink": .string(markup.ink.base64EncodedString()),
    ]
    if let highlight = markup.highlight { values["highlight"] = .string(highlight.base64EncodedString()) }
    return values
  }

  private static func wire(_ mark: MarkupMark, _ bends: [LensBend]) -> [String: JSONValue] {
    var values: [String: JSONValue] = [
      "kind": .string(mark.kind.rawValue), "color": .string(mark.color), "width": .double(mark.width), "opacity": .double(mark.opacity),
      "points": .array(mark.points.map { .double($0) }),
    ]
    if let text = mark.text { values["text"] = .string(text) }
    if let font = mark.font { values["font"] = .string(font.rawValue) }
    if mark.filled { values["filled"] = .bool(true) }
    if let picture = mark.picture { values["picture"] = .string(picture) }
    if let lens = mark.lens { values["lens"] = .string(lens.rawValue) }
    if !bends.isEmpty {
      values["bends"] = .array(bends.map { bend in
        .object(["points": .array(bend.points.map { .double($0) }), "across": .double(bend.across), "down": .double(bend.down)])
      })
    }
    if let strokes = mark.strokes { values["strokes"] = .array(strokes.map { .array($0.map { .double($0) }) }) }
    return values
  }

  static func wire(_ edit: AssetEdit) -> JSONValue {
    switch edit {
    case let .crop(r):
      .object(["action": .string("crop"), "parameters": .object([
        "x": .int(r.x), "y": .int(r.y), "width": .int(r.width), "height": .int(r.height),
      ])])
    case let .rotate(angle): .object(["action": .string("rotate"), "parameters": .object(["angle": .int(angle)])])
    case let .mirror(axis): .object(["action": .string("mirror"), "parameters": .object(["axis": .string(axis.rawValue)])])
    }
  }
}

/// Stock Immich has the length as `H:MM:SS.ffffff` in its older versions and in milliseconds since.
func durationSeconds(_ value: JSONValue?) -> Double? {
  switch value {
  case let .int(ms): return Double(ms) / 1000
  case let .double(ms): return ms / 1000
  case let .string(text):
    let parts = text.split(separator: ":")
    guard parts.count == 3, let h = Double(parts[0]), let m = Double(parts[1]), let s = Double(parts[2]) else { return nil }
    return h * 3600 + m * 60 + s
  default: return nil
  }
}

struct WireEditCopy: Decodable {
  var id: String
  var stackId: String?
}

struct WireEditableAsset: Decodable {
  var type: String?
  var livePhotoVideoId: String?
  var originalFileName: String?
  var originalPath: String?
  var ownerId: String?
  var canEdit: Bool?
  var duration: JSONValue?
  var isTrashed: Bool?
  var visibility: String?
  var localDateTime: String?
  var exif: Exif?

  struct Exif: Decodable {
    var exifImageWidth: Int?
    var exifImageHeight: Int?
    var orientation: JSONValue?
    var projectionType: String?
  }

  enum CodingKeys: String, CodingKey {
    case type, livePhotoVideoId, originalFileName, originalPath, ownerId, canEdit, duration, isTrashed, visibility, localDateTime
    case exif = "exifInfo"
  }

  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    func read<T: Decodable>(_ key: CodingKeys) -> T? { (try? c.decodeIfPresent(T.self, forKey: key)) ?? nil }
    type = read(.type)
    livePhotoVideoId = read(.livePhotoVideoId)
    originalFileName = read(.originalFileName)
    originalPath = read(.originalPath)
    ownerId = read(.ownerId)
    canEdit = read(.canEdit)
    duration = read(.duration)
    isTrashed = read(.isTrashed)
    visibility = read(.visibility)
    localDateTime = read(.localDateTime)
    exif = read(.exif)
  }

  /// As the server decides what it refuses (`AssetService.editAsset`, `GalleryAssetService.setTrim`).
  func editable(_ id: RemoteId) -> EditableAsset {
    let name = (originalFileName ?? "").lowercased(), path = (originalPath ?? "").lowercased()
    func ends(_ ext: String) -> Bool { name.hasSuffix(ext) || path.hasSuffix(ext) }
    let kind: EditorFacts.Kind
    switch type?.uppercased() {
    case "IMAGE":
      if livePhotoVideoId != nil { kind = .motion }
      else if ends(".gif") { kind = .animated }
      else if exif?.projectionType == "EQUIRECTANGULAR" || ends(".insp") || ends(".svg") { kind = .unsupported }
      else { kind = .image }
    case "VIDEO": kind = livePhotoVideoId != nil ? .motion : .video
    default: kind = .unsupported
    }
    let orientation: String? = switch exif?.orientation {
    case let .string(s): s
    case let .int(n): String(n)
    default: nil
    }
    let size = PixelSize(exifWidth: exif?.exifImageWidth ?? 0, exifHeight: exif?.exifImageHeight ?? 0, orientation: orientation)
    return EditableAsset(
      id: id, kind: kind, owner: ownerId.flatMap(RemoteId.init), canEdit: canEdit, size: size,
      durationSeconds: durationSeconds(duration), isTrashed: isTrashed ?? false, isLocked: visibility == "locked",
      takenHere: MemoryCalls.time(localDateTime).map { Date(timeIntervalSince1970: Double($0) / 1000) })
  }
}

struct WireEdits: Decodable {
  var edits: [Tolerant<WireEdit>] = []
  enum CodingKeys: CodingKey { case edits }
  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    edits = (try? c.decodeIfPresent([Tolerant<WireEdit>].self, forKey: .edits)) ?? []
  }
}

/// Nil `edit` for an action or parameters this app does not know.
struct WireEdit: Decodable {
  var edit: AssetEdit?

  enum CodingKeys: CodingKey { case action, parameters }
  enum Parameters: CodingKey { case x, y, width, height, angle, axis }

  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    let action = try c.decode(String.self, forKey: .action)
    let p = try c.nestedContainer(keyedBy: Parameters.self, forKey: .parameters)
    switch action {
    case "crop":
      edit = .crop(PixelRect(
        x: try p.decode(Int.self, forKey: .x), y: try p.decode(Int.self, forKey: .y),
        width: try p.decode(Int.self, forKey: .width), height: try p.decode(Int.self, forKey: .height)))
    case "rotate":
      let angle = try p.decode(Int.self, forKey: .angle)
      edit = [0, 90, 180, 270].contains(angle) ? .rotate(angle) : nil
    case "mirror": edit = MirrorAxis(rawValue: try p.decode(String.self, forKey: .axis)).map { .mirror($0) }
    default: edit = nil
    }
  }
}

struct WireMarkup: Decodable {
  struct Picture: Decodable {
    var id: String
    var data: String
  }

  var marks: [Tolerant<WireMark>] = []
  /// Not from a server without uploaded stickers.
  var pictures: [Picture]?
}

struct WireLensFaces: Decodable {
  struct Face: Decodable { var eyes: [Double] }
  var faces: [Face]
}

/// Nil `mark` for a kind, font or lens this app does not know.
struct WireMark: Decodable {
  var kind: String
  var color: String
  var width: Double
  var opacity: Double
  var points: [Double]
  var text: String?
  var font: String?
  var filled: Bool?
  var strokes: [[Double]]?
  var picture: String?
  var lens: String?

  var mark: MarkupMark? {
    guard let kind = MarkupKind(rawValue: kind), font == nil || MarkupFont(rawValue: font!) != nil else { return nil }
    let known = lens.flatMap(LensId.init)
    if kind == .lens, known == nil || points.count != 4 { return nil }
    if kind == .picture, picture == nil { return nil }
    return MarkupMark(
      kind, points: points, color: color, width: width, opacity: opacity, text: text, font: font.flatMap(MarkupFont.init),
      filled: filled ?? false, strokes: strokes, picture: picture, lens: known)
  }
}

/// The answer names every value its server knows, so what is missing is what it cannot do.
func adjustRead(_ answer: [String: JSONValue]) -> AdjustRead {
  func number(_ name: String) -> Double {
    switch answer[name] {
    case let .int(n): Double(n)
    case let .double(n): n
    default: 0
    }
  }
  var adjust = ImageAdjust(straighten: number("straighten"))
  if case .bool(true) = answer["invert"] { adjust.invert = true }
  for amount in ImageAdjust.Amount.allCases { adjust[amount] = number(amount.rawValue) }
  var known = Set(ImageAdjust.Amount.allCases.map(\.rawValue) + ["invert", "straighten"])
  // A light this app does not know cannot be drawn or sent back: the portrait stays the server's.
  var light: PortraitLight?
  if case let .string(name) = answer["light"] { light = PortraitLight(rawValue: name) }
  if let light {
    adjust.portrait = Portrait(
      blur: number("blur"), backdrop: number("backdrop"), focus: number("focus"), light: light, lightStrength: number("lightStrength"),
      lightX: number("lightX"), lightY: number("lightY"), lightSize: number("lightSize"))
    known.formUnion(["blur", "backdrop", "focus", "light", "lightStrength", "lightX", "lightY", "lightSize"])
  }
  return AdjustRead(adjust, support: AdjustSupport(
    looks: answer["highlights"] != nil, straighten: answer["straighten"] != nil, portrait: light != nil,
    hasMore: !known.isSuperset(of: answer.keys)))
}

/// A face as `GET /faces` answers: its corners in pixels of the picture it was found in.
struct WireFaceBox: Decodable {
  var imageWidth: Double
  var imageHeight: Double
  var boundingBoxX1: Double
  var boundingBoxY1: Double
  var boundingBoxX2: Double
  var boundingBoxY2: Double

  var box: UnitRect? {
    guard imageWidth > 0, imageHeight > 0, boundingBoxX2 > boundingBoxX1, boundingBoxY2 > boundingBoxY1 else { return nil }
    return UnitRect(
      x: boundingBoxX1 / imageWidth, y: boundingBoxY1 / imageHeight, width: (boundingBoxX2 - boundingBoxX1) / imageWidth,
      height: (boundingBoxY2 - boundingBoxY1) / imageHeight)
  }
}

struct WireTrim: Decodable {
  var startTime: Double?
  var endTime: Double?
  var originalDuration: Double?
}

struct WireEditable: Decodable {
  var editableAssetIds: [String] = []
  enum CodingKeys: CodingKey { case editableAssetIds }
  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    editableAssetIds = (try? c.decodeIfPresent([String].self, forKey: .editableAssetIds)) ?? []
  }
}

extension ServerFacts {
  /// What its editor may offer. Unknown until version and features were read: nothing then.
  public var editorSupport: EditorSupport {
    guard let version else { return .none }
    var support = EditorSupport(
      version: (version.major, version.minor, version.patch, version.prerelease), declaredSyncTypes: features?.syncRequestTypes)
    support.copies = features?.editCopy ?? false
    return support
  }
}
