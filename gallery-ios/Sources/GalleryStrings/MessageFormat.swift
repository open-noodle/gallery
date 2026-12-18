import Foundation

/// The part of ICU MessageFormat the translations use: arguments, number, plural, selectordinal, select, nesting and
/// quotes. iOS has no public formatter for these messages.
struct Message: Sendable {
  indirect enum Piece: Sendable {
    case text(String)
    case argument(String)
    case number(String)
    /// The number of the plural around it.
    case pound
    case plural(String, ordinal: Bool, exact: [Int: [Piece]], forms: [String: [Piece]])
    case select(String, [String: [Piece]])
  }

  let pieces: [Piece]

  /// Nil for a pattern that is no message.
  init?(_ pattern: String) {
    var parser = Parser(text: Array(pattern))
    guard let pieces = parser.message(depth: 0, inPlural: false), parser.at == parser.text.count else { return nil }
    self.pieces = pieces
  }

  func format(_ arguments: [String: Argument], _ rules: PluralRules, _ locale: Locale) -> String {
    var out = ""
    write(pieces, arguments, rules, locale, pound: nil, to: &out)
    return out
  }

  private func write(
    _ pieces: [Piece], _ arguments: [String: Argument], _ rules: PluralRules, _ locale: Locale, pound: Int?, to out: inout String
  ) {
    for piece in pieces {
      switch piece {
      case let .text(t): out += t
      case .pound: out += pound.map { Self.number($0, locale) } ?? "#"
      case let .argument(name), let .number(name):
        switch arguments[name] {
        case let .text(t)?: out += t
        case let .number(n)?: out += Self.number(n, locale)
        // A missing argument stays visible.
        case nil: out += "{\(name)}"
        }
      case let .plural(name, ordinal, exact, forms):
        guard case let .number(n)? = arguments[name] else { out += "{\(name)}"; continue }
        let chosen = exact[n] ?? forms[rules.category(n, ordinal: ordinal)] ?? forms["other"] ?? []
        write(chosen, arguments, rules, locale, pound: n, to: &out)
      case let .select(name, options):
        let key: String? = switch arguments[name] {
        case let .text(t)?: t
        case let .number(n)?: String(n)
        case nil: nil
        }
        write(key.flatMap { options[$0] } ?? options["other"] ?? [], arguments, rules, locale, pound: pound, to: &out)
      }
    }
  }

  private static func number(_ n: Int, _ locale: Locale) -> String { n.formatted(.number.locale(locale)) }

  private struct Parser {
    let text: [Character]
    var at = 0

    private var now: Character? { at < text.count ? text[at] : nil }
    private mutating func skipSpace() { while now?.isWhitespace == true { at += 1 } }

    /// Up to the closing brace (not taken), or to the end at depth 0.
    mutating func message(depth: Int, inPlural: Bool) -> [Piece]? {
      guard depth < 12 else { return nil }
      var out: [Piece] = []
      var run = ""
      func flush() { if !run.isEmpty { out.append(.text(run)); run = "" } }
      while let c = now {
        switch c {
        case "'":
          at += 1
          if now == "'" { run.append("'"); at += 1; continue }
          // A quote starts quoted text only before what it would protect; elsewhere it is an apostrophe.
          guard let next = now, next == "{" || next == "}" || (inPlural && next == "#") else { run.append("'"); continue }
          while let q = now {
            at += 1
            if q == "'" {
              if now == "'" { run.append("'"); at += 1; continue }
              break
            }
            run.append(q)
          }
        case "{":
          flush()
          at += 1
          guard let piece = argument(depth: depth) else { return nil }
          out.append(piece)
        case "}":
          if depth == 0 { return nil }
          flush()
          return out
        case "#" where inPlural:
          flush()
          out.append(.pound)
          at += 1
        default:
          run.append(c)
          at += 1
        }
      }
      flush()
      return depth == 0 ? out : nil
    }

    private mutating func word() -> String? {
      skipSpace()
      let from = at
      while let c = now, !c.isWhitespace, !"{},'#<>".contains(c) { at += 1 }
      let w = String(text[from..<at])
      skipSpace()
      return w.isEmpty ? nil : w
    }

    private mutating func take(_ c: Character) -> Bool {
      skipSpace()
      guard now == c else { return false }
      at += 1
      return true
    }

    private mutating func argument(depth: Int) -> Piece? {
      guard let name = word() else { return nil }
      if take("}") { return .argument(name) }
      guard take(","), let kind = word() else { return nil }
      switch kind {
      case "number":
        if take("}") { return .number(name) }
        // A style would be one we do not know how to draw.
        return nil
      case "plural", "selectordinal":
        guard take(","), let options = options(depth: depth, inPlural: true) else { return nil }
        var exact: [Int: [Piece]] = [:], forms: [String: [Piece]] = [:]
        for (key, pieces) in options {
          if key.hasPrefix("=") {
            guard let n = Int(key.dropFirst()) else { return nil }
            exact[n] = pieces
          } else if ["zero", "one", "two", "few", "many", "other"].contains(key) {
            forms[key] = pieces
          } else { return nil }
        }
        return forms["other"] == nil ? nil : .plural(name, ordinal: kind == "selectordinal", exact: exact, forms: forms)
      case "select":
        guard take(","), let options = options(depth: depth, inPlural: false) else { return nil }
        let all = Dictionary(options, uniquingKeysWith: { _, last in last })
        return all["other"] == nil ? nil : .select(name, all)
      default: return nil
      }
    }

    private mutating func options(depth: Int, inPlural: Bool) -> [(String, [Piece])]? {
      var out: [(String, [Piece])] = []
      while !take("}") {
        guard let key = word(), take("{"), let pieces = message(depth: depth + 1, inPlural: inPlural), take("}") else { return nil }
        out.append((key, pieces))
      }
      return out
    }
  }
}

/// What a message is given.
public enum Argument: Hashable, Sendable, ExpressibleByStringLiteral, ExpressibleByIntegerLiteral {
  case text(String)
  case number(Int)
  public init(stringLiteral value: String) { self = .text(value) }
  public init(integerLiteral value: Int) { self = .number(value) }
}

/// Categories per number, generated from CLDR (tools/strings.mjs).
struct PluralRules: Sendable {
  private let cardinal: [Character]
  private let ordinal: [Character]

  init(_ tables: [String]) {
    cardinal = Array(tables.first ?? "")
    ordinal = Array(tables.last ?? "")
  }

  func category(_ n: Int, ordinal wantsOrdinal: Bool) -> String {
    let table = wantsOrdinal ? ordinal : cardinal
    guard table.count == 2001 else { return "other" }
    let m = Int(n.magnitude)
    let letter = m > 0 && m % 1_000_000 == 0 ? table[2000] : m < 2000 ? table[m] : table[1000 + m % 1000]
    return ["z": "zero", "o": "one", "t": "two", "f": "few", "m": "many"][letter] ?? "other"
  }
}
