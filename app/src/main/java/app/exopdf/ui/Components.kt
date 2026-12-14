package app.exopdf.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun IconBtn(
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Exo.Ink,
    enabled: Boolean = true,
    size: Dp = 40.dp,
    iconSize: Dp = 21.dp,
) {
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.38f),
        contentAlignment = Alignment.Center,
    ) { PhIcon(icon, tint = tint, size = iconSize) }
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true) {
    Row(
        modifier
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (enabled) Exo.Cobalt else Exo.Mist)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) { PhIcon(icon, tint = Color.White, size = 18.dp); Spacer(Modifier.width(8.dp)) }
        Text(text, style = ExoType.bodyStrong, color = Color.White)
    }
}

@Composable
fun SecondaryButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null,
    bg: Color = Exo.Porcelain, fg: Color = Exo.Ink, enabled: Boolean = true,
) {
    Row(
        modifier
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.4f)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) { PhIcon(icon, tint = fg, size = 18.dp); Spacer(Modifier.width(7.dp)) }
        Text(text, style = ExoType.bodyStrong, color = fg)
    }
}

@Composable
fun FieldLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = ExoType.label, color = Exo.Ink2, modifier = modifier.padding(bottom = 6.dp))
}

/** Compact bordered input used across sheets. */
@Composable
fun BoxField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    singleLine: Boolean = true,
    numeric: Boolean = false,
    textStyle: TextStyle = ExoType.bodyStrong.copy(color = Exo.Ink),
    minLines: Int = 1,
    enabled: Boolean = true,
) {
    // The whole bordered box is the text field, so a tap anywhere in it (label included) starts typing.
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = singleLine,
        minLines = minLines,
        enabled = enabled,
        textStyle = textStyle,
        cursorBrush = SolidColor(Exo.Cobalt),
        keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
        modifier = modifier
            .border(BorderStroke(1.dp, Exo.Line), RoundedCornerShape(11.dp))
            .alpha(if (enabled) 1f else 0.45f),
        decorationBox = { inner ->
            Column(Modifier.padding(horizontal = 11.dp, vertical = 7.dp)) {
                if (label != null) Text(label, style = ExoType.tiny, color = Exo.Mist)
                Box(Modifier.fillMaxWidth()) { inner() }
            }
        },
    )
}

val Swatches = listOf(
    0xFF23262E.toInt(), 0xFF1F3AA8.toInt(), 0xFF3346F0.toInt(), 0xFFB3261E.toInt(), 0xFFE5484D.toInt(),
    0xFF1E7F4F.toInt(), 0xFFFFD84A.toInt(), 0xFF8C909A.toInt(), 0xFFFFFFFF.toInt(),
)

@Composable
fun SwatchRow(selected: Int, onPick: (Int) -> Unit, modifier: Modifier = Modifier, colors: List<Int> = Swatches) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        colors.forEach { c ->
            val on = (c or 0xFF000000.toInt()) == (selected or 0xFF000000.toInt())
            Box(
                Modifier
                    .size(28.dp)
                    .then(if (on) Modifier.border(2.dp, Exo.Cobalt, CircleShape).padding(4.dp) else Modifier)
                    .clip(CircleShape)
                    .background(Color(c))
                    .border(1.dp, Exo.Line, CircleShape)
                    .clickable { onPick(c) },
            )
        }
    }
}

fun colorHex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

fun parseHex(s: String): Int? = runCatching {
    val t = s.trim().removePrefix("#")
    if (t.length != 6) null else (0xFF000000.toInt() or t.toInt(16))
}.getOrNull()

@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .border(1.dp, Exo.Line, RoundedCornerShape(11.dp))
            .padding(3.dp),
    ) {
        options.forEachIndexed { i, o ->
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (i == selected) Exo.Ink else Color.Transparent)
                    .clickable { onSelect(i) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) { Text(o, style = ExoType.label, color = if (i == selected) Exo.OnInk else Exo.Ink2) }
        }
    }
}

@Composable
fun Stepper(value: String, onMinus: () -> Unit, onPlus: () -> Unit, modifier: Modifier = Modifier, label: String? = null) {
    Row(
        modifier
            .border(1.dp, Exo.Line, RoundedCornerShape(11.dp))
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBtn(Ph.minus, onMinus, size = 34.dp, iconSize = 16.dp)
        Column(Modifier.width(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (label != null) Text(label, style = ExoType.tiny, color = Exo.Mist)
            Text(value, style = ExoType.bodyStrong, color = Exo.Ink)
        }
        IconBtn(Ph.plus, onPlus, size = 34.dp, iconSize = 16.dp)
    }
}
