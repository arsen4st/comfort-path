package kg.comfort.path

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale
import kotlin.math.*

enum class ComfortPoiKind(val code: String, val label: String, val colorHex: String) {
    WATER("water", "Фонтанчики", "#2D7FB8"),
    BENCH("bench", "Скамейки", "#5C8A61"),
    SHELTER("shelter", "Навесы", "#8A7355"),
    CAFE("cafe", "Кофейни", "#B86B35");

    companion object {
        fun fromCode(code: String): ComfortPoiKind? = entries.find { it.code == code }
    }
}

data class ComfortPoi(
    val kind: ComfortPoiKind,
    val name: String,
    val lon: Double,
    val lat: Double,
) {
    fun toPoint(): Point = Point(lon, lat)
}

data class TurnCue(
    val distanceFromStartM: Int,
    val instruction: String,
)

object ComfortNavigator {
    /** Finds comfort POIs within [corridorM] meters of a route polyline. */
    fun poisAlongWalk(
        walk: Walk,
        allPois: List<ComfortPoi>,
        corridorM: Double = 45.0,
    ): Map<ComfortPoiKind, Int> {
        if (walk.points.size < 2 || allPois.isEmpty()) return emptyMap()
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        for (p in walk.points) {
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
        }
        val padLon = (corridorM + 20.0) / 81600.0
        val padLat = (corridorM + 20.0) / 111100.0
        minLon -= padLon
        maxLon += padLon
        minLat -= padLat
        maxLat += padLat

        // Subsample route vertices every ~25 m for fast corridor check
        val samples = ArrayList<Point>(walk.points.size)
        var lastAdded = walk.points.first()
        samples.add(lastAdded)
        for (i in 1 until walk.points.size) {
            val pt = walk.points[i]
            if (pt.distance(lastAdded) >= 22.0 || i == walk.points.lastIndex) {
                samples.add(pt)
                lastAdded = pt
            }
        }

        val counts = LinkedHashMap<ComfortPoiKind, Int>()
        for (poi in allPois) {
            if (poi.lon !in minLon..maxLon || poi.lat !in minLat..maxLat) continue
            val pPt = poi.toPoint()
            var near = false
            for (sp in samples) {
                if (pPt.distance(sp) <= corridorM) {
                    near = true
                    break
                }
            }
            if (near) {
                counts[poi.kind] = (counts[poi.kind] ?: 0) + 1
            }
        }
        return counts
    }

    fun formatPoiSummary(counts: Map<ComfortPoiKind, Int>): String {
        if (counts.isEmpty()) return ""
        val parts = ArrayList<String>(4)
        counts[ComfortPoiKind.WATER]?.let { parts.add("вода: $it") }
        counts[ComfortPoiKind.BENCH]?.let { parts.add("скамейки: $it") }
        counts[ComfortPoiKind.SHELTER]?.let { parts.add("навесы: $it") }
        counts[ComfortPoiKind.CAFE]?.let { parts.add("кофейни: $it") }
        return parts.joinToString(" · ")
    }

    /** Extracts concise Russian turn-by-turn cues from a route polyline. */
    fun extractTurnCues(walk: Walk, seasonMode: SeasonMode): List<TurnCue> {
        val pts = walk.points
        if (pts.size < 3) return emptyList()
        val cues = ArrayList<TurnCue>()

        if (walk.preferredSide != 0 && walk.unknown < 0.999) {
            val sideWord = if (walk.preferredSide < 0) "левой" else "правой"
            val reason =
                if (seasonMode == SeasonMode.WINTER) "более укрытой от ветра" else "теневой"
            cues.add(TurnCue(0, "Держитесь $sideWord $reason стороны улицы"))
        }

        var cumM = 0.0
        var lastCueM = -100.0
        for (i in 1 until pts.lastIndex) {
            val prev = pts[i - 1]
            val cur = pts[i]
            val next = pts[i + 1]
            val d1 = prev.distance(cur)
            cumM += d1
            if (d1 < 8.0 || cur.distance(next) < 8.0) continue
            if (cumM - lastCueM < 60.0) continue

            val ax = (cur.lon - prev.lon) * 81600.0
            val ay = (cur.lat - prev.lat) * 111100.0
            val bx = (next.lon - cur.lon) * 81600.0
            val by = (next.lat - cur.lat) * 111100.0
            val dot = ax * bx + ay * by
            val cross = ax * by - ay * bx
            val angleDeg = Math.toDegrees(atan2(cross, dot))
            if (abs(angleDeg) in 42.0..155.0) {
                val turnWord = if (angleDeg > 0) "налево" else "направо"
                val distRounded = ((cumM / 10.0).roundToInt() * 10).coerceAtLeast(10)
                cues.add(TurnCue(distRounded, "Через $distRounded метров поверните $turnWord"))
                lastCueM = cumM
                if (cues.size >= 5) break
            }
        }
        return cues
    }

    fun buildVoiceBrief(
        walk: Walk,
        seasonMode: SeasonMode,
        poiCounts: Map<ComfortPoiKind, Int>,
    ): String {
        val mins = (walk.seconds / 60).roundToInt().coerceAtLeast(1)
        val shadePct = (walk.shade * 100).roundToInt()
        val metric =
            if (seasonMode == SeasonMode.WINTER) "$shadePct процентов укрыто от ветра"
            else "$shadePct процентов пути в тени"
        val cues = extractTurnCues(walk, seasonMode)
        val firstCue = cues.firstOrNull()?.instruction?.let { ". $it" } ?: ""
        val nextCue = cues.getOrNull(1)?.instruction?.let { ". Далее: $it" } ?: ""
        val water = poiCounts[ComfortPoiKind.WATER]?.let { ". По пути есть питьевая вода" } ?: ""
        return "Маршрут $mins минут, $metric$firstCue$nextCue$water"
    }
}

/** Lightweight offline Russian TTS speaker for route guidance. */
class RouteVoiceGuide(context: Context) {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pendingText: String? = null

    init {
        val appCtx = context.applicationContext
        tts =
            TextToSpeech(appCtx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts
                    engine?.language = Locale("ru", "RU")
                    ready = true
                    pendingText?.let { text ->
                        pendingText = null
                        engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "comfort-route")
                    }
                }
            }
    }

    fun speak(text: String) {
        if (ready) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "comfort-route")
        } else {
            pendingText = text
        }
    }

    fun stop() {
        pendingText = null
        tts?.stop()
    }

    fun shutdown() {
        pendingText = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
    }
}
