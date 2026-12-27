package dev.awake.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/*
 * Settings in grouped cards, the way the Essentials app lays them out: rows of one group touch
 * with small corners between them and large rounded corners at the top and bottom of the group.
 */

private val Outer = 24.dp
private val Inner = 6.dp

/** Space between cards and groups down the page. */
val GroupGap = 12.dp
/** Corner radius of the big cards at the top of each page (status, Right now). */
val HeroCorner = 28.dp

fun groupShape(index: Int, count: Int) = RoundedCornerShape(
    topStart = if (index == 0) Outer else Inner,
    topEnd = if (index == 0) Outer else Inner,
    bottomStart = if (index == count - 1) Outer else Inner,
    bottomEnd = if (index == count - 1) Outer else Inner,
)

/** A titled group; each child gets its own rounded card, spaced 2 dp apart. */
@Composable
fun SettingsGroup(title: String?, rows: List<@Composable () -> Unit>, visible: Boolean = true) = Reveal(visible) {
    // Every group starts the same distance below whatever is above it; a title sits in that gap.
    // Grows and shrinks smoothly when rows appear or go (a switch that shows or hides the settings under it).
    Column(Modifier.padding(horizontal = 16.dp).padding(top = GroupGap).animateContentSize()) {
        if (title != null) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp).semantics { heading() },
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            rows.forEachIndexed { i, row ->
                Surface(
                    shape = groupShape(i, rows.size),
                    color = MaterialTheme.colorScheme.surfaceBright,
                    modifier = Modifier.fillMaxWidth().animateContentSize(),
                ) { row() }
            }
        }
    }
}

@Composable
private fun RowIcon(icon: ImageVector?) {
    if (icon == null) return
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(40.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(22.dp))
        }
    }
}

/** What every row shares: icon, title, summary (with an optional "Learn more"), and something at the end. */
@Composable
private fun RowBody(title: String, summary: String?, icon: ImageVector?, more: String? = null, enabled: Boolean = true,
                    trailing: (@Composable () -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        RowIcon(icon)
        Column(Modifier.weight(1f)) {
            // The summary stays readable while the row can't be used: it says why.
            Text(title, style = MaterialTheme.typography.titleMedium,
                color = LocalContentColor.current.copy(alpha = if (enabled) 1f else 0.5f))
            if (summary != null) {
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LearnMore(title, more)
        }
        trailing?.invoke()
    }
}

/** The longer explanation, a tap away, so the page itself stays quick to read. */
@Composable
fun LearnMore(about: String, text: String?) {
    if (text == null) return
    var open by rememberSaveable(about) { mutableStateOf(false) }
    Reveal(open) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp))
    }
    Text(if (open) "Show less" else "Learn more", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button) { open = !open }
            .semantics { contentDescription = (if (open) "Show less about " else "Learn more about ") + about }
            .padding(vertical = 8.dp))
}

@Composable
fun SwitchRow(
    title: String,
    summary: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    more: String? = null,
) {
    Surface(
        checked = checked,
        onCheckedChange = onChange,
        enabled = enabled,
        color = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier.fillMaxWidth().semantics { role = Role.Switch },
    ) {
        RowBody(title, summary, icon, more, enabled) { Switch(checked = checked, onCheckedChange = null, enabled = enabled) }
    }
}

@Composable
fun ActionRow(title: String, summary: String?, icon: ImageVector? = null, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, color = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier.fillMaxWidth().semantics { role = Role.Button }) { RowBody(title, summary, icon, trailing = trailing) }
}

/** A row that opens a panel under it. */
@Composable
fun ExpandRow(title: String, summary: String?, icon: ImageVector?, open: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, color = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier.fillMaxWidth().semantics { role = Role.Button; stateDescription = if (open) "Expanded" else "Collapsed" }) {
        RowBody(title, summary, icon) { ExpandArrow(open) }
    }
}

/** Something to read, not to tap. */
@Composable
fun InfoRow(title: String, summary: String, icon: ImageVector? = null) = RowBody(title, summary, icon)

/** What the slider in a [ControlRow] sets and its value in words, for TalkBack. */
private val LocalControl = compositionLocalOf<Pair<String, String>?> { null }

/** A row with a title, current value and a slider (or any control) underneath. */
@Composable
fun ControlRow(title: String, value: String, summary: String? = null, icon: ImageVector? = null, more: String? = null, control: @Composable () -> Unit) {
    Column {
        RowBody(title, summary, icon, more) {
            Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
            CompositionLocalProvider(LocalControl provides (title to value)) { control() }
        }
    }
}

/** Dots for a handful of steps; more than that is just noise. */
@Composable
private fun sliderColors(steps: Int): SliderColors {
    val none = androidx.compose.ui.graphics.Color.Transparent
    return if (steps <= 10) SliderDefaults.colors() else SliderDefaults.colors(activeTickColor = none, inactiveTickColor = none)
}

/** A slider that says its name and value to TalkBack: [named], or those of the [ControlRow] it's in. */
@Composable
fun NamedSlider(value: Float, onValueChange: (Float) -> Unit, valueRange: ClosedFloatingPointRange<Float>, steps: Int,
                named: Pair<String, String>? = LocalControl.current, onValueChangeFinished: () -> Unit) {
    Slider(value = value, onValueChange = onValueChange, valueRange = valueRange, steps = steps, onValueChangeFinished = onValueChangeFinished,
        colors = sliderColors(steps),
        modifier = Modifier.semantics { if (named != null) { contentDescription = named.first; stateDescription = named.second } })
}

@Composable
fun NamedRangeSlider(value: ClosedFloatingPointRange<Float>, onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
                     valueRange: ClosedFloatingPointRange<Float>, steps: Int, onValueChangeFinished: () -> Unit) {
    val named = LocalControl.current
    RangeSlider(value = value, onValueChange = onValueChange, valueRange = valueRange, steps = steps, onValueChangeFinished = onValueChangeFinished,
        colors = sliderColors(steps), modifier = Modifier.semantics { if (named != null) contentDescription = named.first })
}

/**
 * Connected toggle buttons (Material 3 Expressive button group) for picking one of a few options.
 * Goes onto more lines when the words don't fit (large text, long names), rather than cutting them off.
 */
@Composable
fun <T> ChoiceGroup(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val gap = ButtonGroupDefaults.ConnectedSpaceBetween
        val perRow = remember(options, maxWidth, density, style) {
            val widest = with(density) { options.maxOf { measurer.measure(it.second, style, maxLines = 1).size.width }.toDp() } + 12.dp
            val fit = ((maxWidth + gap) / (widest + gap)).toInt().coerceIn(1, options.size)
            // Evenly over the lines: 3 and 2 rather than 4 and 1.
            val lines = (options.size + fit - 1) / fit
            (options.size + lines - 1) / lines
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            options.chunked(perRow).forEach { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    line.forEachIndexed { i, (value, label) ->
                        ToggleButton(
                            checked = value == selected,
                            onCheckedChange = { onSelect(value) },
                            enabled = enabled,
                            shapes = when (i) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                line.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            },
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            modifier = Modifier.weight(1f).semantics { role = Role.RadioButton; this.selected = value == selected },
                        ) {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Something a switch elsewhere shows or hides (a whole group, a note, a list): it slides open and closed like the
 * panels and rows do, rather than popping in and out.
 */
@Composable
fun Reveal(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(visible, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) { content() }
}

/** A highlighted line of text, e.g. a missing permission, with a button that does something about it. */
@Composable
fun NoteCard(text: String, modifier: Modifier = Modifier, visible: Boolean = text.isNotEmpty(), button: String = "Allow", action: (() -> Unit)? = null) {
    Reveal(visible) {
        Surface(
            color = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            shape = RoundedCornerShape(24.dp),
            modifier = modifier.padding(horizontal = 16.dp).padding(top = GroupGap).fillMaxWidth().clip(RoundedCornerShape(24.dp)),
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                if (action != null) Button(onClick = action, colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.onTertiaryContainer, contentColor = MaterialTheme.colorScheme.tertiaryContainer)) { Text(button) }
            }
        }
    }
}

/** Asks before something that can't be taken back. */
@Composable
fun Confirm(title: String, text: String, button: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton({ onDismiss(); onConfirm() }) { Text(button) } },
    dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
)

/** "Deleted X" at the bottom of the screen for a few seconds, with Undo. Shown by the activity, so it outlives the sheet it came from. */
object Undo {
    class Offer(val text: String, val undo: () -> Unit)
    val offers = kotlinx.coroutines.channels.Channel<Offer>(kotlinx.coroutines.channels.Channel.CONFLATED)
    fun offer(text: String, undo: () -> Unit) { offers.trySend(Offer(text, undo)) }
}
