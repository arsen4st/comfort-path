package kg.comfort.path

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.view.ContextThemeWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

private val DETOUR_LIMITS = listOf(10, 25, 50)
private val SHADE_TARGETS = listOf(0, 30, 50, 70, 90)

@Composable
fun RouteScreen(
    model: CityModel,
    dark: Boolean,
    darkReady: Boolean = true,
    bottomDockInset: Dp = 84.dp,
) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    var lastSessionId by rememberSaveable { mutableStateOf("") }
    var fittedRoute by rememberSaveable { mutableStateOf<String?>(null) }
    var handledOpenSaved by rememberSaveable { mutableIntStateOf(0) }
    var handledCloseSearch by rememberSaveable { mutableIntStateOf(0) }
    var lastPresentedRoute by rememberSaveable { mutableIntStateOf(0) }
    var rootHeight by remember { mutableIntStateOf(0) }
    var searchPanelHeight by remember { mutableIntStateOf(0) }
    var bottomPanelHeight by remember { mutableIntStateOf(0) }
    var restoreFocus by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val camera = rememberCameraHolder()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val queryFocus = remember { FocusRequester() }
    val fromFocus = remember { FocusRequester() }
    val toFocus = remember { FocusRequester() }
    val searching = model.searching
    val picking = model.picking
    val fast = model.fastWalk
    val shade = model.shaded
    val routeKey =
        if (fast == null) null
        else "${model.routePresentationId}/${shade?.seconds}/${shade?.points?.size}"

    fun closeSearch() {
        keyboard?.hide()
        focusManager.clearFocus()
        model.closeSearch()
        restoreFocus = model.startField
    }

    LaunchedEffect(searching, restoreFocus) {
        if (searching) queryFocus.requestFocus()
        else
            restoreFocus?.let { restoreFrom ->
                (if (restoreFrom) fromFocus else toFocus).requestFocus()
                restoreFocus = null
            }
    }
    LaunchedEffect(model.routeRequestId) {
        val id = model.routeRequestId
        if (id != 0)
            withFrameNanos {
                android.os.Trace.beginSection("route feedback frame #$id")
                android.os.Trace.endSection()
            }
    }
    LaunchedEffect(model.selectionId) {
        val id = model.selectionId
        if (id != 0)
            withFrameNanos {
                android.os.Trace.beginSection("route select frame #$id")
                android.os.Trace.endSection()
            }
    }
    LaunchedEffect(
        model.sessionId,
        model.openSavedEventId,
        model.closeSearchEventId,
        model.routePresentationId,
    ) {
        if (lastSessionId != model.sessionId) {
            lastSessionId = model.sessionId
            fittedRoute = null
            handledOpenSaved = 0
            handledCloseSearch = 0
            lastPresentedRoute = 0
        }
        val savedEvent = model.openSavedEventId
        if (savedEvent != 0 && savedEvent != handledOpenSaved) {
            handledOpenSaved = savedEvent
            keyboard?.hide()
            focusManager.clearFocus()
            restoreFocus = null
            expanded = true
        }
        val closeEvent = model.closeSearchEventId
        if (closeEvent != 0 && closeEvent != handledCloseSearch) {
            handledCloseSearch = closeEvent
            keyboard?.hide()
            focusManager.clearFocus()
            restoreFocus = null
        }
        val presented = model.routePresentationId
        if (presented > lastPresentedRoute) {
            lastPresentedRoute = presented
            if (fast != null) expanded = true
        }
    }
    BackHandler(searching || picking || (expanded && fast != null)) {
        if (searching || picking) closeSearch() else expanded = false
    }

    val dockInsetPx = with(density) { bottomDockInset.roundToPx() }
    val effectiveBottomInset =
        if (searching || picking) dockInsetPx else bottomPanelHeight.coerceAtLeast(dockInsetPx)
    val maxPanelHeightDp =
        if (rootHeight > 0 && searchPanelHeight > 0) {
            with(density) { (rootHeight - searchPanelHeight - dockInsetPx).toDp() }
                .minus(68.dp)
                .coerceIn(220.dp, 440.dp)
        } else {
            420.dp
        }

    Box(Modifier.fillMaxSize().imePadding().onSizeChanged { rootHeight = it.height }) {
        CityMap(
            from = model.a,
            to = model.b,
            fastPoints = fast?.points,
            shadePoints = shade?.points,
            selectedIsFast = model.selectedIsFast,
            dark = dark,
            darkReady = darkReady,
            camera = camera,
            fitRoute = routeKey != null && routeKey != fittedRoute && !searching && !picking,
            topInset = searchPanelHeight,
            bottomInset = effectiveBottomInset,
            onFit = { fittedRoute = routeKey },
            onPoint = { point ->
                val editing = searching || picking
                if (editing) closeSearch()
                model.pick(
                    Hit(String.format(Locale.US, "%.4f, %.4f", point.lat, point.lon), point)
                )
            },
            modifier = Modifier.fillMaxSize(),
            visibleShadows = model.visibleShadows,
            heatmapTracks = if (model.showHeatmap) model.heatmapTracks else emptyList(),
            comfortPois = if (model.showComfortPois) model.comfortPois else emptyList(),
            friendPins = if (model.showFriendsOnMap) model.visibleFriends else emptyList(),
            epoch = model.epoch,
            seasonMode = model.seasonMode,
            windFromDeg = model.effectiveWindFromDeg,
            onViewportChanged = model::updateViewportShadows,
        )

        Box(
            modifier =
                Modifier.align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { searchPanelHeight = it.height }
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            TopSearchCard(
                from = model.a,
                to = model.b,
                startField = model.startField,
                query = model.query,
                hits = model.hits,
                searchMessage = model.searchMessage,
                searching = searching,
                picking = picking,
                epoch = model.epoch,
                seasonMode = model.seasonMode,
                weather = model.weather,
                queryFocus = queryFocus,
                fromFocus = fromFocus,
                toFocus = toFocus,
                onQueryChange = model::search,
                onPickHit = { hit ->
                    closeSearch()
                    model.pick(hit)
                },
                onOpenField = { isStart -> model.openSearch(isStart) },
                onPickOnMap = {
                    keyboard?.hide()
                    focusManager.clearFocus()
                    model.startPicking()
                },
                onSwap = model::swapEndpoints,
                onClose = ::closeSearch,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (!searching && !picking) {
            Box(
                modifier =
                    Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .onSizeChanged { bottomPanelHeight = it.height }
                        .padding(
                            start = 16.dp,
                            end = 16.dp,
                            bottom = bottomDockInset,
                        )
            ) {
                RouteBottomPanel(
                    fast = fast,
                    shade = shade,
                    activeWalk = model.selected,
                    walksCount = model.walks.size,
                    hasUnknownAlternatives =
                        fast != null &&
                            (fast.unknown >= 0.999999 ||
                                model.walks.drop(1).all { it.unknown >= 0.999999 }),
                    hasShadierOutsideLimit = model.hasShadierOutsideLimit,
                    selectedIsFast = model.selectedIsFast,
                    expanded = expanded,
                    maxPanelHeight = maxPanelHeightDp,
                    limit = model.limit,
                    minShade = model.minShade,
                    seasonMode = model.seasonMode,
                    windFromDeg = model.effectiveWindFromDeg,
                    quietMode = model.quietMode,
                    showComfortPois = model.showComfortPois,
                    routePoiCounts = model.routePoiCounts,
                    personHeightCm = model.personHeightCm,
                    epoch = model.epoch,
                    busy = model.busy,
                    saving = model.saving,
                    selectionSaved = model.selectionSaved,
                    routeFailed = model.routeFailed,
                    message = model.message,
                    dark = dark,
                    onToggleExpanded = { expanded = !expanded },
                    onSetExpanded = { expanded = it },
                    onDepartAt = model::departAt,
                    onPreviewEpoch = model::previewEpoch,
                    onCommitPreviewEpoch = model::commitPreviewEpoch,
                    onSetSeasonMode = model::selectSeasonMode,
                    onSetQuietMode = model::selectQuietMode,
                    onSetShowComfortPois = model::selectShowComfortPois,
                    onSetDetour = model::setDetour,
                    onSetMinShade = model::selectMinShade,
                    onSelectRoute = model::selectRoute,
                    onSave = model::save,
                    onCalculate = model::calculate,
                )
            }
        }
    }
}

@Composable
private fun TopSearchCard(
    from: Hit,
    to: Hit,
    startField: Boolean,
    query: String,
    hits: List<Hit>,
    searchMessage: String,
    searching: Boolean,
    picking: Boolean,
    epoch: Long,
    seasonMode: SeasonMode,
    weather: BishkekWeather?,
    queryFocus: FocusRequester,
    fromFocus: FocusRequester,
    toFocus: FocusRequester,
    onQueryChange: (String) -> Unit,
    onPickHit: (Hit) -> Unit,
    onOpenField: (Boolean) -> Unit,
    onPickOnMap: () -> Unit,
    onSwap: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier,
) {
    val tokens = LocalComfortTokens.current
    val haptic = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    var swapTurns by remember { mutableIntStateOf(0) }
    val swapRotation by
        animateFloatAsState(
            targetValue = if (reducedMotion) 0f else swapTurns * 180f,
            animationSpec =
                spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            label = "swapRotation",
        )

    LiquidGlassSurface(
        modifier = modifier,
        cornerRadius = 20.dp,
        elevated = true,
        selected = picking,
        elevationShadow = 10.dp,
        interactiveLight = false,
    ) {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .animateContentSize(animationSpec = tween(180))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Comfort Path",
                    style = MaterialTheme.typography.titleSmall,
                    color = tokens.textPrimary,
                )
                weather?.let { w ->
                    val temp = "${w.tempC.roundToInt()}°"
                    val detail =
                        if (seasonMode == SeasonMode.WINTER) {
                            val wind = "${w.windSpeedMs.roundToInt()} м/с"
                            val pm = w.pm25?.let { " · PM ${it.roundToInt()}" } ?: ""
                            "$temp · $wind$pm"
                        } else {
                            val uv = w.uvIndex?.takeIf { it >= 1.0 }?.let { " · UV ${it.roundToInt()}" } ?: ""
                            "$temp$uv"
                        }
                    Text(
                        text = detail,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = TelemetryMonoFont,
                                fontFeatureSettings = "tnum",
                            ),
                        color = tokens.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.weight(1f))
                SolarCompassBadge(epoch = epoch)
            }

            Spacer(Modifier.height(4.dp))

            if (searching) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    label = {
                        Text(
                            if (startField) "Откуда · улица и дом"
                            else "Куда · улица и дом"
                        )
                    },
                    leadingIcon = {
                        ComfortVectorIcon(
                            kind = ComfortIconKind.Search,
                            tint = tokens.shadeAccent,
                            size = 18.dp,
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors =
                        OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = tokens.shadeAccent,
                            unfocusedBorderColor = tokens.hairlineStrong,
                            focusedContainerColor =
                                if (tokens.dark) Color(0x66121C22) else Color(0xB8FFFFFF),
                            unfocusedContainerColor =
                                if (tokens.dark) Color(0x44121C22) else Color(0x88FFFFFF),
                            focusedTextColor = tokens.textPrimary,
                            unfocusedTextColor = tokens.textPrimary,
                            focusedLabelColor = tokens.shadeAccent,
                            unfocusedLabelColor = tokens.textSecondary,
                        ),
                    modifier = Modifier.fillMaxWidth().focusRequester(queryFocus),
                )
                if (searchMessage.isNotBlank()) {
                    Text(
                        text = searchMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                        modifier =
                            Modifier.padding(horizontal = 6.dp, vertical = 8.dp).semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                    )
                }
                if (hits.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 164.dp).padding(top = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(
                            hits,
                            key = { "${it.label}:${it.point.lon}:${it.point.lat}" },
                        ) { hit ->
                            Row(
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .defaultMinSize(minHeight = 46.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(role = Role.Button) { onPickHit(hit) }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                ComfortVectorIcon(
                                    kind = ComfortIconKind.Pin,
                                    tint = tokens.shadeAccent,
                                    size = 16.dp,
                                )
                                Text(
                                    text = hit.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onPickOnMap,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        ComfortVectorIcon(
                            kind = ComfortIconKind.Pin,
                            tint = tokens.shadeAccent,
                            size = 16.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Выбрать на карте", color = tokens.shadeAccent)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = onClose,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Закрыть", color = tokens.textSecondary)
                    }
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        EndpointButton(
                            isStart = true,
                            label = from.label,
                            focusRequester = fromFocus,
                            onClick = { onOpenField(true) },
                        )
                        Box(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .padding(start = 28.dp, end = 6.dp)
                                    .height(1.dp)
                                    .background(tokens.hairline)
                        )
                        EndpointButton(
                            isStart = false,
                            label = to.label,
                            focusRequester = toFocus,
                            onClick = { onOpenField(false) },
                        )
                    }
                    Box(
                        modifier =
                            Modifier.size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(tokens.paperRaised)
                                .semantics { contentDescription = "Поменять местами" }
                                .clickable(
                                    role = Role.Button,
                                    onClick = {
                                        swapTurns++
                                        haptic.performHapticFeedback(
                                            HapticFeedbackType.TextHandleMove
                                        )
                                        onSwap()
                                    },
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        ComfortVectorIcon(
                            kind = ComfortIconKind.Swap,
                            tint = tokens.textPrimary,
                            size = 18.dp,
                            rotationDeg = swapRotation,
                        )
                    }
                }
                if (picking) {
                    Row(
                        modifier =
                            Modifier.fillMaxWidth()
                                .padding(top = 6.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (tokens.dark) Color(0x18FFFFFF) else Color(0x10121416))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ComfortVectorIcon(
                            kind = ComfortIconKind.Pin,
                            tint = tokens.textSecondary,
                            size = 16.dp,
                        )
                        Text(
                            text = "Коснитесь карты, чтобы выбрать точку",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.textPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EndpointButton(
    isStart: Boolean,
    label: String,
    focusRequester: FocusRequester,
    onClick: () -> Unit,
) {
    val tokens = LocalComfortTokens.current
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .defaultMinSize(minHeight = 36.dp)
                .clip(RoundedCornerShape(10.dp))
                .focusRequester(focusRequester)
                .focusProperties { canFocus = true }
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val originColor = tokens.textPrimary
        val destColor = tokens.shadeAccent
        Canvas(Modifier.size(12.dp)) {
            if (isStart) {
                drawCircle(
                    color = originColor,
                    radius = 4.2.dp.toPx(),
                    style = Stroke(1.8.dp.toPx()),
                )
            } else {
                drawCircle(color = destColor.copy(alpha = 0.28f), radius = 6.dp.toPx())
                drawCircle(color = destColor, radius = 3.8.dp.toPx())
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = if (isStart) "Откуда" else "Куда",
            modifier = Modifier.widthIn(min = 54.dp).padding(end = 8.dp),
            style = MaterialTheme.typography.labelMedium,
            color = tokens.textMuted,
            maxLines = 1,
        )
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = tokens.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RouteBottomPanel(
    fast: Walk?,
    shade: Walk?,
    activeWalk: Walk?,
    walksCount: Int,
    hasUnknownAlternatives: Boolean,
    hasShadierOutsideLimit: Boolean,
    selectedIsFast: Boolean,
    expanded: Boolean,
    maxPanelHeight: Dp,
    limit: Int,
    minShade: Int,
    seasonMode: SeasonMode,
    windFromDeg: Double,
    quietMode: Boolean,
    showComfortPois: Boolean,
    routePoiCounts: Map<ComfortPoiKind, Int>,
    personHeightCm: Int,
    epoch: Long,
    busy: Boolean,
    saving: Boolean,
    selectionSaved: Boolean,
    routeFailed: Boolean,
    message: String,
    dark: Boolean,
    onToggleExpanded: () -> Unit,
    onSetExpanded: (Boolean) -> Unit,
    onDepartAt: (Long) -> Unit,
    onPreviewEpoch: (Long) -> Unit,
    onCommitPreviewEpoch: () -> Unit,
    onSetSeasonMode: (SeasonMode) -> Unit,
    onSetQuietMode: (Boolean) -> Unit,
    onSetShowComfortPois: (Boolean) -> Unit,
    onSetDetour: (Int) -> Unit,
    onSetMinShade: (Int) -> Unit,
    onSelectRoute: (Boolean) -> Unit,
    onSave: () -> Unit,
    onCalculate: () -> Unit,
) {
    val tokens = LocalComfortTokens.current
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    var showIdleFilters by rememberSaveable { mutableStateOf(false) }
    var voiceSpeaking by remember { mutableStateOf(false) }
    val voiceGuide = remember(ctx) { RouteVoiceGuide(ctx) }
    DisposableEffect(voiceGuide) { onDispose { voiceGuide.shutdown() } }

    val chevronRot by
        animateFloatAsState(
            targetValue = if (expanded) 0f else 180f,
            animationSpec = tween(180),
            label = "panelChevron",
        )

    EditorialPaperCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        raised = false,
    ) {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .heightIn(max = maxPanelHeight)
                    .animateContentSize(animationSpec = tween(180))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            // Tactile drag header (entire ~52dp header responds to swipe down/up when route is ready)
            Column(
                modifier =
                    Modifier.fillMaxWidth()
                        .then(
                            if (fast != null) {
                                Modifier.pointerInput(expanded) {
                                    var totalDrag = 0f
                                    detectVerticalDragGestures(
                                        onDragStart = { totalDrag = 0f },
                                        onVerticalDrag = { _, dragAmount ->
                                            totalDrag += dragAmount
                                        },
                                        onDragEnd = {
                                            if (totalDrag > 32f && expanded) onSetExpanded(false)
                                            else if (totalDrag < -32f && !expanded)
                                                onSetExpanded(true)
                                        },
                                    )
                                }
                            } else {
                                Modifier
                            }
                        )
            ) {
                Box(
                    modifier =
                        Modifier.fillMaxWidth()
                            .then(
                                if (fast != null) {
                                    Modifier.clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = onToggleExpanded,
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .padding(top = 2.dp, bottom = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier.width(38.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(tokens.textMuted.copy(alpha = 0.48f))
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text =
                            if (fast == null) "Пеший маршрут"
                            else if (expanded) "Сравнение" else "Маршрут",
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    DepartureButton(epoch, onDepartAt)
                    if (fast != null) {
                        val label = if (expanded) "Свернуть сравнение" else "Развернуть сравнение"
                        Box(
                            modifier =
                                Modifier.size(44.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (tokens.dark) Color(0x16FFFFFF) else Color(0xA8FFFFFF)
                                    )
                                    .drawBehind {
                                        val sw = 0.9.dp.toPx()
                                        drawCircle(
                                            color = tokens.hairline,
                                            radius = (size.minDimension - sw) / 2f,
                                            style = Stroke(sw),
                                        )
                                    }
                                    .semantics { contentDescription = label }
                                    .clickable(role = Role.Button, onClick = onToggleExpanded),
                            contentAlignment = Alignment.Center,
                        ) {
                            ComfortVectorIcon(
                                kind = ComfortIconKind.Chevron,
                                tint = tokens.textPrimary,
                                size = 18.dp,
                                rotationDeg = chevronRot,
                            )
                        }
                    }
                }
            }

            if (fast == null || expanded) {
                Spacer(Modifier.height(6.dp))
                val screenAngleRad =
                    remember(epoch, seasonMode, windFromDeg) {
                        if (seasonMode == SeasonMode.WINTER) {
                            Math.toRadians(windFromDeg).toFloat()
                        } else {
                            val s = sunAt(74.6037, 42.8757, epoch)
                            kotlin.math.atan2(s.north, s.east).toFloat()
                        }
                    }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LiquidGlassChip(
                        label = "Лето",
                        selected = seasonMode == SeasonMode.SUMMER,
                        onClick = { onSetSeasonMode(SeasonMode.SUMMER) },
                    )
                    LiquidGlassChip(
                        label = "Зима",
                        selected = seasonMode == SeasonMode.WINTER,
                        onClick = { onSetSeasonMode(SeasonMode.WINTER) },
                    )
                    LiquidGlassChip(
                        label = "Тихий",
                        selected = quietMode,
                        onClick = { onSetQuietMode(!quietMode) },
                    )
                    LiquidGlassChip(
                        label = "Точки",
                        selected = showComfortPois,
                        onClick = { onSetShowComfortPois(!showComfortPois) },
                    )
                    if (fast == null) {
                        LiquidGlassChip(
                            label = if (showIdleFilters) "Скрыть" else "Фильтры",
                            selected = showIdleFilters,
                            onClick = { showIdleFilters = !showIdleFilters },
                        )
                    }
                }
                if (fast != null || showIdleFilters) {
                    if (seasonMode == SeasonMode.SUMMER) {
                        val zoned = remember(epoch) { Instant.ofEpochSecond(epoch).atZone(BISHKEK_ZONE) }
                        val minuteOfDay = (zoned.hour * 60 + zoned.minute).coerceIn(420, 1260)
                        DisplacedAtmosphereStrip(
                            seasonMode = seasonMode,
                            angleRad = screenAngleRad,
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
                        ) {
                            Row(
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%02d:%02d", zoned.hour, zoned.minute),
                                    style =
                                        MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = TelemetryMonoFont,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = tokens.textPrimary,
                                    modifier = Modifier.width(44.dp),
                                )
                                Slider(
                                    value = minuteOfDay.toFloat(),
                                    onValueChange = { v ->
                                        val mins = ((v / 10f).roundToInt() * 10).coerceIn(420, 1260)
                                        val nextEpoch =
                                            zoned
                                                .withHour(mins / 60)
                                                .withMinute(mins % 60)
                                                .withSecond(0)
                                                .toEpochSecond()
                                        onPreviewEpoch(nextEpoch)
                                    },
                                    onValueChangeFinished = onCommitPreviewEpoch,
                                    valueRange = 420f..1260f,
                                    modifier = Modifier.weight(1f).height(26.dp),
                                    colors =
                                        SliderDefaults.colors(
                                            thumbColor = tokens.shadeAccent,
                                            activeTrackColor = tokens.shadeAccent,
                                            inactiveTrackColor = tokens.hairlineStrong,
                                        ),
                                )
                                Text(
                                    text = "${personHeightCm} см",
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = TelemetryMonoFont,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = tokens.textSecondary,
                                )
                            }
                        }
                    } else {
                        DisplacedAtmosphereStrip(
                            seasonMode = seasonMode,
                            angleRad = screenAngleRad,
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
                        ) {
                            Row(
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Ветрозащита · ромбовый растр",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = tokens.textPrimary,
                                )
                                Text(
                                    text = "${personHeightCm} см",
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = TelemetryMonoFont,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = tokens.textSecondary,
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Обход по времени",
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textSecondary,
                            modifier = Modifier.padding(end = 4.dp),
                        )
                        DETOUR_LIMITS.forEach { detour ->
                            LiquidGlassChip(
                                label = "+$detour%",
                                selected = limit == detour,
                                onClick = { onSetDetour(detour) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (seasonMode == SeasonMode.WINTER) "Укрытие" else "Цель тени",
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textSecondary,
                            modifier = Modifier.padding(end = 2.dp),
                        )
                        SHADE_TARGETS.forEach { target ->
                            val chipLabel =
                                when (target) {
                                    0 -> "Любая"
                                    90 -> "Макс"
                                    else -> "$target%"
                                }
                            LiquidGlassChip(
                                label = chipLabel,
                                selected = minShade == target,
                                onClick = { onSetMinShade(target) },
                            )
                        }
                    }
                }
            }

            if (fast != null && expanded) {
                val barAngleRad =
                    remember(epoch, seasonMode, windFromDeg) {
                        if (seasonMode == SeasonMode.WINTER) Math.toRadians(windFromDeg).toFloat()
                        else {
                            val s = sunAt(74.6037, 42.8757, epoch)
                            kotlin.math.atan2(s.north, s.east).toFloat()
                        }
                    }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RouteCard(
                        title = "Быстрый",
                        walk = fast,
                        selected = selectedIsFast || shade == null,
                        modifier = Modifier.weight(1f),
                        dark = dark,
                        shaded = false,
                        seasonMode = seasonMode,
                        angleRad = barAngleRad,
                    ) {
                        onSelectRoute(true)
                    }
                    if (shade != null) {
                        val extra = ceil((shade.seconds - fast.seconds) / 60).toInt()
                        RouteCard(
                            title = "Комфортный",
                            walk = shade,
                            selected = !selectedIsFast,
                            modifier = Modifier.weight(1f),
                            dark = dark,
                            shaded = true,
                            seasonMode = seasonMode,
                            angleRad = barAngleRad,
                            delta = if (extra > 0) "+$extra мин" else null,
                        ) {
                            onSelectRoute(false)
                        }
                    }
                }
                val metricWord = if (seasonMode == SeasonMode.WINTER) "укрытия" else "тени"
                val notice =
                    when {
                        shade != null -> {
                            val shadePct = (shade.shade * 100).roundToInt()
                            val gain = ((shade.shade - fast.shade) * 100).roundToInt()
                            when {
                                minShade in 1..89 && shadePct < minShade ->
                                    "Максимум при +$limit% — ≈$shadePct% $metricWord (цель $minShade%)"
                                minShade in 1..89 ->
                                    "Цель $minShade% достигнута · ≈$shadePct% $metricWord (+$gain п. п.)"
                                gain > 0 -> "Примерно на $gain п. п. больше $metricWord"
                                else -> "Расчёт показывает небольшой прирост $metricWord"
                            }
                        }
                        walksCount == 1 -> "Сервис нашёл один путь в центре"
                        hasUnknownAlternatives -> "Мало данных для сравнения $metricWord"
                        minShade in 1..89 && (fast.shade * 100).roundToInt() >= minShade ->
                            "Быстрый уже даёт ≈${(fast.shade * 100).roundToInt()}% $metricWord (цель $minShade%)"
                        hasShadierOutsideLimit ->
                            "Более комфортный путь выходит за выбранный допуск"
                        else -> "По доступным данным выигрыша нет"
                    }
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                    modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
                )
                val poiSummary = remember(routePoiCounts) { ComfortNavigator.formatPoiSummary(routePoiCounts) }
                if (poiSummary.isNotEmpty() || activeWalk != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (poiSummary.isNotEmpty()) {
                            Text(
                                text = "По пути: $poiSummary",
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.shadeAccent,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        if (activeWalk != null) {
                            LiquidGlassChip(
                                label = if (voiceSpeaking) "Стоп голоса" else "Озвучить",
                                selected = voiceSpeaking,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (voiceSpeaking) {
                                        voiceGuide.stop()
                                        voiceSpeaking = false
                                    } else {
                                        val brief =
                                            ComfortNavigator.buildVoiceBrief(
                                                activeWalk,
                                                seasonMode,
                                                routePoiCounts,
                                            )
                                        voiceGuide.speak(brief)
                                        voiceSpeaking = true
                                    }
                                },
                            )
                        }
                    }
                }
                LiquidPrimaryButton(
                    text =
                        when {
                            busy -> "Обновляем расчёт…"
                            saving -> "Сохраняем…"
                            selectionSaved -> "Маршрут сохранён"
                            else -> "Сохранить маршрут"
                        },
                    onClick = onSave,
                    enabled = !busy && !saving && !selectionSaved,
                    loading = busy || saving,
                    confirmed = selectionSaved,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            if (message.isNotBlank()) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (routeFailed) tokens.danger else tokens.textSecondary,
                    modifier =
                        Modifier.padding(top = 8.dp, bottom = 4.dp).semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                )
            }

            if (fast == null) {
                Spacer(Modifier.height(10.dp))
                LiquidPrimaryButton(
                    text =
                        when {
                            busy -> "Расчёт маршрутов…"
                            routeFailed -> "Повторить"
                            else -> "Построить маршрут"
                        },
                    onClick = onCalculate,
                    enabled = !busy,
                    loading = busy,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

@Composable
private fun RouteCard(
    title: String,
    walk: Walk,
    selected: Boolean,
    modifier: Modifier,
    dark: Boolean,
    shaded: Boolean,
    seasonMode: SeasonMode = SeasonMode.SUMMER,
    angleRad: Float = 0.35f,
    delta: String? = null,
    onClick: () -> Unit,
) {
    val tokens = LocalComfortTokens.current
    val haptic = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val accent = routeAccent(shaded, dark)

    val scale by
        animateFloatAsState(
            targetValue =
                when {
                    reducedMotion -> 1f
                    pressed -> 0.985f
                    else -> 1.0f
                },
            animationSpec = tween(100),
            label = "routeCardScale",
        )

    EditorialPaperCard(
        modifier =
            modifier.graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        cornerRadius = 14.dp,
        raised = !selected,
        selected = selected,
        accentBorder = if (selected) accent else null,
        halftoneIntensity =
            if (walk.unknown >= 0.999999) 0.10f
            else (0.18f + walk.shade.toFloat() * 0.78f).coerceIn(0.18f, 0.96f),
        halftoneInk = accent,
    ) {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .selectable(
                        selected = selected,
                        interactionSource = interaction,
                        indication = null,
                        role = Role.RadioButton,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onClick()
                        },
                    )
                    .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Canvas(Modifier.width(14.dp).height(8.dp)) {
                        drawLine(
                            color = accent,
                            start = Offset(0f, center.y),
                            end = Offset(size.width, center.y),
                            strokeWidth = 2.2.dp.toPx(),
                            cap = StrokeCap.Round,
                            pathEffect =
                                if (shaded)
                                    PathEffect.dashPathEffect(floatArrayOf(3.5.dp.toPx(), 2.5.dp.toPx()))
                                else null,
                        )
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) tokens.textPrimary else tokens.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                CircularShadeRing(
                    shadeFraction = walk.shade.toFloat(),
                    unknown = walk.unknown >= 0.999999,
                    accent = accent,
                    size = 38.dp,
                )
            }

            Spacer(Modifier.height(6.dp))

            val mins = (walk.seconds / 60).roundToInt().coerceAtLeast(1)
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                DotMatrixDigits(
                    text = mins.toString(),
                    color = tokens.textPrimary,
                    dotSize = 2.4.dp,
                    dotGap = 1.1.dp,
                    charGap = 3.5.dp,
                )
                Text(
                    text = "мин",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.textSecondary,
                    modifier = Modifier.padding(bottom = 1.dp),
                )
            }

            Spacer(Modifier.height(4.dp))

            val distance = "${(walk.km * 1000).roundToInt()} м"
            Text(
                text = if (delta == null) distance else "$distance · $delta",
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = tokens.textSecondary,
            )

            Spacer(Modifier.height(8.dp))

            HalftoneShadeBar(
                shadeFraction = walk.shade.toFloat(),
                unknown = walk.unknown >= 0.999999,
                accent =
                    if (shaded && seasonMode == SeasonMode.WINTER) {
                        if (dark) Color(0xFF6EB5E5) else Color(0xFF20639B)
                    } else {
                        accent
                    },
                seasonMode = seasonMode,
                angleRad = angleRad,
                height = 14.dp,
            )

            Spacer(Modifier.height(6.dp))

            Text(
                text =
                    when {
                        walk.unknown >= 0.999999 && seasonMode == SeasonMode.WINTER ->
                            "Укрытие · нет оценки"
                        walk.unknown >= 0.999999 -> "Тень · нет оценки"
                        seasonMode == SeasonMode.WINTER ->
                            "≈${(walk.shade * 100).roundToInt()}% от ветра"
                        else -> "≈${(walk.shade * 100).roundToInt()}% в тени"
                    },
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Medium,
                color = if (walk.unknown >= 0.999999) tokens.textSecondary else tokens.textPrimary,
            )

            if (walk.preferredSide != 0 && walk.unknown < 0.999999) {
                val advPct = (walk.sideAdvantage * 100).roundToInt().coerceAtLeast(1)
                val sideText =
                    if (walk.preferredSide < 0) "← Левая сторона (+$advPct%)"
                    else "→ Правая сторона (+$advPct%)"
                Text(
                    text = sideText,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Medium,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Text(
                text =
                    if (walk.unknown >= 0.999999) "Недостаточно данных"
                    else "${(walk.unknown * 100).roundToInt()}% пути без оценки",
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = tokens.textMuted,
            )

            if (walk.estimatedShade > 0) {
                Text(
                    text = "По оценке объектов · ${(walk.estimatedShade * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = tokens.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun DepartureButton(epoch: Long, onChange: (Long) -> Unit) {
    val tokens = LocalComfortTokens.current
    val local = LocalContext.current
    val dark = tokens.dark
    val context =
        remember(local, dark) {
            ContextThemeWrapper(
                local,
                if (dark) android.R.style.Theme_Material_Dialog_Alert
                else android.R.style.Theme_Material_Light_Dialog_Alert,
            )
        }
    Row(
        modifier =
            Modifier.defaultMinSize(minHeight = 36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tokens.paperRaised)
                .clickable(role = Role.Button) {
                    val time = Instant.ofEpochSecond(epoch).atZone(BISHKEK_ZONE)
                    DatePickerDialog(
                            context,
                            { _, y, m, d ->
                                TimePickerDialog(
                                        context,
                                        { _, h, min ->
                                            onChange(
                                                LocalDateTime.of(y, m + 1, d, h, min)
                                                    .atZone(time.zone)
                                                    .toEpochSecond()
                                            )
                                        },
                                        time.hour,
                                        time.minute,
                                        true,
                                    )
                                    .show()
                            },
                            time.year,
                            time.monthValue - 1,
                            time.dayOfMonth,
                        )
                        .show()
                }
                .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ComfortVectorIcon(
            kind = ComfortIconKind.Clock,
            tint = tokens.textSecondary,
            size = 15.dp,
        )
        Text(
            text = stamp(epoch),
            style =
                MaterialTheme.typography.labelMedium.copy(
                    fontFamily = TelemetryMonoFont,
                    fontFeatureSettings = "tnum",
                ),
            color = tokens.textPrimary,
        )
    }
}
