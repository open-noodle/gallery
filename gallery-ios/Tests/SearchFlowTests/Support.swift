import CoreAPI
@testable import CoreDB
import CoreHTTP
import CoreModel
import CoreREST
import Foundation
import Synchronization
import Testing

/// One recorded request and the answer the real server gave (mobile/test/fixtures/search_contract/README.md), matched by the
/// READMEs' rule as `CoreRESTTests` does: method, path, query as lists, body as JSON.
struct Contract: @unchecked Sendable {
  let name: String
  let request: [String: Any]
  let status: Int
  let answer: Any?

  func matches(_ sent: ApiRequest) -> Bool {
    guard request["method"] as? String == sent.method, request["path"] as? String == "/api/" + sent.path.joined(separator: "/")
    else { return false }
    let query = (request["query"] as? [String: Any] ?? [:]).mapValues { ($0 as? [Any])?.map { "\($0)" } ?? ["\($0)"] }
    guard Dictionary(uniqueKeysWithValues: sent.query.filter { !$0.1.isEmpty }.map { ($0.0, $0.1) }) == query else { return false }
    guard let body = sent.body else { return request["body"] == nil }
    return request["body"].map { (parsedJSON(body) as? NSObject)?.isEqual($0) == true } ?? false
  }
}

struct Contracts {
  let all: [Contract]
  let ids: [String: String]

  init() {
    let dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
      .deletingLastPathComponent().appendingPathComponent("mobile/test/fixtures/search_contract")
    var all: [Contract] = [], ids: [String: String] = [:]
    for file in (try? FileManager.default.contentsOfDirectory(atPath: dir.path).sorted()) ?? [] where file.hasSuffix(".json") {
      guard let data = try? Data(contentsOf: dir.appendingPathComponent(file)), let json = parsedJSON(data) as? [String: Any],
            let response = json["response"] as? [String: Any], let request = json["request"] as? [String: Any] else { continue }
      all.append(Contract(name: String(file.dropLast(5)), request: request, status: response["status"] as? Int ?? 0, answer: response["body"]))
      for (id, label) in json["ids"] as? [String: String] ?? [:] { ids[label] = id }
    }
    self.all = all
    self.ids = ids
  }

  func id(_ label: String) -> RemoteId { RemoteId(ids[label] ?? "") ?? RemoteId(high: 0, low: 0) }
  func named(_ names: [String]) -> [Contract] { all.filter { names.contains($0.name) } }
}

/// Answers only what was recorded, and keeps what it was asked for that was not.
final class ContractServer: HTTPTransport, @unchecked Sendable {
  private let contracts: [Contract]
  private let lock = NSLock()
  private var names: [String] = []
  private var strays: [String] = []

  init(_ contracts: [Contract]) { self.contracts = contracts }

  var served: [String] { lock.withLock { names } }
  var unmatched: [String] { lock.withLock { strays } }

  func execute(_ request: ApiRequest) async throws -> Data {
    let found: Contract? = lock.withLock {
      let found = contracts.first { $0.matches(request) }
      if let found { names.append(found.name) } else { strays.append("\(request.method) \(request.path.joined(separator: "/"))") }
      return found
    }
    guard let found, (200..<300).contains(found.status) else { throw AppError.gone }
    return found.answer.flatMap { try? JSONSerialization.data(withJSONObject: $0, options: .fragmentsAllowed) } ?? Data()
  }
}

/// A database of this device on disk, for one test.
final class Device: @unchecked Sendable {
  let db: CoreDatabase
  let session: Session
  let folder: URL
  let zone = TimeZone(identifier: "Europe/Berlin")!

  init(user: RemoteId) async throws {
    folder = FileManager.default.temporaryDirectory.appendingPathComponent("search-flow-\(UUID().uuidString)")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    db = try await CoreDatabase.open(path: folder.appendingPathComponent("core.sqlite").path, durability: .none)
    session = Session(account: AccountKey(userId: user, local: "here"), generation: 1)
    try await db.write { [session] in try $0.startSession(session) }
  }

  /// The photo as a sync brought it.
  func synced(_ id: RemoteId, owner: RemoteId, name: String, at: String) async throws {
    var row = RemoteAssetRow(
      id: id, ownerId: owner, checksum: Data(name.utf8), name: name, type: "image", visibility: "timeline",
      createdAt: Self.millis(at), updatedAt: Self.millis(at)
    )
    row.localDateTime = Self.millis(at)
    row.width = 64
    row.height = 48
    try await db.write { [session, zone, row] in try $0.upsertAssets([row], viewer: session.account.userId, now: 0, zone: zone) }
  }

  func rowKey(_ id: RemoteId) async throws -> RowKey? {
    try await db.read { try $0.single("SELECT row_key FROM remote_asset WHERE id = ?1", id) { RowKey(low: $0.long(0)) } }
  }

  var timelines: DatabaseTimelines { DatabaseTimelines(db, session: LiveValue(.active(session)), pace: Pace()) }

  func close() async {
    await db.close()
    try? FileManager.default.removeItem(at: folder)
  }

  static func millis(_ text: String) -> Int64 { Int64((try? Date.ISO8601FormatStyle().parse(text).timeIntervalSince1970 * 1000) ?? 0) }
}

/// Reads a source until `fits`, and gives the states it saw.
func states(of source: any TimelineSource, until fits: @escaping @Sendable (IndexSnapshot) -> Bool) async -> [TimelineState] {
  let seen = Mutex<[TimelineState]>([])
  let task = Task {
    for await state in source.states() {
      seen.withLock { $0.append(state) }
      if case let .ready(s) = state, fits(s) { return }
    }
  }
  let deadline = ContinuousClock.now + .seconds(30)
  while ContinuousClock.now < deadline {
    let done = seen.withLock { $0.contains { if case let .ready(s) = $0 { fits(s) } else { false } } }
    if done { break }
    try? await Task.sleep(for: .milliseconds(5))
  }
  task.cancel()
  return seen.withLock { $0 }
}

extension [TimelineState] {
  var last: IndexSnapshot? { reversed().lazy.compactMap { if case let .ready(s) = $0 { s } else { nil } }.first }
}
