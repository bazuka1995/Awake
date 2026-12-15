package dev.awake

import android.content.Context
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
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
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
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.compose.ui.unit.DpSize

/** Home screen widget: what's keeping the screen on, with keep-on, Eye presence and rotation buttons. */
class AwakeWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(DpSize(110.dp, 100.dp), DpSize(180.dp, 100.dp), DpSize(250.dp, 100.dp)))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        SettingsStore.init(context)
        provideContent {
            // Follow both live, so taps and status changes redraw it straight away.
            val s by SettingsStore.flow.collectAsState()
            val st by StatusStore.flow.collectAsState()
            GlanceTheme { Content(s, st) }
        }
    }

    companion object {
        suspend fun refresh(context: Context) = runCatching { AwakeWidget().updateAll(context) }
    }
}

class AwakeWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = AwakeWidget()
}

@Composable
private fun Content(s: Settings, st: Status) {
    val c = GlanceTheme.colors
    val awake = st.running && st.awake
    val wide = LocalSize.current.width >= 200.dp
    // A margin around the card, so it doesn't touch the widgets next to it.
    Box(GlanceModifier.fillMaxSize().padding(8.dp)) {
    Column(
        GlanceModifier.fillMaxSize().cornerRadius(24.dp)
            .background(if (awake) c.primaryContainer else c.widgetBackground)
            .padding(12.dp)
            .clickable(actionStartActivity<MainActivity>()),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth()) {
            Image(ImageProvider(if (awake) R.drawable.ic_awake else R.drawable.ic_sleep), null,
                GlanceModifier.size(24.dp), colorFilter = ColorFilter.tint(if (awake) c.onPrimaryContainer else c.onSurfaceVariant))
            Spacer(GlanceModifier.width(8.dp))
            Column {
                Text(
                    when {
                        !st.running -> "All off"
                        st.warningSec != null -> "Sleeping in ${st.warningSec}s"
                        awake -> "Staying on"
                        else -> "Sleeps normally"
                    },
                    style = TextStyle(color = if (awake) c.onPrimaryContainer else c.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                )
                val sub = when {
                    awake -> st.reasons.joinToString(" · ")
                    st.running && st.orientationLabel != "System" -> "Rotation: ${st.orientationLabel}"
                    else -> null
                }
                if (sub != null) Text(sub, maxLines = 1,
                    style = TextStyle(color = if (awake) c.onPrimaryContainer else c.onSurfaceVariant, fontSize = 12.sp))
            }
        }
        Spacer(GlanceModifier.defaultWeight())
        Row(GlanceModifier.fillMaxWidth()) {
            WidgetButton(R.drawable.ic_bulb, if (wide) "Keep on" else null, s.keepOn, actionRunCallback<ToggleKeepOn>(), GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(6.dp))
            WidgetButton(R.drawable.ic_face, if (wide) "Eyes" else null, s.faceMode, actionRunCallback<ToggleEyes>(), GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(6.dp))
            WidgetButton(R.drawable.ic_rotate, if (wide) when (s.rotation) { RotationMode.SYSTEM -> "System"; RotationMode.AUTO -> "Auto"; RotationMode.PORTRAIT -> "Portrait"; RotationMode.FACE -> "Face" } else null,
                s.rotation != RotationMode.SYSTEM, actionRunCallback<CycleRotation>(), GlanceModifier.defaultWeight())
        }
    }
    }
}

@Composable
private fun WidgetButton(icon: Int, label: String?, on: Boolean, action: androidx.glance.action.Action, modifier: GlanceModifier) {
    val c = GlanceTheme.colors
    val bg: ColorProvider = if (on) c.primary else c.secondaryContainer
    val fg: ColorProvider = if (on) c.onPrimary else c.onSecondaryContainer
    Box(modifier.height(44.dp).cornerRadius(22.dp).background(bg).clickable(action), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(ImageProvider(icon), label, GlanceModifier.size(20.dp), colorFilter = ColorFilter.tint(fg))
            if (label != null) {
                Spacer(GlanceModifier.width(4.dp))
                Text(label, maxLines = 1, style = TextStyle(color = fg, fontSize = 12.sp, fontWeight = FontWeight.Medium))
            }
        }
    }
}

private suspend fun afterChange(context: Context) {
    AwakeService.sync(context)
    Tiles.refreshAll(context)
    AwakeWidget.refresh(context)
}

class ToggleKeepOn : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        SettingsStore.init(context)
        SettingsStore.setKeepOn(!SettingsStore.value.keepOn)
        afterChange(context)
    }
}

class ToggleEyes : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        SettingsStore.init(context)
        SettingsStore.update { it.copy(faceMode = !it.faceMode) }
        afterChange(context)
    }
}

class CycleRotation : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        SettingsStore.init(context)
        SettingsStore.update { it.copy(rotation = RotationMode.entries[(it.rotation.ordinal + 1) % RotationMode.entries.size]) }
        afterChange(context)
    }
}
