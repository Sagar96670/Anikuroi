package com.example.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas as NativeCanvas
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.rememberLottieComposition
import com.example.R
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min
import kotlin.math.roundToInt

private const val INTRO_MS = 2700L
private const val STARTUP_LIMIT_MS = 10_000L

/** Activity-scoped: warm resumes and configuration changes do not replay a finished intro. */
class CineVaultIntroState : ViewModel() {
    internal var dismissed by mutableStateOf(ProcessIntroGate.alreadyPlayed)
    internal var shownAt = 0L
    internal var animationStartedAt = 0L

    init {
        // The intro belongs to the first cold launch of this process. If the
        // activity is recreated later (cast return, PiP restore, task relaunch),
        // the app opens straight into its content instead of replaying.
        if (!ProcessIntroGate.alreadyPlayed) ProcessIntroGate.alreadyPlayed = true
    }
}

/**
 * Process-lifetime gate. Survives activity recreation, so the intro plays once per
 * cold start and never on warm resume or on a new activity instance in the same
 * process. Reset only when the process itself dies, which is exactly cold launch.
 */
internal object ProcessIntroGate {
    var alreadyPlayed = false
}

/** Put the existing app root in content. It is composed immediately, behind the overlay.
 * appReady must represent startup readiness, not completion of every network/poster request.
 */
@Composable
fun CineVaultStartupIntro(
    appReady: Boolean,
    modifier: Modifier = Modifier,
    introState: CineVaultIntroState = viewModel(),
    content: @Composable () -> Unit,
) {
    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().then(
            if (!introState.dismissed) Modifier.clearAndSetSemantics {} else Modifier
        )) { content() }
        if (!introState.dismissed) {
            IntroOverlay(appReady, introState)
        }
    }
}

@Composable
private fun IntroOverlay(appReady: Boolean, state: CineVaultIntroState) {
    val context = LocalContext.current
    val motionEnabled = remember(context) { animationsEnabled(context) } && com.example.ui.theme.Appearance.animationsEnabled
    val result = rememberLottieComposition(LottieCompositionSpec.RawRes(R.raw.cinevault_intro_center))
    val composition by result
    val icons = remember(context) {
        // A broken optional background must never prevent access to the application.
        runCatching { FloatingIcons.read(context) }.getOrNull()
    }
    val elapsed = remember { mutableLongStateOf(0L) }
    val logoScale = remember { Animatable(0.72f) }
    val logoAlpha = remember { Animatable(0f) }
    // Remove the old dark circular matte from the supplied raster mark at runtime.
    // Flood-fill only background pixels connected to the image edges, preserving
    // dark details inside the logo (such as its eyes).

    LaunchedEffect(Unit) {
        logoAlpha.animateTo(1f, tween(durationMillis = 420, easing = FastOutSlowInEasing))
        logoScale.animateTo(1.08f, tween(durationMillis = 760, easing = FastOutSlowInEasing))
        logoScale.animateTo(1f, tween(durationMillis = 360, easing = FastOutSlowInEasing))
    }

    LaunchedEffect(state) {
        if (state.shownAt == 0L) state.shownAt = SystemClock.elapsedRealtime()
        delay((STARTUP_LIMIT_MS - (SystemClock.elapsedRealtime() - state.shownAt)).coerceAtLeast(0L))
        state.dismissed = true // reveal the app's own loading/error/retry UI
    }
    LaunchedEffect(result.isFailure) {
        if (result.isFailure) state.dismissed = true
    }
    LaunchedEffect(composition, appReady, motionEnabled) {
        if (composition == null) return@LaunchedEffect
        if (state.animationStartedAt == 0L) state.animationStartedAt = SystemClock.elapsedRealtime()
        if (!motionEnabled) {
            elapsed.longValue = INTRO_MS
            if (appReady) state.dismissed = true
            return@LaunchedEffect
        }
        while (!state.dismissed) {
            withFrameNanos {
                elapsed.longValue = (SystemClock.elapsedRealtime() - state.animationStartedAt).coerceAtLeast(0L)
            }
            if (appReady && elapsed.longValue >= INTRO_MS) {
                state.dismissed = true
                break
            }
        }
    }

    Box(
        Modifier.fillMaxSize()
            .background(Color(0xFF050505))
            .clearAndSetSemantics { contentDescription = "AniKuroi loading" }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
    ) {
        BoxWithConstraints(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.Center,
        ) {
            val centerSize = minOf(maxWidth, maxHeight) * 0.6325f
            val logoBitmap = remember(context) { loadLogoWithoutBackground(context) }
            androidx.compose.foundation.Image(
                bitmap = logoBitmap.asImageBitmap(),
                contentDescription = "AniKuroi",
                modifier = Modifier
                    .size(centerSize * 1.08f)
                    .graphicsLayer {
                        scaleX = logoScale.value
                        scaleY = logoScale.value
                        alpha = logoAlpha.value
                    },
                contentScale = androidx.compose.ui.layout.ContentScale.Fit
            )
            if (icons != null) {
                Canvas(Modifier.fillMaxSize()) {
                    // Read the clock in draw, so floating motion does not recompose the app.
                    val time = elapsed.longValue
                    drawIntoCanvas { canvas ->
                        icons.draw(canvas.nativeCanvas, size.width, size.height, time, motionEnabled)
                    }
                }
            }
        }
    }
}

/**
 * Makes the legacy black/charcoal matte transparent without erasing dark artwork
 * enclosed by the logo. Only low-chroma dark pixels connected to the bitmap edge
 * are treated as background.
 */
private fun loadLogoWithoutBackground(context: Context): Bitmap {
    val source = BitmapFactory.decodeResource(context.resources, R.drawable.anikuroi_logo)
        ?: error("AniKuroi logo resource could not be decoded")
    val bitmap = source.copy(Bitmap.Config.ARGB_8888, true)
    if (source !== bitmap) source.recycle()

    val width = bitmap.width
    val height = bitmap.height
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    val visited = BooleanArray(pixels.size)
    val queue = IntArray(pixels.size)
    var head = 0
    var tail = 0

    fun enqueue(index: Int) {
        if (index < 0 || index >= pixels.size || visited[index]) return
        val color = pixels[index]
        val red = android.graphics.Color.red(color)
        val green = android.graphics.Color.green(color)
        val blue = android.graphics.Color.blue(color)
        val darkest = minOf(red, green, blue)
        val brightest = maxOf(red, green, blue)
        if (brightest > 112 || brightest - darkest > 58) return
        visited[index] = true
        queue[tail++] = index
    }

    for (x in 0 until width) {
        enqueue(x)
        enqueue((height - 1) * width + x)
    }
    for (y in 0 until height) {
        enqueue(y * width)
        enqueue(y * width + width - 1)
    }

    while (head < tail) {
        val index = queue[head++]
        pixels[index] = android.graphics.Color.TRANSPARENT
        val x = index % width
        if (x > 0) enqueue(index - 1)
        if (x < width - 1) enqueue(index + 1)
        if (index >= width) enqueue(index - width)
        if (index < pixels.size - width) enqueue(index + width)
    }

    bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
    return bitmap
}

private fun animationsEnabled(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled()
    else Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f

private data class Point(val x: Float, val y: Float)
private data class Motion(val dx: Float, val dy: Float, val rotation: Float)
private data class FloatingIcon(
    val paths: List<Path>,
    val portrait: Point, val square: Point, val landscape: Point,
    val rotation: Float, val size: Float, val stroke: Float,
    val opacity: Float, val fadeFrames: Float, val samples: List<Motion>,
)

/** Native vector overlay reproduces the exact V10 path, anchors, and 12 s seamless motion data. */
private class FloatingIcons(private val icons: List<FloatingIcon>) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun draw(canvas: NativeCanvas, width: Float, height: Float, elapsedMs: Long, animate: Boolean) {
        if (width <= 0f || height <= 0f) return
        val ratio = width / height
        val unit = min(width, height) / 704f
        val frame = if (animate) elapsedMs * 0.06 else 0.0
        val loopFrame = (frame % 720.0).toFloat()
        val index = (loopFrame / 6f).toInt().coerceIn(0, 119)
        val fraction = (loopFrame - index * 6f) / 6f
        for (icon in icons) {
            val anchor = if (ratio <= 1f) {
                mix(icon.portrait, icon.square, ((ratio - 9f / 16f) / (1f - 9f / 16f)).coerceIn(0f, 1f))
            } else {
                mix(icon.square, icon.landscape, ((ratio - 1f) / (16f / 9f - 1f)).coerceIn(0f, 1f))
            }
            val a = icon.samples[index]
            val b = icon.samples[index + 1]
            val x = anchor.x * width + lerp(a.dx, b.dx, fraction) * unit
            val y = anchor.y * height + lerp(a.dy, b.dy, fraction) * unit
            val rotation = icon.rotation + lerp(a.rotation, b.rotation, fraction)
            val scale = icon.size * unit
            val fade = if (animate) (frame / icon.fadeFrames).coerceIn(0.0, 1.0).toFloat() else 1f
            paint.alpha = (255f * icon.opacity * fade).roundToInt().coerceIn(0, 255)
            paint.strokeWidth = icon.stroke
            val saved = canvas.save()
            canvas.translate(x, y)
            canvas.rotate(rotation)
            canvas.scale(scale, scale)
            icon.paths.forEach { canvas.drawPath(it, paint) }
            canvas.restoreToCount(saved)
        }
    }

    companion object {
        fun read(context: Context): FloatingIcons {
            val json = context.resources.openRawResource(R.raw.cinevault_floating_icons)
                .bufferedReader().use { JSONObject(it.readText()) }
            val array = json.getJSONArray("icons")
            val icons = List(array.length()) { index ->
                val obj = array.getJSONObject(index)
                val anchors = obj.getJSONObject("anchors")
                val paths = obj.getJSONArray("paths")
                val samples = obj.getJSONArray("keyframes")
                require(samples.length() == 121)
                FloatingIcon(
                    paths = List(paths.length()) { pathIndex ->
                        val points = paths.getJSONArray(pathIndex)
                        Path().apply {
                            val first = points.getJSONArray(0).point()
                            moveTo(first.x, first.y)
                            for (i in 1 until points.length()) {
                                val p = points.getJSONArray(i).point()
                                lineTo(p.x, p.y)
                            }
                            if (points.length() > 2 && points.getJSONArray(points.length() - 1).point() == first) close()
                        }
                    },
                    portrait = anchors.getJSONArray("portrait").point(),
                    square = anchors.getJSONArray("square").point(),
                    landscape = anchors.getJSONArray("landscape").point(),
                    rotation = obj.getDouble("rotation").toFloat(),
                    size = obj.getDouble("size").toFloat(),
                    stroke = obj.getDouble("strokeWidth").toFloat(),
                    opacity = obj.getDouble("opacity").toFloat() / 100f,
                    fadeFrames = obj.getDouble("fadeFrames").toFloat().coerceAtLeast(1f),
                    samples = List(samples.length()) { i ->
                        val sample = samples.getJSONArray(i)
                        Motion(sample.getDouble(1).toFloat(), sample.getDouble(2).toFloat(), sample.getDouble(3).toFloat())
                    },
                )
            }
            return FloatingIcons(icons)
        }
    }
}

private fun JSONArray.point() = Point(getDouble(0).toFloat(), getDouble(1).toFloat())
private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
private fun mix(a: Point, b: Point, t: Float) = Point(lerp(a.x, b.x, t), lerp(a.y, b.y, t))
