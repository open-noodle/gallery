@testable import CoreBackup
import CoreAPI
@testable import CoreHTTP
import CoreModel
import Foundation
import ShareHandOver
import Testing

/// The fields of an upload, as today's app sends them (`foreground_upload.service.dart`, `background_upload.service.dart`).
struct FormTests {
  private func photo(
    name: String = "IMG_0001.HEIC", modified: Int64? = 1_700_000_500_900, adjusted: Int64? = nil, cloud: String? = nil,
    duration: Int64? = nil,
    favorite: Bool = false, place: (Double, Double)? = nil
  ) -> OriginalPhoto {
    var photo = DevicePhoto(
      key: DeviceKey("A-1/L0/001"), name: name, extension: ".heic", type: duration == nil ? .image : .video,
      playbackStyle: duration == nil ? .image : .video, isShared: false,
      version: DeviceVersion(
        adjustedAt: adjusted, createdAt: 1_700_000_000_750, width: 4, height: 3, resourceName: "IMG_0001.HEIC")
    )
    photo.modifiedAt = modified
    photo.isFavorite = favorite
    photo.durationMs = duration
    photo.latitude = place?.0
    photo.longitude = place?.1
    return OriginalPhoto(photo: photo, cloudId: cloud)
  }

  private func fields(_ fields: [(String, String)]) -> [String: String] { Dictionary(uniqueKeysWithValues: fields) }

  @Test func thePhotosFields() {
    let sent = fields(UploadFields.photo(photo(favorite: true), deviceId: "device", videoId: nil))
    #expect(sent == [
        "deviceAssetId": "A-1/L0/001", "deviceId": "device", "fileCreatedAt": "2023-11-14T22:13:20.000Z",
        "fileModifiedAt": "2023-11-14T22:21:40.000Z",
      "isFavorite": "true", "duration": "0",
    ])
  }

  @Test func aVideosDurationIsInMilliseconds() {
    #expect(fields(UploadFields.photo(photo(duration: 12_345), deviceId: "d", videoId: nil))["duration"] == "12345")
  }

  /// immich-29193.
  @Test func withoutAModificationDateItIsTheCreationDateAndNeverNow() {
    let sent = fields(UploadFields.photo(photo(modified: nil), deviceId: "d", videoId: nil))
    #expect(sent["fileModifiedAt"] == "2023-11-14T22:13:20.000Z")
  }

  @Test func theICloudIdGoesWithWhatItIsMatchedBy() throws {
    let sent = fields(
      UploadFields.photo(photo(adjusted: 1_700_000_400_000, cloud: "cloud", place: (52.5, -13.25)), deviceId: "d", videoId: nil))
    let metadata = try #require(try JSONSerialization.jsonObject(with: Data((sent["metadata"] ?? "").utf8)) as? [[String: Any]])
    #expect(metadata.count == 1 && metadata[0]["key"] as? String == "mobile-app")
    #expect(metadata[0]["value"] as? [String: String] == [
        "iCloudId": "cloud", "createdAt": "2023-11-14T22:13:20.000Z", "adjustmentTime": "2023-11-14T22:20:00.000Z",
        "latitude": "52.5",
      "longitude": "-13.25",
    ])
  }

  @Test func withoutAnICloudIdThereIsNoMetadataAndNothingIsMadeUp() throws {
    #expect(fields(UploadFields.photo(photo(place: (1, 2)), deviceId: "d", videoId: nil))["metadata"] == nil)
    let sent = fields(UploadFields.photo(photo(cloud: "cloud"), deviceId: "d", videoId: nil))
    let metadata = try #require(try JSONSerialization.jsonObject(with: Data((sent["metadata"] ?? "").utf8)) as? [[String: Any]])
    #expect(Set((metadata[0]["value"] as? [String: String] ?? [:]).keys) == ["iCloudId", "createdAt"])
  }

  @Test func theVideoIsHiddenAndHasNoMetadata() {
    let video = fields(UploadFields.video(photo(cloud: "cloud"), deviceId: "d"))
    #expect(video["visibility"] == "hidden" && video["metadata"] == nil && video["livePhotoVideoId"] == nil)
    let id = RemoteId.number(7)
    let still = fields(UploadFields.photo(photo(cloud: "cloud"), deviceId: "d", videoId: id))
    #expect(still["livePhotoVideoId"] == "\(id)" && still["metadata"] != nil && still["visibility"] == nil)
  }

  @Test(arguments: [("IMG_1.HEIC", "IMG_1.MOV"), ("a.b.jpg", "a.b.MOV"), ("DJI", "DJI.MOV"), (".hidden", ".hidden.MOV")])
  func theVideosNameIsThePhotosWithItsOwnExtension(_ name: String, _ video: String) {
    #expect(UploadFields.videoName(name) == video)
  }

  @Test(arguments: [
    (Int64(0), "1970-01-01T00:00:00.000Z"), (-1, "1969-12-31T23:59:59.000Z"), (951_782_400_999, "2000-02-29T00:00:00.000Z"),
    (-62_135_596_800_000, "0001-01-01T00:00:00.000Z"), (Int64.min, "0001-01-01T00:00:00.000Z"),
    (Int64.max, "9999-12-31T23:59:59.000Z"),
    // 1066-10-14 in the calendar of the server and of Dart, which Foundation's is not before 1582.
    (-28_502_755_200_000, "1066-10-14T00:00:00.000Z"),
  ])
  func timesAreWholeSecondsRoundedDownInTheCalendarOfTheServer(_ millis: Int64, _ text: String) {
    #expect(UploadFields.timestamp(millis) == text)
    // Found in review: what the extensions send (shares, upload jobs, their iCloud ids) was put at 1970 before it, and was in
    // Foundation's calendar.
    if millis != .min, millis != .max {
      #expect(ShareForm.timestamp(Date(timeIntervalSince1970: Double(millis) / 1000)) == text, "\(millis)")
    }
  }

  @Test func theFormHasTheFieldsTheFileAndItsEndAndTheLengthItSaid() {
    let form = UploadForm(fields: [("a", "1"), ("b", "ü")], fileName: "x.jpg", boundary: "B")
    let body = String(decoding: form.head + Data("bytes".utf8) + form.tail, as: UTF8.self)
    #expect(body == """
      --B\r\nContent-Disposition: form-data; name="a"\r\n\r\n1\r\n--B\r\nContent-Disposition: form-data; name="b"\r\n\r\nü\r\n--B\r\n\
      Content-Disposition: form-data; name="assetData"; filename="x.jpg"\r\nContent-Type: application/octet-stream\r\n\r\nbytes\r\n--B--\r\n
      """)
    #expect(form.length(of: 5) == Int64(body.utf8.count))
    #expect(form.contentType == "multipart/form-data; boundary=B")
  }

  @Test(arguments: [("a\"b", "a%22b"), ("a\r\nb", "a%0D%0Ab"), ("a\rb\nc", "a%0Db%0Ac"), ("日本.jpg", "日本.jpg")])
  func namesWithQuotesLineBreaksAndOtherScripts(_ name: String, _ quoted: String) { #expect(UploadForm.quoted(name) == quoted) }

  @Test func everyFormHasItsOwnBoundary() {
    #expect(UploadForm(fields: [], fileName: "a").contentType != UploadForm(fields: [], fileName: "a").contentType)
  }

  // What the server answers

  private func read(_ code: Int, _ body: String, isWhole: Bool = true) -> ServerAnswer {
    BackupServer.read(code, Data(body.utf8), isWhole: isWhole)
  }

  @Test func both200And201Succeed() {
    let id = RemoteId.number(1)
    #expect(read(201, #"{"id":"\#(id)","status":"created"}"#) == .taken(id, isCreated: true))
    #expect(read(200, #"{"id":"\#(id)","status":"duplicate"}"#) == .taken(id, isCreated: false))
    // Older servers.
    #expect(read(201, #"{"id":"\#(id)","duplicate":false}"#) == .taken(id, isCreated: true))
    #expect(read(201, #"{"id":"\#(id)","status":"duplicate"}"#) == .taken(id, isCreated: false))
    #expect(
      read(201, #"{"id":"\#(id)","status":"created"}"#, isWhole: false) == .taken(id, isCreated: false), "not of this upload")
  }

  @Test(arguments: ["", "{}", #"{"id":""}"#, #"{"id":"x"}"#, #"{"id":1}"#, "[]", "<html>", #"{"id":"#])
  func aHalfAnswerProvesNothing(_ body: String) { #expect(read(201, body) == .unknown) }

  @Test(arguments: [
    (401, #"{"message":"x"}"#, Refusal.unauthorized), (413, "<html>", .tooLarge), (413, #"{"message":"x"}"#, .tooLarge),
    (400, #"{"message":"Quota has been exceeded!"}"#, .quota), (507, "{}", .quota),
    (400, #"{"message":"Checksum mismatch"}"#, .mismatch),
    (400, #"{"message":"Unsupported file type x"}"#, .rejected), (400, #"{"message":["a","b"]}"#, .rejected),
    (403, "{}", .rejected),
    (422, "{}", .rejected),
  ])
  func whatTheServerDoesNotWant(_ code: Int, _ body: String, _ why: Refusal) {
    guard case .refused(why, _) = read(code, body) else { return #expect(Bool(false), "\(read(code, body))") }
  }

  @Test(arguments: [
    (408, "{}"), (429, "{}"), (500, "{}"), (502, "x"), (503, "{}"), (504, ""), (400, "Bad Request"), (307, ""), (204, ""),
    (499, ""),
  ])
  func whatIsNoOpinionAboutThePhoto(_ code: Int, _ body: String) { #expect(read(code, body) == .unknown) }

  @Test func theServersWordsAreKept() { #expect(read(400, #"{"message":["a","b"]}"#) == .refused(.rejected, "a\nb")) }
}
