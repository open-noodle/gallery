@testable import FeatureSettings
import CoreAPI
import Testing

/// Android's `SettingsTest` (`headers_settings.page.dart`), and what the log's pages read.
struct SettingsTests {
  @Test func aHeaderNeedsANameAndAValueThatCanBeSent() {
    for (header, problem) in [
      (CustomHeader("", ""), nil), (CustomHeader("CF-Access-Client-Id", "abc.access"), nil), (CustomHeader(" X-Key ", " a b "), nil),
      (CustomHeader("X-Key", ""), HeaderProblem.empty), (CustomHeader(" ", "v"), .empty), (CustomHeader("X Key", "v"), .invalid),
      (CustomHeader("X:Key", "v"), .invalid), (CustomHeader("X-Ключ", "v"), .invalid), (CustomHeader("X-Key", "a\nb"), .invalid),
      (CustomHeader("X-Key", "é"), .invalid),
    ] { #expect(HeaderProblem(header) == problem, "\(header.name)") }
  }

  @Test func whatIsKeptIsTrimmedCompleteAndOncePerName() {
    let kept = HeaderProblem.cleaned([
      CustomHeader("X-Key", "1"), CustomHeader("", ""), CustomHeader(" B ", " b "), CustomHeader("x-key", "2"), CustomHeader("C", " "),
    ])
    #expect(kept == [CustomHeader("x-key", "2"), CustomHeader("B", "b")])
  }

  @Test func theLogIsReadNewestFirstWithWhatStoodUnderALine() {
    let entries = LogEntry.read([
      "the rest of an entry that is gone",
      "2026-12-01T10:00:00Z I http: GET /api/x 200 3 ms",
      "2026-12-01T10:00:01Z E session: end hook: again",
      "CocoaError: disk",
      "  at line 2",
      "2026-12-01T10:00:02Z W t:",
      "2026-12-01T10:00:03Z D t: ",
    ])
    #expect(entries.map(\.message) == ["", "end hook: again", "GET /api/x 200 3 ms"])
    #expect(entries.map(\.level) == [.debug, .error, .info] && entries.map(\.tag) == ["t", "session", "http"])
    #expect(entries[1].details == "CocoaError: disk\n  at line 2\n2026-12-01T10:00:02Z W t:")
    #expect(Set(entries.map(\.id)).count == 3)
    #expect(LogEntry.read([]).isEmpty && LogEntry.read(["x"]).isEmpty)
    #expect(entries[2].shownTime != entries[2].time && LogEntry(id: 0, time: "x", level: .info, tag: "", message: "", details: "").shownTime == "x")
  }
}
