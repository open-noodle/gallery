import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// Asks the server about every copy, now (33.4). That it calls a checksum a duplicate is not enough: it does so for a photo the
/// user resolved as one and which it keeps another file of. So the asset it names is looked at.
public struct ServerCopyCheck: CopyCheck {
  private let caller: ApiCaller
  private static let step = 500

  public init(_ caller: ApiCaller) { self.caller = caller }

  private struct Asset: Decodable {
    let checksum: String?
    let isTrashed: Bool?
    let livePhotoVideoId: String?
  }

  public func refusals(_ copies: [DeviceKey: CopyDigest]) async -> [DeviceKey: CopyRefusal] {
    var out: [DeviceKey: CopyRefusal] = [:]
    let all = Array(copies)
    for start in stride(from: 0, to: all.count, by: Self.step) {
      let part = Array(all[start..<min(start + Self.step, all.count)])
      let named = await named(part)
      for (key, digest) in part { out[key] = await refusal(digest, named[key]) }
    }
    return out
  }

  private func named(_ part: [(key: DeviceKey, value: CopyDigest)]) async -> [DeviceKey: String] {
    let items = part.enumerated().map {
      DTO.AssetBulkUploadCheckItem(checksum: $0.element.value.photo.base64EncodedString(), id: "\($0.offset)")
    }
    guard let answer = try? await AssetsAPI(caller).checkBulkUpload(body: DTO.AssetBulkUploadCheckDto(assets: items)) else { return [:] }
    var out: [DeviceKey: String] = [:]
    for result in answer.results where result.action == .reject && result.reason == .duplicate && result.isTrashed != true {
      if let i = Int(result.id), part.indices.contains(i), let asset = result.assetId { out[part[i].key] = asset }
    }
    return out
  }

  private func refusal(_ digest: CopyDigest, _ asset: String?) async -> CopyRefusal? {
    guard let asset, let found = await find(asset), found.isTrashed == false else { return .notOnServer }
    guard found.checksum == digest.photo.base64EncodedString() else { return .differs }
    guard let video = digest.video else { return nil }
    guard let part = found.livePhotoVideoId, let moving = await find(part), moving.isTrashed == false,
          moving.checksum == video.base64EncodedString()
    else { return .incomplete }
    return nil
  }

  private func find(_ asset: String) async -> Asset? {
    try? await caller.fetch(ApiRequest(method: "GET", path: ["assets", asset])) as Asset
  }
}

/// `ServerCopyCheck` of whoever is signed in when it is asked. Signed out, or with a session that has ended, no server says
/// anything, so every copy stays.
public struct SessionCopyCheck: CopyCheck {
  private let state: LiveValue<SessionState>
  private let transport: @Sendable (Session) -> any HTTPTransport

  public init(_ state: LiveValue<SessionState>, transport: @escaping @Sendable (Session) -> any HTTPTransport) {
    self.state = state
    self.transport = transport
  }

  public func refusals(_ copies: [DeviceKey: CopyDigest]) async -> [DeviceKey: CopyRefusal] {
    guard case let .active(session) = state.value else { return copies.mapValues { _ in .notOnServer } }
    return await ServerCopyCheck(ApiCaller(transport(session))).refusals(copies)
  }
}
