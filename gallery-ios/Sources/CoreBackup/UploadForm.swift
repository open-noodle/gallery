import CoreAPI
import CoreModel
import Foundation

/// The form of `POST /assets`, around a file of a known size.
struct UploadForm: Sendable {
  let head: Data
  let tail: Data
  let contentType: String

  init(fields: [(String, String)], fileName: String, boundary: String = "gallery-\(UUID().uuidString)") {
    var head = ""
    for (name, value) in fields {
      head += "--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"\r\n\r\n\(value)\r\n"
    }
    head += "--\(boundary)\r\nContent-Disposition: form-data; name=\"assetData\"; filename=\"\(Self.quoted(fileName))\"\r\n"
    head += "Content-Type: application/octet-stream\r\n\r\n"
    self.head = Data(head.utf8)
    tail = Data("\r\n--\(boundary)--\r\n".utf8)
    contentType = "multipart/form-data; boundary=\(boundary)"
  }

  func length(of file: Int64) -> Int64 { Int64(head.count) + file + Int64(tail.count) }

  /// As browsers do it.
  static func quoted(_ name: String) -> String {
    name.replacingOccurrences(of: "\r\n", with: "%0D%0A").replacingOccurrences(of: "\r", with: "%0D")
      .replacingOccurrences(of: "\n", with: "%0A").replacingOccurrences(of: "\"", with: "%22")
  }
}

/// The fields of an upload, as the Flutter app sends them (`foreground_upload.service.dart`).
enum UploadFields {
  /// `name` is what the photo uploads with.
  static func photo(_ original: OriginalPhoto, deviceId: String, videoId: RemoteId?) -> [(String, String)] {
    var fields = common(original, deviceId)
    if let videoId { fields.append(("livePhotoVideoId", "\(videoId)")) }
    // On the photo only: matched by its id, the video could be taken for the photo.
    if let metadata = metadata(original) { fields.append(("metadata", metadata)) }
    return fields
  }

  /// Hidden from the start, so that the server runs no jobs on it as on a video of its own.
  static func video(_ original: OriginalPhoto, deviceId: String) -> [(String, String)] {
    common(original, deviceId) + [("visibility", "hidden")]
  }

  /// The photo's name with the extension every moving part has.
  static func videoName(_ name: String) -> String {
    guard let dot = name.lastIndex(of: "."), dot != name.startIndex else { return name + ".MOV" }
    return name[..<dot] + ".MOV"
  }

  private static func common(_ original: OriginalPhoto, _ deviceId: String) -> [(String, String)] {
    let photo = original.photo
    return [
      // Asked for by servers before 3.0.
      ("deviceAssetId", photo.key.localIdentifier), ("deviceId", deviceId),
      ("fileCreatedAt", timestamp(photo.version.createdAt)),
      ("fileModifiedAt", timestamp(photo.modifiedAt ?? photo.version.createdAt)),
      ("isFavorite", photo.isFavorite ? "true" : "false"), ("duration", "\(photo.durationMs ?? 0)"),
    ]
  }

  private static func metadata(_ original: OriginalPhoto) -> String? {
    guard let cloudId = original.cloudId else { return nil }
    let photo = original.photo
    var value = ["iCloudId": cloudId, "createdAt": timestamp(photo.version.createdAt)]
    value["adjustmentTime"] = photo.version.adjustedAt.map(timestamp)
    value["latitude"] = photo.latitude.map { "\($0)" }
    value["longitude"] = photo.longitude.map { "\($0)" }
    let item: [String: Any] = ["key": "mobile-app", "value": value]
    let data = try? JSONSerialization.data(withJSONObject: [item], options: [.sortedKeys, .withoutEscapingSlashes])
    return data.map { String(decoding: $0, as: UTF8.self) }
  }

  /// To the second, as the Flutter app knows dates: what is matched by iCloud id is compared to the second.
  static func timestamp(_ millis: Int64) -> String {
    let seconds = min(max(Int64((Double(millis) / 1000).rounded(.down)), earliest), latest)
    let days = Int64((Double(seconds) / 86_400).rounded(.down)), second = seconds - days * 86_400
    // Days to a date by arithmetic: Foundation's calendar is another one before 1582.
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
