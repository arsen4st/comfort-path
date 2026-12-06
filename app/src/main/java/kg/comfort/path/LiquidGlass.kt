package kg.comfort.path

import android.graphics.RuntimeShader
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// ---------------------------------------------------------------------------
// 2-Color Risograph Print + Gooey Halftone Design Tokens
//   - Primary Action / Sun Ink: Risograph Terracotta (#D94E28)
//   - Shade / Comfort Ink:      Botanical Forest Pine (#27533B / #83A472)
//   - Base Material (90% UI):   Unbleached Newsprint (#F4F1EA) / Carbon Ink (#10100F)
// ---------------------------------------------------------------------------

@Immutable
internal data class ComfortTokens(
    val dark: Boolean,
    val canvasBg: Color,
    val paperSurface: Color,
    val paperRaised: Color,
    val paperSelected: Color,
    val glassBase: Color,
    val glassElevated: Color,
    val glassSelected: Color,
    val shadeAccent: Color,
    val fastAccent: Color,
    val ctaFill: Color,
    val ctaInk: Color,
    val ctaDisabledFill: Color,
    val ctaDisabledInk: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val hairline: Color,
    val hairlineStrong: Color,
    val shadowAmbient: Color,
    val shadowSpot: Color,
    val danger: Color,
    val warmSun: Color,
)

internal val DarkComfortTokens =
    ComfortTokens(
        dark = true,
        canvasBg = Color(0xFF10100F), // Warm carbon ink
        paperSurface = Color(0xFF161614), // Tactile matte card stock
        paperRaised = Color(0xFF1D1D1A),
        paperSelected = Color(0xFF23241F),
        glassBase = Color(0xCC121210), // Used ONLY over live map (~30% of UI)
        glassElevated = Color(0xDB171715),
        glassSelected = Color(0xE821211E),
        shadeAccent = Color(0xFF83A472), // Risograph botanical sage (shade / comfort)
        fastAccent = Color(0xFFB5B0A4), // Warm newsprint slate (fast route)
        ctaFill = Color(0xFFD94E28), // Risograph terracotta (Teenage Engineering / Sun)
        ctaInk = Color(0xFFFAF7F0),
        ctaDisabledFill = Color(0xFF23221F),
        ctaDisabledInk = Color(0xFF77746C),
        textPrimary = Color(0xFFF3EFE6), // Unbleached warm white
        textSecondary = Color(0xFFA7A298),
        textMuted = Color(0xFF706C64),
        hairline = Color(0x22F3EFE6), // Crisp 1px print rule
        hairlineStrong = Color(0x42F3EFE6),
        shadowAmbient = Color(0x66000000),
        shadowSpot = Color(0x88000000),
        danger = Color(0xFFE05D44),
        warmSun = Color(0xFFD94E28),
    )

internal val LightComfortTokens =
    ComfortTokens(
        dark = false,
        canvasBg = Color(0xFFF4F1EA), // Unbleached risograph newsprint
        paperSurface = Color(0xFFFAF8F3), // Clean warm paper card
        paperRaised = Color(0xFFEBE7DD),
        paperSelected = Color(0xFFFFFFFF),
        glassBase = Color(0xD6F4F1EA), // Used ONLY over live map
        glassElevated = Color(0xE6FAF8F3),
        glassSelected = Color(0xF2FFFFFF),
        shadeAccent = Color(0xFF27533B), // Deep risograph forest green
        fastAccent = Color(0xFF45423C), // Charcoal ink
        ctaFill = Color(0xFFD94E28), // Risograph terracotta
        ctaInk = Color(0xFFFAF8F3),
        ctaDisabledFill = Color(0xFFE2DDD3),
        ctaDisabledInk = Color(0xFF7B766D),
        textPrimary = Color(0xFF161513), // Print black ink
        textSecondary = Color(0xFF524F49),
        textMuted = Color(0xFF7D7970),
        hairline = Color(0x24161513), // Print ruling line
        hairlineStrong = Color(0x44161513),
        shadowAmbient = Color(0x1C161513),
        shadowSpot = Color(0x2B161513),
        danger = Color(0xFFB83A24),
        warmSun = Color(0xFFD94E28),
    )

internal val LocalComfortTokens = staticCompositionLocalOf { DarkComfortTokens }

internal fun comfortColorScheme(dark: Boolean) =
    if (dark) {
        darkColorScheme(
            primary = DarkComfortTokens.ctaFill,
            onPrimary = DarkComfortTokens.ctaInk,
            primaryContainer = DarkComfortTokens.paperSelected,
            onPrimaryContainer = DarkComfortTokens.textPrimary,
            secondary = DarkComfortTokens.shadeAccent,
            onSecondary = Color(0xFF0E140B),
            secondaryContainer = Color(0xFF1D201B),
            onSecondaryContainer = DarkComfortTokens.textPrimary,
            background = DarkComfortTokens.canvasBg,
            onBackground = DarkComfortTokens.textPrimary,
            surface = DarkComfortTokens.paperSurface,
            onSurface = DarkComfortTokens.textPrimary,
            surfaceVariant = DarkComfortTokens.paperRaised,
            onSurfaceVariant = DarkComfortTokens.textSecondary,
            outline = Color(0xFF45433D),
            outlineVariant = Color(0xFF2B2A26),
        )
    } else {
        lightColorScheme(
            primary = LightComfortTokens.ctaFill,
            onPrimary = LightComfortTokens.ctaInk,
            primaryContainer = Color(0xFFE9E4D9),
            onPrimaryContainer = LightComfortTokens.textPrimary,
            secondary = LightComfortTokens.shadeAccent,
            onSecondary = Color(0xFFFAF8F3),
            secondaryContainer = Color(0xFFE4EAE3),
            onSecondaryContainer = Color(0xFF162B1F),
            background = LightComfortTokens.canvasBg,
            onBackground = LightComfortTokens.textPrimary,
            surface = LightComfortTokens.paperSurface,
            onSurface = LightComfortTokens.textPrimary,
            surfaceVariant = LightComfortTokens.paperRaised,
            onSurfaceVariant = LightComfortTokens.textSecondary,
            outline = Color(0xFF8C877E),
            outlineVariant = Color(0xFFD6D1C6),
        )
    }

internal val ComfortTypography =
    Typography(
        headlineMedium =
            TextStyle(
                fontWeight = FontWeight.SemiBold,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                letterSpacing = (-0.4).sp,
            ),
        titleLarge =
            TextStyle(
                fontWeight = FontWeight.SemiBold,
                fontSize = 22.sp,
                lineHeight = 28.sp,
                letterSpacing = (-0.25).sp,
                fontFeatureSettings = "tnum",
            ),
        titleMedium =
            TextStyle(
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                lineHeight = 21.sp,
                letterSpacing = (-0.15).sp,
            ),
        titleSmall =
            TextStyle(
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                letterSpacing = 0.sp,
            ),
        bodyLarge =
            TextStyle(
                fontWeight = FontWeight.Normal,
                fontSize = 15.sp,
                lineHeight = 21.sp,
            ),
        bodyMedium =
            TextStyle(
                fontWeight = FontWeight.Normal,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
        bodySmall =
            TextStyle(
                fontWeight = FontWeight.Normal,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            ),
        labelLarge =
            TextStyle(
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                letterSpacing = 0.sp,
            ),
        labelMedium =
            TextStyle(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                letterSpacing = 0.sp,
            ),
        labelSmall =
            TextStyle(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Normal,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                letterSpacing = 0.sp,
            ),
    )

@Composable
internal fun ComfortTheme(dark: Boolean, content: @Composable () -> Unit) {
    val tokens = if (dark) DarkComfortTokens else LightComfortTokens
    CompositionLocalProvider(LocalComfortTokens provides tokens) {
        MaterialTheme(
            colorScheme = comfortColorScheme(dark),
            typography = ComfortTypography,
            content = content,
        )
    }
}

@Composable
internal fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                ) == 0f
            }
            .getOrDefault(false)
    }
}

// ---------------------------------------------------------------------------
// 1. AGSL Gooey Halftone Field Shader (Maxime Heckel "Shades of Halftone" smin)
//    - Rotated 22deg print screen grid
//    - Neighbor dots organically fuse via polynomial smooth-min (gooey ink bridges)
//    - Driven by real shade intensity + directional print fade + subtle paper grain
// ---------------------------------------------------------------------------

private const val GOOEY_HALFTONE_FIELD_AGSL =
    """
    uniform float2 resolution;
    uniform float4 paperColor;
    uniform float4 inkColor;
    uniform float intensity;   // 0.0..1.0 (e.g. route shade ratio or header density)
    uniform float cellPx;      // halftone grid spacing in px
    uniform float inkOpacity;  // subtlety over card stock (0.12..0.32)
    uniform float cornerFade;  // 0 = top-band poster fade, 1 = bottom-right shade corner

    float hash12(float2 p) {
        float3 p3 = fract(float3(p.xyx) * 0.1031);
        p3 += dot(p3, p3.yzx + 33.33);
        return fract((p3.x + p3.y) * p3.z);
    }

    float smin(float a, float b, float k) {
        float h = max(k - abs(a - b), 0.0) / max(k, 0.0001);
        return min(a, b) - h * h * k * 0.25;
    }

    float densityAt(float2 uv) {
        if (cornerFade > 0.5) {
            // Card corner / bottom gradient driven by real route shade ratio
            float grad = clamp((1.0 - uv.y) * 0.45 + uv.x * 0.55, 0.0, 1.0);
            float base = mix(0.08, 0.72, clamp(intensity, 0.0, 1.0));
            return clamp(base * pow(grad, 1.15), 0.0, 0.88);
        } else {
            // Editorial top-of-page risograph halftone band
            float topFade = clamp(1.0 - uv.y * 4.2, 0.0, 1.0);
            float wave = 0.86 + 0.14 * sin(uv.x * 5.2 + 0.7);
            return clamp(intensity * topFade * topFade * wave, 0.0, 0.82);
        }
    }

    half4 main(float2 fragCoord) {
        float2 res = max(resolution, float2(2.0));
        float2 uv = fragCoord / res;
        float cell = max(cellPx, 6.0);

        // Classic 22-degree risograph screen rotation
        float c = 0.92718;
        float s = 0.37461;
        float2 rotP = float2(fragCoord.x * c - fragCoord.y * s, fragCoord.x * s + fragCoord.y * c);
        float2 grid = rotP / cell;
        float2 baseCell = floor(grid);
        float2 local = fract(grid) - 0.5;

        // Smooth-min across 3x3 neighborhood so dense halftone dots fuse with gooey ink bridges
        float gooK = 0.34;
        float field = 10.0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                float2 off = float2(float(dx), float(dy));
                float2 cellCenterRot = (baseCell + off + 0.5) * cell;
                // Inverse rotate back to screen UV to sample density field
                float2 cellCenterScreen = float2(
                    cellCenterRot.x * c + cellCenterRot.y * s,
                    -cellCenterRot.x * s + cellCenterRot.y * c
                );
                float dVal = densityAt(clamp(cellCenterScreen / res, 0.0, 1.0));
                float r = clamp(dVal * 0.68, 0.0, 0.62);
                if (r > 0.03) {
                    float dist = length(local - off) - r;
                    field = smin(field, dist, gooK);
                }
            }
        }

        float aa = 1.15 / cell;
        float inkMask = 1.0 - smoothstep(-aa, aa, field);

        // Tactile paper tooth micro-grain
        float grain = (hash12(fragCoord) - 0.5) * 0.018;
        float3 col = mix(paperColor.rgb, inkColor.rgb, inkMask * inkOpacity);
        col = clamp(col + float3(grain), 0.0, 1.0);
        return half4(col, paperColor.a);
    }
    """

// ---------------------------------------------------------------------------
// 2. AGSL Analytical Gooey Metaball Pill Shader (120Hz Dock Tab Transition)
//    - Smooth-min merges the moving indicator pill with a viscous trailing droplet
//    - Zero blur artifacts on text, crisp anti-aliased liquid ink bridge
// ---------------------------------------------------------------------------

private const val GOOEY_METABALL_PILL_AGSL =
    """
    uniform float2 resolution;
    uniform float leadX;       // px center of primary pill
    uniform float trailX;      // px center of viscous lagging droplet
    uniform float pillWidth;   // px width of active pill
    uniform float stretch;     // 0..1 velocity stretch while transitioning
    uniform float4 fillColor;
    uniform float4 rimColor;

    float sdRoundBox(float2 p, float2 b, float r) {
        float2 q = abs(p) - b + float2(r);
        return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
    }

    float smin(float a, float b, float k) {
        float h = max(k - abs(a - b), 0.0) / max(k, 0.0001);
        return min(a, b) - h * h * k * 0.25;
    }

    half4 main(float2 fragCoord) {
        float2 res = max(resolution, float2(2.0));
        float cy = res.y * 0.5;
        float halfH = max(res.y * 0.5 - 2.0, 6.0);
        float halfW = max(pillWidth * 0.5 - 2.0, halfH);

        float dLead = sdRoundBox(fragCoord - float2(leadX, cy), float2(halfW, halfH), halfH);
        // Lagging droplet shrinks slightly and merges smoothly into the main pill via smin
        float trailR = halfH * mix(0.60, 0.88, stretch);
        float trailHalfW = max(halfW * mix(0.45, 0.72, stretch), trailR);
        float dTrail = sdRoundBox(fragCoord - float2(trailX, cy), float2(trailHalfW, trailR), trailR);

        float gooK = mix(6.0, halfH * 1.15, stretch);
        float d = smin(dLead, dTrail, gooK);

        float mask = 1.0 - smoothstep(-0.85, 0.85, d);
        if (mask <= 0.001) return half4(0.0);

        float rim = (1.0 - smoothstep(0.0, 1.8, abs(d))) * rimColor.a;
        float3 col = mix(fillColor.rgb, rimColor.rgb, rim * 0.55);
        float alpha = clamp(fillColor.a + rim * 0.25, 0.0, 1.0) * mask;
        return half4(col * alpha, alpha);
    }
    """

// ---------------------------------------------------------------------------
// 3. Clean Achromatic Liquid Glass Shader (Used ONLY on map overlays ~30% UI)
// ---------------------------------------------------------------------------

private const val LIQUID_GLASS_SURFACE_AGSL =
    """
    uniform float2 resolution;
    uniform float cornerRadius;
    uniform float2 touchPos;
    uniform float touchStrength;
    uniform float4 baseColor;
    uniform float isDark;

    float sdRoundedBox(float2 p, float2 b, float r) {
        float2 q = abs(p) - b + float2(r);
        return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
    }

    float hash12(float2 p) {
        float3 p3 = fract(float3(p.xyx) * 0.1031);
        p3 += dot(p3, p3.yzx + 33.33);
        return fract((p3.x + p3.y) * p3.z);
    }

    half4 main(float2 fragCoord) {
        float2 res = max(resolution, float2(2.0));
        float2 halfSize = res * 0.5;
        float r = min(cornerRadius, min(halfSize.x, halfSize.y) - 0.5);
        float2 p = fragCoord - halfSize;

        float dist = sdRoundedBox(p, halfSize, r);
        float mask = 1.0 - smoothstep(-0.75, 0.75, dist);
        if (mask <= 0.001) return half4(0.0);

        float innerDepth = max(-dist, 0.0);
        float bevelWidth = min(20.0, min(halfSize.x, halfSize.y) * 0.36);
        float bevelNorm = clamp(innerDepth / max(bevelWidth, 1.0), 0.0, 1.0);

        float2 q = abs(p) - (halfSize - float2(r));
        float2 gradAbs = (q.x > 0.0 && q.y > 0.0) ? normalize(q) : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
        float2 n2 = gradAbs * float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);

        float rimSlope = pow(1.0 - bevelNorm, 2.3) * 0.75;
        float3 normal = normalize(float3(n2 * rimSlope + (p / max(halfSize, float2(1.0))) * 0.06, 1.0));

        float2 uv = fragCoord / res;
        float3 keyLight = normalize(float3(-0.32, -0.82, 0.48));
        float3 viewDir = float3(0.0, 0.0, 1.0);
        float fresnel = pow(1.0 - clamp(dot(normal, viewDir), 0.0, 1.0), 3.0);
        float specKey = pow(max(dot(normal, normalize(keyLight + viewDir)), 0.0), 30.0);

        float edgeBand = exp(-innerDepth * 0.70);
        float topLeftBias = clamp(0.68 - uv.y * 0.78 - uv.x * 0.12, 0.0, 1.0);
        float touchDist = length(fragCoord - touchPos) / max(min(res.x, res.y), 64.0);
        float touchGlow = exp(-touchDist * touchDist * 4.5) * touchStrength;

        float3 body = baseColor.rgb;
        if (isDark > 0.5) {
            body += float3(1.0) * (specKey * 0.22 + fresnel * 0.10 + edgeBand * (0.08 + 0.30 * topLeftBias) + touchGlow * 0.08);
        } else {
            body += float3(1.0) * (specKey * 0.28 + fresnel * 0.12 + edgeBand * (0.12 + 0.38 * topLeftBias) + touchGlow * 0.06);
        }
        body = clamp(body + float3((hash12(fragCoord) - 0.5) * 0.010), 0.0, 1.0);
        float alpha = clamp(baseColor.a + edgeBand * 0.08 + fresnel * 0.05, 0.0, 0.96) * mask;
        return half4(body * alpha, alpha);
    }
    """

// ---------------------------------------------------------------------------
// Primary Surface: Editorial Paper Card + Gooey Halftone Field (70% of UI)
// ---------------------------------------------------------------------------

@Composable
internal fun EditorialPaperCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 14.dp,
    raised: Boolean = false,
    selected: Boolean = false,
    accentBorder: Color? = null,
    halftoneIntensity: Float = 0f,
    halftoneInk: Color? = null,
    cropMarks: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val tokens = LocalComfortTokens.current
    val density = LocalDensity.current
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val cornerPx = with(density) { cornerRadius.toPx() }
    val cellPx = with(density) { 8.5.dp.toPx() }

    val fillState =
        animateColorAsState(
            targetValue =
                when {
                    selected -> tokens.paperSelected
                    raised -> tokens.paperRaised
                    else -> tokens.paperSurface
                },
            animationSpec = tween(160),
            label = "paperFill",
        )
    val animHalftone =
        animateFloatAsState(
            targetValue = halftoneIntensity.coerceIn(0f, 1f),
            animationSpec = tween(280),
            label = "paperHalftone",
        )
    val ink = halftoneInk ?: tokens.shadeAccent
    val halftoneShader =
        remember {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { RuntimeShader(GOOEY_HALFTONE_FIELD_AGSL) }.getOrNull()
            } else {
                null
            }
        }
    val shaderPaint = remember { Paint() }

    Box(
        modifier =
            modifier
                .clip(shape)
                .drawBehind {
                    val bg = fillState.value
                    val hInt = animHalftone.value
                    if (
                        hInt > 0.01f &&
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            halftoneShader != null &&
                            size.width > 2f &&
                            size.height > 2f
                    ) {
                        halftoneShader.setFloatUniform("resolution", size.width, size.height)
                        halftoneShader.setFloatUniform("paperColor", bg.red, bg.green, bg.blue, 1f)
                        halftoneShader.setFloatUniform("inkColor", ink.red, ink.green, ink.blue, 1f)
                        halftoneShader.setFloatUniform("intensity", hInt)
                        halftoneShader.setFloatUniform("cellPx", cellPx)
                        halftoneShader.setFloatUniform(
                            "inkOpacity",
                            if (tokens.dark) 0.24f else 0.16f,
                        )
                        halftoneShader.setFloatUniform("cornerFade", 1f)
                        shaderPaint.asFrameworkPaint().shader = halftoneShader
                        drawIntoCanvas { canvas ->
                            canvas.drawRect(0f, 0f, size.width, size.height, shaderPaint)
                        }
                    } else {
                        drawRect(bg)
                        if (hInt > 0.01f) {
                            drawFallbackHalftoneCorner(
                                ink = ink.copy(alpha = if (tokens.dark) 0.20f else 0.14f),
                                intensity = hInt,
                                stepPx = cellPx,
                            )
                        }
                    }
                }
                .drawWithContent {
                    drawContent()
                    val borderColor =
                        when {
                            selected && accentBorder != null -> accentBorder
                            selected -> tokens.textPrimary
                            else -> tokens.hairline
                        }
                    val sw = (if (selected) 1.5.dp else 1.dp).toPx()
                    drawRoundRect(
                        color = borderColor,
                        topLeft = Offset(sw * 0.5f, sw * 0.5f),
                        size = Size(size.width - sw, size.height - sw),
                        cornerRadius = CornerRadius(cornerPx, cornerPx),
                        style = Stroke(width = sw),
                    )
                    if (cropMarks) {
                        val m = 5.dp.toPx()
                        val pad = 7.dp.toPx()
                        val markColor = tokens.textMuted.copy(alpha = 0.55f)
                        val mSw = 0.9.dp.toPx()
                        // Subtle print registration crosshairs at top corners
                        drawLine(markColor, Offset(pad, pad), Offset(pad + m, pad), mSw)
                        drawLine(markColor, Offset(pad, pad), Offset(pad, pad + m), mSw)
                        drawLine(
                            markColor,
                            Offset(size.width - pad - m, pad),
                            Offset(size.width - pad, pad),
                            mSw,
                        )
                        drawLine(
                            markColor,
                            Offset(size.width - pad, pad),
                            Offset(size.width - pad, pad + m),
                            mSw,
                        )
                    }
                },
        content = content,
    )
}

private fun DrawScope.drawFallbackHalftoneCorner(ink: Color, intensity: Float, stepPx: Float) {
    val cols = (size.width / stepPx).toInt().coerceAtMost(48)
    val rows = (size.height / stepPx).toInt().coerceAtMost(48)
    for (r in 0..rows) {
        val y = r * stepPx + stepPx * 0.5f
        val v = y / size.height.coerceAtLeast(1f)
        for (c in 0..cols) {
            val x = c * stepPx + stepPx * 0.5f
            val u = x / size.width.coerceAtLeast(1f)
            val grad = ((1f - v) * 0.45f + u * 0.55f).coerceIn(0f, 1f)
            val rad = stepPx * 0.42f * intensity * grad
            if (rad > 0.8f) {
                drawCircle(color = ink, radius = rad, center = Offset(x, y))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Restrained Map-Only Liquid Glass Surface (Top Search, Zoom Pill, Nav Shell)
// ---------------------------------------------------------------------------

@Composable
internal fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    elevated: Boolean = false,
    selected: Boolean = false,
    accentOverride: Color? = null,
    elevationShadow: Dp = 10.dp,
    interactiveLight: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val tokens = LocalComfortTokens.current
    val density = LocalDensity.current
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val cornerPx = with(density) { cornerRadius.toPx() }

    val baseFillState =
        animateColorAsState(
            targetValue =
                when {
                    selected -> tokens.glassSelected
                    elevated -> tokens.glassElevated
                    else -> tokens.glassBase
                },
            animationSpec = tween(180),
            label = "glassBaseFill",
        )
    val touchPosState = remember { mutableStateOf(Offset(-1000f, -1000f)) }
    var pointerDown by remember { mutableStateOf(false) }
    val touchStrengthState =
        animateFloatAsState(
            targetValue = if (pointerDown) 1f else 0f,
            animationSpec = if (pointerDown) tween(80) else tween(220),
            label = "glassTouchLight",
        )
    val runtimeShader =
        remember {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { RuntimeShader(LIQUID_GLASS_SURFACE_AGSL) }.getOrNull()
            } else {
                null
            }
        }
    val shaderPaint = remember { Paint() }

    val pointerObserver =
        if (interactiveLight) {
            Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val active = event.changes.firstOrNull { it.pressed }
                        if (active != null) {
                            touchPosState.value = active.position
                            if (!pointerDown) pointerDown = true
                        } else if (pointerDown) {
                            pointerDown = false
                        }
                    }
                }
            }
        } else {
            Modifier
        }

    Box(
        modifier =
            modifier
                .then(
                    if (elevationShadow > 0.dp) {
                        Modifier.shadow(
                            elevation = elevationShadow,
                            shape = shape,
                            ambientColor = tokens.shadowAmbient,
                            spotColor = tokens.shadowSpot,
                            clip = false,
                        )
                    } else {
                        Modifier
                    }
                )
                .clip(shape)
                .then(pointerObserver)
                .drawBehind {
                    val baseFill = baseFillState.value
                    val touchPos = touchPosState.value
                    val touchStrength = touchStrengthState.value
                    if (
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            runtimeShader != null &&
                            size.width > 1f &&
                            size.height > 1f
                    ) {
                        runtimeShader.setFloatUniform("resolution", size.width, size.height)
                        runtimeShader.setFloatUniform("cornerRadius", cornerPx)
                        runtimeShader.setFloatUniform("touchPos", touchPos.x, touchPos.y)
                        runtimeShader.setFloatUniform("touchStrength", touchStrength)
                        runtimeShader.setFloatUniform(
                            "baseColor",
                            baseFill.red,
                            baseFill.green,
                            baseFill.blue,
                            baseFill.alpha,
                        )
                        runtimeShader.setFloatUniform("isDark", if (tokens.dark) 1f else 0f)
                        shaderPaint.asFrameworkPaint().shader = runtimeShader
                        drawIntoCanvas { canvas ->
                            canvas.drawRect(0f, 0f, size.width, size.height, shaderPaint)
                        }
                    } else {
                        drawRoundRect(color = baseFill, cornerRadius = CornerRadius(cornerPx, cornerPx))
                    }
                }
                .drawWithContent {
                    drawContent()
                    val cr = CornerRadius(cornerPx, cornerPx)
                    val rimColors =
                        if (accentOverride != null && selected) {
                            listOf(Color.White.copy(alpha = 0.45f), accentOverride.copy(alpha = 0.55f))
                        } else if (tokens.dark) {
                            listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.10f))
                        } else {
                            listOf(Color.White.copy(alpha = 0.88f), Color(0x28161513))
                        }
                    val sw = 1.dp.toPx()
                    drawRoundRect(
                        brush = Brush.linearGradient(rimColors),
                        topLeft = Offset(sw * 0.5f, sw * 0.5f),
                        size = Size(size.width - sw, size.height - sw),
                        cornerRadius = cr,
                        style = Stroke(width = sw),
                    )
                },
        content = content,
    )
}

// ---------------------------------------------------------------------------
// Editorial Risograph Poster Backdrop (Newsprint / Carbon + Top Gooey Halftone)
// ---------------------------------------------------------------------------

@Composable
internal fun AtmosphericBackdrop(modifier: Modifier = Modifier) {
    val tokens = LocalComfortTokens.current
    val density = LocalDensity.current
    val cellPx = with(density) { 10.dp.toPx() }
    val shader =
        remember {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { RuntimeShader(GOOEY_HALFTONE_FIELD_AGSL) }.getOrNull()
            } else {
                null
            }
        }
    val paint = remember { Paint() }
    Box(
        modifier =
            modifier.drawBehind {
                if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        shader != null &&
                        size.width > 2f &&
                        size.height > 2f
                ) {
                    shader.setFloatUniform("resolution", size.width, size.height)
                    shader.setFloatUniform(
                        "paperColor",
                        tokens.canvasBg.red,
                        tokens.canvasBg.green,
                        tokens.canvasBg.blue,
                        1f,
                    )
                    shader.setFloatUniform(
                        "inkColor",
                        tokens.shadeAccent.red,
                        tokens.shadeAccent.green,
                        tokens.shadeAccent.blue,
                        1f,
                    )
                    shader.setFloatUniform("intensity", 0.72f)
                    shader.setFloatUniform("cellPx", cellPx)
                    shader.setFloatUniform("inkOpacity", if (tokens.dark) 0.22f else 0.16f)
                    shader.setFloatUniform("cornerFade", 0f)
                    paint.asFrameworkPaint().shader = shader
                    drawIntoCanvas { canvas ->
                        canvas.drawRect(0f, 0f, size.width, size.height, paint)
                    }
                } else {
                    drawRect(tokens.canvasBg)
                }
            }
    )
}

// ---------------------------------------------------------------------------
// Nothing-Inspired 5x7 Dot-Matrix Numeric Display
// ---------------------------------------------------------------------------

private val DOT_GLYPHS: Map<Char, IntArray> =
    mapOf(
        '0' to intArrayOf(0b01110, 0b10001, 0b10011, 0b10101, 0b11001, 0b10001, 0b01110),
        '1' to intArrayOf(0b00100, 0b01100, 0b00100, 0b00100, 0b00100, 0b00100, 0b01110),
        '2' to intArrayOf(0b01110, 0b10001, 0b00001, 0b00110, 0b01000, 0b10000, 0b11111),
        '3' to intArrayOf(0b01110, 0b10001, 0b00001, 0b00110, 0b00001, 0b10001, 0b01110),
        '4' to intArrayOf(0b00010, 0b00110, 0b01010, 0b10010, 0b11111, 0b00010, 0b00010),
        '5' to intArrayOf(0b11111, 0b10000, 0b11110, 0b00001, 0b00001, 0b10001, 0b01110),
        '6' to intArrayOf(0b00110, 0b01000, 0b10000, 0b11110, 0b10001, 0b10001, 0b01110),
        '7' to intArrayOf(0b11111, 0b00001, 0b00010, 0b00100, 0b01000, 0b01000, 0b01000),
        '8' to intArrayOf(0b01110, 0b10001, 0b10001, 0b01110, 0b10001, 0b10001, 0b01110),
        '9' to intArrayOf(0b01110, 0b10001, 0b10001, 0b01111, 0b00001, 0b00010, 0b01100),
        '%' to intArrayOf(0b11001, 0b11010, 0b00100, 0b00100, 0b01011, 0b10011, 0b00000),
        ':' to intArrayOf(0b00000, 0b00100, 0b00100, 0b00000, 0b00100, 0b00100, 0b00000),
        '-' to intArrayOf(0b00000, 0b00000, 0b00000, 0b01110, 0b00000, 0b00000, 0b00000),
    )

@Composable
internal fun DotMatrixDigits(
    text: String,
    color: Color,
    dotSize: Dp = 2.6.dp,
    dotGap: Dp = 1.2.dp,
    charGap: Dp = 4.dp,
    modifier: Modifier = Modifier,
) {
    val chars = remember(text) { text.filter { it in DOT_GLYPHS } }
    if (chars.isEmpty()) return
    val cellStep = dotSize + dotGap
    val charWidth = cellStep * 5 - dotGap
    val totalWidth = charWidth * chars.length + charGap * (chars.length - 1).coerceAtLeast(0)
    val totalHeight = cellStep * 7 - dotGap

    Canvas(
        modifier =
            modifier
                .size(width = totalWidth, height = totalHeight)
                .semantics { contentDescription = text }
    ) {
        val dPx = dotSize.toPx()
        val rPx = dPx * 0.48f
        val stepPx = cellStep.toPx()
        val cWidthPx = charWidth.toPx()
        val cGapPx = charGap.toPx()

        for (ci in chars.indices) {
            val rows = DOT_GLYPHS[chars[ci]] ?: continue
            val originX = ci * (cWidthPx + cGapPx)
            for (row in 0 until 7) {
                val bits = rows[row]
                val cy = row * stepPx + dPx * 0.5f
                for (col in 0 until 5) {
                    if ((bits and (1 shl (4 - col))) != 0) {
                        val cx = originX + col * stepPx + dPx * 0.5f
                        drawCircle(color = color, radius = rPx, center = Offset(cx, cy))
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Circular Shade Gauge (Botanical Pine Ink + Dotted Print Track)
// ---------------------------------------------------------------------------

@Composable
internal fun CircularShadeRing(
    shadeFraction: Float,
    unknown: Boolean,
    accent: Color,
    size: Dp = 42.dp,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalComfortTokens.current
    val animFill by
        animateFloatAsState(
            targetValue = if (unknown) 0f else shadeFraction.coerceIn(0f, 1f),
            animationSpec = tween(280),
            label = "ringShadeFill",
        )
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().clearAndSetSemantics {}) {
            val sw = 3.dp.toPx()
            val inset = sw * 0.5f
            val r = (this.size.minDimension - sw) * 0.5f
            val cx = this.size.width * 0.5f
            val cy = this.size.height * 0.5f
            // Dotted halftone perimeter ring (18 print ticks)
            val tickColor = if (tokens.dark) Color(0x33F3EFE6) else Color(0x28161513)
            for (i in 0 until 18) {
                val a = (i * 20.0 - 90.0) * PI / 180.0
                drawCircle(
                    color = tickColor,
                    radius = 1.1.dp.toPx(),
                    center = Offset(cx + (r * cos(a)).toFloat(), cy + (r * sin(a)).toFloat()),
                )
            }
            if (!unknown && animFill > 0.005f) {
                drawArc(
                    color = accent,
                    startAngle = -90f,
                    sweepAngle = (animFill * 360f).coerceAtLeast(10f),
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = Size(this.size.width - sw, this.size.height - sw),
                    style = Stroke(width = sw, cap = StrokeCap.Round),
                )
            }
        }
        Text(
            text = if (unknown) "—" else "${(shadeFraction * 100).roundToInt()}%",
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = if (unknown) tokens.textMuted else tokens.textPrimary,
            maxLines = 1,
        )
    }
}

// ---------------------------------------------------------------------------
// Tactile Hardware / Print Selector Key (Teenage Engineering Style)
// ---------------------------------------------------------------------------

@Composable
internal fun LiquidGlassChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalComfortTokens.current
    val haptic = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by
        animateFloatAsState(
            targetValue = if (pressed && !reducedMotion) 0.96f else 1f,
            animationSpec = tween(80),
            label = "chipScale",
        )
    val bg by
        animateColorAsState(
            targetValue =
                when {
                    selected -> tokens.textPrimary
                    else -> Color.Transparent
                },
            animationSpec = tween(140),
            label = "chipBg",
        )
    val contentColor by
        animateColorAsState(
            targetValue =
                when {
                    selected -> tokens.canvasBg
                    else -> tokens.textSecondary
                },
            animationSpec = tween(140),
            label = "chipText",
        )

    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 40.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .semantics {
                    role = Role.RadioButton
                    this.selected = selected
                }
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                )
                .padding(vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        val keyShape = RoundedCornerShape(8.dp)
        Box(
            modifier =
                Modifier.clip(keyShape)
                    .background(bg)
                    .drawBehind {
                        if (!selected) {
                            val cr = CornerRadius(8.dp.toPx(), 8.dp.toPx())
                            val sw = 1.dp.toPx()
                            drawRoundRect(
                                color = tokens.hairlineStrong,
                                topLeft = Offset(sw / 2f, sw / 2f),
                                size = Size(size.width - sw, size.height - sw),
                                cornerRadius = cr,
                                style = Stroke(sw),
                            )
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Risograph Terracotta Primary Action Button + Gooey Metaball Loader
// ---------------------------------------------------------------------------

@Composable
internal fun LiquidPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    confirmed: Boolean = false,
) {
    val tokens = LocalComfortTokens.current
    val haptic = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val scale by
        animateFloatAsState(
            targetValue = if (pressed && enabled && !reducedMotion) 0.98f else 1f,
            animationSpec = tween(80),
            label = "ctaScale",
        )
    val fill by
        animateColorAsState(
            targetValue =
                when {
                    confirmed -> if (tokens.dark) Color(0xFF1E261B) else Color(0xFFE1EAE1)
                    !enabled -> tokens.ctaDisabledFill
                    else -> tokens.ctaFill
                },
            animationSpec = tween(160),
            label = "ctaFill",
        )
    val ink by
        animateColorAsState(
            targetValue =
                when {
                    confirmed -> tokens.shadeAccent
                    !enabled -> tokens.ctaDisabledInk
                    else -> tokens.ctaInk
                },
            animationSpec = tween(160),
            label = "ctaInk",
        )

    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(48.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(shape)
                .background(fill)
                .drawBehind {
                    val cr = CornerRadius(10.dp.toPx(), 10.dp.toPx())
                    val sw = 1.dp.toPx()
                    val strokeColor =
                        when {
                            confirmed -> tokens.shadeAccent.copy(alpha = 0.55f)
                            enabled -> Color.Black.copy(alpha = if (tokens.dark) 0.35f else 0.14f)
                            else -> tokens.hairline
                        }
                    drawRoundRect(
                        color = strokeColor,
                        topLeft = Offset(sw / 2f, sw / 2f),
                        size = Size(size.width - sw, size.height - sw),
                        cornerRadius = cr,
                        style = Stroke(sw),
                    )
                }
                .clickable(
                    enabled = enabled,
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onClick()
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            if (confirmed) {
                ComfortVectorIcon(kind = ComfortIconKind.Check, tint = ink, size = 17.dp)
            } else if (loading) {
                GooeyLoadingDrops(tint = ink)
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GooeyLoadingDrops(tint: Color) {
    val reducedMotion = rememberReducedMotion()
    val phase =
        if (!reducedMotion) {
            val inf = rememberInfiniteTransition(label = "gooeyLoad")
            inf.animateFloat(
                    initialValue = 0f,
                    targetValue = (2.0 * PI).toFloat(),
                    animationSpec =
                        infiniteRepeatable(
                            animation = tween(1100, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart,
                        ),
                    label = "gooPhase",
                )
                .value
        } else {
            0.6f
        }
    val shader =
        remember {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { RuntimeShader(GOOEY_METABALL_PILL_AGSL) }.getOrNull()
            } else {
                null
            }
        }
    val paint = remember { Paint() }
    Canvas(Modifier.width(26.dp).height(14.dp).clearAndSetSemantics {}) {
        val mid = size.width * 0.5f
        val swing = size.width * 0.28f
        val lead = mid + sin(phase) * swing
        val trail = mid + sin(phase - 0.85f) * swing
        val distNorm = (abs(lead - trail) / (swing * 1.6f)).coerceIn(0f, 1f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
            shader.setFloatUniform("resolution", size.width, size.height)
            shader.setFloatUniform("leadX", lead)
            shader.setFloatUniform("trailX", trail)
            shader.setFloatUniform("pillWidth", size.height * 0.85f)
            shader.setFloatUniform("stretch", distNorm)
            shader.setFloatUniform("fillColor", tint.red, tint.green, tint.blue, 1f)
            shader.setFloatUniform("rimColor", tint.red, tint.green, tint.blue, 0f)
            paint.asFrameworkPaint().shader = shader
            drawIntoCanvas { canvas ->
                canvas.drawRect(0f, 0f, size.width, size.height, paint)
            }
        } else {
            drawCircle(tint, size.height * 0.30f, Offset(lead, size.height * 0.5f))
            drawCircle(tint.copy(alpha = 0.7f), size.height * 0.22f, Offset(trail, size.height * 0.5f))
        }
    }
}

// ---------------------------------------------------------------------------
// Floating Dock: Liquid Glass Outer Shell + AGSL Gooey Metaball Active Pill
// ---------------------------------------------------------------------------

@Composable
internal fun LiquidNavigationDock(
    tabs: List<String>,
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalComfortTokens.current
    val haptic = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val density = LocalDensity.current

    val gooShader =
        remember {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { RuntimeShader(GOOEY_METABALL_PILL_AGSL) }.getOrNull()
            } else {
                null
            }
        }
    val gooPaint = remember { Paint() }

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        LiquidGlassSurface(
            modifier = Modifier.fillMaxWidth().height(62.dp),
            cornerRadius = 24.dp,
            elevated = true,
            elevationShadow = 14.dp,
        ) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 6.dp)
            ) {
                val count = tabs.size.coerceAtLeast(1)
                val targetSlot = selectedIndex.coerceIn(0, count - 1).toFloat()
                // Fast spring leads, slower spring trails -> real viscous gooey bridge between tabs!
                val leadSlotState =
                    animateFloatAsState(
                        targetValue = targetSlot,
                        animationSpec =
                            if (reducedMotion) tween(1)
                            else spring(dampingRatio = 0.80f, stiffness = 420f),
                        label = "gooLeadSlot",
                    )
                val trailSlotState =
                    animateFloatAsState(
                        targetValue = targetSlot,
                        animationSpec =
                            if (reducedMotion) tween(1)
                            else spring(dampingRatio = 0.76f, stiffness = 210f),
                        label = "gooTrailSlot",
                    )

                // Analytical AGSL Gooey Metaball indicator layer (zero recomposition during glide)
                val pillFill = tokens.textPrimary
                val pillRim = if (tokens.dark) Color(0x44FFFFFF) else Color(0x22000000)
                Box(
                    modifier =
                        Modifier.fillMaxSize().drawBehind {
                            val slotW = size.width / count
                            val leadX = (leadSlotState.value + 0.5f) * slotW
                            val trailX = (trailSlotState.value + 0.5f) * slotW
                            val stretch =
                                (abs(leadX - trailX) / slotW.coerceAtLeast(1f)).coerceIn(0f, 1f)
                            if (
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    gooShader != null &&
                                    size.width > 2f &&
                                    size.height > 2f
                            ) {
                                gooShader.setFloatUniform("resolution", size.width, size.height)
                                gooShader.setFloatUniform("leadX", leadX)
                                gooShader.setFloatUniform("trailX", trailX)
                                gooShader.setFloatUniform("pillWidth", slotW - 4f)
                                gooShader.setFloatUniform("stretch", stretch)
                                gooShader.setFloatUniform(
                                    "fillColor",
                                    pillFill.red,
                                    pillFill.green,
                                    pillFill.blue,
                                    1f,
                                )
                                gooShader.setFloatUniform(
                                    "rimColor",
                                    pillRim.red,
                                    pillRim.green,
                                    pillRim.blue,
                                    pillRim.alpha,
                                )
                                gooPaint.asFrameworkPaint().shader = gooShader
                                drawIntoCanvas { canvas ->
                                    canvas.drawRect(0f, 0f, size.width, size.height, gooPaint)
                                }
                            } else {
                                val r = with(density) { 18.dp.toPx() }
                                drawRoundRect(
                                    color = pillFill,
                                    topLeft = Offset(leadX - slotW * 0.5f + 2f, 2f),
                                    size = Size(slotW - 4f, size.height - 4f),
                                    cornerRadius = CornerRadius(r, r),
                                )
                            }
                        }
                )

                Row(modifier = Modifier.fillMaxSize()) {
                    tabs.forEachIndexed { index, tab ->
                        val isSelected = index == selectedIndex
                        val tint by
                            animateColorAsState(
                                targetValue =
                                    if (isSelected) tokens.canvasBg else tokens.textSecondary,
                                animationSpec = tween(150),
                                label = "tabTint",
                            )
                        Column(
                            modifier =
                                Modifier.weight(1f)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(18.dp))
                                    .semantics {
                                        role = Role.Tab
                                        this.selected = isSelected
                                    }
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = {
                                            if (!isSelected) {
                                                haptic.performHapticFeedback(
                                                    HapticFeedbackType.TextHandleMove
                                                )
                                            }
                                            onSelect(index)
                                        },
                                    ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            CompositionLocalProvider(LocalContentColor provides tint) {
                                ComfortVectorIcon(
                                    kind =
                                        when (tab) {
                                            "map" -> ComfortIconKind.Map
                                            "sport" -> ComfortIconKind.Sport
                                            "friends" -> ComfortIconKind.Friends
                                            "places" -> ComfortIconKind.Places
                                            else -> ComfortIconKind.Settings
                                        },
                                    tint = tint,
                                    size = 19.dp,
                                    filled = isSelected,
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = labels[index],
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = tint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Risograph Sun Stamp Badge (Terracotta Sun Dot on Horizon Arc)
// ---------------------------------------------------------------------------

@Composable
internal fun SolarCompassBadge(epoch: Long, modifier: Modifier = Modifier) {
    val tokens = LocalComfortTokens.current
    val solar = remember(epoch) { sun(Point(74.6037, 42.8757), epoch) }
    val altitudeDeg = remember(solar) { (atan(solar.slope) * 180.0 / PI).toFloat() }
    val isDaylight = altitudeDeg > 0.5f
    val arcProgress = remember(solar) { ((1.0 - solar.east) * 0.5).toFloat().coerceIn(0.08f, 0.92f) }
    val animProgress by
        animateFloatAsState(
            targetValue = arcProgress,
            animationSpec = tween(260),
            label = "solarArcProgress",
        )

    Row(
        modifier =
            modifier
                .clip(RoundedCornerShape(8.dp))
                .background(if (tokens.dark) Color(0x18F3EFE6) else Color(0xA8FAF8F3))
                .drawBehind {
                    val cr = CornerRadius(8.dp.toPx(), 8.dp.toPx())
                    drawRoundRect(
                        color = tokens.hairline,
                        cornerRadius = cr,
                        style = Stroke(0.9.dp.toPx()),
                    )
                }
                .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Canvas(Modifier.size(16.dp).clearAndSetSemantics {}) {
            val cx = size.width / 2f
            val cy = size.height * 0.72f
            val r = size.width * 0.36f
            drawArc(
                color = tokens.textMuted.copy(alpha = 0.60f),
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round),
            )
            if (isDaylight) {
                val angleRad = PI - (0.08 + animProgress * 0.84) * PI
                val sx = cx + (r * cos(angleRad)).toFloat()
                val sy = cy - (r * sin(angleRad)).toFloat()
                drawCircle(color = tokens.warmSun, radius = 2.6.dp.toPx(), center = Offset(sx, sy))
            } else {
                drawCircle(
                    color = tokens.textSecondary,
                    radius = 2.2.dp.toPx(),
                    center = Offset(cx, size.height * 0.38f),
                )
            }
        }
        Text(
            text = if (isDaylight) "Бишкек · ${altitudeDeg.roundToInt()}°" else "Бишкек · ночь",
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = tokens.textSecondary,
            maxLines = 1,
        )
    }
}

// ---------------------------------------------------------------------------
// Halftone Dot Shade Meter (Fusing Large Dots in Shade -> Fine Dots in Sun)
// ---------------------------------------------------------------------------

@Composable
internal fun ShadeProgressBar(
    shadeFraction: Float,
    unknown: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalComfortTokens.current
    val animatedFill by
        animateFloatAsState(
            targetValue = if (unknown) 0f else shadeFraction.coerceIn(0f, 1f),
            animationSpec = tween(260),
            label = "shadeMeterFill",
        )
    Canvas(
        modifier =
            modifier
                .fillMaxWidth()
                .height(10.dp)
                .clearAndSetSemantics {}
    ) {
        val count = 18
        val step = size.width / count
        val cy = size.height * 0.5f
        val maxR = (step * 0.44f).coerceAtMost(size.height * 0.45f)
        val idleColor = if (tokens.dark) Color(0x36F3EFE6) else Color(0x28161513)

        for (i in 0 until count) {
            val pos = (i + 0.5f) / count
            val cx = (i + 0.5f) * step
            if (unknown) {
                drawCircle(color = idleColor, radius = maxR * 0.32f, center = Offset(cx, cy))
            } else if (pos <= animatedFill) {
                // Dense ink dots fuse with tiny connecting bridge inside the shaded portion
                drawCircle(color = accent, radius = maxR, center = Offset(cx, cy))
                if (i + 1 < count && ((i + 1.5f) / count) <= animatedFill) {
                    drawLine(
                        color = accent,
                        start = Offset(cx, cy),
                        end = Offset(cx + step, cy),
                        strokeWidth = maxR * 1.15f,
                    )
                }
            } else {
                // Halftone falloff dot right at the transition edge
                val edgeProx = (1f - (pos - animatedFill) * 8f).coerceIn(0f, 1f)
                val r = maxR * (0.30f + 0.36f * edgeProx)
                val col = if (edgeProx > 0.25f) accent.copy(alpha = 0.55f) else idleColor
                drawCircle(color = col, radius = r, center = Offset(cx, cy))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Unified Vector Icon Set (1.65dp clean industrial print icons)
// ---------------------------------------------------------------------------

internal enum class ComfortIconKind {
    Map,
    Sport,
    Friends,
    Places,
    Settings,
    Swap,
    Clock,
    Chevron,
    ZoomIn,
    ZoomOut,
    Recenter,
    Search,
    Pin,
    Check,
    Trash,
    ShoppingBag,
    Refresh,
    ArrowBack,
    Moon,
    Sun,
    ArrowForward,
}

@Composable
internal fun ComfortVectorIcon(
    kind: ComfortIconKind,
    tint: Color = LocalContentColor.current,
    size: Dp = 20.dp,
    filled: Boolean = false,
    rotationDeg: Float = 0f,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier =
            modifier
                .size(size)
                .graphicsLayer { rotationZ = rotationDeg }
                .clearAndSetSemantics {}
    ) {
        val s = this.size.width / 24f
        val sw = 1.65.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun pt(x: Float, y: Float) = Offset(x * s, y * s)
        fun seg(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(tint, pt(x1, y1), pt(x2, y2), sw, cap = StrokeCap.Round)

        when (kind) {
            ComfortIconKind.Map -> {
                val folded =
                    Path().apply {
                        moveTo(3 * s, 6 * s)
                        lineTo(9 * s, 3.5f * s)
                        lineTo(15 * s, 6 * s)
                        lineTo(21 * s, 3.5f * s)
                        lineTo(21 * s, 18 * s)
                        lineTo(15 * s, 20.5f * s)
                        lineTo(9 * s, 18 * s)
                        lineTo(3 * s, 20.5f * s)
                        close()
                    }
                if (filled) drawPath(folded, tint.copy(alpha = 0.14f))
                drawPath(folded, tint, style = stroke)
                seg(9f, 3.5f, 9f, 18f)
                seg(15f, 6f, 15f, 20.5f)
            }
            ComfortIconKind.Places -> {
                val pin =
                    Path().apply {
                        moveTo(12 * s, 21.2f * s)
                        cubicTo(12 * s, 21.2f * s, 19 * s, 14.5f * s, 19 * s, 9.8f * s)
                        cubicTo(19 * s, 5.9f * s, 15.9f * s, 3 * s, 12 * s, 3 * s)
                        cubicTo(8.1f * s, 3 * s, 5 * s, 5.9f * s, 5 * s, 9.8f * s)
                        cubicTo(5 * s, 14.5f * s, 12 * s, 21.2f * s, 12 * s, 21.2f * s)
                        close()
                    }
                if (filled) drawPath(pin, tint.copy(alpha = 0.14f))
                drawPath(pin, tint, style = stroke)
                drawCircle(tint, 2.5f * s, pt(12f, 9.8f), style = stroke)
                if (filled) drawCircle(tint, 1.3f * s, pt(12f, 9.8f))
            }
            ComfortIconKind.Settings -> {
                seg(4f, 6.5f, 20f, 6.5f)
                seg(4f, 12f, 20f, 12f)
                seg(4f, 17.5f, 20f, 17.5f)
                val bg = if (filled) tint else Color.Transparent
                drawCircle(tint, 2.3f * s, pt(9f, 6.5f), style = stroke)
                drawCircle(tint, 2.3f * s, pt(15.5f, 12f), style = stroke)
                drawCircle(tint, 2.3f * s, pt(10.5f, 17.5f), style = stroke)
                if (filled) {
                    drawCircle(bg, 1.3f * s, pt(9f, 6.5f))
                    drawCircle(bg, 1.3f * s, pt(15.5f, 12f))
                    drawCircle(bg, 1.3f * s, pt(10.5f, 17.5f))
                }
            }
            ComfortIconKind.Swap -> {
                seg(8f, 5f, 8f, 19f)
                seg(5f, 8f, 8f, 5f)
                seg(11f, 8f, 8f, 5f)
                seg(16f, 19f, 16f, 5f)
                seg(13f, 16f, 16f, 19f)
                seg(19f, 16f, 16f, 19f)
            }
            ComfortIconKind.Clock -> {
                drawCircle(tint, 8.5f * s, pt(12f, 12f), style = stroke)
                seg(12f, 7.5f, 12f, 12f)
                seg(12f, 12f, 15.5f, 13.8f)
            }
            ComfortIconKind.Chevron -> {
                val p =
                    Path().apply {
                        moveTo(6.5f * s, 9.5f * s)
                        lineTo(12f * s, 15f * s)
                        lineTo(17.5f * s, 9.5f * s)
                    }
                drawPath(p, tint, style = stroke)
            }
            ComfortIconKind.ZoomIn -> {
                seg(12f, 6f, 12f, 18f)
                seg(6f, 12f, 18f, 12f)
            }
            ComfortIconKind.ZoomOut -> {
                seg(6f, 12f, 18f, 12f)
            }
            ComfortIconKind.Recenter -> {
                drawCircle(tint, 5.5f * s, pt(12f, 12f), style = stroke)
                drawCircle(tint, 1.8f * s, pt(12f, 12f))
                seg(12f, 3f, 12f, 5.5f)
                seg(12f, 18.5f, 12f, 21f)
                seg(3f, 12f, 5.5f, 12f)
                seg(18.5f, 12f, 21f, 12f)
            }
            ComfortIconKind.Search -> {
                drawCircle(tint, 6.8f * s, pt(10.8f, 10.8f), style = stroke)
                seg(16f, 16f, 20.5f, 20.5f)
            }
            ComfortIconKind.Pin -> {
                drawCircle(tint, 5.8f * s, pt(12f, 10f), style = stroke)
                drawCircle(tint, 1.8f * s, pt(12f, 10f))
                seg(7.6f, 14.2f, 12f, 20.5f)
                seg(16.4f, 14.2f, 12f, 20.5f)
            }
            ComfortIconKind.Check -> {
                val p =
                    Path().apply {
                        moveTo(5.5f * s, 12.5f * s)
                        lineTo(10f * s, 17f * s)
                        lineTo(18.8f * s, 7.5f * s)
                    }
                drawPath(p, tint, style = stroke)
            }
            ComfortIconKind.Trash -> {
                seg(5f, 7f, 19f, 7f)
                seg(9f, 4.5f, 15f, 4.5f)
                val body =
                    Path().apply {
                        moveTo(7f * s, 7f * s)
                        lineTo(8f * s, 19.5f * s)
                        lineTo(16f * s, 19.5f * s)
                        lineTo(17f * s, 7f * s)
                    }
                drawPath(body, tint, style = stroke)
                seg(10.5f, 10.5f, 10.5f, 16f)
                seg(13.5f, 10.5f, 13.5f, 16f)
            }
            ComfortIconKind.ShoppingBag -> {
                drawRoundRect(
                    color = tint,
                    topLeft = pt(5f, 8.5f),
                    size = Size(14f * s, 12f * s),
                    cornerRadius = CornerRadius(2.5f * s, 2.5f * s),
                    style = stroke,
                )
                drawArc(
                    color = tint,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = pt(8.5f, 4f),
                    size = Size(7f * s, 8.5f * s),
                    style = stroke,
                )
            }
            ComfortIconKind.Refresh -> {
                drawArc(
                    color = tint,
                    startAngle = 35f,
                    sweepAngle = 290f,
                    useCenter = false,
                    topLeft = pt(4.5f, 4.5f),
                    size = Size(15f * s, 15f * s),
                    style = stroke,
                )
                seg(18.5f, 5f, 19f, 9.5f)
                seg(14.5f, 9f, 19f, 9.5f)
            }
            ComfortIconKind.ArrowBack -> {
                seg(19f, 12f, 5.5f, 12f)
                seg(11f, 6.5f, 5.5f, 12f)
                seg(11f, 17.5f, 5.5f, 12f)
            }
            ComfortIconKind.ArrowForward -> {
                seg(8.5f, 6.5f, 14.5f, 12f)
                seg(14.5f, 12f, 8.5f, 17.5f)
            }
            ComfortIconKind.Moon -> {
                val p =
                    Path().apply {
                        moveTo(18.5f * s, 14.5f * s)
                        cubicTo(17.2f * s, 18.2f * s, 13.5f * s, 20.4f * s, 9.5f * s, 19.5f * s)
                        cubicTo(5.6f * s, 18.6f * s, 3.2f * s, 14.6f * s, 4.2f * s, 10.7f * s)
                        cubicTo(5f * s, 7.4f * s, 7.8f * s, 5.1f * s, 11f * s, 4.8f * s)
                        cubicTo(9.2f * s, 8.2f * s, 10.6f * s, 12.6f * s, 14.1f * s, 14.2f * s)
                        cubicTo(15.5f * s, 14.8f * s, 17.1f * s, 14.9f * s, 18.5f * s, 14.5f * s)
                        close()
                    }
                drawPath(p, tint, style = stroke)
            }
            ComfortIconKind.Sun -> {
                drawCircle(tint, 4.2f * s, pt(12f, 12f), style = stroke)
                for (i in 0 until 8) {
                    val a = i * (PI / 4.0)
                    seg(
                        (12 + 6.8 * cos(a)).toFloat(),
                        (12 + 6.8 * sin(a)).toFloat(),
                        (12 + 9.0 * cos(a)).toFloat(),
                        (12 + 9.0 * sin(a)).toFloat(),
                    )
                }
            }
            ComfortIconKind.Sport -> {
                val p =
                    Path().apply {
                        moveTo(3.5f * s, 13f * s)
                        lineTo(7.5f * s, 13f * s)
                        lineTo(10f * s, 6.5f * s)
                        lineTo(13.5f * s, 17.5f * s)
                        lineTo(16.2f * s, 11.5f * s)
                        lineTo(20.5f * s, 11.5f * s)
                    }
                drawPath(p, tint, style = stroke)
            }
            ComfortIconKind.Friends -> {
                drawCircle(tint, 3.2f * s, pt(9f, 8.2f), style = stroke)
                val body1 =
                    Path().apply {
                        moveTo(3.8f * s, 18.5f * s)
                        cubicTo(4.2f * s, 14.5f * s, 6.8f * s, 13.5f * s, 9f * s, 13.5f * s)
                        cubicTo(11.2f * s, 13.5f * s, 13.8f * s, 14.5f * s, 14.2f * s, 18.5f * s)
                    }
                drawPath(body1, tint, style = stroke)
                drawCircle(tint, 2.5f * s, pt(16.2f, 9.2f), style = stroke)
                val body2 =
                    Path().apply {
                        moveTo(14.5f * s, 14.2f * s)
                        cubicTo(16.5f * s, 13.9f * s, 19.2f * s, 14.9f * s, 20f * s, 18.2f * s)
                    }
                drawPath(body2, tint, style = stroke)
            }
        }
    }
}
