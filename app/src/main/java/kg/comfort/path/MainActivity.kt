package kg.comfort.path

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.*
import androidx.work.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.maplibre.android.MapLibre
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.annotations.PolylineOptions
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.*

@dagger.hilt.android.lifecycle.HiltViewModel
class CityModel @javax.inject.Inject constructor(val repo: Repository) : ViewModel() {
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
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ListState.Loading)

    val places = watch(repo.places)
    val purchases = watch(repo.purchases)
    val saved = watch(repo.saved)
    var a by mutableStateOf(Hit("Ала-Тоо", Point(74.6037, 42.8757)))
    var b by mutableStateOf(Hit("Парк Панфилова", Point(74.598, 42.8802)))
    var startField by mutableStateOf(true)
    var query by mutableStateOf("")
    var hits by mutableStateOf(listOf<Hit>())
    var walks by mutableStateOf(listOf<Walk>())
    var limit by mutableIntStateOf(25)
    var epoch by mutableLongStateOf(Instant.now().epochSecond)
    var message by mutableStateOf("")
    var busy by mutableStateOf(false)
    var showFast by mutableStateOf(false)
    val selected
        get() =
            if (showFast) walks.firstOrNull() else comfortable(walks, limit) ?: walks.firstOrNull()

    private var searchJob: Job? = null
    private var routeJob: Job? = null

    init {
        viewModelScope.launch { repo.seed() }
    }

    fun invalidate() {
        routeJob?.cancel()
        busy = false
        walks = emptyList()
        message = ""
    }

    fun pick(hit: Hit) {
        invalidate()
        if (startField) a = hit else b = hit
        startField = !startField
        search("")
        message = ""
    }

    fun search(value: String) {
        searchJob?.cancel()
        query = value
        hits = emptyList()
        if (value.trim().length < 2) return
        searchJob =
            viewModelScope.launch {
                delay(350)
                try {
                    hits = repo.search(value.trim())
                    message = if (hits.isEmpty()) "Адрес не найден. Выберите точку на карте" else ""
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    message = "Поиск недоступен. Повторите ввод или выберите точку"
                }
            }
    }

    fun calculate() {
        invalidate()
        busy = true
        val departure = epoch
        routeJob =
            viewModelScope.launch {
                try {
                    walks = repo.routes(a.point, b.point, departure)
                    showFast = false
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    message = e.localizedMessage ?: "Ошибка маршрута"
                } finally {
                    if (isActive) busy = false
                }
            }
    }

    fun save() {
        val w = selected ?: return
        viewModelScope.launch {
            repo.save(a.label + " → " + b.label, w, epoch)
            message = "Маршрут сохранён"
        }
    }

    fun purchase(title: String, id: Int = 0, done: Boolean = false) {
        if (title.isNotBlank())
            viewModelScope.launch { repo.purchase(Purchase(id, title.trim(), done)) }
    }

    fun theme(dark: Boolean) {
        viewModelScope.launch { repo.theme(dark) }
    }
}

@dagger.hilt.android.AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val vm: CityModel by viewModels()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.attributes = window.attributes.apply { preferredRefreshRate = 120f }
        MapLibre.getInstance(this)
        setContent {
            val pref by vm.repo.dark.collectAsState(null)
            val dark = pref ?: isSystemInDarkTheme()
            MaterialTheme(
                colorScheme =
                    if (dark) darkColorScheme(primary = Color(0xff97d6bd))
                    else lightColorScheme(primary = Color(0xff17624c))
            ) {
                val nav = rememberNavController()
                val entry by nav.currentBackStackEntryAsState()
                val tabs = listOf("map", "places", "shopping", "settings")
                fun go(route: String) {
                    nav.navigate(route) {
                        popUpTo("map") { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            listOf("Карта", "Места", "Покупки", "Настройки").forEachIndexed {
                                i,
                                name ->
                                NavigationBarItem(
                                    selected =
                                        entry?.destination?.route?.substringBefore('/') == tabs[i],
                                    onClick = { go(tabs[i]) },
                                    icon = { Text(listOf("⌖", "◇", "✓", "☼")[i]) },
                                    label = { Text(name) },
                                )
                            }
                        }
                    }
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp)) {
                        NavHost(nav, "map") {
                            composable("map") { Column(Modifier.fillMaxSize()) { RouteScreen(vm) } }
                            composable("places") {
                                Column {
                                    Text(
                                        "Фотоместа",
                                        style = MaterialTheme.typography.headlineMedium,
                                    )
                                    DataList(vm.places, vm::retry) { places ->
                                        LazyColumn {
                                            items(places) {
                                                ListItem(
                                                    headlineContent = { Text(it.title) },
                                                    modifier =
                                                        Modifier.clickable {
                                                            nav.navigate("places/" + it.id)
                                                        },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            composable("places/{id}") { dest ->
                                DataList(vm.places, vm::retry) { places ->
                                    places
                                        .find { it.id == dest.arguments?.getString("id") }
                                        ?.let { item ->
                                            Column {
                                                Text(
                                                    item.title,
                                                    style = MaterialTheme.typography.headlineMedium,
                                                )
                                                Photo(item)
                                                Text(
                                                    "Центр Бишкека · " + item.lat + ", " + item.lon
                                                )
                                                Button(
                                                    onClick = {
                                                        vm.startField = false
                                                        vm.pick(
                                                            Hit(
                                                                item.title,
                                                                Point(item.lon, item.lat),
                                                            )
                                                        )
                                                        nav.popBackStack("map", false)
                                                    }
                                                ) {
                                                    Text("Пройти сюда")
                                                }
                                                TextButton(onClick = { nav.popBackStack() }) {
                                                    Text("Назад")
                                                }
                                            }
                                        }
                                }
                            }
                            composable("shopping") {
                                Column {
                                    DataList(vm.purchases, vm::retry) { items ->
                                        var input by rememberSaveable { mutableStateOf("") }
                                        var edit by rememberSaveable { mutableIntStateOf(0) }
                                        Text(
                                            "Список покупок",
                                            style = MaterialTheme.typography.headlineMedium,
                                        )
                                        OutlinedTextField(
                                            input,
                                            { input = it },
                                            label = { Text("Название покупки") },
                                        )
                                        Button(
                                            onClick = {
                                                vm.purchase(
                                                    input,
                                                    edit,
                                                    items.find { it.id == edit }?.done ?: false,
                                                )
                                                input = ""
                                                edit = 0
                                            },
                                            enabled = input.isNotBlank(),
                                        ) {
                                            Text(if (edit == 0) "Добавить" else "Сохранить")
                                        }
                                        if (items.isEmpty()) Text("Список пока пуст")
                                        LazyColumn {
                                            items(items) { p ->
                                                ListItem(
                                                    headlineContent = { Text(p.title) },
                                                    leadingContent = {
                                                        Checkbox(
                                                            p.done,
                                                            { vm.purchase(p.title, p.id, it) },
                                                        )
                                                    },
                                                    modifier =
                                                        Modifier.clickable {
                                                            edit = p.id
                                                            input = p.title
                                                        },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            composable("settings") {
                                Column {
                                    Text(
                                        "Настройки",
                                        style = MaterialTheme.typography.headlineMedium,
                                    )
                                    Row {
                                        Text("Тёмная тема")
                                        Switch(dark, { vm.theme(it) })
                                    }
                                    val ctx = LocalContext.current
                                    val ask =
                                        androidx.activity.compose.rememberLauncherForActivityResult(
                                            androidx.activity.result.contract
                                                .ActivityResultContracts
                                                .RequestPermission()
                                        ) {}
                                    TextButton(
                                        onClick = {
                                            if (
                                                android.os.Build.VERSION.SDK_INT >= 33 &&
                                                    ctx.checkSelfPermission(
                                                        android.Manifest.permission
                                                            .POST_NOTIFICATIONS
                                                    ) !=
                                                        android.content.pm.PackageManager
                                                            .PERMISSION_GRANTED
                                            )
                                                ask.launch(
                                                    android.Manifest.permission.POST_NOTIFICATIONS
                                                )
                                            WorkManager.getInstance(ctx)
                                                .enqueueUniqueWork(
                                                    "catalog",
                                                    ExistingWorkPolicy.KEEP,
                                                    OneTimeWorkRequestBuilder<CatalogWorker>()
                                                        .build(),
                                                )
                                        }
                                    ) {
                                        Text("Обновить каталог в фоне")
                                    }
                                    val refreshed by vm.repo.refreshed.collectAsState(null)
                                    refreshed?.let { Text("Каталог обновлён " + stamp(it)) }
                                    Text("Сохранённые маршруты")
                                    DataList(vm.saved, vm::retry) { saved ->
                                        if (saved.isEmpty()) Text("Пока нет маршрутов")
                                        LazyColumn {
                                            items(saved) { (s, w) ->
                                                ListItem(
                                                    headlineContent = { Text(s.title) },
                                                    supportingContent = {
                                                        Text(stamp(s.epoch) + " · " + summary(w))
                                                    },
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
}

fun stamp(t: Long) =
    Instant.ofEpochSecond(t)
        .atZone(ZoneId.of("Asia/Bishkek"))
        .format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))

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
    when (val state = source.collectAsStateWithLifecycle().value) {
        ListState.Loading -> CircularProgressIndicator()
        ListState.Failed -> TextButton(onClick = retry) { Text("Повторить загрузку") }
        is ListState.Ready -> content(state.items)
    }
}

fun summary(w: Walk) =
    "${(w.seconds/60).roundToInt()} мин · ${(w.km*1000).roundToInt()} м · ≈${(w.shade*100).roundToInt()}% в тени (по оценочным размерам ${(w.estimatedShade*100).roundToInt()}% пути) · ${(w.unknown*100).roundToInt()}% неизвестно"

@Composable
fun ColumnScope.RouteScreen(v: CityModel) {
    Row {
        listOf(true, false).forEach { start ->
            FilterChip(
                selected = v.startField == start,
                onClick = {
                    v.startField = start
                    v.search("")
                },
                label = {
                    Text(
                        (if (start) "Из: " else "В: ") + (if (start) v.a.label else v.b.label),
                        maxLines = 1,
                    )
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
    OutlinedTextField(
        v.query,
        v::search,
        label = { Text("Улица и дом") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    if (v.hits.isNotEmpty())
        LazyColumn(Modifier.heightIn(max = 140.dp)) {
            items(v.hits) { TextButton(onClick = { v.pick(it) }) { Text(it.label) } }
        }
    CityMap(v, Modifier.fillMaxWidth().weight(1f))
    Row {
        listOf(10, 25, 50).forEach {
            FilterChip(v.limit == it, { v.limit = it }, label = { Text("+$it%") })
        }
        val ctx = LocalContext.current
        TextButton(
            onClick = {
                val z = Instant.ofEpochSecond(v.epoch).atZone(ZoneId.of("Asia/Bishkek"))
                android.app
                    .DatePickerDialog(
                        ctx,
                        { _, year, month, day ->
                            android.app
                                .TimePickerDialog(
                                    ctx,
                                    { _, hour, minute ->
                                        v.invalidate()
                                        v.epoch =
                                            LocalDateTime.of(year, month + 1, day, hour, minute)
                                                .atZone(z.zone)
                                                .toEpochSecond()
                                    },
                                    z.hour,
                                    z.minute,
                                    true,
                                )
                                .show()
                        },
                        z.year,
                        z.monthValue - 1,
                        z.dayOfMonth,
                    )
                    .show()
            }
        ) {
            Text(stamp(v.epoch))
        }
    }
    androidx.compose.animation.AnimatedVisibility(v.message.isNotBlank()) { Text(v.message) }
    if (v.walks.isNotEmpty()) {
        Row {
            TextButton(onClick = { v.showFast = true }) { Text("Быстрый") }
            TextButton(onClick = { v.showFast = false }) { Text("Комфортный") }
            TextButton(onClick = v::save) { Text("Сохранить") }
        }
        Text(summary(v.selected!!))
        Text(
            if (!v.showFast && comfortable(v.walks, v.limit) == null)
                "Более тенистый вариант в пределах допуска не найден"
            else "Расчёт по зданиям и оценочным кронам",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Button(onClick = v::calculate, enabled = !v.busy, modifier = Modifier.fillMaxWidth()) {
        Text(if (v.busy) "Расчёт маршрутов…" else "Построить маршрут")
    }
}

@Composable
fun CityMap(v: CityModel, modifier: Modifier) {
    val ctx = LocalContext.current
    val view = remember {
        MapView(ctx).apply {
            onCreate(null)
            setMaximumFps(120)
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var ready by remember { mutableStateOf<MapLibreMap?>(null) }
    DisposableEffect(view, lifecycle) {
        val observer =
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = view.onStart()

                override fun onResume(owner: LifecycleOwner) = view.onResume()

                override fun onPause(owner: LifecycleOwner) = view.onPause()

                override fun onStop(owner: LifecycleOwner) = view.onStop()
            }
        lifecycle.addObserver(observer)
        view.getMapAsync { map ->
            map.cameraPosition =
                org.maplibre.android.camera.CameraPosition.Builder()
                    .target(LatLng(42.875, 74.604))
                    .zoom(14.0)
                    .build()
            map.setStyle("https://tiles.openfreemap.org/styles/liberty") { ready = map }
            map.addOnMapClickListener { p ->
                v.pick(
                    Hit(
                        "%.4f, %.4f".format(p.latitude, p.longitude),
                        Point(p.longitude, p.latitude),
                    )
                )
                true
            }
        }
        onDispose {
            lifecycle.removeObserver(observer)
            ready = null
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
            view.onDestroy()
        }
    }
    AndroidView({ view }, modifier)
    LaunchedEffect(ready, v.a, v.b, v.selected) {
        ready?.let { map ->
            map.clear()
            listOf(v.a, v.b).forEach {
                map.addMarker(
                    MarkerOptions().position(LatLng(it.point.lat, it.point.lon)).title(it.label)
                )
            }
            v.selected?.let { w ->
                map.addPolyline(
                    PolylineOptions()
                        .addAll(w.points.map { LatLng(it.lat, it.lon) })
                        .color(android.graphics.Color.rgb(12, 121, 84))
                        .width(5f)
                )
            }
        }
    }
}

@Composable
fun Photo(p: Place) {
    val ctx = LocalContext.current
    val digest =
        remember(p.photo) {
            java.security.MessageDigest.getInstance("MD5")
                .digest(p.photo.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    val url =
        "https://upload.wikimedia.org/wikipedia/commons/thumb/" +
            digest.take(1) +
            "/" +
            digest.take(2) +
            "/" +
            p.photo +
            "/960px-" +
            p.photo
    coil.compose.SubcomposeAsyncImage(
        model = url,
        contentDescription = p.title,
        modifier = Modifier.fillMaxWidth().height(160.dp),
        loading = { Text("Загрузка фотографии…") },
        error = { Text("Фото недоступно") },
    )
    TextButton(
        onClick = {
            ctx.startActivity(
                android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://commons.wikimedia.org/wiki/File:" + p.photo),
                )
            )
        }
    ) {
        Text("Автор и лицензия фотографии")
    }
}
