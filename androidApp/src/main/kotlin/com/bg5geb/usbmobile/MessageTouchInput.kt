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

package com.bg5geb.usbmobile

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import com.bg5geb.usbmobile.shared.qso.Ft8QsoSession
import com.bg5geb.usbmobile.shared.reception.DecodeHighlighter
import com.bg5geb.usbmobile.shared.reception.MessageEntry
import com.bg5geb.usbmobile.shared.reception.MessagePress
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 在列表上合并双击，两次落点可以在不同的物理行。只有完整的触摸才提交给通联会话。 */
@Composable
internal fun Modifier.messageTouchInput(
    state: LazyListState,
    qso: Ft8QsoSession?,
    entries: List<MessageEntry>,
    highlighter: DecodeHighlighter,
    ownCall: String,
    highlight: (String?) -> Unit,
    inspect: (MessageEntry) -> Unit,
    reply: (MessagePress, MessagePress?) -> Unit,
): Modifier {
    if (qso == null) return this
    val rows by rememberUpdatedState(entries)
    val colors by rememberUpdatedState(highlighter)
    val showDetails by rememberUpdatedState(inspect)
    val preview by rememberUpdatedState(highlight)
    val submit by rememberUpdatedState(reply)
    return pointerInput(qso, state, ownCall) {
        coroutineScope {
            var pending: MessagePress? = null
            var released = 0L
            var timer: Job? = null
            awaitEachGesture {
                val down = awaitFirstDown()
                val layout = state.layoutInfo
                val y = down.position.y + layout.viewportStartOffset
                val visible = layout.visibleItemsInfo
                val item = visible.firstOrNull { y >= it.offset && y < it.offset + it.size }
                fun row(index: Int): MessageEntry? {
                    val entry = rows.getOrNull(index) ?: return null
                    return entry.takeIf { visible.any { it.index == index && it.key == entry.key } }
                }
                timer?.cancel()
                val first = pending?.takeIf {
                    down.uptimeMillis - released in viewConfiguration.doubleTapMinTimeMillis..viewConfiguration.doubleTapTimeoutMillis
                }
                pending = null
                preview(null)
                if (item == null || state.isScrollInProgress) return@awaitEachGesture
                val original = row(item.index)?.takeIf { it.canReply(ownCall) } ?: return@awaitEachGesture
                val press = qso.press(
                    original, row(item.index - 1), row(item.index + 1),
                    (y - item.offset).toDouble() / item.size, colors,
                )
                preview(press?.target?.key ?: original.key)
                val end = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    awaitMessageRelease(down)
                }
                if (end == null || end == Release.CANCEL || press == null) {
                    preview(null)
                    if (end != Release.CANCEL) showDetails(original)
                    return@awaitEachGesture
                }

                if (first != null || press.immediate) {
                    submit(first ?: press, press.takeIf { first != null })
                    timer = launch { delay(350); preview(null) }
                } else {
                    released = currentEvent.changes.first().uptimeMillis
                    pending = press
                    timer = launch {
                        delay(viewConfiguration.doubleTapTimeoutMillis)
                        pending = null
                        submit(press, null)
                        delay(350)
                        preview(null)
                    }
                }
            }
        }
    }
}

private enum class Release { UP, CANCEL }

// NOTE: 不抢占滚动。手指移动超过阈值、父级消费移动或第二指按下时，预览也一起取消。
private suspend fun AwaitPointerEventScope.awaitMessageRelease(down: PointerInputChange): Release {
    while (true) {
        val change = awaitPointerEvent().changes.singleOrNull() ?: return Release.CANCEL
        if (change.id != down.id || change.isConsumed ||
            (change.position - down.position).getDistance() > viewConfiguration.touchSlop
        ) return Release.CANCEL
        if (!change.pressed) {
            change.consume()
            return Release.UP
        }
        if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) return Release.CANCEL
    }
}
