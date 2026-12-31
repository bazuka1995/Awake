package dev.awake.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.awake.NotifIcon
import dev.awake.RotationMode
import dev.awake.Settings
import dev.awake.SettingsStore
import dev.awake.Status
import dev.awake.StatusNote
import kotlin.math.roundToInt

enum class Tab(val label: String, val icon: ImageVector) {
    Eyes("Eyes", Icons.Rounded.Visibility),
    Hand("Hand", Icons.Rounded.PanTool),
    Rotate("Rotate", Icons.Rounded.ScreenRotation),
    Apps("Apps", Icons.Rounded.Apps),
    Schedules("Schedules", Icons.Rounded.Event),
    App("Settings", Icons.Rounded.Settings),
}

/** What a screen needs from the activity: permissions and how to ask for them. */
data class Perms(
    val overlay: Boolean,
    val camera: Boolean,
    val notifications: Boolean,
    val batteryUnrestricted: Boolean,
    val writeSettings: Boolean,
    val usageAccess: Boolean,
    val askOverlay: () -> Unit,
    val askCamera: (then: () -> Unit) -> Unit,
    val askNotifications: () -> Unit,
    val askBattery: () -> Unit,
    val askWriteSettings: () -> Unit,
    val askUsageAccess: () -> Unit,
    val openNotificationSettings: () -> Unit,
)

/** Whether the bar with the tabs is showing; pages set it back to true when scrolled to the bottom. */
val LocalBarShown = staticCompositionLocalOf<MutableState<Boolean>?> { null }

/** The permissions, for the notes that offer to allow one. */
val LocalPerms = staticCompositionLocalOf<Perms?> { null }

/** One live line in a tab's "Right now" card. [detail]: a reading for working something out, shown under Details. */
data class LiveLine(val icon: ImageVector, val text: String, val detail: Boolean = false)

/** From this width (an unfolded phone, or one on its side) a tab has two columns. */
private val TwoColumns = 600.dp

/**
 * The scrolling page every tab uses: a big title, the overall status card, the tab's main control if it has one
 * ([hero]), its "Right now" card (what this section is seeing and deciding), then the tab's settings.
 * On a wide screen the settings go beside the rest. With [onBack] it's a page inside a tab: a back arrow by the
 * title, and only its settings.
 */
@Composable
fun Page(title: String, status: Status, live: List<LiveLine> = emptyList(),
         scroll: ScrollState = rememberScrollState(), onBack: (() -> Unit)? = null,
         hero: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    // At the bottom of the page (or a page too short to scroll), bring the bar back.
    val barShown = LocalBarShown.current
    val atBottom = !scroll.canScrollForward
    LaunchedEffect(atBottom) { if (atBottom) barShown?.value = true }
    var history by remember { mutableStateOf(false) }
    if (history) HistorySheet { history = false }
    // Moved, not made again, when folding or unfolding changes the layout: an open schedule keeps its edits.
    val latest by rememberUpdatedState(content)
    val settings = remember { movableContentOf { Column { latest() } } }
    @Composable
    fun top() {
        Text(title, style = MaterialTheme.typography.displaySmall,
            modifier = Modifier.padding(start = 32.dp, end = 16.dp, top = 32.dp, bottom = 16.dp).semantics { heading() })
        StatusCard(status) { history = true }
        hero?.invoke()
        if (live.isNotEmpty()) LiveCard(live)
    }
    // statusBarsPadding outside the scroll, so content never slides under the clock.
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
        val room = Modifier.navigationBarsPadding().padding(bottom = BarRoom + 8.dp) // for the bar
        when {
            onBack != null -> Column(Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(scroll).then(room)) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 12.dp, end = 16.dp, top = 24.dp, bottom = 4.dp)) {
                    IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Settings") }
                    Spacer(Modifier.width(4.dp))
                    Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                }
                settings()
            }
            maxWidth >= TwoColumns -> Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(0.45f).fillMaxHeight().verticalScroll(rememberScrollState()).then(room)) { top() }
                Column(Modifier.weight(0.55f).fillMaxHeight().verticalScroll(scroll).padding(top = 20.dp).then(room)) { settings() }
            }
            else -> Column(Modifier.fillMaxSize().verticalScroll(scroll).then(room)) { top(); settings() }
        }
    }
}

@Composable
fun LiveCard(lines: List<LiveLine>) {
    var open by rememberSaveable { mutableStateOf(false) }
    val (details, main) = lines.partition { it.detail }
    @Composable
    fun line(l: LiveLine) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(l.icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(l.text, style = MaterialTheme.typography.bodyMedium)
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceBright,
        shape = RoundedCornerShape(HeroCorner),
        modifier = Modifier.padding(horizontal = 16.dp).padding(top = GroupGap).fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = if (details.isEmpty()) 16.dp else 4.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Right now", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f).semantics { heading() })
                if (details.isNotEmpty()) TextButton({ open = !open },
                    Modifier.semantics { stateDescription = if (open) "Expanded" else "Collapsed" }) { Text(if (open) "Hide details" else "Details") }
            }
            Column(Modifier.padding(top = if (details.isEmpty()) 10.dp else 0.dp, end = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                main.forEach { line(it) }
            }
            Reveal(open && details.isNotEmpty()) {
                Column(Modifier.padding(top = 10.dp, end = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { details.forEach { line(it) } }
            }
        }
    }
}

// ---------- What each tab's "Right now" card says ----------

/** Settings as the service applies them right now: the running schedules' changes folded in, as AwakeService does. */
private fun Settings.effective(st: Status): Settings =
    if (st.activeScheduleIds.isEmpty()) this
    else schedules.filter { it.id in st.activeScheduleIds }.fold(this) { acc, sc -> acc.with(sc.changes) }

/** A running schedule sets something this tab also sets: your switches here only count again once it ends. */
@Composable
private fun ScheduleNote(s: Settings, st: Status, sets: (dev.awake.Overrides) -> List<Pair<String, Any?>>) {
    val now = s.schedules.filter { it.id in st.activeScheduleIds }
    val what = now.flatMap { sc -> sets(sc.changes).filter { it.second != null }.map { it.first } }.distinct()
    val names = now.filter { sc -> sets(sc.changes).any { it.second != null } }.joinToString(" and ") { "\"${it.name}\"" }
    NoteCard(if (what.isEmpty()) "" else "Schedule $names is setting ${what.joinToString(", ")} right now. Changes to that here count once it ends.")
}

/** Why the camera isn't used at all right now: the battery guard, or a hot phone. */
private fun cameraPaused(st: Status): String? =
    st.batteryGuardReason?.let { "Camera paused by the battery guard ($it)" } ?: st.heat?.takeIf { "camera paused" in it }

/** "40 s", "12 min", "3 h": a reading of thousands of seconds says nothing. */
private fun howLong(sec: Int) = when { sec < 120 -> "$sec s"; sec < 7200 -> "${sec / 60} min"; else -> "${sec / 3600} h" }

private fun eyeLines(base: Settings, st: Status): List<LiveLine> {
    if (!st.running) return emptyList()
    val s = base.effective(st)
    val paused = cameraPaused(st)
    return buildList {
        if (paused != null && (s.faceMode || s.asleepMode)) add(LiveLine(if (st.batteryGuardReason != null) Icons.Rounded.BatterySaver else Icons.Rounded.Thermostat, paused))
        if (s.faceMode) {
            val seen = st.faceSecondsAgo
            add(LiveLine(Icons.Rounded.Face, when {
                st.cameraActive -> "Looking for your face now…"
                st.dark -> "Too dark to see you" + if (s.darkFallback) ", using Hand presence instead" else ""
                seen == null -> "Haven't seen your face yet"
                seen < 2 -> "You're looking" + if (st.eyesOpen == false) " (eyes closed)" else ""
                st.faceHoldSec != null -> "Last saw you ${howLong(seen)} ago · stays on for ${st.faceHoldSec} s more"
                else -> "Last saw you ${howLong(seen)} ago · no longer keeping on"
            }))
            add(LiveLine(Icons.Rounded.Schedule, when {
                paused != null -> "Not checking: the camera is paused"
                st.nextLookSec == null && st.dark -> "Not checking: too dark (${st.lux?.let { "%.0f lux".format(it) } ?: "?"})"
                st.nextLookSec == null && !st.reasons.none { it != "Looking" } -> "Not checking: something else is keeping it on"
                st.nextLookSec == null -> "Not checking (screen off or no camera access)"
                else -> "Next check in ${st.nextLookSec} s"
            }, detail = true))
            add(LiveLine(Icons.Rounded.WbIncandescent, listOfNotNull(
                st.lux?.let { "Light %.0f lux".format(it) }, st.cameraBrightness?.let { "camera brightness $it/255" },
            ).joinToString(" · ").ifEmpty { "Light: waiting for sensor" }, detail = true))
        }
        st.warningSec?.let { add(LiveLine(Icons.Rounded.BrightnessLow, "Dimmed: sleeping in $it s unless you touch or look")) }
        st.asleepText?.let { add(LiveLine(Icons.Rounded.Hotel, it)) }
        if (s.whileCharging) add(LiveLine(Icons.Rounded.BatteryChargingFull,
            if ("Charging" in st.reasons) "Charging: keeping on" else "Not charging"))
    }
}

private fun handLines(base: Settings, st: Status): List<LiveLine> {
    if (!st.running) return emptyList()
    val s = base.effective(st)
    if (!s.tiltMode && !s.heldMode && !(s.faceMode && s.darkFallback)) return emptyList()
    val t = st.tiltDeg ?: return listOf(LiveLine(Icons.Rounded.Sensors, "Waiting for sensors (screen must be on)"))
    return buildList {
        add(LiveLine(Icons.Rounded.Straighten, "Angle $t° · " + when {
            t < 25 -> "flat, face up"
            t < 70 -> "tilted towards you"
            t < 110 -> "upright"
            t < 155 -> "tilted back, above you"
            else -> "face down / held above you"
        } + if (s.tiltMode) (if (t in s.tiltMin..s.tiltMax) " · in your range" else " · outside your range") else ""))
        st.holdState?.let { add(LiveLine(Icons.Rounded.PanTool, it)) }
        add(LiveLine(Icons.Rounded.Vibration, "Wobble %.3f, counts as held above %.3f".format(st.motion, st.motionThreshold), detail = true))
        if (st.proximityNear) add(LiveLine(Icons.Rounded.SensorsOff, "Proximity sensor covered"))
        val keeping = st.reasons.filter { it == "Angle" || it == "In hand" || it == "Dark, in hand" }
        add(LiveLine(if (keeping.isEmpty()) Icons.Rounded.Bedtime else Icons.Rounded.LightMode,
            if (keeping.isEmpty()) "Not keeping the screen on" else "Keeping on: ${keeping.joinToString(", ")}"))
    }
}

/** How the phone is held, by gravity. */
private fun phoneWords(up: Int?, flat: Boolean) = when {
    flat -> "lying flat"
    up == null -> "in an unknown position"
    up == 0 -> "upright"
    up == 180 -> "upside down"
    else -> "turned sideways"
}

/** How your eyes line up with the phone. */
private fun eyeWords(head: Int) = when (head) {
    0 -> "upright to the phone"
    180 -> "upside down to the phone"
    else -> "sideways to the phone"
}

private fun screenWords(label: String) = when (label) {
    "Portrait" -> "portrait"
    "Upside down" -> "upside-down portrait"
    "Landscape", "Landscape (flipped)" -> "landscape"
    else -> label.lowercase()
}

private fun rotateLines(base: Settings, st: Status): List<LiveLine> {
    if (!st.running) return emptyList()
    val s = base.effective(st)
    val up = st.phoneUpAngle
    val flat = st.phoneFlat
    val screen = screenWords(st.orientationLabel)
    return buildList {
        val source = if (st.ruleRotation && st.foregroundLabel != null)
            "from ${st.foregroundLabel} (${s.ruleSource(st.foregroundApp!!)})" else if (st.unfolded && s.unfoldedRotation != null) "inner screen" else "your default"
        add(LiveLine(Icons.Rounded.ScreenRotation, "${st.rotationMode.label}, $source"))
        st.rotationHandsOffSec?.let { add(LiveLine(Icons.Rounded.PanTool,
            "You changed rotation yourself, so Awake is leaving it to you for " + (if (it >= 60) "${(it + 59) / 60} more min" else "$it more s"))) }
        if (st.unfolded && s.unfoldedRotation != null && !st.ruleRotation) add(LiveLine(Icons.Rounded.MenuBook, "Unfolded: using the inner-screen setting"))
        when (st.rotationMode) {
            RotationMode.SYSTEM -> add(LiveLine(Icons.Rounded.PhoneAndroid,
                "Awake isn't touching rotation; Android's own auto-rotate setting is in charge."))
            RotationMode.PORTRAIT -> add(LiveLine(Icons.Rounded.StayCurrentPortrait,
                if (!flat && up != null && up != 0) "The phone is ${phoneWords(up, flat)}, but the screen is held in portrait."
                else "The screen is held in portrait."))
            RotationMode.AUTO -> add(LiveLine(Icons.Rounded.ScreenRotation, when {
                flat -> "The phone is lying flat, so the screen stays the way it was."
                up == null -> "Auto-rotate: the screen turns with the phone."
                up == 0 -> "The phone is upright, so the screen is portrait."
                up == 180 -> "The phone is upside down; auto-rotate usually stays portrait for this."
                else -> "The phone is turned sideways, so the screen turns to landscape."
            }))
            RotationMode.FACE -> {
                val head = st.headAngle
                add(LiveLine(Icons.Rounded.PhoneAndroid, "Phone: ${phoneWords(up, flat)}", detail = true))
                add(LiveLine(Icons.Rounded.Visibility,
                    if (head == null) "Eyes: not seen yet" else "Eyes: ${eyeWords(head)}", detail = true))
                add(LiveLine(Icons.Rounded.AutoAwesome, if (!st.eyesHold) when {
                    // Not holding: it's plain auto-rotate, and Android decides which way (Awake isn't told).
                    flat -> "The phone is lying flat, so the screen stays the way it was."
                    st.followsTilt -> "The phone is upright, so the screen turns with it, by its tilt."
                    head == null -> "The screen turns with the phone until it sees your eyes."
                    up == null || head != up -> "The screen turns with the phone until it has seen your eyes again."
                    head == 0 -> "You and the phone are both upright, so it's portrait."
                    else -> "You turned the phone while sitting up, so the screen turned with it, just like auto-rotate."
                } else when {
                    head == null || head == up -> "Showing $screen to match your eyes."
                    flat -> "The phone is flat, so only your eyes count: $screen."
                    up == null -> "Showing $screen to match your eyes."
                    head == 0 -> "The phone is ${phoneWords(up, flat)}, but you're lying the same way, " +
                        "so it stays portrait to your eyes. Auto-rotate would have turned it."
                    up == 0 -> "The phone is upright but you're lying on your side, so it shows $screen to match your eyes."
                    else -> "Showing $screen to match your eyes rather than gravity."
                }))
                val paused = cameraPaused(st).takeIf { !st.followsTilt } // by its tilt it needs no camera
                add(LiveLine(Icons.Rounded.Schedule, when {
                    paused != null -> "$paused: turn the phone and auto-rotate follows it"
                    st.cameraActive -> "Checking your face now…"
                    st.dark -> "Too dark to see you: turn the phone and auto-rotate follows it"
                    st.nextLookSec != null -> "Next face check in ${st.nextLookSec} s (sooner if you turn the phone)"
                    else -> "Not checking right now"
                }, detail = !st.dark && paused == null))
            }
        }
    }
}

private fun appsLines(s: Settings, st: Status): List<LiveLine> {
    if (!st.running) return emptyList()
    if (!s.appRulesOn) return listOf(LiveLine(Icons.Rounded.Apps, "App rules are off"))
    val pkg = st.foregroundApp ?: return listOf(LiveLine(Icons.Rounded.Apps, "No app detected yet"))
    val rule = s.ruleFor(pkg)
    return listOf(
        LiveLine(Icons.Rounded.Apps, "Open: ${st.foregroundLabel ?: pkg}"),
        LiveLine(Icons.Rounded.Rule, if (rule == null) "No rule for this app" else
            "Using ${s.ruleSource(pkg)}: " + listOfNotNull(rule.rotation?.label ?: "default rotation",
                "keep on".takeIf { rule.keepOn }).joinToString(", ")),
    )
}

private fun settingsLines(s: Settings, st: Status): List<LiveLine> {
    if (!st.running) return emptyList()
    return buildList {
        if (s.schedules.any { it.enabled } && s.schedulesOn) add(LiveLine(Icons.Rounded.Event,
            if (st.activeSchedules.isEmpty()) "No schedule active right now" else "Schedule on: ${st.activeSchedules.joinToString()}"))
        add(LiveLine(Icons.Rounded.PhotoCamera, "Camera checks today: ${st.cameraLooksToday}" +
            (st.battery?.let { " · battery $it%" } ?: "")))
        st.batteryGuardReason?.let { add(LiveLine(Icons.Rounded.BatterySaver, "Battery guard: camera paused ($it)")) }
        st.heat?.let { add(LiveLine(Icons.Rounded.Thermostat, it)) }
        if (st.unfolded) add(LiveLine(Icons.Rounded.MenuBook, "Unfolded"))
    }
}

fun liveLinesFor(tab: Tab, s: Settings, st: Status) = when (tab) {
    Tab.Eyes -> eyeLines(s, st)
    Tab.Hand -> handLines(s, st)
    Tab.Rotate -> rotateLines(s, st)
    Tab.Apps -> appsLines(s, st)
    Tab.Schedules -> scheduleLines(s, st)
    Tab.App -> settingsLines(s, st)
}

@Composable
fun StatusCard(status: Status, onClick: () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val awake = status.running && status.awake
    // Quiet, so it doesn't outshout the page's own controls; only "about to sleep" is urgent.
    val urgent = status.running && status.warningSec != null
    val container by animateColorAsState(
        if (urgent) colors.tertiaryContainer else colors.surfaceBright,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "status",
    )
    Surface(
        onClick = onClick,
        color = container, contentColor = if (urgent) colors.onTertiaryContainer else colors.onSurface,
        shape = RoundedCornerShape(HeroCorner),
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth().semantics { role = Role.Button },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(20.dp)) {
            Icon(
                if (awake) Icons.Rounded.LightMode else Icons.Rounded.Bedtime, null,
                modifier = Modifier.size(36.dp),
                tint = if (urgent) LocalContentColor.current else if (awake) colors.primary else colors.onSurfaceVariant,
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        !status.running -> "Everything is off"
                        status.warningSec != null -> "Sleeping in ${status.warningSec} s"
                        awake -> "Screen staying on"
                        else -> "Screen sleeps normally"
                    },
                    style = MaterialTheme.typography.titleLarge,
                )
                val details = buildList {
                    if (awake && status.reasons.isNotEmpty()) add(status.reasons.joinToString(", "))
                    status.timerLeftSec?.let { add("%d:%02d left".format(it / 60, it % 60)) }
                    if (status.running && status.orientationLabel != "System") add("Rotation: ${status.orientationLabel}")
                }
                details.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
            Icon(Icons.Rounded.History, "History", tint = if (urgent) LocalContentColor.current else colors.onSurfaceVariant)
        }
    }
    val perms = LocalPerms.current
    status.note?.let {
        NoteCard(it, action = when (it) {
            StatusNote.OVERLAY -> perms?.askOverlay
            StatusNote.USAGE -> perms?.askUsageAccess
            StatusNote.CAMERA -> perms?.let { p -> { p.askCamera {} } }
            else -> null
        })
    }
}

// ---------- Eye presence (Caffeinate, looking at the screen, timer) ----------

private val TimerChoices = listOf(0 to "No limit", 15 to "15 min", 30 to "30 min", 60 to "1 hour", 120 to "2 hours")

/** Caffeinate: the one big button, like Wakey's lightbulb, and how long it lasts. The strongest colour on the page. */
@Composable
private fun CaffeinateButton(s: Settings) {
    val colors = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (s.keepOn) colors.primary else colors.primaryContainer,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "big")
    Surface(
        checked = s.keepOn, onCheckedChange = { SettingsStore.toggleKeepOn() },
        color = bg, contentColor = if (s.keepOn) colors.onPrimary else colors.onPrimaryContainer,
        shape = RoundedCornerShape(if (s.keepOn) 48.dp else 32.dp),
        modifier = Modifier.padding(horizontal = 16.dp).padding(top = GroupGap).fillMaxWidth().heightIn(min = 180.dp)
            .semantics { role = Role.Switch },
    ) {
        Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(if (s.keepOn) Icons.Rounded.Lightbulb else Icons.Outlined.Lightbulb, null, Modifier.size(56.dp))
            Spacer(Modifier.height(8.dp))
            Text("Caffeinate", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Text(if (s.keepOn) "Keeping the screen on" else "Tap to keep the screen on",
                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        }
    }
    SettingsGroup("Caffeinate for", listOf {
        Column(Modifier.padding(16.dp)) {
            ChoiceGroup(TimerChoices, s.timerMinutes, { m ->
                SettingsStore.update {
                    it.copy(timerMinutes = m,
                        timerEndsAt = if (it.keepOn && m > 0) System.currentTimeMillis() + m * 60_000L else 0)
                }
            })
            Text(
                "Then the screen sleeps normally again. The Quick Settings tile uses this too.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 10.dp, start = 4.dp),
            )
        }
    })
}

@Composable
fun EyesScreen(s: Settings, status: Status, perms: Perms) = Page("Eye presence", status, eyeLines(s, status), hero = { CaffeinateButton(s) }) {
    ScheduleNote(s, status) { listOf("Eye presence" to it.faceMode, "Falling asleep" to it.asleepMode) }
    // Unless the status card above already says so.
    NoteCard("Eye presence and Falling asleep need the camera.",
        visible = (s.faceMode || s.asleepMode) && !perms.camera && status.note != StatusNote.CAMERA, action = { perms.askCamera {} })
    SettingsGroup("Looking at the screen", buildList {
        add {
            SwitchRow("Keep on while I'm looking",
                if (s.faceMode && !perms.camera) "Can't check yet: the camera isn't allowed"
                else "Checks the front camera every few seconds for your face",
                s.faceMode, { v ->
                    if (v) perms.askCamera { SettingsStore.update { it.copy(faceMode = true) } }
                    else SettingsStore.update { it.copy(faceMode = false) }
                }, Icons.Rounded.Face)
        }
        if (s.usesEyes) {
            add {
                SwitchRow("Only when my eyes are open", "Lets the screen sleep if you doze off with the phone in hand",
                    s.requireEyesOpen, { v -> SettingsStore.update { it.copy(requireEyesOpen = v) } }, Icons.Rounded.RemoveRedEye)
            }
            add {
                var grace by remember(s.faceGraceSec) { mutableFloatStateOf(s.faceGraceSec.toFloat()) }
                ControlRow("Stay on after looking away", "${grace.roundToInt()} s",
                    // The next check comes later than that: a sighting has to last until then.
                    s.copy(faceGraceSec = grace.roundToInt()).faceHoldSec().takeIf { it > grace.roundToInt() }
                        ?.let { "Really about $it s: with checks this far apart (below), it has to last until the next one" },
                    Icons.Rounded.Timer) {
                    NamedSlider(value = grace, onValueChange = { grace = it }, valueRange = 5f..120f, steps = 22,
                        onValueChangeFinished = { SettingsStore.update { it.copy(faceGraceSec = grace.roundToInt()) } })
                }
            }
        }
        if (s.needsCamera) add {
            val choices = Settings.FACE_INTERVALS
            var idx by remember(s.faceIntervalSec) {
                mutableFloatStateOf(choices.indexOfFirst { it >= s.faceIntervalSec }.let { if (it < 0) choices.lastIndex else it }.toFloat())
            }
            val every = choices[idx.roundToInt()]
            // Shown without Eye presence too, so say what it's for then.
            val others = listOfNotNull("Falling asleep".takeIf { s.usesAsleep }, "Follow face rotation".takeIf { s.usesFaceRotation })
            ControlRow("Check every", if (every < 60) "$every s" else "${every / 60} min", "Less often saves battery; more often reacts faster." +
                when {
                    others.isNotEmpty() -> (if (s.faceMode) " Also used by " else " Used by ") + others.joinToString(" and ") + "."
                    !s.faceMode -> " Used by a schedule."
                    else -> ""
                }, Icons.Rounded.Schedule) {
                NamedSlider(value = idx, onValueChange = { idx = it }, valueRange = 0f..choices.lastIndex.toFloat(), steps = choices.size - 2,
                    onValueChangeFinished = { SettingsStore.update { it.copy(faceIntervalSec = choices[idx.roundToInt()]) } })
            }
        }
        if (s.usesEyes) {
            add {
                SwitchRow("In the dark, keep on while it's in my hand",
                    if (s.darkHandCovered) "Already covered: \"Keep on while I'm holding it\" (Hand tab) does this in any light" else
                    "When it's too dark for the camera, stay on while you're holding it",
                    s.darkFallback, { v -> SettingsStore.update { it.copy(darkFallback = v) } }, Icons.Rounded.DarkMode,
                    enabled = !s.darkHandCovered)
            }
        }
    })
    Reveal(s.needsCamera) {
        Text(
            "Works best with some light on your face. A green camera dot appears briefly each time it checks.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
        )
    }
    WarnGroup(s, perms)
    AsleepGroup(s, perms)
    SettingsGroup("Automatic", listOf {
        SwitchRow("While charging", "Keep the screen on whenever the phone is plugged in",
            s.whileCharging, { v -> SettingsStore.update { it.copy(whileCharging = v) } }, Icons.Rounded.BatteryChargingFull)
    })
}

// ---------- Hand presence (KinScreen-style) ----------

@Composable
fun HandScreen(s: Settings, status: Status) = Page("Hand presence", status, handLines(s, status)) {
    var wizard by remember { mutableStateOf(false) }
    if (wizard) CalibrationWizard(s) { wizard = false }
    ScheduleNote(s, status) { listOf("Angle" to it.tiltMode, "Holding it" to it.heldMode) }
    SettingsGroup("Angle", buildList {
        add {
            SwitchRow("Keep on at certain angles",
                if (s.angleCovered) "Not needed while \"Keep on while I'm holding it\" is on: that covers every angle" else "Stays on while you hold the phone, sleeps when you put it down flat",
                s.tiltMode, { v -> SettingsStore.update { it.copy(tiltMode = v) } }, Icons.Rounded.ScreenLockRotation,
                enabled = !s.angleBlocked)
        }
        if (s.usesAngle && !s.angleCovered) add {
            var range by remember(s.tiltMin, s.tiltMax) { mutableStateOf(s.tiltMin.toFloat()..s.tiltMax.toFloat()) }
            ControlRow(
                "Angle range", "${range.start.roundToInt()}° – ${range.endInclusive.roundToInt()}°",
                "0° flat on a table · 90° upright · 180° face down above you" +
                    (status.tiltDeg?.let { "\nRight now: $it°" } ?: ""),
                Icons.Rounded.Straighten,
            ) {
                NamedRangeSlider(
                    value = range, onValueChange = { range = it }, valueRange = 0f..180f, steps = 35,
                    onValueChangeFinished = {
                        SettingsStore.update { it.copy(tiltMin = range.start.roundToInt(), tiltMax = range.endInclusive.roundToInt()) }
                    },
                )
            }
        }
        if (s.usesAngle) add {
            SwitchRow("Not when resting on a surface",
                "The angle only counts while the phone moves a little, like in a hand",
                s.ignoreResting, { v -> SettingsStore.update { it.copy(ignoreResting = v) } }, Icons.Rounded.TableRestaurant,
                more = "Held above you lying down and face down on a table are both 180°, but a phone in your hand always wobbles a little. " +
                    "Off: it also stays on at rest, like on a stand (this works alongside \"Keep on while I'm holding it\").")
        }
    })
    SettingsGroup("In your hand", buildList {
        add {
            SwitchRow("Keep on while I'm holding it",
                if (s.heldBlocked) "Turn off \"Keep on at certain angles\" first: this one works at any angle, so your range would no longer count"
                else "At any angle, as long as it moves like it's in a hand",
                s.heldMode, { v -> SettingsStore.update { it.copy(heldMode = v) } }, Icons.Rounded.PanTool,
                enabled = !s.heldBlocked)
        }
        // Other features need these too (Falling asleep only checks while the phone is in your hand), so they can show
        // with the switch above off: say what for.
        val users = s.handUsers
        if (users.isNotEmpty()) {
            add {
                ActionRow("Set up for how you hold it", if (s.customMotionThreshold > 0f) "Calibrated. Run again any time." else
                    "Three quick steps. Fixes the screen turning off while you hold it above you.",
                    Icons.Rounded.Tune, { Icon(Icons.Rounded.ChevronRight, null) }) { wizard = true }
            }
            add {
                var rest by remember(s.restSec) { mutableFloatStateOf(s.restSec.toFloat()) }
                ControlRow("Counts as put down after", "${rest.roundToInt()} s",
                    "Lying still for this long. Flat on a table: after 5 s." + if (s.heldMode) "" else " Used by " + users.joinToString(", ") + ".", Icons.Rounded.HourglassBottom) {
                    NamedSlider(value = rest, onValueChange = { rest = it }, valueRange = 3f..60f, steps = 56,
                        onValueChangeFinished = { SettingsStore.update { it.copy(restSec = rest.roundToInt()) } })
                }
            }
            add {
                Column(Modifier.padding(16.dp)) {
                    Text("Hand-wobble sensitivity", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    // Calibrated: none of the presets is in use, so none is shown as picked.
                    ChoiceGroup(listOf(0 to "Low", 1 to "Medium", 2 to "High"), if (s.customMotionThreshold > 0f) -1 else s.motionSensitivity,
                        { v -> SettingsStore.update { it.copy(motionSensitivity = v, customMotionThreshold = 0f) } })
                    Text(
                        if (s.customMotionThreshold > 0f) "Using your calibration (%.4f). Pick one of these to go back to a preset.".format(s.customMotionThreshold)
                        else "Higher notices a steadier hand, but may also think a phone on a wobbly bed is held.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 10.dp, start = 4.dp),
                    )
                }
            }
        }
    })
    SettingsGroup("In a pocket", visible = s.pocketMatters, rows = listOf {
        SwitchRow("Pocket detection", "Lets the screen sleep in a pocket or bag",
            s.pocketDetection, { v -> SettingsStore.update { it.copy(pocketDetection = v) } }, Icons.Rounded.Backpack,
            more = "When the top of the screen is covered in the dark, nothing automatic keeps it on and the camera isn't used. " +
                "Caffeinate, schedules and app rules still keep it on.")
    })
    Text(
        "These work together with Eye presence: the screen stays on if any one of them says so, " +
            "and Caffeinate always wins.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp),
    )
}

// ---------- Rotate ----------

@Composable
fun RotateScreen(s: Settings, status: Status, perms: Perms) = Page("Rotate", status, rotateLines(s, status)) {
    ScheduleNote(s, status) { listOf("the rotation" to it.rotation) }
    NoteCard("For rotation control on the inner (unfolded) screen, allow \"Modify system settings\". " +
        "Android ignores apps' own rotation requests there.",
        visible = s.controlsRotation && !perms.writeSettings, action = perms.askWriteSettings)
    // Unless the status card above already says so (it shows one note at a time, so only when it's this one).
    NoteCard("Rotation control needs \"Display over other apps\".",
        visible = !perms.overlay && s.controlsRotation && status.note != StatusNote.OVERLAY, action = perms.askOverlay)
    SettingsGroup("Screen rotation", listOf {
        Column(Modifier.padding(16.dp)) {
            ChoiceGroup(
                listOf(RotationMode.SYSTEM to "System", RotationMode.AUTO to "Auto", RotationMode.PORTRAIT to "Portrait", RotationMode.FACE to "Follow face"),
                s.rotation,
                { mode ->
                    // One system screen at a time: Face asks for the camera first, the next permission after that.
                    val then = {
                        SettingsStore.update { it.copy(rotation = mode) }
                        if (mode != RotationMode.SYSTEM && !perms.overlay) perms.askOverlay()
                        else if (mode != RotationMode.SYSTEM && !perms.writeSettings) perms.askWriteSettings()
                    }
                    if (mode == RotationMode.FACE) perms.askCamera(then) else then()
                },
            )
            Text(
                when (s.rotation) {
                    RotationMode.SYSTEM -> "Awake leaves rotation to Android."
                    RotationMode.AUTO -> "Auto-rotate: the screen turns with the phone, on both screens."
                    RotationMode.PORTRAIT -> "Always portrait, in every app, even lying on your side."
                    RotationMode.FACE -> "Auto-rotate that stays the right way up for your eyes when you're lying down."
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp, start = 4.dp),
            )
        }
    })
    // Only while Follow face is used somewhere.
    SettingsGroup("Follow face", visible = s.usesFaceRotation, rows = listOf({
        var n by remember(s.rotationConfirmLooks) { mutableFloatStateOf(s.rotationConfirmLooks.toFloat()) }
        val looks = n.roundToInt()
        ControlRow("Checks before turning", if (looks == 1) "1 check" else "$looks checks",
            "More checks mean fewer wrong flips, but slower turning",
            Icons.Rounded.CameraAlt, more = "This many camera checks in a row must agree before the screen turns to a new direction, and only after you turn the phone.") {
            NamedSlider(value = n, onValueChange = { n = it }, valueRange = 1f..4f, steps = 2,
                onValueChangeFinished = { SettingsStore.update { it.copy(rotationConfirmLooks = n.roundToInt()) } })
        }
    }, {
        SwitchRow("Trust gravity while upright", "Go by the phone's tilt when the camera disagrees. Saves battery",
            !s.faceBeatsGravity, { v -> SettingsStore.update { it.copy(faceBeatsGravity = !v) } }, Icons.Rounded.Height,
            more = "The camera is then only used with the phone lying flat (held above you), so reading on your side turns the screen too. " +
                "Off: the camera can win, after one extra matching check.")
    }, {
        SwitchRow("Swap landscape sides", "Turn on if landscape comes out upside down on your phone",
            s.swapSides, { v -> SettingsStore.update { it.copy(swapSides = v) } }, Icons.Rounded.SwapHoriz)
    }))
    // Only when Awake changes rotation somewhere (otherwise there's nothing to leave to you).
    SettingsGroup("When you rotate yourself", visible = s.controlsRotation, rows = listOf {
        var min by remember(s.rotationPauseMin) { mutableFloatStateOf(s.rotationPauseMin.toFloat()) }
        ControlRow("Leave it to you for", "${min.roundToInt()} min",
            "Awake stops changing rotation for this long after you do",
            Icons.Rounded.PanTool) {
            NamedSlider(value = min, onValueChange = { min = it }, valueRange = 1f..30f, steps = 28,
                onValueChangeFinished = { SettingsStore.update { it.copy(rotationPauseMin = min.roundToInt()) } })
        }
    })
    UnfoldedGroup(s, status, perms)
}

// ---------- App settings ----------

/** The pages inside the Settings tab. */
enum class SettingsPage(val title: String) {
    Permissions("Permissions"), Notification("Notification and Island"), Backup("Backup"), Advanced("Advanced")
}

/** The Settings tab: an overview, and the pages it opens. [page] null is the overview. */
@Composable
fun AppSettingsScreen(s: Settings, status: Status, perms: Perms, page: SettingsPage?, open: (SettingsPage?) -> Unit) {
    val scroll = rememberScrollState() // the overview's, kept while one of its pages is open
    val back = { open(null) }
    // Swiping right on a page goes back to the overview (sliders keep their own drags).
    val far = with(androidx.compose.ui.platform.LocalDensity.current) { 72.dp.toPx() }
    val swipe = if (page == null) Modifier else Modifier.pointerInput(Unit) {
        var moved = 0f
        detectHorizontalDragGestures(onDragStart = { moved = 0f }, onDragEnd = { if (moved > far) open(null) }) { _, dx -> moved += dx }
    }
    AnimatedContent(page, swipe, label = "settings page", transitionSpec = {
        // In from the right, and back out the same way.
        val dir = if (targetState != null) 1 else -1
        (slideInHorizontally { dir * it / 4 } + fadeIn()) togetherWith (slideOutHorizontally { -dir * it / 4 } + fadeOut())
    }) { p ->
        when (p) {
            null -> SettingsOverview(s, status, perms, scroll, open)
            SettingsPage.Permissions -> Page(p.title, status, onBack = back) { PermissionRows(perms) }
            SettingsPage.Notification -> Page(p.title, status, onBack = back) {
                NotificationGroup(s, perms)
                IslandGroup(s)
            }
            SettingsPage.Backup -> Page(p.title, status, onBack = back) { BackupGroup() }
            SettingsPage.Advanced -> Page(p.title, status, onBack = back) {
                // Only while something uses the camera: a feature, or Dim first's last look.
                BatteryGroup(s, status, visible = s.needsCamera || (s.warnBeforeSleep && perms.camera))
                AutomationGroup(s)
                DiagnosticsGroup(s)
            }
        }
    }
}

@Composable
private fun SettingsOverview(s: Settings, status: Status, perms: Perms, scroll: ScrollState, open: (SettingsPage) -> Unit) =
    Page("Settings", status, settingsLines(s, status), scroll) {
    var history by remember { mutableStateOf(false) }
    if (history) HistorySheet { history = false }
    @Composable
    fun pageRow(p: SettingsPage, summary: String, icon: ImageVector) =
        ActionRow(p.title, summary, icon, { Icon(Icons.Rounded.ChevronRight, null) }) { open(p) }
    val missing = listOf(perms.overlay, perms.writeSettings, perms.usageAccess, perms.camera, perms.notifications, perms.batteryUnrestricted).count { !it }
    SettingsGroup(null, listOf(
        { pageRow(SettingsPage.Permissions, if (missing == 0) "Everything is allowed" else "$missing not allowed", Icons.Rounded.VerifiedUser) },
        { pageRow(SettingsPage.Notification, if (s.islandEnabled) "Showing in the Island" else "Status, icon, buttons and the Island",
            Icons.Rounded.Notifications) },
        { pageRow(SettingsPage.Backup, if (s.driveAccount.isEmpty()) "Google Drive, your phone's backup, or a file"
            else "Google Drive: " + when (s.driveFrequency) {
                dev.awake.DriveFrequency.ON_CHANGE -> "after each change"
                dev.awake.DriveFrequency.DAILY -> "daily"
                dev.awake.DriveFrequency.WEEKLY -> "weekly"
            }, Icons.Rounded.Backup) },
        { pageRow(SettingsPage.Advanced, "Battery guard, MacroDroid and Tasker, diagnostics", Icons.Rounded.Tune) },
    ))
    SettingsGroup("Caffeinate", listOfNotNull(
        {
            SwitchRow("Turn off with the screen", "Pressing the power button ends Caffeinate and its timer",
                s.caffeinateOffWithScreen, { v -> SettingsStore.update { it.copy(caffeinateOffWithScreen = v) } }, Icons.Rounded.PowerSettingsNew)
        },
        if (s.usesAsleep) {
        {
            SwitchRow("Falling asleep ends it", "When you fall asleep, Caffeinate turns off too. Off: only playback pauses",
                s.asleepEndsCaffeinate, { v -> SettingsStore.update { it.copy(asleepEndsCaffeinate = v) } }, Icons.Rounded.Bedtime)
        }
        } else null,
    ))
    if (canSeeThrough) SettingsGroup("Look", listOfNotNull(
        {
            SwitchRow("See-through bar", "The bar with the tabs is frosted glass too, and stays while you scroll",
                s.glassBar, { v -> SettingsStore.update { it.copy(glassBar = v) } }, Icons.Rounded.BlurOn)
        },
        if (s.glassBar) {
        {
            ControlRow("Opacity of the bar", "${s.barOpacity}%", null, Icons.Rounded.Opacity) {
                NamedSlider(value = s.barOpacity.toFloat(), onValueChange = { v ->
                    val percent = (v / 10).roundToInt() * 10
                    if (percent != s.barOpacity) SettingsStore.update { it.copy(barOpacity = percent) }
                }, valueRange = 0f..90f, steps = 8, onValueChangeFinished = {})
            }
        }
        } else null,
    ))
    SettingsGroup("History", listOf {
        ActionRow("Why did my screen turn off?", "Every decision Awake made, newest first",
            Icons.Rounded.History, { Icon(Icons.Rounded.ChevronRight, null) }) { history = true }
    })
    SettingsGroup(null, listOf {
        ActionRow("Turn everything off", "Every switch, app rules, schedules and rotation. How each is set up is kept", Icons.Rounded.PowerSettingsNew) {
            val before = SettingsStore.value
            SettingsStore.update { it.allOff() }
            Undo.offer("Everything is off") { SettingsStore.update { it.switchesFrom(before) } }
        }
    })
    val context = androidx.compose.ui.platform.LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }
    Text(
        "Tip: Quick Settings has three Awake tiles: Caffeinate, Rotation and Eye presence.\n\nAwake $version",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp),
    )
}

@Composable
private fun PermissionRows(perms: Perms) {
    @Composable
    fun granted(ok: Boolean, ask: () -> Unit) {
        if (ok) Icon(Icons.Rounded.CheckCircle, "Allowed", tint = MaterialTheme.colorScheme.primary)
        else FilledTonalButton(onClick = ask) { Text("Allow") }
    }
    SettingsGroup(null, listOf(
        {
            ActionRow("Display over other apps", "Keeps the screen on reliably and controls rotation",
                Icons.Rounded.Layers, { granted(perms.overlay, perms.askOverlay) }, perms.askOverlay)
        },
        {
            ActionRow("Modify system settings", "Rotation control on the inner screen (sets the rotation lock, then puts it back)",
                Icons.Rounded.ScreenLockRotation, { granted(perms.writeSettings, perms.askWriteSettings) }, perms.askWriteSettings)
        },
        {
            ActionRow("Usage access", "For app rules: lets Awake see which app is open",
                Icons.Rounded.Apps, { granted(perms.usageAccess, perms.askUsageAccess) }, perms.askUsageAccess)
        },
        {
            ActionRow("Camera", "To see whether you're looking, and which way",
                Icons.Rounded.PhotoCamera, { granted(perms.camera) { perms.askCamera {} } }) { perms.askCamera {} }
        },
        {
            ActionRow("Notifications", "Shows what Awake is doing, with a quick off switch",
                Icons.Rounded.Notifications, { granted(perms.notifications, perms.askNotifications) }, perms.askNotifications)
        },
        {
            ActionRow("Unrestricted battery", "Stops Android from closing Awake in the background",
                Icons.Rounded.BatterySaver, { granted(perms.batteryUnrestricted, perms.askBattery) }, perms.askBattery)
        },
    ))
}

@Composable
private fun NotificationGroup(s: Settings, perms: Perms) {
    SettingsGroup("Notification", listOfNotNull(
        {
            // The Island's "Always" Caffeinate pill needs Awake running all the time anyway.
            SwitchRow("Always show status", if (s.alwaysRunsForIsland) "Always on while the Island's Caffeinate pill is set to \"Always\" (below)"
                else if (s.islandEnabled) "Keeps the pill in the Island all the time, with a moon when nothing is on. Off: only there while something is on."
                else "Off: only shown while something is on",
                s.statusNotification || s.alwaysRunsForIsland, { v -> SettingsStore.update { it.copy(statusNotification = v) } }, Icons.Rounded.Info,
                enabled = !s.alwaysRunsForIsland)
        },
        if (!s.islandEnabled) {
        {
            Column(Modifier.padding(16.dp)) {
                Text("Status bar icon", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                ChoiceGroup(NotifIcon.entries.map { it to it.label }, s.notifIcon,
                    { v -> SettingsStore.update { it.copy(notifIcon = v) } })
                Text(
                    when (s.notifIcon) {
                        NotifIcon.ALWAYS -> "The icon is always in the status bar."
                        NotifIcon.WHILE_AWAKE -> "The icon appears while something is keeping the screen on."
                        NotifIcon.NEVER -> "No icon, except the coffee cup while Caffeinate is on."
                    } + " Without the icon, the notification is in Android's Silent section.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp, start = 4.dp),
                )
            }
        }
        } else null,
        if (!s.islandEnabled && s.notifIcon != NotifIcon.NEVER) {
        {
            SwitchRow("Icon shows what's happening", "An eye while the screen is kept on, a moon while it sleeps normally",
                s.notifStateIcon, { v -> SettingsStore.update { it.copy(notifStateIcon = v) } }, Icons.Rounded.Visibility)
        }
        } else null,
        // While in the Island the notification is a fixed, minimal one: none of these change it.
        if (!s.islandEnabled) {
        {
            SwitchRow("Show details", "Every reason, the app rule, rotation, face and phone angle when expanded",
                s.notifDetails, { v -> SettingsStore.update { it.copy(notifDetails = v) } }, Icons.Rounded.Subject)
        }
        } else null,
        if (!s.islandEnabled) {
        {
            SwitchRow("Show buttons", "Caffeinate, Rotate and All off, or timer choices while Caffeinate is on",
                s.notifButtons, { v -> SettingsStore.update { it.copy(notifButtons = v) } }, Icons.Rounded.SmartButton)
        }
        } else null,
        if (!s.islandEnabled) {
        {
            SwitchRow("Show on lock screen", "Shown there too, not only once you unlock",
                s.notifOnLockScreen, { v -> SettingsStore.update { it.copy(notifOnLockScreen = v) } }, Icons.Rounded.Lock)
        }
        } else null,
        if (!s.islandEnabled && android.os.Build.VERSION.SDK_INT >= 36) {
        {
            SwitchRow("Live Update while Caffeinate is on", "A chip in the status bar, counting down when there's a timer",
                s.notifLiveUpdate, { v -> SettingsStore.update { it.copy(notifLiveUpdate = v) } }, Icons.Rounded.Bolt,
                more = "Android always shows Live Updates expanded, so it's kept short then. " +
                    "The rest of the time it's an ordinary notification you can collapse. Not shown while you're in Awake itself.")
        }
        } else null,
        {
            ActionRow("More in Android settings", "Sound, vibration, bubbles and other options for this notification",
                Icons.Rounded.OpenInNew) { perms.openNotificationSettings() }
        },
    ))
}

@Composable
private fun DiagnosticsGroup(s: Settings) {
    // Re-read the size whenever the switch changes or the screen is shown again.
    // (One state for the screen's life: the effect keeps the first state it saw, so it mustn't be swapped for a new one.)
    var deleting by remember { mutableStateOf(false) }
    var diagKb by remember { mutableLongStateOf(dev.awake.Diag.sizeKb()) }
    if (deleting) Confirm("Delete the diagnostics log?", "If you still want to share it, do that first.", "Delete", { deleting = false }) {
        dev.awake.Diag.clear(); diagKb = 0
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(s.diagnostics) { diagKb = dev.awake.Diag.sizeKb(); onPauseOrDispose { } }
    val context = androidx.compose.ui.platform.LocalContext.current
    SettingsGroup("Diagnostics", listOfNotNull(
        {
            SwitchRow("Record diagnostics", "A detailed log, to find out why something happened. Stays on the phone unless you share it" +
                (if (diagKb > 0) " (${diagKb} KB recorded)" else ""),
                s.diagnostics, { v -> SettingsStore.update { it.copy(diagnostics = v) } }, Icons.Rounded.BugReport)
        },
        {
            ActionRow("Share the log", "The history" + (if (diagKb > 0) " and the recorded diagnostics" else "") +
                " as a text file. It names the apps you used and when", Icons.Rounded.Share) {
                dev.awake.Diag.share(context, aboutForLog(context, s)) {
                    android.widget.Toast.makeText(context, "Couldn't make the log", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        },
        {
            ActionRow("Copy recent", "Only the latest part of the log, to paste into a chat right after something went wrong",
                Icons.Rounded.ContentCopy) {
                dev.awake.Diag.copyRecent(context, aboutForLog(context, s)) { kb ->
                    android.widget.Toast.makeText(context, if (kb != null) "Copied the latest $kb KB" else "Couldn't copy the log",
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        },
        if (diagKb > 0 && !s.diagnostics) {
            {
                ActionRow("Delete the diagnostics log", "${diagKb} KB", Icons.Rounded.Delete) {
                    deleting = true
                }
            }
        } else null,
    ))
}

/** The top of a shared log: the phone and the settings that decide about the screen. Never tokens, accounts or places. */
private fun aboutForLog(c: android.content.Context, s: Settings): String {
    val version = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull()
    return """
        Awake $version on ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}
        Rotation: ${s.rotation}, unfolded ${s.unfoldedRotation ?: "the same"}, camera beats gravity ${s.faceBeatsGravity}, confirming looks ${s.rotationConfirmLooks}, swap sides ${s.swapSides}, left to you for ${s.rotationPauseMin} min
        App rules on: ${s.appRulesOn}, for apps ${s.appRules}, for groups ${s.presets.map { it.rule to it.apps }}
        Eye presence: ${s.faceMode}, every ${s.faceIntervalSec} s, in the dark by hand ${s.darkFallback}; in hand ${s.heldMode}, angle ${s.tiltMode}, falling asleep ${s.asleepMode}
        May change system settings: ${android.provider.Settings.System.canWrite(c)}, draw over apps: ${android.provider.Settings.canDrawOverlays(c)}
        Recording diagnostics: ${s.diagnostics}
    """.trimIndent()
}
