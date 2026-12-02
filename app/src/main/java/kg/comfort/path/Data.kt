package kg.comfort.path

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import androidx.work.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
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

@Dao
interface Catalog {
    @Query("SELECT * FROM Place ORDER BY title") fun places(): Flow<List<Place>>

    @Query("SELECT * FROM Purchase ORDER BY id") fun purchases(): Flow<List<Purchase>>

    @Query("SELECT * FROM Saved ORDER BY id DESC") fun saved(): Flow<List<Saved>>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(items: List<Place>)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(item: Purchase)

    @Insert suspend fun put(item: Saved)
}

@Database(
    entities = [Place::class, Purchase::class, Saved::class],
    version = 1,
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

data class Geometry(val coordinates: List<Double>)

data class Feature(val geometry: Geometry, val properties: Map<String, String?>)

data class Hits(val features: List<Feature>)

interface Photon {
    @GET("api/")
    suspend fun search(
        @Param("q") query: String,
        @Param("bbox") bounds: String = "74.45,42.78,74.76,42.94",
        @Param("limit") limit: Int = 5,
    ): Hits
}

data class Hit(val label: String, val point: Point)

val Context.preferences by preferencesDataStore("settings")

class Repository(
    val dao: Catalog,
    private val ctx: Context,
    private val router: Router,
    private val photon: Photon,
) {
    val places = dao.places()
    val purchases = dao.purchases()
    val saved =
        dao.saved().map { rows -> rows.map { it to restore(it) } }.flowOn(Dispatchers.Default)

    suspend fun purchase(item: Purchase) = dao.put(item)

    val darkKey = booleanPreferencesKey("dark")
    val dark by lazy { ctx.preferences.data.map { it[darkKey] } }
    val refreshed by lazy { ctx.preferences.data.map { it[longPreferencesKey("refreshed")] } }

    suspend fun refresh() {
        seed()
        ctx.preferences.edit {
            it[longPreferencesKey("refreshed")] = java.time.Instant.now().epochSecond
        }
    }

    suspend fun theme(value: Boolean) {
        ctx.preferences.edit { it[darkKey] = value }
    }

    private val gson = Gson()
    private val recent =
        java.util.Collections.synchronizedMap(
            object : LinkedHashMap<String, List<Walk>>(8, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, List<Walk>>?
                ) = size > 8
            }
        )
    private val shadows by lazy {
        Shadow(
            gson.fromJson(
                ctx.assets.open("objects.json").bufferedReader().use { it.readText() },
                object : TypeToken<List<Obstacle>>() {}.type,
            )
        )
    }
    private val addresses by lazy {
        val arr =
            JSONArray(ctx.assets.open("addresses.json").bufferedReader().use { it.readText() })
        (0 until arr.length()).map {
            val a = arr.getJSONArray(it)
            Hit(a.getString(0), Point(a.getDouble(1), a.getDouble(2)))
        }
    }

    suspend fun search(q: String): List<Hit> =
        withContext(Dispatchers.IO) {
            val local =
                addresses.filter { it.label.contains(q, true) }.distinctBy { it.label }.take(6)
            if (local.isNotEmpty()) local
            else
                photon.search(q).features.map {
                    Hit(
                        listOfNotNull(
                                it.properties["name"],
                                it.properties["street"],
                                it.properties["housenumber"],
                            )
                            .distinct()
                            .joinToString(" "),
                        Point(it.geometry.coordinates[0], it.geometry.coordinates[1]),
                    )
                }
        }

    suspend fun routes(a: Point, b: Point, epoch: Long): List<Walk> {
        require(a.inside() && b.inside()) { "Выберите обе точки в центре Бишкека" }
        val cacheKey = "$a/$b/$epoch"
        recent.get(cacheKey)?.let {
            return it
        }
        val req = mapOf("locations" to listOf(a, b), "costing" to "pedestrian", "alternates" to 2)
        val res = router.route(gson.toJson(req))
        return withContext(Dispatchers.Default) {
            (listOf(res) + res.alternates.orEmpty())
                .map { ans ->
                    Walk(
                        ans.trip.legs.flatMap { decode(it.shape) },
                        ans.trip.summary.time,
                        ans.trip.summary.length,
                    )
                }
                .filter { it.points.isNotEmpty() && it.points.all(Point::inside) }
                .map { shadows.score(it, epoch) }
                .sortedBy { it.seconds }
                .also {
                    require(it.isNotEmpty()) { "Путь выходит за границу центра" }
                    recent.put(cacheKey, it)
                }
        }
    }

    suspend fun save(name: String, w: Walk, time: Long) =
        dao.put(Saved(title = name, epoch = time, json = gson.toJson(w)))

    fun restore(s: Saved): Walk = gson.fromJson(s.json, Walk::class.java)

    suspend fun seed() {
        dao.put(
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
        )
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
    fun repository(
        @dagger.hilt.android.qualifiers.ApplicationContext context: Context
    ): Repository {
        fun <T> api(url: String, cls: Class<T>): T =
            Retrofit.Builder()
                .baseUrl(url)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(cls)
        return Repository(
            Room.databaseBuilder(context, Cache::class.java, "city.db").build().catalog(),
            context,
            api("https://valhalla1.openstreetmap.de/", Router::class.java),
            api("https://photon.komoot.io/", Photon::class.java),
        )
    }
}

class CatalogWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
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
        return Result.success()
    }
}
