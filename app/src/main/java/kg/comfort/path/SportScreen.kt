package kg.comfort.path

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt

private enum class SportSubTab(val label: String) {
    TRACKER("Трекер"),
    HISTORY("История"),
    RECORDS("Рекорды"),
    LOOP("Кольцо"),
}

private val LOOP_DISTANCES = listOf(3, 5, 10, 15, 20)

@Composable
internal fun SportScreen(
    model: CityModel,
    bottomDockInset: Dp,
    onOpenMap: () -> Unit,
) {
    val tokens = LocalComfortTokens.current
    val ctx = LocalContext.current
    val live by SportTrackerStore.state.collectAsStateWithLifecycle()
    val workoutsState by model.workouts.collectAsStateWithLifecycle()
    var subTab by rememberSaveable { mutableStateOf(SportSubTab.TRACKER) }
    var expandedWorkoutId by rememberSaveable { mutableIntStateOf(-1) }
    var loopType by rememberSaveable { mutableStateOf(ActivityType.RUN) }
    var loopTargetKm by rememberSaveable { mutableIntStateOf(5) }
    var pendingStartType by remember { mutableStateOf<ActivityType?>(null) }

    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            results ->
            val granted =
                results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                    results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            val type = pendingStartType
            pendingStartType = null
            if (granted && type != null) {
                SportTrackerService.start(ctx, type)
            } else if (!granted) {
                SportTrackerStore.update {
                    it.copy(statusMessage = "Разрешите доступ к геолокации в настройках")
                }
            }
        }

    fun startTrackingWithPermission(type: ActivityType) {
        val hasLoc =
            ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED ||
                ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
        if (hasLoc) {
            SportTrackerService.start(ctx, type)
        } else {
            pendingStartType = type
            val perms =
                buildList {
                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }
            permissionLauncher.launch(perms.toTypedArray())
        }
    }

    val workoutList = (workoutsState as? ListState.Ready)?.items.orEmpty()
    val parsedWorkouts =
        remember(workoutList) {
            workoutList.map { w -> w to model.repo.parseTrack(w) }
        }
    val personalRecords =
        remember(parsedWorkouts) { SportEngine.computePersonalRecords(parsedWorkouts) }

    Box(Modifier.fillMaxSize()) {
        AtmosphericBackdrop(Modifier.fillMaxSize())
        LazyColumn(
            modifier = Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 14.dp, bottom = bottomDockInset + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "sport-header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "Спорт · Бег и Вело",
                                style = MaterialTheme.typography.headlineMedium,
                                color = tokens.textPrimary,
                            )
                            Text(
                                text =
                                    if (live.status != TrackingStatus.IDLE) {
                                        "Идёт запись: ${live.activityType.label} · ${
                                            String.format(Locale.US, "%.2f км", live.distanceM / 1000.0)
                                        }"
                                    } else {
                                        "GPS-трекер, рекорды, сегменты и кольца Бишкека"
                                    },
                                style = MaterialTheme.typography.bodySmall,
                                color =
                                    if (live.status == TrackingStatus.RECORDING) tokens.ctaFill
                                    else tokens.textSecondary,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SportSubTab.entries.forEach { tab ->
                            LiquidGlassChip(
                                label = tab.label,
                                selected = subTab == tab,
                                onClick = { subTab = tab },
                            )
                        }
                    }
                }
            }

            when (subTab) {
                SportSubTab.TRACKER -> {
                    item(key = "tracker-main") {
                        TrackerDashboardCard(
                            live = live,
                            showHeatmap = model.showHeatmap,
                            workoutCount = workoutList.size,
                            onSelectType = { SportTrackerStore.selectType(it) },
                            onStart = { startTrackingWithPermission(live.activityType) },
                            onPause = { SportTrackerService.pause(ctx) },
                            onResume = { SportTrackerService.resume(ctx) },
                            onFinish = {
                                SportTrackerService.stop(ctx)
                                model.finishAndSaveWorkout()
                            },
                            onDiscard = {
                                SportTrackerService.stop(ctx)
                                SportTrackerStore.reset(live.activityType)
                            },
                            onToggleHeatmap = { enabled ->
                                model.selectShowHeatmap(enabled)
                            },
                            onOpenHeatmapOnMap = {
                                model.selectShowHeatmap(true)
                                onOpenMap()
                            },
                        )
                    }
                }

                SportSubTab.HISTORY -> {
                    if (workoutList.isEmpty()) {
                        item(key = "history-empty") {
                            EditorialPaperCard(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 14.dp,
                                raised = false,
                            ) {
                                Column(
                                    Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "Тренировок пока нет",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = tokens.textPrimary,
                                    )
                                    Text(
                                        text =
                                            "Нажмите «Старт» во вкладке «Трекер», чтобы записать пробежку или велопоездку с расчётом тени, сплитов и сегментов.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.textSecondary,
                                    )
                                }
                            }
                        }
                    } else {
                        items(workoutList, key = { it.id }) { workout ->
                            val isExpanded = expandedWorkoutId == workout.id
                            val track = remember(workout.id, workout.trackJson) { model.repo.parseTrack(workout) }
                            val splits = remember(workout.id, workout.splitsJson) { model.repo.parseSplits(workout) }
                            val segments = remember(workout.id, workout.segmentsJson) { model.repo.parseSegments(workout) }
                            WorkoutHistoryCard(
                                workout = workout,
                                track = track,
                                splits = splits,
                                segments = segments,
                                expanded = isExpanded,
                                onToggle = {
                                    expandedWorkoutId = if (isExpanded) -1 else workout.id
                                },
                                onShowOnMap = {
                                    model.openWorkoutOnMap(workout, track)
                                    onOpenMap()
                                },
                                onExportGpx = {
                                    val gpx = SportEngine.exportGpx(workout, track)
                                    val share =
                                        Intent(Intent.ACTION_SEND).apply {
                                            type = "application/gpx+xml"
                                            putExtra(Intent.EXTRA_SUBJECT, "${workout.title}.gpx")
                                            putExtra(Intent.EXTRA_TEXT, gpx)
                                        }
                                    runCatching {
                                        ctx.startActivity(
                                            Intent.createChooser(share, "Экспорт GPX-трека")
                                        )
                                    }
                                },
                                onDelete = { model.deleteWorkout(workout.id) },
                            )
                        }
                    }
                }

                SportSubTab.RECORDS -> {
                    item(key = "records-totals") {
                        CareerTotalsCard(workouts = workoutList)
                    }
                    item(key = "records-prs") {
                        PersonalRecordsCard(records = personalRecords)
                    }
                    item(key = "records-segments") {
                        BishkekSegmentsCard(
                            workouts = workoutList,
                            parseSegments = model.repo::parseSegments,
                        )
                    }
                }

                SportSubTab.LOOP -> {
                    item(key = "loop-generator") {
                        LoopGeneratorCard(
                            startLabel = model.a.label,
                            activityType = loopType,
                            targetKm = loopTargetKm,
                            seasonMode = model.seasonMode,
                            busy = model.loopBusy,
                            message = model.loopMessage,
                            results = model.loopResults,
                            onSelectType = { loopType = it },
                            onSelectKm = { loopTargetKm = it },
                            onGenerate = {
                                model.generateLoopRoutes(loopTargetKm.toDouble(), loopType)
                            },
                            onOpenLoop = { walk, idx ->
                                model.openLoopOnMap(walk, loopType, idx + 1)
                                onOpenMap()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackerDashboardCard(
    live: LiveTrackingState,
    showHeatmap: Boolean,
    workoutCount: Int,
    onSelectType: (ActivityType) -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    onDiscard: () -> Unit,
    onToggleHeatmap: (Boolean) -> Unit,
    onOpenHeatmapOnMap: () -> Unit,
) {
    val tokens = LocalComfortTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        EditorialPaperCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 16.dp,
            raised = false,
            cropMarks = true,
            halftoneIntensity = if (live.status == TrackingStatus.RECORDING) 0.34f else 0.16f,
            halftoneInk =
                if (live.status == TrackingStatus.RECORDING) tokens.ctaFill else tokens.shadeAccent,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ActivityType.entries.forEach { t ->
                        LiquidGlassChip(
                            label = t.label,
                            selected = live.activityType == t,
                            onClick = { onSelectType(t) },
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (live.statusMessage.isNotBlank()) {
                        Text(
                            text = live.statusMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color =
                                if (live.autoPaused) tokens.warmSun else tokens.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Halftone Speed / Effort Arc Gauge (inspired by Nothing + Maxime Heckel Gooey Halftone)
                val maxSpeedRef = if (live.activityType == ActivityType.RIDE) 11.0 else 5.0
                val gaugeProgress =
                    if (live.status == TrackingStatus.IDLE) 0.12f
                    else (live.currentSpeedMps / maxSpeedRef).toFloat().coerceIn(0.08f, 1f)
                Box(
                    modifier = Modifier.fillMaxWidth().height(112.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    SportHalftoneArcGauge(
                        progress = gaugeProgress,
                        isLive = live.status == TrackingStatus.RECORDING,
                        accent =
                            if (live.status == TrackingStatus.RECORDING) tokens.ctaFill
                            else tokens.shadeAccent,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(bottom = 2.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            DotMatrixDigits(
                                text = String.format(Locale.US, "%.2f", live.distanceM / 1000.0),
                                color = tokens.textPrimary,
                                dotSize = 3.2.dp,
                                dotGap = 1.4.dp,
                                charGap = 4.dp,
                            )
                            Text(
                                text = "км",
                                style = MaterialTheme.typography.titleMedium,
                                color = tokens.textSecondary,
                                modifier = Modifier.padding(bottom = 2.dp),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text =
                                SportEngine.formatPrimaryMetric(
                                    live.distanceM,
                                    live.movingSec,
                                    live.activityType,
                                ),
                            style =
                                MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = TelemetryMonoFont,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = tokens.textSecondary,
                        )
                    }
                }

                // 3-column metrics strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricTile(
                        label = "В движении",
                        value = SportEngine.formatDuration(live.movingSec),
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Набор",
                        value = "+${live.elevGainM.roundToInt()} м",
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Калории",
                        value = "${live.calories} ккал",
                        modifier = Modifier.weight(1f),
                    )
                }

                if (live.points.size >= 2) {
                    MiniTrackCanvas(
                        points = live.points,
                        accent = tokens.ctaFill,
                        modifier = Modifier.fillMaxWidth().height(92.dp),
                    )
                }

                // Controls
                when (live.status) {
                    TrackingStatus.IDLE -> {
                        LiquidPrimaryButton(
                            text = "Старт · ${live.activityType.label}",
                            onClick = onStart,
                        )
                    }
                    TrackingStatus.RECORDING -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = onPause,
                                modifier = Modifier.weight(1f).height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text("Пауза", color = tokens.textPrimary)
                            }
                            Box(Modifier.weight(1.3f)) {
                                LiquidPrimaryButton(
                                    text = "Финиш",
                                    onClick = onFinish,
                                )
                            }
                        }
                    }
                    TrackingStatus.PAUSED -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(Modifier.weight(1.2f)) {
                                LiquidPrimaryButton(
                                    text = "Продолжить",
                                    onClick = onResume,
                                )
                            }
                            OutlinedButton(
                                onClick = onFinish,
                                modifier = Modifier.weight(1f).height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text("Сохранить", color = tokens.shadeAccent)
                            }
                        }
                        TextButton(
                            onClick = onDiscard,
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text("Сбросить запись", color = tokens.danger)
                        }
                    }
                }
            }
        }

        // Personal Heatmap toggle card
        EditorialPaperCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 14.dp,
            raised = false,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Личная тепловая карта (Heatmap)",
                        style = MaterialTheme.typography.titleSmall,
                        color = tokens.textPrimary,
                    )
                    Text(
                        text =
                            if (workoutCount > 0) "Треков на карте: $workoutCount"
                            else "После тренировок ваши маршруты появятся на карте",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
                Switch(
                    checked = showHeatmap,
                    onCheckedChange = onToggleHeatmap,
                    colors =
                        SwitchDefaults.colors(
                            checkedThumbColor = tokens.ctaInk,
                            checkedTrackColor = tokens.ctaFill,
                        ),
                )
            }
            if (showHeatmap && workoutCount > 0) {
                TextButton(
                    onClick = onOpenHeatmapOnMap,
                    modifier = Modifier.padding(start = 8.dp, bottom = 6.dp),
                ) {
                    Text("Открыть тепловую карту →", color = tokens.ctaFill)
                }
            }
        }
    }
}

@Composable
private fun MetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    val tokens = LocalComfortTokens.current
    Column(
        modifier =
            modifier
                .clip(RoundedCornerShape(10.dp))
                .background(tokens.paperRaised)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tokens.textMuted,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
            color = tokens.textPrimary,
            maxLines = 1,
        )
    }
}

@Composable
private fun WorkoutHistoryCard(
    workout: Workout,
    track: List<TrackPoint>,
    splits: List<KmSplit>,
    segments: List<SegmentEffort>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onShowOnMap: () -> Unit,
    onExportGpx: () -> Unit,
    onDelete: () -> Unit,
) {
    val tokens = LocalComfortTokens.current
    val type = if (workout.type == ActivityType.RIDE.name) ActivityType.RIDE else ActivityType.RUN
    val isWinter = workout.seasonMode == SeasonMode.WINTER.name
    EditorialPaperCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 14.dp,
        raised = !expanded,
        selected = expanded,
        halftoneIntensity = (0.16f + workout.shadeRatio.toFloat() * 0.5f).coerceIn(0.16f, 0.72f),
        halftoneInk = tokens.shadeAccent,
    ) {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onToggle)
                    .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier =
                        Modifier.clip(RoundedCornerShape(6.dp))
                            .background(tokens.ctaFill.copy(alpha = 0.16f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = type.shortLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.ctaFill,
                    )
                }
                Text(
                    text = workout.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = tokens.textPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stamp(workout.startedAt),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = tokens.textMuted,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = String.format(Locale.US, "%.2f км", workout.distanceM / 1000.0),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = tokens.textPrimary,
                )
                Text(
                    text = SportEngine.formatPrimaryMetric(workout.distanceM, workout.movingSec, type),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = tokens.textSecondary,
                )
                Text(
                    text = SportEngine.formatDuration(workout.movingSec),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = tokens.textSecondary,
                )
            }

            val shadeLabel =
                if (isWinter) "${(workout.shadeRatio * 100).roundToInt()}% от ветра"
                else "${(workout.shadeRatio * 100).roundToInt()}% в тени"
            HalftoneShadeBar(
                shadeFraction = workout.shadeRatio.toFloat(),
                unknown = false,
                accent =
                    if (isWinter) {
                        if (tokens.dark) Color(0xFF6EB5E5) else Color(0xFF20639B)
                    } else {
                        tokens.shadeAccent
                    },
                seasonMode = if (isWinter) SeasonMode.WINTER else SeasonMode.SUMMER,
                height = 10.dp,
            )
            Text(
                text = "+${workout.elevGainM.roundToInt()} м · ${workout.calories} ккал · $shadeLabel" +
                    if (segments.isNotEmpty()) " · ${segments.size} сегм." else "",
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontFamily = TelemetryMonoFont,
                        fontFeatureSettings = "tnum",
                    ),
                color = tokens.textSecondary,
            )

            if (expanded) {
                if (track.size >= 2) {
                    MiniTrackCanvas(
                        points = track,
                        accent = tokens.ctaFill,
                        modifier = Modifier.fillMaxWidth().height(110.dp),
                    )
                    ElevationProfileCanvas(
                        points = track,
                        accent = tokens.shadeAccent,
                        modifier = Modifier.fillMaxWidth().height(64.dp),
                    )
                }

                if (splits.isNotEmpty()) {
                    Text(
                        text = "Сплиты по 1 км",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textPrimary,
                    )
                    splits.forEach { sp ->
                        val metric =
                            if (type == ActivityType.RIDE) {
                                String.format(Locale.US, "%.1f км/ч", sp.speedKmh)
                            } else {
                                "${SportEngine.formatPace(sp.paceSecPerKm)} /км"
                            }
                        val elevStr =
                            if (sp.elevDeltaM >= 0) "+${sp.elevDeltaM.roundToInt()} м"
                            else "${sp.elevDeltaM.roundToInt()} м"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text =
                                    if (sp.distanceM >= 950.0) "Км ${sp.kmIndex}"
                                    else "${sp.distanceM.roundToInt()} м",
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = tokens.textSecondary,
                            )
                            Text(
                                text = "$metric · $elevStr",
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = tokens.textPrimary,
                            )
                        }
                    }
                }

                if (segments.isNotEmpty()) {
                    Text(
                        text = "Сегменты Бишкека",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textPrimary,
                    )
                    segments.forEach { eff ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = eff.segmentName,
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.shadeAccent,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = SportEngine.formatDuration(eff.durationSec),
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = tokens.textPrimary,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onShowOnMap) {
                        Text("На карту", color = tokens.shadeAccent)
                    }
                    TextButton(onClick = onExportGpx) {
                        Text("Экспорт GPX", color = tokens.textPrimary)
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.semantics { contentDescription = "Удалить тренировку" },
                    ) {
                        ComfortVectorIcon(
                            kind = ComfortIconKind.Trash,
                            tint = tokens.danger,
                            size = 18.dp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CareerTotalsCard(workouts: List<Workout>) {
    val tokens = LocalComfortTokens.current
    val runKm = workouts.filter { it.type == ActivityType.RUN.name }.sumOf { it.distanceM } / 1000.0
    val rideKm = workouts.filter { it.type == ActivityType.RIDE.name }.sumOf { it.distanceM } / 1000.0
    val totalClimb = workouts.sumOf { it.elevGainM }.roundToInt()
    val avgShade =
        if (workouts.isEmpty()) 0
        else (workouts.map { it.shadeRatio }.average() * 100.0).roundToInt()

    EditorialPaperCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 14.dp,
        raised = false,
        cropMarks = true,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Итоги профиля",
                style = MaterialTheme.typography.titleMedium,
                color = tokens.textPrimary,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile("Бег", String.format(Locale.US, "%.1f км", runKm), Modifier.weight(1f))
                MetricTile("Вело", String.format(Locale.US, "%.1f км", rideKm), Modifier.weight(1f))
                MetricTile("Набор", "+$totalClimb м", Modifier.weight(1f))
            }
            Text(
                text = "Всего тренировок: ${workouts.size} · Средний комфорт тени/ветра: $avgShade%",
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = tokens.textSecondary,
            )
        }
    }
}

@Composable
private fun PersonalRecordsCard(records: List<PersonalRecord>) {
    val tokens = LocalComfortTokens.current
    EditorialPaperCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 14.dp,
        raised = false,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Личные рекорды (PR)",
                style = MaterialTheme.typography.titleMedium,
                color = tokens.textPrimary,
            )
            if (records.isEmpty()) {
                Text(
                    text = "Рекорды появятся автоматически после первой дистанции от 400 м (бег) или 1 км (вело).",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
            } else {
                records.forEach { pr ->
                    val metric =
                        if (pr.type == ActivityType.RIDE) {
                            String.format(Locale.US, "%.1f км/ч", pr.speedKmh)
                        } else {
                            "${SportEngine.formatPace(pr.paceSecPerKm)} /км"
                        }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${pr.type.shortLabel} · ${pr.label}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = tokens.textPrimary,
                        )
                        Text(
                            text = "${SportEngine.formatDuration(pr.bestSec)} ($metric)",
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = tokens.ctaFill,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BishkekSegmentsCard(
    workouts: List<Workout>,
    parseSegments: (Workout) -> List<SegmentEffort>,
) {
    val tokens = LocalComfortTokens.current
    val bestBySeg =
        remember(workouts) {
            val map = HashMap<String, SegmentEffort>()
            for (w in workouts) {
                for (eff in parseSegments(w)) {
                    val prev = map[eff.segmentId]
                    if (prev == null || eff.durationSec < prev.durationSec) {
                        map[eff.segmentId] = eff
                    }
                }
            }
            map
        }

    EditorialPaperCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 14.dp,
        raised = false,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Сегменты Бишкека",
                style = MaterialTheme.typography.titleMedium,
                color = tokens.textPrimary,
            )
            SportEngine.BISHKEK_SEGMENTS.forEach { seg ->
                val best = bestBySeg[seg.id]
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${seg.type.shortLabel} · ${seg.name}",
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.textPrimary,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text =
                                if (best != null) "PR ${SportEngine.formatDuration(best.durationSec)}"
                                else String.format(Locale.US, "≈%.1f км", seg.approxKm),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = if (best != null) tokens.ctaFill else tokens.textMuted,
                        )
                    }
                    Text(
                        text = seg.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun LoopGeneratorCard(
    startLabel: String,
    activityType: ActivityType,
    targetKm: Int,
    seasonMode: SeasonMode,
    busy: Boolean,
    message: String,
    results: List<Walk>,
    onSelectType: (ActivityType) -> Unit,
    onSelectKm: (Int) -> Unit,
    onGenerate: () -> Unit,
    onOpenLoop: (Walk, Int) -> Unit,
) {
    val tokens = LocalComfortTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        EditorialPaperCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 16.dp,
            raised = false,
            cropMarks = true,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Генератор кольцевых маршрутов",
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.textPrimary,
                )
                Text(
                    text =
                        "Старт и финиш: $startLabel · " +
                            if (seasonMode == SeasonMode.WINTER) "укрытие от ветра"
                            else "максимум тени (рост с карты)",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActivityType.entries.forEach { t ->
                        LiquidGlassChip(
                            label = t.label,
                            selected = activityType == t,
                            onClick = { onSelectType(t) },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LOOP_DISTANCES.forEach { km ->
                        LiquidGlassChip(
                            label = "$km км",
                            selected = targetKm == km,
                            onClick = { onSelectKm(km) },
                        )
                    }
                }
                LiquidPrimaryButton(
                    text =
                        if (busy) "Строим кольца…"
                        else "Сгенерировать кольцо · $targetKm км",
                    onClick = onGenerate,
                    enabled = !busy,
                    loading = busy,
                )
                if (message.isNotBlank()) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
            }
        }

        results.take(3).forEachIndexed { idx, walk ->
            val pct = (walk.shade * 100).roundToInt()
            val mins = (walk.seconds / 60).roundToInt().coerceAtLeast(1)
            val comfortText =
                if (seasonMode == SeasonMode.WINTER) "≈$pct% от ветра" else "≈$pct% в тени"
            EditorialPaperCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 14.dp,
                raised = false,
                halftoneIntensity = (0.18f + walk.shade.toFloat() * 0.6f).coerceIn(0.18f, 0.85f),
                halftoneInk = tokens.shadeAccent,
            ) {
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .clickable(role = Role.Button) { onOpenLoop(walk, idx) }
                            .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "Кольцо #${idx + 1} · ${String.format(Locale.US, "%.2f км", walk.km)}",
                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                            color = tokens.textPrimary,
                        )
                        Text(
                            text = "≈$mins мин · $comfortText",
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = tokens.shadeAccent,
                        )
                    }
                    Text(
                        text = "На карту →",
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.ctaFill,
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniTrackCanvas(
    points: List<TrackPoint>,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalComfortTokens.current
    Canvas(
        modifier =
            modifier
                .clip(RoundedCornerShape(10.dp))
                .background(tokens.paperRaised)
                .padding(10.dp)
    ) {
        if (points.size < 2) return@Canvas
        var minLon = points[0].lon
        var maxLon = points[0].lon
        var minLat = points[0].lat
        var maxLat = points[0].lat
        for (p in points) {
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
        }
        val spanLon = (maxLon - minLon).coerceAtLeast(1e-5)
        val spanLat = (maxLat - minLat).coerceAtLeast(1e-5)
        val path = Path()
        for (i in points.indices) {
            val x = ((points[i].lon - minLon) / spanLon).toFloat() * size.width
            val y = (1f - ((points[i].lat - minLat) / spanLat).toFloat()) * size.height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = accent,
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        // Start & end markers
        val sx = ((points.first().lon - minLon) / spanLon).toFloat() * size.width
        val sy = (1f - ((points.first().lat - minLat) / spanLat).toFloat()) * size.height
        val ex = ((points.last().lon - minLon) / spanLon).toFloat() * size.width
        val ey = (1f - ((points.last().lat - minLat) / spanLat).toFloat()) * size.height
        drawCircle(tokens.shadeAccent, radius = 4.dp.toPx(), center = Offset(sx, sy))
        drawCircle(accent, radius = 4.dp.toPx(), center = Offset(ex, ey))
    }
}

@Composable
private fun ElevationProfileCanvas(
    points: List<TrackPoint>,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalComfortTokens.current
    Canvas(
        modifier =
            modifier
                .clip(RoundedCornerShape(10.dp))
                .background(tokens.paperRaised)
                .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        if (points.size < 2) return@Canvas
        val alts =
            DoubleArray(points.size) { i ->
                val a = points[i].altM
                if (a.isFinite() && a > 100.0) a
                else SportEngine.estimateBishkekElevationM(points[i].lon, points[i].lat)
            }
        val minAlt = alts.minOrNull() ?: return@Canvas
        val maxAlt = alts.maxOrNull() ?: return@Canvas
        val span = (maxAlt - minAlt).coerceAtLeast(5.0)

        val line = Path()
        val fill = Path()
        for (i in alts.indices) {
            val x = (i.toFloat() / (alts.size - 1)) * size.width
            val y = (1f - ((alts[i] - minAlt) / span).toFloat()) * size.height
            if (i == 0) {
                line.moveTo(x, y)
                fill.moveTo(x, size.height)
                fill.lineTo(x, y)
            } else {
                line.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(size.width, size.height)
        fill.close()
        drawPath(fill, color = accent.copy(alpha = 0.22f))
        drawPath(line, color = accent, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}
