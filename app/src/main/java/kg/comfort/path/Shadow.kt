package kg.comfort.path

import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.*

data class Point(val lon: Double, val lat: Double) {
    fun inside() = lon in 74.593..74.613 && lat in 42.865..42.882

    fun distance(p: Point) = hypot((lon - p.lon) * 81600, (lat - p.lat) * 111100)
}

data class Obstacle(
    val points: List<List<Double>>,
    val height: Double,
    val radius: Double,
    val estimated: Boolean,
)

data class Walk(
    val points: List<Point>,
    val seconds: Double,
    val km: Double,
    val shade: Double = 0.0,
    val unknown: Double = 0.0,
    val estimatedShade: Double = 0.0,
)

data class Sun(val east: Double, val north: Double, val slope: Double)

fun sun(p: Point, time: Long): Sun {
    val utc = Instant.ofEpochSecond(time).atZone(ZoneOffset.UTC)
    val hour = utc.hour + utc.minute / 60.0 + utc.second / 3600.0
    val g = 2 * PI / 365 * (utc.dayOfYear - 1 + (hour - 12) / 24)
    val dec =
        0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) +
            0.000907 * sin(2 * g) - 0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
    val eq =
        229.18 *
            (0.000075 + 0.001868 * cos(g) -
                0.032077 * sin(g) -
                0.014615 * cos(2 * g) -
                0.040849 * sin(2 * g))
    val a = Math.toRadians(hour * 15 + p.lon + eq / 4 - 180)
    val lat = Math.toRadians(p.lat)
    val east = -cos(dec) * sin(a)
    val north = sin(dec) * cos(lat) - cos(dec) * cos(a) * sin(lat)
    val up = sin(dec) * sin(lat) + cos(dec) * cos(a) * cos(lat)
    val horizontal = hypot(east, north).coerceAtLeast(1e-9)
    return Sun(east / horizontal, north / horizontal, up / horizontal)
}

class Shadow(private val objects: List<Obstacle>) {
    private data class Shape(
        val vertices: List<Pair<Double, Double>>,
        val h: Double,
        val radius: Double,
        val x: Double,
        val y: Double,
        val reach: Double,
        val estimated: Boolean,
    )

    private val shapes =
        objects.map { o ->
            val v = o.points.map { (it[0] - 74.6) * 81600 to (it[1] - 42.87) * 111100 }
            val (x, y) = v.first()
            Shape(
                v,
                o.height,
                o.radius,
                x,
                y,
                v.maxOf { hypot(it.first - x, it.second - y) } + o.radius,
                o.estimated,
            )
        }

    // Trace a horizontal ray towards the sun. The ray height rises with distance.
    private fun cover(p: Point, s: Sun): Int {
        if (s.slope <= 0.05) return -1
        val x = (p.lon - 74.6) * 81600
        val y = (p.lat - 42.87) * 111100
        var uncertain = false
        var estimated = false
        for (o in shapes) {
            val dx = o.x - x
            val dy = o.y - y
            val along = dx * s.east + dy * s.north
            val across = dx * s.north - dy * s.east
            if (
                abs(across) > o.reach ||
                    along < -o.reach ||
                    along - o.reach > (if (o.h > 0) o.h else 100.0) / s.slope
            )
                continue
            if (o.radius > 0) {
                val half = sqrt(max(0.0, o.radius * o.radius - across * across))
                if (
                    (along + half) * s.slope >= o.h * 0.4 && max(0.0, along - half) * s.slope <= o.h
                )
                    estimated = true
            } else
                for (i in 1 until o.vertices.size) {
                    val (ax, ay) = o.vertices[i - 1]
                    val (bx, by) = o.vertices[i]
                    val ex = bx - ax
                    val ey = by - ay
                    val det = s.east * ey - s.north * ex
                    if (abs(det) < 1e-8) continue
                    val t = ((ax - x) * ey - (ay - y) * ex) / det
                    val u = ((ax - x) * s.north - (ay - y) * s.east) / det
                    if (t >= 0 && u in 0.0..1.0) {
                        if (o.h <= 0) uncertain = true
                        else if (t * s.slope <= o.h) {
                            if (!o.estimated) return 1
                            estimated = true
                        }
                    }
                }
        }
        return when { estimated -> 2; uncertain -> -1; else -> 0 }
    }

    fun score(w: Walk, start: Long): Walk {
        val lengths = w.points.zipWithNext { a, b -> a.distance(b) }
        val total = lengths.sum()
        if (total <= 0) return w.copy(unknown = 1.0)
        var done = 0.0
        var shaded = 0.0
        var estimated = 0.0
        var unknown = 0.0
        lengths.forEachIndexed { i, len ->
            val a = w.points[i]
            val b = w.points[i + 1]
            val n = ceil(len / 8).toInt().coerceAtLeast(1)
            repeat(n) { j ->
                val f = (j + 0.5) / n
                val p = Point(a.lon + (b.lon - a.lon) * f, a.lat + (b.lat - a.lat) * f)
                when (cover(p, sun(p, start + ((done + len * f) / total * w.seconds).toLong()))) {
                    1 -> shaded += len / n
                    2 -> estimated += len / n
                    -1 -> unknown += len / n
                }
            }
            done += len
        }
        return w.copy(shade = (shaded + estimated) / total, estimatedShade = estimated / total, unknown = unknown / total)
    }
}

fun comfortable(walks: List<Walk>, extra: Int): Walk? {
    val fast = walks.minByOrNull { it.seconds } ?: return null
    return walks
        .filter {
            it.seconds <= fast.seconds * (1 + extra / 100.0) && it.shade > fast.shade + 0.001
        }
        .maxByOrNull { it.shade }
}

fun decode(encoded: String): List<Point> {
    var index = 0
    var lat = 0
    var lon = 0
    fun delta(): Int {
        var result = 0
        var shift = 0
        do {
            val b = encoded[index++].code - 63
            result = result or ((b and 31) shl shift)
            shift += 5
        } while (b >= 32)
        return if (result and 1 == 1) (result shr 1).inv() else result shr 1
    }
    return buildList {
        while (index < encoded.length) {
            lat += delta()
            lon += delta()
            add(Point(lon / 1e6, lat / 1e6))
        }
    }
}
