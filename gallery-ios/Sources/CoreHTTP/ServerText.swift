import Foundation

/// What a server says, where screens show it: no control characters, nothing that turns the direction of text, not too much.
package enum ServerText {
  /// A name.
  package static func line(_ text: String?) -> String { clean(text, limit: 200, keeps: 0) }

  /// Why it refused, or a greeting.
  package static func lines(_ text: String?) -> String? { text.map { clean($0, limit: 500, keeps: 1) } }

  package static func clean(_ text: String?, limit: Int, keeps breaks: Int) -> String {
    var out = "", line = 0, marks = 0
    for scalar in (text ?? "").unicodeScalars.prefix(limit * 8) {
      switch scalar.properties.generalCategory {
      case .control, .lineSeparator, .paragraphSeparator:
        line += 1
        if line <= breaks { out.unicodeScalars.append("\n") } else if line == breaks + 1 { out.unicodeScalars.append(" ") }
        continue
      case .format:
        // Joins letters in some scripts and the parts of some emoji.
        guard scalar == "\u{200C}" || scalar == "\u{200D}" else { continue }
      case .privateUse, .unassigned, .surrogate: continue
      case .nonspacingMark, .spacingMark, .enclosingMark:
        // More than any script needs reach over what stands around them.
        marks += 1
        if marks > 8 { continue }
      default: marks = 0
      }
      line = 0
      out.unicodeScalars.append(scalar)
    }
    return String(out.trimmingCharacters(in: .whitespacesAndNewlines).prefix(limit))
  }
}
