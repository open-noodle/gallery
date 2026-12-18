import CoreAPI
import Foundation
import Testing
@testable import CoreHTTP

/// What MetricKit hands the app later (crashes, hangs, too much CPU or disk, a day's numbers), kept beside the log and shared
/// with it. The payloads here are written as `jsonRepresentation()` writes them.
struct SystemReportsTests {
  static func frame(_ binary: String, _ uuid: String, _ offset: Int, samples: Int = 1, _ sub: [String] = []) -> String {
    #"{"binaryName":"\#(binary)","binaryUUID":"\#(uuid)","offsetIntoBinaryTextSegment":\#(offset),"address":\#(4_294_967_296 + offset),"sampleCount":\#(samples)\#(sub.isEmpty ? "" : #","subFrames":[\#(sub.joined(separator: ","))]"#)}"#
  }

  static let app = "1B2C3D4E-0000-4000-8000-00000000000A", kernel = "1B2C3D4E-0000-4000-8000-00000000000B"

  /// The crashed thread: kill in the kernel, called by `crashHere` in the app, called by `main`.
  static let crashedThread = frame("libsystem_kernel.dylib", kernel, 4660, [frame("GalleryPreview", app, 74565, [frame("GalleryPreview", app, 16, [])])])
  static let otherThread = frame("libsystem_pthread.dylib", kernel, 99999, [])

  static func crash(reason: String = "Namespace SIGNAL, Code 11 Segmentation fault: 11") -> Data {
    Data(#"""
    {"timeStampBegin":"2026-12-09 10:00:00","timeStampEnd":"2026-12-10 10:00:00","crashDiagnostics":[{"version":"1.0.0",
    "callStackTree":{"callStackPerThread":true,"callStacks":[
      {"threadAttributed":false,"callStackRootFrames":[\#(otherThread)]},
      {"threadAttributed":true,"callStackRootFrames":[\#(crashedThread)]}]},
    "diagnosticMetaData":{"appVersion":"0.9","appBuildVersion":"42","osVersion":"iPhone OS 26.5 (23F1)","deviceType":"iPhone18,2",
      "platformArchitecture":"arm64e","exceptionType":1,"exceptionCode":0,"signal":11,"terminationReason":"\#(reason)",
      "exceptionReason":{"composedMessage":"index 3 beyond bounds","exceptionName":"NSRangeException"}}}]}
    """#.utf8)
  }

  @Test func aCrashIsItsKindItsReasonAndTheCrashedThreadInOrder() throws {
    let text = try #require(SystemReports.describe(diagnostics: Self.crash()).first)
    #expect(text.hasPrefix("crash, 2026-12-09 10:00:00 to 2026-12-10 10:00:00"), "\(text)")
    for part in ["signal=11", "exceptionType=1", "Segmentation fault", "appVersion=0.9", "appBuildVersion=42", "deviceType=iPhone18,2",
                 "exceptionReason.composedMessage=index 3 beyond bounds", "exceptionReason.exceptionName=NSRangeException"] {
      #expect(text.contains(part), "\(part) in \(text)")
    }
    let frames = text.split(separator: "\n").filter { $0.contains("+0x") }.map { $0.trimmingCharacters(in: .whitespaces) }
    #expect(frames == ["0 libsystem_kernel.dylib +0x1234", "1 GalleryPreview +0x12345", "2 GalleryPreview +0x10"])
    // What symbolicates it: each binary with its build.
    #expect(text.contains("GalleryPreview \(Self.app)") && text.contains("libsystem_kernel.dylib \(Self.kernel)"))
    #expect(!text.contains("libsystem_pthread"), "only the thread that crashed")
  }

  @Test func aHangFollowsWhereMostSamplesWent() throws {
    let tree = Self.frame("GalleryPreview", Self.app, 1, samples: 10, [
      Self.frame("UIKitCore", Self.kernel, 2, samples: 1), Self.frame("GalleryPreview", Self.app, 3, samples: 9, [Self.frame("libsqlite3.dylib", Self.kernel, 4, samples: 9)]),
    ])
    let json = Data(#"{"hangDiagnostics":[{"callStackTree":{"callStackPerThread":false,"callStacks":[{"threadAttributed":true,"callStackRootFrames":[\#(tree)]}]},"diagnosticMetaData":{"hangDuration":"2.5 sec"}}]}"#.utf8)
    let text = try #require(SystemReports.describe(diagnostics: json).first)
    #expect(text.hasPrefix("hang"))
    #expect(text.contains("hangDuration=2.5 sec"))
    let frames = text.split(separator: "\n").filter { $0.contains("+0x") }.map { $0.trimmingCharacters(in: .whitespaces) }
    #expect(frames == ["0 GalleryPreview +0x1", "1 GalleryPreview +0x3", "2 libsqlite3.dylib +0x4"])
  }

  @Test func everyKindOfDiagnosticIsKept() {
    let json = Data(#"""
    {"cpuExceptionDiagnostics":[{"diagnosticMetaData":{"totalCPUTime":"90 sec","totalSampledTime":"180 sec"}}],
     "diskWriteExceptionDiagnostics":[{"diagnosticMetaData":{"writesCaused":"2147 MB"}}],
     "appLaunchDiagnostics":[{"diagnosticMetaData":{"launchDuration":"21 sec"}}],
     "crashDiagnostics":[],"somethingNewer":[{"diagnosticMetaData":{"x":1}}]}
    """#.utf8)
    let texts = SystemReports.describe(diagnostics: json)
    #expect(texts.count == 3)
    #expect(texts.contains { $0.hasPrefix("cpu") && $0.contains("totalCPUTime=90 sec") })
    #expect(texts.contains { $0.hasPrefix("disk writes") && $0.contains("writesCaused=2147 MB") })
    #expect(texts.contains { $0.hasPrefix("launch") && $0.contains("launchDuration=21 sec") })
  }

  @Test func whatCannotBeReadSaysSoAndDoesNotFail() {
    #expect(SystemReports.describe(diagnostics: Data("{\"crashDiagnostics\":[".utf8)) == ["a report of the system that could not be read (21 bytes)"])
    #expect(SystemReports.describe(diagnostics: Data("{}".utf8)).isEmpty)
  }

  @Test func aDaysNumbersAreOneLineEach() throws {
    let json = Data(#"""
    {"timeStampBegin":"2026-12-09 00:00:00","timeStampEnd":"2026-12-10 00:00:00","appVersion":"0.9",
     "memoryMetrics":{"peakMemoryUsage":"312000 kB","averageSuspendedMemory":{"averageValue":"40000 kB","sampleCount":3}},
     "applicationExitMetrics":{"foregroundExitData":{"cumulativeMemoryResourceLimitExitCount":2,"cumulativeAbnormalExitCount":0}},
     "applicationLaunchMetrics":{"histogrammedTimeToFirstDraw":{"histogramNumBuckets":2,"histogramValue":{
       "0":{"bucketStart":"1000 ms","bucketEnd":"1010 ms","bucketCount":3},"1":{"bucketStart":"400 ms","bucketEnd":"410 ms","bucketCount":1}}}}}
    """#.utf8)
    let text = try #require(SystemReports.describe(metrics: json))
    #expect(text.hasPrefix("day, 2026-12-09 00:00:00 to 2026-12-10 00:00:00"))
    let lines = Set(text.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) })
    #expect(lines.contains("memoryMetrics.peakMemoryUsage=312000 kB"))
    #expect(lines.contains("memoryMetrics.averageSuspendedMemory.averageValue=40000 kB"))
    #expect(lines.contains("applicationExitMetrics.foregroundExitData.cumulativeMemoryResourceLimitExitCount=2"))
    // Buckets from the fastest, each with its count.
    #expect(lines.contains("applicationLaunchMetrics.histogrammedTimeToFirstDraw=400 ms-410 ms x1, 1000 ms-1010 ms x3"))
    #expect(SystemReports.describe(metrics: Data("[".utf8)) == nil)
  }

  @Test func reportsAreRedactedAndKeptOnceAcrossLaunches() async throws {
    let folder = Folder()
    let redactor = Redactor()
    redactor.remember("photos.example.org")
    let leaky = Self.crash(reason: "failed at https://photos.example.org/api/assets?key=abcDEF123 for photos.example.org")
    let reports = SystemReports(folder: folder.url, redactor: redactor)
    #expect(await reports.add(diagnostics: leaky) == 1)
    #expect(await reports.add(diagnostics: leaky) == 0, "the system hands the same payload again after a launch")
    let again = SystemReports(folder: folder.url, redactor: redactor)
    #expect(await again.add(diagnostics: leaky) == 0, "and the next process knows it")
    await again.add(metrics: Data(#"{"cpuMetrics":{"cumulativeCPUTime":"12 sec"}}"#.utf8))
    let out = String(decoding: await again.export(), as: UTF8.self)
    #expect(out.contains("crash") && out.contains("signal=11") && out.contains("cumulativeCPUTime=12 sec"), "\(out)")
    for secret in ["photos.example", "abcDEF123"] { #expect(!out.contains(secret), "\(out)") }
    // Learned after it was written: redacted on the way out too.
    redactor.remember("GalleryPreview")
    #expect(!String(decoding: await again.export(), as: UTF8.self).contains("GalleryPreview"))
    await again.clear()
    #expect(await again.export().isEmpty)
    #expect(await again.add(diagnostics: leaky) == 0, "clearing the text does not bring a payload back")
  }

  @Test func theLogsExportCarriesTheReportsAndClearsThem() async throws {
    let folder = Folder()
    let redactor = Redactor()
    let log = FileLog(folder: folder.url.appendingPathComponent("log"), redactor: redactor)
    let reports = SystemReports(folder: folder.url.appendingPathComponent("system"), redactor: redactor)
    let book = LogBook(log, try NetworkSettings(MemoryVault()), reports: reports)
    log.info("start", "up")
    await reports.add(diagnostics: Self.crash())
    let out = String(decoding: await book.export(about: ["app x"]), as: UTF8.self)
    #expect(out.hasPrefix("app x\n"))
    let up = try #require(out.range(of: "start: up")), crash = try #require(out.range(of: "Segmentation fault"))
    #expect(up.upperBound < crash.lowerBound, "the log, then what the system reported: \(out)")
    await book.clear()
    #expect(await reports.export().isEmpty)
  }
}
