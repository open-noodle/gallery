import Foundation

// Bursts and duplicates (39.5): photos decided together.

/// One burst or group of duplicates.
public struct CleanupSeries: Hashable, Sendable {
  public enum Source: Hashable, Sendable {
    /// The camera said so.
    case burstId
    /// Found by time and looks.
    case timeWindow
    case duplicates
  }

  public let id: String
  /// In the server's order.
  public let assets: [CleanupAsset]
  /// What the server would keep.
  public let suggested: Set<String>
  public let source: Source

  public init(id: String, assets: [CleanupAsset], suggested: Set<String>, source: Source) {
    self.id = id
    self.assets = assets
    self.suggested = suggested
    self.source = source
  }

  public var bytes: Int64 { assets.reduce(0) { $0 + $1.bytes } }

  /// What comes back when some of its photos do; one alone is no series. With the suggested one gone the first takes its place.
  func only(_ ids: Set<String>) -> CleanupSeries? {
    let left = assets.filter { ids.contains($0.id) }
    guard left.count >= 2 else { return nil }
    let still = suggested.intersection(left.map(\.id))
    return CleanupSeries(id: id, assets: left, suggested: still.isEmpty ? [left[0].id] : still, source: source)
  }

  /// The suggested ones lead, so that one becomes the top of a stack.
  var stackOrder: [String] { assets.map(\.id).filter(suggested.contains) + assets.map(\.id).filter { !suggested.contains($0) } }
}

public enum CleanupDecision: String, CaseIterable, Sendable {
  /// Each photo by its mark.
  case asSet
  /// Bursts: all in one stack.
  case stack
  /// Duplicates: they are none, nothing is deleted.
  case dismiss
  /// Moves on and marks nothing. Never saved, so the series is back next time.
  case skip

  /// Sent when applied.
  public var isPending: Bool { self != .skip }
}

/// The chips. Each changes what is selected, none decides.
public enum CleanupPick: Sendable {
  /// Best only, or suggested only.
  case suggested
  case all
  /// A switch: stack instead, or not duplicates.
  case instead
}

/// What applying a selection does, in the words of its button.
public struct CleanupOutcome: Hashable, Sendable {
  public enum Kind: Sendable {
    case keepTrash, keepAll
    /// Bursts only.
    case trashAll
    case stack, dismiss
    /// Every copy of a duplicate would go, and the photo with them.
    case refused
  }

  public let kind: Kind
  public let keep: Int
  public let trash: Int
}

/// The marks of a series session. A photo without one follows the suggestion.
public struct CleanupSeriesMarks: Hashable, Sendable {
  struct Step: Hashable, Sendable {
    var decisions: [(String, CleanupDecision?)]
    var photos: [(String, Bool?)] = []
    var instead: [(String, Bool)] = []

    static func == (a: Step, b: Step) -> Bool {
      a.decisions.elementsEqual(b.decisions, by: ==) && a.photos.elementsEqual(b.photos, by: ==) && a.instead.elementsEqual(b.instead, by: ==)
    }
    func hash(into hasher: inout Hasher) { hasher.combine(decisions.map(\.0)) }
  }

  /// Kept or not, only where it was flipped.
  public private(set) var photos: [String: Bool] = [:]
  public private(set) var instead: Set<String> = []
  private(set) var decided = OrderedMap<CleanupDecision>()
  private(set) var history: [Step] = []

  public init() {}

  public func decision(_ series: String) -> CleanupDecision? { decided[series] }
  var decidedIds: [String] { decided.keys }
  public var isEmpty: Bool { !decided.pairs.contains { $0.value.isPending } && photos.isEmpty && instead.isEmpty }
  public var canUndo: Bool { !history.isEmpty }

  func isKept(_ series: CleanupSeries, _ photo: String) -> Bool { photos[photo] ?? series.suggested.contains(photo) }

  /// With the switch on every photo shows kept, so it goes off and this one flips from what was shown. No step back: undo goes
  /// by whole series.
  mutating func flip(_ series: CleanupSeries, _ photo: String) {
    if instead.remove(series.id) != nil {
      for asset in series.assets { photos[asset.id] = asset.id != photo }
    } else {
      photos[photo] = !isKept(series, photo)
    }
  }

  mutating func set(_ series: CleanupSeries, _ photo: String, keep: Bool) {
    if instead.remove(series.id) != nil {
      for asset in series.assets { photos[asset.id] = true }
    }
    photos[photo] = keep
  }

  mutating func pick(_ series: CleanupSeries, _ pick: CleanupPick) {
    switch pick {
    case .instead: instead.formSymmetricDifference([series.id])
    case .suggested, .all:
      instead.remove(series.id)
      for asset in series.assets { photos[asset.id] = pick == .all || series.suggested.contains(asset.id) }
    }
  }

  /// A series already decided whose selection changed. Nil takes the decision back. No step.
  mutating func redecide(_ series: String, _ decision: CleanupDecision?) { decided[series] = decision }

  mutating func decide(_ series: String, _ decision: CleanupDecision) {
    history.append(Step(decisions: [(series, decided[series])]))
    decided[series] = decision
  }

  /// Swiped up: the switch on and applied in one step, which also gives the switch back. The photos' marks stay for then.
  mutating func stack(_ series: String) {
    history.append(Step(decisions: [(series, decided[series])], instead: [(series, instead.contains(series))]))
    instead.insert(series)
    decided[series] = .stack
  }

  /// All of them as the server suggests, in one step.
  mutating func decideAsSuggested(_ all: [CleanupSeries]) {
    guard !all.isEmpty else { return }
    let ids = all.flatMap(\.assets).map(\.id)
    history.append(Step(
      decisions: all.map { ($0.id, decided[$0.id]) }, photos: ids.map { ($0, photos[$0]) }, instead: all.map { ($0.id, instead.contains($0.id)) }
    ))
    for id in ids { photos[id] = nil }
    for series in all {
      instead.remove(series.id)
      decided[series.id] = .asSet
    }
  }

  /// Back one decision. The series it took back.
  @discardableResult mutating func undo() -> [String] {
    guard let step = history.popLast() else { return [] }
    for (id, decision) in step.decisions { decided[id] = decision }
    for (id, kept) in step.photos { photos[id] = kept }
    for (id, on) in step.instead { if on { instead.insert(id) } else { instead.remove(id) } }
    return step.decisions.map(\.0)
  }

  mutating func clear() { self = CleanupSeriesMarks() }

  mutating func settle(_ applied: [CleanupSeries]) {
    let ids = Set(applied.map(\.id))
    decided.removeAll(where: ids.contains)
    instead.subtract(ids)
    for asset in applied.flatMap(\.assets) { photos[asset.id] = nil }
    history = []
  }

  mutating func keep(onlySeries series: Set<String>, photos present: Set<String>) {
    decided.removeAll { !series.contains($0) }
    instead.formIntersection(series)
    photos = photos.filter { present.contains($0.key) }
    history = history.map { step in
      Step(
        decisions: step.decisions.filter { series.contains($0.0) }, photos: step.photos.filter { present.contains($0.0) },
        instead: step.instead.filter { series.contains($0.0) }
      )
    }.filter { !$0.decisions.isEmpty }
  }
}

extension CleanupSeriesMarks {
  public init(saved: Data) {
    guard let json = try? JSONSerialization.jsonObject(with: saved) as? [String: Any] else { return }
    func pairs(_ raw: Any?) -> [(String, Any)] {
      (raw as? [Any] ?? []).compactMap { entry in
        guard let pair = entry as? [Any], pair.count == 2, let id = pair[0] as? String else { return nil }
        return (id, pair[1])
      }
    }
    func decision(_ raw: Any) -> CleanupDecision? { (raw as? String).flatMap(CleanupDecision.init) }
    func flag(_ raw: Any) -> Bool? { (raw as? NSNumber).flatMap { CFGetTypeID($0) == CFBooleanGetTypeID() ? $0.boolValue : nil } }
    for (id, raw) in pairs(json["photos"]) { photos[id] = flag(raw) }
    instead = Set((json["instead"] as? [Any] ?? []).compactMap { $0 as? String })
    for (id, raw) in pairs(json["decisions"]) { if let known = decision(raw), known.isPending { decided[id] = known } }
    history = (json["history"] as? [Any] ?? []).compactMap { raw in
      guard let raw = raw as? [String: Any] else { return nil }
      let step = Step(
        decisions: pairs(raw["decisions"]).map { ($0, decision($1)) }, photos: pairs(raw["photos"]).map { ($0, flag($1)) },
        instead: pairs(raw["instead"]).compactMap { id, on in flag(on).map { (id, $0) } }
      )
      return step.decisions.isEmpty ? nil : step
    }
  }

  /// Nil when there is nothing to keep. A skip is not kept, nor a step that only skipped; one that took a skip back takes it
  /// back to undecided.
  public var saved: Data? {
    guard !isEmpty else { return nil }
    func row(_ id: String, _ value: Any?) -> [Any] { [id, value ?? NSNull()] }
    func name(_ decision: CleanupDecision?) -> String? { decision?.isPending == true ? decision?.rawValue : nil }
    let steps = history.filter { step in step.decisions.contains { decided[$0.0]?.isPending == true || $0.1?.isPending == true } }
    let json: [String: Any] = [
      "photos": photos.sorted { utf16Order($0.key, $1.key) < 0 }.map { row($0.key, $0.value) },
      "instead": instead.sorted { utf16Order($0, $1) < 0 },
      "decisions": decided.pairs.filter(\.value.isPending).map { row($0.key, $0.value.rawValue) },
      "history": steps.map { step in
        [
          "decisions": step.decisions.map { row($0.0, name($0.1)) }, "photos": step.photos.map { row($0.0, $0.1) },
          "instead": step.instead.map { row($0.0, $0.1) },
        ]
      },
    ]
    return try? JSONSerialization.data(withJSONObject: json)
  }
}
