package kg.comfort.path

import android.view.View
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint
import org.maplibre.geojson.Polygon

private const val MAP_STYLES = "https://tiles.openfreemap.org/styles/"

@Stable
internal class CameraHolder(
    var lat: Double = 42.875,
    var lon: Double = 74.604,
    var zoom: Double = 14.0,
    var bearing: Double = 0.0,
    var tilt: Double = 0.0,
) {
    companion object {
        val Saver: Saver<CameraHolder, DoubleArray> =
            Saver(
                save = { doubleArrayOf(it.lat, it.lon, it.zoom, it.bearing, it.tilt) },
                restore = {
                    if (it.size >= 5) CameraHolder(it[0], it[1], it[2], it[3], it[4])
                    else CameraHolder()
                },
            )
    }
}

@Composable
internal fun rememberCameraHolder(): CameraHolder =
    rememberSaveable(saver = CameraHolder.Saver) { CameraHolder() }

@Composable
internal fun CityMap(
    from: Hit,
    to: Hit,
    fastPoints: List<Point>?,
    shadePoints: List<Point>?,
    selectedIsFast: Boolean,
    dark: Boolean,
    darkReady: Boolean,
    camera: CameraHolder,
    fitRoute: Boolean,
    topInset: Int,
    bottomInset: Int = 0,
    onFit: () -> Unit,
    onPoint: (Point) -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentPointCallback by rememberUpdatedState(onPoint)
    val currentOnFit by rememberUpdatedState(onFit)
    val mapView =
        remember(context) {
            MapView(context).apply {
                onCreate(null)
                setMaximumFps(120)
            }
        }
    var map by remember(mapView) { mutableStateOf<MapLibreMap?>(null) }
    var style by remember(mapView) { mutableStateOf<Style?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var mapHeight by remember { mutableIntStateOf(0) }
    val disposedRef = remember(mapView) { booleanArrayOf(false) }
    val styleTokenRef = remember(mapView) { intArrayOf(0) }
    val fastOnTopRef = remember(mapView) { arrayOf<Any?>(null, false) }
    val initialLogoLeftRef = remember(mapView) { intArrayOf(-1, -1) }
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()
    val fitPadding = with(density) { 32.dp.roundToPx() }

    DisposableEffect(mapView, lifecycle) {
        disposedRef[0] = false
        val firstRendered =
            object : MapView.OnDidFinishRenderingFrameListener {
                override fun onDidFinishRenderingFrame(
                    fully: Boolean,
                    encoding: Double,
                    rendering: Double,
                ) {
                    if (!disposedRef[0] && fully && style != null) {
                        android.os.Trace.beginSection("Map first complete frame")
                        android.os.Trace.endSection()
                        mapView.removeOnDidFinishRenderingFrameListener(this)
                    }
                }
            }
        val fail = MapView.OnDidFailLoadingMapListener { if (!disposedRef[0]) failed = true }
        val observer =
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = mapView.onStart()

                override fun onResume(owner: LifecycleOwner) = mapView.onResume()

                override fun onPause(owner: LifecycleOwner) = mapView.onPause()

                override fun onStop(owner: LifecycleOwner) = mapView.onStop()
            }
        mapView.addOnDidFailLoadingMapListener(fail)
        mapView.addOnDidFinishRenderingFrameListener(firstRendered)
        lifecycle.addObserver(observer)
        mapView.getMapAsync { instance ->
            if (!disposedRef[0]) {
                instance.cameraPosition =
                    CameraPosition.Builder()
                        .target(LatLng(camera.lat, camera.lon))
                        .zoom(camera.zoom)
                        .bearing(camera.bearing)
                        .tilt(camera.tilt)
                        .build()
                instance.addOnCameraIdleListener {
                    val position = instance.cameraPosition
                    val target = position.target
                    if (target != null) {
                        camera.lat = target.latitude
                        camera.lon = target.longitude
                        camera.zoom = position.zoom
                        camera.bearing = position.bearing
                        camera.tilt = position.tilt
                    }
                }
                instance.addOnMapClickListener {
                    if (style == null || failed) return@addOnMapClickListener false
                    currentPointCallback(Point(it.longitude, it.latitude))
                    true
                }
                if (initialLogoLeftRef[0] < 0) {
                    initialLogoLeftRef[0] = instance.uiSettings.logoMarginLeft
                    initialLogoLeftRef[1] = instance.uiSettings.attributionMarginLeft
                }
                map = instance
            }
        }
        onDispose {
            map?.cameraPosition?.let { position ->
                val target = position.target
                if (target != null) {
                    camera.lat = target.latitude
                    camera.lon = target.longitude
                    camera.zoom = position.zoom
                    camera.bearing = position.bearing
                    camera.tilt = position.tilt
                }
            }
            disposedRef[0] = true
            styleTokenRef[0]++
            mapView.removeOnDidFailLoadingMapListener(fail)
            mapView.removeOnDidFinishRenderingFrameListener(firstRendered)
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(map, retry, dark, darkReady) {
        if (!darkReady) return@LaunchedEffect
        val instance = map ?: return@LaunchedEffect
        val token = ++styleTokenRef[0]
        style = null
        failed = false
        instance.setStyle(MAP_STYLES + if (dark) "dark" else "liberty") { loaded ->
            if (disposedRef[0] || styleTokenRef[0] != token) return@setStyle
            loaded.addSource(GeoJsonSource("coverage-outside", COVERAGE_OUTSIDE_FEATURE))
            loaded.addLayer(
                FillLayer("coverage-outside-fill", "coverage-outside")
                    .withProperties(
                        fillColor(if (dark) "#070809" else "#121416"),
                        fillOpacity(if (dark) 0.34f else 0.12f),
                    )
            )
            loaded.addSource(GeoJsonSource("coverage-border", COVERAGE_BORDER_FEATURE))
            loaded.addLayer(
                LineLayer("coverage-border-line", "coverage-border")
                    .withProperties(
                        lineColor(if (dark) "#8c9196" else "#6b7075"),
                        lineWidth(1.8f),
                        lineOpacity(0.75f),
                        lineDasharray(arrayOf(4f, 3f)),
                    )
            )
            loaded.addSource(GeoJsonSource("fast"))
            loaded.addSource(GeoJsonSource("shade"))
            loaded.addLayer(routeLayer("fast", "fast-outline"))
            loaded.addLayer(routeLayer("fast", "fast-line"))
            loaded.addLayer(routeLayer("shade", "shade-outline"))
            loaded.addLayer(routeLayer("shade", "shade-line"))
            val ink = "#d94e28"
            val ground = if (dark) "#10100f" else "#f4f1ea"
            val originFill = if (dark) "#f3efe6" else "#161513"
            loaded.addSource(GeoJsonSource("origin"))
            loaded.addLayer(
                CircleLayer("origin-dot", "origin")
                    .withProperties(
                        circleRadius(6f),
                        circleColor(originFill),
                        circleStrokeColor(ground),
                        circleStrokeWidth(2.4f),
                    )
            )
            loaded.addSource(GeoJsonSource("destination"))
            loaded.addLayer(
                CircleLayer("destination-dot", "destination")
                    .withProperties(
                        circleRadius(6.8f),
                        circleColor(ground),
                        circleStrokeColor(ink),
                        circleStrokeWidth(2.8f),
                    )
            )
            android.os.Trace.beginSection("Map style ready")
            style = loaded
            failed = false
            android.os.Trace.endSection()
        }
        delay(12000)
        if (!disposedRef[0] && styleTokenRef[0] == token && style == null) failed = true
    }

    LaunchedEffect(style, from.point, to.point) {
        val activeStyle = style ?: return@LaunchedEffect
        if (disposedRef[0] || !activeStyle.isFullyLoaded) return@LaunchedEffect
        activeStyle
            .getSourceAs<GeoJsonSource>("origin")
            ?.setGeoJson(GeoPoint.fromLngLat(from.point.lon, from.point.lat))
        activeStyle
            .getSourceAs<GeoJsonSource>("destination")
            ?.setGeoJson(GeoPoint.fromLngLat(to.point.lon, to.point.lat))
    }

    LaunchedEffect(style, fastPoints, shadePoints) {
        val activeStyle = style ?: return@LaunchedEffect
        val totalPoints = (fastPoints?.size ?: 0) + (shadePoints?.size ?: 0)
        val (fastGeo, shadeGeo) =
            if (totalPoints <= 512) {
                geometry(fastPoints) to geometry(shadePoints)
            } else {
                withContext(Dispatchers.Default) {
                    geometry(fastPoints) to geometry(shadePoints)
                }
            }
        withContext(Dispatchers.Main.immediate) {
            if (disposedRef[0] || style !== activeStyle || !activeStyle.isFullyLoaded) {
                return@withContext
            }
            activeStyle.getSourceAs<GeoJsonSource>("fast")?.setGeoJson(fastGeo)
            activeStyle.getSourceAs<GeoJsonSource>("shade")?.setGeoJson(shadeGeo)
        }
    }

    LaunchedEffect(
        map,
        from.point,
        to.point,
        fastPoints,
        shadePoints,
        fitRoute,
        topInset,
        bottomInset,
        mapHeight,
    ) {
        val instance = map ?: return@LaunchedEffect
        val safeBottom = bottomInset.coerceAtMost((mapHeight - topInset - 3 * fitPadding).coerceAtLeast(0))
        if (
            !fitRoute ||
                fastPoints.isNullOrEmpty() ||
                topInset <= 0 ||
                mapHeight <= topInset + safeBottom + 2 * fitPadding
        ) {
            return@LaunchedEffect
        }
        withFrameNanos {}
        var minLat = minOf(from.point.lat, to.point.lat)
        var maxLat = maxOf(from.point.lat, to.point.lat)
        var minLon = minOf(from.point.lon, to.point.lon)
        var maxLon = maxOf(from.point.lon, to.point.lon)
        fun expand(pts: List<Point>?) {
            if (pts == null) return
            for (p in pts) {
                if (p.lat < minLat) minLat = p.lat
                if (p.lat > maxLat) maxLat = p.lat
                if (p.lon < minLon) minLon = p.lon
                if (p.lon > maxLon) maxLon = p.lon
            }
        }
        expand(fastPoints)
        expand(shadePoints)
        if (maxLat - minLat < 1e-6 && maxLon - minLon < 1e-6) {
            currentOnFit()
            return@LaunchedEffect
        }
        val bounds = LatLngBounds.from(maxLat, maxLon, minLat, minLon)
        val cameraUpdate =
            CameraUpdateFactory.newLatLngBounds(
                bounds,
                fitPadding,
                topInset + fitPadding,
                fitPadding,
                safeBottom + fitPadding,
            )
        if (reducedMotion) {
            instance.moveCamera(cameraUpdate)
        } else {
            instance.animateCamera(cameraUpdate, 420)
        }
        currentOnFit()
    }

    LaunchedEffect(map, topInset, bottomInset, mapHeight) {
        val instance = map ?: return@LaunchedEffect
        if (mapHeight <= 0) return@LaunchedEffect
        val margin12 = with(density) { 12.dp.roundToPx() }
        val margin16 = with(density) { 16.dp.roundToPx() }
        val minTopClearance = with(density) { 40.dp.roundToPx() }
        val maxBottom = (mapHeight - topInset - minTopClearance).coerceAtLeast(margin12)
        val desiredBottom = (bottomInset + margin12).coerceIn(margin12, maxBottom)
        val logoLeft = if (initialLogoLeftRef[0] >= 0) initialLogoLeftRef[0] else margin16
        val attrLeft =
            if (initialLogoLeftRef[1] >= 0) initialLogoLeftRef[1]
            else logoLeft + with(density) { 92.dp.roundToPx() }
        instance.uiSettings.setLogoMargins(logoLeft, 0, 0, desiredBottom)
        instance.uiSettings.setAttributionMargins(attrLeft, 0, 0, desiredBottom)
    }

    val hasFast = fastPoints != null
    val hasShade = shadePoints != null
    LaunchedEffect(style, selectedIsFast, hasFast, hasShade, dark) {
        val activeStyle = style ?: return@LaunchedEffect
        if (disposedRef[0] || !activeStyle.isFullyLoaded) return@LaunchedEffect
        val outlineColor = if (dark) Color(0xff101213).toArgb() else Color.White.toArgb()

        val fastActive = hasFast && (selectedIsFast || !hasShade)
        val shadeActive = hasShade && !selectedIsFast
        val wantFastOnTop = fastActive
        val sameStyle = fastOnTopRef[0] === activeStyle
        val currentlyFastOnTop = sameStyle && (fastOnTopRef[1] as Boolean)
        if (!sameStyle || currentlyFastOnTop != wantFastOnTop) {
            if (wantFastOnTop) {
                bringRouteToFront(activeStyle, "fast")
            } else if (sameStyle) {
                bringRouteToFront(activeStyle, "shade")
            }
            fastOnTopRef[0] = activeStyle
            fastOnTopRef[1] = wantFastOnTop
        }

        activeStyle
            .getLayerAs<LineLayer>("fast-line")
            ?.setProperties(
                lineColor(routeAccent(shaded = false, dark = dark).toArgb()),
                lineWidth(if (fastActive) 5f else 3f),
                lineOpacity(if (fastActive) 1f else 0.55f),
            )
        activeStyle
            .getLayerAs<LineLayer>("fast-outline")
            ?.setProperties(
                lineColor(outlineColor),
                lineWidth(if (fastActive) 8f else 0f),
            )

        activeStyle
            .getLayerAs<LineLayer>("shade-line")
            ?.setProperties(
                lineColor(routeAccent(shaded = true, dark = dark).toArgb()),
                lineWidth(if (shadeActive) 5f else 3f),
                lineOpacity(if (shadeActive) 1f else 0.55f),
            )
        activeStyle
            .getLayerAs<LineLayer>("shade-outline")
            ?.setProperties(
                lineColor(outlineColor),
                lineWidth(if (shadeActive) 8f else 0f),
            )
    }

    val isUnavailable = style == null || failed
    val tokens = LocalComfortTokens.current
    val availableGapDp =
        if (mapHeight > 0) with(density) { (mapHeight - topInset - bottomInset).coerceAtLeast(0).toDp() }
        else 320.dp
    val compactHorizontalControls = availableGapDp < 168.dp
    val controlsHeightDp = if (compactHorizontalControls) 44.dp else 146.dp
    val maxSafeBottomDp =
        if (mapHeight > 0) {
            with(density) { (mapHeight - topInset).coerceAtLeast(0).toDp() } - controlsHeightDp - 8.dp
        } else {
            with(density) { bottomInset.toDp() } + 12.dp
        }
    val targetControlsBottomDp =
        (with(density) { bottomInset.toDp() } + if (compactHorizontalControls) 10.dp else 12.dp)
            .coerceAtMost(maxSafeBottomDp.coerceAtLeast(0.dp))
    val controlsBottomDp by
        animateDpAsState(
            targetValue = targetControlsBottomDp,
            animationSpec =
                if (reducedMotion) spring(stiffness = Spring.StiffnessHigh)
                else spring(dampingRatio = 0.84f, stiffness = Spring.StiffnessMediumLow),
            label = "mapControlsBottom",
        )
    Box(modifier) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize().onSizeChanged { mapHeight = it.height },
            update = { view ->
                val target =
                    if (isUnavailable) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                if (view.importantForAccessibility != target) {
                    view.importantForAccessibility = target
                }
            },
        )
        if (isUnavailable) {
            AtmosphericBackdrop(Modifier.matchParentSize())
        }
        if (!isUnavailable && availableGapDp >= 52.dp) {
            val zoomInAction: () -> Unit = {
                val u = CameraUpdateFactory.zoomIn()
                if (reducedMotion) map?.moveCamera(u) else map?.animateCamera(u, 260)
            }
            val zoomOutAction: () -> Unit = {
                val u = CameraUpdateFactory.zoomOut()
                if (reducedMotion) map?.moveCamera(u) else map?.animateCamera(u, 260)
            }
            val recenterAction: () -> Unit = {
                val u = CameraUpdateFactory.newLatLngZoom(LatLng(42.875, 74.604), 14.0)
                if (reducedMotion) map?.moveCamera(u) else map?.animateCamera(u, 380)
            }
            LiquidGlassSurface(
                modifier =
                    Modifier.align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = controlsBottomDp),
                cornerRadius = if (compactHorizontalControls) 18.dp else 20.dp,
                elevated = true,
                elevationShadow = 14.dp,
            ) {
                if (compactHorizontalControls) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MapControl(ComfortIconKind.ZoomIn, "Приблизить", 44.dp, zoomInAction)
                        Box(Modifier.width(1.dp).height(22.dp).background(tokens.hairline))
                        MapControl(ComfortIconKind.ZoomOut, "Отдалить", 44.dp, zoomOutAction)
                        Box(Modifier.width(1.dp).height(22.dp).background(tokens.hairline))
                        MapControl(
                            ComfortIconKind.Recenter,
                            "Вернуть центр карты",
                            44.dp,
                            recenterAction,
                        )
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        MapControl(ComfortIconKind.ZoomIn, "Приблизить", 48.dp, zoomInAction)
                        Box(Modifier.width(26.dp).height(1.dp).background(tokens.hairline))
                        MapControl(ComfortIconKind.ZoomOut, "Отдалить", 48.dp, zoomOutAction)
                        Box(Modifier.width(26.dp).height(1.dp).background(tokens.hairline))
                        MapControl(
                            ComfortIconKind.Recenter,
                            "Вернуть центр карты",
                            48.dp,
                            recenterAction,
                        )
                    }
                }
            }
        }
        if (failed) {
            LiquidGlassSurface(
                modifier = Modifier.align(Alignment.Center).padding(16.dp),
                cornerRadius = 18.dp,
                elevated = true,
            ) {
                TextButton(
                    onClick = { retry++ },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        "Карта недоступна · повторить",
                        color = tokens.textPrimary,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun MapControl(
    icon: ComfortIconKind,
    label: String,
    buttonSize: Dp = 48.dp,
    onClick: () -> Unit,
) {
    val tokens = LocalComfortTokens.current
    val haptic = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by
        animateFloatAsState(
            targetValue = if (pressed && !reducedMotion) 0.88f else 1f,
            animationSpec =
                spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            label = "mapCtrlScale",
        )
    Box(
        modifier =
            Modifier.size(buttonSize)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .semantics { contentDescription = label }
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        ComfortVectorIcon(kind = icon, tint = tokens.textPrimary, size = 19.dp)
    }
}

internal fun routeAccent(shaded: Boolean, dark: Boolean): Color =
    if (shaded) {
        if (dark) Color(0xFF83A472) else Color(0xFF27533B)
    } else {
        if (dark) Color(0xFFB5B0A4) else Color(0xFF45423C)
    }

private fun bringRouteToFront(style: Style, source: String) {
    val outlineId = "$source-outline"
    val lineId = "$source-line"
    style.removeLayer(outlineId)
    style.removeLayer(lineId)
    style.addLayerBelow(routeLayer(source, outlineId), "origin-dot")
    style.addLayerBelow(routeLayer(source, lineId), "origin-dot")
}

private fun routeLayer(source: String, id: String): LineLayer =
    LineLayer(id, source).apply {
        setProperties(lineCap("round"), lineJoin("round"))
        if (id == "shade-line") setProperties(lineDasharray(arrayOf(2.2f, 1.3f)))
    }

private val EMPTY_COLLECTION: FeatureCollection = FeatureCollection.fromFeatures(emptyList())

private val COVERAGE_OUTSIDE_FEATURE: Feature =
    Feature.fromGeometry(
        Polygon.fromLngLats(
            listOf(
                listOf(
                    GeoPoint.fromLngLat(73.5, 42.0),
                    GeoPoint.fromLngLat(75.7, 42.0),
                    GeoPoint.fromLngLat(75.7, 43.7),
                    GeoPoint.fromLngLat(73.5, 43.7),
                    GeoPoint.fromLngLat(73.5, 42.0),
                ),
                listOf(
                    GeoPoint.fromLngLat(COVERAGE_MIN_LON, COVERAGE_MIN_LAT),
                    GeoPoint.fromLngLat(COVERAGE_MIN_LON, COVERAGE_MAX_LAT),
                    GeoPoint.fromLngLat(COVERAGE_MAX_LON, COVERAGE_MAX_LAT),
                    GeoPoint.fromLngLat(COVERAGE_MAX_LON, COVERAGE_MIN_LAT),
                    GeoPoint.fromLngLat(COVERAGE_MIN_LON, COVERAGE_MIN_LAT),
                ),
            )
        )
    )

private val COVERAGE_BORDER_FEATURE: Feature =
    Feature.fromGeometry(
        LineString.fromLngLats(
            listOf(
                GeoPoint.fromLngLat(COVERAGE_MIN_LON, COVERAGE_MIN_LAT),
                GeoPoint.fromLngLat(COVERAGE_MAX_LON, COVERAGE_MIN_LAT),
                GeoPoint.fromLngLat(COVERAGE_MAX_LON, COVERAGE_MAX_LAT),
                GeoPoint.fromLngLat(COVERAGE_MIN_LON, COVERAGE_MAX_LAT),
                GeoPoint.fromLngLat(COVERAGE_MIN_LON, COVERAGE_MIN_LAT),
            )
        )
    )

private fun geometry(points: List<Point>?): FeatureCollection {
    if (points.isNullOrEmpty()) return EMPTY_COLLECTION
    val geoPoints = ArrayList<GeoPoint>(points.size)
    for (p in points) {
        geoPoints.add(GeoPoint.fromLngLat(p.lon, p.lat))
    }
    return FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(geoPoints)))
}
