package com.healthexport.sync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.healthexport.sync.status.Light
import com.healthexport.sync.status.StatusView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class Tab(val label: String, val icon: ImageVector) {
    TODAY("Today", Icons.Rounded.Today), TRENDS("Trends", Icons.AutoMirrored.Rounded.ShowChart), SYNC("Sync", Icons.Rounded.Sync)
}

@Composable
fun Light.color(): Color = LocalHealthColors.current.let {
    when (this) {
        Light.GREEN -> it.good
        Light.AMBER -> it.warn
        Light.RED -> it.bad
        Light.GREY -> it.other
    }
}

/** Header, status light and bottom bar around every screen. The light is always visible; tapping it opens Sync. */
@Composable
fun AppShell(tab: Tab, onTab: (Tab) -> Unit, status: StatusView, showTabs: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(
        bottomBar = {
            if (showTabs) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(selected = t == tab, onClick = { onTab(t) }, icon = { Icon(t.icon, null) }, label = { Text(t.label) })
                }
            }
        }
    ) { inner ->
        key(tab, showTabs) { // each tab starts at the top
            Column(
                Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (showTabs) tab.label else "Health Export Sync", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        if (showTabs && tab == Tab.TODAY) Text(
                            LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (showTabs && tab != Tab.SYNC) StatusPill(status) { onTab(Tab.SYNC) }
                }
                content()
            }
        }
    }
}

@Composable
private fun StatusPill(status: StatusView, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).background(status.light.color(), CircleShape))
            Spacer(Modifier.width(8.dp))
            val short = when {
                status.light == Light.GREEN -> status.title.removeSuffix("...").replace("Connected, first sync coming", "Connected")
                status.light == Light.AMBER -> "Check sync"
                else -> "Sync problem"
            }
            Text(short, style = MaterialTheme.typography.labelLarge)
        }
    }
}
