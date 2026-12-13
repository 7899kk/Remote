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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.signal.remote.ui.theme.*

private enum class PadPage { Letters, Numbers, Symbols }

private val letterRows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").map { row -> row.map(Char::toString) }

private val numberRows = listOf(
    "1234567890".map { it.toString() },
    listOf("+", "-", "*", "/", "=", "(", ")", "@", ":", ";"),
    listOf(".", ",", "?", "!", "'", "\"", "#", "&", "%", "€")
)

private val symbolRows = listOf(
    listOf("~", "`", "|", "<", ">", "[", "]", "{", "}", "\\"),
    listOf("_", "^", "$", "£", "¥", "₹", "§", "±", "×", "÷")
)

/**
 * Live text pad: every change in the field goes to the TV at once, so the phone
 * keyboard types directly into the TV's focused text box. The on-screen pad
 * has letters, numbers and symbols, so you can type without the phone keyboard.
 */
@Composable
fun TextPad(
    connected: Boolean,
    supportsText: Boolean,
    replacesText: Boolean,
    send: (String) -> Boolean,
    edit: (Int, String) -> Boolean?,
    backspace: () -> Boolean,
    onEnter: () -> Unit,
    modifier: Modifier = Modifier,
    /** False shows only the live field, which keeps the remote page short. */
    showKeys: Boolean = true
) {
    var field by remember { mutableStateOf(TextFieldValue()) }
    var committed by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(PadPage.Letters) }
    var upper by remember { mutableStateOf(true) }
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

    fun deleteOne() {
        if (committed.isNotEmpty()) {
            val next = committed.dropLast(Character.charCount(committed.codePointBefore(committed.length)))
            val ok = if (replacesText) send(next) else backspace()
            if (ok) {
                committed = next
                // Keep the cursor at the end, so the next key lands after the text.
                field = TextFieldValue(next, selection = TextRange(next.length))
            }
        } else {
            backspace()
        }
    }

    fun type(value: String) {
        push(TextFieldValue(field.text + value))
        if (page == PadPage.Letters) upper = false
    }

    // Text typed before the TV connected is sent as soon as the connection is ready.
    // The same effect retries a send that the TV refused, on the next connect.
    LaunchedEffect(enabled) {
        if (enabled && field.text != committed && field.text.isNotEmpty()) push(field)
    }

    Column(
        modifier
            .shadow(10.dp, shape, ambientColor = CardShadow.copy(alpha = 0.10f), spotColor = CardShadow.copy(alpha = 0.14f))
            .clip(shape)
            .background(Deck)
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
                    !supportsText -> "No typing"
                    else -> "Live"
                },
                color = when {
                    failed -> Crimson
                    enabled -> Green
                    else -> Subtle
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
                    Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(RoundedCornerShape(15.dp))
                        .background(KeyTop)
                        .border(1.dp, if (failed) Crimson.copy(alpha = 0.5f) else Edge,
                            RoundedCornerShape(15.dp))
                        .padding(horizontal = 14.dp, vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.weight(1f)) {
                        if (field.text.isEmpty()) Text(
                            if (enabled) "Type any character, or use the keys" else "Connect to a TV to type",
                            color = Subtle, fontSize = 14.sp, maxLines = 1
                        )
                        inner()
                    }
                    if (field.text.isNotEmpty()) Text(
                        "CLEAR",
                        Modifier.clickable(onClick = tactile { push(TextFieldValue("")) })
                            .padding(start = 10.dp),
                        color = Gold, fontSize = 9.sp, letterSpacing = 1.4.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        )
        val rows = when (page) {
            PadPage.Letters -> letterRows
            PadPage.Numbers -> numberRows
            PadPage.Symbols -> symbolRows
        }
        if (!showKeys) return@Column
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                row.forEach { key ->
                    val label = if (page == PadPage.Letters && upper) key.uppercase() else key
                    KeySurface(label, null, Modifier.weight(1f).height(44.dp), tint = Ink,
                        shape = RoundedCornerShape(12.dp)) { type(label) }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (page == PadPage.Letters) {
                KeySurface(
                    "Shift", null, Modifier.width(52.dp).height(44.dp),
                    tint = if (upper) Gold else Ink, shape = RoundedCornerShape(12.dp)
                ) { upper = !upper }
                KeySurface(
                    "123", null, Modifier.width(52.dp).height(44.dp),
                    tint = Lilac, shape = RoundedCornerShape(12.dp)
                ) { page = PadPage.Numbers }
            } else {
                KeySurface(
                    "ABC", null, Modifier.width(52.dp).height(44.dp),
                    tint = Lilac, shape = RoundedCornerShape(12.dp)
                ) { page = PadPage.Letters }
                KeySurface(
                    if (page == PadPage.Numbers) "#+=" else "123", null,
                    Modifier.width(52.dp).height(44.dp),
                    tint = Lilac, shape = RoundedCornerShape(12.dp)
                ) { page = if (page == PadPage.Numbers) PadPage.Symbols else PadPage.Numbers }
            }
            KeySurface(
                "Space", null, Modifier.weight(1f).height(44.dp),
                tint = Subtle, shape = RoundedCornerShape(12.dp)
            ) { type(" ") }
            KeySurface(
                "Delete", Icons.Rounded.Backspace, Modifier.width(52.dp).height(44.dp),
                tint = Lilac, shape = RoundedCornerShape(12.dp), action = ::deleteOne
            )
            KeySurface(
                "Enter", Icons.AutoMirrored.Rounded.KeyboardReturn, Modifier.width(52.dp).height(44.dp),
                tint = Gold, shape = RoundedCornerShape(12.dp), action = onEnter
            )
        }
    }
}
