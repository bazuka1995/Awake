package dev.awake

import androidx.core.net.toUri
import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as SysSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import kotlinx.coroutines.launch
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.awake.ui.*

class MainActivity : ComponentActivity() {
    companion object {
        /** Awake is on screen: the service runs sensors that only feed what the tabs show. */
        @Volatile var visible = false

        /** Extra on the launch intent: a permission to ask for as the app opens (from a tile or the widget). */
        const val EXTRA_ASK = "ask"
        /** Ask for the camera, then switch Eye presence on. */
        const val ASK_EYES = "eyes"
    }

    /** What a tile or the widget asked for when it opened the app; handled once by the UI. */
    private var ask by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) takeAsk(intent)
        setContent { AwakeTheme { AwakeUi() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeAsk(intent)
    }

    private fun takeAsk(i: Intent?) {
        i?.getStringExtra(EXTRA_ASK)?.let { ask = it; i.removeExtra(EXTRA_ASK) }
    }

    override fun onResume() {
        super.onResume()
        visible = true
        // The app is in front: the service may now (re)start, with camera access if needed.
        AwakeService.sync(this)
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    @Composable
    private fun AwakeUi() {
        val settings by SettingsStore.flow.collectAsStateWithLifecycle()
        val status by StatusStore.flow.collectAsStateWithLifecycle()
        // Swipe left and right between tabs; the pill follows, and tapping the pill scrolls there.
        val pager = rememberPagerState { Tab.entries.size }
        // The pill highlights the page mostly on screen; the "show the pill again" reset waits until a swipe settles.
        val tab = Tab.entries[pager.currentPage]
        val scope = rememberCoroutineScope()

        // The page open inside the Settings tab (null: its overview). Back, or tapping Settings again, returns to it.
        var settingsPage by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
        BackHandler(tab == Tab.App && settingsPage != null) { settingsPage = null }

        // Re-check permissions whenever we come back from a system settings page.
        var resumes by remember { mutableIntStateOf(0) }
        LifecycleResumeEffect(Unit) { resumes++; onPauseOrDispose { } }

        // Start the service when something needs it (once running, it follows the settings itself and stops on its own).
        LaunchedEffect(settings.needsService) { AwakeService.sync(this@MainActivity) }

        var afterCamera by remember { mutableStateOf<(() -> Unit)?>(null) }
        var cameraAskedAt by remember { mutableLongStateOf(0L) }
        val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) afterCamera?.invoke()
            else if (android.os.SystemClock.elapsedRealtime() - cameraAskedAt < 400 &&
                !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
            ) {
                // Refused for good earlier, so Android answered without showing anything: open the app's settings.
                runCatching {
                    startActivity(Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
                }
            }
            afterCamera = null
            resumes++
        }
        var notifAskedAt by remember { mutableLongStateOf(0L) }
        val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            // The Allow button, after a refusal for good: Android answers at once without asking, so open the settings.
            if (!ok && android.os.SystemClock.elapsedRealtime() - notifAskedAt < 400 && Build.VERSION.SDK_INT >= 33 &&
                !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            ) openNotificationSettings()
            resumes++
        }

        val perms = remember(resumes) {
            Perms(
                overlay = SysSettings.canDrawOverlays(this@MainActivity),
                camera = has(Manifest.permission.CAMERA),
                // Also false when they're switched off in Android's settings (any version), not only when not allowed.
                notifications = androidx.core.app.NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled(),
                batteryUnrestricted = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
                writeSettings = SysSettings.System.canWrite(this@MainActivity),
                usageAccess = ForegroundApp(this@MainActivity).permitted,
                askOverlay = {
                    startActivity(Intent(SysSettings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName".toUri()))
                },
                askCamera = { then ->
                    if (has(Manifest.permission.CAMERA)) then()
                    else {
                        afterCamera = then
                        cameraAskedAt = android.os.SystemClock.elapsedRealtime()
                        cameraLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                askNotifications = {
                    if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) {
                        notifAskedAt = android.os.SystemClock.elapsedRealtime()
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else openNotificationSettings() // allowed, but switched off in Android's settings
                },
                askBattery = { requestBatteryExemption() },
                openNotificationSettings = { openNotificationSettings() },
                askUsageAccess = {
                    startActivity(Intent(SysSettings.ACTION_USAGE_ACCESS_SETTINGS, "package:$packageName".toUri()))
                },
                askWriteSettings = {
                    startActivity(Intent(SysSettings.ACTION_MANAGE_WRITE_SETTINGS, "package:$packageName".toUri()))
                },
            )
        }

        // The widget's Eyes button opens the app to ask for the camera only while it's missing, and nothing else redraws
        // it when that changes (allowed in App info, say): redraw it with what's true now.
        LaunchedEffect(perms.camera) { AwakeWidget.refresh(this@MainActivity) }

        // A tile or the widget opened the app to ask for a permission: show the tab and ask.
        LaunchedEffect(ask) {
            if (ask == ASK_EYES) {
                ask = null
                pager.scrollToPage(Tab.Eyes.ordinal)
                // Only to ask for the camera (all Awake's own senders send it then): with the camera already allowed,
                // another app opening Awake this way mustn't switch Eye presence on.
                if (!has(Manifest.permission.CAMERA)) perms.askCamera { SettingsStore.update { it.copy(faceMode = true) } }
            }
        }

        // Ask for notifications once, the first time anything is switched on.
        LaunchedEffect(settings.needsService) {
            if (settings.needsService && !perms.notifications && Build.VERSION.SDK_INT >= 33) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val snackbar = remember { SnackbarHostState() }
        LaunchedEffect(Unit) {
            // Only the last one can be undone: a new one replaces what's showing.
            for (o in Undo.offers) {
                snackbar.currentSnackbarData?.dismiss()
                launch { if (snackbar.showSnackbar(o.text, "Undo", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) o.undo() }
            }
        }

        // The floating pill hides while you scroll down, and comes back when you scroll up,
        // reach the bottom of the page, or change tab.
        val pillShown = remember { mutableStateOf(true) }
        LaunchedEffect(pager.settledPage) { pillShown.value = true }
        val pillScroll = remember {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    // Only when the page really moved, so pushing past the bottom doesn't hide it again.
                    if (consumed.y < -2f) pillShown.value = false
                    else if (consumed.y > 2f) pillShown.value = true
                    return Offset.Zero
                }
            }
        }

        Box(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer).nestedScroll(pillScroll)
        ) {
            // A Box doesn't set the text colour like a Surface does: without this, titles are black in dark mode too.
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalPerms provides perms) {
            val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
            // On a page inside Settings a swipe goes back to its overview, not to the next tab.
            HorizontalPager(state = pager, beyondViewportPageCount = 1,
                userScrollEnabled = tab != Tab.App || settingsPage == null) { page ->
                CompositionLocalProvider(LocalPillShown provides pillShown) {
                    when (Tab.entries[page]) {
                        Tab.Eyes -> EyesScreen(settings, status, perms)
                        Tab.Hand -> HandScreen(settings, status)
                        Tab.Rotate -> RotateScreen(settings, status, perms)
                        Tab.Apps -> AppsScreen(settings, status, perms)
                        Tab.Schedules -> SchedulesScreen(settings, status, perms)
                        Tab.App -> AppSettingsScreen(settings, status, perms, settingsPage) { settingsPage = it }
                    }
                }
            }
            val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
            AnimatedVisibility(
                visible = pillShown.value,
                enter = slideInVertically(spatial) { it * 2 } + fadeIn(effects),
                exit = slideOutVertically(spatial) { it * 2 } + fadeOut(effects),
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
            ) {
                PillBar(selected = tab, onSelect = {
                    if (it == Tab.App && tab == Tab.App) settingsPage = null
                    scope.launch { pager.animateScrollToPage(it.ordinal) }
                })
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 88.dp).widthIn(max = 600.dp))
            }
        }
    }

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun openNotificationSettings() {
        runCatching {
            startActivity(Intent(SysSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(SysSettings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        runCatching {
            startActivity(Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri()))
        }.onFailure { startActivity(Intent(SysSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}

/** The floating pill at the bottom; the selected section grows to show its name. */
@Composable
private fun PillBar(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    HorizontalFloatingToolbar(
        expanded = true,
        modifier = modifier,
        colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Tab.entries.forEach { t -> PillItem(t, t == selected) { onSelect(t) } }
        }
    }
}

@Composable
private fun PillItem(tab: Tab, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(
        if (selected) colors.primary else colors.primaryContainer.copy(alpha = 0f),
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "pill",
    )
    val content by animateColorAsState(
        if (selected) colors.onPrimary else colors.onPrimaryContainer,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "pill content",
    )
    val spatial = tween<IntSize>(durationMillis = 250, easing = FastOutSlowInEasing)
    Surface(
        selected = selected, onClick = onClick, shape = CircleShape,
        color = container, contentColor = content,
        modifier = Modifier.height(48.dp).semantics { role = Role.Tab },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
            Icon(tab.icon, contentDescription = if (selected) null else tab.label, modifier = Modifier.size(24.dp))
            AnimatedVisibility(
                visible = selected,
                enter = expandHorizontally(spatial) + fadeIn(),
                exit = shrinkHorizontally(spatial) + fadeOut(),
            ) {
                // Six tabs only just fit, so the label doesn't grow with large text; the page's title says the same and does.
                val density = androidx.compose.ui.platform.LocalDensity.current
                CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(density.density, minOf(1f, density.fontScale))) {
                    Text(tab.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}
