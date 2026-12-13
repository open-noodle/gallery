import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// One recorded request and the answer the real server gave (mobile/test/fixtures/*_contract/README.md).
struct Contract: @unchecked Sendable {
  let name: String
  let request: [String: Any]
  let status: Int
  let answer: Any?

  var query: [String: [String]] {
    (request["query"] as? [String: Any] ?? [:]).mapValues { ($0 as? [Any])?.map { "\($0)" } ?? ["\($0)"] }
  }

  /// The READMEs' matching rule: method, path, query as lists, body as JSON where absent and null differ.
  func matches(_ sent: ApiRequest) -> Bool {
    guard request["method"] as? String == sent.method, request["path"] as? String == "/api/" + sent.path.joined(separator: "/")
    else { return false }
    let asked = Dictionary(uniqueKeysWithValues: sent.query.filter { !$0.1.isEmpty }.map { ($0.0, $0.1) })
    guard asked == query else { return false }
    guard let body = sent.body else { return request["body"] == nil }
    return request["body"].map { (try! JSONSerialization.jsonObject(with: body) as! NSObject).isEqual($0) } ?? false
  }
}

struct ContractSet {
  let all: [Contract]
  /// What each id stands for: `album:trip`, `person:anna`.
  let ids: [String: String]

  static let root = URL(fileURLWithPath: #filePath)
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    .appendingPathComponent("mobile/test/fixtures")

  init(_ folder: String) {
    let dir = Self.root.appendingPathComponent(folder)
    var all: [Contract] = [], ids: [String: String] = [:]
    for file in try! FileManager.default.contentsOfDirectory(atPath: dir.path).sorted() where file.hasSuffix(".json") {
      let json = try! JSONSerialization.jsonObject(with: Data(contentsOf: dir.appendingPathComponent(file))) as! [String: Any]
      let response = json["response"] as! [String: Any]
      all.append(Contract(
          name: String(file.dropLast(5)), request: json["request"] as! [String: Any], status: response["status"] as! Int,
          answer: response["body"]
      ))
      for (id, label) in json["ids"] as? [String: String] ?? [:] { ids[label] = id }
    }
    self.all = all
    self.ids = ids
  }

  subscript(name: String) -> Contract { all.first { $0.name == name }! }
  func id(_ label: String) -> RemoteId { RemoteId(ids[label]!)! }
}

/// Answers only what was recorded. Anything else fails the test that asked.
final class ContractServer: HTTPTransport, @unchecked Sendable {
  private let contracts: [Contract]
  private let onceEach: Bool
  private let lock = NSLock()
  private var names: [String] = []
  private var strays: [String] = []

  init(_ contracts: [Contract], onceEach: Bool = false) {
    self.contracts = contracts
    self.onceEach = onceEach
  }

  var served: [String] { lock.withLock { names } }
  var unmatched: [String] { lock.withLock { strays } }
  var caller: ApiCaller { ApiCaller(self) }

  func execute(_ request: ApiRequest) async throws -> Data {
    let found: Contract? = lock.withLock {
      let found = contracts.first { $0.matches(request) && !(onceEach && names.contains($0.name)) }
      if let found { names.append(found.name) } else {
        let body = request.body.map { String(decoding: $0, as: UTF8.self) } ?? ""
        strays.append(
          "\(request.method) \(request.path.joined(separator: "/")) \(request.query.filter { !$0.1.isEmpty }) \(body)")
      }
      return found
    }
    guard let found else { throw AppError.bug(CancellationError()) }
    let message = (found.answer as? [String: Any])?["message"] as? String
    switch found.status {
    case 200..<300:
      return try found.answer.map { try JSONSerialization.data(withJSONObject: $0, options: .fragmentsAllowed) } ?? Data()
    case 400: throw AppError.validation(message)
    case 401: throw AppError.unauthorized
    case 403: throw AppError.forbidden
    case 404: throw AppError.gone
    default: throw AppError.unreachable
    }
  }
}

func sameJSON(_ a: Any?, _ b: Any?) -> Bool {
  switch (a, b) {
  case (nil, nil): true
  case let (x?, y?): (x as! NSObject).isEqual(y)
  default: false
  }
}

func jsonObject(_ value: some Encodable) throws -> Any {
  try JSONSerialization.jsonObject(with: JSONEncoder().encode(value), options: .fragmentsAllowed)
}
