package kg.comfort.path

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.*
import androidx.work.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.maplibre.android.MapLibre

internal val BISHKEK_ZONE: ZoneId = ZoneId.of("Asia/Bishkek")
private val STAMP_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM HH:mm")

private fun traceSection(name: String, block: () -> Unit) {
    if (android.os.Build.VERSION.SDK_INT == 0) {
        block()
        return
    }
    android.os.Trace.beginSection(name)
    try {
        block()
    } finally {
        android.os.Trace.endSection()
    }
}

@dagger.hilt.android.lifecycle.HiltViewModel
class CityModel internal constructor(
    val repo: Repository,
    private val scopeOverride: CoroutineScope?,
) : ViewModel() {
    @javax.inject.Inject constructor(repo: Repository) : this(repo, null)

    private val modelScope: CoroutineScope
        get() = scopeOverride ?: viewModelScope

    private val reload = MutableStateFlow(0)

    fun retry() {
        reload.value++
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> watch(source: Flow<List<T>>) =
        reload
            .flatMapLatest {
                source
                    .map<List<T>, ListState<T>> { ListState.Ready(it) }
                    .onStart { emit(ListState.Loading) }
                    .catch { emit(ListState.Failed) }
            }
            .stateIn(modelScope, SharingStarted.WhileSubscribed(5000), ListState.Loading)

    val places = watch(repo.places)
    val purchases = watch(repo.purchases)
    val saved = watch(repo.saved)
    val workouts = watch(repo.workouts)
    val sessionId: String = java.util.UUID.randomUUID().toString()
    var a by mutableStateOf(Hit("Ала-Тоо", Point(74.6037, 42.8757)))
    var b by mutableStateOf(Hit("Парк Панфилова", Point(74.598, 42.8802)))
    var startField by mutableStateOf(true)
    var searching by mutableStateOf(false)
        private set
    var picking by mutableStateOf(false)
        private set
    var query by mutableStateOf("")
    var hits by mutableStateOf(listOf<Hit>())

    private data class RouteInput(val from: Hit, val to: Hit, val departure: Long)

    private data class RouteResult(val input: RouteInput, val walks: List<Walk>)

    private var result by mutableStateOf<RouteResult?>(null)
    val walks
        get() = result?.walks.orEmpty()

    var limit by mutableIntStateOf(25)
    var minShade by mutableIntStateOf(0)
        private set
    var seasonMode by mutableStateOf(SeasonMode.SUMMER)
        private set
    var quietMode by mutableStateOf(false)
        private set
    var showComfortPois by mutableStateOf(false)
        private set
    var comfortPois by mutableStateOf<List<ComfortPoi>>(emptyList())
        private set
    var routePoiCounts by mutableStateOf<Map<ComfortPoiKind, Int>>(emptyMap())
        private set
    var personHeightCm by mutableIntStateOf(190)
        private set
    var weather by mutableStateOf<BishkekWeather?>(null)
        private set
    var windFromDegOverride by mutableStateOf<Double?>(null)
        private set
    var visibleShadows by mutableStateOf<List<List<Point>>>(emptyList())
        private set
    var showHeatmap by mutableStateOf(false)
        private set
    var heatmapTracks by mutableStateOf<List<List<Point>>>(emptyList())
        private set
    var loopResults by mutableStateOf<List<Walk>>(emptyList())
        private set
    var loopBusy by mutableStateOf(false)
        private set
    var loopMessage by mutableStateOf("")
        private set
    var blinkProfile by mutableStateOf(BlinkProfile(userId = "u-local"))
        private set
    var showFriendsOnMap by mutableStateOf(true)
        private set
    var remoteFriends by mutableStateOf<List<FriendPin>>(emptyList())
        private set
    var blinkNotice by mutableStateOf("")
        private set
    private var frozenAnchor: Point? = null
    val visibleFriends by derivedStateOf {
        val base =
            if (blinkProfile.demoEnabled) BlinkEngine.demoFriends(Instant.now().epochSecond)
            else emptyList()
        if (remoteFriends.isEmpty()) base else remoteFriends + base
    }
    var epoch by mutableLongStateOf(Instant.now().epochSecond)
    var message by mutableStateOf("")
    var searchMessage by mutableStateOf("")
        private set

    val personHeightM: Double
        get() = personHeightCm / 100.0

    val effectiveWindFromDeg: Double
        get() = windFromDegOverride ?: weather?.windFromDeg ?: 315.0

    val effectiveWindSpeedMs: Double
        get() = weather?.windSpeedMs ?: 4.0

    var routeFailed by mutableStateOf(false)
        private set

    var routeRequestId by mutableIntStateOf(0)
        private set

    var busy by mutableStateOf(false)
    var showFast by mutableStateOf(false)
        private set

    var selectionId by mutableIntStateOf(0)
        private set

    var routePresentationId by mutableIntStateOf(0)
        private set

    var openSavedEventId by mutableIntStateOf(0)
        private set

    var closeSearchEventId by mutableIntStateOf(0)
        private set

    val fastWalk by derivedStateOf { walks.firstOrNull() }
    val shaded by derivedStateOf { comfortable(walks, limit, minShade) }
    val hasShadierOutsideLimit by derivedStateOf {
        comfortable(walks, Int.MAX_VALUE, minShade) != null
    }
    val selectedIsFast by derivedStateOf { showFast || shaded == null }
    val selected by derivedStateOf { if (selectedIsFast) fastWalk else shaded }

    private data class SaveSelection(val input: RouteInput, val walk: Walk)

    private var savedSelections by mutableStateOf(setOf<SaveSelection>())
    var saving by mutableStateOf(false)
        private set

    val selectionSaved by derivedStateOf {
        val current = result?.input ?: return@derivedStateOf false
        val w = selected ?: return@derivedStateOf false
        SaveSelection(current, w) in savedSelections
    }

    private var searchJob: Job? = null
    private var routeJob: Job? = null
    private var shadowJob: Job? = null
    private var lastViewport: DoubleArray? = null
    private var operation = 0

    init {
        modelScope.launch { repo.seed() }
        modelScope.launch { repo.prewarm() }
        modelScope.launch {
            runCatching {
                repo.personHeightCm.collect { savedCm ->
                    if (personHeightCm != savedCm) {
                        personHeightCm = savedCm
                        refreshViewportShadows()
                    }
                }
            }
        }
        modelScope.launch {
            runCatching {
                repo.seasonMode.collect { savedMode ->
                    if (seasonMode != savedMode) {
                        seasonMode = savedMode
                        refreshViewportShadows()
                    }
                }
            }
        }
        modelScope.launch {
            weather = runCatching { repo.weather() }.getOrNull()
        }
        modelScope.launch {
            runCatching {
                repo.blinkProfile.collect { saved ->
                    blinkProfile = saved
                }
            }
        }
        modelScope.launch {
            repo.blinkClient?.remotePeers?.collect { peers ->
                remoteFriends = peers
            }
        }
    }

    private fun invalidate(clearResult: Boolean = true) {
        operation++
        routeJob?.cancel()
        busy = false
        if (clearResult) result = null
        routeFailed = false
        message = ""
    }

    fun openSearch(isStart: Boolean) {
        startField = isStart
        search("")
        searching = true
        picking = false
    }

    fun startPicking() {
        searching = false
        picking = true
    }

    fun closeSearch() {
        searching = false
        picking = false
        search("")
    }

    fun pick(hit: Hit) {
        invalidate()
        if (startField) a = hit else b = hit
        startField = !startField
        closeSearch()
        message = ""
    }

    fun selectDestination(hit: Hit) {
        invalidate()
        b = hit
        closeSearch()
        closeSearchEventId++
    }

    fun swapEndpoints() {
        invalidate()
        val prevA = a
        a = b
        b = prevA
    }

    fun openSaved(savedRoute: Saved, walk: Walk) {
        invalidate()
        closeSearch()
        val parts = savedRoute.title.split(" → ", limit = 2)
        val fromPoint = walk.points.firstOrNull() ?: a.point
        val toPoint = walk.points.lastOrNull() ?: b.point
        val fromLabel = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "Точка А"
        val toLabel = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "Точка Б"
        val fromHit = Hit(fromLabel, fromPoint)
        val toHit = Hit(toLabel, toPoint)
        a = fromHit
        b = toHit
        epoch = savedRoute.epoch
        val input = RouteInput(fromHit, toHit, savedRoute.epoch)
        result = RouteResult(input, listOf(walk))
        showFast = true
        routePresentationId++
        openSavedEventId++
        savedSelections = (savedSelections + SaveSelection(input, walk)).toList().takeLast(8).toSet()
    }

    fun search(value: String) {
        searchJob?.cancel()
        query = value
        searchMessage = ""
        val trimmed = value.trim()
        if (trimmed.length < 2) {
            hits = emptyList()
            return
        }
        searchJob =
            modelScope.launch {
                try {
                    val local = repo.searchLocal(trimmed)
                    if (local.isNotEmpty()) {
                        hits = local
                        searchMessage = ""
                        return@launch
                    }
                    hits = emptyList()
                    delay(250)
                    searchMessage = "Поиск адреса…"
                    val remote = repo.searchRemote(trimmed)
                    hits = remote
                    searchMessage =
                        if (remote.isEmpty()) "Адрес не найден. Выберите точку на карте" else ""
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    searchMessage = "Поиск недоступен. Повторите ввод или выберите точку"
                }
            }
    }

    fun calculate() {
        if (busy) return
        requestRoute(keepPreviousResult = false)
    }

    fun departAt(time: Long) {
        if (epoch == time) return
        val hasExisting = result != null
        val recalculate = busy || hasExisting
        epoch = time
        refreshViewportShadows()
        if (recalculate) requestRoute(keepPreviousResult = hasExisting)
    }

    fun previewEpoch(time: Long) {
        if (epoch == time) return
        epoch = time
        refreshViewportShadows()
    }

    fun commitPreviewEpoch() {
        val hasExisting = result != null
        if (busy || hasExisting) {
            requestRoute(keepPreviousResult = hasExisting)
        }
    }

    fun selectSeasonMode(mode: SeasonMode) {
        if (seasonMode == mode) return
        seasonMode = mode
        modelScope.launch { runCatching { repo.saveSeasonMode(mode) } }
        refreshViewportShadows()
        val hasExisting = result != null
        if (busy || hasExisting) {
            requestRoute(keepPreviousResult = hasExisting)
        }
    }

    fun selectQuietMode(enabled: Boolean) {
        if (quietMode == enabled) return
        quietMode = enabled
        val hasExisting = result != null
        if (busy || hasExisting) {
            requestRoute(keepPreviousResult = hasExisting)
        }
    }

    fun selectShowComfortPois(enabled: Boolean) {
        showComfortPois = enabled
        if (enabled && comfortPois.isEmpty()) {
            modelScope.launch {
                comfortPois = runCatching { repo.allComfortPois() }.getOrDefault(emptyList())
            }
        }
    }

    private fun refreshRoutePois(walk: Walk?) {
        if (walk == null) {
            routePoiCounts = emptyMap()
            return
        }
        modelScope.launch {
            routePoiCounts = runCatching { repo.poisAlong(walk) }.getOrDefault(emptyMap())
        }
    }

    fun selectPersonHeightCm(cm: Int) {
        val clamped = cm.coerceIn(140, 220)
        if (personHeightCm == clamped) return
        personHeightCm = clamped
        modelScope.launch { runCatching { repo.savePersonHeightCm(clamped) } }
        refreshViewportShadows()
        val hasExisting = result != null
        if (busy || hasExisting) {
            requestRoute(keepPreviousResult = hasExisting)
        }
    }

    fun selectWindFromDeg(deg: Double?) {
        if (windFromDegOverride == deg) return
        windFromDegOverride = deg
        val hasExisting = result != null
        if (seasonMode == SeasonMode.WINTER && (busy || hasExisting)) {
            requestRoute(keepPreviousResult = hasExisting)
        }
    }

    fun updateViewportShadows(
        minLon: Double,
        maxLon: Double,
        minLat: Double,
        maxLat: Double,
        zoom: Double,
    ) {
        lastViewport = doubleArrayOf(minLon, maxLon, minLat, maxLat, zoom)
        refreshViewportShadows()
    }

    private fun refreshViewportShadows() {
        val vp = lastViewport ?: return
        val zoom = vp[4]
        if (seasonMode == SeasonMode.WINTER || zoom < 14.0) {
            shadowJob?.cancel()
            if (visibleShadows.isNotEmpty()) visibleShadows = emptyList()
            return
        }
        val curEpoch = epoch
        val curHeightM = personHeightM
        shadowJob?.cancel()
        shadowJob =
            modelScope.launch {
                val polygons =
                    runCatching {
                        repo.projectShadows(
                            minLon = vp[0],
                            maxLon = vp[1],
                            minLat = vp[2],
                            maxLat = vp[3],
                            epoch = curEpoch,
                            personHeightM = curHeightM,
                            maxPolygons = 380,
                        )
                    }.getOrDefault(emptyList())
                visibleShadows = polygons
            }
    }

    fun setDetour(value: Int) {
        limit = value
        if (comfortable(walks, value, minShade) == null) showFast = true
    }

    fun selectMinShade(percent: Int) {
        if (minShade == percent) return
        minShade = percent
        if (walks.isNotEmpty()) {
            showFast = comfortable(walks, limit, percent) == null
        }
        selectionId++
    }

    fun selectRoute(fast: Boolean) {
        if (showFast == fast) return
        selectionId++
        traceSection("route select tap #$selectionId") { showFast = fast }
        refreshRoutePois(selected)
    }

    private fun requestRoute(keepPreviousResult: Boolean) {
        val prevShowFast = showFast
        val previousWalks = if (keepPreviousResult) result?.walks.orEmpty() else emptyList()
        invalidate(clearResult = !keepPreviousResult)
        busy = true
        val input = RouteInput(a, b, epoch)
        val requestId = operation
        routeRequestId = requestId
        val trace = android.os.Build.VERSION.SDK_INT >= 29
        traceSection("route tap #$requestId") {}
        routeJob =
            modelScope.launch {
                if (trace) android.os.Trace.beginAsyncSection("route total", requestId)
                try {
                    val routes =
                        repo.routes(
                            a = input.from.point,
                            b = input.to.point,
                            epoch = input.departure,
                            requestId = requestId,
                            personHeightM = personHeightM,
                            seasonMode = seasonMode,
                            windFromDeg = effectiveWindFromDeg,
                            windSpeedMs = effectiveWindSpeedMs,
                            quietMode = quietMode,
                        )
                    if (operation == requestId) {
                        traceSection("route publish #$requestId") {
                            result = RouteResult(input, routes)
                            routePresentationId++
                            val hasShaded = comfortable(routes, limit, minShade) != null
                            showFast =
                                if (!hasShaded) true
                                else if (keepPreviousResult) prevShowFast
                                else false
                        }
                        refreshRoutePois(selected)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (
                        keepPreviousResult &&
                            previousWalks.isNotEmpty() &&
                            e !is IllegalArgumentException
                    ) {
                        val local =
                            try {
                                repo.rescore(
                                    walks = previousWalks,
                                    epoch = input.departure,
                                    requestId = requestId,
                                    personHeightM = personHeightM,
                                    seasonMode = seasonMode,
                                    windFromDeg = effectiveWindFromDeg,
                                )
                            } catch (localError: Exception) {
                                if (localError is CancellationException) throw localError
                                null
                            }
                        if (local != null && operation == requestId) {
                            result = RouteResult(input, local)
                            routePresentationId++
                            val hasShaded = comfortable(local, limit, minShade) != null
                            showFast = if (!hasShaded) true else prevShowFast
                            routeFailed = false
                            message = "Нет сети · тень пересчитана локально"
                            return@launch
                        }
                    }
                    if (operation == requestId) {
                        result = null
                        routeFailed = true
                        message =
                            when (e) {
                                is IllegalArgumentException ->
                                    e.message ?: "Проверьте выбранные точки"
                                is java.net.SocketTimeoutException ->
                                    "Сервис маршрутов не ответил вовремя"
                                else -> "Маршрут недоступен. Проверьте подключение"
                            }
                    }
                } finally {
                    if (trace) android.os.Trace.endAsyncSection("route total", requestId)
                    if (operation == requestId) busy = false
                }
            }
    }

    fun save() {
        if (saving || selectionSaved || busy) return
        val w = selected ?: return
        val input = result?.input ?: return
        saving = true
        message = ""
        modelScope.launch {
            try {
                repo.save(input.from.label + " → " + input.to.label, w, input.departure)
                savedSelections =
                    (savedSelections + SaveSelection(input, w)).toList().takeLast(8).toSet()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (result?.input == input)
                    message = "Не удалось сохранить маршрут. Попробуйте снова"
            } finally {
                saving = false
            }
        }
    }

    fun deleteSaved(id: Int) {
        val currentState = saved.value
        val match =
            if (currentState is ListState.Ready) {
                currentState.items.find { it.first.id == id }
            } else {
                null
            }
        savedSelections =
            if (match != null) {
                val (s, w) = match
                savedSelections.filterNot { it.input.departure == s.epoch && it.walk == w }.toSet()
            } else {
                emptySet()
            }
        modelScope.launch { repo.deleteSaved(id) }
    }

    fun purchase(title: String, id: Int = 0, done: Boolean = false) {
        if (title.isNotBlank())
            modelScope.launch { repo.purchase(Purchase(id, title.trim(), done)) }
    }

    fun deletePurchase(id: Int) {
        modelScope.launch { repo.deletePurchase(id) }
    }

    fun selectShowHeatmap(enabled: Boolean) {
        showHeatmap = enabled
        if (enabled) refreshHeatmapTracks()
    }

    private fun refreshHeatmapTracks() {
        modelScope.launch {
            val items = (workouts.value as? ListState.Ready)?.items.orEmpty()
            heatmapTracks =
                withContext(Dispatchers.Default) {
                    items.mapNotNull { w ->
                        val pts = repo.parseTrack(w).map { it.toPoint() }
                        pts.takeIf { it.size >= 2 }
                    }
                }
        }
    }

    fun finishAndSaveWorkout() {
        val snapshot = SportTrackerStore.state.value
        val type = snapshot.activityType
        val pts = snapshot.points
        SportTrackerStore.reset(type)
        if (pts.size < 2 || snapshot.distanceM < 30.0) {
            SportTrackerStore.update {
                it.copy(statusMessage = "Слишком короткий трек (< 30 м) — не сохранён")
            }
            return
        }
        val title =
            "${type.label} · ${String.format(java.util.Locale.US, "%.2f км", snapshot.distanceM / 1000.0)}"
        modelScope.launch {
            runCatching {
                repo.saveRecordedWorkout(
                    title = title,
                    type = type,
                    startedAt =
                        snapshot.startedAtEpoch.takeIf { it > 0L } ?: Instant.now().epochSecond,
                    points = pts,
                    personHeightM = personHeightM,
                    seasonMode = seasonMode,
                    windFromDeg = effectiveWindFromDeg,
                )
            }
            if (showHeatmap) refreshHeatmapTracks()
        }
    }

    fun deleteWorkout(id: Int) {
        modelScope.launch {
            repo.deleteWorkout(id)
            if (showHeatmap) refreshHeatmapTracks()
        }
    }

    fun generateLoopRoutes(targetKm: Double, type: ActivityType) {
        if (loopBusy) return
        loopBusy = true
        loopMessage = ""
        modelScope.launch {
            try {
                val loops =
                    repo.planLoop(
                        start = a.point,
                        targetKm = targetKm,
                        epoch = epoch,
                        activityType = type,
                        personHeightM = personHeightM,
                        seasonMode = seasonMode,
                        windFromDeg = effectiveWindFromDeg,
                        windSpeedMs = effectiveWindSpeedMs,
                    )
                loopResults = loops
                loopMessage =
                    if (loops.isEmpty()) "Не удалось построить кольцо из выбранной точки"
                    else "Найдено колец: ${loops.size} · выберите лучшее"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loopMessage = e.message ?: "Ошибка построения кольца"
            } finally {
                loopBusy = false
            }
        }
    }

    fun openLoopOnMap(walk: Walk, type: ActivityType, index: Int) {
        invalidate()
        closeSearch()
        val label = "${type.shortLabel}-кольцо #$index (${String.format(java.util.Locale.US, "%.1f км", walk.km)})"
        val startPt = walk.points.firstOrNull() ?: a.point
        val endPt = walk.points.lastOrNull() ?: startPt
        val fromHit = Hit(a.label, startPt)
        val toHit = Hit(label, endPt)
        a = fromHit
        b = toHit
        val input = RouteInput(fromHit, toHit, epoch)
        result = RouteResult(input, listOf(walk))
        showFast = true
        routePresentationId++
        openSavedEventId++
    }

    fun openWorkoutOnMap(workout: Workout, track: List<TrackPoint>) {
        val pts = track.map { it.toPoint() }
        if (pts.size < 2) return
        invalidate()
        closeSearch()
        val walk =
            Walk(
                points = pts,
                seconds = workout.movingSec.coerceAtLeast(1).toDouble(),
                km = workout.distanceM / 1000.0,
                shade = workout.shadeRatio,
                unknown = 0.0,
            )
        val fromHit = Hit(workout.title, pts.first())
        val toHit = Hit("Финиш", pts.last())
        a = fromHit
        b = toHit
        epoch = workout.startedAt
        val input = RouteInput(fromHit, toHit, workout.startedAt)
        result = RouteResult(input, listOf(walk))
        showFast = true
        routePresentationId++
        openSavedEventId++
    }

    fun theme(dark: Boolean) {
        modelScope.launch { repo.theme(dark) }
    }

    fun selectHalftoneMinimal(minimal: Boolean) {
        modelScope.launch { repo.saveHalftoneMinimal(minimal) }
    }

    fun selectShowFriendsOnMap(enabled: Boolean) {
        showFriendsOnMap = enabled
    }

    fun selectBlinkDemoEnabled(enabled: Boolean) {
        val next = blinkProfile.copy(demoEnabled = enabled)
        blinkProfile = next
        modelScope.launch { runCatching { repo.saveBlinkProfile(next) } }
    }

    fun selectGhostMode(mode: GhostMode, ctx: android.content.Context) {
        val liveLoc = BlinkRealtimeClient.readLastKnownLocation(ctx)?.first ?: a.point
        if (mode == GhostMode.FROZEN && frozenAnchor == null) {
            frozenAnchor = liveLoc
        } else if (mode != GhostMode.FROZEN) {
            frozenAnchor = null
        }
        val next = blinkProfile.copy(ghostMode = mode)
        blinkProfile = next
        modelScope.launch { runCatching { repo.saveBlinkProfile(next) } }
        publishBlinkPresence(ctx)
        blinkNotice = "Ghost Mode: ${mode.label} (${mode.subtitle})"
    }

    fun connectBlinkServer(
        ctx: android.content.Context,
        name: String,
        roomCode: String,
        serverUrl: String,
    ) {
        val cleanName = name.trim().ifEmpty { "Я" }
        val cleanRoom =
            roomCode.trim().uppercase().filter { it.isLetterOrDigit() || it == '-' }.ifEmpty { "BISH-42" }
        val cleanUrl = serverUrl.trim()
        val next =
            blinkProfile.copy(
                name = cleanName,
                roomCode = cleanRoom,
                serverUrl = cleanUrl,
            )
        blinkProfile = next
        modelScope.launch { runCatching { repo.saveBlinkProfile(next) } }
        if (cleanUrl.isBlank()) {
            blinkNotice = "Укажите URL сервера (например, http://192.168.1.10:8088)"
            return
        }
        val client = repo.blinkClient ?: return
        if (client.connectionState.value != BlinkConnectionState.CONNECTED) {
            client.connect(cleanUrl, cleanRoom, next.userId)
            blinkNotice = "Подключаемся к комнате $cleanRoom…"
            modelScope.launch {
                delay(700)
                publishBlinkPresence(ctx)
            }
        } else {
            publishBlinkPresence(ctx)
            blinkNotice = "Геопозиция обновлена в комнате $cleanRoom"
        }
    }

    fun disconnectBlinkServer() {
        repo.blinkClient?.disconnect()
        blinkNotice = "Отключено от сервера"
    }

    private fun publishBlinkPresence(ctx: android.content.Context) {
        val client = repo.blinkClient ?: return
        val locPair = BlinkRealtimeClient.readLastKnownLocation(ctx)
        val point = locPair?.first ?: a.point
        val speed = locPair?.second ?: 0.0
        val battery = BlinkRealtimeClient.readBatteryPercent(ctx)
        client.sendPresence(
            name = blinkProfile.name,
            point = point,
            speedMps = speed,
            batteryPct = battery,
            ghostMode = blinkProfile.ghostMode,
            frozenAnchor = frozenAnchor,
        )
    }

    fun sendBlinkPing(friend: FriendPin, emoji: String) {
        val sent = repo.blinkClient?.sendPing(blinkProfile.name, emoji, "Для ${friend.name}") == true
        blinkNotice =
            if (sent) "$emoji Пинг отправлен в комнату (${friend.name})"
            else "$emoji Пинг для ${friend.name} (демо-режим)"
    }

    fun routeToFriend(friend: FriendPin) {
        selectDestination(Hit(friend.name, friend.toPoint()))
        calculate()
    }

    fun routeToMeetFriend(friend: FriendPin) {
        modelScope.launch {
            val spot =
                repo.findMeetSpot(
                    me = a.point,
                    friend = friend.toPoint(),
                    epoch = epoch,
                    personHeightM = personHeightM,
                    seasonMode = seasonMode,
                    windFromDeg = effectiveWindFromDeg,
                )
            selectDestination(Hit("Встреча · ${spot.label}", spot.point))
            calculate()
        }
    }

    override fun onCleared() {
        repo.blinkClient?.disconnect()
        super.onCleared()
    }
}

@dagger.hilt.android.AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val vm: CityModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle =
                SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
        )
        window.attributes = window.attributes.apply { preferredRefreshRate = 120f }
        MapLibre.getInstance(this)
        setContent {
            val pref by vm.repo.darkTheme.collectAsStateWithLifecycle(initialValue = null)
            val halftoneMinimal by vm.repo.halftoneMinimal.collectAsStateWithLifecycle(initialValue = false)
            val dark = pref ?: true
            val darkReady = pref != null
            SideEffect {
                androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
                window.decorView.setBackgroundColor(
                    if (dark) 0xff0d0e10.toInt() else 0xfff4f3ef.toInt()
                )
            }
            ComfortTheme(dark = dark, halftoneMinimal = halftoneMinimal) {
                val tokens = LocalComfortTokens.current
                val density = LocalDensity.current
                val nav = rememberNavController()
                val entry by nav.currentBackStackEntryAsState()
                val tabs = remember { listOf("map", "sport", "friends", "places", "settings") }
                val tabLabels = remember { listOf("Карта", "Спорт", "Друзья", "Места", "Настройки") }
                var dockHeightPx by remember { mutableIntStateOf(0) }
                val dockInsetDp =
                    if (dockHeightPx > 0) with(density) { dockHeightPx.toDp() } else 92.dp
                val currentRoute = entry?.destination?.route
                val selectedTabIndex =
                    when {
                        currentRoute == "sport" -> 1
                        currentRoute == "friends" -> 2
                        currentRoute?.substringBefore('/') == "places" -> 3
                        currentRoute == "settings" || currentRoute == "shopping" -> 4
                        else -> 0
                    }
                fun go(route: String) {
                    nav.navigate(route) {
                        popUpTo("map") { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
                Box(Modifier.fillMaxSize().background(tokens.canvasBg)) {
                    NavHost(
                        navController = nav,
                        startDestination = "map",
                        modifier = Modifier.fillMaxSize(),
                        enterTransition = {
                            fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.985f)
                        },
                        exitTransition = { fadeOut(tween(150)) },
                        popEnterTransition = {
                            fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.985f)
                        },
                        popExitTransition = { fadeOut(tween(150)) },
                    ) {
                        composable("map") {
                            RouteScreen(
                                model = vm,
                                dark = dark,
                                darkReady = darkReady,
                                bottomDockInset = dockInsetDp + 6.dp,
                            )
                        }
                        composable("sport") {
                            SportScreen(
                                model = vm,
                                bottomDockInset = dockInsetDp + 6.dp,
                                onOpenMap = { go("map") },
                            )
                        }
                        composable("friends") {
                            FriendsScreen(
                                model = vm,
                                bottomDockInset = dockInsetDp + 6.dp,
                                onOpenMap = { go("map") },
                            )
                        }
                        composable("places") {
                            Box(Modifier.fillMaxSize()) {
                                AtmosphericBackdrop(Modifier.fillMaxSize())
                                Column(
                                    Modifier.fillMaxSize()
                                        .statusBarsPadding()
                                        .imePadding()
                                        .padding(horizontal = 16.dp)
                                ) {
                                    Spacer(Modifier.height(16.dp))
                                    Text(
                                        text = "Фотоместа",
                                        style = MaterialTheme.typography.headlineMedium,
                                        color = tokens.textPrimary,
                                    )
                                    Text(
                                        text = "Зелёные и тенистые точки Бишкека",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.textSecondary,
                                        modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
                                    )
                                    DataList(vm.places, vm::retry) { places ->
                                        LazyColumn(
                                            contentPadding =
                                                PaddingValues(bottom = dockInsetDp + 20.dp),
                                            verticalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            items(places, key = { it.id }) { place ->
                                                EditorialPaperCard(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    cornerRadius = 14.dp,
                                                    raised = false,
                                                    halftoneIntensity = 0.34f,
                                                    halftoneInk = tokens.shadeAccent,
                                                ) {
                                                    Row(
                                                        modifier =
                                                            Modifier.fillMaxWidth()
                                                                .clickable(role = Role.Button) {
                                                                    nav.navigate(
                                                                        "places/" + place.id
                                                                    )
                                                                }
                                                                .padding(12.dp),
                                                        verticalAlignment =
                                                            Alignment.CenterVertically,
                                                        horizontalArrangement =
                                                            Arrangement.spacedBy(12.dp),
                                                    ) {
                                                        PlaceThumbnail(place)
                                                        Column(Modifier.weight(1f)) {
                                                            Text(
                                                                text = place.title,
                                                                style =
                                                                    MaterialTheme.typography
                                                                        .titleMedium,
                                                                color = tokens.textPrimary,
                                                                maxLines = 2,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                            Spacer(Modifier.height(4.dp))
                                                            Text(
                                                                text =
                                                                    String.format(
                                                                        java.util.Locale.US,
                                                                        "%.4f, %.4f",
                                                                        place.lat,
                                                                        place.lon,
                                                                    ),
                                                                style =
                                                                    MaterialTheme.typography
                                                                        .labelSmall
                                                                        .copy(
                                                                            fontFeatureSettings =
                                                                                "tnum"
                                                                        ),
                                                                color = tokens.textMuted,
                                                            )
                                                        }
                                                        ComfortVectorIcon(
                                                            kind = ComfortIconKind.ArrowForward,
                                                            tint = tokens.textMuted,
                                                            size = 18.dp,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        composable("places/{id}") { dest ->
                            Box(Modifier.fillMaxSize()) {
                                AtmosphericBackdrop(Modifier.fillMaxSize())
                                DataList(vm.places, vm::retry) { places ->
                                    places
                                        .find { it.id == dest.arguments?.getString("id") }
                                        ?.let { item ->
                                            Column(
                                                modifier =
                                                    Modifier.fillMaxSize()
                                                        .statusBarsPadding()
                                                        .verticalScroll(rememberScrollState())
                                                        .padding(
                                                            start = 16.dp,
                                                            end = 16.dp,
                                                            top = 12.dp,
                                                            bottom = dockInsetDp + 24.dp,
                                                        ),
                                                verticalArrangement = Arrangement.spacedBy(14.dp),
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement =
                                                        Arrangement.spacedBy(10.dp),
                                                ) {
                                                    EditorialPaperCard(
                                                        cornerRadius = 10.dp,
                                                        raised = true,
                                                    ) {
                                                        Row(
                                                            modifier =
                                                                Modifier.defaultMinSize(
                                                                        minHeight = 44.dp
                                                                    )
                                                                    .clickable(
                                                                        role = Role.Button
                                                                    ) {
                                                                        nav.popBackStack()
                                                                    }
                                                                    .padding(
                                                                        horizontal = 12.dp,
                                                                        vertical = 10.dp,
                                                                    ),
                                                            verticalAlignment =
                                                                Alignment.CenterVertically,
                                                            horizontalArrangement =
                                                                Arrangement.spacedBy(6.dp),
                                                        ) {
                                                            ComfortVectorIcon(
                                                                kind = ComfortIconKind.ArrowBack,
                                                                tint = tokens.textPrimary,
                                                                size = 17.dp,
                                                            )
                                                            Text(
                                                                text = "Назад",
                                                                style =
                                                                    MaterialTheme.typography
                                                                        .labelLarge,
                                                                color = tokens.textPrimary,
                                                            )
                                                        }
                                                    }
                                                }

                                                EditorialPaperCard(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    cornerRadius = 16.dp,
                                                    raised = false,
                                                    cropMarks = true,
                                                    halftoneIntensity = 0.26f,
                                                    halftoneInk = tokens.shadeAccent,
                                                ) {
                                                    Column(
                                                        Modifier.padding(16.dp),
                                                        verticalArrangement =
                                                            Arrangement.spacedBy(12.dp),
                                                    ) {
                                                        Text(
                                                            text = item.title,
                                                            style =
                                                                MaterialTheme.typography
                                                                    .headlineMedium,
                                                            color = tokens.textPrimary,
                                                        )
                                                        Photo(item)
                                                        Row(
                                                            verticalAlignment =
                                                                Alignment.CenterVertically,
                                                            horizontalArrangement =
                                                                Arrangement.spacedBy(6.dp),
                                                        ) {
                                                            ComfortVectorIcon(
                                                                kind = ComfortIconKind.Pin,
                                                                tint = tokens.shadeAccent,
                                                                size = 15.dp,
                                                            )
                                                            Text(
                                                                text =
                                                                    "Центр Бишкека · " +
                                                                        item.lat +
                                                                        ", " +
                                                                        item.lon,
                                                                style =
                                                                    MaterialTheme.typography
                                                                        .bodySmall
                                                                        .copy(
                                                                            fontFeatureSettings =
                                                                                "tnum"
                                                                        ),
                                                                color = tokens.textSecondary,
                                                            )
                                                        }
                                                        LiquidPrimaryButton(
                                                            text = "Пройти сюда",
                                                            onClick = {
                                                                vm.selectDestination(
                                                                    Hit(
                                                                        item.title,
                                                                        Point(item.lon, item.lat),
                                                                    )
                                                                )
                                                                nav.popBackStack("map", false)
                                                            },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                }
                            }
                        }
                        composable("shopping") {
                            Box(Modifier.fillMaxSize()) {
                                AtmosphericBackdrop(Modifier.fillMaxSize())
                                Column(
                                    Modifier.fillMaxSize()
                                        .statusBarsPadding()
                                        .imePadding()
                                        .padding(horizontal = 16.dp)
                                ) {
                                    Spacer(Modifier.height(14.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        EditorialPaperCard(
                                            cornerRadius = 10.dp,
                                            raised = true,
                                        ) {
                                            Box(
                                                modifier =
                                                    Modifier.size(44.dp)
                                                        .semantics { contentDescription = "Назад" }
                                                        .clickable(role = Role.Button) {
                                                            nav.popBackStack()
                                                        },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                ComfortVectorIcon(
                                                    kind = ComfortIconKind.ArrowBack,
                                                    tint = tokens.textPrimary,
                                                    size = 18.dp,
                                                )
                                            }
                                        }
                                        Text(
                                            text = "Список покупок",
                                            style = MaterialTheme.typography.headlineMedium,
                                            color = tokens.textPrimary,
                                        )
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    DataList(vm.purchases, vm::retry) { items ->
                                        var input by rememberSaveable { mutableStateOf("") }
                                        var edit by rememberSaveable { mutableIntStateOf(0) }
                                        EditorialPaperCard(
                                            modifier = Modifier.fillMaxWidth(),
                                            cornerRadius = 14.dp,
                                            raised = false,
                                            cropMarks = true,
                                        ) {
                                            Column(
                                                Modifier.padding(14.dp),
                                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                OutlinedTextField(
                                                    value = input,
                                                    onValueChange = { input = it },
                                                    label = { Text("Название покупки") },
                                                    singleLine = true,
                                                    shape = RoundedCornerShape(14.dp),
                                                    colors =
                                                        OutlinedTextFieldDefaults.colors(
                                                            focusedBorderColor = tokens.shadeAccent,
                                                            unfocusedBorderColor =
                                                                tokens.hairlineStrong,
                                                            focusedContainerColor =
                                                                if (tokens.dark) Color(0x6616181A)
                                                                else Color(0xC8FFFFFF),
                                                            unfocusedContainerColor =
                                                                if (tokens.dark) Color(0x4416181A)
                                                                else Color(0x96FFFFFF),
                                                            focusedTextColor = tokens.textPrimary,
                                                            unfocusedTextColor = tokens.textPrimary,
                                                            focusedLabelColor = tokens.shadeAccent,
                                                            unfocusedLabelColor =
                                                                tokens.textSecondary,
                                                        ),
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                                LiquidPrimaryButton(
                                                    text =
                                                        if (edit == 0) "Добавить" else "Сохранить",
                                                    onClick = {
                                                        vm.purchase(
                                                            input,
                                                            edit,
                                                            items.find { it.id == edit }?.done
                                                                ?: false,
                                                        )
                                                        input = ""
                                                        edit = 0
                                                    },
                                                    enabled = input.isNotBlank(),
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(14.dp))
                                        if (items.isEmpty()) {
                                            Text(
                                                text = "Список пока пуст",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = tokens.textSecondary,
                                                modifier = Modifier.padding(horizontal = 4.dp),
                                            )
                                        }
                                        LazyColumn(
                                            contentPadding =
                                                PaddingValues(bottom = dockInsetDp + 20.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            items(items, key = { it.id }) { p ->
                                                EditorialPaperCard(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    cornerRadius = 12.dp,
                                                    raised = !p.done,
                                                ) {
                                                    Row(
                                                        modifier =
                                                            Modifier.fillMaxWidth()
                                                                .clickable {
                                                                    edit = p.id
                                                                    input = p.title
                                                                }
                                                                .padding(
                                                                    horizontal = 8.dp,
                                                                    vertical = 6.dp,
                                                                ),
                                                        verticalAlignment =
                                                            Alignment.CenterVertically,
                                                    ) {
                                                        Checkbox(
                                                            checked = p.done,
                                                            onCheckedChange = {
                                                                vm.purchase(p.title, p.id, it)
                                                            },
                                                            colors =
                                                                CheckboxDefaults.colors(
                                                                    checkedColor = tokens.ctaFill,
                                                                    checkmarkColor = tokens.ctaInk,
                                                                    uncheckedColor =
                                                                        tokens.textSecondary,
                                                                ),
                                                        )
                                                        Text(
                                                            text = p.title,
                                                            style =
                                                                MaterialTheme.typography.bodyLarge
                                                                    .copy(
                                                                        textDecoration =
                                                                            if (p.done)
                                                                                TextDecoration
                                                                                    .LineThrough
                                                                            else null
                                                                    ),
                                                            color = tokens.textPrimary,
                                                            modifier =
                                                                Modifier.weight(1f)
                                                                    .alpha(
                                                                        if (p.done) 0.55f else 1f
                                                                    )
                                                                    .padding(horizontal = 4.dp),
                                                        )
                                                        IconButton(
                                                            onClick = {
                                                                if (edit == p.id) {
                                                                    edit = 0
                                                                    input = ""
                                                                }
                                                                vm.deletePurchase(p.id)
                                                            },
                                                            modifier =
                                                                Modifier.semantics {
                                                                    contentDescription =
                                                                        "Удалить ${p.title}"
                                                                },
                                                        ) {
                                                            ComfortVectorIcon(
                                                                kind = ComfortIconKind.Trash,
                                                                tint = tokens.textSecondary,
                                                                size = 18.dp,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        composable("settings") {
                            val ctx = LocalContext.current
                            val ask =
                                androidx.activity.compose.rememberLauncherForActivityResult(
                                    androidx.activity.result.contract.ActivityResultContracts
                                        .RequestPermission()
                                ) {}
                            val refreshed by vm.repo.refreshed.collectAsStateWithLifecycle(null)
                            val savedState by vm.saved.collectAsStateWithLifecycle()
                            Box(Modifier.fillMaxSize()) {
                                AtmosphericBackdrop(Modifier.fillMaxSize())
                                LazyColumn(
                                    modifier =
                                        Modifier.fillMaxSize()
                                            .statusBarsPadding()
                                            .padding(horizontal = 16.dp),
                                    contentPadding =
                                        PaddingValues(
                                            top = 16.dp,
                                            bottom = dockInsetDp + 24.dp,
                                        ),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    item(key = "header") {
                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Text(
                                                text = "Настройки",
                                                style = MaterialTheme.typography.headlineMedium,
                                                color = tokens.textPrimary,
                                            )
                                            EditorialPaperCard(
                                                modifier = Modifier.fillMaxWidth(),
                                                cornerRadius = 16.dp,
                                                raised = false,
                                                cropMarks = true,
                                            ) {
                                                Column(Modifier.padding(vertical = 4.dp)) {
                                                    Row(
                                                        modifier =
                                                            Modifier.fillMaxWidth()
                                                                .padding(
                                                                    horizontal = 16.dp,
                                                                    vertical = 10.dp,
                                                                ),
                                                        verticalAlignment =
                                                            Alignment.CenterVertically,
                                                        horizontalArrangement =
                                                            Arrangement.spacedBy(12.dp),
                                                    ) {
                                                        ComfortVectorIcon(
                                                            kind =
                                                                if (dark) ComfortIconKind.Moon
                                                                else ComfortIconKind.Sun,
                                                            tint = tokens.shadeAccent,
                                                            size = 20.dp,
                                                        )
                                                        Text(
                                                            text = "Тёмная тема",
                                                            style =
                                                                MaterialTheme.typography.bodyLarge,
                                                            color = tokens.textPrimary,
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                        Switch(
                                                            checked = dark,
                                                            onCheckedChange = { vm.theme(it) },
                                                            colors =
                                                                SwitchDefaults.colors(
                                                                    checkedThumbColor =
                                                                        tokens.ctaInk,
                                                                    checkedTrackColor =
                                                                        tokens.ctaFill,
                                                                    uncheckedThumbColor =
                                                                        tokens.textSecondary,
                                                                    uncheckedTrackColor =
                                                                        tokens.hairline,
                                                                ),
                                                        )
                                                    }
                                                    Box(
                                                        Modifier.fillMaxWidth()
                                                            .padding(horizontal = 16.dp)
                                                            .height(1.dp)
                                                            .background(tokens.hairline)
                                                    )
                                                    Row(
                                                        modifier =
                                                            Modifier.fillMaxWidth()
                                                                .padding(
                                                                    horizontal = 16.dp,
                                                                    vertical = 10.dp,
                                                                ),
                                                        verticalAlignment =
                                                            Alignment.CenterVertically,
                                                        horizontalArrangement =
                                                            Arrangement.spacedBy(12.dp),
                                                    ) {
                                                        Column(Modifier.weight(1f)) {
                                                            Text(
                                                                text = "Минимальный растр",
                                                                style =
                                                                    MaterialTheme.typography
                                                                        .bodyLarge,
                                                                color = tokens.textPrimary,
                                                            )
                                                            Text(
                                                                text =
                                                                    "Отключает AGSL-эффекты халфтона для экономии заряда",
                                                                style =
                                                                    MaterialTheme.typography
                                                                        .bodySmall,
                                                                color = tokens.textSecondary,
                                                            )
                                                        }
                                                        Switch(
                                                            checked = halftoneMinimal,
                                                            onCheckedChange = {
                                                                vm.selectHalftoneMinimal(it)
                                                            },
                                                            colors =
                                                                SwitchDefaults.colors(
                                                                    checkedThumbColor =
                                                                        tokens.ctaInk,
                                                                    checkedTrackColor =
                                                                        tokens.shadeAccent,
                                                                    uncheckedThumbColor =
                                                                        tokens.textSecondary,
                                                                    uncheckedTrackColor =
                                                                        tokens.hairline,
                                                                ),
                                                        )
                                                    }
                                                    Box(
                                                        Modifier.fillMaxWidth()
                                                            .padding(horizontal = 16.dp)
                                                            .height(1.dp)
                                                            .background(tokens.hairline)
                                                    )
                                                    Column(
                                                        modifier =
                                                            Modifier.fillMaxWidth()
                                                                .padding(
                                                                    horizontal = 16.dp,
                                                                    vertical = 12.dp,
                                                                ),
                                                        verticalArrangement =
                                                            Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        Text(
                                                            text =
                                                                "Рост для полной тени · ${vm.personHeightCm} см",
                                                            style =
                                                                MaterialTheme.typography.bodyLarge,
                                                            color = tokens.textPrimary,
                                                        )
                                                        Text(
                                                            text =
                                                                "Учитывается высота тени с запасом до макушки",
                                                            style =
                                                                MaterialTheme.typography.bodySmall,
                                                            color = tokens.textSecondary,
                                                        )
                                                        Row(
                                                            modifier =
                                                                Modifier.fillMaxWidth()
                                                                    .horizontalScroll(
                                                                        rememberScrollState()
                                                                    ),
                                                            horizontalArrangement =
                                                                Arrangement.spacedBy(6.dp),
                                                        ) {
                                                            listOf(160, 175, 190, 200).forEach { cm
                                                                ->
                                                                LiquidGlassChip(
                                                                    label = "$cm см",
                                                                    selected =
                                                                        vm.personHeightCm == cm,
                                                                    onClick = {
                                                                        vm.selectPersonHeightCm(cm)
                                                                    },
                                                                )
                                                            }
                                                        }
                                                    }
                                                    Box(
                                                        Modifier.fillMaxWidth()
                                                            .padding(horizontal = 16.dp)
                                                            .height(1.dp)
                                                            .background(tokens.hairline)
                                                    )
                                                    Column(
                                                        modifier =
                                                            Modifier.fillMaxWidth()
                                                                .padding(
                                                                    horizontal = 16.dp,
                                                                    vertical = 12.dp,
                                                                ),
                                                        verticalArrangement =
                                                            Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        Text(
                                                            text = "Направление ветра зимой",
                                                            style =
                                                                MaterialTheme.typography.bodyLarge,
                                                            color = tokens.textPrimary,
                                                        )
                                                        Row(
                                                            modifier =
                                                                Modifier.fillMaxWidth()
                                                                    .horizontalScroll(
                                                                        rememberScrollState()
                                                                    ),
                                                            horizontalArrangement =
                                                                Arrangement.spacedBy(6.dp),
                                                        ) {
                                                            listOf(
                                                                    null to "Авто",
                                                                    0.0 to "С",
                                                                    90.0 to "В",
                                                                    180.0 to "Ю",
                                                                    270.0 to "З",
                                                                )
                                                                .forEach { (deg, label) ->
                                                                    LiquidGlassChip(
                                                                        label = label,
                                                                        selected =
                                                                            vm.windFromDegOverride ==
                                                                                deg,
                                                                        onClick = {
                                                                            vm.selectWindFromDeg(
                                                                                deg
                                                                            )
                                                                        },
                                                                    )
                                                                }
                                                        }
                                                    }
                                                    Box(
                                                        Modifier.fillMaxWidth()
                                                            .padding(horizontal = 16.dp)
                                                            .height(1.dp)
                                                            .background(tokens.hairline)
                                                    )
                                                    Row(
                                                        modifier =
                                                            Modifier.fillMaxWidth()
                                                                .defaultMinSize(minHeight = 52.dp)
                                                                .clickable(role = Role.Button) {
                                                                    nav.navigate("shopping")
                                                                }
                                                                .padding(
                                                                    horizontal = 16.dp,
                                                                    vertical = 12.dp,
                                                                ),
                                                        verticalAlignment =
                                                            Alignment.CenterVertically,
                                                        horizontalArrangement =
                                                            Arrangement.spacedBy(12.dp),
                                                    ) {
                                                        ComfortVectorIcon(
                                                            kind = ComfortIconKind.ShoppingBag,
                                                            tint = tokens.shadeAccent,
                                                            size = 20.dp,
                                                        )
                                                        Text(
                                                            text = "Список покупок",
                                                            style =
                                                                MaterialTheme.typography.bodyLarge,
                                                            color = tokens.textPrimary,
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                        ComfortVectorIcon(
                                                            kind = ComfortIconKind.ArrowForward,
                                                            tint = tokens.textMuted,
                                                            size = 18.dp,
                                                        )
                                                    }
                                                    Box(
                                                        Modifier.fillMaxWidth()
                                                            .padding(horizontal = 16.dp)
                                                            .height(1.dp)
                                                            .background(tokens.hairline)
                                                    )
                                                    Row(
                                                        modifier =
                                                            Modifier.fillMaxWidth()
                                                                .defaultMinSize(minHeight = 52.dp)
                                                                .clickable(role = Role.Button) {
                                                                    if (
                                                                        android.os.Build.VERSION
                                                                            .SDK_INT >= 33 &&
                                                                            ctx.checkSelfPermission(
                                                                                android.Manifest
                                                                                    .permission
                                                                                    .POST_NOTIFICATIONS
                                                                            ) !=
                                                                                android.content.pm
                                                                                    .PackageManager
                                                                                    .PERMISSION_GRANTED
                                                                    )
                                                                        ask.launch(
                                                                            android.Manifest
                                                                                .permission
                                                                                .POST_NOTIFICATIONS
                                                                        )
                                                                    WorkManager.getInstance(ctx)
                                                                        .enqueueUniqueWork(
                                                                            "catalog",
                                                                            ExistingWorkPolicy.KEEP,
                                                                            OneTimeWorkRequestBuilder<
                                                                                    CatalogWorker
                                                                                >()
                                                                                .build(),
                                                                        )
                                                                }
                                                                .padding(
                                                                    horizontal = 16.dp,
                                                                    vertical = 12.dp,
                                                                ),
                                                        verticalAlignment =
                                                            Alignment.CenterVertically,
                                                        horizontalArrangement =
                                                            Arrangement.spacedBy(12.dp),
                                                    ) {
                                                        ComfortVectorIcon(
                                                            kind = ComfortIconKind.Refresh,
                                                            tint = tokens.fastAccent,
                                                            size = 20.dp,
                                                        )
                                                        Column(Modifier.weight(1f)) {
                                                            Text(
                                                                text = "Обновить каталог в фоне",
                                                                style =
                                                                    MaterialTheme.typography
                                                                        .bodyLarge,
                                                                color = tokens.textPrimary,
                                                            )
                                                            refreshed?.let {
                                                                Text(
                                                                    text =
                                                                        "Каталог обновлён " +
                                                                            stamp(it),
                                                                    style =
                                                                        MaterialTheme.typography
                                                                            .bodySmall
                                                                            .copy(
                                                                                fontFeatureSettings =
                                                                                    "tnum"
                                                                            ),
                                                                    color = tokens.textMuted,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                            Text(
                                                text = "Сохранённые маршруты",
                                                style = MaterialTheme.typography.titleMedium,
                                                color = tokens.textPrimary,
                                                modifier = Modifier.padding(top = 6.dp),
                                            )
                                        }
                                    }
                                    when (val state = savedState) {
                                        ListState.Loading ->
                                            item(key = "saved-loading") {
                                                Box(
                                                    Modifier.fillMaxWidth().padding(24.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    CircularProgressIndicator(
                                                        color = tokens.shadeAccent
                                                    )
                                                }
                                            }
                                        ListState.Failed ->
                                            item(key = "saved-failed") {
                                                TextButton(onClick = vm::retry) {
                                                    Text(
                                                        "Повторить загрузку",
                                                        color = tokens.shadeAccent,
                                                    )
                                                }
                                            }
                                        is ListState.Ready -> {
                                            if (state.items.isEmpty()) {
                                                item(key = "saved-empty") {
                                                    EditorialPaperCard(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        cornerRadius = 12.dp,
                                                        raised = false,
                                                    ) {
                                                        Text(
                                                            text = "Пока нет маршрутов",
                                                            style =
                                                                MaterialTheme.typography.bodyMedium,
                                                            color = tokens.textSecondary,
                                                            modifier = Modifier.padding(16.dp),
                                                        )
                                                    }
                                                }
                                            } else {
                                                items(state.items, key = { it.first.id }) { (s, w)
                                                    ->
                                                    EditorialPaperCard(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        cornerRadius = 14.dp,
                                                        raised = false,
                                                        halftoneIntensity =
                                                            (0.18f + w.shade.toFloat() * 0.65f)
                                                                .coerceIn(0.18f, 0.85f),
                                                        halftoneInk = tokens.shadeAccent,
                                                    ) {
                                                        Row(
                                                            modifier =
                                                                Modifier.fillMaxWidth()
                                                                    .clickable {
                                                                        vm.openSaved(s, w)
                                                                        go("map")
                                                                    }
                                                                    .padding(
                                                                        start = 16.dp,
                                                                        end = 6.dp,
                                                                        top = 12.dp,
                                                                        bottom = 12.dp,
                                                                    ),
                                                            verticalAlignment =
                                                                Alignment.CenterVertically,
                                                        ) {
                                                            Column(Modifier.weight(1f)) {
                                                                Text(
                                                                    text = s.title,
                                                                    style =
                                                                        MaterialTheme.typography
                                                                            .titleSmall,
                                                                    color = tokens.textPrimary,
                                                                    maxLines = 2,
                                                                    overflow =
                                                                        TextOverflow.Ellipsis,
                                                                )
                                                                Spacer(Modifier.height(4.dp))
                                                                HalftoneShadeBar(
                                                                    shadeFraction =
                                                                        w.shade.toFloat(),
                                                                    unknown =
                                                                        w.unknown >= 0.999999,
                                                                    accent = tokens.shadeAccent,
                                                                    height = 8.dp,
                                                                )
                                                                Spacer(Modifier.height(4.dp))
                                                                Text(
                                                                    text =
                                                                        stamp(s.epoch) +
                                                                            " · " +
                                                                            summary(w),
                                                                    style =
                                                                        MaterialTheme.typography
                                                                            .bodySmall
                                                                            .copy(
                                                                                fontFeatureSettings =
                                                                                    "tnum"
                                                                            ),
                                                                    color = tokens.textSecondary,
                                                                )
                                                            }
                                                            IconButton(
                                                                onClick = { vm.deleteSaved(s.id) },
                                                                modifier =
                                                                    Modifier.semantics {
                                                                        contentDescription =
                                                                            "Удалить маршрут ${s.title}"
                                                                    },
                                                            ) {
                                                                ComfortVectorIcon(
                                                                    kind = ComfortIconKind.Trash,
                                                                    tint = tokens.textSecondary,
                                                                    size = 18.dp,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    LiquidNavigationDock(
                        tabs = tabs,
                        labels = tabLabels,
                        selectedIndex = selectedTabIndex,
                        onSelect = { index -> go(tabs[index]) },
                        modifier =
                            Modifier.align(Alignment.BottomCenter).onSizeChanged {
                                dockHeightPx = it.height
                            },
                    )
                }
            }
        }
    }
}

fun stamp(t: Long): String =
    Instant.ofEpochSecond(t).atZone(BISHKEK_ZONE).format(STAMP_FORMATTER)

sealed interface ListState<out T> {
    data object Loading : ListState<Nothing>

    data object Failed : ListState<Nothing>

    data class Ready<T>(val items: List<T>) : ListState<T>
}

@Composable
fun <T> DataList(
    source: StateFlow<ListState<T>>,
    retry: () -> Unit,
    content: @Composable (List<T>) -> Unit,
) {
    val tokens = LocalComfortTokens.current
    when (val state = source.collectAsStateWithLifecycle().value) {
        ListState.Loading ->
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = tokens.shadeAccent)
            }
        ListState.Failed ->
            TextButton(onClick = retry) {
                Text("Повторить загрузку", color = tokens.shadeAccent)
            }
        is ListState.Ready -> content(state.items)
    }
}

private fun wikimediaThumbUrl(photo: String, widthPx: Int): String {
    val digest =
        java.security.MessageDigest.getInstance("MD5")
            .digest(photo.toByteArray())
            .joinToString("") { "%02x".format(it) }
    return "https://upload.wikimedia.org/wikipedia/commons/thumb/" +
        digest.take(1) +
        "/" +
        digest.take(2) +
        "/" +
        photo +
        "/${widthPx}px-" +
        photo
}

private fun wikimediaImageRequest(
    context: android.content.Context,
    photo: String,
    widthPx: Int,
): coil.request.ImageRequest =
    coil.request.ImageRequest.Builder(context)
        .data(wikimediaThumbUrl(photo, widthPx))
        .addHeader("User-Agent", "ComfortPath/1.4 (Android; Bishkek)")
        .crossfade(true)
        .build()

@Composable
private fun PlaceThumbnail(p: Place) {
    val ctx = LocalContext.current
    val tokens = LocalComfortTokens.current
    val request = remember(ctx, p.photo) { wikimediaImageRequest(ctx, p.photo, 330) }
    Box(
        modifier =
            Modifier.size(56.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (tokens.dark) Color(0xFF181A1C) else Color(0xFFE3E5E2)),
        contentAlignment = Alignment.Center,
    ) {
        coil.compose.SubcomposeAsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().halftonePhotoEffect(mixAmount = 0.65f, cellDp = 4.5.dp),
            loading = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ComfortVectorIcon(
                        kind = ComfortIconKind.Places,
                        tint = tokens.textMuted,
                        size = 22.dp,
                    )
                }
            },
            error = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ComfortVectorIcon(
                        kind = ComfortIconKind.Places,
                        tint = tokens.shadeAccent,
                        size = 22.dp,
                    )
                }
            },
        )
    }
}

fun summary(w: Walk): String {
    val shade =
        if (w.unknown >= 0.999999) "тень · нет оценки"
        else
            "≈${(w.shade * 100).roundToInt()}% в тени (по оценке размеров ${(w.estimatedShade * 100).roundToInt()}% пути) · ${(w.unknown * 100).roundToInt()}% неизвестно"
    return "${(w.seconds / 60).roundToInt()} мин · ${(w.km * 1000).roundToInt()} м · $shade"
}

internal fun openExternalUrl(context: android.content.Context, url: String): Boolean {
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri())
    if (context !is android.app.Activity) {
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching { context.startActivity(intent) }.isSuccess
}

@Composable
fun Photo(p: Place) {
    val ctx = LocalContext.current
    val tokens = LocalComfortTokens.current
    val request = remember(ctx, p.photo) { wikimediaImageRequest(ctx, p.photo, 500) }
    var printMode by rememberSaveable(p.photo) { mutableStateOf(false) }
    var revealed by remember(p.photo) { mutableStateOf(false) }
    LaunchedEffect(p.photo) {
        delay(120)
        revealed = true
    }
    val halftoneMix by
        androidx.compose.animation.core.animateFloatAsState(
            targetValue =
                when {
                    printMode -> 0.92f
                    !revealed -> 0.85f
                    else -> 0f
                },
            animationSpec = tween(420),
            label = "photoHalftoneReveal",
        )
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .height(200.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (tokens.dark) Color(0xFF151719) else Color(0xFFE3E5E2)),
        contentAlignment = Alignment.Center,
    ) {
        coil.compose.SubcomposeAsyncImage(
            model = request,
            contentDescription = p.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().halftonePhotoEffect(mixAmount = halftoneMix, cellDp = 6.dp),
            loading = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "Загрузка фотографии…",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
            },
            error = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "Фото недоступно",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
            },
        )
    }
    var openError by remember(p.photo) { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(
            onClick = {
                openError = !openExternalUrl(ctx, "https://commons.wikimedia.org/wiki/File:" + p.photo)
            }
        ) {
            Text("Автор и лицензия фотографии", color = tokens.shadeAccent)
        }
        LiquidGlassChip(
            label = if (printMode) "Фото" else "Растр",
            selected = printMode,
            onClick = { printMode = !printMode },
        )
    }
    if (openError) {
        Text(
            "Не найдено приложение для открытия ссылки",
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = tokens.textSecondary,
        )
    }
}
