package kg.comfort.path

import android.app.Application
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import com.google.gson.Gson
import dagger.Module
import dagger.Provides
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred

class ComfortTestRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application =
        super.newApplication(cl, HiltTestApplication::class.java.name, context)
}

@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [OfflineRoutingService::class])
object TestOfflineRoutingService {
    val useRealOffline = AtomicBoolean(false)

    @Provides
    fun offlineRouter(
        @dagger.hilt.android.qualifiers.ApplicationContext context: Context
    ): OfflineRouteEngine? =
        object : OfflineRouteEngine {
            private val delegate = AssetOfflineRouteEngine(context)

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
                if (useRealOffline.get()) {
                    delegate.plan(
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
                } else {
                    emptyList()
                }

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
                if (useRealOffline.get()) {
                    delegate.planLoop(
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
                } else {
                    emptyList()
                }
        }
}

@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [RoutingService::class])
object TestRoutingService {
    val nextRequestCompletion = AtomicReference<CompletableDeferred<Unit>?>(null)
    val singleRoute = AtomicBoolean(false)
    val preferShadedAlternate = AtomicBoolean(false)

    @Provides
    fun router(): Router =
        object : Router {
            override suspend fun route(request: String): Answer {
                nextRequestCompletion.getAndSet(null)?.await()
                val assets = InstrumentationRegistry.getInstrumentation().context.assets
                val answer = assets.open("walking-candidates.json").bufferedReader().use {
                    Gson().fromJson(it, Answer::class.java)
                }
                if (singleRoute.get()) return answer.copy(alternates = null)
                if (preferShadedAlternate.get()) {
                    val alts = answer.alternates
                    if (!alts.isNullOrEmpty()) {
                        val firstAlt = alts.first()
                        val swappedTrip = answer.trip.copy(legs = firstAlt.trip.legs)
                        val swappedAlt =
                            firstAlt.copy(trip = firstAlt.trip.copy(legs = answer.trip.legs))
                        return answer.copy(
                            trip = swappedTrip,
                            alternates = listOf(swappedAlt) + alts.drop(1),
                        )
                    }
                }
                return answer
            }
        }
}
