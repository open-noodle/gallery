@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Security
import Synchronization
import Testing

/// What the device keeps and what can go wrong while it does: the keychain, the log, the text of things.
@Suite(.timeLimit(.minutes(3)))
struct AttackDeviceTests {
  // MARK: The certificate

  private func name(_ identity: SecIdentity?) -> String? {
    guard let identity else { return nil }
    var certificate: SecCertificate?
    SecIdentityCopyCertificate(identity, &certificate)
    return certificate.flatMap { SecCertificateCopySubjectSummary($0) as String? }
  }

  /// Importing one for another server takes two writes; whichever fails, or is the last before the process ends, no server is
  /// shown a certificate that was not chosen for it.
  @Test(arguments: [1, 2, 3, 4, 5], [VaultError.locked, .full, .failed(-1)])
  func noServerIsShownTheCertificateOfAnother(_ step: Int, _ error: VaultError) async throws {
    let vault = MemoryVault()
    let settings = try NetworkSettings(vault)
    let certificates = ClientCertificates(vault, settings)
    #expect(try certificates.importFile("https://a.test:443", TestIdentity.alice.pkcs12, TestIdentity.password))
    #expect(name(certificates.identity("a.test", 443)) == "alice")
    vault.beforeCall { call, _ in if call == step { throw error } }
    _ = try? certificates.importFile("https://b.test:443", TestIdentity.bob.pkcs12, TestIdentity.password)
    vault.beforeCall(nil)
    for now in [certificates, ClientCertificates(vault, try NetworkSettings(vault))] {
      #expect([nil, "alice"].contains(name(now.identity("a.test", 443))), "\(step)")
      #expect([nil, "bob"].contains(name(now.identity("b.test", 443))), "\(step)")
    }
  }

  @Test(arguments: [1, 2, 3], [VaultError.locked, .failed(-1)])
  func aCertificateThatWasRemovedIsNotShownAgain(_ step: Int, _ error: VaultError) async throws {
    let vault = MemoryVault()
    let settings = try NetworkSettings(vault), certificates = ClientCertificates(vault, settings)
    _ = try certificates.importFile("https://a.test:443", TestIdentity.alice.pkcs12, TestIdentity.password)
    vault.beforeCall { call, _ in if call == step { throw error } }
    let removed = (try? certificates.remove()) != nil
    vault.beforeCall(nil)
    for now in [certificates, ClientCertificates(vault, try NetworkSettings(vault))] {
      if removed { #expect(now.identity("a.test", 443) == nil) }
    }
  }

  // MARK: The log

  static let secret = #"pa"ss wörd/+&=ä-0123"#

  /// A secret in the forms other code gives it: in a URL, in JSON, in a header, over two lines.
  @Test(arguments: [
    secret, "pa%22ss%20w%C3%B6rd%2F%2B%26%3D%C3%A4-0123", "pa%22ss+w%C3%B6rd%2F%2B%26%3D%C3%A4-0123", #"pa\"ss wörd/+&=ä-0123"#, #"pa\"ss wörd\/+&=ä-0123"#,
    #"pa\"ss wörd/+&=ä-0123"#, "pa%22ss%20w%c3%b6rd%2f%2b%26%3d%c3%a4-0123", Data(secret.utf8).base64EncodedString(),
  ])
  func aSecretIsTakenOutInTheFormsOthersGiveIt(_ form: String) {
    let redactor = Redactor()
    redactor.remember(Self.secret)
    let out = redactor.redact("before \(form) after")
    #expect(out == "before <redacted> after", "\(out)")
  }

  @Test func aHeaderWithAnyNameIsTakenOutOnceItIsTyped() {
    let redactor = Redactor()
    for (name, value) in [("CF-Access-Client-Id", "abc"), ("X.Odd~Name", "y z"), ("A", "1"), ("X-(.*)", "$1")] { redactor.rememberHeader(name, value) }
    for line in [
      "CF-Access-Client-Id: abc", #""cf-access-client-id" : "abc""#, "cf-access-client-id=abc&x", "X.Odd~Name: y z", "A: 1", "X-(.*): $1",
      "headers: [CF-Access-Client-Id: abc, A: 1]", #"{"A":"1"}"#,
    ] {
      let out = redactor.redact(line)
      #expect(out.contains("<redacted>") && !out.contains("abc") && !out.contains("y z"), "\(out)")
    }
  }

  /// What the system's own errors hold: URLs, hosts, certificates, errors in errors.
  @Test func theTextOfASystemErrorNamesNoServer() async throws {
    let folder = Folder(), redactor = Redactor()
    redactor.remember("nas.secret-home.example")
    let log = FileLog(folder: folder.url, redactor: redactor)
    let url = URL(string: "https://me:hunter2@nas.secret-home.example:8443/hidden/api/x?key=s3cr3t#frag")!
    let inner = NSError(domain: "kCFErrorDomainCFNetwork", code: -1202, userInfo: [
      "NSErrorFailingURLStringKey": url.absoluteString, "_kCFStreamErrorCodeKey": -9807, NSLocalizedDescriptionKey: "The certificate for nas.secret-home.example is invalid",
      "NSErrorPeerCertificateChainKey": ["<cert(0x1) s: nas.secret-home.example i: Home CA>"],
    ])
    let outer = NSError(domain: NSURLErrorDomain, code: -1202, userInfo: [
      NSUnderlyingErrorKey: inner, NSURLErrorFailingURLErrorKey: url, "_NSURLErrorRelatedURLSessionTaskErrorKey": ["LocalDataTask <6F1>.<1>"],
      NSDebugDescriptionErrorKey: "line\n\(url)\r\nAuthorization: Basic aHVudGVyMg==\nCookie: a=s3cr3t",
    ])
    struct Wrapper: Error { let cause: any Error }
    for error in [outer as any Error, Wrapper(cause: outer), AppError.bug(Wrapper(cause: outer))] { log.error("x", "failed: \(error)", error) }
    let text = String(decoding: await log.export(about: []), as: UTF8.self)
    for word in ["hunter2", "secret-home", "s3cr3t", "hidden", "aHVudGVyMg", "8443"] { #expect(!text.contains(word), "\(word): \(text)") }
  }

  @Test func aFailedRequestIsLoggedWithoutItsServerPathOfTheServerQueryOrSecrets() async throws {
    let folder = Folder(), redactor = Redactor()
    let log = FileLog(folder: folder.url, redactor: redactor)
    log.setLevel(.debug)
    let wire = Wire(ClientIdentity(version: "1", deviceModel: "m"), log, nil, FakeNetwork(), anchors: .init()) { _ in }
    let base = try #require(ServerURL("http://me:hunter2@127.0.0.1:1/hidden-place/api"))
    redactor.remember(base)
    let scope = RequestScope(server: base, headers: [CustomHeader("X-Odd", "oddvalue")], token: "tok3n")
    _ = try? await wire.send(Outgoing(url: base.appending(["x"], query: [("key", ["s3cr3t"])]).clean, scope: scope))
    let text = String(decoding: await log.export(about: []), as: UTF8.self)
    #expect(text.contains("GET") && text.contains("/api/x"))
    for word in ["hunter2", "127.0.0.1", "hidden-place", "s3cr3t", "oddvalue", "tok3n"] { #expect(!text.contains(word), "\(word): \(text)") }
  }

  /// Each is tried where words begin, not from every letter.
  @Test(.timeLimit(.minutes(1)), arguments: ["a.", "a-", "0:", "::", "a=", "key=", "\"", "://", "a://", "host ", "aA0", "1.", "cookie", " "])
  func aLongLineOfAnyKindIsRedactedInTheEnd(_ piece: String) {
    let redactor = Redactor()
    redactor.rememberHeader("X-Odd", "value")
    redactor.remember("a.a.a.a.a")
    #expect(!redactor.redact(String(repeating: piece, count: 20_000)).contains("key=key"))
  }

  /// One line is one entry: what came from outside makes no second one that looks like ours.
  @Test func aLineBreakInAMessageMakesNoEntryOfItsOwn() async throws {
    let folder = Folder()
    let log = FileLog(folder: folder.url, redactor: Redactor())
    log.error("x", "first\n2026-12-01T10:00:00Z E session: the server ended the session\r\n2026-12-01T10:00:00Z E y: z\u{2028}2026-12-01T10:00:00Z E q: r")
    let lines = await log.read(limit: 10)
    #expect(lines.filter { $0.hasPrefix("2026-12-01T10:00:00Z") }.isEmpty, "\(lines)")
  }

  // MARK: The text of things

  @Test func printingOrDumpingWhatHoldsASecretShowsNone() throws {
    let base = try #require(ServerURL("https://me:hunter2@nas.example/api"))
    let scope = RequestScope(server: base, headers: [CustomHeader("X", "hunter2")], token: "hunter2")
    let held: [Any] = [
      base, ServerAddress.parse("https://me:hunter2@nas.example") as Any, scope, Outgoing(url: base, body: Data("hunter2".utf8), scope: scope),
      Discovered.found(base), Discovered.elsewhere(base),
      SessionManager.Current(
        session: Session(account: AccountKey(userId: .number(1), local: "a"), generation: 1),
        secret: SessionSecret(endpoint: base.text, token: "hunter2", user: .init(name: "", email: ""))
      ),
      SignInTransport(
        Wire(ClientIdentity(version: "1", deviceModel: "m"), FileLog(folder: Folder().url, redactor: Redactor()), nil, FakeNetwork(), anchors: .init()) { _ in },
        FakeNetwork(), base, headers: [CustomHeader("X", "hunter2")], token: "hunter2", cookies: nil, guardian: .none
      ),
    ]
    for one in held {
      var dumped = ""
      dump(one, to: &dumped, maxDepth: 6)
      for text in ["\(one)", String(reflecting: one), dumped] { #expect(!text.contains("hunter2"), "\(type(of: one)): \(text)") }
    }
  }

  // MARK: The marker

  @Test(arguments: [VaultError.locked, .full, .failed(-1)])
  func aMarkerThatCannotBeWrittenOrAKeychainThatCannotBeWipedStopsTheStart(_ error: VaultError) throws {
    struct Broken: SecretVault {
      let error: VaultError
      func read(_: String) throws -> Data? { Data("old token".utf8) }
      func write(_: String, _: Data) throws {}
      func delete(_: String) throws {}
      func wipe() throws { throw error }
    }
    let folder = Folder(), marker = folder.url.appendingPathComponent("connection/installed")
    #expect(throws: error) { try InstallMarker.check(marker, Broken(error: error)) }
    #expect(!FileManager.default.fileExists(atPath: marker.path))
    let vault = MemoryVault()
    vault["session"] = Data("old token".utf8)
    // A file where the folder has to be.
    try Data().write(to: folder.url.appendingPathComponent("connection"))
    #expect(throws: (any Error).self) { try InstallMarker.check(marker, vault) }
    #expect(vault.names.isEmpty)
  }

  @Test func theKeychainItemStaysOnThisDeviceAndOutOfICloud() throws {
    let source = try String(contentsOf: Self.sources.appendingPathComponent("CoreHTTP/Vault.swift"), encoding: .utf8)
    // The locked folder's PIN, kept only when Face ID is asked for (30): behind the current faces, while a passcode is set, on
    // this device and never synced.
    let pin = try String(contentsOf: Self.sources.appendingPathComponent("FeatureLocked/PinKeeper.swift"), encoding: .utf8)
    let writers = ["CoreHTTP/Vault.swift", "FeatureLocked/PinKeeper.swift"]
    let others = try FileManager.default.subpathsOfDirectory(atPath: Self.sources.path).filter { file in
      file.hasSuffix(".swift") && !writers.contains { file.hasSuffix($0) }
    }
    #expect(source.contains("kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly") && source.contains("kSecAttrSynchronizable: false"))
    #expect(pin.contains("kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly") && pin.contains("kSecAttrSynchronizable: false"))
    #expect(pin.contains(".biometryCurrentSet") && !pin.contains("kSecAttrSynchronizable: true"))
    for file in others {
      let text = try String(contentsOf: Self.sources.appendingPathComponent(file), encoding: .utf8)
      #expect(!text.contains("SecItemAdd") && !text.contains("SecItemUpdate") && !text.contains("kSecAttrSynchronizable"), "\(file)")
    }
  }

  static let sources: URL = {
    var root = URL(fileURLWithPath: #filePath)
    for _ in 1...3 { root.deleteLastPathComponent() }
    return root.appendingPathComponent("Sources")
  }()
}

extension TestIdentity {
  static let alice = try! TestIdentity.make("alice")
  static let bob = try! TestIdentity.make("bob")
}
