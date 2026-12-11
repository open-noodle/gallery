import CoreModel
import Foundation

/// The form of `POST /assets` around a shared file, as the backup's own (`UploadForm`) builds it.
public enum ShareForm {
  public static func newBoundary() -> String { "gallery-\(UUID().uuidString)" }

  public static func isBoundary(_ text: String) -> Bool { text.wholeMatch(of: /gallery-[0-9A-F]{8}(-[0-9A-F]{4}){3}-[0-9A-F]{12}/) != nil }

  public static func contentType(_ boundary: String) -> String { "multipart/form-data; boundary=\(boundary)" }

  public static func head(_ fields: [(String, String)], fileName: String, boundary: String) -> Data {
    var head = ""
    for (name, value) in fields {
      head += "--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"\r\n\r\n\(value)\r\n"
    }
    head += "--\(boundary)\r\nContent-Disposition: form-data; name=\"assetData\"; filename=\"\(quoted(fileName))\"\r\n"
    head += "Content-Type: application/octet-stream\r\n\r\n"
    return Data(head.utf8)
  }

  public static func tail(_ boundary: String) -> Data { Data("\r\n--\(boundary)--\r\n".utf8) }

  /// As browsers do it.
  static func quoted(_ name: String) -> String {
    name.replacingOccurrences(of: "\r\n", with: "%0D%0A").replacingOccurrences(of: "\r", with: "%0D")
      .replacingOccurrences(of: "\n", with: "%0A").replacingOccurrences(of: "\"", with: "%22")
  }

  /// What a shared file uploads with. Servers before 3.0 ask for a device and an id on it; the server's checksum check, not
  /// this id, makes the same file shared twice one asset.
  public static func fields(deviceId: String, date: Date, isPairedVideo: Bool) -> [(String, String)] {
    let stamp = timestamp(date)
    return [
      ("deviceAssetId", "shared-\(UUID().uuidString)"), ("deviceId", deviceId), ("fileCreatedAt", stamp), ("fileModifiedAt", stamp),
      ("isFavorite", "false"), ("duration", "0"),
    ] + (isPairedVideo ? [("visibility", "hidden")] : [])
  }

  /// To the second in UTC, as the backup sends dates.
  public static func timestamp(_ date: Date) -> String {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    let seconds = max(0, min(date.timeIntervalSince1970.rounded(.down), 253_402_300_799))
    let parts = calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: Date(timeIntervalSince1970: seconds))
    return String(
      format: "%04d-%02d-%02dT%02d:%02d:%02d.000Z", parts.year ?? 1970, parts.month ?? 1, parts.day ?? 1, parts.hour ?? 0,
      parts.minute ?? 0, parts.second ?? 0)
  }
}

/// What the server said to one form, read the same way whoever sent it.
public enum ShareAnswer: Hashable, Sendable {
  /// `isCreated` is false where the server had the bytes already.
  case taken(RemoteId, isCreated: Bool)
  /// It does not want it, and will not want it again.
  case refused(String?)
  /// Signed out, or the key was taken back: the app tries with its own sign-in.
  case unauthorized
  /// The account is full.
  case quota
  /// Nothing that says anything. The server may have it.
  case unknown

  public static func read(_ code: Int, _ body: Data) -> ShareAnswer {
    let json = parsedJSON(body) as? [String: Any]
    let sent = json?["message"]
    let message = sent as? String ?? (sent as? [Any]).map { $0.compactMap { $0 as? String }.joined(separator: "\n") }
    switch code {
    case 200, 201:
      guard let id = (json?["id"] as? String).flatMap({ RemoteId($0) }) else { return .unknown }
      return .taken(id, isCreated: code == 201 && json?["status"] as? String != "duplicate")
    case 401, 403: return .unauthorized
    case 507: return .quota
    case 400 where (message ?? "").hasPrefix("Quota "): return .quota
    // 408 and 429 say nothing about the file, and what is no JSON may be a proxy's.
    case 400...499 where code != 408 && code != 429 && json != nil: return .refused(message)
    default: return .unknown
    }
  }
}
