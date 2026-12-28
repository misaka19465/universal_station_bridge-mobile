import Foundation
import Network

/// 检测连接失败是否由系统拒绝本地网络权限引起。
enum LocalNetworkAccess {
  static func isDenied() async -> Bool {
    let probe = Probe()
    return await withTaskCancellationHandler {
      await withCheckedContinuation { continuation in
        probe.start(continuation: continuation)
      }
    } onCancel: {
      probe.cancel()
    }
  }
}

private final class Probe: @unchecked Sendable {
  private let queue = DispatchQueue(label: "com.bg5geb.usbmobile.local-network")
  private let connection = NWConnection(host: "192.168.4.1", port: 80, using: .tcp)
  private var continuation: CheckedContinuation<Bool, Never>?
  private var finished = false

  func start(continuation: CheckedContinuation<Bool, Never>) {
    queue.async { [self] in
      if finished {
        continuation.resume(returning: false)
        return
      }
      self.continuation = continuation
      connection.pathUpdateHandler = { [self] path in
        if path.unsatisfiedReason == .localNetworkDenied {
          finish(true)
        }
      }
      connection.stateUpdateHandler = { [self] state in
        switch state {
        case .ready, .failed, .cancelled:
          finish(false)
        case .waiting:
          finish(connection.currentPath?.unsatisfiedReason == .localNetworkDenied)
        default:
          break
        }
      }
      connection.start(queue: queue)
      queue.asyncAfter(deadline: .now() + .seconds(1)) { [self] in
        finish(connection.currentPath?.unsatisfiedReason == .localNetworkDenied)
      }
    }
  }

  func cancel() {
    queue.async { [self] in finish(false) }
  }

  private func finish(_ denied: Bool) {
    guard !finished else { return }
    finished = true
    connection.stateUpdateHandler = nil
    connection.pathUpdateHandler = nil
    connection.cancel()
    continuation?.resume(returning: denied)
    continuation = nil
  }
}
