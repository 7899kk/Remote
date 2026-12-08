package dev.signal.remote.protocol.androidtv

import dev.signal.remote.protocol.RemoteKey

internal class AndroidTvInput {
    private var fieldId = 0
    private var revision = 0
    private var start = 0
    private var end = 0
    private var text: String? = null

    fun update(frame: Fields) {
        when {
            frame.has(20) -> {
                val field = frame.message(20) ?: return
                val id = field.message(1)?.number(1) ?: 0
                if (fieldId != id || !field.has(2)) reset()
                fieldId = id.takeIf { field.has(2) } ?: 0
                field.message(2)?.let(::readText)
            }
            frame.has(22) -> frame.message(22)?.message(2)?.let(::readText)
            frame.has(23) -> frame.message(23)?.let {
                start = it.number(2).coerceAtLeast(0)
                end = it.number(3).coerceAtLeast(0)
            }
            frame.has(24) -> reset()
        }
    }

    private fun reset() {
        fieldId = 0
        revision = 0
        start = 0
        end = 0
        text = null
    }

    private fun readText(status: Fields) {
        revision = status.number(1)
        text = status.string(2) ?: ""
        start = status.number(3).coerceIn(0, text?.length ?: 0)
        end = status.number(4).coerceIn(0, text?.length ?: 0)
    }

    fun edit(deleteCount: Int, insert: String, enqueue: (ByteArray) -> Boolean): Boolean {
        val current = text.orEmpty()
        val focused = fieldId != 0 && text != null
        val cursor = minOf(start, end).coerceIn(0, current.length)
        val from = if (focused) (cursor - deleteCount).coerceAtLeast(0) else 0
        val to = if (focused) maxOf(start, end).coerceIn(from, current.length) else deleteCount
        val accepted = enqueue(proto {
            message(21) {
                if (focused) {
                    number(1, fieldId)
                    number(2, revision)
                }
                message(3) {
                    number(1, 1) // Legacy IME edit kind; newer builds use the nested replace field.
                    message(2) {
                        number(1, from)
                        number(2, to)
                        string(3, insert)
                    }
                }
            }
        })
        if (accepted && focused) {
            text = current.replaceRange(from, to, insert)
            start = from + insert.length
            end = start
        }
        return accepted
    }
}

internal fun keyFrame(key: RemoteKey, direction: Int = 3) = proto {
    message(10) { number(1, key.android); number(2, direction) }
}

internal data class AndroidTvAudio(val deviceId: Int, val mode: Int) {
    fun adjustment(key: RemoteKey): ByteArray? {
        if (mode != 1 && mode != 2) return null
        val action = when (key) {
            RemoteKey.VolumeUp -> 0
            RemoteKey.VolumeDown -> 1
            RemoteKey.Mute -> 2
            else -> return null
        }
        return proto { message(51) { number(1, deviceId); number(2, action) } }
    }
}
