import CoreAPI
import Network

/// What the network of the moment costs, from `NWPathMonitor`. Before the first path nothing is free.
public final class NetworkCosts: Sendable {
  public let cost = LiveValue(DeviceNetwork(isConnected: true, isCellular: true, isExpensive: true))
  private let monitor = NWPathMonitor()

  public init() {
    monitor.pathUpdateHandler = { [cost] path in
      cost.set(DeviceNetwork(
        isConnected: path.status != .unsatisfied, isCellular: path.usesInterfaceType(.cellular), isExpensive: path.isExpensive,
        isConstrained: path.isConstrained
      ))
    }
    monitor.start(queue: DispatchQueue(label: "network-cost", qos: .userInitiated))
  }

  deinit { monitor.cancel() }
}
