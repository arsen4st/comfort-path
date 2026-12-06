package kg.comfort.path

import java.util.Locale
import kotlin.math.*

enum class GhostMode(val label: String, val subtitle: String) {
    PRECISE("Точный", "Друзья видят точное место"),
    BLURRED("Размытый", "Округление в радиусе ~600 м"),
    FROZEN("Заморожен", "Показывает последнюю сохранённую точку"),
    INVISIBLE("Невидимка", "Скрывает вас с карты друзей"),
}

enum class FriendActivity(val label: String) {
    STILL("На месте"),
    WALK("Идёт"),
    RUN("Бежит"),
    RIDE("На вело"),
    DRIVE("В пути"),
}

data class FriendPin(
    val id: String,
    val name: String,
    val initials: String,
    val colorHex: String,
    val lon: Double,
    val lat: Double,
    val speedMps: Double = 0.0,
    val activity: FriendActivity = FriendActivity.STILL,
    val batteryPct: Int = 100,
    val ghostMode: GhostMode = GhostMode.PRECISE,
    val statusText: String = "",
    val updatedAtEpoch: Long = 0L,
    val isDemo: Boolean = false,
) {
    fun toPoint(): Point = Point(lon, lat)
}

data class BlinkPing(
    val fromId: String,
    val fromName: String,
    val emoji: String,
    val text: String,
    val epoch: Long,
)

data class MeetSpot(
    val label: String,
    val point: Point,
    val distanceFromMeM: Double,
    val distanceFromFriendM: Double,
    val shadeScore: Double,
)

object BlinkEngine {
    /** Approximate 600 m fuzzy grid cell sizes at Bishkek latitude (~42.87° N). */
    private const val BLUR_CELL_LON = 0.0074 // ~604 m
    private const val BLUR_CELL_LAT = 0.0054 // ~600 m

    fun inferActivity(speedMps: Double): FriendActivity =
        when {
            speedMps < 0.5 -> FriendActivity.STILL
            speedMps < 2.3 -> FriendActivity.WALK
            speedMps < 4.8 -> FriendActivity.RUN
            speedMps < 10.5 -> FriendActivity.RIDE
            else -> FriendActivity.DRIVE
        }

    /**
     * Applies Ghost Mode privacy transformation before publishing user location to friends:
     * - PRECISE: exact GPS coordinate
     * - BLURRED: snaps to deterministic ~600 m grid cell center (never reveals exact address)
     * - FROZEN: holds [frozenAnchor] fixed until unfrozen
     * - INVISIBLE: returns null (hidden from peers)
     */
    fun applyGhostMode(
        current: Point,
        mode: GhostMode,
        frozenAnchor: Point? = null,
    ): Point? =
        when (mode) {
            GhostMode.PRECISE -> current
            GhostMode.BLURRED -> {
                val snappedLon = (floor(current.lon / BLUR_CELL_LON) + 0.5) * BLUR_CELL_LON
                val snappedLat = (floor(current.lat / BLUR_CELL_LAT) + 0.5) * BLUR_CELL_LAT
                Point(snappedLon, snappedLat)
            }
            GhostMode.FROZEN -> frozenAnchor ?: current
            GhostMode.INVISIBLE -> null
        }

    /**
     * Computes a fair, high-comfort ("Meet in the Middle") meeting spot between two friends.
     * Evaluates the geometric midpoint, 4 cardinal 180 m micro-offsets, and nearby Bishkek
     * landmarks, ranking by shade/wind-shelter minus unfairness detour penalty.
     */
    fun findShadedMidpoint(
        me: Point,
        friend: Point,
        shadow: Shadow,
        epoch: Long,
        personHeightM: Double = DEFAULT_PERSON_HEIGHT_M,
        seasonMode: SeasonMode = SeasonMode.SUMMER,
        windFromDeg: Double = 315.0,
    ): MeetSpot {
        val midLon = ((me.lon + friend.lon) * 0.5).coerceIn(COVERAGE_MIN_LON, COVERAGE_MAX_LON)
        val midLat = ((me.lat + friend.lat) * 0.5).coerceIn(COVERAGE_MIN_LAT, COVERAGE_MAX_LAT)
        val rawMid = Point(midLon, midLat)
        val directDist = me.distance(friend).coerceAtLeast(100.0)

        val candidates = ArrayList<Pair<String, Point>>(9)
        candidates.add("Центр встречи" to rawMid)

        val offLon = 160.0 / 81600.0
        val offLat = 160.0 / 111100.0
        candidates.add("Тенистая точка (север)" to Point(midLon, (midLat + offLat).coerceIn(COVERAGE_MIN_LAT, COVERAGE_MAX_LAT)))
        candidates.add("Тенистая точка (юг)" to Point(midLon, (midLat - offLat).coerceIn(COVERAGE_MIN_LAT, COVERAGE_MAX_LAT)))
        candidates.add("Тенистая точка (восток)" to Point((midLon + offLon).coerceIn(COVERAGE_MIN_LON, COVERAGE_MAX_LON), midLat))
        candidates.add("Тенистая точка (запад)" to Point((midLon - offLon).coerceIn(COVERAGE_MIN_LON, COVERAGE_MAX_LON), midLat))

        // Include nearby well-known Bishkek meeting spots if within 45% of direct distance
        val meetingLandmarks =
            listOf(
                "Площадь Ала-Тоо" to Point(74.6037, 42.8757),
                "Дубовый парк" to Point(74.6084, 42.8776),
                "Парк Панфилова" to Point(74.5990, 42.8796),
                "Бульвар Эркиндик" to Point(74.6061, 42.8732),
                "Парк Ататюрка" to Point(74.6015, 42.8400),
            )
        for ((name, pt) in meetingLandmarks) {
            if (pt.distance(rawMid) <= max(350.0, directDist * 0.35)) {
                candidates.add(name to pt)
            }
        }

        val ray =
            if (seasonMode == SeasonMode.WINTER) windRay(windFromDeg)
            else sunAt(midLon, midLat, epoch)

        var bestSpot: MeetSpot? = null
        var bestScore = Double.NEGATIVE_INFINITY

        for ((label, pt) in candidates) {
            // Sample a small 5-point neighborhood (center + ±15 m) for robust local comfort
            val epsLon = 15.0 / 81600.0
            val epsLat = 15.0 / 111100.0
            val samplePts =
                arrayOf(
                    pt,
                    Point(pt.lon + epsLon, pt.lat),
                    Point(pt.lon - epsLon, pt.lat),
                    Point(pt.lon, pt.lat + epsLat),
                    Point(pt.lon, pt.lat - epsLat),
                )
            var covered = 0.0
            if (ray.slope > 0.05) {
                for (sp in samplePts) {
                    val code = shadow.sampleCover(sp.lon, sp.lat, ray, personHeightM)
                    if (code == 1 || code == 2) covered += 1.0
                }
            }
            val shadeScore = covered / samplePts.size
            val dMe = me.distance(pt)
            val dFriend = friend.distance(pt)
            val driftPenalty = pt.distance(rawMid) / directDist
            val unfairness = abs(dMe - dFriend) / directDist
            val totalScore = shadeScore * 1.2 - driftPenalty * 0.55 - unfairness * 0.45

            if (totalScore > bestScore) {
                bestScore = totalScore
                bestSpot =
                    MeetSpot(
                        label = label,
                        point = pt,
                        distanceFromMeM = dMe,
                        distanceFromFriendM = dFriend,
                        shadeScore = shadeScore,
                    )
            }
        }

        return bestSpot
            ?: MeetSpot(
                label = "Центр встречи",
                point = rawMid,
                distanceFromMeM = me.distance(rawMid),
                distanceFromFriendM = friend.distance(rawMid),
                shadeScore = 0.0,
            )
    }

    fun makeInitials(name: String): String {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return when {
            parts.isEmpty() -> "CP"
            parts.size == 1 -> parts[0].take(2).uppercase(Locale.ROOT)
            else -> (parts[0].take(1) + parts[1].take(1)).uppercase(Locale.ROOT)
        }
    }

    fun formatSpeedOrActivity(pin: FriendPin): String {
        val kmh = pin.speedMps * 3.6
        return when (pin.activity) {
            FriendActivity.STILL -> "На месте"
            else -> String.format(Locale.US, "%s · %.1f км/ч", pin.activity.label, kmh)
        }
    }

    fun formatDistance(meters: Double): String =
        if (meters < 1000.0) "${meters.roundToInt()} м"
        else String.format(Locale.US, "%.1f км", meters / 1000.0)

    /**
     * Optional local Bishkek demo circle so a user on a single phone can immediately preview
     * live pins, Ghost Mode, "Route in shade to friend", and "Meet in the middle" before hosting
     * the realtime backend.
     */
    fun demoFriends(nowEpoch: Long): List<FriendPin> =
        listOf(
            FriendPin(
                id = "demo-aibek",
                name = "Айбек (демо)",
                initials = "АБ",
                colorHex = "#D94E28",
                lon = 74.6084,
                lat = 42.8776,
                speedMps = 3.1,
                activity = FriendActivity.RUN,
                batteryPct = 78,
                ghostMode = GhostMode.PRECISE,
                statusText = "Бегает в Дубовом парке",
                updatedAtEpoch = nowEpoch - 12,
                isDemo = true,
            ),
            FriendPin(
                id = "demo-alina",
                name = "Алина (демо)",
                initials = "АЛ",
                colorHex = "#27533B",
                lon = 74.6061,
                lat = 42.8722,
                speedMps = 1.3,
                activity = FriendActivity.WALK,
                batteryPct = 54,
                ghostMode = GhostMode.PRECISE,
                statusText = "Гуляет по Эркиндику",
                updatedAtEpoch = nowEpoch - 25,
                isDemo = true,
            ),
            FriendPin(
                id = "demo-timur",
                name = "Тимур (демо)",
                initials = "ТМ",
                colorHex = "#256EA1",
                lon = 74.6145,
                lat = 42.8635,
                speedMps = 5.4,
                activity = FriendActivity.RIDE,
                batteryPct = 91,
                ghostMode = GhostMode.BLURRED,
                statusText = "Катит на вело в центр",
                updatedAtEpoch = nowEpoch - 40,
                isDemo = true,
            ),
        )
}
