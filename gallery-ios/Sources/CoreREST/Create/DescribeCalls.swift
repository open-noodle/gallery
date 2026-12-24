import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// `POST /search/describe`, read by hand: one part or photo this version cannot read does not take the others with it.
public struct DescribeCalls: DescribeServer {
  static let longestText = 300
  private let caller: ApiCaller

  public init(_ caller: ApiCaller) { self.caller = caller }

  public func describe(_ text: String, language: String?, look: String?) async throws -> Described {
    var body: [String: JSONValue] = [
      "text": .string(String(text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.longestText))),
      "size": .int(CollageMaker.maxCandidates),
    ]
    if let language { body["language"] = .string(language) }
    if let look { body["look"] = .string(String(look.prefix(Self.longestText))) }
    let request = ApiRequest(method: "POST", path: ["search", "describe"], body: try caller.encode(JSONValue.object(body)))
    let data: Data
    do {
      data = try await caller.transport.execute(request)
    } catch AppError.gone {
      // Stock Immich, and a Gallery from before this.
      throw AppError.unsupported
    }
    guard let json = parsedJSON(data) as? [String: Any] else { throw AppError.bug(NoAnswer()) }
    return Described(
      title: ServerText.line(json["title"] as? String),
      parts: (json["parts"] as? [Any] ?? []).compactMap { ($0 as? [String: Any]).flatMap(Self.part) },
      photos: Array((json["assets"] as? [Any] ?? []).compactMap { ($0 as? [String: Any]).flatMap(Self.photo) }.prefix(CollageMaker.maxCandidates))
    )
  }

  struct NoAnswer: Error {}

  private static func part(_ json: [String: Any]) -> Described.Part? {
    guard let kind = (json["kind"] as? String).flatMap(Described.Kind.init), let text = json["text"] as? String else { return nil }
    var seen: Set<String> = []
    return Described.Part(
      // As it was typed, so that a name can take its place in the sentence.
      kind: kind, text: text, label: ServerText.line(json["label"] as? String ?? text), isUsed: json["isUsed"] as? Bool ?? true,
      options: (json["options"] as? [Any] ?? []).compactMap { $0 as? String }.filter { !$0.isEmpty && seen.insert($0).inserted }
    )
  }

  /// Only pictures that can still be seen: a collage has no use for the others.
  static func photo(_ json: [String: Any]) -> CreatePhoto? {
    guard let id = MemoryCalls.id(json["id"]), json["type"] as? String == "IMAGE", json["isTrashed"] as? Bool != true else { return nil }
    return CreatePhoto(
      id: id, width: (json["width"] as? NSNumber)?.intValue, height: (json["height"] as? NSNumber)?.intValue,
      thumbHash: (json["thumbhash"] as? String).flatMap { $0.count <= 100 ? Data(base64Encoded: $0) : nil }.map { [UInt8]($0) }
    )
  }
}
