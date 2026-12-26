import CoreAPI
import CoreModel
import CryptoKit
import Foundation
@testable import ShareHandOver
import Testing

// The upload extension's files and decisions. Each rule is broken once.

private let anna = AccountKey(userId: RemoteId("00000000-0000-0001-0000-000000000001")!, local: "a")
private let ben = AccountKey(userId: RemoteId("00000000-0000-0001-0000-000000000002")!, local: "b")
private let video = RemoteId("00000000-0000-4000-8000-000000000009")!
private let sha = String(repeating: "ab", count: 20)

private let version = DeviceVersion(adjustedAt: 5, createdAt: 1_700_000_000_000, width: 4032, height: 3024, resourceName: "IMG_0001.HEIC")

private func rules(
  account: AccountKey = anna, everything: Bool = false, albums: [String] = ["trip"], excluded: [String] = ["screens"],
  photos: Bool = false, videos: Bool = false, known: [String] = []
) -> UploadRules {
  UploadRules(
    account: account, generation: 7, endpoint: "https://photos.example.org/api", deviceId: "device", everything: everything, albums: albums,
    excluded: excluded, photosOnCellular: photos, videosOnCellular: videos, since: Data([1, 2]), known: known, fetchesFromCloud: true,
    writtenAt: 100
  )
}

private func record(
  _ id: String = UUID().uuidString, account: AccountKey = anna, device: String = "photo/1", part: JobPart = .photo, sha1: String? = sha,
  createdAt: Int64 = 1_000
) -> UploadJobRecord {
  UploadJobRecord(
    id: id, account: account, generation: 7, device: DeviceKey(device), version: version, part: part, sha1: sha1, createdAt: createdAt
  )
}

private let grant = ShareGrant(
  account: anna, generation: 7, endpoint: "https://photos.example.org/api", server: "photos.example.org", user: "anna", deviceId: "device",
  language: nil
)
private let key = ShareKey(id: "k", secret: "upload-only", headers: [CustomHeader("x-proxy", "yes")])

private final class Place: Sendable {
  let url = FileManager.default.temporaryDirectory.appendingPathComponent("upload-jobs-\(UUID().uuidString)")
  var folder: UploadJobsFolder { UploadJobsFolder(url) }
  deinit { try? FileManager.default.removeItem(at: url) }
}

struct UploadRulesTests {
  @Test func theyAreReadAsTheyWereWritten() throws {
    let place = Place()
    #expect(place.folder.rules() == nil)
    try place.folder.write(rules())
    #expect(place.folder.rules() == rules())
    try place.folder.clearRules()
    #expect(place.folder.rules() == nil)
  }

  @Test func anotherFormatIsNoRules() throws {
    let place = Place()
    var newer = rules()
    newer.format = UploadRules.currentFormat + 1
    try place.folder.write(newer)
    #expect(place.folder.rules() == nil)
  }

  @Test func theStricterNetworkSwitchWins() {
    #expect(rules(photos: false, videos: false).preventsExpensiveNetwork)
    #expect(rules(photos: true, videos: false).preventsExpensiveNetwork)
    #expect(rules(photos: false, videos: true).preventsExpensiveNetwork)
    #expect(!rules(photos: true, videos: true).preventsExpensiveNetwork)
  }

  @Test func clearingRulesForgetsHowFarTheExtensionLooked() throws {
    let place = Place()
    try place.folder.write(rules())
    try place.folder.write(UploadJobsState(rulesWrittenAt: 100, generation: 7, token: Data([3])))
    try place.folder.clearRules()
    #expect(place.folder.state() == nil)
  }
}

struct UploadJobsFolderTests {
  @Test func theEmptyChecksumIsThatOfNoBytes() {
    #expect(Insecure.SHA1.hash(data: Data()).map { String(format: "%02x", $0) }.joined() == JobPlan.emptyChecksum)
  }

  @Test func aRecordWithoutOutcomeHoldsItsVersionForADay() throws {
    let place = Place(), mine = record(createdAt: 1_000)
    try place.folder.add(mine)
    try place.folder.add(record(account: ben, device: "photo/2"))
    try place.folder.add(record(device: "photo/3", part: .download))
    #expect(place.folder.pending(anna, now: 1_000 + UploadJobRecord.patience - 1) == [mine.versionId])
    #expect(place.folder.pending(anna, now: 1_000 + UploadJobRecord.patience).isEmpty)
  }

  @Test func anOutcomeEndsTheWait() throws {
    let place = Place(), mine = record()
    try place.folder.add(mine)
    try place.folder.write(UploadJobOutcome(record: mine, answer: .failed, finishedAt: 2_000))
    #expect(place.folder.pending(anna, now: 2_000).isEmpty)
    #expect(place.folder.outcomes().map(\.record) == [mine])
  }

  @Test func removingAnOutcomeRemovesItsRecord() throws {
    let place = Place(), mine = record()
    try place.folder.add(mine)
    try place.folder.write(UploadJobOutcome(record: mine, answer: .cancelled, finishedAt: 2_000))
    try place.folder.removeOutcome(mine.id)
    #expect(place.folder.outcomes().isEmpty)
    #expect(place.folder.record(mine.id) == nil)
    // Twice is the same as once: a process that ended in between does it again.
    try place.folder.removeOutcome(mine.id)
  }

  @Test func onlyIdsNameFiles() throws {
    let place = Place()
    try place.folder.add(record("../rules"))
    #expect(place.folder.records().isEmpty)
    #expect(place.folder.record("../rules") == nil)
    #expect(UploadJobsFolder.isId(UUID().uuidString))
    #expect(!UploadJobsFolder.isId(UUID().uuidString.lowercased()))
  }

  @Test func anOutcomeFiledUnderAnotherIdIsNotBelieved() throws {
    let place = Place(), mine = record()
    try place.folder.write(UploadJobOutcome(record: mine, answer: .failed, finishedAt: 1))
    let other = place.url.appendingPathComponent("outcomes/\(UUID().uuidString).json")
    try FileManager.default.moveItem(at: place.url.appendingPathComponent("outcomes/\(mine.id).json"), to: other)
    #expect(place.folder.outcomes().isEmpty)
  }

  @Test func clearRemovesEverything() throws {
    let place = Place(), mine = record()
    try place.folder.write(rules())
    try place.folder.add(mine)
    try place.folder.write(UploadJobOutcome(record: mine, answer: .failed, finishedAt: 1))
    try place.folder.clear()
    #expect(place.folder.rules() == nil && place.folder.records().isEmpty && place.folder.outcomes().isEmpty)
  }
}

struct JobPlanTests {
  private func candidate(albums: Set<String>, isShared: Bool = false) -> JobCandidate {
    JobCandidate(device: DeviceKey("photo/1"), version: version, type: .image, albums: albums, isShared: isShared)
  }

  @Test func aChosenAlbumsPhotoGoes() {
    #expect(JobPlan.wants(candidate(albums: ["trip"]), rules(), pending: []))
    #expect(!JobPlan.wants(candidate(albums: ["other"]), rules(), pending: []))
  }

  @Test func anExcludedAlbumWins() {
    #expect(!JobPlan.wants(candidate(albums: ["trip", "screens"]), rules(), pending: []))
    #expect(!JobPlan.wants(candidate(albums: ["screens"]), rules(everything: true), pending: []))
  }

  @Test func everythingIsTheLibraryNotSharedAlbums() {
    #expect(JobPlan.wants(candidate(albums: []), rules(everything: true), pending: []))
    #expect(!JobPlan.wants(candidate(albums: ["family"], isShared: true), rules(everything: true), pending: []))
    #expect(JobPlan.wants(candidate(albums: ["family"], isShared: true), rules(albums: ["family"]), pending: []))
  }

  @Test func whatTheAppHasOrSendsAndWhatHasAJobDoNotGoAgain() {
    let id = UploadVersion.id(DeviceKey("photo/1"), version)
    #expect(!JobPlan.wants(candidate(albums: ["trip"]), rules(known: [id]), pending: []))
    #expect(!JobPlan.wants(candidate(albums: ["trip"]), rules(), pending: [id]))
  }

  @Test func theVersionIsAllOfIt() {
    let base = UploadVersion.id(DeviceKey("photo/1"), version)
    let others = [
      DeviceVersion(adjustedAt: nil, createdAt: version.createdAt, width: 4032, height: 3024, resourceName: "IMG_0001.HEIC"),
      DeviceVersion(adjustedAt: 5, createdAt: 1, width: 4032, height: 3024, resourceName: "IMG_0001.HEIC"),
      DeviceVersion(adjustedAt: 5, createdAt: version.createdAt, width: 3024, height: 4032, resourceName: "IMG_0001.HEIC"),
      DeviceVersion(adjustedAt: 5, createdAt: version.createdAt, width: 4032, height: 3024, resourceName: "FullSizeRender.HEIC"),
    ]
    #expect(Set(others.map { UploadVersion.id(DeviceKey("photo/1"), $0) }).count == others.count)
    #expect(!others.map { UploadVersion.id(DeviceKey("photo/1"), $0) }.contains(base))
    #expect(UploadVersion.id(DeviceKey("photo/2"), version) != base)
  }

  @Test func theJobLimitCountsWhatWasNotAcknowledged() {
    #expect(JobPlan.room(limit: 200, unacknowledged: 0) == 200)
    #expect(JobPlan.room(limit: 200, unacknowledged: 199) == 1)
    #expect(JobPlan.room(limit: 200, unacknowledged: 250) == 0)
  }

  @Test func aJobIsCancelledWhenTheAppHasItOrTheRulesAreGone() {
    let mine = record()
    #expect(!JobPlan.cancels(mine, rules()))
    #expect(JobPlan.cancels(mine, rules(known: [mine.versionId])))
    #expect(JobPlan.cancels(mine, nil))
    #expect(JobPlan.cancels(mine, rules(account: ben)))
    #expect(JobPlan.cancels(nil, rules()))
  }
}

struct JobRequestTests {
  private let identity = [("x-gallery-app", "0.1"), ("User-Agent", "immich-ios/0.1")]

  @Test func itIsTheBareFileToTheRawRoute() throws {
    let mine = record()
    let fields = JobRequest.Fields(
      fileName: "IMG 0001+.HEIC", createdAt: Date(timeIntervalSince1970: 1_700_000_000), modifiedAt: Date(timeIntervalSince1970: 1_700_000_001),
      durationMs: 1500, isFavorite: true, livePhotoVideoId: video, metadata: ["iCloudId": "abc"]
    )
    let request = try #require(JobRequest.make(mine, fields, grant: grant, key: key, identity: identity))
    let url = try #require(request.url)
    #expect(url.scheme == "https" && url.host == "photos.example.org" && url.path == "/api/assets/raw")
    let query = Dictionary(uniqueKeysWithValues: (URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []).map { ($0.name, $0.value ?? "") })
    #expect(query["filename"] == "IMG 0001+.HEIC")
    #expect(url.absoluteString.contains("IMG%200001%2B.HEIC"))
    #expect(query["fileCreatedAt"] == "2023-11-14T22:13:20.000Z")
    #expect(query["fileModifiedAt"] == "2023-11-14T22:13:21.000Z")
    #expect(query["isFavorite"] == "true" && query["duration"] == "1500")
    #expect(query["livePhotoVideoId"] == "\(video)")
    #expect(query["metadata"] == #"[{"key":"mobile-app","value":{"iCloudId":"abc"}}]"#)
    #expect(query["visibility"] == nil)
    #expect(request.httpMethod == "POST")
    #expect(request.value(forHTTPHeaderField: "x-api-key") == "upload-only")
    #expect(request.value(forHTTPHeaderField: "x-immich-checksum") == sha)
    #expect(request.value(forHTTPHeaderField: "x-proxy") == "yes")
    #expect(request.value(forHTTPHeaderField: "x-gallery-app") == "0.1")
    #expect(request.value(forHTTPHeaderField: "Content-Type") == "application/octet-stream")
    #expect(request.value(forHTTPHeaderField: "Authorization") == nil && request.value(forHTTPHeaderField: "Cookie") == nil)
    #expect(JobRequest.jobId(request) == mine.id)
  }

  @Test func aFileOnlyInICloudGoesWithoutAChecksumAndAPairedVideoHidden() throws {
    let fields = JobRequest.Fields(fileName: "IMG_0001.MOV", createdAt: Date(), modifiedAt: Date(), isHidden: true)
    let request = try #require(JobRequest.make(record(part: .pairedVideo, sha1: nil), fields, grant: grant, key: key, identity: []))
    #expect(request.value(forHTTPHeaderField: "x-immich-checksum") == nil)
    #expect(request.url?.query?.contains("visibility=hidden") == true)
  }

  @Test func onlyWhereTheShareExtensionMaySend() {
    let fields = JobRequest.Fields(fileName: "a.jpg", createdAt: Date(), modifiedAt: Date())
    for endpoint in ["http://192.168.1.2:2283/api", "https://user:secret@photos.example.org/api", "nonsense"] {
      let other = ShareGrant(account: anna, generation: 7, endpoint: endpoint, server: "", user: "", deviceId: "", language: nil)
      #expect(JobRequest.make(record(), fields, grant: other, key: key, identity: []) == nil, "\(endpoint)")
    }
  }

  @Test func aRequestWithoutARecordIdIsNobodys() {
    #expect(JobRequest.jobId(URLRequest(url: URL(string: "https://x.org/api/assets/raw?job=../../rules")!)) == nil)
    #expect(JobRequest.jobId(nil) == nil)
  }
}

struct JobAnswerTests {
  private let id = "00000000-0000-4000-8000-000000000001"

  @Test func theServersHeadersSayWhatIsThere() {
    let created = JobAnswer.read(
      succeeded: true, headers: ["X-Gallery-Asset-Id": id, "x-gallery-asset-status": "created", "x-gallery-checksum": sha.uppercased()]
    )
    #expect(created == .taken(id: id, sha1: sha, isCreated: true))
    let duplicate = JobAnswer.read(
      succeeded: true, headers: ["x-gallery-asset-id": id, "x-gallery-asset-status": "duplicate", "x-gallery-checksum": sha]
    )
    #expect(duplicate == .taken(id: id, sha1: sha, isCreated: false))
  }

  @Test func aRefusalSaysWhy() {
    #expect(JobAnswer.read(succeeded: false, headers: ["x-gallery-upload-error": "Checksum mismatch"]) == .refused("Checksum mismatch"))
  }

  @Test func anythingElseIsNoAnswer() {
    #expect(JobAnswer.read(succeeded: false, headers: nil) == .failed)
    #expect(JobAnswer.read(succeeded: true, headers: [:]) == .failed)
    // A success that is not the server's own, such as a portal's page.
    #expect(JobAnswer.read(succeeded: true, headers: ["x-gallery-asset-id": "x", "x-gallery-checksum": sha]) == .failed)
    #expect(JobAnswer.read(succeeded: true, headers: ["x-gallery-asset-id": id, "x-gallery-checksum": "abc"]) == .failed)
    #expect(JobAnswer.read(succeeded: false, headers: ["x-gallery-asset-id": id, "x-gallery-checksum": sha]) == .failed)
  }

  @Test func onlyNoAnswerIsTriedAgainAndOnlyOnce() {
    var mine = record()
    #expect(JobAnswer.isWorthRetrying(.failed, mine))
    #expect(!JobAnswer.isWorthRetrying(.refused("Quota has been exceeded!"), mine))
    mine.isRetried = true
    #expect(!JobAnswer.isWorthRetrying(.failed, mine))
  }

  @Test func bytesCountAsReadOnlyWhereTheExtensionReadTheSameOnes() {
    let taken = UploadJobOutcome.Answer.taken(id: id, sha1: sha, isCreated: true)
    #expect(UploadJobOutcome(record: record(), answer: taken, finishedAt: 1).isRead)
    #expect(!UploadJobOutcome(record: record(sha1: nil), answer: taken, finishedAt: 1).isRead)
    #expect(!UploadJobOutcome(record: record(sha1: String(repeating: "cd", count: 20)), answer: taken, finishedAt: 1).isRead)
    #expect(!UploadJobOutcome(record: record(), answer: .failed, finishedAt: 1).isRead)
  }
}
