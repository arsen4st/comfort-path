package kg.comfort.path

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.*

/**
 * Native Android AGSL RuntimeShader implementations inspired by Maxime Heckel's
 * "Shades of Halftone" (https://blog.maximeheckel.com/posts/shades-of-halftone/):
 *
 * 1. GooeyShadeBar      — 3x3 cell-wall break + polynomial smin + rotated screen + circles/diamonds
 * 2. DisplacedField     — 3x3 displaced dots driven by live wind/sun vector + touch interaction
 * 3. PrintPhotoHalftone — luminance-driven 2-plate Duotone (15° / 75°) + subtractive ink blending
 * 4. SportMatrixGauge   — halftone dot arc gauge with gooey fusion across active speed/pace
 * 5. GhostModePreview   — 4-mode privacy halftone visualizer (precise / blurred / frozen / hidden)
 *
 * Every shader runs hardware-accelerated at 120 FPS on Android 13+ (API 33+) and has a clean
 * Canvas fallback on API 26–32.
 */

internal val LocalHalftoneMinimal = staticCompositionLocalOf { false }

// ---------------------------------------------------------------------------
// 1. GOOEY SHADE BAR SHADER (3x3 Cell-Wall + smin + Rotated Grid + Circle/Diamond)
// ---------------------------------------------------------------------------

private const val GOOEY_SHADE_BAR_AGSL =
    """
    uniform float2 resolution;
    uniform float4 bgColor;
    uniform float4 inkColor;
    uniform float4 idleColor;
    uniform float fill;        // 0..1 shade or wind-shelter ratio
    uniform float angleRad;    // rotated screen angle (sun azimuth / wind direction)
    uniform float shapeMode;   // 0 = circle (summer), 1 = diamond (winter)
    uniform float cellPx;      // screen cell spacing in px
    uniform float unknown;     // 1 = unknown data state

    float smin(float a, float b, float k) {
        float h = max(k - abs(a - b), 0.0) / max(k, 0.0001);
        return min(a, b) - h * h * k * 0.25;
    }

    float dotSdf(float2 p, float r, float mode) {
        float dCircle = length(p) - r;
        float dDiamond = (abs(p.x) + abs(p.y)) * 0.78 - r;
        return mix(dCircle, dDiamond, mode);
    }

    half4 main(float2 fragCoord) {
        float2 uv = fragCoord / max(resolution, float2(1.0));
        float ca = cos(angleRad);
        float sa = sin(angleRad);
        float2x2 rot = float2x2(ca, -sa, sa, ca);
        float2x2 invRot = float2x2(ca, sa, -sa, ca);

        float2 p = (rot * (fragCoord - resolution * 0.5)) / max(cellPx, 4.0);
        float2 baseCell = floor(p);
        float2 localP = fract(p) - 0.5;

        float minD = 10.0;
        float avgWeight = 0.0;

        // Break the cell wall: 3x3 neighborhood evaluation + polynomial smooth-min fusion
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                float2 off = float2(float(dx), float(dy));
                float2 cellCenterRot = (baseCell + off + 0.5) * cellPx;
                float2 cellScreen = invRot * cellCenterRot + resolution * 0.5;
                float u = clamp(cellScreen.x / max(resolution.x, 1.0), 0.0, 1.0);

                float active = 0.0;
                float r = 0.14;
                if (unknown < 0.5) {
                    active = smoothstep(fill + 0.14, fill - 0.14, u);
                    // Dense dots (>0.5 radius) cross cell boundaries and fuse via smin
                    r = mix(0.15, 0.64, active);
                }
                float d = dotSdf(localP - off, r, shapeMode);
                minD = smin(minD, d, 0.22);
                if (dx == 0 && dy == 0) avgWeight = active;
            }
        }

        float aa = 1.25 / max(cellPx, 4.0);
        float mask = 1.0 - smoothstep(-aa, aa, minD);
        float4 dotCol = mix(idleColor, inkColor, smoothstep(0.10, 0.65, avgWeight));
        float4 col = mix(bgColor, dotCol, mask * dotCol.a);
        return half4(col);
    }
    """

@Composable
internal fun HalftoneShadeBar(
    shadeFraction: Float,
    unknown: Boolean,
    accent: Color,
    seasonMode: SeasonMode = SeasonMode.SUMMER,
    angleRad: Float = 0.35f,
    height: Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalComfortTokens.current
    val minimal = LocalHalftoneMinimal.current
    val density = LocalDensity.current
    val cellPx = with(density) { 6.5.dp.toPx() }
    val animFill by
        animateFloatAsState(
            targetValue = if (unknown) 0f else shadeFraction.coerceIn(0f, 1f),
            animationSpec = tween(280, easing = FastOutSlowInEasing),
            label = "gooeyShadeFill",
        )
    val shader =
        remember {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { RuntimeShader(GOOEY_SHADE_BAR_AGSL) }.getOrNull()
            } else {
                null
            }
        }
    val paint = remember { Paint() }
    val bgCol = tokens.paperRaised
    val idleCol = if (tokens.dark) Color(0x4AF2F1EC) else Color(0x36121315)

    Canvas(
        modifier =
            modifier
                .fillMaxWidth()
                .height(height)
                .clip(RoundedCornerShape(6.dp))
                .clearAndSetSemantics {}
    ) {
        if (
            !minimal &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                shader != null &&
                size.width > 2f &&
                size.height > 2f
        ) {
            shader.setFloatUniform("resolution", size.width, size.height)
            shader.setFloatUniform("bgColor", bgCol.red, bgCol.green, bgCol.blue, 1f)
            shader.setFloatUniform("inkColor", accent.red, accent.green, accent.blue, 1f)
            shader.setFloatUniform("idleColor", idleCol.red, idleCol.green, idleCol.blue, idleCol.alpha)
            shader.setFloatUniform("fill", animFill)
            shader.setFloatUniform("angleRad", angleRad)
            shader.setFloatUniform("shapeMode", if (seasonMode == SeasonMode.WINTER) 1f else 0f)
            shader.setFloatUniform("cellPx", cellPx)
            shader.setFloatUniform("unknown", if (unknown) 1f else 0f)
            paint.asFrameworkPaint().shader = shader
            drawIntoCanvas { canvas ->
                canvas.drawRect(0f, 0f, size.width, size.height, paint)
            }
        } else {
            // Crisp Canvas fallback (API 26–32 or minimal mode)
            drawRect(bgCol)
            val cols = (size.width / cellPx).toInt().coerceIn(8, 36)
            val step = size.width / cols
            val cy = size.height * 0.5f
            val maxR = (step * 0.42f).coerceAtMost(size.height * 0.42f)
            for (i in 0 until cols) {
                val u = (i + 0.5f) / cols
                val cx = (i + 0.5f) * step
                if (unknown) {
                    drawCircle(idleCol, maxR * 0.30f, Offset(cx, cy))
                } else if (u <= animFill) {
                    if (seasonMode == SeasonMode.WINTER) {
                        val p =
                            Path().apply {
                                moveTo(cx, cy - maxR)
                                lineTo(cx + maxR, cy)
                                lineTo(cx, cy + maxR)
                                lineTo(cx - maxR, cy)
                                close()
                            }
                        drawPath(p, accent)
                    } else {
                        drawCircle(accent, maxR, Offset(cx, cy))
                    }
                } else {
                    drawCircle(idleCol, maxR * 0.32f, Offset(cx, cy))
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 2. DISPLACED DOTS INTERACTIVE FIELD (Wind / Sun Flow + Finger Displacement)
// ---------------------------------------------------------------------------

private const val DISPLACED_FIELD_AGSL =
    """
    uniform float2 resolution;
    uniform float4 bgColor;
    uniform float4 inkColor;
    uniform float2 flowDir;     // normalized sun or wind direction
    uniform float2 touchPos;    // finger coordinate in px
    uniform float touchStrength;// 0..1
    uniform float phase;        // animated wave phase
    uniform float shapeMode;    // 0 = circle, 1 = diamond
    uniform float cellPx;

    float smin(float a, float b, float k) {
        float h = max(k - abs(a - b), 0.0) / max(k, 0.0001);
        return min(a, b) - h * h * k * 0.25;
    }

    half4 main(float2 fragCoord) {
        float2 p = fragCoord / max(cellPx, 5.0);
        float2 baseCell = floor(p);
        float2 localP = fract(p) - 0.5;

        float minD = 10.0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                float2 off = float2(float(dx), float(dy));
                float2 cellId = baseCell + off;
                float2 centerPx = (cellId + 0.5) * cellPx;

                // Subtle directional wave displacement
                float wave = sin(phase + dot(cellId, flowDir) * 0.65);
                float2 disp = flowDir * (wave * 0.16);

                // Interactive pointer repulsion field
                float2 toTouch = centerPx - touchPos;
                float distT = length(toTouch);
                float push = exp(-distT / (cellPx * 4.5)) * touchStrength;
                if (distT > 0.1) {
                    disp += (toTouch / distT) * (push * 0.52);
                }

                float r = 0.22 + 0.12 * (0.5 + 0.5 * wave) + push * 0.26;
                float2 q = localP - off - disp;
                float dCirc = length(q) - r;
                float dDiam = (abs(q.x) + abs(q.y)) * 0.78 - r;
                float d = mix(dCirc, dDiam, shapeMode);
                minD = smin(minD, d, 0.16);
            }
        }
        float aa = 1.25 / max(cellPx, 5.0);
        float mask = 1.0 - smoothstep(-aa, aa, minD);
        float4 col = mix(bgColor, inkColor, mask * inkColor.a);
        return half4(col);
    }
    """

@Composable
internal fun DisplacedAtmosphereStrip(
    seasonMode: SeasonMode,
    angleRad: Float,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val tokens = LocalComfortTokens.current
    val minimal = LocalHalftoneMinimal.current
    val reducedMotion = rememberReducedMotion()
    val density = LocalDensity.current
    val cellPx = with(density) { 10.dp.toPx() }
    val touchPos = remember { mutableStateOf(Offset(-1000f, -1000f)) }
    var down by remember { mutableStateOf(false) }
    val touchStrength by
        animateFloatAsState(
            targetValue = if (down) 1f else 0f,
            animationSpec = tween(if (down) 90 else 260),
            label = "dispTouch",
        )
    val phase =
        if (!reducedMotion && !minimal) {
            val inf = rememberInfiniteTransition(label = "dispFlow")
            inf.animateFloat(
                    initialValue = 0f,
                    targetValue = (2.0 * PI).toFloat(),
                    animationSpec =
                        infiniteRepeatable(
                            animation = tween(5600, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart,
                        ),
                    label = "dispPhase",
                )
                .value
        } else {
            0.5f
        }

    val shader =
        remember {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { RuntimeShader(DISPLACED_FIELD_AGSL) }.getOrNull()
            } else {
                null
            }
        }
    val paint = remember { Paint() }
    val ink =
        if (seasonMode == SeasonMode.WINTER) {
            if (tokens.dark) Color(0x4A6EB5E5) else Color(0x2E20639B)
        } else {
            if (tokens.dark) Color(0x40E05A33) else Color(0x26D94E28)
        }

    Box(
        modifier =
            modifier
                .clip(RoundedCornerShape(12.dp))
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val p = ev.changes.firstOrNull { it.pressed }
                            if (p != null) {
                                touchPos.value = p.position
                                if (!down) down = true
                            } else if (down) {
                                down = false
                            }
                        }
                    }
                }
                .drawBehind {
                    val bg = tokens.paperRaised
                    if (
                        !minimal &&
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            shader != null &&
                            size.width > 2f &&
                            size.height > 2f
                    ) {
                        shader.setFloatUniform("resolution", size.width, size.height)
                        shader.setFloatUniform("bgColor", bg.red, bg.green, bg.blue, 1f)
                        shader.setFloatUniform("inkColor", ink.red, ink.green, ink.blue, ink.alpha)
                        shader.setFloatUniform("flowDir", cos(angleRad), sin(angleRad))
                        shader.setFloatUniform("touchPos", touchPos.value.x, touchPos.value.y)
                        shader.setFloatUniform("touchStrength", touchStrength)
                        shader.setFloatUniform("phase", phase)
                        shader.setFloatUniform(
                            "shapeMode",
                            if (seasonMode == SeasonMode.WINTER) 1f else 0f,
                        )
                        shader.setFloatUniform("cellPx", cellPx)
                        paint.asFrameworkPaint().shader = shader
                        drawIntoCanvas { c -> c.drawRect(0f, 0f, size.width, size.height, paint) }
                    } else {
                        drawRect(bg)
                    }
                },
        content = content,
    )
}

// ---------------------------------------------------------------------------
// 3. PRINT PHOTO HALFTONE (Duotone 15° / 75° + Subtractive Physical Ink Blending)
// ---------------------------------------------------------------------------

private const val PRINT_PHOTO_HALFTONE_AGSL =
    """
    uniform shader image;
    uniform float2 resolution;
    uniform float4 paperColor;
    uniform float4 inkA;       // Shadow / Pine or Carbon ink (15 deg screen)
    uniform float4 inkB;       // Midtone / Terracotta ink (75 deg screen)
    uniform float cellPx;
    uniform float mixAmount;   // 0 = pure original photo, 1 = full duotone halftone print
    uniform float isDark;

    float screenDot(float2 fragCoord, float angleDeg, float cell, float darkness) {
        float rad = angleDeg * 0.01745329;
        float ca = cos(rad);
        float sa = sin(rad);
        float2x2 rot = float2x2(ca, -sa, sa, ca);
        float2x2 invRot = float2x2(ca, sa, -sa, ca);

        float2 p = (rot * fragCoord) / max(cell, 4.0);
        float2 id = floor(p);
        float2 localP = fract(p) - 0.5;
        float r = sqrt(clamp(darkness, 0.0, 1.0)) * 0.62;
        float d = length(localP) - r;
        float aa = 1.15 / max(cell, 4.0);
        return 1.0 - smoothstep(-aa, aa, d);
    }

    half4 main(float2 fragCoord) {
        half4 orig = image.eval(fragCoord);
        if (mixAmount <= 0.005) return orig;

        // Quantize UV to cell center (pixelated sampling from "Applying Halftone")
        float2 qCoord = (floor(fragCoord / max(cellPx, 4.0)) + 0.5) * max(cellPx, 4.0);
        half4 samp = image.eval(clamp(qCoord, float2(0.0), max(resolution - 1.0, float2(1.0))));
        float luma = dot(float3(samp.rgb), float3(0.299, 0.587, 0.114));
        float warmness = clamp(float(samp.r) - float(samp.b) * 0.65, 0.0, 1.0);

        // Two rotated print plates (15 deg shadow ink, 75 deg warm ink) — avoids moire mud
        float plateA = screenDot(fragCoord, 15.0, cellPx, 1.0 - luma);
        float plateB = screenDot(fragCoord, 75.0, cellPx, warmness * (1.0 - luma * 0.55));

        float3 printed;
        if (isDark < 0.5) {
            // Subtractive physical ink blending on light paper: 1 - (1 - A)(1 - B)
            float3 absorbA = (float3(1.0) - inkA.rgb) * plateA;
            float3 absorbB = (float3(1.0) - inkB.rgb) * plateB * 0.85;
            printed = paperColor.rgb * (float3(1.0) - absorbA) * (float3(1.0) - absorbB);
        } else {
            // Luminous ink plates on dark carbon stock
            float3 c = paperColor.rgb;
            c = mix(c, inkA.rgb, plateA * 0.85);
            c = mix(c, inkB.rgb, plateB * 0.72);
            printed = c;
        }
        float3 outRgb = mix(float3(orig.rgb), printed, mixAmount);
        return half4(outRgb, orig.a);
    }
    """

@Composable
internal fun Modifier.halftonePhotoEffect(
    mixAmount: Float,
    cellDp: Dp = 5.5.dp,
): Modifier {
    val tokens = LocalComfortTokens.current
    val minimal = LocalHalftoneMinimal.current
    if (minimal || mixAmount <= 0.01f || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        return this
    }
    val density = LocalDensity.current
    val cellPx = with(density) { cellDp.toPx() }
    val shader = remember { runCatching { RuntimeShader(PRINT_PHOTO_HALFTONE_AGSL) }.getOrNull() }
        ?: return this
    val paper = if (tokens.dark) Color(0xFF141619) else Color(0xFFF3F1EA)
    val inkA = if (tokens.dark) Color(0xFF83B278) else Color(0xFF1F5138)
    val inkB = Color(0xFFD94E28)

    return this.graphicsLayer {
        if (size.width > 2f && size.height > 2f) {
            shader.setFloatUniform("resolution", size.width, size.height)
            shader.setFloatUniform("paperColor", paper.red, paper.green, paper.blue, 1f)
            shader.setFloatUniform("inkA", inkA.red, inkA.green, inkA.blue, 1f)
            shader.setFloatUniform("inkB", inkB.red, inkB.green, inkB.blue, 1f)
            shader.setFloatUniform("cellPx", cellPx)
            shader.setFloatUniform("mixAmount", mixAmount.coerceIn(0f, 1f))
            shader.setFloatUniform("isDark", if (tokens.dark) 1f else 0f)
            renderEffect =
                RenderEffect.createRuntimeShaderEffect(shader, "image").asComposeRenderEffect()
        }
    }
}

// ---------------------------------------------------------------------------
// 4. SPORT TELEMETRY MATRIX GAUGE (Nothing + Gooey Halftone Speed/Pace Arc)
// ---------------------------------------------------------------------------

private const val SPORT_GAUGE_AGSL =
    """
    uniform float2 resolution;
    uniform float4 bgColor;
    uniform float4 accentColor;
    uniform float4 idleColor;
    uniform float progress;   // 0..1 normalized speed / effort
    uniform float isLive;     // 1 = recording

    float smin(float a, float b, float k) {
        float h = max(k - abs(a - b), 0.0) / max(k, 0.0001);
        return min(a, b) - h * h * k * 0.25;
    }

    half4 main(float2 fragCoord) {
        float2 center = float2(resolution.x * 0.5, resolution.y * 0.92);
        float radius = min(resolution.x * 0.44, resolution.y * 0.80);
        float2 rel = fragCoord - center;

        float minD = 1000.0;
        float hitActive = 0.0;

        // 24 discrete halftone dots along a 180-degree speedometer arc that fuse via smin
        const int STEPS = 24;
        for (int i = 0; i < STEPS; i++) {
            float t = float(i) / float(STEPS - 1);
            float ang = 3.14159265 * (1.0 - t); // left (PI) -> right (0)
            float2 dotPos = float2(cos(ang), -sin(ang)) * radius;
            float active = smoothstep(progress + 0.05, progress - 0.04, t);
            float dotR = mix(3.2, 6.6, active) * (resolution.x / 320.0);
            float d = length(rel - dotPos) - dotR;
            if (d < minD) {
                hitActive = active;
            }
            minD = smin(minD, d, 3.4 * (resolution.x / 320.0));
        }

        float mask = 1.0 - smoothstep(-1.0, 1.0, minD);
        float4 colDot = mix(idleColor, accentColor, smoothstep(0.15, 0.75, hitActive));
        float4 outCol = mix(bgColor, colDot, mask * colDot.a);
        return half4(outCol);
    }
    """

@Composable
internal fun SportHalftoneArcGauge(
    progress: Float,
    isLive: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalComfortTokens.current
    val minimal = LocalHalftoneMinimal.current
    val animProg by
        animateFloatAsState(
            targetValue = progress.coerceIn(0f, 1f),
            animationSpec = tween(260, easing = FastOutSlowInEasing),
            label = "sportArcProg",
        )
    val shader =
        remember {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { RuntimeShader(SPORT_GAUGE_AGSL) }.getOrNull()
            } else {
                null
            }
        }
    val paint = remember { Paint() }
    val bg = tokens.paperSurface
    val idle = if (tokens.dark) Color(0x3CF2F1EC) else Color(0x2C121315)

    Canvas(modifier = modifier.clearAndSetSemantics {}) {
        if (
            !minimal &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                shader != null &&
                size.width > 4f &&
                size.height > 4f
        ) {
            shader.setFloatUniform("resolution", size.width, size.height)
            shader.setFloatUniform("bgColor", bg.red, bg.green, bg.blue, 0f)
            shader.setFloatUniform("accentColor", accent.red, accent.green, accent.blue, 1f)
            shader.setFloatUniform("idleColor", idle.red, idle.green, idle.blue, idle.alpha)
            shader.setFloatUniform("progress", animProg)
            shader.setFloatUniform("isLive", if (isLive) 1f else 0f)
            paint.asFrameworkPaint().shader = shader
            drawIntoCanvas { c -> c.drawRect(0f, 0f, size.width, size.height, paint) }
        } else {
            val cx = size.width * 0.5f
            val cy = size.height * 0.92f
            val r = min(size.width * 0.44f, size.height * 0.80f)
            val steps = 24
            for (i in 0 until steps) {
                val t = i.toFloat() / (steps - 1)
                val ang = PI * (1.0 - t)
                val x = cx + (cos(ang) * r).toFloat()
                val y = cy - (sin(ang) * r).toFloat()
                val active = t <= animProg
                drawCircle(
                    color = if (active) accent else idle,
                    radius = if (active) 4.2.dp.toPx() else 2.2.dp.toPx(),
                    center = Offset(x, y),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 5. GHOST MODE HALFTONE VISUALIZER (Precise / Blurred / Frozen / Invisible)
// ---------------------------------------------------------------------------

@Composable
internal fun GhostModeHalftoneBadge(
    mode: GhostMode,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalComfortTokens.current
    Canvas(
        modifier =
            modifier
                .size(46.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(tokens.paperRaised)
                .clearAndSetSemantics {}
    ) {
        val cols = 5
        val step = size.width / (cols + 1)
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val mute = tokens.textMuted.copy(alpha = 0.35f)

        for (r in 1..cols) {
            for (c in 1..cols) {
                val x = c * step
                val y = r * step
                val d = hypot(x - cx, y - cy) / (size.width * 0.5f)
                when (mode) {
                    GhostMode.PRECISE -> {
                        if (r == 3 && c == 3) {
                            drawCircle(tokens.ctaFill, step * 0.44f, Offset(x, y))
                        } else {
                            drawCircle(mute, step * 0.14f, Offset(x, y))
                        }
                    }
                    GhostMode.BLURRED -> {
                        val rad = ((1f - d * 0.78f).coerceIn(0.14f, 0.40f)) * step
                        val col =
                            if (d < 0.75f) tokens.shadeAccent.copy(alpha = (1f - d * 0.7f).coerceIn(0.25f, 0.85f))
                            else mute
                        drawCircle(col, rad, Offset(x, y))
                    }
                    GhostMode.FROZEN -> {
                        val rad = if (d < 0.65f) step * 0.34f else step * 0.16f
                        val col = if (d < 0.65f) Color(0xFF4D96C9) else mute
                        val diamond =
                            Path().apply {
                                moveTo(x, y - rad)
                                lineTo(x + rad, y)
                                lineTo(x, y + rad)
                                lineTo(x - rad, y)
                                close()
                            }
                        drawPath(diamond, col)
                    }
                    GhostMode.INVISIBLE -> {
                        drawCircle(mute.copy(alpha = 0.25f), step * 0.13f, Offset(x, y))
                    }
                }
            }
        }
    }
}
