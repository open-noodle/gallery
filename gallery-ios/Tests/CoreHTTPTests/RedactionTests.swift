import CoreAPI
import Foundation
import Testing
@testable import CoreHTTP

struct RedactionTests {
  static let token = "qE7mZk2Rv9XpLw4TnBsYdH6cUgJ3aFoM8iKeQx1Ztv0"

  @Test(arguments: [
    "Authorization: Bearer \(token)", "authorization=Basic dXNlcjpwYXNz", "Cookie: immich_access_token=\(token); immich_auth_type=password",
    "x-immich-user-token: \(token)", "x-api-key: \(token)", #"{"accessToken":"\#(token)","userId":"1"}"#,
    #"{"email":"a","password":"hunter2 with spaces"}"#, "pinCode=123456", "GET /api/assets?key=abcDEF123&size=preview",
    "retrying with Bearer hunter2", "somebody logged \(token) here",
  ])
  func tokensAndPasswordsDoNotSurvive(_ text: String) {
    let out = Redactor().redact(text)
    for secret in [Self.token, "hunter2", "spaces", "dXNlcjpwYXNz", "123456", "abcDEF123"] { #expect(!out.contains(secret), "\(out)") }
    #expect(out.contains("<redacted>"))
  }

  @Test(arguments: [
    "https://photos.example.org/api/server/ping", "http://192.168.1.20:2283/api", "immich://asset?id=1&host=photos.example.org",
    #"Unable to resolve host "photos.example.org": No address"#, "Failed to connect to photos.example.org/192.168.1.20:2283",
    "failed to connect to /192.168.1.20 (port 2283)", "Hostname photos.example.org not verified", "timeout: photos.example.org:2283",
    "connect [2001:db8::1]:2283 and fe80::1:2:3%wlan0",
    "Error Domain=NSURLErrorDomain Code=-1004 UserInfo={NSErrorFailingURLStringKey=https://photos.example.org/api, NSErrorFailingURLKey=https://photos.example.org/api}",
  ])
  func serverAddressesDoNotSurvive(_ text: String) {
    let out = Redactor().redact(text)
    for secret in ["example", "192.168", "2001:db8", "fe80"] { #expect(!out.contains(secret), "\(out)") }
  }

  @Test func aRememberedAddressIsRemovedInAnyFormLongestFirst() {
    let r = Redactor()
    r.remember("photos")
    r.remember("photos.example.org")
    #expect(r.redact("at PHOTOS.example.org and photos") == "at <redacted> and <redacted>")
    r.remember("a")
    #expect(r.redact("banana") == "banana")
  }

  @Test(arguments: [
    "GET /api/assets/0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9/thumbnail 200 34 ms", "Fatal error in SessionManager.swift:82",
    "2026-12-01T10:11:12.345Z synced 1,234 of 5,000 assets in 12:34:56", "iOS 27.2.1, version 0.1.0 build 12",
    "checksum 2jmj7l5rSw0yVb/vlWAYkK/YBwk=", "Uploaded 1 assets in 1.2s", "at 12:34:56", "0:00:01.500000", "deadbeef", "X-Debug-Level: 1",
  ])
  func whatALogIsForSurvives(_ text: String) {
    let r = Redactor()
    r.rememberHeader("X-Debug", "1")
    #expect(r.redact(text) == text)
  }

  /// The rows of `log_service_test.dart`, "Log Service Redaction".
  @Test func whatTheFlutterAppHidesIsHiddenAndTheRestOfTheLineStays() {
    let token = "Kq3Zr8WbN2xYp5aLm7cT9vQ4sD6fH1jE0gU2iO5wA8y"
    let r = Redactor()
    r.remember(token)
    r.rememberHeader("X-Proxy-Key", "cf-secret-abcdef0123")
    r.rememberHeader("X-Debug", "1")
    r.remember("immich.example.com")
    let rows: [(String, [String], String)] = [
      ("Resuming session at https://immich.example.com/api", ["example"], "Resuming session at "),
      ("GET http://nas.lan:2283/api/server/ping", ["nas.lan", "2283"], "GET "),
      ("Causing statement: INSERT INTO \"store_entity\", parameters: 11, \(token)", [token], "Causing statement: INSERT INTO \"store_entity\", parameters: 11, "),
      ("Could not enqueue task DownloadTask{headers: {X-Proxy-Key: cf-secret-abcdef0123, X-Debug: 1}, retries: 1}", ["cf-secret", "X-Debug: 1"], ", retries: 1}"),
      ("X-Proxy-Key:\tcf-secret-abcdef0123", ["cf-secret"], "X-Proxy-Key:"),
      ("Failed to connect to immich.example.com/[2001:db8::5]:443", ["example", "db8"], "Failed to connect to "),
      ("Failed to connect to other.example.net/2001:db8::5:443", ["example", "db8"], "Failed to connect to "),
      ("failed to connect to immich.example.com/2001:db8::5 (port 443) from /2001:db8:1234:5678:9abc:def0:1234:5678 (port 41234) after 30000ms", ["example", "db8", "9abc"], "(port 41234) after 30000ms"),
      ("Failed to connect to /[fe80::5%wlan0]:2283", ["fe80", "wlan0"], "Failed to connect to "),
      ("uri=https://alice:secret@typo.example.org/api/users/me", ["alice", "secret", "example"], "uri="),
    ]
    for (line, hidden, kept) in rows {
      let out = r.redact(line)
      for secret in hidden { #expect(!out.contains(secret), "\(line) -> \(out)") }
      #expect(out.contains(kept), "\(line) -> \(out)")
    }
  }

  /// A server can put anything in a log line.
  @Test(arguments: ["a", "a-", "a.", "a1", "aA1", "1:", "1.", "a/", "host a", "code=", "\"", "::", "[", "a.a:"])
  func theTimeToRedactGrowsWithTheText(_ shape: String) {
    let text = String(repeating: shape, count: 80_000 / shape.count)
    let clock = ContinuousClock()
    let took = clock.measure { _ = Redactor().redact(text) }
    #expect(took < .seconds(1.5), "\(shape)… took \(took)")
  }
}

struct FileLogTests {
  private struct Broken: Error, CustomStringConvertible { let description = "could not reach photos.example.org:2283" }

  private func folder() -> URL { FileManager.default.temporaryDirectory.appendingPathComponent("log-\(UUID().uuidString)") }
  private func log(_ folder: URL, _ redactor: Redactor = Redactor(), maxBytes: Int = 1_000_000) -> FileLog {
    FileLog(folder: folder, redactor: redactor, maxBytes: maxBytes, now: { Date(timeIntervalSince1970: 1_796_119_200) })
  }
  private func text(_ log: FileLog, about: [String] = []) async -> String { String(decoding: await log.export(about: about), as: UTF8.self) }

  @Test func theFileHoldsNoSecretsNotEvenFromAnError() async throws {
    let f = folder(), l = log(f)
    l.error("sync", "token \(RedactionTests.token)", Broken())
    _ = await l.read(limit: 1)
    let files = try FileManager.default.contentsOfDirectory(at: f, includingPropertiesForKeys: nil)
    let disk = try files.map { try String(contentsOf: $0, encoding: .utf8) }.joined()
    #expect(disk.hasPrefix("2026-12-01T10:00:00Z E sync: token <redacted>\nBroken: could not reach"), "\(disk)")
    #expect(!disk.contains("example") && !disk.contains(RedactionTests.token))
  }

  @Test func aSecretLearnedLaterIsRemovedOnTheWayOut() async {
    let r = Redactor(), l = log(folder(), r)
    l.info("connect", "checking nas-upstairs")
    r.remember("nas-upstairs")
    #expect(await text(l, about: ["Gallery 0.1.0 at nas-upstairs"]) == "Gallery 0.1.0 at <redacted>\n2026-12-01T10:00:00Z I connect: checking <redacted>\n")
    #expect(await l.read(limit: 5) == ["2026-12-01T10:00:00Z I connect: checking <redacted>"])
  }

  @Test func theLogKeepsItsNewestLinesWithinTwoFiles() async {
    let l = log(folder(), maxBytes: 200)
    for i in 0..<50 { l.info("t", "line \(i)") }
    let all = await text(l)
    #expect(all.contains("line 49") && !all.contains("line 0\n") && all.count < 600)
    #expect(await l.read(limit: 2).map { $0.suffix(7) } == ["line 48", "line 49"])
    await l.clear()
    #expect(await text(l).isEmpty)
  }

  @Test func theLevelDecides() async {
    let l = log(folder())
    l.write(.debug, "t", "quiet", nil)
    l.setLevel(.debug)
    l.write(.debug, "t", "loud", nil)
    l.setLevel(.error)
    l.warning("t", "quiet")
    #expect(await l.read(limit: 9).map { $0.suffix(4) } == ["loud"])
  }

  @Test func aLogThatCannotBeWrittenDoesNotThrow() async throws {
    let file = folder()
    try Data().write(to: file)
    let l = log(file)
    l.info("t", "m")
    #expect(await l.read(limit: 1).isEmpty)
  }
}
