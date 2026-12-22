package com.healthexport.sync.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** A progress ring with anything in the middle. */
@Composable
fun Ring(fraction: Float, color: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var target by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(fraction) { target = fraction.coerceIn(0f, 1f) }
    val shown by animateFloatAsState(target, tween(800), label = "ring")
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 12.dp.toPx()
            val box = Size(size.width - w, size.height - w)
            val at = Offset(w / 2, w / 2)
            drawArc(color.copy(alpha = 0.16f), 0f, 360f, false, at, box, style = Stroke(w))
            if (shown > 0f) drawArc(color, -90f, 360f * shown, false, at, box, style = Stroke(w, cap = StrokeCap.Round))
        }
        content()
    }
}

/** The last few weeks as a small line with a soft fill and a dot on the newest day. */
@Composable
fun Sparkline(values: List<Double>, modifier: Modifier, color: Color) {
    Canvas(modifier) {
        if (values.size < 2) return@Canvas
        val pad = 4.dp.toPx()
        val min = values.min()
        val span = values.max() - min
        val step = (size.width - 2 * pad) / (values.size - 1)
        fun at(i: Int) = Offset(
            pad + i * step,
            if (span <= 0) size.height / 2 else (pad + (1 - (values[i] - min) / span) * (size.height - 2 * pad)).toFloat()
        )
        val line = Path().apply { values.indices.forEach { i -> at(i).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } } }
        val fill = Path().apply {
            addPath(line)
            lineTo(at(values.lastIndex).x, size.height)
            lineTo(at(0).x, size.height)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.22f), color.copy(alpha = 0f))))
        drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, 3.5.dp.toPx(), at(values.lastIndex))
    }
}

/**
 * The detail chart. Totals (steps, minutes) are bars from zero; levels (heart rate, weight, bedtime) are a line on
 * their own scale. Days without data stay empty instead of being joined up. The band is the person's normal range.
 */
@Composable
fun DayChart(
    points: List<DayPoint>, days: Int, unit: String, bars: Boolean, normal: ClosedFloatingPointRange<Double>?, color: Color, modifier: Modifier = Modifier
) {
    val end = points.lastOrNull()?.date ?: return
    val start = end.minusDays(days - 1L)
    val shown = points.filter { it.date >= start }
    var picked by remember(points, days) { mutableStateOf<DayPoint?>(null) }
    val focus = picked ?: shown.last()

    val top0 = maxOf(shown.maxOf { it.value }, normal?.endInclusive ?: Double.NEGATIVE_INFINITY)
    val low0 = if (bars) 0.0 else minOf(shown.minOf { it.value }, normal?.start ?: Double.POSITIVE_INFINITY)
    val room = if (bars) 0.0 else ((top0 - low0) * 0.12).takeIf { it > 0 } ?: 1.0
    val low = low0 - room
    val top = (top0 + if (bars) top0 * 0.05 else room).let { if (it <= low) low + 1 else it }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(Format.axis(focus.value, unit), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(Format.shortDay(focus.date), style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(bottom = 3.dp))
        }
        Canvas(
            Modifier.fillMaxWidth().height(190.dp).pointerInput(shown, days) {
                detectTapGestures { tap ->
                    val day = (tap.x / size.width * days).toInt().coerceIn(0, days - 1)
                    picked = shown.minByOrNull { kotlin.math.abs(ChronoUnit.DAYS.between(start, it.date) - day) }
                }
            }
        ) {
            fun y(v: Double) = (size.height * (1 - (v - low) / (top - low))).toFloat()
            val slot = size.width / days
            fun x(d: LocalDate) = (ChronoUnit.DAYS.between(start, d) + 0.5f) * slot
            for (i in 0..3) (size.height * i / 3f).let { drawLine(grid, Offset(0f, it), Offset(size.width, it), 1.dp.toPx()) }
            normal?.let {
                val a = y(it.endInclusive)
                drawRect(color.copy(alpha = 0.12f), Offset(0f, a), Size(size.width, (y(it.start) - a).coerceAtLeast(2.dp.toPx())))
            }
            if (bars) {
                val w = (slot * 0.68f).coerceAtLeast(1.5f)
                shown.forEach { p ->
                    val h = size.height - y(p.value)
                    if (h > 0) drawRoundRect(
                        if (p == focus) color else color.copy(alpha = 0.45f), Offset(x(p.date) - w / 2, y(p.value)), Size(w, h),
                        CornerRadius(minOf(w / 2, 5.dp.toPx()))
                    )
                }
            } else {
                val path = Path()
                var last: LocalDate? = null
                shown.forEach { p ->
                    // Join up to a week (weight is often weekly), leave longer gaps open
                    if (last == null || ChronoUnit.DAYS.between(last, p.date) > 7) path.moveTo(x(p.date), y(p.value)) else path.lineTo(x(p.date), y(p.value))
                    last = p.date
                }
                drawPath(path, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                if (days <= 30) shown.forEach { drawCircle(color, 2.5.dp.toPx(), Offset(x(it.date), y(it.value))) }
                drawCircle(color, 6.dp.toPx(), Offset(x(focus.date), y(focus.value)))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(Format.shortDay(start), style = MaterialTheme.typography.labelMedium, color = muted)
            Text(Format.shortDay(end), style = MaterialTheme.typography.labelMedium, color = muted)
        }
    }
}

data class Part(val label: String, val minutes: Double, val color: Color)

/** Sleep stages as one split bar with a legend. */
@Composable
fun StageBar(parts: List<Part>) {
    val real = parts.filter { it.minutes >= 1 }
    if (real.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            real.forEach { Box(Modifier.weight(it.minutes.toFloat()).fillMaxHeight().background(it.color)) }
        }
        Row(Modifier.fillMaxWidth()) {
            real.forEach { p ->
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).background(p.color, CircleShape))
                        Spacer(Modifier.width(5.dp))
                        Text(p.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(Format.hours(p.minutes / 60), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
