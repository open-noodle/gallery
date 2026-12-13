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
    let seconds = date.timeIntervalSince1970.rounded(.down)
    return timestamp(seconds: seconds.isNaN ? 0 : Int64(min(max(seconds, Double(earliest)), Double(latest))))
  }

  /// Whole seconds since 1970 in the calendar of the server and of Dart, from 0001 to 9999 (the extensions once put
  /// what was older at 1970, and used Foundation's calendar, which is another one before 1582).
  public static func timestamp(seconds: Int64) -> String {
    let seconds = min(max(seconds, earliest), latest)
    let days = seconds >= 0 ? seconds / 86_400 : (seconds - 86_399) / 86_400, second = seconds - days * 86_400
    // Days to a date by arithmetic.
    let z = days + 719_468, era = (z >= 0 ? z : z - 146_096) / 146_097, dayOfEra = z - era * 146_097
    let yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
    let dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100), month = (5 * dayOfYear + 2) / 153
    let day = dayOfYear - (153 * month + 2) / 5 + 1, realMonth = month < 10 ? month + 3 : month - 9
    let year = yearOfEra + era * 400 + (realMonth <= 2 ? 1 : 0)
    return String(
      format: "%04d-%02d-%02dT%02d:%02d:%02d.000Z", year, realMonth, day, second / 3600, second / 60 % 60, second % 60)
  }

  /// 0001-01-01 and 9999-12-31, which the server's dates end at.
  private static let earliest: Int64 = -62_135_596_800, latest: Int64 = 253_402_300_799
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
