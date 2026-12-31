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
import androidx.compose.foundation.pager.rememberPagerState
import kotlinx.coroutines.launch
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
        // Swipe left and right between tabs; the lens on the bar follows, and tapping the bar scrolls there.
        val pager = rememberPagerState { Tab.entries.size }
        // The page mostly on screen; the "show the bar again" reset waits until a swipe settles.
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

        // The bar hides while you scroll down, and comes back when you scroll up,
        // reach the bottom of the page, or change tab.
        val barShown = remember { mutableStateOf(true) }
        LaunchedEffect(pager.settledPage) { barShown.value = true }
        val barScroll = remember {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    // Only when the page really moved, so pushing past the bottom doesn't hide it again.
                    if (consumed.y < -2f) barShown.value = false
                    else if (consumed.y > 2f) barShown.value = true
                    return Offset.Zero
                }
            }
        }

        Box(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer).nestedScroll(barScroll)
        ) {
            // A Box doesn't set the text colour like a Surface does: without this, titles are black in dark mode too.
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalPerms provides perms) {
            // On a page inside Settings a swipe goes back to its overview, not to the next tab.
            // One that can be seen through needn't get out of the way.
            val opacity = (settings.barOpacity / 100f).takeIf { settings.glassBar && canSeeThrough }
            GlassPages(pager, barShown.value || opacity != null, canSwipe = tab != Tab.App || settingsPage == null, onTab = {
                if (it == Tab.App && tab == Tab.App) settingsPage = null
                scope.launch { pager.animateScrollToPage(it.ordinal) }
            }, opacity) { page ->
                CompositionLocalProvider(LocalBarShown provides barShown) {
                    when (page) {
                        Tab.Eyes -> EyesScreen(settings, status, perms)
                        Tab.Hand -> HandScreen(settings, status)
                        Tab.Rotate -> RotateScreen(settings, status, perms)
                        Tab.Apps -> AppsScreen(settings, status, perms)
                        Tab.Schedules -> SchedulesScreen(settings, status, perms)
                        Tab.App -> AppSettingsScreen(settings, status, perms, settingsPage) { settingsPage = it }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = BarRoom).widthIn(max = 600.dp))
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
