package dev.awake

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity as startActivityWith
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.compose.ui.unit.DpSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import java.text.DateFormat
import java.util.Date

/** Home screen widget: what's keeping the screen on, with keep-on, Eye presence and rotation buttons. */
class AwakeWidget : GlanceAppWidget() {
    // Short (buttons only) and tall (with the rotation and face lines); narrow ones drop the button labels.
    // (Content only tells 200 dp wide and 170 dp tall apart: every size here is drawn on each update.)
    override val sizeMode = SizeMode.Responsive(setOf(
        DpSize(110.dp, 100.dp), DpSize(200.dp, 100.dp),
        DpSize(110.dp, 170.dp), DpSize(200.dp, 170.dp),
    ))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        SettingsStore.init(context)
        // Only what the widget shows, so it redraws when that changes and not every second with the sensors.
        // ([refresh] also re-reads what isn't in them, the camera permission, while this session is still running.)
        val model = combine(SettingsStore.flow, StatusStore.flow, nudge) { s, st, _ -> widgetModel(context, s, st) }.distinctUntilChanged()
        val initial = widgetModel(context, SettingsStore.value, StatusStore.flow.value)
        provideContent {
            val m by model.collectAsState(initial)
            GlanceTheme { Content(m) }
        }
    }

    companion object {
        private val nudge = MutableStateFlow(0)
        suspend fun refresh(context: Context) = runCatching { nudge.update { it + 1 }; AwakeWidget().updateAll(context) }
    }
}

/** Everything the widget shows. */
private data class WidgetModel(
    val awake: Boolean,
    val title: String,
    val sub: String?,
    val rotationLine: String?,
    val faceLine: String?,
    /** Short forms for a narrow widget, so the lines aren't cut off. */
    val rotationShort: String?,
    val faceShort: String?,
    val keepOn: Boolean,
    val eyes: Boolean,
    /** The Eyes button opens the app to ask for the camera instead of switching on something that can't work. */
    val eyesNeedCamera: Boolean,
    val rotation: RotationMode,
)

private fun hasCamera(context: Context) =
    context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

private fun widgetModel(context: Context, s: Settings, st: Status): WidgetModel {
    val awake = st.running && st.awake
    val usesFace = s.faceMode || st.rotationMode == RotationMode.FACE
    // To the minute, so it doesn't change every second; within the last minute it says "just now".
    val justNow = st.faceSecondsAgo != null && st.faceSecondsAgo < 60
    val lastSeen = st.faceSeenAt?.takeIf { !justNow }?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) }
    // Only what lasts: "checking" came and went with every touch, faster than the widget is redrawn.
    val paused = when {
        st.heat?.contains("paused") == true -> " · paused, phone hot"
        st.batteryGuardReason != null -> " · paused (${st.batteryGuardReason.lowercase()})"
        st.dark -> " · paused, too dark"
        else -> ""
    }
    return WidgetModel(
        awake = awake,
        title = when {
            !st.running -> "All off"
            st.warningSec != null -> "Sleeping in ${st.warningSec}s"
            awake -> "Staying on"
            else -> "Sleeps normally"
        },
        sub = if (awake && st.reasons.isNotEmpty()) st.reasons.joinToString(" · ") else null,
        rotationLine = if (!st.running) null else when (st.rotationMode) {
            RotationMode.SYSTEM -> "Rotation: Android's setting"
            RotationMode.AUTO -> "Auto-rotate"
            RotationMode.PORTRAIT -> "Portrait, locked"
            RotationMode.FACE -> "${st.orientationLabel} · following your face"
        }.let { line ->
            line + when {
                st.rotationMode == RotationMode.SYSTEM -> ""
                st.ruleRotation && st.foregroundLabel != null -> " · ${st.foregroundLabel}"
                st.unfolded && s.unfoldedRotation != null -> " · inner screen"
                else -> ""
            }
        },
        faceLine = if (!st.running || !usesFace) null
            else (if (justNow) "Saw you just now" else lastSeen?.let { "Saw you at $it" } ?: "Haven't seen you yet") + paused,
        rotationShort = if (!st.running) null else when (st.rotationMode) {
            RotationMode.SYSTEM -> "System"
            RotationMode.AUTO -> "Auto-rotate"
            RotationMode.PORTRAIT -> "Portrait"
            RotationMode.FACE -> st.orientationLabel
        },
        faceShort = if (!st.running || !usesFace) null else if (justNow) "Saw you now" else lastSeen?.let { "Saw you $it" } ?: "Not seen yet",
        keepOn = s.keepOn,
        eyes = s.faceMode,
        eyesNeedCamera = !s.faceMode && !hasCamera(context),
        rotation = (if (st.unfolded) s.unfoldedRotation else null) ?: s.rotation,
    )
}

class AwakeWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = AwakeWidget()
}

@Composable
private fun Content(m: WidgetModel) {
    val c = GlanceTheme.colors
    val size = LocalSize.current
    val wide = size.width >= 200.dp
    // Tall enough for the extra lines; resized smaller, they go and only the status and buttons stay.
    val tall = size.height >= 170.dp
    val fg = if (m.awake) c.onPrimaryContainer else c.onSurface
    val fgDim = if (m.awake) c.onPrimaryContainer else c.onSurfaceVariant
    // A margin around the card, so it doesn't touch the widgets next to it.
    Box(GlanceModifier.fillMaxSize().padding(8.dp)) {
        Column(
            GlanceModifier.fillMaxSize().cornerRadius(24.dp)
                .background(if (m.awake) c.primaryContainer else c.widgetBackground)
                .padding(12.dp)
                .clickable(actionStartActivity<MainActivity>()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth()) {
                Image(ImageProvider(if (m.awake) R.drawable.ic_awake else R.drawable.ic_sleep), null,
                    GlanceModifier.size(24.dp), colorFilter = ColorFilter.tint(fgDim))
                Spacer(GlanceModifier.width(8.dp))
                Column {
                    Text(m.title, maxLines = 1,
                        style = TextStyle(color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium))
                    val sub = m.sub ?: m.rotationLine.takeIf { !tall }
                    if (sub != null) Text(sub, maxLines = 1, style = TextStyle(color = fgDim, fontSize = 12.sp))
                }
            }
            if (tall) {
                Spacer(GlanceModifier.height(10.dp))
                (if (wide) m.rotationLine else m.rotationShort)?.let { InfoLine(R.drawable.ic_rotate, it, fgDim) }
                (if (wide) m.faceLine else m.faceShort)?.let { Spacer(GlanceModifier.height(4.dp)); InfoLine(R.drawable.ic_face, it, fgDim) }
            }
            Spacer(GlanceModifier.defaultWeight())
            Row(GlanceModifier.fillMaxWidth()) {
                WidgetButton(R.drawable.ic_bulb, "Keep on", wide, m.keepOn, spoken(m.keepOn), actionRunCallback<ToggleKeepOn>(), GlanceModifier.defaultWeight())
                Spacer(GlanceModifier.width(6.dp))
                val eyesAction = if (m.eyesNeedCamera) startActivityWith(askCameraIntent(LocalContext.current)) else actionRunCallback<ToggleEyes>()
                WidgetButton(R.drawable.ic_face, "Eyes", wide, m.eyes, spoken(m.eyes), eyesAction, GlanceModifier.defaultWeight())
                Spacer(GlanceModifier.width(6.dp))
                WidgetButton(R.drawable.ic_rotate, when (m.rotation) { RotationMode.SYSTEM -> "System"; RotationMode.AUTO -> "Auto"; RotationMode.PORTRAIT -> "Portrait"; RotationMode.FACE -> "Face" },
                    wide, m.rotation != RotationMode.SYSTEM, "rotation", actionRunCallback<CycleRotation>(), GlanceModifier.defaultWeight())
            }
        }
    }
}

@Composable
private fun InfoLine(icon: Int, text: String, color: ColorProvider) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth().padding(start = 2.dp)) {
        Image(ImageProvider(icon), null, GlanceModifier.size(16.dp), colorFilter = ColorFilter.tint(color))
        Spacer(GlanceModifier.width(8.dp))
        Text(text, maxLines = 1, style = TextStyle(color = color, fontSize = 13.sp))
    }
}

private fun spoken(on: Boolean) = if (on) "on" else "off"

/** [label] is only written on a wide widget. Read out loud it's always there, followed by [state]: the colour says nothing then. */
@Composable
private fun WidgetButton(icon: Int, label: String, wide: Boolean, on: Boolean, state: String, action: androidx.glance.action.Action, modifier: GlanceModifier) {
    val c = GlanceTheme.colors
    val bg: ColorProvider = if (on) c.primary else c.secondaryContainer
    val fg: ColorProvider = if (on) c.onPrimary else c.onSecondaryContainer
    Box(modifier.height(44.dp).cornerRadius(22.dp).background(bg).clickable(action)
        .semantics { contentDescription = "$label, $state" }, contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(ImageProvider(icon), null, GlanceModifier.size(20.dp), colorFilter = ColorFilter.tint(fg))
            if (wide) {
                Spacer(GlanceModifier.width(4.dp))
                Text(label, maxLines = 1, style = TextStyle(color = fg, fontSize = 12.sp, fontWeight = FontWeight.Medium))
            }
        }
    }
}

/** Opens Awake on the Eyes tab and asks for the camera; Eye presence goes on once it's allowed. */
private fun askCameraIntent(context: Context) =
    Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_ASK, MainActivity.ASK_EYES)

private suspend fun afterChange(context: Context) {
    AwakeService.sync(context)
    AwakeWidget.refresh(context)
}

class ToggleKeepOn : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        SettingsStore.init(context)
        SettingsStore.toggleKeepOn()
        afterChange(context)
    }
}

class ToggleEyes : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        SettingsStore.init(context)
        val on = !SettingsStore.value.faceMode
        if (on && !hasCamera(context)) {
            // The widget hadn't caught up with the permission: ask in the app rather than switch on a blind check.
            runCatching { context.startActivity(askCameraIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            AwakeWidget.refresh(context)
            return
        }
        SettingsStore.update { it.copy(faceMode = on) }
        afterChange(context)
    }
}

class CycleRotation : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        SettingsStore.init(context)
        AwakeService.cycleDefaultRotation(context)
        afterChange(context)
    }
}
