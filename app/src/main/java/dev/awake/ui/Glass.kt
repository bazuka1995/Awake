package dev.awake.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// The same bar as in Doorman, in the wallpaper's colours and with Awake's six tabs.

/** What the bar covers of the bottom of a page, above the system's own bar. */
val BarRoom = 104.dp

/** How far the lens sticks out of the bar. */
private val LensOut = 13.dp

/**
 * The tabs' pages side by side, and the bar floating over them. [shown]: the bar slides away while a page scrolls down.
 * [opacity]: of a see-through bar, or null for a solid one.
 * [canSwipe]: false on a page inside a tab, where a swipe mustn't go to the next tab.
 */
@Composable
fun GlassPages(pager: PagerState, shown: Boolean, canSwipe: Boolean, onTab: (Tab) -> Unit, opacity: Float? = null, page: @Composable (Tab) -> Unit) {
    val behind = rememberBehind()
    val paper = MaterialTheme.colorScheme.surfaceContainer
    val away by animateFloatAsState(if (shown) 0f else 1f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "bar")
    val there by remember(shown) { derivedStateOf { shown || away < 1f } }
    val room = BarRoom + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(Modifier.fillMaxSize()) {
        // A tap just beside the bar mustn't press what has faded away there. Swipes still work.
        val shield = Modifier.pointerInput(shown, room) {
            if (shown) awaitEachGesture {
                val d = awaitFirstDown(false, PointerEventPass.Initial)
                if (d.position.y > size.height - room.toPx() + 12.dp.toPx()) d.consume()
            }
        }
        HorizontalPager(pager, Modifier.fillMaxSize().then(shield).behindGlass(behind, paper, room, opacity != null && canSeeThrough) { 1 - away },
            beyondViewportPageCount = 1, userScrollEnabled = canSwipe) { page(Tab.entries[it]) }
        if (there) GlassBar(Tab.entries, pager, behind, paper, opacity, { onTab(Tab.entries[it]) },
            Modifier.align(Alignment.BottomCenter).offset { IntOffset(0, (away * (room + 24.dp).toPx()).roundToInt()) }
                .navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = LensOut + 6.dp), canSwipe)
    }
}

/**
 * A thick, clear piece of glass. In the middle it shows what's behind it as it is; towards the edge that bends inwards, with a little colour,
 * and the rim catches light from the top left. A soft shadow falls in the margin around it.
 */
private const val GLASS = """
uniform shader content;
uniform float2 size;
uniform float margin;
uniform float corner;
uniform float depth;
uniform float bend;
uniform float line;
uniform float shade;
layout(color) uniform half4 tint;
layout(color) uniform half4 rim;

float outside(float2 p, float2 h) {
    float2 q = abs(p) - h + corner;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - corner;
}

half4 main(float2 at) {
    float2 h = size * 0.5;
    float2 middle = h + margin;
    float2 p = at - middle;
    float d = outside(p, h);
    float s = max(outside(p - float2(0.0, margin * 0.2), h), 0.0);
    half4 shadow = half4(0.0, 0.0, 0.0, half(shade * exp(-5.0 * s * s / (margin * margin))));
    if (d > 1.0) return shadow;

    float2 q = abs(p) - h + corner;
    float2 n = max(q.x, q.y) > 0.0 ? normalize(max(q, 0.0)) * sign(p) : (q.x > q.y ? float2(sign(p.x), 0.0) : float2(0.0, sign(p.y)));
    float t = clamp(1.0 + d / depth, 0.0, 1.0);
    float push = bend * (1.0 - sqrt(1.0 - t * t));
    float2 from = at;
    half4 c = content.eval(from - n * push);
    c.r = content.eval(from - n * push * 0.94).r;
    c.b = content.eval(from - n * push * 1.06).b;
    c = half4(tint.rgb * tint.a, tint.a) + c * (1.0 - tint.a);

    float light = dot(n, float2(-0.5, -0.866));
    float shine = (0.22 + 0.78 * light * light) * (1.0 - smoothstep(0.0, line, abs(d + line * 0.7)));
    c = mix(c, half4(rim.rgb, 1.0), half(shine * rim.a));
    return mix(shadow, c, half(clamp(0.5 - d, 0.0, 1.0)));
}
"""

/** The pages, as something the glass can look through. */
private class Behind(val layer: GraphicsLayer) { var at by mutableStateOf(Offset.Zero) }

@Composable
private fun rememberBehind(): Behind { val layer = rememberGraphicsLayer(); return remember(layer) { Behind(layer) } }

/** Towards the end, over [room], the page fades into its [paper], so that text and the bar don't run into each other; as far as the bar is [there]. Only a little if one can [see] through the bar. */
private fun Modifier.behindGlass(b: Behind, paper: Color, room: Dp, see: Boolean, there: () -> Float) = onGloballyPositioned { b.at = it.positionInRoot() }
    .drawWithContent { b.layer.record { this@drawWithContent.drawContent() }; drawLayer(b.layer) }
    .background(paper)
    .drawWithContent {
        drawContent()
        val top = size.height - room.toPx()
        val fade = if (see) arrayOf(.3f to paper.copy(alpha = 0f), 1f to paper.copy(alpha = .7f)) else arrayOf(0f to paper.copy(alpha = 0f), .55f to paper.copy(alpha = .8f), 1f to paper)
        drawRect(Brush.verticalGradient(*fade, startY = top), Offset(0f, top), Size(size.width, room.toPx()), alpha = there().coerceIn(0f, 1f))
    }

/** Which page is shown, also halfway: 0.5 is between the first and the second. */
private val PagerState.place get() = currentPage + currentPageOffsetFraction

/** Whether the bar itself can be glass too: bending and frosting what's behind it needs Android 13. */
val canSeeThrough get() = Build.VERSION.SDK_INT >= 33

/** How different two colours are to the eye: 4.5 is enough for text. */
private fun contrast(a: Color, b: Color): Float { val (low, high) = listOf(a.luminance(), b.luminance()).sorted(); return (high + .05f) / (low + .05f) }

/** Without a layer of its own: as that begins it's still empty for a frame, and the picture would be gone from the lens. */
private fun Modifier.fade(to: () -> Float) = graphicsLayer { alpha = to(); compositingStrategy = CompositingStrategy.ModulateAlpha }

/**
 * The tabs on a bar, floating over the pages. A lens of clear glass, a bit larger than the bar, lies over the page that's open. It goes
 * along with a finger that swipes the pages, can be dragged itself, stretches as it moves and bounces a little as it lands.
 * The bar is solid, or frosted glass with this much of its own colour ([opacity], from 0 to 1) over the page.
 */
@Composable
private fun GlassBar(tabs: List<Tab>, pager: PagerState, behind: Behind, paper: Color, opacity: Float?, onTab: (Int) -> Unit, modifier: Modifier, canDrag: Boolean) {
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    // Always dark enough for white, whatever the wallpaper.
    val base = if (dark) colors.primaryContainer else colors.primary
    val top = lerp(base, Color.Black, .2f)
    val low = lerp(base, Color.Black, .55f)
    // Bending what's behind needs Android 13; before that the lens is only an outline.
    val glass = remember { if (!canSeeThrough) null else runCatching { Glass() }.onFailure { android.util.Log.w("Awake", "no glass", it) }.getOrNull() }
    val frost = remember { if (!canSeeThrough) null else runCatching { Glass() }.getOrNull() }
    val see = opacity?.takeIf { frost != null }
    // Over a light page a bar that's hardly there needs dark pictures.
    val under = if (see == null) top else lerp(paper, lerp(top, low, .5f), see)
    val deep = lerp(base, Color.Black, .8f)
    val ink = if (see != null && contrast(deep, under) > contrast(Color.White, under)) deep else Color.White
    val quiet = if (see == null) lerp(base, Color.White, .72f) else ink.copy(alpha = .8f)
    val colour = Brush.verticalGradient(listOf(top, low))
    val strip = rememberGraphicsLayer()
    val pane = rememberGraphicsLayer()
    val lens = rememberGraphicsLayer()
    var at by remember { mutableStateOf(Offset.Zero) }

    // The side that leads is quick and the other follows, so the lens gets longer the faster it goes. Under a finger both stay close to it; let go, they bounce.
    val quick = remember(pager) { Follower(pager.place) }
    val slow = remember(pager) { Follower(pager.place) }
    var dragged by remember { mutableStateOf(false) }
    val swiped by pager.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(pager) {
        val scale = coroutineContext[MotionDurationScale]
        while (true) {
            snapshotFlow { pager.place }.first { !quick.isAt(it) || !slow.isAt(it) }
            var last = withFrameNanos { it }
            var from = quick.value; var goal = pager.targetPage
            while (!quick.isAt(pager.place) || !slow.isAt(pager.place)) withFrameNanos { t ->
                val still = scale?.scaleFactor == 0f // may change while the app is open
                val seconds = ((t - last) / 1e9f).coerceAtMost(.05f); last = t
                val held = dragged || swiped
                if (held || goal != pager.targetPage) { from = quick.value; goal = pager.targetPage }
                val bounce = bounce(abs(goal - from))
                quick.follow(pager.place, seconds, still, if (held) .72f else bounce, if (held) 38f else 16f)
                slow.follow(pager.place, seconds, still, if (held) .78f else bounce, if (held) 20f else 13f)
            }
        }
    }
    val place by remember(quick, slow) { derivedStateOf { (quick.value + slow.value) / 2 } }
    var wide by remember { mutableIntStateOf(0) }
    val drag = rememberDraggableState { by -> pager.dispatchRawDelta(by * pager.layoutInfo.pageSize * tabs.size / wide.coerceAtLeast(1)) }

    Box(
        modifier.widthIn(max = 112.dp * tabs.size).fillMaxWidth()
            .onGloballyPositioned { at = it.positionInRoot(); wide = it.size.width }
            .drawWithContent {
                val bar = size
                strip.record { this@drawWithContent.drawContent() }
                val page: DrawScope.() -> Unit = { translate(behind.at.x - at.x, behind.at.y - at.y) { drawLayer(behind.layer) } }
                if (see != null) glass(frost, pane, Offset.Zero, size, bar(dark)) { page(); tint(top, low, see, bar, all = true) }
                drawLayer(strip)

                val step = size.width / tabs.size
                val stretch = min(abs(quick.value - slow.value), 1f)
                val out = LensOut.toPx() * (1 - .35f * stretch)
                val long = (1 + abs(quick.value - slow.value)) * step + 18.dp.toPx()
                val start = min(quick.value, slow.value) * step - 9.dp.toPx()
                val left = if (rtl) size.width - start - long else start
                glass(glass, lens, Offset(left, -out), Size(long, size.height + 2 * out), lens(dark)) {
                    page()
                    if (see != null) {
                        // Clearer than the bar, but what's written on the page mustn't run through the tab's name.
                        drawRoundRect(paper, size = bar, cornerRadius = CornerRadius(bar.height / 2), alpha = .6f)
                        tint(top, low, see, bar, all = false)
                    }
                    drawLayer(strip)
                }
            }
            .then(if (see == null) Modifier.background(colour, CircleShape) else Modifier)
            .draggable(drag, Orientation.Horizontal, enabled = canDrag, reverseDirection = rtl, onDragStarted = { dragged = true }, onDragStopped = { speed ->
                dragged = false
                // The page the lens would glide to.
                val to = (pager.place + (speed / 2500f).coerceIn(-.5f, .5f)).roundToInt().coerceIn(tabs.indices)
                scope.launch { pager.animateScrollToPage(to) }
            })
            .selectableGroup(),
    ) {
        Row(Modifier.fillMaxWidth()) {
            tabs.forEachIndexed { i, t ->
                val touch = remember { MutableInteractionSource() }
                val focused by touch.collectIsFocusedAsState()
                Column(
                    // The name goes on the tab itself: Android skips a text that can't be seen, and TalkBack would only say "tab".
                    Modifier.weight(1f).semantics { text = AnnotatedString(t.label) }
                        .drawBehind { if (focused) drawRoundRect(ink, Offset(6.dp.toPx(), 6.dp.toPx()), Size(size.width - 12.dp.toPx(), size.height - 12.dp.toPx()), CornerRadius(size.height), Stroke(2.dp.toPx())) }
                        .heightIn(min = 60.dp)
                        .selectable(pager.targetPage == i, touch, null, role = Role.Tab) { onTab(i) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    // Bouncing around its place, the lens leaves the name as it is.
                    fun near() = ((.82f - abs(place - i)) / .64f).coerceIn(0f, 1f)
                    // The name shows under the open one; the others are only their picture, in the middle.
                    var name by remember { mutableIntStateOf(0) }
                    Box(Modifier.graphicsLayer { translationY = (1 - near()) * name / 2f }) {
                        Icon(t.icon, null, Modifier.fade { 1 - near() }, quiet)
                        Icon(t.icon, null, Modifier.fade(::near), ink)
                    }
                    // The longest name only just fits in the clear middle of the lens, so they don't grow with large text; the page's title says the same and does.
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(1f, density.fontScale))) {
                        Text(t.label, Modifier.clearAndSetSemantics {}.onSizeChanged { name = it.height }.fade(::near), ink, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Goes after something that keeps moving, like a weight on a spring. An `Animatable` would lose a frame each time its goal moves, so it would stand still for as long as a finger doesn't. */
internal class Follower(at: Float) {
    var value by mutableFloatStateOf(at); private set
    private var speed = 0f
    fun isAt(to: Float) = value == to && speed == 0f
    fun follow(to: Float, seconds: Float, still: Boolean, damping: Float, stiffness: Float) {
        var at = value
        val steps = ceil(seconds / .004f).toInt()
        repeat(steps) { val dt = seconds / steps; speed += (stiffness * stiffness * (to - at) - 2 * damping * stiffness * speed) * dt; at += speed * dt }
        if (still || abs(to - at) < .0005f && abs(speed) < .01f) { at = to; speed = 0f }
        value = at
    }
}

/** The damping that lets a spring shoot past its goal by a sixth of the way, [far] tabs, and never by more than a quarter of a tab. */
internal fun bounce(far: Float): Float { val past = ln(min(.17f, .25f / far.coerceAtLeast(.01f))); return -past / sqrt((PI * PI).toFloat() + past * past) }

/** What a piece of glass is like: how round, how thick its edge, how far that bends, how frosted, and its colours. */
private class Kind(val corner: Dp, val depth: Dp, val bend: Dp, val blur: Dp, val shade: Float, val tint: Float, val rim: Float)

private fun lens(dark: Boolean) = Kind(30.dp, 12.dp, 20.dp, 0.dp, if (dark) .3f else .11f, if (dark) .07f else .1f, if (dark) .75f else 1f)
private fun bar(dark: Boolean) = Kind(60.dp, 10.dp, 14.dp, 5.dp, if (dark) .3f else .11f, .06f, if (dark) .35f else .6f)

/** Lays the bar's own colour over the page behind it. [bar]: how large it is, as in a layer of glass `size` is that of the glass. */
private fun DrawScope.tint(top: Color, low: Color, see: Float, bar: Size, all: Boolean) {
    val colour = Brush.verticalGradient(listOf(top, low), 0f, bar.height)
    val more = if (all) bar.height else 0f // past the edge, for what's bent and blurred there
    drawRoundRect(colour, Offset(-more, -more), Size(bar.width + 2 * more, bar.height + 2 * more), CornerRadius(if (all) 0f else bar.height / 2), alpha = see)
}

/** Draws the glass of [size] at [at], over whatever [behind] draws, which is asked in the same coordinates. */
private fun DrawScope.glass(glass: Glass?, layer: GraphicsLayer, at: Offset, size: Size, kind: Kind, behind: DrawScope.() -> Unit) {
    val corner = kind.corner.toPx().coerceAtMost(size.minDimension / 2)
    val line = 1.3.dp.toPx()
    if (glass == null || Build.VERSION.SDK_INT < 33 || !drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
        // Without the graphics chip there's nothing to bend with: only its outline.
        drawRoundRect(Color.White.copy(alpha = .14f), at, size, CornerRadius(corner))
        drawRoundRect(Color.White.copy(alpha = .6f), at, size, CornerRadius(corner), Stroke(line))
        return
    }
    val margin = 18.dp.toPx()
    val from = IntOffset((at.x - margin).roundToInt(), (at.y - margin).roundToInt())
    layer.record(size = IntSize((size.width + 2 * margin).roundToInt(), (size.height + 2 * margin).roundToInt())) {
        translate(-from.x.toFloat(), -from.y.toFloat()) { behind() }
    }
    with(glass) { bend(layer, size, margin, corner, line, kind) }
    layer.topLeft = from
    drawLayer(layer)
}

/** Bends what's in a layer. Apart, as older Android doesn't have these classes. */
@RequiresApi(33)
private class Glass {
    private val shader = RuntimeShader(GLASS)

    fun DrawScope.bend(layer: GraphicsLayer, size: Size, margin: Float, corner: Float, line: Float, kind: Kind) {
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("margin", margin)
        shader.setFloatUniform("corner", corner)
        shader.setFloatUniform("depth", kind.depth.toPx())
        shader.setFloatUniform("bend", kind.bend.toPx())
        shader.setFloatUniform("line", line)
        shader.setFloatUniform("shade", kind.shade)
        shader.setColorUniform("tint", Color.White.copy(alpha = kind.tint).toArgb())
        shader.setColorUniform("rim", Color.White.copy(alpha = kind.rim).toArgb())
        val bent = RenderEffect.createRuntimeShaderEffect(shader, "content")
        val blur = kind.blur.toPx()
        layer.renderEffect = (if (blur > 0) RenderEffect.createChainEffect(bent, RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)) else bent).asComposeRenderEffect()
    }
}
