package kg.comfort.path

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import androidx.work.*
import com.google.gson.Gson
import com.google.gson.stream.JsonReader
import java.io.File
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query as Param

@Entity
data class Place(
    @PrimaryKey val id: String,
    val title: String,
    val lon: Double,
    val lat: Double,
    val photo: String,
)

@Entity
data class Purchase(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val done: Boolean = false,
)

@Entity
data class Saved(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val epoch: Long,
    val json: String,
)

@Entity
data class Workout(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val type: String, // ActivityType.RUN / RIDE
    val startedAt: Long,
    val movingSec: Int,
    val elapsedSec: Int,
    val distanceM: Double,
    val elevGainM: Double,
    val elevLossM: Double,
    val maxSpeedMps: Double,
    val calories: Int,
    val shadeRatio: Double,
    val seasonMode: String,
    val trackJson: String,
    val splitsJson: String,
    val segmentsJson: String,
)

@Dao
interface Catalog {
    @Query("SELECT * FROM Place ORDER BY title") fun places(): Flow<List<Place>>

    @Query("SELECT * FROM Purchase ORDER BY id") fun purchases(): Flow<List<Purchase>>

    @Query("SELECT * FROM Saved ORDER BY id DESC") fun saved(): Flow<List<Saved>>

    @Query("SELECT * FROM Workout ORDER BY startedAt DESC") fun workouts(): Flow<List<Workout>>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(items: List<Place>)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(item: Purchase)

    @Insert suspend fun put(item: Saved)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(item: Workout)

    @Query("DELETE FROM Purchase WHERE id = :id") suspend fun deletePurchase(id: Int)

    @Query("DELETE FROM Saved WHERE id = :id") suspend fun deleteSaved(id: Int)

    @Query("DELETE FROM Workout WHERE id = :id") suspend fun deleteWorkout(id: Int)
}

internal val MIGRATION_1_2 =
    object : androidx.room.migration.Migration(1, 2) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `Workout` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `title` TEXT NOT NULL,
                    `type` TEXT NOT NULL,
                    `startedAt` INTEGER NOT NULL,
                    `movingSec` INTEGER NOT NULL,
                    `elapsedSec` INTEGER NOT NULL,
                    `distanceM` REAL NOT NULL,
                    `elevGainM` REAL NOT NULL,
                    `elevLossM` REAL NOT NULL,
                    `maxSpeedMps` REAL NOT NULL,
                    `calories` INTEGER NOT NULL,
                    `shadeRatio` REAL NOT NULL,
                    `seasonMode` TEXT NOT NULL,
                    `trackJson` TEXT NOT NULL,
                    `splitsJson` TEXT NOT NULL,
                    `segmentsJson` TEXT NOT NULL
                )
                """.trimIndent()
            )
        }
    }

@Database(
    entities = [Place::class, Purchase::class, Saved::class, Workout::class],
    version = 2,
    exportSchema = false,
)
abstract class Cache : RoomDatabase() {
    abstract fun catalog(): Catalog
}

data class Summary(val time: Double, val length: Double)

data class Leg(val shape: String)

data class Trip(val summary: Summary, val legs: List<Leg>)

data class Answer(val trip: Trip, val alternates: List<Answer>?)

interface Router {
    @GET("route") suspend fun route(@Param("json") request: String): Answer
}

data class Geometry(val coordinates: List<Double?>?)

data class Feature(val geometry: Geometry?, val properties: Map<String, Any?>?)

data class Hits(val features: List<Feature>?)

interface Photon {
    @GET("api/")
    suspend fun search(
        @Param("q") query: String,
        @Param("bbox") bounds: String = "74.45,42.78,74.76,42.94",
        @Param("limit") limit: Int = 5,
    ): Hits
}

data class WeatherCurrent(
    val temperature_2m: Double? = null,
    val apparent_temperature: Double? = null,
    val wind_speed_10m: Double? = null,
    val wind_direction_10m: Double? = null,
    val cloud_cover: Double? = null,
    val snowfall: Double? = null,
    val rain: Double? = null,
)

data class WeatherResponse(val current: WeatherCurrent? = null)

interface OpenMeteoWeather {
    @GET("v1/forecast")
    suspend fun current(
        @Param("latitude") lat: Double = 42.8746,
        @Param("longitude") lon: Double = 74.5698,
        @Param("current")
        fields: String =
            "temperature_2m,apparent_temperature,wind_speed_10m,wind_direction_10m,cloud_cover,snowfall,rain",
        @Param("wind_speed_unit") windUnit: String = "ms",
    ): WeatherResponse
}

data class AirQualityCurrent(
    val pm2_5: Double? = null,
    val european_aqi: Double? = null,
    val uv_index: Double? = null,
)

data class AirQualityResponse(val current: AirQualityCurrent? = null)

interface OpenMeteoAirQuality {
    @GET("v1/air-quality")
    suspend fun current(
        @Param("latitude") lat: Double = 42.8746,
        @Param("longitude") lon: Double = 74.5698,
        @Param("current") fields: String = "pm2_5,european_aqi,uv_index",
    ): AirQualityResponse
}

data class BishkekWeather(
    val tempC: Double,
    val feelsLikeC: Double,
    val windSpeedMs: Double,
    val windFromDeg: Double,
    val cloudCoverPct: Int,
    val snowfallMm: Double,
    val rainMm: Double,
    val pm25: Double? = null,
    val europeanAqi: Int? = null,
    val uvIndex: Double? = null,
    val fetchedAtMs: Long = System.currentTimeMillis(),
)

data class Hit(val label: String, val point: Point)

val Context.preferences by preferencesDataStore("settings")

internal val DEFAULT_PLACES =
    listOf(
        Place("square", "Площадь Ала-Тоо", 74.6037, 42.8757, "Ala-Too-Square-2025.jpg"),
        Place("oak", "Дубовый парк", 74.6084, 42.8776, "Oak_Park_in_Bishkek.jpg"),
        Place(
            "park",
            "Парк Панфилова",
            74.5990,
            42.8796,
            "Bishkek-kyrgyzstan-panfilov_park.jpg",
        ),
    )

class AssetOfflineRouteEngine(private val ctx: Context) : OfflineRouteEngine {
    private val router: OfflineRouter? by lazy {
        runCatching { ctx.assets.open("graph.bin").use { OfflineRouter.fromBinary(it) } }.getOrNull()
    }

    fun warm() {
        router
    }

    override fun plan(
        a: Point,
        b: Point,
        epoch: Long,
        shadow: Shadow,
        checkCancelled: () -> Unit,
        personHeightM: Double,
        seasonMode: SeasonMode,
        windFromDeg: Double,
        windSpeedMs: Double,
        quietMode: Boolean,
    ): List<Walk> =
        router
            ?.plan(
                a = a,
                b = b,
                epoch = epoch,
                shadow = shadow,
                checkCancelled = checkCancelled,
                personHeightM = personHeightM,
                seasonMode = seasonMode,
                windFromDeg = windFromDeg,
                windSpeedMs = windSpeedMs,
                quietMode = quietMode,
            )
            .orEmpty()

    override fun planLoop(
        start: Point,
        targetKm: Double,
        epoch: Long,
        shadow: Shadow,
        activityType: ActivityType,
        checkCancelled: () -> Unit,
        personHeightM: Double,
        seasonMode: SeasonMode,
        windFromDeg: Double,
        windSpeedMs: Double,
    ): List<Walk> =
        router
            ?.planLoop(
                start = start,
                targetKm = targetKm,
                epoch = epoch,
                shadow = shadow,
                activityType = activityType,
                checkCancelled = checkCancelled,
                personHeightM = personHeightM,
                seasonMode = seasonMode,
                windFromDeg = windFromDeg,
                windSpeedMs = windSpeedMs,
            )
            .orEmpty()
}

class Repository(
    val dao: Catalog,
    private val ctx: Context,
    private val router: Router,
    private val photon: Photon,
    private val gson: Gson = Gson(),
    private val offlineRouter: OfflineRouteEngine? = null,
    private val weatherApi: OpenMeteoWeather? = null,
    private val airQualityApi: OpenMeteoAirQuality? = null,
    val blinkClient: BlinkRealtimeClient? = null,
) {
    private val restoredCache = ConcurrentHashMap<Int, Pair<String, Walk>>()

    val places = dao.places()
    val purchases = dao.purchases()
    val workouts = dao.workouts()
    val saved =
        dao.saved()
            .map { rows ->
                val activeIds = HashSet<Int>(rows.size * 2)
                rows.mapNotNull { row ->
                    val walk =
                        if (row.id != 0) {
                            activeIds.add(row.id)
                            val cached = restoredCache[row.id]
                            if (cached != null && cached.first == row.json) {
                                cached.second
                            } else {
                                runCatching { restore(row) }.getOrNull()?.also { parsed ->
                                    restoredCache[row.id] = row.json to parsed
                                }
                            }
                        } else {
                            runCatching { restore(row) }.getOrNull()
                        }
                    walk?.let { row to it }
                }.also {
                    restoredCache.keys.retainAll(activeIds)
                }
            }
            .flowOn(Dispatchers.Default)

    suspend fun purchase(item: Purchase) = dao.put(item)

    suspend fun deletePurchase(id: Int) = dao.deletePurchase(id)

    suspend fun deleteSaved(id: Int) {
        dao.deleteSaved(id)
        restoredCache.remove(id)
    }

    suspend fun deleteWorkout(id: Int) = dao.deleteWorkout(id)

    fun parseTrack(workout: Workout): List<TrackPoint> =
        runCatching {
            gson.fromJson(workout.trackJson, Array<TrackPoint>::class.java)?.toList().orEmpty()
        }.getOrDefault(emptyList())

    fun parseSplits(workout: Workout): List<KmSplit> =
        runCatching {
            gson.fromJson(workout.splitsJson, Array<KmSplit>::class.java)?.toList().orEmpty()
        }.getOrDefault(emptyList())

    fun parseSegments(workout: Workout): List<SegmentEffort> =
        runCatching {
            gson.fromJson(workout.segmentsJson, Array<SegmentEffort>::class.java)?.toList().orEmpty()
        }.getOrDefault(emptyList())

    suspend fun saveRecordedWorkout(
        title: String,
        type: ActivityType,
        startedAt: Long,
        points: List<TrackPoint>,
        personHeightM: Double = DEFAULT_PERSON_HEIGHT_M,
        seasonMode: SeasonMode = SeasonMode.SUMMER,
        windFromDeg: Double = 315.0,
    ): Workout =
        withContext(Dispatchers.Default) {
            val summary = SportEngine.analyzeTrack(points, type)
            val routePts = points.map { it.toPoint() }
            val scored =
                if (routePts.size >= 2) {
                    val fixedRay = if (seasonMode == SeasonMode.WINTER) windRay(windFromDeg) else null
                    val walk =
                        Walk(
                            points = routePts,
                            seconds = summary.movingSec.coerceAtLeast(1).toDouble(),
                            km = summary.distanceM / 1000.0,
                        )
                    runCatching {
                        shadows.score(
                            w = walk,
                            start = startedAt,
                            personHeightM = personHeightM,
                            checkSidewalks = true,
                            fixedRay = fixedRay,
                        )
                    }.getOrDefault(walk)
                } else {
                    null
                }
            val workout =
                Workout(
                    title = title,
                    type = type.name,
                    startedAt = startedAt,
                    movingSec = summary.movingSec,
                    elapsedSec = summary.elapsedSec,
                    distanceM = summary.distanceM,
                    elevGainM = summary.elevGainM,
                    elevLossM = summary.elevLossM,
                    maxSpeedMps = summary.maxSpeedMps,
                    calories = summary.calories,
                    shadeRatio = if (scored != null && scored.unknown < 0.999) scored.shade else 0.0,
                    seasonMode = seasonMode.name,
                    trackJson = gson.toJson(points),
                    splitsJson = gson.toJson(summary.splits),
                    segmentsJson = gson.toJson(summary.segmentEfforts),
                )
            dao.put(workout)
            workout
        }

    suspend fun planLoop(
        start: Point,
        targetKm: Double,
        epoch: Long,
        activityType: ActivityType = ActivityType.RUN,
        personHeightM: Double = DEFAULT_PERSON_HEIGHT_M,
        seasonMode: SeasonMode = SeasonMode.SUMMER,
        windFromDeg: Double = 315.0,
        windSpeedMs: Double = 4.0,
    ): List<Walk> {
        require(start.inside()) { "Точка старта должна находиться в пределах Бишкека" }
        val localEngine = offlineRouter ?: return emptyList()
        val rawLoops =
            withContext(Dispatchers.Default) {
                val ctx = currentCoroutineContext()
                localEngine.planLoop(
                    start = start,
                    targetKm = targetKm,
                    epoch = epoch,
                    shadow = shadows,
                    activityType = activityType,
                    checkCancelled = ctx::ensureActive,
                    personHeightM = personHeightM,
                    seasonMode = seasonMode,
                    windFromDeg = windFromDeg,
                    windSpeedMs = windSpeedMs,
                )
            }
        if (rawLoops.isEmpty()) return emptyList()
        val scored =
            rescore(
                walks = rawLoops,
                epoch = epoch,
                personHeightM = personHeightM,
                seasonMode = seasonMode,
                windFromDeg = windFromDeg,
                checkSidewalks = true,
            )
        return scored.sortedByDescending { w ->
            val distErr = kotlin.math.abs(w.km - targetKm) / targetKm.coerceAtLeast(1.0)
            w.shade - distErr * 0.45
        }
    }

    val darkKey = booleanPreferencesKey("dark")
    val personHeightKey = intPreferencesKey("person_height_cm")
    val seasonModeKey = stringPreferencesKey("season_mode")
    val blinkUserIdKey = stringPreferencesKey("blink_user_id")
    val blinkNameKey = stringPreferencesKey("blink_name")
    val blinkRoomKey = stringPreferencesKey("blink_room")
    val blinkServerKey = stringPreferencesKey("blink_server")
    val blinkGhostKey = stringPreferencesKey("blink_ghost")
    val blinkDemoKey = booleanPreferencesKey("blink_demo")
    val halftoneMinimalKey = booleanPreferencesKey("halftone_minimal")

    private val prefsFlow by lazy {
        ctx.preferences.data.catch { e ->
            if (e is java.io.IOException) emit(emptyPreferences()) else throw e
        }
    }
    val dark by lazy { prefsFlow.map { it[darkKey] } }
    val darkTheme by lazy { prefsFlow.map { it[darkKey] ?: true } }
    val halftoneMinimal by lazy { prefsFlow.map { it[halftoneMinimalKey] ?: false } }
    val refreshed by lazy { prefsFlow.map { it[longPreferencesKey("refreshed")] } }
    val personHeightCm by lazy { prefsFlow.map { (it[personHeightKey] ?: 190).coerceIn(140, 220) } }
    val seasonMode by lazy {
        prefsFlow.map {
            if (it[seasonModeKey] == SeasonMode.WINTER.name) SeasonMode.WINTER else SeasonMode.SUMMER
        }
    }
    val blinkProfile by lazy {
        prefsFlow.map { prefs ->
            val modeStr = prefs[blinkGhostKey]
            val mode = GhostMode.entries.find { it.name == modeStr } ?: GhostMode.PRECISE
            BlinkProfile(
                userId = prefs[blinkUserIdKey] ?: "u-" + (System.currentTimeMillis() % 100000L),
                name = prefs[blinkNameKey] ?: "Я",
                roomCode = prefs[blinkRoomKey] ?: "BISH-42",
                serverUrl = prefs[blinkServerKey] ?: "",
                ghostMode = mode,
                demoEnabled = prefs[blinkDemoKey] ?: true,
            )
        }
    }

    suspend fun saveBlinkProfile(profile: BlinkProfile) {
        ctx.preferences.edit {
            it[blinkUserIdKey] = profile.userId
            it[blinkNameKey] = profile.name
            it[blinkRoomKey] = profile.roomCode
            it[blinkServerKey] = profile.serverUrl
            it[blinkGhostKey] = profile.ghostMode.name
            it[blinkDemoKey] = profile.demoEnabled
        }
    }

    suspend fun findMeetSpot(
        me: Point,
        friend: Point,
        epoch: Long,
        personHeightM: Double = DEFAULT_PERSON_HEIGHT_M,
        seasonMode: SeasonMode = SeasonMode.SUMMER,
        windFromDeg: Double = 315.0,
    ): MeetSpot =
        withContext(Dispatchers.Default) {
            BlinkEngine.findShadedMidpoint(
                me = me,
                friend = friend,
                shadow = shadows,
                epoch = epoch,
                personHeightM = personHeightM,
                seasonMode = seasonMode,
                windFromDeg = windFromDeg,
            )
        }

    suspend fun refresh() {
        seed()
        ctx.preferences.edit {
            it[longPreferencesKey("refreshed")] = java.time.Instant.now().epochSecond
        }
    }

    suspend fun theme(value: Boolean) {
        ctx.preferences.edit { it[darkKey] = value }
    }

    suspend fun saveHalftoneMinimal(value: Boolean) {
        ctx.preferences.edit { it[halftoneMinimalKey] = value }
    }

    suspend fun savePersonHeightCm(cm: Int) {
        ctx.preferences.edit { it[personHeightKey] = cm.coerceIn(140, 220) }
    }

    suspend fun saveSeasonMode(mode: SeasonMode) {
        ctx.preferences.edit { it[seasonModeKey] = mode.name }
    }

    @Volatile private var cachedWeather: BishkekWeather? = null

    suspend fun weather(force: Boolean = false): BishkekWeather? =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val existing = cachedWeather
            if (!force && existing != null && now - existing.fetchedAtMs < 10 * 60 * 1000L) {
                return@withContext existing
            }
            val wApi = weatherApi ?: return@withContext existing
            val aqApi = airQualityApi
            coroutineScope {
                val wDef = async { runCatching { wApi.current().current }.getOrNull() }
                val aqDef = async { runCatching { aqApi?.current()?.current }.getOrNull() }
                val w = wDef.await() ?: return@coroutineScope existing
                val aq = aqDef.await()
                val temp = w.temperature_2m ?: return@coroutineScope existing
                BishkekWeather(
                    tempC = temp,
                    feelsLikeC = w.apparent_temperature ?: temp,
                    windSpeedMs = (w.wind_speed_10m ?: 0.0).coerceAtLeast(0.0),
                    windFromDeg = w.wind_direction_10m ?: 315.0,
                    cloudCoverPct = (w.cloud_cover ?: 0.0).toInt().coerceIn(0, 100),
                    snowfallMm = (w.snowfall ?: 0.0).coerceAtLeast(0.0),
                    rainMm = (w.rain ?: 0.0).coerceAtLeast(0.0),
                    pm25 = aq?.pm2_5,
                    europeanAqi = aq?.european_aqi?.toInt(),
                    uvIndex = aq?.uv_index,
                    fetchedAtMs = now,
                ).also { cachedWeather = it }
            }
        }

    private data class CandidateKey(val from: Point, val to: Point, val costing: String)

    private data class OfflineKey(
        val from: Point,
        val to: Point,
        val bucket: Long,
        val heightCm: Int,
        val seasonMode: SeasonMode,
        val windDegBucket: Int,
        val quietMode: Boolean = false,
    )

    private class Candidates(val walks: List<Walk>)

    private data class EvaluationKey(
        val candidates: Candidates,
        val departure: Long,
        val heightCm: Int,
        val seasonMode: SeasonMode,
        val windDegBucket: Int,
    )

    private data class AddressEntry(
        val hit: Hit,
        val lower: String,
        val inside: Boolean,
        val landmark: Boolean = false,
    )

    private fun normalizeSearchText(text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        var sb: StringBuilder? = null
        for (i in lower.indices) {
            val mapped =
                when (lower[i]) {
                    'ё' -> 'е'
                    'ө' -> 'о'
                    'ү' -> 'у'
                    'ң' -> 'н'
                    else -> lower[i]
                }
            if (mapped != lower[i]) {
                if (sb == null) {
                    sb = StringBuilder(lower.length).append(lower, 0, i)
                }
                sb.append(mapped)
            } else {
                sb?.append(mapped)
            }
        }
        return sb?.toString() ?: lower
    }

    private fun tokenizeSearch(normalized: String): List<String> {
        val out = ArrayList<String>(4)
        var start = -1
        for (i in normalized.indices) {
            val c = normalized[i]
            val isSep =
                c.isWhitespace() ||
                    c == ',' ||
                    c == ';' ||
                    c == '.' ||
                    c == '-' ||
                    c == '/' ||
                    c == '"' ||
                    c == '\'' ||
                    c == '(' ||
                    c == ')'
            if (isSep) {
                if (start >= 0) {
                    out.add(normalized.substring(start, i))
                    start = -1
                }
            } else if (start < 0) {
                start = i
            }
        }
        if (start >= 0) out.add(normalized.substring(start))
        return out
    }

    private fun propertyText(value: Any?): String? =
        when (value) {
            is String -> value.trim().takeIf { it.isNotEmpty() }
            is Number -> {
                val d = value.toDouble()
                if (d % 1.0 == 0.0) value.toLong().toString() else d.toString()
            }
            else -> null
        }

    private fun <K, V> recent(limit: Int) =
        java.util.Collections.synchronizedMap(
            object : LinkedHashMap<K, V>(limit, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) =
                    size > limit
            }
        )

    private val candidates = recent<CandidateKey, Candidates>(32)
    private val evaluations = recent<EvaluationKey, List<Walk>>(64)
    private val offlineEvaluations = recent<OfflineKey, List<Walk>>(64)
    private val remoteSearchCache = recent<String, List<Hit>>(32)

    private val shadows by lazy {
        runCatching { ctx.assets.open("objects.bin").use { Shadow.fromBinary(it) } }
            .getOrElse { Shadow.fromStream(ctx.assets.open("objects.json")) }
    }

    private val comfortPois: List<ComfortPoi> by lazy {
        runCatching {
            val out = ArrayList<ComfortPoi>(900)
            ctx.assets.open("comfort_pois.tsv").bufferedReader(Charsets.UTF_8).use { reader ->
                reader.forEachLine { line ->
                    val parts = line.split('\t')
                    if (parts.size >= 4) {
                        val kind = ComfortPoiKind.fromCode(parts[0]) ?: return@forEachLine
                        val lon = parts[2].toDoubleOrNull() ?: return@forEachLine
                        val lat = parts[3].toDoubleOrNull() ?: return@forEachLine
                        out.add(ComfortPoi(kind, parts[1], lon, lat))
                    }
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    suspend fun allComfortPois(): List<ComfortPoi> = withContext(Dispatchers.IO) { comfortPois }

    suspend fun poisAlong(walk: Walk): Map<ComfortPoiKind, Int> =
        withContext(Dispatchers.Default) { ComfortNavigator.poisAlongWalk(walk, comfortPois) }

    private val addresses: List<AddressEntry> by lazy {
        val list = ArrayList<AddressEntry>(8000)
        val seen = HashSet<String>(8000)
        for (place in DEFAULT_PLACES) {
            val pt = Point(place.lon, place.lat)
            val lower = normalizeSearchText(place.title)
            if (seen.add(lower)) {
                list.add(AddressEntry(Hit(place.title, pt), lower, pt.inside(), landmark = true))
            }
        }
        val loadedTsv =
            runCatching {
                ctx.assets.open("addresses.tsv").bufferedReader(Charsets.UTF_8).use { reader ->
                    reader.forEachLine { line ->
                        val t1 = line.indexOf('\t')
                        if (t1 <= 0) return@forEachLine
                        val t2 = line.indexOf('\t', t1 + 1)
                        if (t2 <= t1 + 1) return@forEachLine
                        val label = line.substring(0, t1)
                        val lon = line.substring(t1 + 1, t2).toDoubleOrNull() ?: return@forEachLine
                        val lat = line.substring(t2 + 1).toDoubleOrNull() ?: return@forEachLine
                        val lower = normalizeSearchText(label)
                        if (seen.add(lower)) {
                            val pt = Point(lon, lat)
                            list.add(AddressEntry(Hit(label, pt), lower, pt.inside()))
                        }
                    }
                }
                true
            }.getOrDefault(false)
        if (!loadedTsv) {
            ctx.assets.open("addresses.json").use { stream ->
                JsonReader(InputStreamReader(stream.buffered(), Charsets.UTF_8)).use { reader ->
                    reader.beginArray()
                    while (reader.hasNext()) {
                        reader.beginArray()
                        val label = reader.nextString()
                        val lon = reader.nextDouble()
                        val lat = reader.nextDouble()
                        while (reader.hasNext()) reader.skipValue()
                        reader.endArray()
                        val lower = normalizeSearchText(label)
                        if (seen.add(lower)) {
                            val pt = Point(lon, lat)
                            list.add(AddressEntry(Hit(label, pt), lower, pt.inside()))
                        }
                    }
                    reader.endArray()
                }
            }
        }
        list
    }

    suspend fun prewarm() {
        coroutineScope {
            launch(Dispatchers.IO) { runCatching { addresses } }
            launch(Dispatchers.IO) { runCatching { shadows } }
            launch(Dispatchers.IO) { runCatching { comfortPois } }
            launch(Dispatchers.IO) {
                runCatching { (offlineRouter as? AssetOfflineRouteEngine)?.warm() }
            }
        }
    }

    suspend fun searchLocal(q: String): List<Hit> =
        withContext(Dispatchers.Default) {
            val trimmed = q.trim()
            if (trimmed.isEmpty()) return@withContext emptyList()
            val needle = normalizeSearchText(trimmed)
            val tokens = tokenizeSearch(needle)
            val landmarkHits = ArrayList<Hit>(3)
            val inTier0 = ArrayList<Hit>(6)
            val inTier1 = ArrayList<Hit>(6)
            val inTier2 = ArrayList<Hit>(6)
            val inTier3 = ArrayList<Hit>(6)
            val outTier0 = ArrayList<Hit>(6)
            val outTier1 = ArrayList<Hit>(6)
            val outTier2 = ArrayList<Hit>(6)
            val outTier3 = ArrayList<Hit>(6)

            for (entry in addresses) {
                val lower = entry.lower
                val idx = lower.indexOf(needle)
                if (entry.landmark) {
                    val matched =
                        idx >= 0 ||
                            (tokens.isNotEmpty() && tokens.all { lower.contains(it) })
                    if (matched) landmarkHits.add(entry.hit)
                    continue
                }
                val t0 = if (entry.inside) inTier0 else outTier0
                val t1 = if (entry.inside) inTier1 else outTier1
                val t2 = if (entry.inside) inTier2 else outTier2
                val t3 = if (entry.inside) inTier3 else outTier3

                if (idx == 0) {
                    if (t0.size < 6) t0.add(entry.hit)
                    if (inTier0.size == 6) break
                } else if (idx > 0) {
                    val prev = lower[idx - 1]
                    if (prev == ' ' || prev == '-' || prev == '.' || prev == '/') {
                        if (t1.size < 6) t1.add(entry.hit)
                    } else {
                        if (t2.size < 6) t2.add(entry.hit)
                    }
                } else if (tokens.isNotEmpty() && t3.size < 6) {
                    var allMatch = true
                    for (t in tokens) {
                        if (!lower.contains(t)) {
                            allMatch = false
                            break
                        }
                    }
                    if (allMatch) t3.add(entry.hit)
                }
            }

            val out = ArrayList<Hit>(6)
            fun append(src: List<Hit>) {
                for (h in src) {
                    if (out.size >= 6) return
                    out.add(h)
                }
            }
            append(landmarkHits)
            append(inTier0)
            append(inTier1)
            append(inTier2)
            append(inTier3)
            append(outTier0)
            append(outTier1)
            append(outTier2)
            append(outTier3)
            out
        }

    suspend fun searchRemote(q: String): List<Hit> =
        withContext(Dispatchers.IO) {
            val key = normalizeSearchText(q.trim())
            if (key.isEmpty()) return@withContext emptyList()
            remoteSearchCache[key]?.let { return@withContext it }
            val result =
                photon.search(q.trim()).features.orEmpty()
                    .mapNotNull { feature ->
                        val coords = feature.geometry?.coordinates ?: return@mapNotNull null
                        if (coords.size < 2) return@mapNotNull null
                        val lon = coords[0] ?: return@mapNotNull null
                        val lat = coords[1] ?: return@mapNotNull null
                        if (!lon.isFinite() || !lat.isFinite()) return@mapNotNull null
                        val props = feature.properties ?: return@mapNotNull null
                        val label =
                            listOfNotNull(
                                    propertyText(props["name"]),
                                    propertyText(props["street"]),
                                    propertyText(props["housenumber"]),
                                )
                                .distinct()
                                .joinToString(" ")
                        if (label.isEmpty()) return@mapNotNull null
                        Hit(label, Point(lon, lat))
                    }
                    .distinct()
                    .sortedByDescending { it.point.inside() }
            remoteSearchCache[key] = result
            result
        }

    suspend fun search(q: String): List<Hit> {
        val local = searchLocal(q)
        return if (local.isNotEmpty()) local else searchRemote(q)
    }

    suspend fun projectShadows(
        minLon: Double,
        maxLon: Double,
        minLat: Double,
        maxLat: Double,
        epoch: Long,
        personHeightM: Double = DEFAULT_PERSON_HEIGHT_M,
        maxPolygons: Int = 360,
    ): List<List<Point>> =
        withContext(Dispatchers.Default) {
            shadows.projectVisibleShadows(
                minLon = minLon,
                maxLon = maxLon,
                minLat = minLat,
                maxLat = maxLat,
                epoch = epoch,
                personHeightM = personHeightM,
                maxPolygons = maxPolygons,
            )
        }

    suspend fun rescore(
        walks: List<Walk>,
        epoch: Long,
        requestId: Int = 0,
        personHeightM: Double = DEFAULT_PERSON_HEIGHT_M,
        seasonMode: SeasonMode = SeasonMode.SUMMER,
        windFromDeg: Double = 315.0,
        checkSidewalks: Boolean = true,
    ): List<Walk> {
        if (walks.isEmpty()) return emptyList()
        val fixedRay = if (seasonMode == SeasonMode.WINTER) windRay(windFromDeg) else null
        val asyncTrace = requestId != 0 && android.os.Build.VERSION.SDK_INT >= 29
        if (asyncTrace) android.os.Trace.beginAsyncSection("route shade", requestId)
        val result =
            try {
                withContext(Dispatchers.Default) {
                    val engine = shadows
                    if (walks.size <= 1) {
                        val context = currentCoroutineContext()
                        walks.map {
                            engine.score(
                                w = it,
                                start = epoch,
                                checkCancelled = context::ensureActive,
                                personHeightM = personHeightM,
                                checkSidewalks = checkSidewalks,
                                fixedRay = fixedRay,
                            )
                        }
                    } else {
                        coroutineScope {
                            walks
                                .map { walk ->
                                    async {
                                        val ctx = currentCoroutineContext()
                                        engine.score(
                                            w = walk,
                                            start = epoch,
                                            checkCancelled = ctx::ensureActive,
                                            personHeightM = personHeightM,
                                            checkSidewalks = checkSidewalks,
                                            fixedRay = fixedRay,
                                        )
                                    }
                                }
                                .awaitAll()
                        }
                    }
                }
            } finally {
                if (asyncTrace) android.os.Trace.endAsyncSection("route shade", requestId)
            }
        currentCoroutineContext().ensureActive()
        return result
    }

    suspend fun routes(
        a: Point,
        b: Point,
        epoch: Long,
        requestId: Int = 0,
        personHeightM: Double = DEFAULT_PERSON_HEIGHT_M,
        seasonMode: SeasonMode = SeasonMode.SUMMER,
        windFromDeg: Double = 315.0,
        windSpeedMs: Double = 4.0,
        quietMode: Boolean = false,
    ): List<Walk> {
        require(a.inside() && b.inside()) { "Выберите обе точки в пределах Бишкека" }
        val heightCm = kotlin.math.round(personHeightM * 100.0).toInt()
        val windDegBucket =
            if (seasonMode == SeasonMode.WINTER) {
                (((((windFromDeg % 360.0) + 360.0) % 360.0) / 10.0).toInt())
            } else {
                0
            }
        val localEngine = offlineRouter
        if (localEngine != null) {
            val timeBucket = if (seasonMode == SeasonMode.WINTER) 0L else epoch / 300L
            val oKey = OfflineKey(a, b, timeBucket, heightCm, seasonMode, windDegBucket, quietMode)
            offlineEvaluations[oKey]?.let { return it }
            val asyncTrace = requestId != 0 && android.os.Build.VERSION.SDK_INT >= 29
            if (asyncTrace) android.os.Trace.beginAsyncSection("route offline", requestId)
            val planned =
                try {
                    withContext(Dispatchers.Default) {
                        val ctx = currentCoroutineContext()
                        localEngine.plan(
                            a = a,
                            b = b,
                            epoch = epoch,
                            shadow = shadows,
                            checkCancelled = ctx::ensureActive,
                            personHeightM = personHeightM,
                            seasonMode = seasonMode,
                            windFromDeg = windFromDeg,
                            windSpeedMs = windSpeedMs,
                            quietMode = quietMode,
                        )
                    }
                } finally {
                    if (asyncTrace) android.os.Trace.endAsyncSection("route offline", requestId)
                }
            if (planned.isNotEmpty()) {
                val scored =
                    rescore(
                        walks = planned,
                        epoch = epoch,
                        requestId = requestId,
                        personHeightM = personHeightM,
                        seasonMode = seasonMode,
                        windFromDeg = windFromDeg,
                        checkSidewalks = true,
                    )
                offlineEvaluations[oKey] = scored
                return scored
            }
        }
        val key = CandidateKey(a, b, "pedestrian")
        val batch = candidates[key] ?: loadCandidates(key, requestId)
        val evaluation = EvaluationKey(batch, epoch, heightCm, seasonMode, windDegBucket)
        evaluations[evaluation]?.let {
            return it
        }
        val result =
            rescore(
                walks = batch.walks,
                epoch = epoch,
                requestId = requestId,
                personHeightM = personHeightM,
                seasonMode = seasonMode,
                windFromDeg = windFromDeg,
                checkSidewalks = true,
            )
        evaluations[evaluation] = result
        return result
    }

    private suspend fun loadCandidates(key: CandidateKey, requestId: Int): Candidates {
        val req =
            mapOf(
                "locations" to listOf(key.from, key.to),
                "costing" to key.costing,
                "alternates" to 2,
            )
        val trace = requestId != 0 && android.os.Build.VERSION.SDK_INT >= 29
        if (trace) android.os.Trace.beginAsyncSection("route API", requestId)
        val res =
            try {
                router.route(gson.toJson(req))
            } finally {
                if (trace) android.os.Trace.endAsyncSection("route API", requestId)
            }
        val walks =
            withContext(Dispatchers.Default) {
                val syncTrace = requestId != 0 && android.os.Build.VERSION.SDK_INT != 0
                if (syncTrace) android.os.Trace.beginSection("route decode #$requestId")
                try {
                    (listOf(res) + res.alternates.orEmpty())
                        .map { ans ->
                            Walk(
                                ans.trip.legs.flatMap { decode(it.shape) },
                                ans.trip.summary.time,
                                ans.trip.summary.length,
                            )
                        }
                        .filter {
                            it.points.size > 1 && it.seconds > 0 && it.points.all(Point::inside)
                        }
                        .sortedBy { it.seconds }
                        .distinctBy { it.points }
                } finally {
                    if (syncTrace) android.os.Trace.endSection()
                }
            }
        require(walks.isNotEmpty()) { "Маршрут внутри центра не найден. Попробуйте другие точки" }
        currentCoroutineContext().ensureActive()
        return Candidates(walks).also { candidates[key] = it }
    }

    suspend fun save(name: String, w: Walk, time: Long) =
        dao.put(Saved(title = name, epoch = time, json = gson.toJson(w)))

    fun restore(s: Saved): Walk =
        gson.fromJson(s.json, Walk::class.java)
            ?: throw IllegalStateException("Corrupted saved route")

    suspend fun seed() {
        dao.put(DEFAULT_PLACES)
    }
}

@dagger.hilt.android.HiltAndroidApp
class App : Application() {
    @javax.inject.Inject lateinit var repository: Repository
}

@dagger.Module
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
object Services {
    @dagger.Provides
    @javax.inject.Singleton
    fun gson(): Gson = Gson()

    @dagger.Provides
    @javax.inject.Singleton
    fun okHttpClient(
        @dagger.hilt.android.qualifiers.ApplicationContext context: Context
    ): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .cache(okhttp3.Cache(File(context.cacheDir, "http_cache"), 4L * 1024L * 1024L))
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder().header("User-Agent", "ComfortPath/1.4 (Android)").build()
                )
            }
            .build()

    @dagger.Provides
    @javax.inject.Singleton
    fun repository(
        @dagger.hilt.android.qualifiers.ApplicationContext context: Context,
        router: Router,
        offlineRouter: OfflineRouteEngine?,
        client: OkHttpClient,
        gson: Gson,
    ): Repository {
        val photon =
            Retrofit.Builder()
                .baseUrl("https://photon.komoot.io/")
                .client(client)
                .addConverterFactory(GsonConverterFactory.create(gson))
                .build()
                .create(Photon::class.java)
        val weatherApi =
            Retrofit.Builder()
                .baseUrl("https://api.open-meteo.com/")
                .client(client)
                .addConverterFactory(GsonConverterFactory.create(gson))
                .build()
                .create(OpenMeteoWeather::class.java)
        val airQualityApi =
            Retrofit.Builder()
                .baseUrl("https://air-quality-api.open-meteo.com/")
                .client(client)
                .addConverterFactory(GsonConverterFactory.create(gson))
                .build()
                .create(OpenMeteoAirQuality::class.java)
        return Repository(
            Room.databaseBuilder(context, Cache::class.java, "city.db")
                .addMigrations(MIGRATION_1_2)
                .build()
                .catalog(),
            context,
            router,
            photon,
            gson,
            offlineRouter,
            weatherApi,
            airQualityApi,
            BlinkRealtimeClient(client, gson),
        )
    }
}

@dagger.Module
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
object OfflineRoutingService {
    @dagger.Provides
    @javax.inject.Singleton
    fun offlineRouter(
        @dagger.hilt.android.qualifiers.ApplicationContext context: Context
    ): OfflineRouteEngine? = AssetOfflineRouteEngine(context)
}

@dagger.Module
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
object RoutingService {
    @dagger.Provides
    @javax.inject.Singleton
    fun router(client: OkHttpClient, gson: Gson): Router =
        Retrofit.Builder()
            .baseUrl("https://valhalla1.openstreetmap.de/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()
            .create(Router::class.java)
}

class CatalogWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        return try {
            val ctx = applicationContext as App
            ctx.repository.refresh()
            val manager = ctx.getSystemService(android.app.NotificationManager::class.java)
            manager.createNotificationChannel(
                android.app.NotificationChannel(
                    "catalog",
                    "Обновления каталога",
                    android.app.NotificationManager.IMPORTANCE_LOW,
                )
            )
            if (
                android.os.Build.VERSION.SDK_INT < 33 ||
                    ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                manager.notify(
                    1,
                    android.app.Notification.Builder(ctx, "catalog")
                        .setSmallIcon(R.drawable.mark)
                        .setContentTitle("Фотоместа Бишкека")
                        .setContentText("Каталог доступен офлайн")
                        .setAutoCancel(true)
                        .build(),
                )
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
