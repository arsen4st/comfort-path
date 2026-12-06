package kg.comfort.path

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

enum class ActivityType(val label: String, val shortLabel: String) {
    RUN("Бег", "Бег"),
    RIDE("Велосипед", "Вело"),
}

data class TrackPoint(
    val lon: Double,
    val lat: Double,
    val altM: Double = Double.NaN,
    val timeMs: Long = 0L,
    val speedMps: Float = 0f,
    val accuracyM: Float = 10f,
) {
    fun toPoint(): Point = Point(lon, lat)
}

data class KmSplit(
    val kmIndex: Int,
    val durationSec: Int,
    val distanceM: Double,
    val elevDeltaM: Double,
) {
    val paceSecPerKm: Int
        get() = if (distanceM > 10.0) (durationSec / (distanceM / 1000.0)).roundToInt() else 0

    val speedKmh: Double
        get() = if (durationSec > 0) (distanceM / durationSec) * 3.6 else 0.0
}

data class BishkekSegment(
    val id: String,
    val name: String,
    val subtitle: String,
    val type: ActivityType,
    val start: Point,
    val mid: Point,
    val end: Point,
    val approxKm: Double,
)

data class SegmentEffort(
    val segmentId: String,
    val segmentName: String,
    val durationSec: Int,
    val distanceM: Double,
) {
    val paceSecPerKm: Int
        get() = if (distanceM > 10.0) (durationSec / (distanceM / 1000.0)).roundToInt() else 0

    val speedKmh: Double
        get() = if (durationSec > 0) (distanceM / durationSec) * 3.6 else 0.0
}

data class PersonalRecord(
    val type: ActivityType,
    val distanceM: Int,
    val label: String,
    val bestSec: Int,
    val workoutId: Int,
    val workoutTitle: String,
    val achievedAt: Long,
) {
    val paceSecPerKm: Int
        get() = if (distanceM > 0) (bestSec * 1000.0 / distanceM).roundToInt() else 0

    val speedKmh: Double
        get() = if (bestSec > 0) (distanceM.toDouble() / bestSec) * 3.6 else 0.0
}

data class WorkoutSummary(
    val distanceM: Double,
    val movingSec: Int,
    val elapsedSec: Int,
    val elevGainM: Double,
    val elevLossM: Double,
    val maxSpeedMps: Double,
    val calories: Int,
    val splits: List<KmSplit>,
    val segmentEfforts: List<SegmentEffort>,
)

object SportEngine {
    val RUN_PR_DISTANCES: List<Pair<Int, String>> =
        listOf(
            400 to "400 м",
            1000 to "1 км",
            3000 to "3 км",
            5000 to "5 км",
            10000 to "10 км",
            21097 to "21.1 км",
        )

    val RIDE_PR_DISTANCES: List<Pair<Int, String>> =
        listOf(
            1000 to "1 км",
            5000 to "5 км",
            10000 to "10 км",
            20000 to "20 км",
            50000 to "50 км",
        )

    /** Curated iconic running & cycling segments across Bishkek. */
    val BISHKEK_SEGMENTS: List<BishkekSegment> =
        listOf(
            BishkekSegment(
                id = "erkindik-alley",
                name = "Бульвар Эркиндик",
                subtitle = "Тенистая центральная аллея · юг → север",
                type = ActivityType.RUN,
                start = Point(74.6063, 42.8655),
                mid = Point(74.6061, 42.8732),
                end = Point(74.6059, 42.8794),
                approxKm = 1.55,
            ),
            BishkekSegment(
                id = "botanical-loop",
                name = "Ботанический сад · аллея",
                subtitle = "Зелёный беговой отрезок вдоль Ахунбаева",
                type = ActivityType.RUN,
                start = Point(74.6262, 42.8458),
                mid = Point(74.6318, 42.8482),
                end = Point(74.6365, 42.8456),
                approxKm = 1.15,
            ),
            BishkekSegment(
                id = "ataturk-run",
                name = "Парк Ататюрка · круг",
                subtitle = "Ровный парковый сегмент в тени",
                type = ActivityType.RUN,
                start = Point(74.5992, 42.8425),
                mid = Point(74.6042, 42.8400),
                end = Point(74.6005, 42.8362),
                approxKm = 1.05,
            ),
            BishkekSegment(
                id = "south-magistral-bike",
                name = "Южная магистраль · велодорожка",
                subtitle = "Быстрая велодорожка Токомбаева · восток → запад",
                type = ActivityType.RIDE,
                start = Point(74.6420, 42.8238),
                mid = Point(74.6210, 42.8254),
                end = Point(74.5985, 42.8270),
                approxKm = 3.55,
            ),
            BishkekSegment(
                id = "aitmatov-climb",
                name = "Пр. Ч. Айтматова · подъём к горам",
                subtitle = "Затяжной набор высоты на юг (+65 м)",
                type = ActivityType.RIDE,
                start = Point(74.5872, 42.8610),
                mid = Point(74.5874, 42.8470),
                end = Point(74.5878, 42.8330),
                approxKm = 3.10,
            ),
            BishkekSegment(
                id = "panfilov-oak",
                name = "Панфилова → Дубовый парк",
                subtitle = "Классическая парковая связка в центре",
                type = ActivityType.RUN,
                start = Point(74.5990, 42.8796),
                mid = Point(74.6037, 42.8768),
                end = Point(74.6084, 42.8776),
                approxKm = 0.90,
            ),
        )

    /**
     * Smooth foothill elevation estimate for Bishkek when GPS altitude is unavailable.
     * Bishkek slopes gently down from ~940 m in the south (42.805) to ~680 m in the north (42.930).
     */
    fun estimateBishkekElevationM(lon: Double, lat: Double): Double {
        val northFrac = ((lat - COVERAGE_MIN_LAT) / (COVERAGE_MAX_LAT - COVERAGE_MIN_LAT)).coerceIn(0.0, 1.0)
        val eastBias = ((lon - 74.60) * 90.0).coerceIn(-25.0, 25.0)
        return 938.0 - northFrac * 258.0 + eastBias * 0.25
    }

    /** Returns true if a new GPS point is realistic (filters GPS teleports and bad fixes). */
    fun isAcceptableFix(
        prev: TrackPoint?,
        candidate: TrackPoint,
        type: ActivityType,
    ): Boolean {
        if (!candidate.lon.isFinite() || !candidate.lat.isFinite()) return false
        if (candidate.accuracyM > 40f) return false
        if (prev == null) return true
        val dtSec = (candidate.timeMs - prev.timeMs) / 1000.0
        if (dtSec < 0.2) return false
        val distM = prev.toPoint().distance(candidate.toPoint())
        val maxPlausibleMps = if (type == ActivityType.RIDE) 34.0 else 13.0
        if (distM / dtSec > maxPlausibleMps) return false
        // Suppress stationary GPS jitter (< 2.2 m)
        if (distM < 2.2 && candidate.speedMps < 0.6f) return false
        return true
    }

    fun isAutoPaused(speedMps: Double, type: ActivityType): Boolean =
        if (type == ActivityType.RIDE) speedMps < 1.05 else speedMps < 0.48

    fun analyzeTrack(
        points: List<TrackPoint>,
        type: ActivityType,
        weightKg: Double = 78.0,
    ): WorkoutSummary {
        if (points.size < 2) {
            return WorkoutSummary(0.0, 0, 0, 0.0, 0.0, 0.0, 0, emptyList(), emptyList())
        }

        // Smooth elevations with a 5-point moving average (falling back to Bishkek slope model)
        val rawAlt =
            DoubleArray(points.size) { i ->
                val a = points[i].altM
                if (a.isFinite() && a > 100.0 && a < 4500.0) a
                else estimateBishkekElevationM(points[i].lon, points[i].lat)
            }
        val smoothAlt = DoubleArray(points.size)
        for (i in points.indices) {
            val lo = (i - 2).coerceAtLeast(0)
            val hi = (i + 2).coerceAtMost(points.lastIndex)
            var sum = 0.0
            for (k in lo..hi) sum += rawAlt[k]
            smoothAlt[i] = sum / (hi - lo + 1)
        }

        var totalDist = 0.0
        var movingMs = 0L
        var maxSpeed = 0.0
        var elevGain = 0.0
        var elevLoss = 0.0
        var elevAnchor = smoothAlt[0]

        val splits = ArrayList<KmSplit>()
        var splitIndex = 1
        var splitStartDist = 0.0
        var splitStartMovingMs = 0L
        var splitStartAlt = smoothAlt[0]

        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val cur = points[i]
            val segDist = prev.toPoint().distance(cur.toPoint())
            val dtMs = (cur.timeMs - prev.timeMs).coerceAtLeast(0L)
            val dtSec = dtMs / 1000.0
            val instSpeed =
                when {
                    dtSec > 0.2 -> segDist / dtSec
                    cur.speedMps > 0f -> cur.speedMps.toDouble()
                    else -> 0.0
                }
            val moving = segDist >= 1.5 && !isAutoPaused(instSpeed, type) && dtSec <= 25.0
            if (moving) {
                totalDist += segDist
                movingMs += dtMs
                val plausibleCap = if (type == ActivityType.RIDE) 30.0 else 11.0
                if (instSpeed in 0.5..plausibleCap && instSpeed > maxSpeed) {
                    maxSpeed = instSpeed
                }
            }

            val altDiff = smoothAlt[i] - elevAnchor
            if (altDiff >= 2.0) {
                elevGain += altDiff
                elevAnchor = smoothAlt[i]
            } else if (altDiff <= -2.0) {
                elevLoss += -altDiff
                elevAnchor = smoothAlt[i]
            }

            // Record completed 1 km splits
            while (totalDist - splitStartDist >= 1000.0) {
                val segDurSec = ((movingMs - splitStartMovingMs) / 1000L).toInt().coerceAtLeast(1)
                splits.add(
                    KmSplit(
                        kmIndex = splitIndex++,
                        durationSec = segDurSec,
                        distanceM = 1000.0,
                        elevDeltaM = smoothAlt[i] - splitStartAlt,
                    )
                )
                splitStartDist += 1000.0
                splitStartMovingMs = movingMs
                splitStartAlt = smoothAlt[i]
            }
        }

        // Trailing partial split if > 150 m
        val remDist = totalDist - splitStartDist
        if (remDist >= 150.0) {
            val remSec = ((movingMs - splitStartMovingMs) / 1000L).toInt().coerceAtLeast(1)
            splits.add(
                KmSplit(
                    kmIndex = splitIndex,
                    durationSec = remSec,
                    distanceM = remDist,
                    elevDeltaM = smoothAlt.last() - splitStartAlt,
                )
            )
        }

        val elapsedSec =
            ((points.last().timeMs - points.first().timeMs) / 1000L).toInt().coerceAtLeast(1)
        val movingSec = (movingMs / 1000L).toInt().coerceIn(0, elapsedSec)
        val km = totalDist / 1000.0
        val kcal =
            if (type == ActivityType.RUN) {
                (1.036 * weightKg * km + elevGain * 0.12).roundToInt()
            } else {
                (0.42 * weightKg * km * (1.0 + elevGain / 250.0)).roundToInt()
            }

        val efforts = matchSegments(points, type)

        return WorkoutSummary(
            distanceM = totalDist,
            movingSec = movingSec,
            elapsedSec = elapsedSec,
            elevGainM = elevGain,
            elevLossM = elevLoss,
            maxSpeedMps = maxSpeed,
            calories = kcal.coerceAtLeast(0),
            splits = splits,
            segmentEfforts = efforts,
        )
    }

    /** Matches a GPS track against Bishkek Strava segments (start -> mid -> end within 45 m). */
    fun matchSegments(points: List<TrackPoint>, type: ActivityType): List<SegmentEffort> {
        if (points.size < 4) return emptyList()
        val cumDist = DoubleArray(points.size)
        for (i in 1 until points.size) {
            cumDist[i] = cumDist[i - 1] + points[i - 1].toPoint().distance(points[i].toPoint())
        }

        val efforts = ArrayList<SegmentEffort>()
        val toleranceM = 48.0
        for (seg in BISHKEK_SEGMENTS) {
            if (seg.type != type) continue
            var startIdx = -1
            var bestStartD = toleranceM
            for (i in points.indices) {
                val d = points[i].toPoint().distance(seg.start)
                if (d < bestStartD) {
                    bestStartD = d
                    startIdx = i
                }
            }
            if (startIdx < 0) continue

            var midIdx = -1
            var bestMidD = toleranceM
            for (i in startIdx + 1 until points.size) {
                val d = points[i].toPoint().distance(seg.mid)
                if (d < bestMidD) {
                    bestMidD = d
                    midIdx = i
                }
            }
            if (midIdx < 0) continue

            var endIdx = -1
            var bestEndD = toleranceM
            for (i in midIdx + 1 until points.size) {
                val d = points[i].toPoint().distance(seg.end)
                if (d < bestEndD) {
                    bestEndD = d
                    endIdx = i
                }
            }
            if (endIdx < 0) continue

            val distM = (cumDist[endIdx] - cumDist[startIdx]).coerceAtLeast(100.0)
            val durSec = ((points[endIdx].timeMs - points[startIdx].timeMs) / 1000L).toInt()
            if (durSec > 5) {
                efforts.add(
                    SegmentEffort(
                        segmentId = seg.id,
                        segmentName = seg.name,
                        durationSec = durSec,
                        distanceM = distM,
                    )
                )
            }
        }
        return efforts
    }

    /**
     * Sliding-window fastest sub-segment detector for a single track & target distance.
     * Returns best duration in seconds, or null if the track is shorter than `targetDistanceM`.
     */
    fun fastestEffortSec(points: List<TrackPoint>, targetDistanceM: Double): Int? {
        if (points.size < 2 || targetDistanceM <= 0.0) return null
        val n = points.size
        val cumDist = DoubleArray(n)
        for (i in 1 until n) {
            cumDist[i] = cumDist[i - 1] + points[i - 1].toPoint().distance(points[i].toPoint())
        }
        if (cumDist[n - 1] < targetDistanceM) return null

        var bestSec = Double.POSITIVE_INFINITY
        var left = 0
        for (right in 1 until n) {
            while (left < right && cumDist[right] - cumDist[left + 1] >= targetDistanceM) {
                left++
            }
            val spanDist = cumDist[right] - cumDist[left]
            if (spanDist >= targetDistanceM) {
                val spanSec = (points[right].timeMs - points[left].timeMs) / 1000.0
                if (spanSec > 1.0) {
                    // Interpolate exact time for targetDistanceM
                    val scaled = spanSec * (targetDistanceM / spanDist)
                    if (scaled < bestSec) bestSec = scaled
                }
            }
        }
        return if (bestSec.isFinite()) bestSec.roundToInt().coerceAtLeast(1) else null
    }

    /** Computes Personal Records across all saved workouts. */
    fun computePersonalRecords(
        workouts: List<Pair<Workout, List<TrackPoint>>>
    ): List<PersonalRecord> {
        val bestByKey = LinkedHashMap<Pair<ActivityType, Int>, PersonalRecord>()
        for ((w, pts) in workouts) {
            val type = if (w.type == ActivityType.RIDE.name) ActivityType.RIDE else ActivityType.RUN
            val targets = if (type == ActivityType.RIDE) RIDE_PR_DISTANCES else RUN_PR_DISTANCES
            for ((distM, label) in targets) {
                if (w.distanceM < distM) continue
                val sec =
                    fastestEffortSec(pts, distM.toDouble())
                        ?: if (w.distanceM > 0.0 && w.movingSec > 0) {
                            (w.movingSec * (distM / w.distanceM)).roundToInt().coerceAtLeast(1)
                        } else {
                            continue
                        }
                val key = type to distM
                val cur = bestByKey[key]
                if (cur == null || sec < cur.bestSec) {
                    bestByKey[key] =
                        PersonalRecord(
                            type = type,
                            distanceM = distM,
                            label = label,
                            bestSec = sec,
                            workoutId = w.id,
                            workoutTitle = w.title,
                            achievedAt = w.startedAt,
                        )
                }
            }
        }
        return bestByKey.values.sortedWith(compareBy<PersonalRecord> { it.type.ordinal }.thenBy { it.distanceM })
    }

    /** Exports a recorded workout to standard GPX 1.1 XML (compatible with Strava / Garmin / Komoot). */
    fun exportGpx(workout: Workout, points: List<TrackPoint>): String {
        val iso = DateTimeFormatter.ISO_INSTANT
        val sb = StringBuilder(points.size * 96 + 512)
        val safeTitle =
            workout.title
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
        val gpxType = if (workout.type == ActivityType.RIDE.name) "cycling" else "running"
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"Comfort Path Bishkek\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("  <metadata>\n")
        sb.append("    <name>").append(safeTitle).append("</name>\n")
        sb.append("    <time>").append(iso.format(Instant.ofEpochSecond(workout.startedAt).atOffset(ZoneOffset.UTC))).append("</time>\n")
        sb.append("  </metadata>\n")
        sb.append("  <trk>\n")
        sb.append("    <name>").append(safeTitle).append("</name>\n")
        sb.append("    <type>").append(gpxType).append("</type>\n")
        sb.append("    <trkseg>\n")
        for (p in points) {
            val ele =
                if (p.altM.isFinite() && p.altM > 0.0) p.altM
                else estimateBishkekElevationM(p.lon, p.lat)
            sb.append(
                String.format(
                    Locale.US,
                    "      <trkpt lat=\"%.6f\" lon=\"%.6f\"><ele>%.1f</ele><time>%s</time></trkpt>\n",
                    p.lat,
                    p.lon,
                    ele,
                    iso.format(Instant.ofEpochMilli(if (p.timeMs > 0L) p.timeMs else workout.startedAt * 1000L)),
                )
            )
        }
        sb.append("    </trkseg>\n")
        sb.append("  </trk>\n")
        sb.append("</gpx>\n")
        return sb.toString()
    }

    fun formatDuration(totalSec: Int): String {
        val s = totalSec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val rem = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, rem)
        else String.format(Locale.US, "%02d:%02d", m, rem)
    }

    fun formatPace(secPerKm: Int): String {
        if (secPerKm <= 0 || secPerKm > 3600) return "--:--"
        val m = secPerKm / 60
        val s = secPerKm % 60
        return String.format(Locale.US, "%d:%02d", m, s)
    }

    fun formatPrimaryMetric(distanceM: Double, movingSec: Int, type: ActivityType): String {
        if (distanceM < 20.0 || movingSec < 3) {
            return if (type == ActivityType.RIDE) "0.0 км/ч" else "--:-- /км"
        }
        return if (type == ActivityType.RIDE) {
            val kmh = (distanceM / movingSec) * 3.6
            String.format(Locale.US, "%.1f км/ч", kmh)
        } else {
            val paceSec = (movingSec / (distanceM / 1000.0)).roundToInt()
            "${formatPace(paceSec)} /км"
        }
    }
}
