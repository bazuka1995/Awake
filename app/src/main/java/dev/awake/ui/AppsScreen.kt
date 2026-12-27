package dev.awake.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import dev.awake.AppRule
import dev.awake.BuiltInPresets
import dev.awake.Preset
import dev.awake.RotationMode
import dev.awake.Settings
import dev.awake.StatusNote
import dev.awake.SettingsStore
import dev.awake.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class AppInfo(val pkg: String, val label: String)

private fun launcherApps(context: Context): List<AppInfo> {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val found = if (android.os.Build.VERSION.SDK_INT >= 33) pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        else @Suppress("DEPRECATION") pm.queryIntentActivities(intent, 0)
    return found
        .map { AppInfo(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
        .filter { it.pkg != context.packageName }
        .distinctBy { it.pkg }
        .sortedBy { it.label.lowercase() }
}

// The screen redraws every second while it's open: remember what each app is called (and whether it's installed) for a
// minute instead of asking the system each time.
private val appInfoCache = HashMap<String, Pair<Long, String?>>()

private fun appLabel(context: Context, pkg: String): String? {
    val now = android.os.SystemClock.elapsedRealtime()
    appInfoCache[pkg]?.let { (at, label) -> if (now - at < 60_000) return label }
    val label = runCatching {
        val pm = context.packageManager
        val info = if (android.os.Build.VERSION.SDK_INT >= 33) pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(info).toString()
    }.getOrNull()
    appInfoCache[pkg] = now to label
    return label
}

private fun isInstalled(context: Context, pkg: String) = appLabel(context, pkg) != null

private fun labelOf(context: Context, pkg: String) = appLabel(context, pkg) ?: pkg

/** Icons drawn so far, so scrolling the app list back doesn't load them again. */
private val iconCache = android.util.LruCache<String, ImageBitmap>(120)

@Composable
private fun AppIcon(pkg: String, size: Int = 40) {
    val context = LocalContext.current
    // Loaded off the main thread: drawing a few hundred icons there made the app list stutter as it opened.
    var looked by remember(pkg) { mutableStateOf(false) }
    val icon by produceState(iconCache.get(pkg), pkg) {
        value = iconCache.get(pkg) ?: withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getApplicationIcon(pkg).toBitmap(128, 128).asImageBitmap() }.getOrNull()
        }?.also { iconCache.put(pkg, it) }
        looked = true
    }
    val m = Modifier.size(size.dp)
    when {
        icon != null -> Image(icon!!, null, m.clip(RoundedCornerShape((size / 3).dp)))
        looked -> Icon(Icons.Rounded.Android, null, m)
        else -> Spacer(m)
    }
}

private fun ruleSummary(r: AppRule) = listOfNotNull(
    r.rotation?.label ?: "Default rotation",
    "keep on".takeIf { r.keepOn },
).joinToString(" · ")

/** How many of a preset's icons (28 wide, 6 apart, seven at most) go in [width], leaving 32 for "+7" if some don't. */
internal fun iconsThatFit(width: Float, count: Int): Int {
    val all = minOf(count, 7)
    if (count == all && all * 34 - 6 <= width) return all
    return ((width - 32) / 34).toInt().coerceIn(1, all)
}

@Composable
fun AppsScreen(s: Settings, status: Status, perms: Perms) = Page("Apps", status, liveLinesFor(Tab.Apps, s, status)) {
    val context = LocalContext.current
    var editingApp by remember { mutableStateOf<String?>(null) }
    var editingPreset by remember { mutableStateOf<String?>(null) }
    // A new preset is only kept once something in it is chosen.
    var draft by remember { mutableStateOf<Preset?>(null) }
    var pickingSingle by remember { mutableStateOf(false) }

    // Changing a rule to Follow face needs the camera (other edits to a Face rule don't ask again).
    fun save(rule: AppRule, was: AppRule? = null, then: () -> Unit) {
        if (rule.rotation == RotationMode.FACE && was?.rotation != RotationMode.FACE) perms.askCamera(then) else then()
    }

    // Unless the status card above already says so (it shows one note at a time, so only when it's this one).
    NoteCard("App rules need \"Usage access\" to know which app is open.",
        visible = s.appRulesOn && !perms.usageAccess && status.note != StatusNote.USAGE, action = perms.askUsageAccess)
    SettingsGroup(null, listOf {
        SwitchRow("App rules", "While one of these apps is open, its rule wins. Leaving the app puts things back.",
            s.appRulesOn, { v -> SettingsStore.update { it.copy(appRulesOn = v) } }, Icons.Rounded.Apps)
    })

    // ----- Presets -----
    SettingsGroup("Presets", visible = s.appRulesOn, rows = buildList {
        s.presets.forEach { p ->
            add {
                Surface(onClick = { editingPreset = p.id }, color = Color.Transparent) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleMedium)
                            Text("${ruleSummary(p.rule)} · ${p.apps.size} ${if (p.apps.size == 1) "app" else "apps"}", style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(8.dp))
                            // As many as fit beside "Open now" and the arrow, with room for how many more there are.
                            BoxWithConstraints {
                                val fits = iconsThatFit(maxWidth.value, p.apps.size)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    p.apps.take(fits).forEach { AppIcon(it, 28) }
                                    if (p.apps.size > fits) Text("+${p.apps.size - fits}", style = MaterialTheme.typography.labelLarge, maxLines = 1,
                                        modifier = Modifier.align(Alignment.CenterVertically))
                                }
                            }
                        }
                        if (status.foregroundApp in p.apps && status.foregroundApp !in s.appRules) {
                            Text("Open now", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        Icon(Icons.Rounded.ChevronRight, null)
                    }
                }
            }
        }
        BuiltInPresets.filter { b -> s.presets.none { it.id == b.id } }.forEach { b ->
            val installed = b.apps.filter { isInstalled(context, it) }.toSet()
            if (installed.isNotEmpty()) add {
                ActionRow(
                    "Add \"${b.name}\" preset",
                    "${ruleSummary(b.rule)}: " + installed.joinToString(", ") { labelOf(context, it) },
                    if (b.id == "video") Icons.Rounded.Movie else Icons.Rounded.PhotoLibrary,
                ) {
                    save(b.rule) { SettingsStore.setPreset(b.copy(apps = installed)) }
                }
            }
        }
        add {
            ActionRow("New preset", "Your own group of apps with one shared rule", Icons.Rounded.CreateNewFolder) {
                draft = Preset("custom-" + System.currentTimeMillis(), "My apps", AppRule(RotationMode.AUTO), emptySet())
                editingPreset = draft?.id
            }
        }
    })

    // ----- Single apps -----
    val rules = s.appRules.entries.sortedBy { labelOf(context, it.key).lowercase() }
    SettingsGroup("Single apps", visible = s.appRulesOn, rows = buildList {
        rules.forEach { (pkg, rule) ->
            add {
                Surface(onClick = { editingApp = pkg }, color = Color.Transparent) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        AppIcon(pkg)
                        Column(Modifier.weight(1f)) {
                            Text(labelOf(context, pkg), style = MaterialTheme.typography.titleMedium)
                            val overrides = s.presets.firstOrNull { pkg in it.apps }?.name
                            Text(ruleSummary(rule) + (overrides?.let { " · overrides $it" } ?: ""),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (status.foregroundApp == pkg) {
                            Text("Open now", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        Icon(Icons.Rounded.ChevronRight, null)
                    }
                }
            }
        }
        add { ActionRow("Add an app", "A rule for one app; it overrides any preset the app is in", Icons.Rounded.Add) { pickingSingle = true } }
    })
    Text(
        "Video apps keep the screen on by themselves while playing, so the Video preset doesn't: a paused video can still sleep.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp),
    )

    editingApp?.let { pkg ->
        val rule = s.appRules[pkg] ?: AppRule()
        AlertDialog(
            onDismissRequest = { editingApp = null },
            icon = { AppIcon(pkg, 48) },
            title = { Text(labelOf(context, pkg)) },
            text = { RuleEditor(rule) { r -> save(r, s.appRules[pkg]) { SettingsStore.setRule(pkg, r) } } },
            confirmButton = { TextButton(onClick = { editingApp = null }) { Text("Done") } },
            dismissButton = {
                TextButton(onClick = {
                    editingApp = null
                    SettingsStore.setRule(pkg, null)
                    Undo.offer("Removed the rule for ${labelOf(context, pkg)}") { SettingsStore.setRule(pkg, rule) }
                }) { Text("Remove rule") }
            },
        )
    }
    editingPreset?.let { id ->
        val kept = s.presets.firstOrNull { it.id == id }
        val p = kept ?: draft?.takeIf { it.id == id }
        if (p == null) editingPreset = null
        else PresetSheet(p, s, onSave = { np -> save(np.rule, p.rule) { SettingsStore.setPreset(np) } },
            onDelete = if (kept == null) null else {
                {
                    val at = s.presets.indexOf(kept)
                    editingPreset = null; draft = null
                    SettingsStore.removePreset(id)
                    // Back in its old place: an app in two presets follows the first.
                    Undo.offer("Deleted ${kept.name}") {
                        SettingsStore.update { st -> if (st.presets.any { it.id == id }) st
                            else st.copy(presets = st.presets.toMutableList().apply { add(at.coerceIn(0, size), kept) }) }
                    }
                }
            }, onDismiss = { editingPreset = null; draft = null })
    }
    if (pickingSingle) {
        AppPicker(
            exclude = s.appRules.keys,
            multi = false,
            onDone = { picked ->
                pickingSingle = false
                picked.firstOrNull()?.let { pkg ->
                    // Start from the preset's rule if the app is in one, so it's a tweak rather than a reset.
                    SettingsStore.setRule(pkg, s.ruleFor(pkg) ?: AppRule(RotationMode.AUTO))
                    editingApp = pkg
                }
            },
            onDismiss = { pickingSingle = false },
        )
    }
}

/** Rotation choice and keep-on switch, shared by single-app rules and presets. */
@Composable
private fun RuleEditor(rule: AppRule, onChange: (AppRule) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Rotation", style = MaterialTheme.typography.titleSmall)
        // The notification's Rotate button can also set a rule to System: shown then, so something is picked.
        val options = listOfNotNull<Pair<RotationMode?, String>>(
            null to "Default", (RotationMode.SYSTEM to "System").takeIf { rule.rotation == RotationMode.SYSTEM },
            RotationMode.AUTO to "Auto", RotationMode.PORTRAIT to "Portrait", RotationMode.FACE to "Follow face",
        )
        ChoiceGroup(options, rule.rotation, { onChange(rule.copy(rotation = it)) })
        Text(
            when (rule.rotation) {
                null -> "Uses the rotation from the Rotate tab."
                RotationMode.SYSTEM -> "Leaves rotation alone."
                RotationMode.AUTO -> "Turns the screen with the phone."
                RotationMode.PORTRAIT -> "Always portrait."
                RotationMode.FACE -> "Rotates when you turn the phone, but stays the right way up for your eyes lying on your side."
            },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .toggleable(rule.keepOn, role = Role.Switch) { onChange(rule.copy(keepOn = it)) }.padding(vertical = 8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Keep screen on", style = MaterialTheme.typography.titleSmall)
                Text("Whenever the app is open", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = rule.keepOn, onCheckedChange = null)
        }
    }
}

@Composable
private fun PresetSheet(p: Preset, s: Settings, onSave: (Preset) -> Unit, onDelete: (() -> Unit)?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var name by remember(p.id) { mutableStateOf(p.name) }
    var adding by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = { if (name.isNotBlank() && name != p.name) onSave(p.copy(name = name)); onDismiss() }) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = name, onValueChange = { name = it }, label = { Text("Preset name") }, singleLine = true,
                shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
            )
            RuleEditor(p.rule) { r -> onSave(p.copy(name = name.ifBlank { p.name }, rule = r)) }
            HorizontalDivider()
            Text("Apps (${p.apps.size})", style = MaterialTheme.typography.titleSmall)
            p.apps.sortedBy { labelOf(context, it).lowercase() }.forEach { pkg ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    AppIcon(pkg, 36)
                    Column(Modifier.weight(1f)) {
                        Text(labelOf(context, pkg), style = MaterialTheme.typography.bodyLarge)
                        // One rule per app: its own, else the first preset it's in.
                        val other = if (pkg in s.appRules) "its own rule" else s.presets.firstOrNull { pkg in it.apps }?.takeIf { it.id != p.id }?.name
                        if (other != null) Text("Uses $other instead", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                    IconButton(onClick = { onSave(p.copy(apps = p.apps - pkg)) }) { Icon(Icons.Rounded.Close, "Remove " + labelOf(context, pkg)) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { adding = true }) {
                    Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(8.dp)); Text("Add apps")
                }
                if (onDelete != null) TextButton(onClick = onDelete) { Text("Delete preset") }
            }
        }
    }
    if (adding) {
        AppPicker(
            exclude = p.apps, multi = true,
            onDone = { picked -> onSave(p.copy(apps = p.apps + picked)); adding = false },
            onDismiss = { adding = false },
        )
    }
}

@Composable
private fun AppPicker(exclude: Set<String>, multi: Boolean, onDone: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    // Asking the system for every app takes a moment: do it off the main thread, with a spinner meanwhile.
    val all by produceState<List<AppInfo>?>(null) { value = withContext(Dispatchers.IO) { launcherApps(context) } }
    var query by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    // A full page rather than a bottom sheet: the search stays at the top and the list ends above the keyboard.
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // The dialog has its own window: give it status and nav bar icons that read on this background.
        val dark = androidx.compose.foundation.isSystemInDarkTheme()
        val view = androidx.compose.ui.platform.LocalView.current
        SideEffect {
            (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { w ->
                androidx.core.view.WindowCompat.getInsetsController(w, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close") }
                    Text(if (multi) "Choose apps" else "Choose an app", style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f).padding(start = 4.dp))
                    if (multi) Button(onClick = { onDone(chosen) }, enabled = chosen.isNotEmpty(),
                        modifier = Modifier.padding(end = 12.dp)) { Text("Add ${chosen.size}") }
                }
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    placeholder = { Text("Search apps") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Clear, "Clear") } },
                    singleLine = true, shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
                val apps = all
                if (apps == null) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { LoadingIndicator() }
                    return@Column
                }
                val shown = apps.filter { it.pkg !in exclude && (query.isBlank() || it.label.contains(query, ignoreCase = true)) }
                LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(top = 8.dp, bottom = 8.dp)) {
                    items(shown, key = { it.pkg }) { app ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            // Choosing several: a checkbox row, so TalkBack says whether each app is chosen.
                            modifier = Modifier.fillMaxWidth().then(
                                if (multi) Modifier.toggleable(app.pkg in chosen, role = Role.Checkbox) { on ->
                                    chosen = if (on) chosen + app.pkg else chosen - app.pkg
                                } else Modifier.clickable { onDone(setOf(app.pkg)) }
                            ).padding(horizontal = 24.dp, vertical = 10.dp),
                        ) {
                            AppIcon(app.pkg)
                            Text(app.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            if (multi) Checkbox(checked = app.pkg in chosen, onCheckedChange = null)
                        }
                    }
                    if (shown.isEmpty()) item {
                        Text("No apps match \"$query\"", color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp))
                    }
                }
            }
        }
    }
}
