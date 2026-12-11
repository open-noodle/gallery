import Foundation
import Synchronization

/// Takes tokens and server addresses out of text. `remember` adds what is known to be secret here (the token, the server's
/// host); the patterns catch what reaches a log some other way, such as the text of an error.
public final class Redactor: Sendable {
  private struct Known {
    var secrets: Set<String> = []
    var headers: [(name: String, value: String)] = []
  }

  private let known = Mutex(Known())

  public init() {}

  public func remember(_ secret: String) {
    // Anything shorter would take ordinary words out of the log.
    guard secret.count >= 4 else { return }
    known.withLock { $0.secrets.formUnion(Self.forms(secret)) }
  }

  /// Host, proxy password and path.
  public func remember(_ server: ServerURL) {
    let path = server.path.split(separator: "/").filter { $0 != "api" }.joined(separator: "/")
    [server.host, server.password, path].forEach(remember)
  }

  /// As it is, and as URLs, JSON and headers write it.
  private static func forms(_ secret: String) -> Set<String> {
    var forms: Set = [secret, Data(secret.utf8).base64EncodedString()]
    let encoded = ServerURL.encode(secret)
    forms.formUnion([encoded, encoded.replacingOccurrences(of: "%20", with: "+")])
    for options: JSONEncoder.OutputFormatting in [[], .withoutEscapingSlashes] {
      let encoder = JSONEncoder()
      encoder.outputFormatting = options
      guard let json = try? String(decoding: encoder.encode(secret), as: UTF8.self).dropFirst().dropLast() else { continue }
      forms.insert(String(json))
      forms.insert(json.utf16.map { $0 < 0x80 ? String(UnicodeScalar(UInt8($0))) : "\\u" + String(format: "%04x", $0) }.joined())
    }
    return forms
  }

  /// Also where the value is too short to be looked for everywhere.
  public func rememberHeader(_ name: String, _ value: String) {
    remember(value)
    known.withLock { $0.headers.append((name, value)) }
  }

  public func redact(_ text: String) -> String {
    let (secrets, headers) = known.withLock { ($0.secrets, $0.headers) }
    // Whole URLs before the hosts in them, or their paths would be left.
    var out = Self.url.apply(text)
    for secret in secrets.sorted(by: { $0.count > $1.count }) {
      out = out.replacingOccurrences(of: secret, with: "<redacted>", options: .caseInsensitive)
    }
    for (name, value) in headers {
      let n = NSRegularExpression.escapedPattern(for: name), v = NSRegularExpression.escapedPattern(for: value)
      out = Rule(#"(?i)(?<![\w-])(\#(n)["']?\s*[:=]\s*["']?)\#(v)(?![\w-])"#, "$1<redacted>").apply(out)
    }
    for rule in Self.rules { out = rule.apply(out) }
    return out
  }

  private struct Rule: @unchecked Sendable {  // NSRegularExpression is thread safe and never changes.
    let regex: NSRegularExpression?
    let template: String

    init(_ pattern: String, _ template: String) {
      regex = try? NSRegularExpression(pattern: pattern)
      self.template = template
    }

    func apply(_ text: String) -> String {
      // A rule that does not compile must not let text through.
      guard let regex else { return "<redacted>" }
      return regex.stringByReplacingMatches(in: text, range: NSRange(text.startIndex..., in: text), withTemplate: template)
    }
  }

  private static let secretFields =
    "access_?token|refresh_?token|token|password|pass|(?:new_?)?pin_?code|secret|api_?key|key|slug|code|state|session|username"

  // A match starts only where a word does and every part has a limit: a long word must not be tried from each letter.
  private static let host = #"[\w-]{1,63}(?:\.[\w-]{1,63}){0,126}"#

  private static let url = Rule(#"(?i)\b([a-z][a-z0-9+.-]{0,30})://[^\s"'<>)\]}]+"#, "$1://<address>")

  private static let rules = [
    Rule(#"(?i)\b(authorization|proxy-authorization|cookie|set-cookie|x-api-key|x-immich-[\w-]+)(["']?\s*[:=]\s*)[^\r\n]+"#, "$1$2<redacted>"),
    Rule(#"(?i)\b(bearer|basic)\s+[\w+/=.~-]+"#, "$1 <redacted>"),
    Rule(#"(?i)(["'?&\s{,(]|^)(\#(secretFields))(["']?\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s"'&,})\]]+)"#, "$1$2$3<redacted>"),
    Rule(#"(?i)\b(host(?:name)?)(\s+"?)[\w-]+(?:\.[\w-]+)*(?=["\s:,/]|$)(?!\s+(?:is|was|name)\b)"#, "$1$2<address>"),
    Rule(#"(?<![\w.-])\#(host)/(?=\d{1,3}(?:\.\d{1,3}){3})"#, ""),
    Rule(#"(?i)(?<![\w.-])\#(host)/(?=\[?(?:(?:[0-9a-f]{0,4}:){3,7}|[0-9a-f]{1,4}::))"#, ""),
    Rule(#"(?<![\d.])\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?(?![\d.])"#, "<address>"),
    Rule(#"(?i)\[?(?<![\w:])(?:[0-9a-f]{0,4}:){3,7}[0-9a-f]{0,4}(?:%\w+)?(?![\w:])]?(?::\d+)?"#, "<address>"),
    // Shortened to two colons, which a time of day never has in a row.
    Rule(#"(?i)\[?(?<![\w:])(?:[0-9a-f]{1,4}::[0-9a-f]{0,4}|::[0-9a-f]{1,4})(?:%\w+)?(?![\w:])]?(?::\d+)?"#, "<address>"),
    // A host with a port, but not "File.swift:12" in a stack trace.
    Rule(#"(?i)(?<![\w.-])(?!\w[\w$.-]{0,250}\.(?:swift|m|mm|c|h|cpp):)[\w-]{1,63}(?:\.[\w-]{1,63}){1,126}:\d{2,5}\b"#, "<address>"),
    // Anything long that mixes cases and digits: tokens, keys, certificates.
    Rule(#"(?<![\w+/=-])(?=[\w+/-]*\d)(?=[\w+/-]*[a-z])(?=[\w+/-]*[A-Z])[\w+/-]{32,}=*"#, "<redacted>"),
  ]
}
