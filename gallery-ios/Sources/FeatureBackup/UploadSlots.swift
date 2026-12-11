import CoreAPI
import CoreModel

/// The rows of what is on its way, which keep their places while a backup runs. An upload that is done stays in its row,
/// finished, until the next one takes that row; a new one goes in the first row that is free, and the list grows only when
/// more go at once than before. So the page does not move each time an upload ends and another begins.
public struct UploadSlots: Equatable, Sendable {
  public struct Slot: Equatable, Sendable, Identifiable {
    public let id: Int
    public var upload: RunningUpload
    public var isDone: Bool
  }

  public private(set) var slots: [Slot] = []

  public init() {}

  /// What is on its way now. Nothing at all: the rows go, and the page says nothing is left.
  public mutating func show(_ running: [RunningUpload]) {
    guard !running.isEmpty else { return slots = [] }
    let now = Dictionary(running.map { ($0.device, $0) }) { a, _ in a }
    var placed = Set<DeviceKey>()
    for i in slots.indices {
      if let upload = now[slots[i].upload.device], !slots[i].isDone || !placed.contains(upload.device) {
        slots[i].upload = upload
        slots[i].isDone = false
        placed.insert(upload.device)
      } else {
        slots[i].isDone = true
      }
    }
    for upload in running where !placed.contains(upload.device) {
      if let free = slots.firstIndex(where: \.isDone) {
        slots[free].upload = upload
        slots[free].isDone = false
      } else {
        slots.append(Slot(id: (slots.map(\.id).max() ?? -1) + 1, upload: upload, isDone: false))
      }
      placed.insert(upload.device)
    }
  }
}
