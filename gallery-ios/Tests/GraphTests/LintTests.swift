import Foundation
import Testing

/// Rules about sources that a compiler does not hold.
struct LintTests {
  struct Rule {
    let pattern: String
    let why: String
    /// Modules that may.
    let except: Set<String>
    /// Or files, by their names.
    var files: Set<String> = []
  }

  static let rules = [
    Rule(pattern: #"\.(spring|bouncy|snappy|smooth|interpolatingSpring|interactiveSpring)\("#, why: "a spring outside UIMotion", except: ["UIMotion"]),
    Rule(pattern: #"\.(easeInOut|easeIn|easeOut|linear|timingCurve)(\(duration|\b(?=\s*[,)]))"#, why: "a duration outside UIMotion", except: ["UIMotion"]),
    Rule(pattern: #"UI(Impact|Selection|Notification)FeedbackGenerator|\.sensoryFeedback\(|CHHaptic"#, why: "a haptic outside UIMotion", except: ["UIMotion"]),
    // MapLibre makes its own session for the style's tile hosts; one file hands it a configuration without cookies. The
    // share extension has its own background session, which carries an upload key and never the account's token.
    Rule(
      pattern: #"URLSession\b|URLSessionConfiguration"#, why: "a URLSession outside CoreHTTP and CoreBackup", except: ["CoreHTTP", "CoreBackup"],
      files: ["MapNetwork.swift", "ShareSender.swift"]
    ),
    Rule(pattern: #"JSONSerialization\.jsonObject"#, why: "JSON whose depth nobody checked (parsedJSON)", except: []),
    Rule(pattern: #"HTTPCookieStorage"#, why: "a cookie store", except: []),
    Rule(pattern: #"\bprint\(|\bNSLog\("#, why: "a log that is not redacted", except: []),
    // One file adds to the photo library and does nothing else, one deletes from it, behind a switch that is off.
    // The upload extension's jobs are the system's, not photos: the extension makes them in one file, the app cancels them in
    // one.
    Rule(
      pattern: #"performChanges"#, why: "a change to the photo library", except: [],
      files: ["PhotoAdder.swift", "PhotoDeleter.swift", "UploadJobChanges.swift", "UploadJobSwitch.swift"]
    ),
    Rule(
      pattern: #"PHAssetResourceUploadJobChangeRequest"#, why: "an upload job made or changed elsewhere", except: [],
      files: ["UploadJobChanges.swift", "UploadJobSwitch.swift"]
    ),
    Rule(
      pattern: #"PHAssetCreationRequest|UIImageWriteToSavedPhotosAlbum|UISaveVideoAtPathToSavedPhotosAlbum"#,
      why: "a photo added to the library", except: [], files: ["PhotoAdder.swift"]
    ),
    Rule(
      pattern: #"PHAssetChangeRequest"#, why: "a photo of the library changed or deleted", except: [],
      files: ["PhotoDeleter.swift"]
    ),
    Rule(
      pattern: #"PHAssetCollectionChangeRequest|PHCollectionListChangeRequest|PHContentEditingOutput|performSelector|NSClassFromString"#,
      why: "another way to change the photo library", except: []
    ),
    Rule(
      pattern: #":\s*(any )?(PhotoRemover|DeletedOnServerRemover)\b.*\{|(PhotoRemover|DeletedOnServerRemover)\s*\{"#, why: "another deleter",
      except: [], files: ["PhotoDeleter.swift", "CheckedDeletion.swift", "DeletedOnServerCopies.swift"]
    ),
    // The one exception to the switch: photos the server deleted, checked again after the user asked.
    Rule(
      pattern: #"DeletedOnServerAllowance\("#, why: "a deleter's allowance made outside of what checks", except: [],
      files: ["DeletedOnServerCopies.swift"]
    ),
    Rule(pattern: #"PhotoDeleter\("#, why: "the deleter outside of what checks", except: [], files: ["PhotoDeleter.swift"]),
    Rule(pattern: #"try!|as!|fatalError\("#, why: "a crash", except: []),
    // The system's question about the photo library comes when the user asks for it, after a line that says why: Backup's,
    // or the Photos tab's when it has nothing to show. Never by itself as a page appears.
    Rule(
      pattern: #"\.(task|onAppear)(\(id:[^)]*\))?\s*\{[^}]*requestAccess\("#, why: "photo access asked for without the user asking",
      except: []
    ),
    // Apple's recognition is read in one file, so what it may see (never a locked photo) is decided in one place.
    Rule(
      pattern: #"import VisionKit|\bImageAnalyzer\b|\bImageAnalysisInteraction\b|\bVNRecognizeTextRequest\b"#,
      why: "text recognition outside LiveTextSystem.swift", except: [], files: ["LiveTextSystem.swift"]
    ),
    // The device's motion is read in one file, for the scene on screen, in a module that sees no network.
    Rule(pattern: #"import CoreMotion|\bCMMotionManager\b|\bCMMotionActivity|\bCMPedometer|\bCMAltimeter"#, why: "motion read outside TiltSensor.swift", except: [], files: ["TiltSensor.swift"]),
    // The locked folder's PIN goes into a request body and, when the user asks for Face ID, the keychain: nowhere else.
    Rule(
      pattern: #"digitsForServer"#, why: "the PIN outside its request and its keychain item", except: [],
      files: ["Locking.swift", "LockedFolder.swift", "PinKeeper.swift"]
    ),
  ]

  /// The app's own code never reaches the PIN's digits either.
  @Test func theAppNeverReadsThePin() throws {
    for folder in ["App", "Extensions", "Bench"] {
      let walk = FileManager.default.enumerator(at: GraphTests.root.appendingPathComponent(folder), includingPropertiesForKeys: nil)
      for case let file as URL in try #require(walk) where file.pathExtension == "swift" {
        #expect(!(try String(contentsOf: file, encoding: .utf8)).contains("digitsForServer"), "\(file.lastPathComponent)")
      }
    }
  }

  /// Each pattern compiled once: `range(of:options: .regularExpression)` compiles it again for every file.
  private static let compiled = rules.map { try? NSRegularExpression(pattern: $0.pattern) }

  static func violations(module: String, file: String = "", source: String) -> [String] {
    let code = source.split(separator: "\n", omittingEmptySubsequences: false).filter { !$0.drop { $0 == " " }.hasPrefix("//") }.joined(separator: "\n")
    let all = NSRange(code.startIndex..., in: code)
    return zip(rules, compiled).filter { rule, regex in
      guard !rule.except.contains(module) && !rule.files.contains(file) else { return false }
      guard let regex else { return true }  // A pattern that does not compile fails every file.
      return regex.firstMatch(in: code, range: all) != nil
    }.map(\.0.why)
  }

  @Test func sourcesFollowTheRules() throws {
    let sources = GraphTests.root.appendingPathComponent("Sources")
    var files = 0
    for module in GraphTests.graph.modules.keys {
      let walk = FileManager.default.enumerator(at: sources.appendingPathComponent(module), includingPropertiesForKeys: nil)
      for case let file as URL in try #require(walk) where file.pathExtension == "swift" && !file.path.contains("/Generated/") && file.lastPathComponent != "SafeJSON.swift" {
        files += 1
        let found = Self.violations(module: module, file: file.lastPathComponent, source: try String(contentsOf: file, encoding: .utf8))
        #expect(found.isEmpty, "\(module)/\(file.lastPathComponent): \(found)")
      }
    }
    #expect(files > 10)
  }

  // MARK: The photo library

  private static func source(_ path: String) throws -> String {
    try String(contentsOf: GraphTests.root.appendingPathComponent(path), encoding: .utf8)
      .split(separator: "\n", omittingEmptySubsequences: false).filter { !$0.drop { $0 == " " }.hasPrefix("//") }.joined(separator: "\n")
  }

  private static func count(_ what: String, in text: String) -> Int { text.components(separatedBy: what).count - 1 }

  /// Everything that is built into the app, not only the package: what may touch the photo library is these two files, and the
  /// upload extension's one file of jobs.
  @Test func nothingElseOfTheAppChangesThePhotoLibrary() throws {
    let about = Self.rules.filter { $0.why.contains("library") || $0.why.contains("deleter") }
    #expect(about.count == 7)
    for folder in ["App", "Extensions", "Bench"] {
      let walk = FileManager.default.enumerator(at: GraphTests.root.appendingPathComponent(folder), includingPropertiesForKeys: nil)
      for case let file as URL in try #require(walk) where file.pathExtension == "swift" {
        var text = try String(contentsOf: file, encoding: .utf8)
        // XCTest's own switch against waiting after a touch, in the steps of the real-app benchmark, which are not in the app.
        if file.path.hasSuffix("/Bench/RealApp/RealAppTests.swift") {
          text = text.replacingOccurrences(of: #"NSClassFromString("XCUIApplicationProcess")"#, with: "")
        }
        let isJobs = file.path.hasSuffix("/Extensions/BackgroundUpload/UploadJobChanges.swift")
        for rule in about where !(isJobs && rule.files.contains(file.lastPathComponent)) {
          #expect(text.range(of: rule.pattern, options: .regularExpression) == nil, "\(file.lastPathComponent): \(rule.why)")
        }
      }
    }
  }

  /// The one file that may read text in photos is the viewer's, and nothing built into the app outside the package reads any.
  @Test func textRecognitionIsTheViewersAlone() throws {
    let rule = try #require(Self.rules.first { $0.why.hasPrefix("text recognition") })
    var found: [String] = []
    for folder in ["Sources", "App", "Extensions", "Bench"] {
      let walk = FileManager.default.enumerator(at: GraphTests.root.appendingPathComponent(folder), includingPropertiesForKeys: nil)
      for case let file as URL in try #require(walk) where file.pathExtension == "swift" {
        let text = try String(contentsOf: file, encoding: .utf8)
        if text.range(of: rule.pattern, options: .regularExpression) != nil { found.append(file.path) }
      }
    }
    #expect(found.count == 1 && found[0].hasSuffix("/Sources/FeatureViewer/LiveTextSystem.swift"), "\(found)")
  }

  /// No reading of the device's motion leaves it: one file reads it, in a module that sees nothing of the network.
  @Test func motionStaysOnTheDevice() throws {
    let rule = try #require(Self.rules.first { $0.why.hasPrefix("motion read") })
    var found: [String] = []
    for folder in ["Sources", "App", "Extensions", "Bench"] {
      let walk = FileManager.default.enumerator(at: GraphTests.root.appendingPathComponent(folder), includingPropertiesForKeys: nil)
      for case let file as URL in try #require(walk) where file.pathExtension == "swift" {
        let text = try String(contentsOf: file, encoding: .utf8)
        if text.range(of: rule.pattern, options: .regularExpression) != nil { found.append(file.path) }
      }
    }
    #expect(found.count == 1 && found[0].hasSuffix("/Sources/FeatureSpatial/TiltSensor.swift"), "\(found)")
    let sees = try #require(GraphTests.graph.modules["FeatureSpatial"])
    #expect(Set(sees).isDisjoint(with: ["CoreHTTP", "CoreREST", "CoreSync", "CoreBackup", "ShareHandOver"]), "\(sees)")
  }

  @Test func whatAddsToThePhotoLibraryCanDoNothingElse() throws {
    let adder = try Self.source("Sources/GalleryPhotos/PhotoAdder.swift")
    #expect(Self.count("performChanges", in: adder) == 1 && Self.count("PHAssetCreationRequest.forAsset()", in: adder) == 1)
    // No asset is looked up, so there is none that could be changed.
    for word in ["fetchAssets", "PHAssetChangeRequest", "deleteAssets", "PHAsset.", "PHFetch", "import CoreDevice"] {
      #expect(Self.count(word, in: adder) == 0, "\(word)")
    }
  }

  /// The switch is one constant, on, and the first thing the only deleter asks: `false`
  /// there turns every deletion of the plans off again.
  @Test func nothingReachesTheDeletionOfDevicePhotosAroundTheSwitch() throws {
    let deleter = try Self.source("Sources/GalleryPhotos/PhotoDeleter.swift")
    #expect(Self.count("func ", in: deleter) == 5 && Self.count("performChanges", in: deleter) == 1)
    // What the app deletes through is the checked deletion, which asks the switch itself.
    #expect(deleter.contains("""
        public static func checked(server: any CopyCheck) -> any DeviceDeletion {
          CheckedDeletion(SystemPhotoLibrary(), SystemPhotoReader(), server: server, remover: PhotoDeleter())
        }
      """))
    #expect(deleter.contains("""
        public func remove(_ photos: [DeviceKey]) async throws -> Set<DeviceKey> {
          guard DeviceDeletionSwitch.isOn else { return [] }
          return try await delete(photos)
        }
      """))
    // The other way in takes an allowance, which only what checks photos the server deleted can make.
    #expect(Self.count("delete(", in: deleter) == 3 && Self.count("try await delete(allowance.photos)", in: deleter) == 1)
    #expect(deleter.contains("public func remove(_ allowance: DeletedOnServerAllowance) async throws -> Set<DeviceKey> {"))
    let allowance = try Self.source("Sources/CoreDevice/DeletedOnServerCopies.swift")
    #expect(Self.count("fileprivate init(", in: allowance) == 1)
    #expect(Self.count("DeletedOnServerAllowance(", in: allowance) == 1)
    #expect(Self.count("remover.remove(DeletedOnServerAllowance(checked))", in: allowance) == 1)
    let mutations = try Self.source("Sources/CoreAPI/Mutations.swift")
    #expect(mutations.contains("public enum DeviceDeletionSwitch {\n  public static let isOn = true\n}"))
    var named: [String: Int] = [:], deletions: Set<String> = []
    for module in GraphTests.graph.modules.keys {
      let walk = FileManager.default.enumerator(
        at: GraphTests.root.appendingPathComponent("Sources").appendingPathComponent(module), includingPropertiesForKeys: nil)
      for case let file as URL in try #require(walk) where file.pathExtension == "swift" {
        let text = try Self.source("Sources/\(module)/" + String(file.path.components(separatedBy: "/Sources/\(module)/").last ?? ""))
        let uses = Self.count("DeviceDeletionSwitch", in: text)
        if uses > 0 { named[file.lastPathComponent] = uses }
        // Asked, and nothing else.
        if file.lastPathComponent != "Mutations.swift" { #expect(Self.count("DeviceDeletionSwitch.isOn", in: text) == uses) }
        if text.range(of: #"(class|struct|actor|enum|extension) [^{]*:[^{]*\bDeviceDeletion\b"#, options: .regularExpression) != nil {
          deletions.insert(file.lastPathComponent)
        }
      }
    }
    // The last four only decide what is offered and what a plan names.
    #expect(Set(named.keys) == [
      "Mutations.swift", "PhotoDeleter.swift", "CheckedDeletion.swift", "ActionItems.swift", "ActionPlan.swift", "PhotoActions.swift",
      "SelectionOffer.swift",
    ])
    #expect(deletions == ["Mutations.swift", "CheckedDeletion.swift"])
    // Of those that are public, none is allowed by anything but the switch.
    let checked = try Self.source("Sources/CoreDevice/CheckedDeletion.swift")
    #expect(Self.count("public convenience init", in: checked) == 1 && Self.count("public init", in: checked) == 0)
    #expect(checked.contains("allowed: DeviceDeletionSwitch.isOn)"))
  }

  /// The map's one exception makes no session, sends nothing of the account's and keeps no cookie. Anything else
  /// that reaches the network for the map would be a second way places leave the phone.
  @Test func theMapsNetworkIsTheStylesAlone() throws {
    let network = try Self.source("Sources/FeaturePlaces/MapNetwork.swift")
    for word in ["URLSession(", "URLSession.shared", ".dataTask", ".data(for", "ServerConnection"] {
      #expect(Self.count(word, in: network) == 0, "\(word)")
    }
    for setting in ["httpCookieStorage = nil", "httpShouldSetCookies = false", "urlCredentialStorage = nil", "\"Authorization\"", "\"Cookie\""] {
      #expect(Self.count(setting, in: network) == 1, "\(setting)")
    }
    // Nothing else of the module reaches the network: places are read from the database, written through the port.
    let walk = FileManager.default.enumerator(
      at: GraphTests.root.appendingPathComponent("Sources/FeaturePlaces"), includingPropertiesForKeys: nil)
    for case let file as URL in try #require(walk) where file.pathExtension == "swift" && file.lastPathComponent != "MapNetwork.swift" {
      let text = try String(contentsOf: file, encoding: .utf8)
      for word in ["URLSession", "URLRequest", "Data(contentsOf", "MLNNetworkConfiguration", "MLNOfflineStorage"] {
        #expect(!text.contains(word), "\(file.lastPathComponent): \(word)")
      }
    }
  }

  @Test(arguments: [
    "withAnimation(.spring(duration: 1)) {}", "x.animation(.snappy(extraBounce: 1), value: y)", ".easeInOut(duration: 0.2)",
    "UIImpactFeedbackGenerator()", ".sensoryFeedback(.success, trigger: x)", "URLSession.shared", "HTTPCookieStorage.shared",
    "JSONSerialization.jsonObject(with: x)", "print(token)", "PHPhotoLibrary.shared().performChanges {}",
    "PHAssetChangeRequest.deleteAssets(x)", "PHAssetCollectionChangeRequest(for: x)", "PHAssetCreationRequest.forAsset()",
    "PHContentEditingOutput(contentEditingInput: x)", "try! x()", "y as! Z", "fatalError()", "UIImageWriteToSavedPhotosAlbum(x, nil, nil, nil)",
    "struct Mine: PhotoRemover {", "PhotoDeleter().remove(x)", "struct Mine: DeletedOnServerRemover {",
    "let a = DeletedOnServerAllowance([x])", "NSClassFromString(name)", "import VisionKit", "log.info(pin.digitsForServer)",
    "let a = ImageAnalyzer()", "VNRecognizeTextRequest()", "import CoreMotion", "let m = CMMotionManager()",
  ])
  func eachRuleCanFail(_ code: String) { #expect(!Self.violations(module: "FeatureConnect", source: code).isEmpty) }

  @Test(arguments: ["// print(x)", "let spring = Motion.photo", "policy.move(Motion.flight)", "Motion.snappy", "LinearGradient(colors: x)", "try? y as? Z"])
  func whatIsFineIsFine(_ code: String) { #expect(Self.violations(module: "FeatureConnect", source: code).isEmpty) }

  // MARK: Debug builds only

  /// What a release build must not have: the database export's row and the copy itself, as the Flutter app's (`kReleaseMode`).
  static let debugOnly = #"export_database|ExportedDatabase|VACUUM INTO"#

  /// Lines that name `pattern` outside every `#if DEBUG`, by number. `#if` blocks of other conditions nest inside.
  static func outsideDebug(_ source: String, _ pattern: String) -> [Int] {
    var stack: [Bool] = []
    var found: [Int] = []
    for (number, line) in source.split(separator: "\n", omittingEmptySubsequences: false).enumerated() {
      let text = line.trimmingCharacters(in: .whitespaces)
      if text.hasPrefix("//") { continue }
      if text.hasPrefix("#if") {
        stack.append(text == "#if DEBUG")
      } else if text.hasPrefix("#else") || text.hasPrefix("#elseif") {
        // The other branch of `#if DEBUG` is what release builds get; of another condition, it is not DEBUG either.
        if !stack.isEmpty { stack[stack.count - 1] = false }
      } else if text.hasPrefix("#endif") {
        _ = stack.popLast()
      } else if !stack.contains(true), text.range(of: pattern, options: .regularExpression) != nil {
        found.append(number + 1)
      }
    }
    return found
  }

  @Test func theDatabaseExportIsInDebugBuildsOnly() throws {
    var seen = 0
    for folder in ["Sources", "App", "Extensions"] {
      let walk = FileManager.default.enumerator(at: GraphTests.root.appendingPathComponent(folder), includingPropertiesForKeys: nil)
      for case let file as URL in try #require(walk) where file.pathExtension == "swift" && !file.path.contains("/Generated/") {
        let text = try String(contentsOf: file, encoding: .utf8)
        if text.range(of: Self.debugOnly, options: .regularExpression) != nil { seen += 1 }
        let outside = Self.outsideDebug(text, Self.debugOnly)
        #expect(outside.isEmpty, "\(file.lastPathComponent): \(outside)")
      }
    }
    // The page and the database.
    #expect(seen >= 2)
  }

  @Test func theDebugRuleSeesThroughBranchesAndNesting() {
    #expect(Self.outsideDebug("let a = S.export_database", Self.debugOnly) == [1])
    #expect(Self.outsideDebug("#if DEBUG\n#if os(iOS)\nExportedDatabase()\n#endif\n#endif", Self.debugOnly).isEmpty)
    #expect(Self.outsideDebug("#if DEBUG\nx\n#else\nsql.execute(\"VACUUM INTO ?1\")\n#endif", Self.debugOnly) == [4])
    #expect(Self.outsideDebug("#if os(iOS)\nExportedDatabase()\n#endif", Self.debugOnly) == [2])
    #expect(Self.outsideDebug("#if DEBUG\n#endif\nText(tr(S.export_database_description))", Self.debugOnly) == [3])
    #expect(Self.outsideDebug("log.export(about: [])\n// S.export_database", Self.debugOnly).isEmpty)
  }
}
