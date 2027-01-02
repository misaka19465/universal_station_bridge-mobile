// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 BG5GEB <bg5geb@misakanet.team>
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU Affero General Public License as published
// by the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU Affero General Public License for more details.
//
// You should have received a copy of the GNU Affero General Public License
// along with this program.  If not, see <https://www.gnu.org/licenses/>.

@preconcurrency import Shared
import SwiftUI
import UIKit.UIGestureRecognizerSubclass

/// 每个列表合并自己的两次点击，纠错和呼号保护由两页共用的通联会话管理。
@MainActor
final class MessageTouchInput: ObservableObject {
  @Published private(set) var highlighted: String?
  private var first: MessagePress?
  private var released = ContinuousClock.now
  private let interval = Duration.milliseconds(300)
  private var timer: Task<Void, Never>?

  func begin(_ key: String) {
    timer?.cancel()
    if released.duration(to: .now) > interval { first = nil }
    highlighted = key
  }

  func cancel() {
    timer?.cancel()
    first = nil
    highlighted = nil
  }

  func release(_ press: MessagePress, reply: @escaping (MessagePress, MessagePress?) -> Void) {
    if let previous = first {
      first = nil
      reply(previous, press)
    } else if press.immediate {
      reply(press, nil)
    } else {
      first = press
      released = .now
    }
    timer = Task { @MainActor [weak self, interval] in
      if let single = self?.first {
        try? await Task.sleep(for: interval)
        guard !Task.isCancelled else { return }
        self?.first = nil
        reply(single, nil)
      }
      try? await Task.sleep(for: .milliseconds(350))
      if !Task.isCancelled { self?.highlighted = nil }
    }
  }
}

/// 保持系统对轻点、长按和滚动的判定，只在按下时额外记录原行与目标行。
struct MessageTouchSurface: UIViewRepresentable {
  let input: MessageTouchInput
  let key: String
  let press: (Double, Bool, Bool) -> MessagePress?
  let reply: (MessagePress, MessagePress?) -> Void
  let inspect: () -> Void

  func makeCoordinator() -> Coordinator { Coordinator(self) }

  func makeUIView(context: Context) -> UIView {
    let view = UIView()
    view.isAccessibilityElement = false
    let coordinator = context.coordinator
    let tap = RowTap(target: coordinator, action: #selector(Coordinator.tapped))
    tap.owner = coordinator
    let hold = UILongPressGestureRecognizer(target: coordinator, action: #selector(Coordinator.held))
    tap.require(toFail: hold)
    view.addGestureRecognizer(tap)
    view.addGestureRecognizer(hold)
    return view
  }

  func updateUIView(_ view: UIView, context: Context) {
    context.coordinator.surface = self
  }

  @MainActor
  final class Coordinator: NSObject {
    var surface: MessageTouchSurface
    private var pressed: MessagePress?
    private var tracking = false

    init(_ surface: MessageTouchSurface) { self.surface = surface }

    func begin(_ touch: UITouch, in view: UIView) {
      guard view.bounds.height > 0 else { return }
      var viewport = view.superview
      while let parent = viewport, !(parent is UIScrollView) { viewport = parent.superview }
      guard let scroll = viewport as? UIScrollView, !scroll.isDecelerating else { return }
      let bounds = view.convert(view.bounds, to: scroll)
      let y = touch.location(in: view).y / view.bounds.height
      pressed = surface.press(Double(y), bounds.minY > scroll.bounds.minY, bounds.maxY < scroll.bounds.maxY)
      tracking = true
      surface.input.begin(pressed?.target.key ?? surface.key)
    }

    @objc func tapped() {
      guard tracking else { return }
      tracking = false
      if let pressed {
        surface.input.release(pressed, reply: surface.reply)
      } else {
        surface.input.cancel()
        surface.inspect()
      }
      pressed = nil
    }

    @objc func held(_ gesture: UILongPressGestureRecognizer) {
      guard gesture.state == .began else { return }
      cancel()
      surface.inspect()
    }

    func cancel() {
      guard tracking else { return }
      tracking = false
      pressed = nil
      surface.input.cancel()
    }
  }

  private final class RowTap: UITapGestureRecognizer {
    weak var owner: Coordinator?

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
      if let touch = touches.first, let view { owner?.begin(touch, in: view) }
      super.touchesBegan(touches, with: event)
    }

    override func reset() {
      owner?.cancel()
      super.reset()
    }
  }
}
