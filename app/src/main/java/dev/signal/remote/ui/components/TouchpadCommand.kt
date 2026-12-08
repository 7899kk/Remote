package dev.signal.remote.ui.components

import dev.signal.remote.protocol.RemoteKey
import kotlin.math.abs

internal fun touchpadCommand(dx: Float, dy: Float, dragged: Boolean, threshold: Float): RemoteKey? {
    if (!dragged) return RemoteKey.Select
    if (maxOf(abs(dx), abs(dy)) < threshold) return null
    return if (abs(dx) > abs(dy)) {
        if (dx > 0) RemoteKey.Right else RemoteKey.Left
    } else {
        if (dy > 0) RemoteKey.Down else RemoteKey.Up
    }
}
