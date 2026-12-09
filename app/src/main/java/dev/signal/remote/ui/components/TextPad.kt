package dev.signal.remote.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.rounded.Backspace
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.signal.remote.protocol.RemoteKey
import dev.signal.remote.ui.theme.*

private val digitKeys = RemoteKey.digits.drop(1) + RemoteKey.digits.first()

/**
 * Live text pad: every change in the field goes to the TV at once, so the phone
 * keyboard types directly into the TV's focused text box. The digit row sends
 * the number keys, and Delete and Enter work like a physical remote.
 */
@Composable
fun TextPad(
    connected: Boolean,
    supportsText: Boolean,
    replacesText: Boolean,
    send: (String) -> Boolean,
    edit: (Int, String) -> Boolean?,
    backspace: () -> Boolean,
    onDigit: (RemoteKey) -> Unit,
    onEnter: () -> Unit,
    modifier: Modifier = Modifier
) {
    var field by remember { mutableStateOf(TextFieldValue()) }
    var committed by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    val enabled = connected && supportsText
    val shape = RoundedCornerShape(24.dp)

    fun push(next: TextFieldValue) {
        val text = next.text
        if (text.length > 512 || text == field.text) return
        field = next
        if (!enabled) return
        if (replacesText) {
            failed = !send(text)
            if (failed) field = TextFieldValue(committed) else committed = text
            return
        }
        val common = committed.commonPrefixWith(text).length
        val insert = text.substring(common)
        val removed = committed.length - common
        val atomic = edit(removed, insert)
        if (atomic != null) {
            failed = !atomic
            if (atomic) committed = text else field = TextFieldValue(committed)
            return
        }
        var kept = committed
        var ok = true
        while (kept.length > common && ok) {
            ok = backspace()
            if (ok) kept = kept.dropLast(Character.charCount(kept.codePointBefore(kept.length)))
        }
        if (ok && insert.isNotEmpty()) ok = send(insert)
        failed = !ok
        if (ok) committed = text else field = TextFieldValue(kept)
    }

    Column(
        modifier
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Deck.copy(alpha = 0.97f), Color(0xFF0D1016))))
            .border(1.dp, if (failed) Crimson.copy(alpha = 0.55f) else Edge, shape)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "TYPE TO TV", color = Gold, fontSize = 9.sp, letterSpacing = 1.9.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text(
                when {
                    failed -> "TV did not take it"
                    !connected -> "Connect first"
                    !supportsText -> "Numbers only"
                    else -> "Live"
                },
                color = when {
                    failed -> Crimson
                    enabled -> Green.copy(alpha = 0.85f)
                    else -> Subtle.copy(alpha = 0.7f)
                },
                fontSize = 9.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        BasicTextField(
            value = field,
            onValueChange = ::push,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(color = Ink, fontSize = 16.sp),
            cursorBrush = SolidColor(Gold),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSend = { onEnter() }),
            decorationBox = { inner ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(15.dp))
                        .background(Color(0xFF0A0C11))
                        .border(1.dp, if (failed) Crimson.copy(alpha = 0.5f) else Color.White.copy(alpha = 0.07f),
                            RoundedCornerShape(15.dp))
                        .padding(horizontal = 14.dp, vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.weight(1f)) {
                        if (field.text.isEmpty()) Text(
                            if (enabled) "Type here, it shows on the TV" else "Connect to a TV to type",
                            color = Subtle.copy(alpha = 0.8f), fontSize = 14.sp, maxLines = 1
                        )
                        inner()
                    }
                    if (field.text.isNotEmpty()) Text(
                        "CLEAR",
                        Modifier.clickable(onClick = tactile { push(TextFieldValue("")) })
                            .padding(start = 10.dp),
                        color = Gold.copy(alpha = 0.8f), fontSize = 9.sp, letterSpacing = 1.4.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        )
        digitKeys.chunked(5).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { key ->
                    KeySurface(
                        key.name.last().toString(), null,
                        Modifier.weight(1f).height(46.dp), tint = Ink
                    ) { onDigit(key) }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            KeySurface(
                "Delete", Icons.Rounded.Backspace, Modifier.weight(1f).height(48.dp),
                caption = true, tint = Lilac,
                action = {
                    if (committed.isNotEmpty()) {
                        val next = committed.dropLast(Character.charCount(committed.codePointBefore(committed.length)))
                        val ok = if (replacesText) send(next) else backspace()
                        if (ok) {
                            committed = next
                            field = TextFieldValue(next)
                        }
                    } else {
                        backspace()
                    }
                }
            )
            KeySurface("Enter", Icons.AutoMirrored.Rounded.KeyboardReturn, Modifier.weight(1f).height(48.dp),
                caption = true, tint = Gold, action = onEnter)
        }
    }
}
