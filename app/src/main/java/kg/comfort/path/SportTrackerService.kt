package kg.comfort.path

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class TrackingStatus {
    IDLE,
    RECORDING,
    PAUSED,
}

data class LiveTrackingState(
    val status: TrackingStatus = TrackingStatus.IDLE,
    val activityType: ActivityType = ActivityType.RUN,
    val startedAtEpoch: Long = 0L,
    val points: List<TrackPoint> = emptyList(),
    val distanceM: Double = 0.0,
    val movingSec: Int = 0,
    val elapsedSec: Int = 0,
    val currentSpeedMps: Double = 0.0,
    val elevGainM: Double = 0.0,
    val calories: Int = 0,
    val autoPaused: Boolean = false,
    val gpsAccuracyM: Float = -1f,
    val statusMessage: String = "",
)

/** Shared process-wide state holder between [SportTrackerService] and Compose UI. */
object SportTrackerStore {
    private val _state = MutableStateFlow(LiveTrackingState())
    val state: StateFlow<LiveTrackingState> = _state.asStateFlow()

    internal fun update(transform: (LiveTrackingState) -> LiveTrackingState) {
        _state.update(transform)
    }

    fun reset(type: ActivityType = _state.value.activityType) {
        _state.value = LiveTrackingState(activityType = type)
    }

    fun selectType(type: ActivityType) {
        if (_state.value.status == TrackingStatus.IDLE) {
            _state.update { it.copy(activityType = type) }
        }
    }
}

class SportTrackerService : Service() {
    companion object {
        const val ACTION_START = "kg.comfort.path.action.SPORT_START"
        const val ACTION_PAUSE = "kg.comfort.path.action.SPORT_PAUSE"
        const val ACTION_RESUME = "kg.comfort.path.action.SPORT_RESUME"
        const val ACTION_STOP = "kg.comfort.path.action.SPORT_STOP"
        const val EXTRA_TYPE = "activity_type"

        private const val CHANNEL_ID = "sport_tracking"
        private const val NOTIF_ID = 42

        fun start(context: Context, type: ActivityType) {
            val intent =
                Intent(context, SportTrackerService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_TYPE, type.name)
                }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun pause(context: Context) {
            context.startService(
                Intent(context, SportTrackerService::class.java).apply { action = ACTION_PAUSE }
            )
        }

        fun resume(context: Context) {
            context.startService(
                Intent(context, SportTrackerService::class.java).apply { action = ACTION_RESUME }
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, SportTrackerService::class.java).apply { action = ACTION_STOP }
            )
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tickerJob: Job? = null
    private var locationManager: LocationManager? = null
    private var lastFixTimeMs: Long = 0L
    private var elevAnchor: Double = Double.NaN
    private var listening = false

    private val listener =
        object : LocationListener {
            override fun onLocationChanged(location: Location) {
                onGpsFix(location)
            }

            @Deprecated("Deprecated in Android API 29")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

            override fun onProviderEnabled(provider: String) {}

            override fun onProviderDisabled(provider: String) {}
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(LocationManager::class.java)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val typeName = intent.getStringExtra(EXTRA_TYPE)
                val type =
                    if (typeName == ActivityType.RIDE.name) ActivityType.RIDE else ActivityType.RUN
                beginRecording(type)
            }
            ACTION_PAUSE -> pauseRecording()
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> stopRecording()
        }
        return START_STICKY
    }

    private fun hasLocationPermission(): Boolean {
        val fine =
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        val coarse =
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun beginRecording(type: ActivityType) {
        if (!hasLocationPermission()) {
            SportTrackerStore.update {
                it.copy(
                    status = TrackingStatus.IDLE,
                    statusMessage = "Нужен доступ к геолокации для записи трека",
                )
            }
            stopSelf()
            return
        }
        val nowSec = System.currentTimeMillis() / 1000L
        elevAnchor = Double.NaN
        lastFixTimeMs = System.currentTimeMillis()
        SportTrackerStore.update {
            LiveTrackingState(
                status = TrackingStatus.RECORDING,
                activityType = type,
                startedAtEpoch = nowSec,
                statusMessage = "Поиск GPS-сигнала…",
            )
        }
        enterForeground(buildNotification(SportTrackerStore.state.value))
        startGpsUpdates()
        startTicker()
    }

    private fun pauseRecording() {
        stopGpsUpdates()
        tickerJob?.cancel()
        SportTrackerStore.update {
            if (it.status == TrackingStatus.RECORDING) {
                it.copy(status = TrackingStatus.PAUSED, currentSpeedMps = 0.0, autoPaused = false)
            } else {
                it
            }
        }
        updateNotification(SportTrackerStore.state.value)
    }

    private fun resumeRecording() {
        if (!hasLocationPermission()) return
        lastFixTimeMs = System.currentTimeMillis()
        SportTrackerStore.update {
            if (it.status == TrackingStatus.PAUSED) {
                it.copy(status = TrackingStatus.RECORDING, statusMessage = "Запись продолжается")
            } else {
                it
            }
        }
        startGpsUpdates()
        startTicker()
        updateNotification(SportTrackerStore.state.value)
    }

    private fun stopRecording() {
        stopGpsUpdates()
        tickerJob?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @SuppressLint("MissingPermission")
    private fun startGpsUpdates() {
        if (listening || !hasLocationPermission()) return
        val lm = locationManager ?: return
        runCatching {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1500L,
                    2f,
                    listener,
                    Looper.getMainLooper(),
                )
                listening = true
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    4000L,
                    6f,
                    listener,
                    Looper.getMainLooper(),
                )
                listening = true
            }
        }
    }

    private fun stopGpsUpdates() {
        if (!listening) return
        runCatching { locationManager?.removeUpdates(listener) }
        listening = false
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob =
            scope.launch {
                while (isActive) {
                    delay(1000L)
                    val cur = SportTrackerStore.state.value
                    if (cur.status != TrackingStatus.RECORDING) break
                    val nowMs = System.currentTimeMillis()
                    val stale = nowMs - lastFixTimeMs > 6000L
                    val autoPausedNow =
                        cur.points.size >= 2 &&
                            (stale || SportEngine.isAutoPaused(cur.currentSpeedMps, cur.activityType))
                    val nextMoving = if (!autoPausedNow) cur.movingSec + 1 else cur.movingSec
                    SportTrackerStore.update {
                        it.copy(
                            elapsedSec = it.elapsedSec + 1,
                            movingSec = nextMoving,
                            autoPaused = autoPausedNow,
                            currentSpeedMps = if (stale) 0.0 else it.currentSpeedMps,
                        )
                    }
                    updateNotification(SportTrackerStore.state.value)
                }
            }
    }

    private fun onGpsFix(location: Location) {
        val cur = SportTrackerStore.state.value
        if (cur.status != TrackingStatus.RECORDING) return
        val alt =
            if (location.hasAltitude() && location.altitude > 100.0 && location.altitude < 4500.0) {
                location.altitude
            } else {
                SportEngine.estimateBishkekElevationM(location.longitude, location.latitude)
            }
        val fix =
            TrackPoint(
                lon = location.longitude,
                lat = location.latitude,
                altM = alt,
                timeMs = System.currentTimeMillis(),
                speedMps = if (location.hasSpeed()) location.speed else 0f,
                accuracyM = if (location.hasAccuracy()) location.accuracy else 15f,
            )
        val prev = cur.points.lastOrNull()
        if (!SportEngine.isAcceptableFix(prev, fix, cur.activityType)) {
            SportTrackerStore.update { it.copy(gpsAccuracyM = fix.accuracyM) }
            return
        }

        lastFixTimeMs = fix.timeMs
        val segDist = if (prev != null) prev.toPoint().distance(fix.toPoint()) else 0.0
        val dtSec = if (prev != null) ((fix.timeMs - prev.timeMs) / 1000.0).coerceAtLeast(0.5) else 1.0
        val speed =
            when {
                fix.speedMps > 0.3f -> fix.speedMps.toDouble()
                prev != null -> segDist / dtSec
                else -> 0.0
            }

        var nextGain = cur.elevGainM
        if (!elevAnchor.isFinite()) {
            elevAnchor = alt
        } else {
            val dAlt = alt - elevAnchor
            if (dAlt >= 2.2) {
                nextGain += dAlt
                elevAnchor = alt
            } else if (dAlt <= -2.2) {
                elevAnchor = alt
            }
        }

        val nextDist = cur.distanceM + segDist
        val km = nextDist / 1000.0
        val kcal =
            if (cur.activityType == ActivityType.RUN) {
                (1.036 * 78.0 * km + nextGain * 0.12).toInt()
            } else {
                (0.42 * 78.0 * km * (1.0 + nextGain / 250.0)).toInt()
            }
        val paused = SportEngine.isAutoPaused(speed, cur.activityType)

        SportTrackerStore.update {
            it.copy(
                points = it.points + fix,
                distanceM = nextDist,
                currentSpeedMps = speed,
                elevGainM = nextGain,
                calories = kcal,
                autoPaused = paused,
                gpsAccuracyM = fix.accuracyM,
                statusMessage = if (paused) "Авто-пауза" else "GPS ±${fix.accuracyM.toInt()} м",
            )
        }
    }

    private fun enterForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Запись тренировок",
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        }
    }

    private fun buildNotification(state: LiveTrackingState): Notification {
        val openIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val kmStr = String.format(Locale.US, "%.2f км", state.distanceM / 1000.0)
        val primary = SportEngine.formatPrimaryMetric(state.distanceM, state.movingSec, state.activityType)
        val statusSuffix =
            when {
                state.status == TrackingStatus.PAUSED -> " · Пауза"
                state.autoPaused -> " · Авто-пауза"
                else -> ""
            }
        val title = "Comfort Path · ${state.activityType.label}$statusSuffix"
        val body = "$kmStr · $primary · ${SportEngine.formatDuration(state.movingSec)}"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }.setSmallIcon(R.drawable.mark)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .build()
    }

    private fun updateNotification(state: LiveTrackingState) {
        if (state.status == TrackingStatus.IDLE) return
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIF_ID, buildNotification(state))
        }
    }

    override fun onDestroy() {
        stopGpsUpdates()
        tickerJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
