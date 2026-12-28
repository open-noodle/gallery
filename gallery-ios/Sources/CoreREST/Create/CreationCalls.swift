import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// `/creations`, read by hand. A creation or rule with a part this version does not know is left out: it could not be drawn, or
/// not shown as what it is.
public struct CreationCalls: CreationServer {
  private let caller: ApiCaller

  public init(_ caller: ApiCaller) { self.caller = caller }

  public func creations() async throws -> [Creation] {
    let json = try await ask("GET", [])
    guard let list = json as? [Any] else { throw AppError.bug(NoAnswer()) }
    return list.compactMap { ($0 as? [String: Any]).flatMap(Self.creation) }
  }

  public func saved(_ creation: RemoteId, as photo: RemoteId?) async throws {
    var body: [String: JSONValue] = ["status": .string("saved")]
    if let photo { body["assetId"] = .string(photo.description) }
    _ = try await ask("PUT", [creation.description], body)
  }

  public func dismiss(_ creation: RemoteId) async throws {
    _ = try await ask("PUT", [creation.description], ["status": .string("dismissed")])
  }

  public func photo(of checksum: Data) async throws -> RemoteId? {
    let body = try caller.encode(JSONValue.object(["assets": .array([
      .object(["id": .string("0"), "checksum": .string(checksum.base64EncodedString())])
    ])]))
    let json = parsedJSON(try await caller.transport.execute(ApiRequest(method: "POST", path: ["assets", "bulk-upload-check"], body: body)))
    guard let result = ((json as? [String: Any])?["results"] as? [[String: Any]])?.first else { throw AppError.bug(NoAnswer()) }
    return result["isTrashed"] as? Bool == true ? nil : MemoryCalls.id(result["assetId"])
  }

  /// The original stays on top, so the timeline does not change; one that is under another photo already stays there. The server
  /// takes the stack of the first photo as a whole.
  public func stack(_ original: RemoteId, _ copy: RemoteId) async throws {
    let asset = parsedJSON(try await caller.transport.execute(ApiRequest(method: "GET", path: ["assets", original.description])))
    guard let asset = asset as? [String: Any] else { throw AppError.bug(NoAnswer()) }
    let top = MemoryCalls.id((asset["stack"] as? [String: Any])?["primaryAssetId"]) ?? original
    let ids = (top == original ? [original, copy] : [top, original, copy]).map { JSONValue.string($0.description) }
    let body = try caller.encode(JSONValue.object(["assetIds": .array(ids)]))
    _ = try await caller.transport.execute(ApiRequest(method: "POST", path: ["stacks"], body: body))
  }

  public func rules() async throws -> [CreationRule] {
    guard let list = try await ask("GET", ["rules"]) as? [Any] else { throw AppError.bug(NoAnswer()) }
    return list.compactMap { ($0 as? [String: Any]).flatMap(Self.rule) }
  }

  public func preview(_ recipe: CreationRule.Recipe) async throws -> Creation.Picture {
    guard let json = try await ask("POST", ["rules", "preview"], Self.body(recipe)) as? [String: Any] else { throw AppError.bug(NoAnswer()) }
    return Creation.Picture(make: recipe.make, look: recipe.look, photos: Self.photos(json, of: recipe.make), place: Self.place(json))
  }

  public func add(name: String, _ recipe: CreationRule.Recipe, _ often: Creation.Often) async throws -> CreationRule {
    try rule(await ask("POST", ["rules"], Self.body(name, recipe, often)))
  }

  public func change(_ rule: CreationRule) async throws -> CreationRule {
    try self.rule(await ask("PUT", ["rules", rule.id.description], Self.body(rule.name, rule.recipe, rule.often)))
  }

  public func turn(_ rule: RemoteId, on isOn: Bool) async throws -> CreationRule {
    try self.rule(await ask("PUT", ["rules", rule.description], ["isEnabled": .bool(isOn)]))
  }

  public func delete(_ rule: RemoteId) async throws { _ = try await ask("DELETE", ["rules", rule.description]) }

  struct NoAnswer: Error {}

  /// Only the list tells a server without creations from one where something was deleted meanwhile.
  private func ask(_ method: String, _ path: [String], _ body: [String: JSONValue]? = nil) async throws -> Any? {
    let data = try body.map { try caller.encode(JSONValue.object($0)) }
    do {
      return parsedJSON(try await caller.transport.execute(ApiRequest(method: method, path: ["creations"] + path, body: data)))
    } catch AppError.gone where method == "GET" {
      throw AppError.unsupported
    }
  }

  private func rule(_ json: Any?) throws -> CreationRule {
    guard let rule = (json as? [String: Any]).flatMap(Self.rule) else { throw AppError.bug(NoAnswer()) }
    return rule
  }

  private static func body(_ name: String, _ recipe: CreationRule.Recipe, _ often: Creation.Often) -> [String: JSONValue] {
    body(recipe).merging([
      "name": .string(String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(CreationRule.longestName))),
      "often": .string(often.rawValue),
    ]) { $1 }
  }

  /// The person and the words only where they mean something; null clears what a rule had before.
  private static func body(_ recipe: CreationRule.Recipe) -> [String: JSONValue] {
    let words = (recipe.words ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(CreationRule.longestWords)
    return [
      "when": .string(recipe.when.rawValue), "make": .string(recipe.make.rawValue), "look": .string(recipe.look.rawValue),
      "personId": recipe.when == .person ? recipe.person.map { .string($0.description) } ?? .null : .null,
      "words": recipe.when == .words && !words.isEmpty ? .string(String(words)) : .null,
    ]
  }

  static func creation(_ json: [String: Any]) -> Creation? {
    guard let id = MemoryCalls.id(json["id"]), let when = value(json["when"], Creation.When.self),
      let make = value(json["make"], Creation.Make.self), let look = value(json["look"], CreationLook.self)
    else { return nil }
    let photos = photos(json, of: make)
    // The server leaves out what has too few; one that could not be read here must not make an empty page.
    guard photos.count == (json["photos"] as? [Any])?.count, photos.count >= fewest(make) else { return nil }
    let picture = Creation.Picture(make: make, look: look, photos: photos, place: place(json))
    return Creation(id: id, rule: (json["rule"] as? [String: Any]).flatMap(rule), when: when, picture: picture)
  }

  private static func fewest(_ make: Creation.Make) -> Int {
    switch make {
    case .styled: 1
    case .film: Film.minPhotos
    case .collage, .strip, .thenAndNow, .flipbook: Collage.minPhotos
    }
  }

  private static func photos(_ json: [String: Any], of make: Creation.Make) -> [Creation.Photo] {
    let most = make == .film ? Film.maxPhotos : Collage.maxPhotos
    return (json["photos"] as? [Any] ?? []).compactMap { $0 as? [String: Any] }.prefix(most).compactMap { photo in
      guard let id = MemoryCalls.id(photo["id"]), let taken = MemoryCalls.time(photo["takenAt"]) else { return nil }
      // A local time written as UTC.
      let year = CalendarDay(number: Int((Double(taken) / 86_400_000).rounded(.down))).year
      let hash = (photo["thumbhash"] as? String).flatMap { $0.count <= 100 ? Data(base64Encoded: $0) : nil }
      return Creation.Photo(
        id: id, year: year, thumbHash: hash.map { [UInt8]($0) }, width: photo["width"] as? Int, height: photo["height"] as? Int,
        seconds: (photo["duration"] as? Double).map { max(0, $0) / 1_000 })
    }
  }

  private static func place(_ json: [String: Any]) -> String? {
    let place = ServerText.line(json["place"] as? String)
    return place.isEmpty ? nil : place
  }

  static func rule(_ json: [String: Any]) -> CreationRule? {
    guard let id = MemoryCalls.id(json["id"]), let when = value(json["when"], Creation.When.self),
      let make = value(json["make"], Creation.Make.self), let look = value(json["look"], CreationLook.self),
      let often = value(json["often"], Creation.Often.self)
    else { return nil }
    let recipe = CreationRule.Recipe(when: when, person: MemoryCalls.id(json["personId"]), words: json["words"] as? String, make: make, look: look)
    return CreationRule(
      id: id, fixedKey: json["fixedKey"] as? String, name: ServerText.line(json["name"] as? String), recipe: recipe, often: often,
      isOn: json["isEnabled"] as? Bool ?? true
    )
  }

  private static func value<T: RawRepresentable>(_ json: Any?, _: T.Type) -> T? where T.RawValue == String { (json as? String).flatMap(T.init) }
}
