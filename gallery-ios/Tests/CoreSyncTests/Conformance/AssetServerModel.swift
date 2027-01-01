import Foundation
import Synchronization

/// The server's assets, as far as they can be changed: what it takes, what it refuses, and what it streams afterwards. One photo
/// of a request that is not the user's refuses all of it, as the real one does.
final class AssetServerModel: Sendable {
  private struct Photo {
    var fields: J
    var isRemoved = false
  }

  private struct State {
    var photos: [String: Photo] = [:]
    var names: [String: String] = [:]
    var calls: [String] = []
    var instead: @Sendable (String) -> ModelAnswer? = { _ in nil }
    var delay: @Sendable (String) async -> Void = { _ in }
    var deletesAtOnce = true
    var stacks = 0
  }

  private let state = Mutex(State())
  private let model: Model
  private let user: String

  init(_ server: SyncServerModel, user: String = "viewer") {
    model = server.model
    self.user = user
    server.set { $0.other = { [weak self] in self?.answer($0) } }
  }

  /// What was asked for, as `PUT /assets {…}` with names for ids.
  var calls: [String] { state.withLock { $0.calls } }
  func forgetCalls() { state.withLock { $0.calls = [] } }

  /// Instead of the answer, when it gives one.
  func instead(_ answer: @escaping @Sendable (String) -> ModelAnswer?) { state.withLock { $0.instead = answer } }

  /// Before the answer is sent.
  func delay(_ delay: @escaping @Sendable (String) async -> Void) { state.withLock { $0.delay = delay } }

  /// Whether deleting for good is done by the time it is streamed.
  func deletesLater() { state.withLock { $0.deletesAtOnce = false } }

  @discardableResult
  func name(_ name: String) -> String {
    state.withLock { $0.names[uuid(name)] = name }
    return uuid(name)
  }

  func asset(_ name: String, owner: String = "viewer", _ more: J = [:]) {
    let at: J = "2024-01-01T12:00:00.000Z"
    let fields: J = [
      "id": J(self.name(name)), "checksum": J(Data(name.utf8).base64EncodedString()), "originalFileName": J(name), "type": "IMAGE",
      "visibility": "timeline", "ownerId": J(self.name(owner)), "isFavorite": false, "isEdited": false, "createdAt": at,
      "fileCreatedAt": at, "fileModifiedAt": at, "localDateTime": at, "height": 3, "width": 4, "deletedAt": nil, "stackId": nil,
    ]
    state.withLock { $0.photos[name] = Photo(fields: fields.with(more)) }
    stream(name)
  }

  func change(_ name: String, _ more: J) {
    state.withLock { state in if let now = state.photos[name] { state.photos[name]?.fields = now.fields.with(more) } }
    stream(name)
  }

  func field(_ name: String, _ field: String) -> J? { state.withLock { $0.photos[name]?.fields[field] } }

  private func owner(_ name: String) -> String? {
    state.withLock { state in state.photos[name]?.fields["ownerId"]?.string.flatMap { state.names[$0] } }
  }

  private func stream(_ name: String) {
    guard let fields = state.withLock({ $0.photos[name]?.fields }) else { return }
    model.put(owner(name) == user ? "AssetV2" : "PartnerAssetV2", fields)
  }

  private func answer(_ asked: Asked) -> ModelAnswer? {
    let path = String(asked.path.dropFirst("/api".count))
    let text = String(decoding: asked.body, as: UTF8.self)
    let (call, instead, delay) = state.withLock { state in
      let call = state.names.reduce("\(asked.method) \(path)\(text.hasPrefix("{") ? " \(text)" : "")") {
        $0.replacingOccurrences(of: $1.key, with: $1.value)
      }
      state.calls.append(call)
      return (call, state.instead, state.delay)
    }
    var answer = instead(call) ?? handle(asked.method, path.split(separator: "/").map(String.init), asked.json)
    answer.before = { await delay(call) }
    return answer
  }

  private func names(_ body: J, _ key: String) -> [String] {
    state.withLock { state in (body[key]?.items ?? []).compactMap(\.string).map { state.names[$0] ?? $0 } }
  }

  private static let nothing = ModelAnswer(code: 204) { _ in }

  private func handle(_ method: String, _ path: [String], _ body: J) -> ModelAnswer {
    switch (method, path) {
    case ("PUT", ["assets", "favorites"]):
      return forAll(names(body, "ids"), { _ in true }) { self.favorite($0, body["isFavorite"] == true) }
    case ("PUT", ["assets"]):
      return forAll(names(body, "ids"), isMine) { self.change($0, .object(body.fields.filter { $0.key != "ids" })) }
    case ("DELETE", ["assets"]): return forAll(names(body, "ids"), isMine) { self.delete($0, body["force"] == true) }
    case ("POST", ["trash", "restore", "assets"]):
      return forAll(names(body, "ids"), isMine, .json(["count": J(names(body, "ids").count)])) { self.change($0, ["deletedAt": nil]) }
    case ("POST", ["stacks"]): return stack(names(body, "assetIds"))
    case ("PUT", _) where path.count == 2 && path[0] == "stacks":
      let cover = body["primaryAssetId"] ?? .null
      put(stack: .text(path[1]), cover: cover)
      return .json(["id": .text(path[1]), "primaryAssetId": cover])
    case ("DELETE", ["stacks"]): return unstack(names(body, "ids"))
    default: return .json(["message": J("Cannot \(method) /api/\(path.joined(separator: "/"))")], 404)
    }
  }

  private func isMine(_ name: String) -> Bool {
    owner(name) == user && state.withLock { $0.photos[name]?.isRemoved == false }
  }

  private static func refusal() -> ModelAnswer { .json(["message": "Not found or no asset.update access"], 400) }

  private func forAll(
    _ of: [String], _ allowed: (String) -> Bool, _ answer: ModelAnswer = nothing, _ change: (String) -> Void
  ) -> ModelAnswer {
    guard of.allSatisfy({ name in state.withLock { $0.photos[name] != nil } && allowed(name) }) else { return Self.refusal() }
    of.forEach(change)
    return answer
  }

  /// Streamed as the viewer's own, not as a change of the photo.
  private func favorite(_ name: String, _ on: Bool) {
    state.withLock { state in if let now = state.photos[name] { state.photos[name]?.fields = now.fields.with(["isFavorite": J.bool(on)]) } }
    model.put(on ? "AssetFavoriteV1" : "AssetFavoriteDeleteV1", ["assetId": id(name)], "assetId")
  }

  private func delete(_ name: String, _ force: Bool) {
    guard force, state.withLock({ $0.deletesAtOnce }) else { return change(name, ["deletedAt": "2024-06-01T00:00:00.000Z"]) }
    state.withLock { $0.photos[name]?.isRemoved = true }
    model.remove("AssetDeleteV1", ["assetId": id(name)]) { type, data in type.hasPrefix("Asset") && data.json.contains(uuid(name)) }
  }

  private func stack(_ of: [String]) -> ModelAnswer {
    guard of.allSatisfy(isMine), let cover = of.first else { return Self.refusal() }
    let number = state.withLock { state in
      state.stacks += 1
      return state.stacks
    }
    let stack = "stack \(number)"
    name(stack)
    put(stack: id(stack), cover: id(cover))
    of.forEach { change($0, ["stackId": id(stack)]) }
    return .json(["id": id(stack), "primaryAssetId": id(cover), "assets": .list(of.map { ["id": id($0)] })], 201)
  }

  private func put(stack: J, cover: J) {
    let at: J = "2024-01-01T00:00:00.000Z"
    model.put("StackV1", ["id": stack, "createdAt": at, "updatedAt": at, "ownerId": id(user), "primaryAssetId": cover])
  }

  private func unstack(_ stacks: [String]) -> ModelAnswer {
    for stack in stacks {
      model.remove("StackDeleteV1", ["stackId": id(stack)]) { type, data in type == "StackV1" && data["id"] == id(stack) }
      let members = state.withLock { state in state.photos.filter { $0.value.fields["stackId"] == id(stack) }.map(\.key) }
      members.forEach { change($0, ["stackId": nil]) }
    }
    return Self.nothing
  }
}
