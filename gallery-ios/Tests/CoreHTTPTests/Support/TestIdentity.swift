import Foundation
import Security

/// A certificate with its key, made by the openssl of this Mac: one kept in the repository would expire.
final class TestIdentity: @unchecked Sendable {  // SecIdentity is immutable.
  let identity: SecIdentity
  let certificate: SecCertificate
  let pkcs12: Data
  static let password = "p12 pass"

  private init(_ pkcs12: Data) throws {
    self.pkcs12 = pkcs12
    var items: CFArray?
    let options = [kSecImportExportPassphrase: Self.password, kSecImportToMemoryOnly: true] as CFDictionary
    let status = SecPKCS12Import(pkcs12 as CFData, options, &items)
    guard status == errSecSuccess, let first = (items as? [[String: Any]])?.first, let found = first[kSecImportItemIdentity as String] else {
      throw NSError(domain: NSOSStatusErrorDomain, code: Int(status))
    }
    identity = found as! SecIdentity
    var copy: SecCertificate?
    SecIdentityCopyCertificate(identity, &copy)
    certificate = copy!
  }

  /// Signs itself, for a server of these names or a user of this one.
  static func make(_ name: String, hosts: [String] = []) throws -> TestIdentity {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("identity-\(UUID().uuidString)")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: folder) }
    let config = """
      [req]
      distinguished_name=dn
      x509_extensions=v3
      prompt=no
      [dn]
      CN=\(name)
      [v3]
      basicConstraints=CA:TRUE
      extendedKeyUsage=\(hosts.isEmpty ? "clientAuth" : "serverAuth")
      \(hosts.isEmpty ? "" : "subjectAltName=" + hosts.map { "DNS:\($0)" }.joined(separator: ","))
      """
    try config.write(to: folder.appendingPathComponent("c.cnf"), atomically: true, encoding: .utf8)
    try run(folder, ["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "30", "-keyout", "k.pem", "-out", "c.pem", "-config", "c.cnf"])
    try run(folder, ["pkcs12", "-export", "-inkey", "k.pem", "-in", "c.pem", "-out", "i.p12", "-passout", "pass:\(password)"])
    return try TestIdentity(try Data(contentsOf: folder.appendingPathComponent("i.p12")))
  }

  private static func run(_ folder: URL, _ arguments: [String]) throws {
    let process = Process()
    process.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
    process.arguments = arguments
    process.currentDirectoryURL = folder
    process.standardError = Pipe()
    process.standardOutput = Pipe()
    try process.run()
    process.waitUntilExit()
    if process.terminationStatus != 0 { throw NSError(domain: "openssl", code: Int(process.terminationStatus)) }
  }
}
