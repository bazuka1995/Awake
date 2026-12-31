package dev.awake

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import com.sameerasw.island.sdk.HostInfo
import com.sameerasw.island.sdk.IslandHostHandle
import com.sameerasw.island.sdk.compose.ComposeIslandProviderService
import com.sameerasw.island.sdk.compose.islandSnapshot
import dev.awake.ui.AwakeTheme
import dev.awake.ui.IslandPage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Awake's connection to the Island, which binds this while it runs, once you allowed Awake there; the SDK refuses every
 * other app. It only passes on what [AwakeService] put in [Island]: with that stopped there are no pills.
 */
class IslandService : ComposeIslandProviderService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var publishing: Job? = null
    private val iconCache = HashMap<Pair<Int, Boolean>, Bitmap>()

    override fun onCreate() {
        super.onCreate()
        SettingsStore.init(this)
    }

    /** Again for each host that connects (the Island, and Essentials for its Live Updates), on a thread of its own. */
    override fun onAttached(host: IslandHostHandle, info: HostInfo) {
        scope.launch {
            publishing?.cancel()
            publishing = launch {
                combine(Island.shown, SettingsStore.flow) { shown, s -> Island.payload(shown, s) to s.islandChip }
                    .distinctUntilChanged()
                    .collect { (payload, dark) -> host.publish(payload, Island.icons(payload).associate { it.toString() to icon(it, dark) }) }
            }
        }
    }

    override fun onHostDetached() {
        super.onHostDetached()
        scope.launch { publishing?.cancel() }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun hasExpandedContent(itemKey: String) = Island.page(Island.shown.value, itemKey) != null

    /** The Island opens the app if a touch gets no answer within about a third of a second. This also keeps the page open. */
    override fun onSurfaceTouch(itemKey: String, event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) host?.keepAlive(itemKey)
        super.onSurfaceTouch(itemKey, event)
    }

    @Composable
    override fun ExpandedContent(itemKey: String) {
        val shown by Island.shown.collectAsState()
        val info = hostInfoState.value
        val density = LocalDensity.current
        val side = with(density) { (info?.expandedPaddingPx ?: 0).toDp() }.takeIf { it > 0.dp }?.coerceIn(8.dp, 32.dp) ?: 16.dp
        val page = Island.page(shown, itemKey) ?: return
        AwakeTheme(info?.darkTheme ?: true) {
            Column(
                Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                    .onSizeChanged { host?.resize(itemKey, it.height) }.islandSnapshot { host?.snapshot(itemKey, it) }
                    .padding(horizontal = side).padding(bottom = 12.dp),
            ) {
                Spacer(Modifier.height(with(density) { (info?.cameraClearancePx ?: 0).toDp() }.coerceAtLeast(12.dp))) // the camera
                IslandPage(page) { if (Island.press(this@IslandService, it)) host?.collapse(itemKey) }
            }
        }
    }

    /** White for the black Island, or black ([dark]) for its light chip background, which keeps a picture's own colours. */
    private fun icon(res: Int, dark: Boolean): Bitmap = iconCache.getOrPut(res to dark) {
        createBitmap(96, 96).also { bitmap ->
            ContextCompat.getDrawable(this, res)!!.mutate().run {
                setTint(if (dark) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                setBounds(0, 0, 96, 96)
                draw(Canvas(bitmap))
            }
        }
    }
}
