package dev.awake.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.awake.RotationMode
import dev.awake.Settings
import dev.awake.SettingsStore
import dev.awake.Status
import kotlin.math.roundToInt

enum class Tab(val label: String, val icon: ImageVector) {
    Wakey("Wakey", Icons.Rounded.Coffee),
    Kin("KinScreen", Icons.Rounded.Visibility),
    Rotate("Rotate", Icons.Rounded.ScreenRotation),
    Apps("Apps", Icons.Rounded.Apps),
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
)

/** The scrolling page every tab uses: a big title, a status card, then the tab's groups. */
@Composable
fun Page(title: String, status: Status, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(bottom = 120.dp), // room for the floating pill
    ) {
        Text(
            title,
            style = MaterialTheme.typography.displaySmall,
            modifier = Modifier.padding(start = 32.dp, top = 32.dp, bottom = 16.dp),
        )
        StatusCard(status)
        content()
    }
}

@Composable
fun StatusCard(status: Status) {
    val colors = MaterialTheme.colorScheme
    val awake = status.running && status.awake
    val container by animateColorAsState(
        if (awake) colors.primaryContainer else colors.surfaceContainerHigh,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "status",
    )
    Surface(
        color = container,
        shape = RoundedCornerShape(32.dp),
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(20.dp)) {
            Icon(
                if (awake) Icons.Rounded.LightMode else Icons.Rounded.Bedtime, null,
                modifier = Modifier.size(36.dp),
                tint = if (awake) colors.onPrimaryContainer else colors.onSurfaceVariant,
            )
            Spacer(Modifier.width(16.dp))
            Column {
                Text(
                    when {
                        !status.running -> "Everything is off"
                        awake -> "Screen staying on"
                        else -> "Screen sleeps normally"
                    },
                    style = MaterialTheme.typography.titleLarge,
                )
                val details = buildList {
                    if (awake) add(status.reasons.joinToString(" · "))
                    status.timerLeftSec?.let { add("%d:%02d left".format(it / 60, it % 60)) }
                    if (status.running && status.orientationLabel != "System") add("Rotation: ${status.orientationLabel}")
                }
                if (details.isNotEmpty()) {
                    Text(details.joinToString("  •  "), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    status.note?.let { NoteCard(it) }
}

// ---------- Wakey ----------

private val TimerChoices = listOf(0 to "∞", 15 to "15m", 30 to "30m", 60 to "1h", 120 to "2h")

@Composable
fun WakeyScreen(s: Settings, status: Status) = Page("Wakey", status) {
    // The one big button, like Wakey's lightbulb.
    val colors = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (s.keepOn) colors.primary else colors.surfaceContainerHighest,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "big")
    val fg = if (s.keepOn) colors.onPrimary else colors.onSurface
    Surface(
        onClick = { SettingsStore.setKeepOn(!s.keepOn) },
        color = bg, contentColor = fg,
        shape = RoundedCornerShape(if (s.keepOn) 48.dp else 32.dp),
        modifier = Modifier.padding(16.dp).fillMaxWidth().height(180.dp),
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
    SettingsGroup("Automatic", listOf {
        SwitchRow("While charging", "Keep the screen on whenever the phone is plugged in",
            s.whileCharging, { v -> SettingsStore.update { it.copy(whileCharging = v) } }, Icons.Rounded.BatteryChargingFull)
    })
}

// ---------- KinScreen ----------

@Composable
fun KinScreen(s: Settings, status: Status, perms: Perms) = Page("KinScreen", status) {
    SettingsGroup("Angle", buildList {
        add {
            SwitchRow("Keep on at certain angles", "Stays on while you hold the phone, sleeps when you put it down flat",
                s.tiltMode, { v -> SettingsStore.update { it.copy(tiltMode = v) } }, Icons.Rounded.ScreenLockRotation)
        }
        if (s.tiltMode) add {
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
        if (s.tiltMode) add {
            SwitchRow("Not when resting on a surface",
                "Held above you lying down and face down on a table are both 180°. A phone in your hand always " +
                    "wobbles a little, so the angle only counts while the phone isn't perfectly still.",
                s.ignoreResting, { v -> SettingsStore.update { it.copy(ignoreResting = v) } }, Icons.Rounded.TableRestaurant)
        }
    })
    SettingsGroup("In your hand", buildList {
        add {
            SwitchRow("Keep on while I'm holding it", "At any angle, as long as it moves like it's in a hand",
                s.heldMode, { v -> SettingsStore.update { it.copy(heldMode = v) } }, Icons.Rounded.PanTool)
        }
        if (s.tiltMode || s.heldMode) {
            add {
                var rest by remember(s.restSec) { mutableFloatStateOf(s.restSec.toFloat()) }
                ControlRow("Still for this long = put down", "${rest.roundToInt()} s", null, Icons.Rounded.HourglassBottom) {
                    Slider(value = rest, onValueChange = { rest = it }, valueRange = 3f..60f, steps = 56,
                        onValueChangeFinished = { SettingsStore.update { it.copy(restSec = rest.roundToInt()) } })
                }
            }
            add {
                Column(Modifier.padding(16.dp)) {
                    Text("Hand-wobble sensitivity", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    ChoiceGroup(listOf(0 to "Low", 1 to "Medium", 2 to "High"), s.motionSensitivity,
                        { v -> SettingsStore.update { it.copy(motionSensitivity = v) } })
                    Text(
                        "Higher notices a steadier hand, but may also think a phone on a wobbly bed is held.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 10.dp, start = 4.dp),
                    )
                }
            }
            add {
                ActionRow(
                    "Right now",
                    listOfNotNull(
                        status.tiltDeg?.let { "$it°" },
                        status.holdState,
                        "movement %.3f".format(status.motion).takeIf { status.tiltDeg != null },
                    ).joinToString(" · ").ifEmpty { "Waiting for sensors…" },
                    Icons.Rounded.Sensors,
                ) {}
            }
        }
    })
    SettingsGroup("Looking at the screen", buildList {
        add {
            SwitchRow("Keep on while I'm looking", "Checks the front camera every few seconds for your face",
                s.faceMode && perms.camera, { v ->
                    if (v) perms.askCamera { SettingsStore.update { it.copy(faceMode = true) } }
                    else SettingsStore.update { it.copy(faceMode = false) }
                }, Icons.Rounded.Face)
        }
        if (s.faceMode) {
            add {
                SwitchRow("Only when my eyes are open", "Lets the screen sleep if you doze off with the phone in hand",
                    s.requireEyesOpen, { v -> SettingsStore.update { it.copy(requireEyesOpen = v) } }, Icons.Rounded.RemoveRedEye)
            }
            add {
                var grace by remember(s.faceGraceSec) { mutableFloatStateOf(s.faceGraceSec.toFloat()) }
                ControlRow("Stay on after looking away", "${grace.roundToInt()} s", null, Icons.Rounded.Timer) {
                    Slider(value = grace, onValueChange = { grace = it }, valueRange = 5f..120f, steps = 22,
                        onValueChangeFinished = { SettingsStore.update { it.copy(faceGraceSec = grace.roundToInt()) } })
                }
            }
            add {
                val seen = status.faceSecondsAgo
                ActionRow(
                    "Last seen",
                    when {
                        seen == null -> "No face yet"
                        seen < 2 -> "Just now" + (status.eyesOpen?.let { if (it) ", eyes open" else ", eyes closed" } ?: "")
                        else -> "$seen s ago"
                    },
                    Icons.Rounded.CenterFocusWeak,
                ) {}
            }
            add {
                SwitchRow("In the dark, keep on while it's in my hand",
                    "When it's too dark for the camera, fall back to hand wobble: stays on while you hold it, " +
                        "sleeps once it's been still for a while",
                    s.darkFallback, { v -> SettingsStore.update { it.copy(darkFallback = v) } }, Icons.Rounded.DarkMode)
            }
            add {
                ActionRow(
                    "Light",
                    listOfNotNull(
                        status.lux?.let { "%.0f lux".format(it) },
                        status.cameraBrightness?.let { "camera brightness $it/255" },
                        if (status.dark) "too dark to see you" else null,
                    ).joinToString(" · ").ifEmpty { "Waiting for sensors…" },
                    Icons.Rounded.WbIncandescent,
                ) {}
            }
        }
    })
    Text(
        "These work together: the screen stays on if any one of them says so, and the Wakey switch always wins. " +
            "With the face check on, Awake also looks for you before letting the screen sleep. " +
            "The camera works best with some light on your face, and a green camera dot appears briefly each time it checks.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp),
    )
}

// ---------- Rotate ----------

@Composable
fun RotateScreen(s: Settings, status: Status, perms: Perms) = Page("Rotate", status) {
    if (s.rotation != RotationMode.SYSTEM && !perms.writeSettings) {
        NoteCard("For rotation control on the inner (unfolded) screen, allow \"Modify system settings\" in the Settings tab. " +
            "Android ignores apps' rotation requests on large screens, but still obeys the rotation lock, which Awake then sets for you.")
    }
    if (!perms.overlay && s.rotation != RotationMode.SYSTEM) {
        NoteCard("Rotation control needs \"Display over other apps\". Turn it on in the Settings tab.")
    }
    SettingsGroup("Screen rotation", listOf {
        Column(Modifier.padding(16.dp)) {
            ChoiceGroup(
                listOf(RotationMode.SYSTEM to "System", RotationMode.AUTO to "Auto", RotationMode.PORTRAIT to "Portrait", RotationMode.FACE to "Face"),
                s.rotation,
                { mode ->
                    if (mode == RotationMode.FACE) perms.askCamera { SettingsStore.update { it.copy(rotation = mode) } }
                    else SettingsStore.update { it.copy(rotation = mode) }
                    if (mode != RotationMode.SYSTEM && !perms.overlay) perms.askOverlay()
                    else if (mode != RotationMode.SYSTEM && !perms.writeSettings) perms.askWriteSettings()
                },
            )
            Text(
                when (s.rotation) {
                    RotationMode.SYSTEM -> "Awake leaves rotation to Android."
                    RotationMode.AUTO -> "Auto-rotate: the screen turns with the phone, on both screens."
                    RotationMode.PORTRAIT -> "Always portrait, in every app, even lying on your side."
                    RotationMode.FACE -> "Turns the screen to match which way your eyes are, not which way is down. " +
                        "Lying on your side, a phone held upright stays portrait to you."
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp, start = 4.dp),
            )
        }
    })
    if (s.rotation == RotationMode.FACE) {
        SettingsGroup("Follow face", listOf(
            {
                ActionRow(
                    "Your head points",
                    when (status.headAngle) {
                        null -> "Not seen yet"
                        0 -> "To the top of the phone"
                        90 -> "To the right edge of the phone"
                        180 -> "To the bottom of the phone"
                        else -> "To the left edge of the phone"
                    } + "  →  ${status.orientationLabel}",
                    Icons.Rounded.Explore,
                ) {}
            },
            {
                SwitchRow("Swap landscape sides", "Turn on if landscape comes out upside down on your phone",
                    s.swapSides, { v -> SettingsStore.update { it.copy(swapSides = v) } }, Icons.Rounded.SwapHoriz)
            },
        ))
    }
}

// ---------- App settings ----------

@Composable
fun AppSettingsScreen(s: Settings, status: Status, perms: Perms) = Page("Settings", status) {
    @Composable
    fun granted(ok: Boolean, ask: () -> Unit) {
        if (ok) Icon(Icons.Rounded.CheckCircle, "Allowed", tint = MaterialTheme.colorScheme.primary)
        else FilledTonalButton(onClick = ask) { Text("Allow") }
    }
    SettingsGroup("Permissions", listOf(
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
    SettingsGroup("Camera checks", listOf {
        var every by remember(s.faceIntervalSec) { mutableFloatStateOf(s.faceIntervalSec.toFloat()) }
        ControlRow("Check every", "${every.roundToInt()} s", "Less often saves battery; more often reacts faster",
            Icons.Rounded.Schedule) {
            Slider(value = every, onValueChange = { every = it }, valueRange = 2f..30f, steps = 27,
                onValueChangeFinished = { SettingsStore.update { it.copy(faceIntervalSec = every.roundToInt()) } })
        }
    })
    SettingsGroup("Notification", listOf {
        SwitchRow("Always show status", "What's keeping the screen on, the app rule and rotation, with quick buttons. " +
            "Off: only shown while something is on.",
            s.statusNotification, { v -> SettingsStore.update { it.copy(statusNotification = v) } }, Icons.Rounded.Info)
    })
    SettingsGroup(null, listOf {
        ActionRow("Turn everything off", "Including app rules; your settings are kept for next time", Icons.Rounded.PowerSettingsNew) {
            SettingsStore.update { it.allOff() }
        }
    })
    Text(
        "Tip: add the \"Stay awake\" tile to Quick Settings for one-tap keep-on.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp),
    )
}
