package dev.awake.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.awake.RotationMode
import dev.awake.Schedule
import dev.awake.Scheduler
import dev.awake.Settings
import dev.awake.SettingsStore
import dev.awake.Status
import dev.awake.TriggerKind

/** Schedules get their own tab: each one is drawn as what starts it, what it changes, and what ends it. */
@Composable
fun SchedulesScreen(s: Settings, status: Status, perms: Perms) = Page("Schedules", status, scheduleLines(s, status)) {
    var editing by remember { mutableStateOf<Schedule?>(null) }
    SettingsGroup(null, listOf {
        SwitchRow("Schedules", "Change settings at certain times: from a time, sunrise or sunset, until a time or until you fall asleep",
            s.schedulesOn, { v -> SettingsStore.update { it.copy(schedulesOn = v) } }, Icons.Rounded.Event)
    })
    Reveal(s.schedulesOn) {
        Column {
            s.schedules.forEach { sc ->
                ScheduleFlow(sc, active = sc.id in status.activeScheduleIds, masterOn = s.schedulesOn, noSleep = sc.cannotSeeSleep(s), perms) { editing = sc }
            }
        }
    }
    SettingsGroup(null, visible = s.schedulesOn, rows = listOf {
        ActionRow("New schedule", "Starts as a bedtime example you can change", Icons.Rounded.Add) { editing = newSchedule() }
    })
    editing?.let { sc -> ScheduleSheet(sc, s, perms, onDismiss = { editing = null }) }
}

internal fun scheduleLines(s: Settings, st: Status): List<LiveLine> = buildList {
    if (!s.schedulesOn) add(LiveLine(Icons.Rounded.EventBusy, "Schedules are off"))
    else if (st.activeSchedules.isEmpty()) add(LiveLine(Icons.Rounded.Event, "No schedule active right now"))
    else add(LiveLine(Icons.Rounded.EventAvailable, "Active now: ${st.activeSchedules.joinToString()}"))
}

private fun triggerIcon(kind: TriggerKind): ImageVector = when (kind) {
    TriggerKind.TIME -> Icons.Rounded.Schedule
    TriggerKind.SUNRISE -> Icons.Rounded.WbSunny
    TriggerKind.SUNSET -> Icons.Rounded.WbTwilight
    TriggerKind.ASLEEP -> Icons.Rounded.Bedtime
}

@Composable
private fun ScheduleFlow(sc: Schedule, active: Boolean, masterOn: Boolean, noSleep: Boolean, perms: Perms, onEdit: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onEdit,
        shape = RoundedCornerShape(24.dp),
        color = if (active) colors.secondaryContainer else colors.surfaceBright,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 12.dp),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(sc.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    Text(
                        when {
                            active -> "Active now"
                            !masterOn -> "Schedules are off"
                            !sc.enabled -> "Off"
                            else -> daysText(sc.days)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
                    )
                }
                Switch(sc.enabled, { v ->
                    SettingsStore.update { st -> st.copy(schedules = st.schedules.map { if (it.id == sc.id) it.copy(enabled = v) else it }) }
                    if (v && sc.changes.usesCamera) perms.askCamera {} // only asks if it isn't allowed yet
                }, modifier = Modifier.semantics { contentDescription = sc.name })
            }
            Spacer(Modifier.height(12.dp))
            val changes = changeSteps(sc)
            FlowStep(triggerIcon(sc.start.kind), "Starts", Scheduler.describe(sc.start).replaceFirstChar { it.uppercase() }, line = true)
            if (changes.isEmpty()) FlowStep(Icons.Rounded.Tune, "Changes", "Nothing yet: tap to choose", line = true)
            changes.forEachIndexed { i, (icon, text) -> FlowStep(icon, if (i == 0) "Changes" else null, text, line = true) }
            FlowStep(triggerIcon(sc.end.kind), "Ends", Scheduler.describe(sc.end).replaceFirstChar { it.uppercase() } + ", then back to your own settings", line = false)
            if (noSleep) Text("Falling asleep is off, so this runs for 16 hours. Open it and save to turn that on.",
                style = MaterialTheme.typography.bodyMedium, color = colors.error, modifier = Modifier.padding(top = 12.dp))
        }
    }
}

private fun changeSteps(sc: Schedule): List<Pair<ImageVector, String>> = buildList {
    val o = sc.changes
    fun onOff(v: Boolean?) = if (v == true) "on" else "off"
    o.keepOn?.let { add(Icons.Rounded.Coffee to "Caffeinate ${onOff(it)}") }
    o.faceMode?.let { add(Icons.Rounded.Visibility to "Eye presence ${onOff(it)}") }
    o.asleepMode?.let { add(Icons.Rounded.Bedtime to "Falling asleep ${onOff(it)}") }
    o.heldMode?.let { add(Icons.Rounded.PanTool to "Hand presence ${onOff(it)}") }
    o.tiltMode?.let { add(Icons.Rounded.ScreenRotationAlt to "Angle ${onOff(it)}") }
    o.rotation?.let { add(Icons.Rounded.ScreenRotation to "Rotation: ${it.label}" + if (it == RotationMode.SYSTEM) " (Android decides)" else "") }
}

/** One step of the flow: a dot on a line down the left, a small label, and what happens. */
@Composable
private fun FlowStep(icon: ImageVector, label: String?, text: String, line: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.height(IntrinsicSize.Min)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(36.dp).fillMaxHeight()) {
            Box(Modifier.size(36.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = colors.onPrimaryContainer, modifier = Modifier.size(20.dp))
            }
            if (line) Box(Modifier.width(2.dp).weight(1f).background(colors.outlineVariant))
        }
        Column(Modifier.padding(start = 14.dp, bottom = if (line) 12.dp else 0.dp).heightIn(min = 36.dp), verticalArrangement = Arrangement.Center) {
            if (label != null) Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
