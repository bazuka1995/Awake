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

/** Whether the floating pill is showing; pages set it back to true when scrolled to the bottom. */
val LocalPillShown = staticCompositionLocalOf<MutableState<Boolean>?> { null }

/** One live line in a tab's "Right now" card. */
data class LiveLine(val icon: ImageVector, val text: String)

/**
 * The scrolling page every tab uses: a big title, the overall status card, the tab's own
 * "Right now" card (what this section is seeing and deciding), then the tab's settings.
 * With [onBack] it's a page inside a tab: a back arrow by the title, and only its settings.
 */
@Composable
fun Page(title: String, status: Status, live: List<LiveLine> = emptyList(),
         scroll: ScrollState = rememberScrollState(), onBack: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    // At the bottom of the page (or a page too short to scroll), bring the floating pill back.
    val pillShown = LocalPillShown.current
    val atBottom = !scroll.canScrollForward
    LaunchedEffect(atBottom) { if (atBottom) pillShown?.value = true }
    var history by remember { mutableStateOf(false) }
    if (history) HistorySheet { history = false }
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding() // outside the scroll, so content never slides under the clock
            .verticalScroll(scroll)
            .padding(bottom = 120.dp), // room for the floating pill
    ) {
        if (onBack != null) Row(verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 12.dp, end = 16.dp, top = 24.dp, bottom = 4.dp)) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Settings") }
            Spacer(Modifier.width(4.dp))
            Text(title, style = MaterialTheme.typography.headlineMedium)
        } else Text(
            title,
            style = MaterialTheme.typography.displaySmall,
            modifier = Modifier.padding(start = 32.dp, top = 32.dp, bottom = 16.dp),
        )
        if (onBack == null) StatusCard(status) { history = true }
        if (live.isNotEmpty()) LiveCard(live)
        content()
    }
}

@Composable
fun LiveCard(lines: List<LiveLine>) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(HeroCorner),
        modifier = Modifier.padding(horizontal = 16.dp).padding(top = GroupGap).fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Right now", style = MaterialTheme.typography.labelLarge)
            lines.forEach { l ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(l.icon, null, Modifier.size(20.dp))
                    Text(l.text, style = MaterialTheme.typography.bodyMedium)
                }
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

private fun eyeLines(base: Settings, st: Status): List<LiveLine> {
    if (!st.running) return emptyList()
    val s = base.effective(st)
    return buildList {
        // The button itself, whatever a schedule does on top.
        add(LiveLine(if (base.keepOn) Icons.Rounded.Lightbulb else Icons.Outlined.Lightbulb,
            if (base.keepOn) "Keep-on button is on" + (st.timerLeftSec?.let { " · %d:%02d left".format(it / 60, it % 60) } ?: "")
            else "Keep-on button is off"))
        if (s.faceMode) {
            val seen = st.faceSecondsAgo
            add(LiveLine(Icons.Rounded.Face, when {
                st.cameraActive -> "Looking for your face now…"
                st.dark -> "Too dark to see you" + if (s.darkFallback) ", using Hand presence instead" else ""
                seen == null -> "Haven't seen your face yet"
                seen < 2 -> "You're looking" + if (st.eyesOpen == false) " (eyes closed)" else ""
                st.faceHoldSec != null -> "Last saw you $seen s ago · stays on for ${st.faceHoldSec} s more"
                else -> "Last saw you $seen s ago · no longer keeping on"
            }))
            add(LiveLine(Icons.Rounded.Schedule, when {
                st.nextLookSec == null && st.dark -> "Not checking: too dark (${st.lux?.let { "%.0f lux".format(it) } ?: "?"})"
                st.nextLookSec == null && !st.reasons.none { it != "Looking" } -> "Not checking: something else is keeping it on"
                st.nextLookSec == null -> "Not checking (screen off or no camera access)"
                else -> "Next check in ${st.nextLookSec} s"
            }))
            add(LiveLine(Icons.Rounded.WbIncandescent, listOfNotNull(
                st.lux?.let { "Light %.0f lux".format(it) }, st.cameraBrightness?.let { "camera brightness $it/255" },
            ).joinToString(" · ").ifEmpty { "Light: waiting for sensor" }))
        } else {
            add(LiveLine(Icons.Rounded.VisibilityOff, "Eye presence is off"))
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
    if (!s.tiltMode && !s.heldMode && !(s.faceMode && s.darkFallback)) return listOf(LiveLine(Icons.Rounded.DoNotTouch, "Hand presence is off"))
    val t = st.tiltDeg ?: return listOf(LiveLine(Icons.Rounded.Sensors, "Waiting for sensors (screen must be on)"))
    return buildList {
        add(LiveLine(Icons.Rounded.Straighten, "Angle $t° · " + when {
            t < 25 -> "flat, face up"
            t < 70 -> "tilted towards you"
            t < 110 -> "upright"
            t < 155 -> "tilted back, above you"
            else -> "face down / held above you"
        } + if (s.tiltMode) (if (t in s.tiltMin..s.tiltMax) " · in your range" else " · outside your range") else ""))
        add(LiveLine(Icons.Rounded.PanTool, (st.holdState ?: "") +
            " · wobble %.3f (counts above %.3f)".format(st.motion, st.motionThreshold)))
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
                add(LiveLine(Icons.Rounded.PhoneAndroid, "Phone: ${phoneWords(up, flat)}"))
                add(LiveLine(Icons.Rounded.Visibility,
                    if (head == null) "Eyes: not seen yet" else "Eyes: ${eyeWords(head)}"))
                add(LiveLine(Icons.Rounded.AutoAwesome, when {
                    head == null -> "Auto-rotate until it sees your eyes: $screen."
                    flat -> "The phone is flat, so only your eyes count: $screen."
                    up == null -> "Showing $screen to match your eyes."
                    head == up && head == 0 -> "You and the phone are both upright, so it's portrait."
                    head == up -> "You turned the phone while sitting up, so it rotated to $screen, just like auto-rotate."
                    head == 0 -> "The phone is ${phoneWords(up, flat)}, but you're lying the same way, " +
                        "so it stays portrait to your eyes. Auto-rotate would have turned it."
                    up == 0 -> "The phone is upright but you're lying on your side, so it shows $screen to match your eyes."
                    else -> "Showing $screen to match your eyes rather than gravity."
                }))
                add(LiveLine(Icons.Rounded.Schedule, when {
                    st.cameraActive -> "Checking your face now…"
                    st.dark -> "Too dark to see you: turn the phone and auto-rotate follows it"
                    st.nextLookSec != null -> "Next face check in ${st.nextLookSec} s (sooner if you turn the phone)"
                    else -> "Not checking right now"
                }))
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
    val container by animateColorAsState(
        if (awake) colors.primaryContainer else colors.surfaceContainerHigh,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "status",
    )
    Surface(
        onClick = onClick,
        color = container,
        shape = RoundedCornerShape(HeroCorner),
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(20.dp)) {
            Icon(
                if (awake) Icons.Rounded.LightMode else Icons.Rounded.Bedtime, null,
                modifier = Modifier.size(36.dp),
                tint = if (awake) colors.onPrimaryContainer else colors.onSurfaceVariant,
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
                    if (awake && status.reasons.isNotEmpty()) add(status.reasons.joinToString(" · "))
                    status.timerLeftSec?.let { add("%d:%02d left".format(it / 60, it % 60)) }
                    if (status.running && status.orientationLabel != "System") add("Rotation: ${status.orientationLabel}")
                }
                if (details.isNotEmpty()) {
                    Text(details.joinToString("  •  "), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Icon(Icons.Rounded.History, "History", tint = if (awake) colors.onPrimaryContainer else colors.onSurfaceVariant)
        }
    }
    status.note?.let { NoteCard(it) }
}

// ---------- Eye presence (keep-on button, looking at the screen, timer) ----------

private val TimerChoices = listOf(0 to "∞", 15 to "15m", 30 to "30m", 60 to "1h", 120 to "2h")

@Composable
fun EyesScreen(s: Settings, status: Status, perms: Perms) = Page("Eye presence", status, eyeLines(s, status)) {
    ScheduleNote(s, status) { listOf("Eye presence" to it.faceMode, "Falling asleep" to it.asleepMode) }
    // The one big button, like Wakey's lightbulb.
    val colors = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (s.keepOn) colors.primary else colors.surfaceContainerHighest,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "big")
    val fg = if (s.keepOn) colors.onPrimary else colors.onSurface
    Surface(
        onClick = { SettingsStore.toggleKeepOn() },
        color = bg, contentColor = fg,
        shape = RoundedCornerShape(if (s.keepOn) 48.dp else 32.dp),
        modifier = Modifier.padding(horizontal = 16.dp).padding(top = GroupGap).fillMaxWidth().height(180.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(if (s.keepOn) Icons.Rounded.Lightbulb else Icons.Outlined.Lightbulb, null, Modifier.size(64.dp))
            Spacer(Modifier.height(8.dp))
            Text(if (s.keepOn) "Keeping the screen on" else "Tap to keep the screen on",
                style = MaterialTheme.typography.titleLarge)
        }
    }
    SettingsGroup("Keep on for", listOf {
        Column(Modifier.padding(16.dp)) {
            ChoiceGroup(TimerChoices, s.timerMinutes, { m ->
                SettingsStore.update {
                    it.copy(timerMinutes = m,
                        timerEndsAt = if (it.keepOn && m > 0) System.currentTimeMillis() + m * 60_000L else 0)
                }
            })
            Text(
                "When the time is up the screen goes back to sleeping normally. The Quick Settings tile uses this too.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 10.dp, start = 4.dp),
            )
        }
    })
    SettingsGroup("Looking at the screen", buildList {
        add {
            SwitchRow("Keep on while I'm looking",
                if (s.faceMode && !perms.camera) "No camera access, so it can't check. Switch off and on again to allow it"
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
                    Slider(value = grace, onValueChange = { grace = it }, valueRange = 5f..120f, steps = 22,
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
                Slider(value = idx, onValueChange = { idx = it }, valueRange = 0f..choices.lastIndex.toFloat(), steps = choices.size - 2,
                    onValueChangeFinished = { SettingsStore.update { it.copy(faceIntervalSec = choices[idx.roundToInt()]) } })
            }
        }
        if (s.usesEyes) {
            add {
                SwitchRow("In the dark, keep on while it's in my hand",
                    if (s.darkHandCovered) "Already covered: \"Keep on while I'm holding it\" (Hand tab) does this in any light" else
                    "When it's too dark for the camera, fall back to Hand presence: stays on while you hold it, " +
                        "sleeps once it's been still for a while",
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
                RangeSlider(
                    value = range, onValueChange = { range = it }, valueRange = 0f..180f, steps = 35,
                    onValueChangeFinished = {
                        SettingsStore.update { it.copy(tiltMin = range.start.roundToInt(), tiltMax = range.endInclusive.roundToInt()) }
                    },
                )
            }
        }
        if (s.usesAngle) add {
            SwitchRow("Not when resting on a surface",
                "Held above you lying down and face down on a table are both 180°. A phone in your hand always " +
                    "wobbles a little, so the angle only counts while the phone isn't perfectly still. " +
                    "Off: it also stays on at rest, like on a stand (this works alongside \"Keep on while I'm holding it\").",
                s.ignoreResting, { v -> SettingsStore.update { it.copy(ignoreResting = v) } }, Icons.Rounded.TableRestaurant)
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
                    "Three quick steps: in your hand, put down, and lying back. Fixes the screen turning off while you hold it above you.",
                    Icons.Rounded.Tune, { Icon(Icons.Rounded.ChevronRight, null) }) { wizard = true }
            }
            add {
                var rest by remember(s.restSec) { mutableFloatStateOf(s.restSec.toFloat()) }
                ControlRow("Still for this long = put down", "${rest.roundToInt()} s",
                    "Lying flat on a table counts sooner, after 5 s." + if (s.heldMode) "" else " Used by " + users.joinToString(", ") + ".", Icons.Rounded.HourglassBottom) {
                    Slider(value = rest, onValueChange = { rest = it }, valueRange = 3f..60f, steps = 56,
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
        SwitchRow("Pocket detection", "With the top of the screen covered in the dark (a pocket or bag, or something on top of it), " +
            "nothing automatic keeps it on and the camera isn't used. Caffeinate, schedules and app rules still do.",
            s.pocketDetection, { v -> SettingsStore.update { it.copy(pocketDetection = v) } }, Icons.Rounded.Backpack)
    })
    Text(
        "These work together with Eye presence: the screen stays on if any one of them says so, " +
            "and the big keep-on button always wins.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp),
    )
}

// ---------- Rotate ----------

@Composable
fun RotateScreen(s: Settings, status: Status, perms: Perms) = Page("Rotate", status, rotateLines(s, status)) {
    ScheduleNote(s, status) { listOf("the rotation" to it.rotation) }
    NoteCard("For rotation control on the inner (unfolded) screen, allow \"Modify system settings\" in Settings → Permissions. " +
        "Android ignores apps' rotation requests on large screens, but still obeys the rotation lock, which Awake then sets for you.",
        visible = s.controlsRotation && !perms.writeSettings)
    // Unless the status card above already says so (it shows one note at a time, so only when it's this one).
    NoteCard("Rotation control needs \"Display over other apps\". Turn it on in Settings → Permissions.",
        visible = !perms.overlay && s.controlsRotation && status.note != StatusNote.OVERLAY)
    SettingsGroup("Screen rotation", listOf {
        Column(Modifier.padding(16.dp)) {
            ChoiceGroup(
                listOf(RotationMode.SYSTEM to "System", RotationMode.AUTO to "Auto", RotationMode.PORTRAIT to "Portrait", RotationMode.FACE to "Face"),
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
                    RotationMode.FACE -> "Auto-rotate, except when your eyes turn with the phone: lying on your side, a phone held " +
                        "upright to you stays portrait. Turning the phone while sitting up rotates at once, and YouTube goes full screen as usual."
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
        ControlRow("Checks before turning", if (looks == 1) "1 look" else "$looks looks",
            "Camera checks in a row that must agree before the screen turns to a new direction (and only after you turn " +
                "the phone). More = fewer wrong flips, but turning takes a little longer.",
            Icons.Rounded.CameraAlt) {
            Slider(value = n, onValueChange = { n = it }, valueRange = 1f..4f, steps = 2,
                onValueChangeFinished = { SettingsStore.update { it.copy(rotationConfirmLooks = n.roundToInt()) } })
        }
    }, {
        SwitchRow("Trust gravity while upright", "When the camera and the phone's tilt disagree, go with the tilt, and only " +
            "use the camera with the phone lying flat (held above you). Saves battery, but reading on your side turns too. " +
            "Off: the camera can win, after one extra matching check.",
            !s.faceBeatsGravity, { v -> SettingsStore.update { it.copy(faceBeatsGravity = !v) } }, Icons.Rounded.Height)
    }, {
        SwitchRow("Swap landscape sides", "Turn on if landscape comes out upside down on your phone",
            s.swapSides, { v -> SettingsStore.update { it.copy(swapSides = v) } }, Icons.Rounded.SwapHoriz)
    }))
    // Only when Awake changes rotation somewhere (otherwise there's nothing to leave to you).
    SettingsGroup("When you rotate yourself", visible = s.controlsRotation, rows = listOf {
        var min by remember(s.rotationPauseMin) { mutableFloatStateOf(s.rotationPauseMin.toFloat()) }
        ControlRow("Leave it to you for", "${min.roundToInt()} min",
            "Tap auto-rotate in Quick Settings or the rotate button, and Awake stops changing rotation for this long",
            Icons.Rounded.PanTool) {
            Slider(value = min, onValueChange = { min = it }, valueRange = 1f..30f, steps = 28,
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
        { pageRow(SettingsPage.Notification, if (s.islandEnabled) "Showing in the Essentials Island" else "Status, icon, buttons and the Essentials Island",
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
            SwitchRow("Falling asleep ends it", "With Falling asleep on: closing your eyes turns Caffeinate off too. " +
                "Off: playback still pauses but the screen stays on",
                s.asleepEndsCaffeinate, { v -> SettingsStore.update { it.copy(asleepEndsCaffeinate = v) } }, Icons.Rounded.Bedtime)
        }
        } else null,
    ))
    SettingsGroup("History", listOf {
        ActionRow("Why did my screen turn off?", "Every decision Awake made, newest first. Also opens from the status card.",
            Icons.Rounded.History, { Icon(Icons.Rounded.ChevronRight, null) }) { history = true }
    })
    SettingsGroup(null, listOf {
        ActionRow("Turn everything off", "Including app rules; your settings are kept for next time", Icons.Rounded.PowerSettingsNew) {
            SettingsStore.update { it.allOff() }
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
                else "What's keeping the screen on, the app rule and rotation, with quick buttons. " +
                "Off: only shown while something is on.",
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
                    } + " With the icon, the notification sits with your other notifications (still silent); " +
                        "without it, in the Silent section. Android only shows icons for notifications outside Silent.",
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
            SwitchRow("Show buttons", "Caffeinate, Rotate and All off. While Caffeinate is on: No limit, 30 min and 1 hour (tap the notification to turn it off)",
                s.notifButtons, { v -> SettingsStore.update { it.copy(notifButtons = v) } }, Icons.Rounded.SmartButton)
        }
        } else null,
        if (!s.islandEnabled) {
        {
            SwitchRow("Show on lock screen", "Off: hidden on the lock screen",
                s.notifOnLockScreen, { v -> SettingsStore.update { it.copy(notifOnLockScreen = v) } }, Icons.Rounded.Lock)
        }
        } else null,
        if (!s.islandEnabled && android.os.Build.VERSION.SDK_INT >= 36) {
        {
            SwitchRow("Live Update while Caffeinate is on", "Android 16+: a chip in the status bar while the keep-on button is on, " +
                "counting down when there's a timer. Android always shows Live Updates expanded, so it's kept short then; " +
                "the rest of the time it's an ordinary notification you can collapse. Not shown while you're in Awake itself.",
                s.notifLiveUpdate, { v -> SettingsStore.update { it.copy(notifLiveUpdate = v) } }, Icons.Rounded.Bolt)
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
    var diagKb by remember { mutableLongStateOf(dev.awake.Diag.sizeKb()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(s.diagnostics) { diagKb = dev.awake.Diag.sizeKb(); onPauseOrDispose { } }
    val context = androidx.compose.ui.platform.LocalContext.current
    SettingsGroup("Diagnostics", listOfNotNull(
        {
            SwitchRow("Record diagnostics", "Keep a detailed log of every camera look and how the phone was turned, " +
                "to find out later why something happened. Stays on the phone unless you share it, up to 2 MB" +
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
        if (diagKb > 0 && !s.diagnostics) {
            {
                ActionRow("Delete the diagnostics log", "${diagKb} KB", Icons.Rounded.Delete) {
                    dev.awake.Diag.clear(); diagKb = 0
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
