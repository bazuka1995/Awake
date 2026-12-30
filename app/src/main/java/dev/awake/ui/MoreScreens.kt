package dev.awake.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.awake.EventLog
import dev.awake.LogKind
import dev.awake.Overrides
import dev.awake.RotationMode
import dev.awake.Schedule
import dev.awake.Scheduler
import dev.awake.Settings
import dev.awake.SettingsStore
import dev.awake.Status
import dev.awake.Sun
import dev.awake.TiltWatcher
import dev.awake.Trigger
import dev.awake.TriggerKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.sqrt

private fun secText(sec: Int) = when {
    sec < 60 -> "$sec s"
    sec % 60 == 0 -> "${sec / 60} min"
    else -> "${sec / 60} min ${sec % 60} s"
}

@Composable
private fun Hint(text: String) = Text(
    text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(top = 10.dp, start = 4.dp),
)

// ===================== History =====================

private fun LogKind.icon(): ImageVector = when (this) {
    LogKind.ON -> Icons.Rounded.LightMode
    LogKind.OFF -> Icons.Rounded.Bedtime
    LogKind.WARN -> Icons.Rounded.BrightnessLow
    LogKind.ROTATE -> Icons.Rounded.ScreenRotation
    LogKind.APP -> Icons.Rounded.Apps
    LogKind.SLEEP -> Icons.Rounded.Hotel
    LogKind.SCHEDULE -> Icons.Rounded.Event
    LogKind.INFO -> Icons.Rounded.Info
}

/** "Why did my screen turn off?": every decision, newest first. */
@Composable
fun HistorySheet(onDismiss: () -> Unit) {
    val entries by EventLog.entries.collectAsState()
    var onlyOff by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    if (clearing) Confirm("Clear the history?", "Every entry goes, and they can't be brought back.", "Clear", { clearing = false }) { EventLog.clear() }
    val shown = if (onlyOff) entries.filter { it.kind == LogKind.OFF || it.kind == LogKind.WARN || it.kind == LogKind.SLEEP } else entries
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val day = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    // Newest first: stay at the top as entries arrive, unless you've scrolled down to read.
    val list = rememberLazyListState()
    val newest = shown.firstOrNull()?.id
    LaunchedEffect(newest) { if (list.firstVisibleItemIndex <= 2) list.scrollToItem(0) }
    LaunchedEffect(onlyOff) { list.scrollToItem(0) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("History", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            // Plain text, oldest first, of what's shown: to paste into a chat or a bug report.
            TextButton(onClick = {
                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT)
                val text = shown.asReversed().joinToString("\n") { "${stamp.format(Date(it.at))} ${it.kind} ${dev.awake.Diag.withoutEmails(it.text)}" }
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                android.widget.Toast.makeText(context, "Copied ${shown.size} entries", android.widget.Toast.LENGTH_SHORT).show()
            }, enabled = shown.isNotEmpty()) { Text("Copy") }
            TextButton(onClick = { clearing = true }, enabled = entries.isNotEmpty()) { Text("Clear") }
        }
        Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!onlyOff, { onlyOff = false }, { Text("Everything") })
            FilterChip(onlyOff, { onlyOff = true }, { Text("Why it turned off") })
        }
        if (shown.isEmpty()) {
            Text("Nothing yet. Decisions show up here as they happen.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
        }
        LazyColumn(state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
            var lastDay = ""
            shown.forEach { e ->
                val d = day.format(Date(e.at))
                if (d != lastDay) {
                    lastDay = d
                    // Keyed by the entry under it, not the date: a clock or time zone change can bring a day back.
                    item(key = "day-${e.id}") {
                        Text(d, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 4.dp))
                    }
                }
                item(key = e.id) {
                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(e.kind.icon(), null, Modifier.size(20.dp), tint = when (e.kind) {
                        LogKind.ON -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    })
                    Column {
                        Text(e.text, style = MaterialTheme.typography.bodyMedium)
                        Text(time.format(Date(e.at)), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                }
            }
        }
    }
}

// ===================== Eye presence extras =====================

@Composable
fun WarnGroup(s: Settings, perms: Perms) = SettingsGroup("Before sleeping", buildList {
    add {
        SwitchRow("Dim first", if (s.warnBeforeSleep && !perms.overlay) "Can't dim yet: needs \"Display over other apps\""
            else "A moment before the screen goes off. Touch it or look at it to keep it on",
            s.warnBeforeSleep, { v -> SettingsStore.update { it.copy(warnBeforeSleep = v) } }, Icons.Rounded.BrightnessLow,
            more = "This happens when nothing is keeping the screen on any more. If the camera is allowed, it looks for you once first and only dims if it doesn't see you.")
    }
    if (s.warnBeforeSleep && !perms.overlay) add {
        ActionRow("Allow \"Display over other apps\"", "Opens Android's settings", Icons.Rounded.OpenInNew) { perms.askOverlay() }
    }
    if (s.warnBeforeSleep) add {
        var sec by remember(s.warnSec) { mutableFloatStateOf(s.warnSec.toFloat()) }
        ControlRow("Dim for", "${sec.roundToInt()} s", null, Icons.Rounded.Timer) {
            NamedSlider(value = sec, onValueChange = { sec = it }, valueRange = 2f..15f, steps = 12,
                onValueChangeFinished = { SettingsStore.update { it.copy(warnSec = sec.roundToInt()) } })
        }
    }
})

@Composable
fun AsleepGroup(s: Settings, perms: Perms) = SettingsGroup("Falling asleep", buildList {
    add {
        SwitchRow("Pause when I fall asleep",
            if (s.asleepMode && !perms.camera) "Can't check yet: the camera isn't allowed" else
            "When your eyes stay closed, pauses what's playing and lets the screen sleep",
            s.asleepMode, { v ->
                if (v) perms.askCamera { SettingsStore.update { it.copy(asleepMode = true) } }
                else SettingsStore.update { it.copy(asleepMode = false) }
            }, Icons.Rounded.Hotel, more = "It only checks while something plays and you're holding the phone: never with the phone resting on a table or bedside, or with the screen off.")
    }
    if (s.usesAsleep) add {
        var sec by remember(s.asleepSec) { mutableFloatStateOf(s.asleepSec.toFloat()) }
        ControlRow("Eyes closed for", secText(sec.roundToInt()),
            (s.copy(asleepSec = sec.roundToInt()).asleepAfterSec.takeIf { it > sec.roundToInt() }
                ?.let { "Really at least ${secText(it)}: \"Check every\" (above) is longer than this, and it takes two checks. " } ?: "") +
            "Shorter reacts sooner, but may pause when you look down." + if (s.asleepMode) "" else " Used by a schedule.", Icons.Rounded.HourglassBottom,
            more = "Videos keep the screen on until then. With music the screen can go off first, and then the music plays on.") {
            NamedSlider(value = sec, onValueChange = { sec = (it / 15).roundToInt() * 15f }, valueRange = 15f..300f, steps = 18,
                onValueChangeFinished = { SettingsStore.update { it.copy(asleepSec = sec.roundToInt()) } })
        }
    }
})

// ===================== Rotate: inner screen =====================

@Composable
fun UnfoldedGroup(s: Settings, status: Status, perms: Perms) = SettingsGroup("Inner screen (unfolded)", listOf(
    {
        Column(Modifier.padding(16.dp)) {
            Text("Rotation when unfolded", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            ChoiceGroup(
                listOf(null to "Same", RotationMode.SYSTEM to "System", RotationMode.AUTO to "Auto",
                    RotationMode.PORTRAIT to "Portrait", RotationMode.FACE to "Follow face"),
                s.unfoldedRotation,
                { mode ->
                    // One system screen at a time: Face asks for the camera first, Modify system settings after that.
                    val then = {
                        SettingsStore.update { it.copy(unfoldedRotation = mode) }
                        if (mode != null && mode != RotationMode.SYSTEM && !perms.writeSettings) perms.askWriteSettings()
                    }
                    if (mode == RotationMode.FACE) perms.askCamera(then) else then()
                },
            )
            Hint(
                (if (s.unfoldedRotation == null) "Unfolded uses the same rotation as folded."
                else "Unfolded uses ${s.unfoldedRotation.label}; folded uses ${s.rotation.label}. App rules still win.") +
                    if (status.running) "\nRight now: " + (if (status.unfolded) "unfolded" else "folded") else ""
            )
        }
    },
    {
        SwitchRow("Keep on while unfolded", "Reading or watching on the big screen: never sleeps while it's open",
            s.unfoldedKeepOn, { v -> SettingsStore.update { it.copy(unfoldedKeepOn = v) } }, Icons.Rounded.MenuBook)
    },
))

// ===================== Settings: battery guard =====================

@Composable
fun BatteryGroup(s: Settings, status: Status, visible: Boolean) = SettingsGroup("Battery guard", visible = visible, rows = buildList {
    add {
        SwitchRow("Pause camera checks to save battery",
            "When the battery is low and not charging. Hand presence still works",
            s.batteryGuard, { v -> SettingsStore.update { it.copy(batteryGuard = v) } }, Icons.Rounded.BatterySaver,
            more = "Heat protection is always on: when the phone gets hot, Awake checks less, then stops, and the history says why.")
    }
    if (s.batteryGuard) add {
        var min by remember(s.minBattery) { mutableFloatStateOf(s.minBattery.toFloat()) }
        ControlRow("Lowest battery for the camera", "${min.roundToInt()}%", null, Icons.Rounded.Battery3Bar) {
            NamedSlider(value = min, onValueChange = { min = it }, valueRange = 5f..50f, steps = 8,
                onValueChangeFinished = { SettingsStore.update { it.copy(minBattery = min.roundToInt()) } })
        }
    }
    if (status.running) add {
        InfoRow("Camera use today",
            "${status.cameraLooksToday} checks, ${secText(status.cameraSecondsToday)} in total" +
                (status.battery?.let { " · battery $it%" } ?: "") +
                (status.batteryGuardReason?.let { "\nPaused: $it" } ?: ""),
            Icons.Rounded.PhotoCamera)
    }
})

// ===================== Settings: schedules =====================

private val DayLetters = listOf(Calendar.SUNDAY to "S", Calendar.MONDAY to "M", Calendar.TUESDAY to "T",
    Calendar.WEDNESDAY to "W", Calendar.THURSDAY to "T", Calendar.FRIDAY to "F", Calendar.SATURDAY to "S")

/** The week as this country starts it. */
private fun weekFrom(first: Int) = DayLetters.indexOfFirst { it.first == first }.let { DayLetters.drop(it) + DayLetters.take(it) }

internal fun daysText(days: Set<Int>) = when {
    days.size == 7 -> "Every day"
    days == setOf(Calendar.SATURDAY, Calendar.SUNDAY) -> "Weekends"
    days == (Calendar.MONDAY..Calendar.FRIDAY).toSet() -> "Weekdays"
    days.isEmpty() -> "Never"
    else -> listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat").filterIndexed { i, _ -> (i + 1) in days }.joinToString()
}

internal fun newSchedule() = Schedule(
    id = UUID.randomUUID().toString(), name = "Bedtime",
    start = Trigger(TriggerKind.SUNSET), end = Trigger(TriggerKind.ASLEEP),
    changes = Overrides(faceMode = true, asleepMode = true, rotation = RotationMode.FACE),
)

@Composable
private fun TriggerEditor(label: String, t: Trigger, allowAsleep: Boolean, onChange: (Trigger) -> Unit) {
    var pickTime by remember { mutableStateOf(false) }
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        val kinds = TriggerKind.entries.filter { allowAsleep || it != TriggerKind.ASLEEP }
        ChoiceGroup(kinds.map { it to it.label }, t.kind, { k ->
            // Tapping the one already chosen keeps its time or offset.
            if (k != t.kind) onChange(Trigger(k, if (k == TriggerKind.TIME) 22 * 60 else 0))
        })
        when (t.kind) {
            TriggerKind.TIME -> OutlinedButton(onClick = { pickTime = true }, Modifier.padding(top = 8.dp)) {
                Icon(Icons.Rounded.Schedule, null); Spacer(Modifier.width(8.dp)); Text(Scheduler.describe(t))
            }
            TriggerKind.SUNRISE, TriggerKind.SUNSET -> {
                var off by remember(t) { mutableFloatStateOf(t.minutes.toFloat()) }
                val m = off.roundToInt()
                val words = when { m == 0 -> "At ${t.kind.label.lowercase()}"; m > 0 -> "$m min after"; else -> "${-m} min before" }
                Text(words,
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp))
                NamedSlider(value = off, onValueChange = { off = (it / 15).roundToInt() * 15f }, valueRange = -120f..120f, steps = 15, named = "$label, from ${t.kind.label.lowercase()}" to words,
                    onValueChangeFinished = { onChange(t.copy(minutes = off.roundToInt())) })
            }
            TriggerKind.ASLEEP -> Hint("Ends when Falling asleep sees your eyes stay closed (this schedule turns that on). " +
                "If you don't fall asleep, it ends after 16 hours.")
        }
    }
    if (pickTime) {
        val state = rememberTimePickerState(t.minutes / 60, t.minutes % 60)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = { TextButton({ onChange(t.copy(minutes = state.hour * 60 + state.minute)); pickTime = false }) { Text("OK") } },
            dismissButton = { TextButton({ pickTime = false }) { Text("Cancel") } },
            text = { TimePicker(state) },
        )
    }
}

/** On, off, or leave it as it is. */
@Composable
private fun TriRow(label: String, v: Boolean?, locked: String? = null, onChange: (Boolean?) -> Unit) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(4.dp))
        ChoiceGroup(listOf(null to "No change", true to "On", false to "Off"), v, onChange, enabled = locked == null)
        if (locked != null) Hint(locked)
    }
}

@Composable
internal fun ScheduleSheet(initial: Schedule, s: Settings, perms: Perms, onDismiss: () -> Unit) {
    var sc by remember { mutableStateOf(initial.settled()) }
    val isNew = s.schedules.none { it.id == initial.id }
    val usesSun = listOf(sc.start, sc.end).any { it.kind == TriggerKind.SUNRISE || it.kind == TriggerKind.SUNSET }
    // Swiped away or tapped outside with changes: ask, with the sheet back in view.
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    if (leaving) Confirm("Discard your changes?", "This schedule hasn't been saved.", "Discard", { leaving = false }, onDismiss)
    ModalBottomSheet(onDismissRequest = {
        if (sc == initial.settled()) onDismiss() else { leaving = true; scope.launch { sheet.show() } }
    }, sheetState = sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text(if (isNew) "New schedule" else "Edit schedule", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(sc.name, { sc = sc.copy(name = it) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            TriggerEditor("Starts", sc.start, allowAsleep = false) { sc = sc.copy(start = it) }
            TriggerEditor("Ends", sc.end, allowAsleep = true) { sc = sc.copy(end = it).settled() }
            if (usesSun) LocationRow(s)
            Text("Days it starts", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                remember { weekFrom(Calendar.getInstance().firstDayOfWeek) }.forEach { (d, l) ->
                    val dayName = remember(d) {
                        java.text.DateFormatSymbols.getInstance().weekdays[d] // full name for TalkBack, not "T"
                    }
                    FilterChip(d in sc.days, { sc = sc.copy(days = if (d in sc.days) sc.days - d else sc.days + d) }, { Text(l) },
                        modifier = Modifier.semantics { contentDescription = dayName })
                }
            }
            Text("While it's on", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
            val c = sc.changes
            TriRow("Caffeinate", c.keepOn) { sc = sc.copy(changes = c.copy(keepOn = it)) }
            // Kept on anyway: what else would keep it on makes no difference meanwhile (your choices are remembered).
            val covered = if (c.keepOn == true) "Not needed: the schedule keeps the screen on by itself" else null
            TriRow("Eye presence", c.faceMode, covered) { sc = sc.copy(changes = c.copy(faceMode = it)) }
            TriRow("Pause when I fall asleep", c.asleepMode,
                if (sc.end.kind == TriggerKind.ASLEEP) "On, because this schedule ends when you fall asleep" else null) { sc = sc.copy(changes = c.copy(asleepMode = it)) }
            TriRow("Keep on while I'm holding it", c.heldMode, covered) { sc = sc.copy(changes = c.copy(heldMode = it)) }
            TriRow("Keep on at certain angles", c.tiltMode, covered ?: if ((c.heldMode ?: s.heldMode) && s.ignoreResting)
                "Not needed: \"Keep on while I'm holding it\" is on then, and covers every angle" else null) { sc = sc.copy(changes = c.copy(tiltMode = it)) }
            Column(Modifier.padding(vertical = 6.dp)) {
                Text("Rotation", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(4.dp))
                ChoiceGroup(listOf(null to "No change", RotationMode.AUTO to "Auto", RotationMode.PORTRAIT to "Portrait",
                    RotationMode.FACE to "Follow face"), c.rotation, { sc = sc.copy(changes = c.copy(rotation = it)) })
            }
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!isNew) OutlinedButton(onClick = {
                    val at = s.schedules.indexOfFirst { it.id == initial.id }
                    val was = s.schedules[at]
                    SettingsStore.update { st -> st.copy(schedules = st.schedules.filter { it.id != was.id }) }
                    Undo.offer("Deleted ${was.name}") {
                        SettingsStore.update { st -> if (st.schedules.any { it.id == was.id }) st
                            else st.copy(schedules = st.schedules.toMutableList().apply { add(at.coerceIn(0, size), was) }) }
                    }
                    onDismiss()
                }) { Text("Delete") }
                Spacer(Modifier.weight(1f))
                Button(onClick = {
                    val saved = sc.copy(name = sc.name.ifBlank { "Schedule" })
                    SettingsStore.update { st ->
                        st.copy(schedules = if (isNew) st.schedules + saved else st.schedules.map { if (it.id == saved.id) saved else it })
                    }
                    // Eye presence, Falling asleep and Follow face need the camera: ask now (only if not allowed yet).
                    if (saved.enabled && saved.changes.usesCamera) perms.askCamera {}
                    onDismiss()
                }) { Text("Save") }
            }
        }
    }
}

/** Sunrise and sunset need roughly where you are; one coarse fix is kept. */
@Composable
private fun LocationRow(s: Settings) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    fun fetch() {
        failed = false
        lastLocation(context) { loc ->
            if (loc == null) failed = true
            else SettingsStore.update { it.copy(lat = loc.latitude, lon = loc.longitude) }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) fetch() else failed = true }
    val (rise, set) = Sun.times(Calendar.getInstance(), s.lat, s.lon)
    fun hm(m: Int) = Scheduler.describe(Trigger(TriggerKind.TIME, m))
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (s.lat == null) "Location not set: using ${hm(6 * 60)} and ${hm(18 * 60)}" else "Today: sunrise ${hm(rise)}, sunset ${hm(set)}",
                    style = MaterialTheme.typography.bodyMedium)
                if (failed) Text("Couldn't get a location. Try again with location on.", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) fetch()
                else launcher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
            }) { Text(if (s.lat == null) "Use my location" else "Update") }
        }
    }
}

@SuppressLint("MissingPermission")
private fun lastLocation(context: Context, done: (Location?) -> Unit) {
    val lm = context.getSystemService(LocationManager::class.java)
    val last = runCatching {
        lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
    }.getOrNull()
    if (last != null) return done(last)
    if (Build.VERSION.SDK_INT >= 30) {
        // The fused provider only exists from Android 12.
        val provider = listOfNotNull(LocationManager.NETWORK_PROVIDER,
            if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else null, LocationManager.GPS_PROVIDER)
            .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) } ?: return done(null)
        runCatching { lm.getCurrentLocation(provider, null, context.mainExecutor) { done(it) } }.onFailure { done(null) }
    } else done(null)
}

// ===================== Hand presence: setup wizard =====================

private data class WizStep(val title: String, val text: String, val icon: ImageVector)

private val WizSteps = listOf(
    WizStep("Hold it normally", "Hold the phone in your hand the way you usually do, sitting or standing.", Icons.Rounded.PanTool),
    WizStep("Put it down", "Lay the phone on a table or your bed and let go.", Icons.Rounded.TableRestaurant),
    WizStep("Lie back", "Lie on your back and hold the phone above your face, like in bed.", Icons.Rounded.Hotel),
)
private const val WIZ_SAMPLE_MS = 6_000L

/**
 * Learns how much this phone wobbles in your hand versus lying still, and the angle you hold it at lying down,
 * then sets Hand presence to match: the "held above me lying down" problem, tuned to you.
 */
@Composable
fun CalibrationWizard(s: Settings, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val tilt = remember { TiltWatcher(context) }
    var step by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    // Sensors only while the app is in front; leaving mid-step cancels it, so Start measures afresh.
    LifecycleStartEffect(Unit) {
        tilt.start()
        onStopOrDispose { tilt.stop(); running = false; progress = 0f }
    }
    val motion = remember { List(3) { mutableListOf<Float>() } }
    val tilts = remember { List(3) { mutableListOf<Int>() } }

    LaunchedEffect(running, step) {
        if (!running || step >= WizSteps.size) return@LaunchedEffect
        delay(1_500) // time to settle into position
        motion[step].clear(); tilts[step].clear()
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < WIZ_SAMPLE_MS) {
            motion[step] += tilt.motion
            tilt.tilt?.let { tilts[step] += it }
            progress = (System.currentTimeMillis() - start) / WIZ_SAMPLE_MS.toFloat()
            delay(100)
        }
        running = false
        progress = 0f
        step++
    }

    fun pct(l: List<Float>, p: Float) = l.sorted().let { if (it.isEmpty()) 0f else it[((it.size - 1) * p).toInt()] }
    val done = step >= WizSteps.size
    // Hand: the quieter moments of holding it. Still: the noisiest moments lying down.
    val held = if (done) minOf(pct(motion[0], 0.2f), pct(motion[2], 0.2f)) else 0f
    val still = if (done) pct(motion[1], 0.95f) else 0f
    val threshold = when {
        !done -> 0f
        held > still * 1.5f -> sqrt(held * still.coerceAtLeast(0.0005f))
        else -> still * 1.5f
    }.coerceIn(0.002f, 0.1f)
    val lyingTilt = if (done) tilts[2].sorted().let { if (it.isEmpty()) null else it[(it.size * 0.9).toInt().coerceAtMost(it.size - 1)] } else null

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(if (done) Icons.Rounded.CheckCircle else WizSteps[step].icon, null) },
        title = { Text(if (done) "All set" else "Step ${step + 1} of 3: ${WizSteps[step].title}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!done) {
                    Text(WizSteps[step].text)
                    if (running) {
                        LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        Text("Keep still like that…", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("Tap Start, then get into position. It measures for 6 seconds.", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    Text("In your hand: wobble %.4f\nLying still: wobble %.4f\nLying back: %s".format(held, still,
                        lyingTilt?.let { "$it°" } ?: "unknown"))
                    Text(if (held > still * 1.5f) "Your hand is easy to tell apart from a table. Counting a phone as held above %.4f.".format(threshold)
                        else "Your hand was very steady, so this is a close call. Counting as held above %.4f; if it still turns off in your hand, try again holding it a bit more loosely.".format(threshold))
                    if (lyingTilt != null && lyingTilt > s.tiltMax) Text("The angle range will be widened to ${minOf(180, lyingTilt + 5)}° to cover lying back.")
                }
            }
        },
        confirmButton = {
            when {
                done -> Button({
                    SettingsStore.update {
                        it.copy(customMotionThreshold = threshold,
                            tiltMax = if (lyingTilt != null) maxOf(it.tiltMax, minOf(180, lyingTilt + 5)) else it.tiltMax)
                    }
                    onDismiss()
                }) { Text("Use these") }
                !running -> Button({ running = true }) { Text("Start") }
                else -> {}
            }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        // The steps have you pick the phone up and put it down: a stray touch outside mustn't throw the results away.
        properties = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false),
    )
}

// ===================== Settings: automation =====================

private const val AutomationHelp = """Send an intent, target Broadcast, with action
dev.awake.COMMAND
and package
dev.awake
(Android only delivers it when the package is set) and these extras:

token: your token (below). Commands without it are ignored, so other apps can't control Awake.
keep_on: true, false or toggle
timer: minutes, used with keep_on
rotation: system, auto, portrait or face
eyes, hand, angle, asleep, charging, schedules, app_rules: true, false or toggle
all_off: anything

With "Status broadcasts" on, Awake broadcasts dev.awake.STATE when what keeps the screen on changes, with extras awake (true or false), reasons, rotation and app. Use it as an "Intent received" trigger. Off by default: any app could receive it."""

@Composable
fun AutomationGroup(s: Settings) {
    var open by remember { mutableStateOf(false) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var renewing by remember { mutableStateOf(false) }
    if (renewing) Confirm("Make a new token?", "Macros that use the old one stop working until you paste the new one into them.", "New token",
        { renewing = false }) { SettingsStore.update { it.copy(automationToken = dev.awake.newToken()) } }
    SettingsGroup("Automation", listOf {
        Column {
            ExpandRow("MacroDroid and Tasker", "Control Awake from your macros, and react when the screen is kept on",
                Icons.Rounded.SmartToy, open) { open = !open }
            Expanding(open) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.padding(horizontal = 16.dp).padding(top = 2.dp).fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(AutomationHelp, style = MaterialTheme.typography.bodyMedium)
                        Text("Your token: ${s.automationToken}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString(s.automationToken)) }) { Text("Copy token") }
                            OutlinedButton({ renewing = true }) { Text("New token") }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)
                            .toggleable(s.stateBroadcast, role = Role.Switch) { v -> SettingsStore.update { it.copy(stateBroadcast = v) } }
                            .padding(vertical = 8.dp)) {
                            Text("Status broadcasts", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            Switch(s.stateBroadcast, null)
                        }
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString("dev.awake.COMMAND")) }) { Text("Copy action") }
                            OutlinedButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString("dev.awake.STATE")) }) { Text("Copy state action") }
                        }
                    }
                }
            }
        }
    })
}

private val IslandHelp = """Shows Awake in the Essentials Island: an icon that changes with what's happening (an eye while it sees you, Zz just before the screen sleeps, a coffee cup for Caffeinate, a moon when it sleeps normally) and, expanded, buttons for Caffeinate, Eyes, Rotate and All off. While it's on, the notification has no status bar icon.

Setup
1. Install Tasker Island Integration (github.com/Nes0x/TaskerIslandIntegration). You don't need Tasker for the Island itself.
2. In Essentials, open Island → Island apps, turn on Tasker Island Integration and approve it.
3. Open Tasker Island Integration, copy its token, and paste it below.
4. Turn on "Show in Essentials Island".

Buttons
Tasker Island Integration only tells Tasker about taps, so the buttons need one of these:
• With Tasker: make a profile Event → Intent Received, action pl.nes0x.taskerislandintegration.TAPPED. Its task: Send Intent, action dev.awake.ISLAND_TAP, package dev.awake, target Broadcast Receiver, extras id:%id and data:%data.
• Without Tasker: turn on "Allow commands without a token" in Tasker Island Integration. Taps then come straight to Awake, but any app can then send it content and read its taps.

Every tap carries a secret that changes after each tap, so other apps can't press Awake's buttons, even in "Allow commands without a token" mode where they can see the taps."""

@Composable
fun IslandGroup(s: Settings) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var legend by remember { mutableStateOf(false) }
    var installed by remember { mutableStateOf(dev.awake.Island.bridgeInstalled(context)) }
    LifecycleStartEffect(Unit) { installed = dev.awake.Island.bridgeInstalled(context); onStopOrDispose { } }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    SettingsGroup("Essentials Island", listOfNotNull(
        {
            SwitchRow("Show in Essentials Island",
                if (installed) "A live icon and buttons in the Island, instead of the status bar icon"
                else if (s.islandEnabled) "Tasker Island Integration isn't installed, so Awake shows nowhere: install it, or turn this off to get the notification back"
                else "Needs Tasker Island Integration (see How to set it up)",
                s.islandEnabled, { v -> SettingsStore.update { it.copy(islandEnabled = v) }; dev.awake.AwakeService.sync(context) },
                Icons.Rounded.Lightbulb, enabled = installed || s.islandEnabled)
        },
        if (s.islandEnabled) {
        {
            ActionRow("Hide the notification", "Android needs Awake to have a notification while it runs. Turn off " +
                "\"Status while in the Island\" here: Awake keeps working and only shows in the Island",
                Icons.Rounded.NotificationsOff) {
                runCatching {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, dev.awake.AwakeService.CH_ISLAND))
                }
            }
        }
        } else null,
        if (s.islandEnabled) {
        {
            Column(Modifier.padding(16.dp)) {
                Text("Pill shows", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                ChoiceGroup(listOf(true to "Icon", false to "Icon and text"), s.islandIconOnly,
                    { v -> SettingsStore.update { it.copy(islandIconOnly = v) } })
                Text(if (s.islandIconOnly) "Just the icon for what's happening: an eye while it sees you, Zz before it sleeps, " +
                        "a moon when it sleeps normally. Caffeinate's pill adds when its timer ends. Expand a pill for the details."
                    else "The icon and a word or two, like \"Looking\", \"Keeping portrait\" or \"4:52 pm\".",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp, start = 4.dp))
            }
        }
        } else null,
        if (s.islandEnabled) {
        {
            SwitchRow("Chip background is on", "Black icons, for when Tasker Island Integration's chip option is on in " +
                "Essentials (the light pill background). Off: white icons for the black Island",
                s.islandChip, { v -> SettingsStore.update { it.copy(islandChip = v) } }, Icons.Rounded.Contrast,
                enabled = s.islandEnabled)
        }
        } else null,
        if (s.islandEnabled) {
        {
            Column(Modifier.padding(16.dp)) {
                Text("Caffeinate pill", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                ChoiceGroup(dev.awake.IslandCaffeinate.entries.map { it to it.label }, s.islandCaffeinate,
                    { v -> SettingsStore.update { it.copy(islandCaffeinate = v) } })
                Text(when (s.islandCaffeinate) {
                        dev.awake.IslandCaffeinate.OFF -> "Caffeinate shows in the main pill."
                        dev.awake.IslandCaffeinate.WHILE_ON -> "While Caffeinate is on, a coffee cup pill replaces the main one, showing when it ends, with timer buttons."
                        dev.awake.IslandCaffeinate.ALWAYS -> "Always there: expand it to start Caffeinate for 30 min, 1 hour or with no limit. While it is on, it replaces the main pill."
                    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp, start = 4.dp))
            }
        }
        } else null,
        {
            Column {
                ExpandRow("Icons and what they mean", "The icon shows why the screen is on, in the status bar and the Island",
                    Icons.Rounded.Interests, legend) { legend = !legend }
                Expanding(legend) { StatusIconLegend() }
            }
        },
        {
            Column {
                ExpandRow("How to set it up", "Install, approve in Essentials, token, and making the buttons work",
                    Icons.Rounded.Help, open) { open = !open }
                Expanding(open) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.padding(horizontal = 16.dp).padding(top = 2.dp).fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(IslandHelp, style = MaterialTheme.typography.bodyMedium)
                        // Saved once you stop typing (or close this), not on every key: each save resends the pills.
                        var token by remember { mutableStateOf(s.islandToken) }
                        var typed by remember { mutableStateOf(false) }
                        fun save() { if (typed) { typed = false; SettingsStore.update { st -> st.copy(islandToken = token) } } }
                        LaunchedEffect(token) { kotlinx.coroutines.delay(600); save() }
                        DisposableEffect(Unit) { onDispose { save() } }
                        // Changed elsewhere (a restore): show the new one, unless you're typing.
                        LaunchedEffect(s.islandToken) { if (!typed) token = s.islandToken }
                        OutlinedTextField(token, { token = it.trim(); typed = true },
                            label = { Text("Tasker Island Integration token") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString("dev.awake.ISLAND_TAP")) }) { Text("Copy tap action") }
                            OutlinedButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString(dev.awake.Island.TAPPED)) }) { Text("Copy TAPPED") }
                        }
                    }
                }
                }
            }
        },
    ))
}

/** Save every setting to a file, and load it back (after reinstalling, or on a new phone). */
@Composable
fun BackupGroup() {
    val context = LocalContext.current
    fun toast(t: String) = android.widget.Toast.makeText(context, t, android.widget.Toast.LENGTH_LONG).show()
    val io = rememberCoroutineScope()
    // The file may be in a cloud folder (Drive, OneDrive) that downloads or uploads it: off the main thread.
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        io.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(SettingsStore.export().toByteArray()) } }
            }.onSuccess { toast("Settings saved") }.onFailure { toast("Couldn't save: ${it.message}") }
        }
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        io.launch {
            val read = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } }
            }
            val ok = read.getOrNull()?.let { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SettingsStore.import(context, it) } }
            if (ok == null) toast("Couldn't read that file: ${read.exceptionOrNull()?.message}")
            else if (ok) {
                EventLog.add(LogKind.INFO, "Settings restored from a backup")
                dev.awake.AwakeService.sync(context)
                toast("Settings restored. Permissions aren't part of a backup: allow them again in Settings → Permissions.")
            } else toast("That file isn't an Awake settings backup")
        }
    }
    // Both replace everything set up here, so ask first.
    var restoring by remember { mutableStateOf<(() -> Unit)?>(null) }
    restoring?.let { go ->
        Confirm("Replace all your settings?", "Everything you've set up in Awake now, schedules and app rules too, is replaced by the backup. This can't be undone.",
            "Replace", { restoring = null }, go)
    }
    val s by SettingsStore.flow.collectAsState()
    var last by remember { mutableLongStateOf(dev.awake.CloudBackup.lastBackup(context)) }
    LifecycleStartEffect(Unit) { last = dev.awake.CloudBackup.lastBackup(context); onStopOrDispose { } }
    val scope = rememberCoroutineScope()
    var driveLast by remember { mutableLongStateOf(dev.awake.DriveBackup.lastBackup(context)) }
    var driveError by remember { mutableStateOf(dev.awake.DriveBackup.lastError(context)) }
    var busy by remember { mutableStateOf<String?>(null) }
    var older by remember { mutableStateOf(dev.awake.DriveBackup.olderWaiting(context)) }
    fun refreshDrive() {
        driveLast = dev.awake.DriveBackup.lastBackup(context); driveError = dev.awake.DriveBackup.lastError(context)
        older = dev.awake.DriveBackup.olderWaiting(context)
    }
    LifecycleStartEffect(Unit) { refreshDrive(); onStopOrDispose { } }
    fun backUpNow() {
        scope.launch {
            busy = "Backing up…"
            dev.awake.DriveBackup.backupNow(context)
                .onSuccess { toast("Backed up to Google Drive") }.onFailure { toast("Backup failed: ${it.message}") }
            busy = null; refreshDrive()
        }
    }
    fun restoreDrive() {
        scope.launch {
            busy = "Restoring…"
            dev.awake.DriveBackup.restore(context)
                .onSuccess { found ->
                    if (found) { dev.awake.AwakeService.sync(context); toast("Settings restored from Google Drive") }
                    else toast("There's no backup in Google Drive yet")
                }.onFailure { toast("Couldn't restore: ${it.message}") }
            busy = null; refreshDrive()
        }
    }
    // Signed in, and Drive already had a backup: which of the two to keep is yours to say.
    var offering by remember { mutableStateOf(false) }
    if (offering) Confirm("Restore your earlier backup?", "Your Google Drive already has an Awake backup. " +
        "Restoring replaces all your settings here with it. Until you restore it or tap \"Back up now\", nothing is backed up.",
        "Restore", { offering = false }) { restoreDrive() }
    var replacing by remember { mutableStateOf(false) }
    if (replacing) Confirm("Replace the backup in Drive?", "It's from before you signed in here. The settings you have now take its place. This can't be undone.",
        "Replace", { replacing = false }) { backUpNow() }
    val activity = context as android.app.Activity
    val signIn = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        scope.launch {
            busy = "Signing in…"
            runCatching { dev.awake.DriveBackup.finishSignIn(activity, r.data) }
                .onFailure { toast(if (r.resultCode == android.app.Activity.RESULT_CANCELED) "Sign-in cancelled" else "Couldn't sign in: ${it.message}") }
                .onSuccess { offering = dev.awake.DriveBackup.olderWaiting(context) }
            busy = null; refreshDrive()
        }
    }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    fun startSignIn() {
        if (busy != null) return
        scope.launch {
            busy = "Signing in…"
            runCatching { dev.awake.DriveBackup.beginSignIn(activity) }
                .onSuccess { pi ->
                    if (pi != null) signIn.launch(androidx.activity.result.IntentSenderRequest.Builder(pi.intentSender).build())
                    else offering = dev.awake.DriveBackup.olderWaiting(context)
                }
                .onFailure { toast("Couldn't sign in: ${it.message}") }
            busy = null; refreshDrive()
        }
    }
    SettingsGroup("Google Drive", if (s.driveAccount.isEmpty()) listOf {
        ActionRow("Sign in with Google", busy ?: "Back up your settings to your Google Drive automatically (in a hidden folder only Awake can see)",
            Icons.Rounded.AccountCircle) { startSignIn() }
    } else listOf(
        {
            // Tapping it signs in again: the way back after Google asks you to (the last backup says so).
            ActionRow(s.driveAccount,
                busy ?: (driveError?.let { "Last backup failed: $it. Tap to sign in again" }
                    ?: if (older) "Not backing up yet: Drive already has a backup. Restore it, or back up now to replace it"
                    else if (driveLast > 0) "Last backup: ${fmt.format(Date(driveLast))}" else "No backup yet"),
                Icons.Rounded.AccountCircle) { startSignIn() }
        },
        {
            Column(Modifier.padding(16.dp)) {
                Text("Back up", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                ChoiceGroup(dev.awake.DriveFrequency.entries.map { it to it.label }, s.driveFrequency, { v ->
                    SettingsStore.update { it.copy(driveFrequency = v) } // (DriveBackup reschedules when this changes)
                })
                Text(when (s.driveFrequency) {
                        dev.awake.DriveFrequency.ON_CHANGE -> "A couple of minutes after you change a setting."
                        dev.awake.DriveFrequency.DAILY -> "Once a day, when you're online."
                        dev.awake.DriveFrequency.WEEKLY -> "Once a week, when you're online."
                    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp, start = 4.dp))
            }
        },
        {
            ActionRow("Back up now", null, Icons.Rounded.CloudUpload) {
                if (busy != null) return@ActionRow
                if (older) replacing = true else backUpNow()
            }
        },
        {
            ActionRow("Restore from Google Drive", "Replaces all your settings with the backup in Drive", Icons.Rounded.CloudDownload) {
                if (busy != null) return@ActionRow
                restoring = { restoreDrive() }
            }
        },
        {
            ActionRow("Sign out", "Stops backing up. The backup stays in your Drive", Icons.Rounded.Logout) {
                scope.launch { dev.awake.DriveBackup.signOut(context); refreshDrive() }
            }
        },
    ))
    SettingsGroup("Backup", listOf(
        {
            SwitchRow("Include in your phone's Google backup",
                if (!s.cloudBackup) "Off: left out of Android's own backup"
                else "For when you reinstall Awake or get a new phone. " +
                    if (last > 0) "Last: " + fmt.format(Date(last)) else "Not backed up since this install.",
                s.cloudBackup, { v -> SettingsStore.update { it.copy(cloudBackup = v) } }, Icons.Rounded.Backup)
        },
        {
            ActionRow("Phone backup settings", "Android's own backup switch and account, for the whole phone",
                Icons.Rounded.OpenInNew) { dev.awake.CloudBackup.openSystemSettings(context) }
        },
        {
            ActionRow("Back up settings", "Everything, including app rules, schedules and your tokens, to a file you choose",
                Icons.Rounded.Save) {
                save.launch("awake-settings-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(Date()) + ".json")
            }
        },
        {
            ActionRow("Restore settings", "Replaces all your settings with a backup", Icons.Rounded.Restore) {
                restoring = { load.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
            }
        },
    ))
}


/** Every status icon, highest priority first (the first that applies is shown). Kept in step with AwakeService.stateIcon. */
private val StatusIcons = listOf(
    Triple(dev.awake.R.drawable.ic_coffee, "Caffeinate on", "You turned on Caffeinate. Everything else rests"),
    Triple(dev.awake.R.drawable.ic_snooze, "About to sleep", "Dimming: touch the screen or look at it to keep it on"),
    Triple(dev.awake.R.drawable.ic_sleep, "Sleeps normally", "Nothing is keeping the screen on"),
    Triple(dev.awake.R.drawable.ic_face, "App rule: following face", "A keep-on rule with Follow face, and it sees you"),
    Triple(dev.awake.R.drawable.ic_portrait, "App rule: keeping portrait", "The screen stays portrait, by the rule or because you're lying down with the phone"),
    Triple(dev.awake.R.drawable.ic_landscape, "App rule: keeping landscape", "The same, held in landscape"),
    Triple(dev.awake.R.drawable.ic_rotate, "App rule: turning with the phone", "Auto-rotate, or Follow face when the camera can't be used"),
    Triple(dev.awake.R.drawable.ic_eye, "App rule: searching for you", "Follow face hasn't seen you lately. Turns with the phone meanwhile"),
    Triple(dev.awake.R.drawable.ic_apps, "App rule", "A keep-on rule that doesn't change rotation (or you just rotated the screen yourself)"),
    Triple(dev.awake.R.drawable.ic_schedule, "Schedule", "A schedule is keeping the screen on"),
    Triple(dev.awake.R.drawable.ic_eye, "Looking", "The camera sees you, or just did"),
    Triple(dev.awake.R.drawable.ic_touch, "Touching", "You touched the screen recently"),
    Triple(dev.awake.R.drawable.ic_hand, "In your hand", "It moves like it's held (also when too dark for the camera)"),
    Triple(dev.awake.R.drawable.ic_angle, "Angle", "Tilted within your angle range"),
    Triple(dev.awake.R.drawable.ic_bolt, "Charging", "Plugged in, with keep on while charging on"),
    Triple(dev.awake.R.drawable.ic_awake, "Anything else", "Another reason, such as the inner screen unfolded"),
)

@Composable
fun StatusIconLegend() {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(24.dp),
        modifier = Modifier.padding(horizontal = 16.dp).padding(top = 2.dp).fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
            StatusIcons.forEach { (res, title, desc) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    // Drawn as on the Island: a white icon on a black pill.
                    Surface(color = androidx.compose.ui.graphics.Color.Black, shape = RoundedCornerShape(50),
                        modifier = Modifier.size(width = 52.dp, height = 36.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(androidx.compose.ui.res.painterResource(res), null, tint = androidx.compose.ui.graphics.Color.White,
                                modifier = Modifier.size(22.dp))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleSmall)
                        Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Text("When several apply, the highest in this list wins.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
}


/** The arrow on a row that opens a panel: turns over as it opens. */
@Composable
fun ExpandArrow(open: Boolean) {
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, label = "arrow")
    Icon(Icons.Rounded.ExpandMore, null, modifier = Modifier.graphicsLayer { rotationZ = turn })
}

/** A panel that slides open below its row (and closed again). */
@Composable
fun Expanding(open: Boolean, content: @Composable () -> Unit) {
    androidx.compose.animation.AnimatedVisibility(open,
        enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut()) {
        Box(Modifier.padding(bottom = 12.dp)) { content() }
    }
}
