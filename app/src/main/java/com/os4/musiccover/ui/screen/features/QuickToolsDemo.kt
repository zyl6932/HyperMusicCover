package com.os4.musiccover.ui.screen.features

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.os4.musiccover.R
import com.os4.musiccover.ui.util.isInDarkTheme
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lock screen bottom-left quick menu demonstration drawn in the same SkeuoKit wireframe style
 * as [IslandDemo], [CoverDemo], and [TransitDemo].
 *
 * Two pages:
 * 1. Drag out from the bottom-left hollow ring to open the arc, slide onto the flashlight slot,
 *    and release to activate it (keeping the anchor lit).
 * 2. Tap the lit anchor to turn the flashlight off, drag out the arc again, slide away from any
 *    slot, and release to watch it auto-dismiss.
 */
private val PICTURE_H = 236.dp
private const val PICTURE_FILL = 0.9f
private val PICTURE_AIR = PICTURE_H * (1f - PICTURE_FILL) / 2f

@Composable
fun QuickToolsDemo(modifier: Modifier = Modifier) {
    DemoPager(DEMO_PAGES, modifier, pictureAir = PICTURE_AIR) { page, playing, done ->
        DemoPage(page, playing, done)
    }
}

private val DEMO_PAGES = listOf(
    DemoText(R.string.demo_quicktools_drag_title),
    DemoText(R.string.demo_quicktools_cancel_title),
)

@Composable
private fun DemoPage(
    page: Int,
    playing: Boolean,
    onDone: () -> Unit,
) {
    val pal = skeuoPalette(isInDarkTheme())
    val measurer = rememberTextMeasurer()
    val clockSp = with(LocalDensity.current) { CLOCK_UNITS.toSp() }
    val scene = remember(page) { QtScene() }
    LaunchedEffect(playing) {
        scene.reset(page)
        if (!playing) return@LaunchedEffect
        when (page) {
            0 -> scene.playDragSelect()
            else -> scene.playCancelAndPersist()
        }
        onDone()
    }
    Canvas(Modifier.fillMaxWidth().height(PICTURE_H).clipToBounds()) {
        drawQtScene(scene, pal, measurer, clockSp)
    }
}

private const val PW = PHONE_W
private const val PH = PHONE_H
private const val RY = 196f
private const val DISC_D = 13f
private const val ANCHOR_X = 12.5f
private const val RIGHT_X = 87.5f
private const val ARC_RADIUS = 44f
private const val ICON_SCALE = 0.85f
private const val CLOCK_UNITS = 15f

private val SLOT_ANGLES = floatArrayOf(0f, 30f, 60f, 90f)
private val ARC_SPRING = spring<Float>(dampingRatio = 0.77f, stiffness = 328f)
private val PRESS_SPRING = spring<Float>(dampingRatio = 0.72f, stiffness = 500f)
private val BACK_EASE = CubicBezierEasing(0.2f, 0f, 0.2f, 1f)

private fun slotCenter(index: Int): Offset {
    val rad = SLOT_ANGLES[index].toDouble() * PI / 180.0
    return Offset(
        x = ANCHOR_X + (ARC_RADIUS * sin(rad)).toFloat(),
        y = RY - (ARC_RADIUS * cos(rad)).toFloat(),
    )
}

private class QtScene {
    val cam = DemoCamera()
    val finger = Finger()
    val burst = Burst(seed = 42, count = 18)

    val open = Animatable(0f)
    val anchorPress = Animatable(1f)
    val hit = Animatable(0f)
    val torchLit = Animatable(0f)
    val activeSlot = Animatable(-1f)

    suspend fun reset(page: Int) {
        cam.reset()
        finger.reset()
        burst.t.snapTo(1f)
        open.snapTo(0f)
        anchorPress.snapTo(1f)
        hit.snapTo(0f)
        activeSlot.snapTo(-1f)
        torchLit.snapTo(if (page == 0) 0f else 1f)
    }

    suspend fun playDragSelect() {
        delay(320)
        // Keep phone centered horizontally to match IslandDemo / TransitDemo.
        cam.focus(PW / 2f, 168f, 1.9f, ms = 650)
        delay(180)
        finger.arrive(ANCHOR_X, RY, fromDx = 24f, fromDy = -16f, ms = 480)
        finger.press(ms = 140)
        anchorPress.animateTo(1.24f, PRESS_SPRING)
        delay(120)

        // Drag out toward slot 0 (flashlight at straight up).
        val target = slotCenter(0)
        coroutineScope {
            launch { anchorPress.animateTo(1f, PRESS_SPRING) }
            launch { open.animateTo(1f, ARC_SPRING) }
            launch { finger.slide(target.x, target.y, ms = 540) }
            launch {
                delay(320)
                activeSlot.snapTo(0f)
                hit.animateTo(1f, tween(180, easing = BACK_EASE))
            }
        }
        delay(260)

        // Release on slot 0 -> burst feedback, collapse back, keep anchor lit.
        coroutineScope {
            launch { finger.lift() }
            launch { burst.fire(ms = 750) }
            launch { torchLit.animateTo(1f, tween(180)) }
            launch { open.animateTo(0f, ARC_SPRING) }
            launch {
                delay(180)
                hit.animateTo(0f, tween(180))
                activeSlot.snapTo(-1f)
            }
        }
        delay(420)
        cam.wide(700)
        delay(680)
    }

    suspend fun playCancelAndPersist() {
        delay(320)
        cam.focus(PW / 2f, 168f, 1.9f, ms = 650)
        delay(160)

        // Tap lit flashlight anchor to turn it off back to the hollow ring.
        finger.arrive(ANCHOR_X, RY, fromDx = 22f, fromDy = -18f, ms = 440)
        finger.press(ms = 120)
        anchorPress.animateTo(1.22f, PRESS_SPRING)
        delay(100)
        coroutineScope {
            launch { anchorPress.animateTo(1f, PRESS_SPRING) }
            launch { torchLit.animateTo(0f, tween(180)) }
            launch { finger.lift() }
        }
        delay(360)

        // Drag out the arc, move to blank space outside any slot, and lift -> auto-dismiss.
        finger.arrive(ANCHOR_X, RY, fromDx = 18f, fromDy = -14f, ms = 420)
        finger.press(ms = 120)
        coroutineScope {
            launch { open.animateTo(1f, ARC_SPRING) }
            launch { finger.slide(46f, 146f, ms = 520) }
        }
        delay(260)
        coroutineScope {
            launch { finger.lift() }
            launch { open.animateTo(0f, ARC_SPRING) }
        }
        delay(420)
        cam.wide(700)
        delay(680)
    }
}

private fun DrawScope.drawQtScene(
    s: QtScene,
    pal: SkeuoPalette,
    measurer: TextMeasurer,
    clockSp: TextUnit,
) {
    val (scale, origin) = s.cam.view(size.width, size.height, PICTURE_FILL)
    val screenPath = Path().apply {
        addRoundRect(RoundRect(0f, 0f, PW, PH, CornerRadius(PHONE_CORNER)))
    }
    val openP = s.open.value.coerceIn(0f, 1.15f)
    val bgProgress = openP.coerceIn(0f, 1f)
    val bgScale = 1f - 0.1f * bgProgress
    val torchP = s.torchLit.value.coerceIn(0f, 1f)

    withTransform({
        translate(origin.x, origin.y)
        scale(scale, scale, Offset.Zero)
    }) {
        drawPhoneScreen(pal)
        clipPath(screenPath) {
            // Lock screen content zooms gently inward together while the arc is open.
            withTransform({
                scale(bgScale, bgScale, Offset(PW / 2f, PH / 2f))
            }) {
                // Wireframe clock.
                val clockLayout = measurer.measure(
                    text = "10:09",
                    style = TextStyle(fontSize = clockSp, fontWeight = FontWeight.Light),
                )
                drawText(
                    textLayoutResult = clockLayout,
                    color = pal.line.copy(alpha = 0.72f * (1f - 0.35f * bgProgress)),
                    topLeft = Offset(PW / 2f - clockLayout.size.width / 2f, 28f),
                )
                // Wireframe notification line.
                drawRoundRect(
                    color = pal.pill.copy(alpha = 1f - 0.25f * bgProgress),
                    topLeft = Offset(14f, 64f),
                    size = Size(PW - 28f, 18f),
                    cornerRadius = CornerRadius(5f),
                )
                // Bottom island pill & right shortcut disc.
                drawRoundRect(
                    color = pal.pill.copy(alpha = 1f - 0.3f * bgProgress),
                    topLeft = Offset(23f, RY - DISC_D / 2f),
                    size = Size(54f, DISC_D),
                    cornerRadius = CornerRadius(DISC_D / 2f),
                )
                drawCircle(
                    color = pal.pillOn.copy(alpha = 1f - 0.3f * bgProgress),
                    radius = DISC_D / 2f,
                    center = Offset(RIGHT_X, RY),
                )
            }

            // Soft backdrop scrim while expanded.
            if (bgProgress > 0.01f) {
                val scrimColor = if (pal.dark) Color.Black else Color.White
                drawRect(
                    color = scrimColor.copy(alpha = (if (pal.dark) 0.28f else 0.18f) * bgProgress),
                    size = Size(PW, PH),
                )
            }

            // Resting bottom-left anchor circle.
            val anchorFade = (1f - bgProgress).coerceIn(0f, 1f)
            val anchorScale = s.anchorPress.value
            if (anchorFade > 0.02f) {
                val r = (DISC_D / 2f) * anchorScale
                val anchorBg = lerpColor(pal.pillOn, pal.accent, torchP)
                val anchorFg = lerpColor(pal.line, Color.White, torchP)
                drawCircle(
                    color = anchorBg.copy(alpha = anchorBg.alpha * anchorFade),
                    radius = r,
                    center = Offset(ANCHOR_X, RY),
                )
                drawCircle(
                    color = pal.frame.copy(alpha = 0.38f * anchorFade),
                    radius = r,
                    center = Offset(ANCHOR_X, RY),
                    style = Stroke(width = 0.65f),
                )
                if (torchP > 0.45f) {
                    drawTorchGlyph(
                        center = Offset(ANCHOR_X, RY),
                        size = r * 1.1f * ICON_SCALE,
                        color = anchorFg.copy(alpha = anchorFade),
                    )
                } else {
                    drawCircle(
                        color = anchorFg.copy(alpha = 0.85f * anchorFade),
                        radius = r * 0.46f,
                        center = Offset(ANCHOR_X, RY),
                        style = Stroke(width = 1.05f * anchorScale),
                    )
                }
            }

            // Expanded 4-slot arc menu.
            if (openP > 0.01f) {
                val slotAlpha = bgProgress
                for (i in 0 until 4) {
                    val target = slotCenter(i)
                    val cx = ANCHOR_X + (target.x - ANCHOR_X) * openP
                    val cy = RY + (target.y - RY) * openP
                    val isSlotLit = i == 0 && torchP > 0.5f
                    val isHit = i == 0 && s.hit.value > 0.02f
                    val hitT = if (i == 0) s.hit.value.coerceIn(0f, 1f) else 0f
                    val dragBoost = 1f + 0.36f * hitT
                    val baseScale = if (i == 0) 1f else 0.5f + 0.5f * bgProgress
                    val radius = (DISC_D / 2f) * baseScale * dragBoost
                    val fill = when {
                        isSlotLit -> pal.accent
                        isHit -> lerpColor(pal.pillOn, pal.accent, hitT)
                        else -> pal.pillOn
                    }
                    val fg = when {
                        isSlotLit -> Color.White
                        isHit -> lerpColor(pal.line, Color.White, hitT)
                        else -> pal.line
                    }
                    drawCircle(
                        color = fill.copy(alpha = fill.alpha * slotAlpha),
                        radius = radius,
                        center = Offset(cx, cy),
                    )
                    drawCircle(
                        color = pal.frame.copy(alpha = 0.4f * slotAlpha),
                        radius = radius,
                        center = Offset(cx, cy),
                        style = Stroke(width = 0.6f),
                    )
                    drawSlotGlyph(
                        index = i,
                        center = Offset(cx, cy),
                        size = radius * 1.15f * ICON_SCALE,
                        color = fg.copy(alpha = 0.88f * slotAlpha),
                    )
                }
            }

            // Subtle burst when flashlight activates.
            val topTarget = slotCenter(0)
            s.burst.draw(this, topTarget.x, topTarget.y, reachX = 14f, reachY = 12f, dot = 1.2f)
        }
        drawPhoneFrame(pal)
    }

    drawFinger(s.finger, pal) { fx, fy -> Offset(origin.x + fx * scale, origin.y + fy * scale) }
}

private fun DrawScope.drawSlotGlyph(index: Int, center: Offset, size: Float, color: Color) {
    when (index) {
        0 -> drawTorchGlyph(center, size, color)
        1 -> {
            // Simple hourglass silhouette.
            val hw = size * 0.28f
            val hh = size * 0.34f
            val path = Path().apply {
                moveTo(center.x - hw, center.y - hh)
                lineTo(center.x + hw, center.y - hh)
                lineTo(center.x - hw, center.y + hh)
                lineTo(center.x + hw, center.y + hh)
                close()
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = size * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
        2 -> {
            // Simple calculator rounded box.
            val w = size * 0.60f
            val h = size * 0.68f
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - w / 2f, center.y - h / 2f),
                size = Size(w, h),
                cornerRadius = CornerRadius(size * 0.14f),
                style = Stroke(width = size * 0.11f),
            )
            drawLine(
                color = color,
                start = Offset(center.x - w * 0.24f, center.y - h * 0.14f),
                end = Offset(center.x + w * 0.24f, center.y - h * 0.14f),
                strokeWidth = size * 0.10f,
                cap = StrokeCap.Round,
            )
        }
        else -> {
            // 4-corner scan viewfinder + bar.
            val r = size * 0.32f
            val seg = size * 0.18f
            val sw = size * 0.10f
            drawLine(color, Offset(center.x - r, center.y - r), Offset(center.x - r + seg, center.y - r), sw, StrokeCap.Round)
            drawLine(color, Offset(center.x - r, center.y - r), Offset(center.x - r, center.y - r + seg), sw, StrokeCap.Round)
            drawLine(color, Offset(center.x + r, center.y - r), Offset(center.x + r - seg, center.y - r), sw, StrokeCap.Round)
            drawLine(color, Offset(center.x + r, center.y - r), Offset(center.x + r, center.y - r + seg), sw, StrokeCap.Round)
            drawLine(color, Offset(center.x - r, center.y + r), Offset(center.x - r + seg, center.y + r), sw, StrokeCap.Round)
            drawLine(color, Offset(center.x - r, center.y + r), Offset(center.x - r, center.y + r - seg), sw, StrokeCap.Round)
            drawLine(color, Offset(center.x + r, center.y + r), Offset(center.x + r - seg, center.y + r), sw, StrokeCap.Round)
            drawLine(color, Offset(center.x + r, center.y + r), Offset(center.x + r, center.y + r - seg), sw, StrokeCap.Round)
            drawLine(color, Offset(center.x - r * 0.72f, center.y), Offset(center.x + r * 0.72f, center.y), sw, StrokeCap.Round)
        }
    }
}

private fun DrawScope.drawTorchGlyph(center: Offset, size: Float, color: Color) {
    val headW = size * 0.44f
    val bodyW = size * 0.22f
    val top = center.y - size * 0.36f
    val neck = center.y - size * 0.08f
    val bottom = center.y + size * 0.36f
    val path = Path().apply {
        moveTo(center.x - headW / 2f, top)
        lineTo(center.x + headW / 2f, top)
        lineTo(center.x + bodyW / 2f, neck)
        lineTo(center.x + bodyW / 2f, bottom)
        lineTo(center.x - bodyW / 2f, bottom)
        lineTo(center.x - bodyW / 2f, neck)
        close()
    }
    drawPath(path = path, color = color)
}
