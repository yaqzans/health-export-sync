package com.healthexport.sync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.MonitorWeight
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate

private val muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
private fun Kind.color(): Color = LocalHealthColors.current.let {
    when (this) {
        Kind.ACTIVITY -> it.activity
        Kind.SLEEP -> it.sleep
        Kind.HEART -> it.heart
        Kind.BODY -> it.body
        Kind.OTHER -> it.other
    }
}

private val Kind.icon: ImageVector
    get() = when (this) {
        Kind.ACTIVITY -> Icons.AutoMirrored.Rounded.DirectionsRun
        Kind.SLEEP -> Icons.Rounded.Bedtime
        Kind.HEART -> Icons.Rounded.Favorite
        Kind.BODY -> Icons.Rounded.MonitorWeight
        Kind.OTHER -> Icons.Rounded.Watch
    }

@Composable
private fun Trend.color(): Color = when (this) {
    Trend.BETTER -> LocalHealthColors.current.good
    Trend.WORSE, Trend.CHANGED -> LocalHealthColors.current.warn
    else -> muted
}

/** The app's one card style: flat, rounded, with an optional tap. */
@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = MaterialTheme.shapes.medium
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    val body: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
    if (onClick != null) Card(onClick, modifier.fillMaxWidth(), shape = shape, colors = colors, content = body)
    else Card(modifier.fillMaxWidth(), shape = shape, colors = colors, content = body)
}

@Composable
private fun PanelHeader(kind: Kind, title: String, note: String = "") {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconBadge(kind.icon, kind.color())
        Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.labelLarge, color = muted)
    }
}

@Composable
private fun IconBadge(icon: ImageVector, color: Color) {
    Box(Modifier.size(32.dp).background(color.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(18.dp), tint = color)
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
}

@Composable
private fun BigReading(r: Format.Reading) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(r.number, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        if (r.unit.isNotEmpty()) {
            Spacer(Modifier.width(4.dp))
            Text(r.unit, style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(bottom = 4.dp))
        }
    }
}

@Composable
private fun SmallStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun TrendLine(m: MetricCard) {
    val c = m.trend.color()
    Row(verticalAlignment = Alignment.CenterVertically) {
        val icon = when {
            !m.unusual -> null
            m.status.contains("higher") || m.status.contains("later") -> Icons.AutoMirrored.Rounded.TrendingUp
            else -> Icons.AutoMirrored.Rounded.TrendingDown
        }
        if (icon != null) {
            Icon(icon, null, Modifier.size(16.dp), tint = c)
            Spacer(Modifier.width(4.dp))
        }
        Text(m.trendText, style = MaterialTheme.typography.bodySmall, color = c)
    }
}

@Composable
fun EmptyData() {
    Panel {
        Text("Nothing to show yet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Your numbers appear here after the first sync. If it stays empty, check that your watch or fitness app shares its data with Health Connect.",
            style = MaterialTheme.typography.bodyMedium, color = muted
        )
    }
}

/* ============================== TODAY ============================== */

@Composable
fun TodayTab(model: DashboardModel, today: LocalDate = LocalDate.now(), onCopyForAi: (String) -> Unit = {}) {
    var open by remember { mutableStateOf<String?>(null) }
    val onOpen = { m: MetricCard -> open = m.label }
    if (model.isEmpty) return EmptyData()

    ActivityPanel(model, today, onOpen)
    model.night?.let { SleepPanel(it, model, today, onOpen) }
    HeartPanel(model, today, onOpen)
    if (model.aiText.isNotBlank()) AiPanel { onCopyForAi(model.aiText) }
    WeekPanel(model, onOpen)
    model.exerciseWeekMin?.let { ExercisePanel(it) }
    if (model.workouts.isNotEmpty()) WorkoutsPanel(model.workouts, today)
    if (model.patterns.isNotEmpty()) PatternsPanel(model.patterns)
    MetricSheet(open?.let { model.metric(it) }, today) { open = null }
}

/** Today's value when there is one, otherwise the last full day, and which of the two it is. */
private fun latest(m: MetricCard, today: LocalDate): Pair<Format.Reading, String> =
    if (m.today.isNotBlank()) Format.reading(m.today, m.unit) to "Today"
    else Format.reading(m.lastDay, m.unit) to Format.day(m.lastDate, today)

@Composable
private fun ActivityPanel(model: DashboardModel, today: LocalDate, onOpen: (MetricCard) -> Unit) {
    val steps = model.metric("Steps")
    val extras = listOf("Distance", "Active calories", "Total calories burned", "Logged exercise", "Active Zone Minutes").mapNotNull(model::metric)
    val main = steps ?: extras.firstOrNull() ?: return
    val (reading, day) = latest(main, today)
    // Only numbers from the same day are shown side by side
    val sameDay = extras.filter { it != main && latest(it, today).second == day }.take(3)
    Panel(onClick = { onOpen(main) }) {
        PanelHeader(Kind.ACTIVITY, "Activity", if (day == "Today") "So far today" else day)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            val value = main.today.ifBlank { main.lastDay }.toDoubleOrNull()
            val usual = main.avg30.toDoubleOrNull()?.takeIf { it > 0 }
            val fraction = if (value != null && usual != null) (value / usual).toFloat() else null
            Ring(fraction ?: 0f, Kind.ACTIVITY.color(), Modifier.size(136.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(reading.number, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(reading.unit.ifBlank { main.label.lowercase() }, style = MaterialTheme.typography.labelMedium, color = muted)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                sameDay.forEach { SmallStat(it.label, latest(it, today).first.text) }
                if (fraction != null) SmallStat("Of your 30-day average", "${Math.round(fraction * 100)}%")
            }
        }
    }
}

@Composable
private fun SleepPanel(n: Night, model: DashboardModel, today: LocalDate, onOpen: (MetricCard) -> Unit) {
    val m = model.metric("Sleep")
    val c = Kind.SLEEP.color()
    val day = Format.day(n.date, today)
    Panel(onClick = m?.let { { onOpen(it) } }) {
        PanelHeader(Kind.SLEEP, "Sleep", if (day == "Today") "Last night" else day)
        Row(verticalAlignment = Alignment.Bottom) {
            Box(Modifier.weight(1f)) { BigReading(Format.Reading(Format.hours(n.hours), "")) }
            if (n.bedtime.isNotBlank() && n.wake.isNotBlank()) {
                Text("${Format.clock(n.bedtime)} to ${Format.clock(n.wake)}", style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(bottom = 4.dp))
            }
        }
        n.lightMin?.let { light ->
            StageBar(
                listOf(
                    Part("Deep", n.deepMin ?: 0.0, c), Part("REM", n.remMin ?: 0.0, c.copy(alpha = 0.65f)),
                    Part("Light", light, c.copy(alpha = 0.32f)), Part("Awake", n.awakeMin ?: 0.0, LocalHealthColors.current.body.copy(alpha = 0.7f))
                )
            )
        }
        m?.let { TrendLineWithAverage(it) }
    }
}

@Composable
private fun TrendLineWithAverage(m: MetricCard) {
    if (m.avg7.isBlank()) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("7-day average ${Format.reading(m.avg7, m.unit).text}", style = MaterialTheme.typography.bodySmall, color = muted)
        if (m.unusual) TrendLine(m)
    }
}

@Composable
private fun HeartPanel(model: DashboardModel, today: LocalDate, onOpen: (MetricCard) -> Unit) {
    val main = model.metric("Resting heart rate") ?: model.metric("Average heart rate") ?: return
    val (reading, day) = latest(main, today)
    val extras = listOf("Average heart rate", "HRV (RMSSD)", "Blood oxygen (SpO2)", "Breathing rate (sleep)")
        .mapNotNull(model::metric).filter { it != main }.take(3)
    Panel(onClick = { onOpen(main) }) {
        PanelHeader(Kind.HEART, main.label, day)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { BigReading(reading) }
            if (main.series.isNotEmpty()) Sparkline(main.series, Modifier.width(130.dp).height(48.dp), Kind.HEART.color())
        }
        TrendLineWithAverage(main)
        if (extras.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                extras.forEach { SmallStat(shortLabel(it.label), latest(it, today).first.text, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun WeekPanel(model: DashboardModel, onOpen: (MetricCard) -> Unit) {
    val unusual = model.metrics.filter { it.unusual && it.kind != Kind.OTHER }
    // With no history to compare against, saying "all normal" would be a guess
    if (unusual.isEmpty() && model.metrics.none { it.trend == Trend.USUAL }) return
    SectionTitle("This week")
    Panel {
        if (unusual.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.CheckCircle, null, tint = LocalHealthColors.current.good)
                Column {
                    Text("Nothing out of the ordinary", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("Your averages are close to your last 90 days.", style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
        }
        unusual.forEachIndexed { i, m ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(m) }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconBadge(m.kind.icon, m.kind.color())
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(m.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    TrendLine(m)
                }
                Text(Format.reading(m.avg7, m.unit).text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = muted)
            }
        }
    }
}

@Composable
private fun ExercisePanel(minutes: Double) {
    Panel {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Weekly exercise", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text("${Format.number(minutes, 0)} of 150 min", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
        LinearProgressIndicator(
            progress = { (minutes / 150).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(8.dp),
            color = Kind.ACTIVITY.color(), trackColor = Kind.ACTIVITY.color().copy(alpha = 0.16f), gapSize = 0.dp, drawStopIndicator = {}
        )
        Text("Logged workouts in the last 7 days. The WHO suggests at least 150 minutes of moderate activity a week.", style = MaterialTheme.typography.bodySmall, color = muted)
    }
}

@Composable
private fun WorkoutsPanel(workouts: List<WorkoutRow>, today: LocalDate) {
    var all by remember { mutableStateOf(false) }
    SectionTitle("Recent workouts")
    Panel {
        (if (all) workouts else workouts.take(3)).forEachIndexed { i, w ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Rounded.FitnessCenter, Kind.ACTIVITY.color())
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(Format.workoutName(w.type), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(Format.day(w.date, today), Format.clock(w.start)).filter { it.isNotBlank() }.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall, color = muted
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    if (w.minutes.isNotBlank()) Text(Format.reading(w.minutes, "min").text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    if (w.avgHr.isNotBlank()) Text("${w.avgHr} bpm avg", style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
        }
        if (workouts.size > 3) TextButton(onClick = { all = !all }) { Text(if (all) "Show fewer" else "Show all ${workouts.size}") }
    }
}

@Composable
private fun PatternsPanel(patterns: List<String>) {
    SectionTitle("Patterns in your data")
    Panel {
        patterns.forEach { p ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconBadge(Icons.Rounded.Insights, MaterialTheme.colorScheme.primary)
                Text(p, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(top = 5.dp))
            }
        }
        Text("These things tend to happen together. That does not mean one causes the other.", style = MaterialTheme.typography.bodySmall, color = muted)
    }
}

@Composable
private fun AiPanel(onCopy: () -> Unit) {
    SectionTitle("Use it with an AI")
    Panel {
        Text(
            "Copies a summary of your data and your notes. Paste it into ChatGPT, Gemini, Claude or any other AI, then ask what you like.",
            style = MaterialTheme.typography.bodyMedium, color = muted
        )
        Button(onClick = onCopy, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Copy for AI")
        }
    }
}

/* ============================== TRENDS ============================== */

@Composable
fun TrendsTab(model: DashboardModel, today: LocalDate = LocalDate.now()) {
    var open by remember { mutableStateOf<String?>(null) }
    if (model.isEmpty) return EmptyData()
    Text("7-day averages. Tap any tile for its history.", style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(start = 4.dp))
    Kind.entries.forEach { kind ->
        val group = model.metrics.filter { it.kind == kind }
        if (group.isEmpty()) return@forEach
        SectionTitle(kind.title)
        group.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { m -> MetricTile(m, today, Modifier.weight(1f).fillMaxHeight()) { open = m.label } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    MetricSheet(open?.let { model.metric(it) }, today) { open = null }
}

@Composable
private fun MetricTile(m: MetricCard, today: LocalDate, modifier: Modifier, onClick: () -> Unit) {
    Panel(modifier, onClick) {
        Text(shortLabel(m.label), style = MaterialTheme.typography.labelLarge, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (m.avg7.isNotBlank()) BigReading(Format.reading(m.avg7, m.unit))
        else Column {
            BigReading(Format.reading(m.lastDay, m.unit))
            Text(Format.day(m.lastDate, today), style = MaterialTheme.typography.bodySmall, color = muted)
        }
        val recent = m.points.takeLast(30).map { it.value }
        if (recent.size >= 3) Sparkline(recent, Modifier.fillMaxWidth().height(36.dp), m.kind.color()) else Spacer(Modifier.height(36.dp))
        TrendLine(m)
    }
}

private fun shortLabel(label: String) = when (label) {
    "HRV (RMSSD)" -> "HRV"
    "Blood oxygen (SpO2)" -> "Blood oxygen"
    "Breathing rate (sleep)" -> "Breathing rate"
    "Skin temperature (night)" -> "Skin temperature"
    "Average heart rate" -> "Average HR"
    "Resting heart rate" -> "Resting HR"
    "Total calories burned" -> "Total calories"
    "Stress management score" -> "Stress score"
    "Watch wear (hours with HR data)" -> "Watch wear"
    else -> label
}

/** Daily totals start at zero; levels do not. */
private val TOTALS = setOf(
    "Steps", "Distance", "Active calories", "Total calories burned", "Logged exercise", "Active Zone Minutes", "Sleep", "Deep sleep",
    "REM sleep", "Food logged", "Water logged", "Watch wear (hours with HR data)"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MetricSheet(m: MetricCard?, today: LocalDate, onClose: () -> Unit) {
    if (m == null) return
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        MetricDetail(m, today)
    }
}

@Composable
fun MetricDetail(m: MetricCard, today: LocalDate) {
    var days by remember(m.label) { mutableIntStateOf(30) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        PanelHeader(m.kind, m.label.substringBefore(" ("))
        if (m.points.isNotEmpty()) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(7, 30, 90).forEachIndexed { i, d ->
                    SegmentedButton(days == d, { days = d }, SegmentedButtonDefaults.itemShape(i, 3), icon = {}) { Text("$d days") }
                }
            }
            DayChart(m.points, days, m.unit, m.label in TOTALS, normalRange(m), m.kind.color())
        } else Text("No daily history for this one yet.", style = MaterialTheme.typography.bodyMedium, color = muted)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth()) {
                SmallStat("7-day average", Format.reading(m.avg7, m.unit).text, Modifier.weight(1f))
                SmallStat("30-day average", Format.reading(m.avg30, m.unit).text, Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth()) {
                SmallStat(Format.day(m.lastDate, today).ifBlank { "Last day" }, Format.reading(m.lastDay, m.unit).text, Modifier.weight(1f))
                SmallStat("Your usual range", if (m.normal.isBlank()) "Not known yet" else Format.range(m.normal, m.unit), Modifier.weight(1f))
            }
            TrendLine(m)
        }
        if (normalRange(m) != null && m.points.isNotEmpty()) {
            Text("The shaded band is your usual range, worked out from your own last 90 days.", style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}

private fun normalRange(m: MetricCard): ClosedFloatingPointRange<Double>? {
    val p = m.normal.split(" to ").mapNotNull { if (Format.isClock(m.unit)) Format.clockToAxis(it) else it.toDoubleOrNull() }
    return if (p.size == 2 && p[1] >= p[0]) p[0]..p[1] else null
}

/* ============================== SOURCES (Sync tab) ============================== */

@Composable
fun SourcesPanel(model: DashboardModel, onTrust: ((String) -> Unit)? = null) {
    if (model.sources.isEmpty() && model.hints.isEmpty()) return
    SectionTitle("Where your data comes from")
    Panel {
        if (onTrust != null && model.sources.size > 1) {
            TrustRow(model, onTrust)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        var showOld by remember { mutableStateOf(false) }
        val (old, active) = model.sources.partition { it.inactive }
        (if (showOld || active.isEmpty()) active + old else active).forEachIndexed { i, s ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(s.kinds.joinToString(", ") { kindLabel(it) }.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = muted)
                }
                val fresh = when (val d = s.daysSince) {
                    null -> ""
                    0 -> "Today"
                    1 -> "Yesterday"
                    else -> "$d days ago"
                }
                Text(fresh, style = MaterialTheme.typography.labelLarge, color = if ((s.daysSince ?: 0) >= 3 && !s.inactive) LocalHealthColors.current.warn else muted)
            }
        }
        model.hints.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = LocalHealthColors.current.warn) }
        if (old.isNotEmpty() && active.isNotEmpty()) {
            TextButton(onClick = { showOld = !showOld }) { Text(if (showOld) "Hide older sources" else "Show ${old.size} older sources") }
        }
    }
}

/** Two apps often count the same steps differently. Only the user knows which one is their watch. */
@Composable
private fun TrustRow(model: DashboardModel, onTrust: (String) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val now = model.trustFirst.joinToString(", then ") { t ->
        model.sources.firstOrNull { it.pkg.equals(t, true) }?.label ?: DashboardModel.sourceLabel(t).replaceFirstChar { it.uppercase() }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("When apps disagree, trust", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(now.ifEmpty { "The one with the most data" }, style = MaterialTheme.typography.bodySmall, color = muted)
        }
        TextButton(onClick = { choosing = true }) { Text("Change") }
    }
    if (choosing) AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text("Which app should win?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "If two apps record the same day, only one is counted. Pick your watch's app. If it has very little for a day, the fullest app is used instead.",
                    style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(bottom = 8.dp)
                )
                (listOf("" to "The one with the most data") + model.sources.sortedBy { it.inactive }.map { it.trustKey to it.label }.distinctBy { it.first }).forEach { (pkg, label) ->
                    val on = if (pkg.isEmpty()) model.trustFirst.isEmpty() else model.trustFirst.size == 1 && model.trustFirst[0].equals(pkg, true)
                    Row(
                        Modifier.fillMaxWidth().clickable { choosing = false; if (!on) onTrust(pkg) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = on, onClick = null, modifier = Modifier.padding(8.dp))
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { choosing = false }) { Text("Cancel") } }
    )
}

private fun kindLabel(tab: String): String = when (tab) {
    "Activity" -> "activity"
    "Sleep" -> "sleep"
    "Vitals" -> "heart and vitals"
    "BodyMeasurements" -> "body"
    "Nutrition" -> "food and water"
    "CycleTracking" -> "cycle"
    else -> tab
}
