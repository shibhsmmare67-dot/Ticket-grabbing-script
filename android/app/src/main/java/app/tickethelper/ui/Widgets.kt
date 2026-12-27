/** 各页面共用的零件。 */
package app.tickethelper.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.TimePickerDialogDefaults
import androidx.compose.material3.TimePickerDisplayMode
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

@Composable
fun Glyph(icon: Int, description: String?, modifier: Modifier = Modifier) =
    Icon(painterResource(icon), description, modifier.size(24.dp))

/* ---- 票 ---- */

val CORNER = 14.dp
private val NOTCH = 9.dp

/** 一张票：[face] 是票面，撕口以下的 [stub] 是副券。 */
@Composable
fun Ticket(paper: Paper, modifier: Modifier = Modifier, stub: @Composable ColumnScope.() -> Unit, face: @Composable ColumnScope.() -> Unit) =
    PaperTheme(paper) {
        val line = MaterialTheme.colorScheme.outline
        val inside = Modifier.fillMaxWidth()
        Column(modifier) {
            Column(
                inside.clip(HalfTicket(tearOnTop = false)).background(Brush.verticalGradient(listOf(paper.top, paper.bottom)))
                    .background(TEXTURE).padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp),
                content = face,
            )
            Column(
                inside.clip(HalfTicket(tearOnTop = true)).background(paper.bottom).background(TEXTURE)
                    .drawBehind {
                        val gap = 16.dp.toPx()
                        val dashes = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                        drawLine(line, Offset(gap, 0f), Offset(size.width - gap, 0f), 3.dp.toPx(), pathEffect = dashes)
                    }
                    .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 18.dp),
                content = stub,
            )
        }
    }

/** 纸上的斜纹。 */
private val TEXTURE = Color.White.copy(alpha = .16f).let { stripe ->
    Brush.linearGradient(
        0f to stripe, .22f to stripe, .22f to Color.Transparent, 1f to Color.Transparent,
        start = Offset.Zero, end = Offset(24f, 11f), tileMode = TileMode.Repeated,
    )
}

/** 票的一半：外侧是圆角，撕口那侧的两个角各缺四分之一圆，上下拼起来就是半圆缺口。 */
private class HalfTicket(private val tearOnTop: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val (width, height) = size
        val corner = with(density) { CORNER.toPx() }
        val notch = with(density) { NOTCH.toPx() }
        val path = Path().apply {
            arcTo(Rect(0f, 0f, 2 * corner, 2 * corner), 180f, 90f, forceMoveTo = true)
            arcTo(Rect(width - 2 * corner, 0f, width, 2 * corner), 270f, 90f, forceMoveTo = false)
            arcTo(Rect(Offset(width, height), notch), 270f, -90f, forceMoveTo = false)
            arcTo(Rect(Offset(0f, height), notch), 0f, -90f, forceMoveTo = false)
            close()
            if (tearOnTop) transform(Matrix().apply { translate(0f, height); scale(1f, -1f) }) // 上下翻过来
        }
        return Outline.Generic(path)
    }
}

/** 白底的一块内容。 */
@Composable
fun Panel(title: String?, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Card(
    modifier.fillMaxWidth(), shape = RoundedCornerShape(CORNER),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
) {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), Arrangement.spacedBy(10.dp)) {
        title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        content()
    }
}

/* ---- 表单 ---- */

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, warn: Boolean = false, align: TextAlign? = null) = Text(
    text, modifier, style = MaterialTheme.typography.bodyMedium, textAlign = align,
    color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
)

/** 文字按钮，和正文左边对齐。 */
@Composable
fun Link(text: String, enabled: Boolean = true, color: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) = TextButton(
    onClick, Modifier.defaultMinSize(minWidth = 1.dp), // 不然字少时会居中，看着没对齐
    enabled = enabled, colors = ButtonDefaults.textButtonColors(contentColor = color), contentPadding = PaddingValues(vertical = 8.dp),
) { Text(text) }

/** 窄格子里的字：跟着系统字号变大，但最大到 [limit]，免得放不下。 */
@Composable
fun capped(size: TextUnit, limit: Dp): TextUnit = with(LocalDensity.current) { minOf(size.toPx(), limit.toPx()).toSp() }

@Composable
fun Section(label: String, content: @Composable ColumnScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    content()
}

/** 一排可以点选的小方块。 */
@Composable
fun <T> Chips(options: Iterable<T>, isChosen: (T) -> Boolean, label: (T) -> String, onClick: (T) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in options) {
            FilterChip(
                selected = isChosen(option), onClick = { onClick(option) }, modifier = Modifier.widthIn(min = 48.dp),
                label = { Text(label(option), Modifier.widthIn(min = 16.dp), textAlign = TextAlign.Center) },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = .55f),
                    labelColor = MaterialTheme.colorScheme.onSurface,
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
        }
    }

@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, hint: String = "", limit: Int = 60, lines: Int = 1) = OutlinedTextField(
    value, { onChange(it.take(limit)) }, Modifier.fillMaxWidth(),
    label = { Text(label) }, placeholder = { Text(hint) }, singleLine = lines == 1, minLines = lines, maxLines = 6,
    shape = RoundedCornerShape(8.dp), colors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedContainerColor = MaterialTheme.colorScheme.surface,
    ),
)

/** 点开来选的格子。 */
@Composable
fun PickField(label: String, value: String?, modifier: Modifier = Modifier, onClick: () -> Unit) = Surface(
    onClick, modifier, shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
) {
    Column(Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value ?: "点这里选", style = MaterialTheme.typography.bodyLarge, color = if (value == null) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified)
    }
}

/* ---- 选日期和时间 ---- */

@Composable
private fun Choose(label: String, enabled: Boolean = true, onClick: () -> Unit) = TextButton(onClick, enabled = enabled) { Text(label) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateDialog(start: LocalDate?, today: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    fun dayOf(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
    fun millisOf(day: LocalDate) = day.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    val state = rememberDatePickerState(
        initialSelectedDateMillis = start?.let(::millisOf),
        initialDisplayedMonthMillis = millisOf(start ?: today),
        yearRange = today.year..today.year + 1,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = dayOf(utcTimeMillis) >= today
        },
    )
    DatePickerDialog(
        onDismiss,
        confirmButton = {
            Choose("确定", enabled = state.selectedDateMillis != null) {
                onPick(dayOf(checkNotNull(state.selectedDateMillis)))
                onDismiss()
            }
        },
        dismissButton = { Choose("取消", onClick = onDismiss) },
    ) {
        // 矮的手机放不下整个月，要能滚动
        DatePicker(state, Modifier.verticalScroll(rememberScrollState()).padding(top = 12.dp), title = null, headline = null, showModeToggle = false)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeDialog(start: LocalTime?, onDismiss: () -> Unit, onPick: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(start?.hour ?: 12, start?.minute ?: 0, is24Hour = true)
    var mode by remember { mutableStateOf(TimePickerDisplayMode.Picker) }
    TimePickerDialog(
        onDismiss,
        confirmButton = {
            Choose("确定") {
                onPick(LocalTime.of(state.hour, state.minute))
                onDismiss()
            }
        },
        title = { TimePickerDialogDefaults.Title(mode) },
        modeToggleButton = {
            TimePickerDialogDefaults.DisplayModeToggle(
                onDisplayModeChange = {
                    mode = if (mode == TimePickerDisplayMode.Picker) TimePickerDisplayMode.Input else TimePickerDisplayMode.Picker
                },
                displayMode = mode,
            )
        },
        dismissButton = { Choose("取消", onClick = onDismiss) },
    ) { if (mode == TimePickerDisplayMode.Picker) TimePicker(state) else TimeInput(state) }
}
