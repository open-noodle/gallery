import CoreGraphics
import CoreModel
import Foundation
import HomeWidgets
import Testing

/// The widgets' shared fixtures (`gallery-android/fixtures/widgets`): source identities, what may be shown, the shelf as a widget
/// reads it, and the timelines it makes. Formats: that folder's README, "Widgets".
struct WidgetFixtureTests {
  static let files = ["identities", "rules", "shelf", "plans", "frame", "memories", "pulse", "backup", "mosaic", "person", "birthdays", "quick", "cleanup"]

  struct Replay: @unchecked Sendable, CustomTestStringConvertible {
    let suite: Fixtures.Suite
    let `case`: Fixtures.Case
    var testDescription: String { `case`.id }
  }

  static let replays: [Replay] = files.flatMap { name in
    let suite = Fixtures.Suite(json: Fixtures.json("widgets/\(name).json"))
    return suite.cases.map { Replay(suite: suite, case: $0) }
  }

  @Test(arguments: replays)
  func replay(_ replay: Replay) throws {
    for (at, step) in replay.case.steps.enumerated() {
      let input = step.input.mapValues { replay.suite.resolve($0) as Any }
      let got = try Self.run(step.fn, input)
      #expect(same(got, step.expected), "step \(at) \(step.fn): got \(Self.text(got)), expected \(Self.text(step.expected))")
    }
  }

  static func run(_ fn: String, _ input: [String: Any]) throws -> Any {
    switch fn {
    case "identity":
      return source(WidgetSource(identity: input["text"] as! String))
    case "entity":
      let found = WidgetSource(entity: input["id"] as! String)
      return ["kind": kind(found), "identity": (identity(found) as Any?) ?? NSNull()]
    case "stateKey":
      let key = WidgetStateKey(kind: input["kind"] as! String, identity: input["identity"] as! String, family: input["family"] as! String)
      return ["key": key.text]
    case "allows":
      let key = try #require(WidgetSource(identity: input["source"] as! String).shelfKey)
      let allowed = (input["photos"] as! [[String: Any]]).filter { photo in
        let candidate = ShelfCandidate(
          id: RemoteId(high: 1, low: 1), isImage: photo["isImage"] as! Bool,
          visibility: (photo["visibility"] as? String).map { ShelfCandidate.Visibility(rawValue: $0)! },
          isTrashed: photo["isTrashed"] as! Bool, isOwn: photo["isOwn"] as! Bool, isFavorite: photo["isFavorite"] as! Bool
        )
        return ShelfRules.allows(candidate, in: key)
      }
      return ["allowed": allowed.map { $0["name"] as! String }]
    case "read":
      return try withShelf(input) { shelf($0) }
    case "link":
      let key = try #require(ShelfKey(name: input["set"] as! String))
      let photo = try #require(RemoteId(input["photo"] as! String))
      return ["link": ShelfLink.of(photo, memory: (input["memory"] as? String).flatMap { RemoteId($0) }, in: key).path]
    case "plan":
      return try withShelf(input) { contents in
        let state = input["state"] as! [String: Any]
        let widget = WidgetState(
          seed: (state["seed"] as! NSNumber).uint64Value, start: (state["start"] as! NSNumber).int64Value, offset: state["offset"] as! Int
        )
        let now = Date(timeIntervalSince1970: (input["now"] as! NSNumber).doubleValue / 1000)
        let pixels = CGSize(width: 510, height: 510)
        let plan: WidgetTimelinePlan
        if input["kind"] as! String == "memories" {
          plan = WidgetPlanner.memories(shelf: contents, pixels: pixels, now: now, state: widget)
        } else {
          plan = WidgetPlanner.random(
            (input["choice"] as? String).map(WidgetSource.init(entity:)), showAlbumName: input["showName"] as? Bool ?? false,
            shelf: contents, pixels: pixels, now: now, state: widget
          )
        }
        return Self.plan(plan)
      }
    case "frame":
      return try withShelf(input) { contents in
        let plan = WidgetPlanner.frame(
          (input["choice"] as? String).map(WidgetSource.init(entity:)),
          caption: WidgetCaptionMode.resolve(
            (input["caption"] as? String).map { WidgetCaptionMode(rawValue: $0)! }, showAlbumName: input["showName"] as? Bool ?? false
          ),
          size: HomeWidgetSize(family: input["family"] as! String), shelf: contents, pixels: CGSize(width: 510, height: 510),
          now: date(input["now"]), state: widgetState(input["state"])
        )
        return Self.plan(plan, rich: true)
      }
    case "memories":
      return try withShelf(input) { contents in
        let plan = WidgetPlanner.onThisDay(
          shelf: contents, size: HomeWidgetSize(family: input["family"] as! String), pixels: CGSize(width: 510, height: 510),
          now: date(input["now"]), state: widgetState(input["state"])
        )
        return Self.plan(plan, rich: true)
      }
    case "pulse":
      return try withShelf(input) { contents in
        let plan = WidgetPlanner.pulse(
          (input["choice"] as? String).map(WidgetSource.init(identity:)), family: input["family"] as! String, shelf: contents,
          now: date(input["now"])
        )
        return Self.pulse(plan)
      }
    case "mosaic":
      return try withShelf(input) { contents in
        Self.mosaic(WidgetPlanner.mosaic(
          (input["choice"] as? String).map(WidgetSource.init(identity:)), family: input["family"] as! String, shelf: contents,
          now: date(input["now"])
        ))
      }
    case "person":
      return try withShelf(input) { contents in
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: input["zone"] as! String)!
        return Self.person(WidgetPlanner.person(
          (input["choice"] as? String).map(WidgetSource.init(identity:)), family: input["family"] as! String, shelf: contents,
          now: date(input["now"]), calendar: calendar
        ))
      }
    case "birthdays":
      return try withShelf(input) { contents in
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: input["zone"] as! String)!
        return Self.birthdays(WidgetPlanner.birthdays(
          (input["choice"] as? String).map(WidgetSource.init(identity:)), family: input["family"] as! String, shelf: contents,
          now: date(input["now"]), calendar: calendar
        ))
      }
    case "backup":
      return try withShelf(input) { contents in
        let progress = try (input["progress"] as? [String: Any]).map {
          try JSONDecoder().decode(UploadProgress.self, from: JSONSerialization.data(withJSONObject: $0))
        }
        return Self.backup(WidgetPlanner.backup(shelf: contents, progress: progress, family: input["family"] as! String, now: date(input["now"])))
      }
    case "quick":
      let plan = WidgetPlanner.quick(family: input["family"] as! String)
      var out: [String: Any] = ["tiles": plan.tiles.map { ["id": $0.id, "title": said($0.title), "link": $0.link.path] }]
      if let field = plan.field { out["field"] = ["title": said(field.title), "link": field.link.path] }
      return out
    case "shortcuts":
      return try withShelf(input) { contents in
        ["items": WidgetPlanner.shortcuts(contents).map { item -> [String: Any] in
          var one: [String: Any] = ["type": item.kind.rawValue, "title": said(item.title), "link": item.link.path]
          one["subtitle"] = item.subtitle.map(said)
          return one
        }]
      }
    case "cleanup":
      return try withShelf(input) { contents in
        Self.cleanup(WidgetPlanner.cleanup(family: input["family"] as! String, shelf: contents, now: date(input["now"])))
      }
    case "step":
      let state = widgetState(input["state"]).stepped(
        WidgetStep(rawValue: input["step"] as! String)!, seed: (input["seed"] as! NSNumber).uint64Value
      )
      return ["state": ["seed": state.seed, "start": state.start, "offset": state.offset]]
    default:
      Issue.record("no function \(fn)")
      return NSNull()
    }
  }

  static func widgetState(_ value: Any?) -> WidgetState {
    let state = value as! [String: Any]
    return WidgetState(
      seed: (state["seed"] as! NSNumber).uint64Value, start: (state["start"] as! NSNumber).int64Value, offset: state["offset"] as! Int
    )
  }

  static func date(_ value: Any?) -> Date { Date(timeIntervalSince1970: (value as! NSNumber).doubleValue / 1000) }

  // MARK: What is compared

  static func kind(_ source: WidgetSource) -> String {
    switch source {
    case .all: "all"
    case .favorites: "favorites"
    case .memories: "memories"
    case .album: "album"
    case .space: "space"
    case .spaces: "spaces"
    case .person: "person"
    case .spacePerson: "spacePerson"
    case .birthdays: "birthdays"
    case .backup: "backup"
    case .cleanup: "cleanup"
    case .feed: "feed"
    case .place: "place"
    case .unknown: "unknown"
    }
  }

  static func identity(_ source: WidgetSource) -> String? {
    if case .unknown = source { return nil }
    return source.identity
  }

  /// An unknown source has no identity: null.
  static func source(_ source: WidgetSource) -> [String: Any] {
    ["kind": kind(source), "identity": (identity(source) as Any?) ?? NSNull(), "photoSet": source.shelfKey != nil]
  }

  /// A folder with the input's shelf file in it, or none.
  static func withShelf(_ input: [String: Any], _ body: (ShelfContents) throws -> Any) throws -> Any {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent("widget-fixture-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: url) }
    try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    let file = url.appendingPathComponent("shelf.json")
    if let shelf = input["shelf"] ?? input["file"], !(shelf is NSNull) {
      try JSONSerialization.data(withJSONObject: shelf).write(to: file)
    } else if let text = input["text"] as? String {
      try Data(text.utf8).write(to: file)
    }
    return try body(ShelfFolder(url).contents())
  }

  static func shelf(_ contents: ShelfContents) -> [String: Any] {
    switch contents {
    case .signedOut: return ["state": "signedOut"]
    case .waiting: return ["state": "waiting"]
    case let .ready(shelf):
      var photos: [String: Any] = [:]
      for set in shelf.sets.values { for one in set.photos { photos[one.id.description] = photo(one) } }
      var out: [String: Any] = [
        "state": "ready",
        "sets": shelf.sets.mapValues { $0.photos.map(\.id.description) },
        "incomplete": shelf.sets.filter(\.value.isIncomplete).keys.sorted(),
        "photos": photos,
        "collections": shelf.collections.map { [$0.identity, $0.name, $0.family.name] },
        "facts": shelf.facts.mapValues(facts),
      ]
      out["account"] = shelf.account
      out["backup"] = shelf.backup.map(backup)
      return out
    }
  }

  static func photo(_ photo: ShelfPhoto) -> [String: Any] {
    var out: [String: Any] = ["file": photo.file, "link": photo.link.path]
    out["caption"] = photo.caption
    out["takenAt"] = photo.takenAt
    out["place"] = photo.place
    out["ownerName"] = photo.ownerName
    out["memory"] = photo.memory.map { memory -> [String: Any] in
      var one: [String: Any] = ["id": memory.id.description, "title": memory.title]
      one["yearsAgo"] = memory.yearsAgo
      one["count"] = memory.count
      return one
    }
    return out
  }

  static func facts(_ facts: ShelfFacts) -> [String: Any] {
    var out: [String: Any] = [:]
    out["name"] = facts.name
    out["color"] = facts.color
    out["count"] = facts.count
    out["cover"] = facts.cover?.id.description
    out["newCount"] = facts.newCount
    out["lastContributor"] = facts.lastContributor.map { who -> [String: Any] in
      var one: [String: Any] = ["id": who.id.description, "name": who.name]
      one["color"] = who.color
      return one
    }
    out["lastActivityAt"] = facts.lastActivityAt
    out["recent"] = facts.recent?.map(\.id.description)
    out["neverOpened"] = facts.neverOpened
    out["birthDate"] = facts.birthDate
    out["addedThisWeek"] = facts.addedThisWeek
    return out
  }

  static func backup(_ backup: ShelfBackup) -> [String: Any] {
    var out: [String: Any] = ["total": backup.total, "done": backup.done, "waiting": backup.waiting, "state": backup.state.name]
    out["reason"] = backup.reason
    out["lastUploadAt"] = backup.lastUploadAt
    return out
  }

  /// `rich`: what the frame and the memories add to a plan.
  static func plan(_ plan: WidgetTimelinePlan, rich: Bool = false) -> [String: Any] {
    let entries = plan.entries.map { entry -> [String: Any] in
      var out: [String: Any] = ["at": Int64((entry.date.timeIntervalSince1970 * 1000).rounded())]
      out["photo"] = entry.photo?.id.description
      out["link"] = entry.photo?.link.path
      out["caption"] = entry.caption
      out["message"] = entry.message?.rawValue
      if rich {
        out["captionDate"] = entry.captionDate
        out["from"] = entry.from
        out["badge"] = entry.badge.map { badge -> [String: Any] in
          var one: [String: Any] = ["kind": badge.kind.rawValue]
          one["name"] = badge.name
          one["color"] = badge.color
          return one
        }
        out["controls"] = entry.controls
        out["memory"] = entry.photo?.memory.map { memory -> [String: Any] in
          var one: [String: Any] = ["id": memory.id.description, "title": memory.title]
          one["yearsAgo"] = memory.yearsAgo
          one["count"] = memory.count
          one["yearsAgoText"] = memory.yearsAgoText
          one["countText"] = memory.countText
          return one
        }
        if !entry.rows.isEmpty { out["rows"] = entry.rows.map(\.id.description) }
        out["relevance"] = entry.relevance.map { Double($0) }
      }
      return out
    }
    let reload: String =
      switch plan.reload {
      case .atEnd: "atEnd"
      case .never: "never"
      case let .after(date): "after \(Int64((date.timeIntervalSince1970 * 1000).rounded()))"
      }
    var out: [String: Any] = ["entries": entries, "reload": reload]
    out["wish"] = plan.wish?.identity
    return out
  }

  /// A text as the fixtures write it: `{key, args?}`, or `{said}`.
  static func said(_ text: WidgetSaying) -> [String: Any] {
    if let said = text.said { return ["said": said] }
    var out: [String: Any] = ["key": text.key ?? ""]
    if !text.arguments.isEmpty {
      out["args"] = text.arguments.mapValues { value -> Any in
        switch value {
        case let .number(n): n
        case let .text(t): t
        case let .time(at): ["at": at]
        case let .day(at): ["day": at]
        case let .weekday(at): ["weekday": at]
        case let .date(at): ["date": at]
        case let .bytes(n): ["bytes": n]
        }
      }
    }
    return out
  }

  static func reload(_ reload: WidgetTimelinePlan.Reload) -> String {
    switch reload {
    case .atEnd: "atEnd"
    case .never: "never"
    case let .after(date): "after \(Int64((date.timeIntervalSince1970 * 1000).rounded()))"
    }
  }

  static func backup(_ plan: BackupPlan) -> [String: Any] {
    var out: [String: Any] = ["reload": reload(plan.reload)]
    out["link"] = plan.link?.path
    if let message = plan.message {
      out["message"] = message.rawValue
      return out
    }
    out["state"] = plan.state
    out["total"] = plan.total
    out["done"] = plan.done
    out["waiting"] = plan.waiting
    out["time"] = plan.time
    out["alert"] = plan.alert
    out["percent"] = plan.percent
    out["label"] = plan.label.map(said)
    out["title"] = plan.title.map(said)
    out["detail"] = plan.detail.map(said)
    out["action"] = plan.action.map(said)
    out["inline"] = plan.inline.map(said)
    return out
  }

  static func pulse(_ plan: PulsePlan) -> [String: Any] {
    var out: [String: Any] = ["reload": reload(plan.reload)]
    out["message"] = plan.message?.rawValue
    out["link"] = plan.link?.path
    out["wish"] = plan.wish?.identity
    out["relevance"] = plan.relevance.map { Double($0) }
    out["title"] = plan.title.map(said)
    out["subtitle"] = plan.subtitle.map(said)
    if !plan.rows.isEmpty {
      out["rows"] = plan.rows.map { row -> [String: Any] in
        var one: [String: Any] = ["id": row.id.description, "name": row.name, "link": row.link.path]
        one["color"] = row.color
        one["cover"] = row.cover?.id.description
        one["count"] = row.count
        one["text"] = row.text.map(said)
        return one
      }
    }
    out["space"] = plan.space.map { card -> [String: Any] in
      var one: [String: Any] = ["id": card.id.description, "name": card.name, "link": card.link.path]
      one["color"] = card.color
      one["count"] = card.count
      one["caption"] = card.caption.map(said)
      one["detail"] = card.detail.map(said)
      one["contributor"] = card.contributor.map { who -> [String: Any] in
        var person: [String: Any] = ["id": who.id.description, "name": who.name]
        person["color"] = who.color
        return person
      }
      one["cover"] = card.cover?.id.description
      if !card.photos.isEmpty { one["photos"] = card.photos.map(\.id.description) }
      one["more"] = card.more
      one["row"] = card.row.map(said)
      one["inline"] = card.inline.map(said)
      return one
    }
    return out
  }

  static func mosaic(_ plan: MosaicPlan) -> [String: Any] {
    var out: [String: Any] = ["reload": reload(plan.reload)]
    out["wish"] = plan.wish?.identity
    if let message = plan.message {
      out["message"] = message.rawValue
      return out
    }
    out["name"] = plan.name
    out["family"] = plan.family.name
    out["color"] = plan.color
    out["link"] = plan.link?.path
    out["count"] = plan.count
    out["countText"] = plan.countText.map(said)
    out["detail"] = plan.detail.map(said)
    out["cells"] = plan.cells.map { cell -> [String: Any] in
      var one: [String: Any] = ["photo": cell.photo.id.description]
      one["link"] = cell.link?.path
      return one
    }
    return out
  }

  static func person(_ plan: PersonPlan) -> [String: Any] {
    var out: [String: Any] = ["reload": reload(plan.reload)]
    out["wish"] = plan.wish?.identity
    if let message = plan.message {
      out["message"] = message.rawValue
      return out
    }
    out["name"] = plan.name
    out["link"] = plan.link?.path
    out["face"] = plan.face
    out["backdrop"] = plan.backdrop?.id.description
    if !plan.photos.isEmpty { out["photos"] = plan.photos.map(\.id.description) }
    out["countText"] = plan.countText.map(said)
    out["newText"] = plan.newText.map(said)
    if let birthday = plan.birthday {
      var one: [String: Any] = [:]
      one["title"] = birthday.title.map(said)
      one["when"] = birthday.when.map(said)
      one["line"] = birthday.line.map(said)
      out["birthday"] = one
    }
    out["next"] = plan.next.map { Int64(($0.timeIntervalSince1970 * 1000).rounded()) }
    return out
  }

  static func birthdays(_ plan: BirthdaysPlan) -> [String: Any] {
    var out: [String: Any] = ["reload": reload(plan.reload)]
    out["wish"] = plan.wish?.identity
    if let message = plan.message {
      out["message"] = message.rawValue
      return out
    }
    func ms(_ date: Date) -> Int64 { Int64((date.timeIntervalSince1970 * 1000).rounded()) }
    out["quiet"] = plan.quiet
    out["link"] = plan.link?.path
    out["next"] = plan.next.map(ms)
    out["relevance"] = plan.relevance.map { Double($0) }
    out["header"] = plan.header.map(said)
    out["title"] = plan.title.map(said)
    out["subtitle"] = plan.subtitle.map(said)
    out["detail"] = plan.detail.map(said)
    out["today"] = plan.today.map(ms)
    out["more"] = plan.more.map(said)
    out["inline"] = plan.inline.map(said)
    if !plan.rows.isEmpty {
      out["rows"] = plan.rows.map { row -> [String: Any] in
        var one: [String: Any] = [
          "identity": row.identity, "name": row.name, "title": said(row.title), "day": ms(row.day), "link": row.link.path,
        ]
        one["when"] = row.when?.rawValue
        one["face"] = row.face
        one["spaceName"] = row.spaceName
        if row.isPet { one["isPet"] = true }
        return one
      }
    }
    return out
  }

  static func cleanup(_ plan: CleanupPlan) -> [String: Any] {
    var out: [String: Any] = ["reload": reload(plan.reload)]
    out["wish"] = plan.wish?.identity
    if let message = plan.message {
      out["message"] = message.rawValue
      return out
    }
    out["link"] = plan.link?.path
    out["bytes"] = plan.bytes
    out["title"] = plan.title.map(said)
    out["action"] = plan.action.map(said)
    out["stale"] = plan.stale.map(said)
    if plan.isEmpty { out["empty"] = true }
    if !plan.rows.isEmpty {
      out["rows"] = plan.rows.map { row -> [String: Any] in
        var one: [String: Any] = [
          "queue": row.queue, "name": said(row.name), "count": row.count, "bytes": row.bytes, "link": row.link.path,
        ]
        one["countText"] = row.countText.map(said)
        one["picture"] = row.picture
        return one
      }
    }
    return out
  }

  static func text(_ value: Any?) -> String {
    guard let value, !(value is NSNull), JSONSerialization.isValidJSONObject(value),
          let data = try? JSONSerialization.data(withJSONObject: value, options: [.sortedKeys]) else { return "\(value ?? "nil")" }
    return String(decoding: data, as: UTF8.self)
  }
}
