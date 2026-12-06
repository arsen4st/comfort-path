package kg.comfort.path

import com.google.gson.stream.JsonReader
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

internal const val COVERAGE_MIN_LON = 74.500
internal const val COVERAGE_MAX_LON = 74.700
internal const val COVERAGE_MIN_LAT = 42.805
internal const val COVERAGE_MAX_LAT = 42.930

internal const val DEFAULT_PERSON_HEIGHT_M = 1.90
private const val SIDEWALK_OFFSET_M = 5.5
private const val WIND_SHELTER_RATIO = 3.5 // Downwind calm zone ~3.5x building height

enum class SeasonMode {
    SUMMER,
    WINTER,
}

data class Point(val lon: Double, val lat: Double) {
    fun inside() =
        lon in COVERAGE_MIN_LON..COVERAGE_MAX_LON && lat in COVERAGE_MIN_LAT..COVERAGE_MAX_LAT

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
    val preferredSide: Int = 0, // -1 = left sidewalk, +1 = right sidewalk, 0 = center/equal
    val sideAdvantage: Double = 0.0,
)

data class Sun(val east: Double, val north: Double, val slope: Double)

private fun dayOfYearFromEpochDay(epochDay: Long): Int {
    val z = epochDay + 719468L
    val era = (if (z >= 0) z else z - 146096L) / 146097L
    val doe = (z - era * 146097L).toInt()
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val y = yoe + era * 400L
    val doyMarch = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val leap = if ((y % 4L == 0L && y % 100L != 0L) || y % 400L == 0L) 1 else 0
    return if (doyMarch >= 306) doyMarch - 305 else doyMarch + 60 + leap
}

fun sun(p: Point, time: Long): Sun = sunAt(p.lon, p.lat, time)

internal fun sunAt(lon: Double, latDeg: Double, time: Long): Sun {
    val epochDay = Math.floorDiv(time, 86400L)
    val secOfDay = Math.floorMod(time, 86400L).toInt()
    val h = secOfDay / 3600
    val rem = secOfDay - h * 3600
    val m = rem / 60
    val s = rem - m * 60
    val hour = h + m / 60.0 + s / 3600.0
    val dayOfYear = dayOfYearFromEpochDay(epochDay)
    val g = 2 * PI / 365 * (dayOfYear - 1 + (hour - 12) / 24)
    val eq =
        229.18 *
            (0.000075 +
                0.001868 * cos(g) -
                0.032077 * sin(g) -
                0.014615 * cos(2 * g) -
                0.040849 * sin(2 * g))
    val decl =
        0.006918 -
            0.399912 * cos(g) +
            0.070257 * sin(g) -
            0.006758 * cos(2 * g) +
            0.000907 * sin(2 * g) -
            0.002697 * cos(3 * g) +
            0.00148 * sin(3 * g)
    val ha = Math.toRadians(hour * 15 + lon + eq / 4 - 180)
    val lat = Math.toRadians(latDeg)
    val sinLat = sin(lat)
    val cosLat = cos(lat)
    val sinDecl = sin(decl)
    val cosDecl = cos(decl)
    val cosHa = cos(ha)
    val east = -cosDecl * sin(ha)
    val north = sinDecl * cosLat - cosDecl * cosHa * sinLat
    val up = sinDecl * sinLat + cosDecl * cosHa * cosLat
    val horiz = hypot(east, north).coerceAtLeast(1e-9)
    return Sun(east / horiz, north / horiz, up / horiz)
}

/**
 * Builds a virtual upwind ray vector for winter wind-shelter raycasting using the same 2D-DDA
 * grid. `windFromDeg` follows the meteorological convention (0 = from North, 90 = from East,
 * 180 = from South, 270 = from West).
 */
internal fun windRay(windFromDeg: Double): Sun {
    val rad = Math.toRadians(windFromDeg)
    val upwindEast = sin(rad)
    val upwindNorth = cos(rad)
    return Sun(upwindEast, upwindNorth, 1.0 / WIND_SHELTER_RATIO)
}

/**
 * Compact Structure-of-Arrays (SoA) shadow & wind-shelter engine with 2D-DDA uniform spatial grid.
 * Supports full-body person height (`personHeightM`), left/right sidewalk evaluation, winter
 * upwind wind-shelter scoring, and live cast-shadow polygon projection for MapLibre.
 */
class Shadow
private constructor(
    private val shapeCount: Int,
    private val vertOffsets: IntArray,
    private val vx: FloatArray,
    private val vy: FloatArray,
    private val h: FloatArray,
    private val maxH: FloatArray,
    private val radius: FloatArray,
    private val radiusSq: FloatArray,
    private val x0: FloatArray,
    private val y0: FloatArray,
    private val reach: FloatArray,
    private val minX: FloatArray,
    private val maxX: FloatArray,
    private val minY: FloatArray,
    private val maxY: FloatArray,
    private val estimated: BooleanArray,
    private val gMinX: Double,
    private val gMaxX: Double,
    private val gMinY: Double,
    private val gMaxY: Double,
    private val maxRayHeight: Double,
    private val maxReach: Double,
) {
    private class SeenState(size: Int) {
        val seen = IntArray(size)
        var stamp = 0

        fun nextStamp(): Int {
            var next = stamp + 1
            if (next == Int.MAX_VALUE) {
                seen.fill(0)
                next = 1
            }
            stamp = next
            return next
        }
    }

    private val seenPool =
        object : ThreadLocal<SeenState>() {
            override fun initialValue(): SeenState = SeenState(shapeCount)
        }

    companion object {
        private const val BIN_MAGIC_0 = 'C'.code.toByte()
        private const val BIN_MAGIC_1 = 'P'.code.toByte()
        private const val BIN_MAGIC_2 = 'O'.code.toByte()
        private const val BIN_MAGIC_3 = '1'.code.toByte()

        private fun buildSoA(
            count: Int,
            vertOffsets: IntArray,
            vx: FloatArray,
            vy: FloatArray,
            heights: FloatArray,
            radii: FloatArray,
            estimated: BooleanArray,
        ): Shadow {
            val maxH = FloatArray(count)
            val radiusSq = FloatArray(count)
            val x0 = FloatArray(count)
            val y0 = FloatArray(count)
            val reach = FloatArray(count)
            val minX = FloatArray(count)
            val maxX = FloatArray(count)
            val minY = FloatArray(count)
            val maxY = FloatArray(count)

            var gMinX = Double.POSITIVE_INFINITY
            var gMaxX = Double.NEGATIVE_INFINITY
            var gMinY = Double.POSITIVE_INFINITY
            var gMaxY = Double.NEGATIVE_INFINITY
            var mRayH = 0.0
            var mReach = 0.0

            for (i in 0 until count) {
                val start = vertOffsets[i]
                val end = vertOffsets[i + 1]
                if (start >= end) continue
                val sx0 = vx[start].toDouble()
                val sy0 = vy[start].toDouble()
                var sMinX = sx0
                var sMaxX = sx0
                var sMinY = sy0
                var sMaxY = sy0
                var maxDistSq = 0.0
                for (k in start + 1 until end) {
                    val px = vx[k].toDouble()
                    val py = vy[k].toDouble()
                    if (px < sMinX) sMinX = px
                    if (px > sMaxX) sMaxX = px
                    if (py < sMinY) sMinY = py
                    if (py > sMaxY) sMaxY = py
                    val dx = px - sx0
                    val dy = py - sy0
                    val dSq = dx * dx + dy * dy
                    if (dSq > maxDistSq) maxDistSq = dSq
                }
                val r = radii[i].toDouble()
                val rch = sqrt(maxDistSq) + r
                val hh = heights[i].toDouble()
                val mh = if (hh > 0.0) hh else 100.0

                x0[i] = sx0.toFloat()
                y0[i] = sy0.toFloat()
                maxH[i] = mh.toFloat()
                radiusSq[i] = (r * r).toFloat()
                reach[i] = rch.toFloat()
                val bMinX = sMinX - r
                val bMaxX = sMaxX + r
                val bMinY = sMinY - r
                val bMaxY = sMaxY + r
                minX[i] = bMinX.toFloat()
                maxX[i] = bMaxX.toFloat()
                minY[i] = bMinY.toFloat()
                maxY[i] = bMaxY.toFloat()

                if (bMinX < gMinX) gMinX = bMinX
                if (bMaxX > gMaxX) gMaxX = bMaxX
                if (bMinY < gMinY) gMinY = bMinY
                if (bMaxY > gMaxY) gMaxY = bMaxY
                if (mh > mRayH) mRayH = mh
                if (rch > mReach) mReach = rch
            }

            return Shadow(
                shapeCount = count,
                vertOffsets = vertOffsets,
                vx = vx,
                vy = vy,
                h = heights,
                maxH = maxH,
                radius = radii,
                radiusSq = radiusSq,
                x0 = x0,
                y0 = y0,
                reach = reach,
                minX = minX,
                maxX = maxX,
                minY = minY,
                maxY = maxY,
                estimated = estimated,
                gMinX = gMinX,
                gMaxX = gMaxX,
                gMinY = gMinY,
                gMaxY = gMaxY,
                maxRayHeight = mRayH,
                maxReach = mReach,
            )
        }

        fun fromBinary(stream: InputStream): Shadow {
            DataInputStream(BufferedInputStream(stream, 65536)).use { dis ->
                val header = ByteArray(12)
                dis.readFully(header)
                require(
                    header[0] == BIN_MAGIC_0 &&
                        header[1] == BIN_MAGIC_1 &&
                        header[2] == BIN_MAGIC_2 &&
                        header[3] == BIN_MAGIC_3
                ) { "Invalid objects.bin magic" }
                val hb = ByteBuffer.wrap(header, 4, 8).order(ByteOrder.LITTLE_ENDIAN)
                val count = hb.int
                val totalVerts = hb.int
                require(count >= 0 && totalVerts >= 0) { "Corrupted objects.bin header" }

                fun readIntArray(n: Int): IntArray {
                    val raw = ByteArray(n * 4)
                    dis.readFully(raw)
                    val out = IntArray(n)
                    ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(out)
                    return out
                }

                fun readFloatArray(n: Int): FloatArray {
                    val raw = ByteArray(n * 4)
                    dis.readFully(raw)
                    val out = FloatArray(n)
                    ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
                    return out
                }

                val vertOffsets = readIntArray(count + 1)
                val vx = readFloatArray(totalVerts)
                val vy = readFloatArray(totalVerts)
                val heights = readFloatArray(count)
                val radii = readFloatArray(count)
                val flags = ByteArray(count)
                dis.readFully(flags)
                val estimated = BooleanArray(count) { (flags[it].toInt() and 1) != 0 }

                return buildSoA(count, vertOffsets, vx, vy, heights, radii, estimated)
            }
        }

        private fun fromObstacles(objects: List<Obstacle>): Shadow {
            var totalVerts = 0
            var validCount = 0
            for (o in objects) {
                var c = 0
                for (pt in o.points) if (pt.size >= 2) c++
                if (c > 0) {
                    validCount++
                    totalVerts += c
                }
            }
            val vertOffsets = IntArray(validCount + 1)
            val vx = FloatArray(totalVerts)
            val vy = FloatArray(totalVerts)
            val heights = FloatArray(validCount)
            val radii = FloatArray(validCount)
            val estimated = BooleanArray(validCount)

            var objIdx = 0
            var vIdx = 0
            for (o in objects) {
                val start = vIdx
                for (pt in o.points) {
                    if (pt.size < 2) continue
                    vx[vIdx] = ((pt[0] - 74.6) * 81600.0).toFloat()
                    vy[vIdx] = ((pt[1] - 42.87) * 111100.0).toFloat()
                    vIdx++
                }
                if (vIdx > start) {
                    heights[objIdx] = o.height.toFloat()
                    radii[objIdx] = o.radius.toFloat()
                    estimated[objIdx] = o.estimated
                    objIdx++
                    vertOffsets[objIdx] = vIdx
                }
            }
            return buildSoA(validCount, vertOffsets, vx, vy, heights, radii, estimated)
        }

        fun fromStream(stream: InputStream): Shadow {
            JsonReader(InputStreamReader(stream.buffered(), Charsets.UTF_8)).use { reader ->
                var cap = 1600
                var vertOffsets = IntArray(cap + 1)
                var heights = FloatArray(cap)
                var radii = FloatArray(cap)
                var estimated = BooleanArray(cap)

                var vCap = 8192
                var vx = FloatArray(vCap)
                var vy = FloatArray(vCap)

                var count = 0
                var vCount = 0

                reader.beginArray()
                while (reader.hasNext()) {
                    val objVertStart = vCount
                    var objH = 0.0
                    var objR = 0.0
                    var objEst = false
                    reader.beginObject()
                    while (reader.hasNext()) {
                        when (reader.nextName()) {
                            "points" -> {
                                if (reader.peek() == com.google.gson.stream.JsonToken.NULL) {
                                    reader.nextNull()
                                } else {
                                    reader.beginArray()
                                    while (reader.hasNext()) {
                                        reader.beginArray()
                                        if (reader.hasNext()) {
                                            val lon = reader.nextDouble()
                                            if (reader.hasNext()) {
                                                val lat = reader.nextDouble()
                                                if (vCount == vCap) {
                                                    vCap *= 2
                                                    vx = vx.copyOf(vCap)
                                                    vy = vy.copyOf(vCap)
                                                }
                                                vx[vCount] = ((lon - 74.6) * 81600.0).toFloat()
                                                vy[vCount] = ((lat - 42.87) * 111100.0).toFloat()
                                                vCount++
                                            }
                                        }
                                        while (reader.hasNext()) reader.skipValue()
                                        reader.endArray()
                                    }
                                    reader.endArray()
                                }
                            }
                            "height" -> objH = reader.nextDouble()
                            "radius" -> objR = reader.nextDouble()
                            "estimated" -> objEst = reader.nextBoolean()
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject()
                    if (vCount > objVertStart) {
                        if (count == cap) {
                            cap *= 2
                            vertOffsets = vertOffsets.copyOf(cap + 1)
                            heights = heights.copyOf(cap)
                            radii = radii.copyOf(cap)
                            estimated = estimated.copyOf(cap)
                        }
                        heights[count] = objH.toFloat()
                        radii[count] = objR.toFloat()
                        estimated[count] = objEst
                        count++
                        vertOffsets[count] = vCount
                    }
                }
                reader.endArray()
                return buildSoA(
                    count = count,
                    vertOffsets = vertOffsets.copyOf(count + 1),
                    vx = vx.copyOf(vCount),
                    vy = vy.copyOf(vCount),
                    heights = heights.copyOf(count),
                    radii = radii.copyOf(count),
                    estimated = estimated.copyOf(count),
                )
            }
        }
    }

    constructor(objects: List<Obstacle>) : this(fromObstacles(objects))

    private constructor(other: Shadow) : this(
        shapeCount = other.shapeCount,
        vertOffsets = other.vertOffsets,
        vx = other.vx,
        vy = other.vy,
        h = other.h,
        maxH = other.maxH,
        radius = other.radius,
        radiusSq = other.radiusSq,
        x0 = other.x0,
        y0 = other.y0,
        reach = other.reach,
        minX = other.minX,
        maxX = other.maxX,
        minY = other.minY,
        maxY = other.maxY,
        estimated = other.estimated,
        gMinX = other.gMinX,
        gMaxX = other.gMaxX,
        gMinY = other.gMinY,
        gMaxY = other.gMaxY,
        maxRayHeight = other.maxRayHeight,
        maxReach = other.maxReach,
    )

    val count: Int
        get() = shapeCount

    private val useGrid: Boolean
    private val gridMinX: Double
    private val gridMaxX: Double
    private val gridMinY: Double
    private val gridMaxY: Double
    private val cellSize: Double
    private val invCellSize: Double
    private val cols: Int
    private val rows: Int
    private val cellOffsets: IntArray
    private val cellShapes: IntArray

    init {
        if (shapeCount > 32 && gMaxX > gMinX && gMaxY > gMinY) {
            val pad = 1.0
            gridMinX = gMinX - pad
            gridMaxX = gMaxX + pad
            gridMinY = gMinY - pad
            gridMaxY = gMaxY + pad
            val width = gridMaxX - gridMinX
            val height = gridMaxY - gridMinY
            var cs = 48.0
            while (ceil(width / cs) * ceil(height / cs) > 262144.0) {
                cs *= 1.5
            }
            cellSize = cs
            invCellSize = 1.0 / cs
            cols = ceil(width * invCellSize).toInt().coerceAtLeast(1)
            rows = ceil(height * invCellSize).toInt().coerceAtLeast(1)
            val totalCells = cols * rows
            val counts = IntArray(totalCells)
            val eps = 1e-3

            for (i in 0 until shapeCount) {
                val cx0 = ((minX[i] - eps - gridMinX) * invCellSize).toInt().coerceIn(0, cols - 1)
                val cx1 = ((maxX[i] + eps - gridMinX) * invCellSize).toInt().coerceIn(0, cols - 1)
                val cy0 = ((minY[i] - eps - gridMinY) * invCellSize).toInt().coerceIn(0, rows - 1)
                val cy1 = ((maxY[i] + eps - gridMinY) * invCellSize).toInt().coerceIn(0, rows - 1)
                for (cy in cy0..cy1) {
                    val rowBase = cy * cols
                    for (cx in cx0..cx1) {
                        counts[rowBase + cx]++
                    }
                }
            }

            val offsets = IntArray(totalCells + 1)
            var sum = 0
            for (c in 0 until totalCells) {
                offsets[c] = sum
                sum += counts[c]
            }
            offsets[totalCells] = sum

            val indices = IntArray(sum)
            val cursor = offsets.copyOf(totalCells)
            for (i in 0 until shapeCount) {
                val cx0 = ((minX[i] - eps - gridMinX) * invCellSize).toInt().coerceIn(0, cols - 1)
                val cx1 = ((maxX[i] + eps - gridMinX) * invCellSize).toInt().coerceIn(0, cols - 1)
                val cy0 = ((minY[i] - eps - gridMinY) * invCellSize).toInt().coerceIn(0, rows - 1)
                val cy1 = ((maxY[i] + eps - gridMinY) * invCellSize).toInt().coerceIn(0, rows - 1)
                for (cy in cy0..cy1) {
                    val rowBase = cy * cols
                    for (cx in cx0..cx1) {
                        val cell = rowBase + cx
                        indices[cursor[cell]++] = i
                    }
                }
            }

            cellOffsets = offsets
            cellShapes = indices
            useGrid = true
        } else {
            gridMinX = 0.0
            gridMaxX = 0.0
            gridMinY = 0.0
            gridMaxY = 0.0
            cellSize = 1.0
            invCellSize = 1.0
            cols = 0
            rows = 0
            cellOffsets = IntArray(0)
            cellShapes = IntArray(0)
            useGrid = false
        }
    }

    // Returns: 1 = confirmed cover, 2 = estimated cover, -1 = uncertain, 0 = exposed
    private fun testShape(
        i: Int,
        x: Double,
        y: Double,
        s: Sun,
        invSlope: Double,
        personHeightM: Double,
    ): Int {
        val dx = x0[i] - x
        val dy = y0[i] - y
        val along = dx * s.east + dy * s.north
        val across = dx * s.north - dy * s.east
        val rch = reach[i].toDouble()
        val effMaxH = (maxH[i].toDouble() - personHeightM).coerceAtLeast(0.0)
        if (
            abs(across) > rch ||
                along < -rch ||
                along - rch > effMaxH * invSlope
        )
            return 0
        val r = radius[i].toDouble()
        val oh = h[i].toDouble()
        if (r > 0.0) {
            if (oh <= personHeightM || abs(across) > r) return 0
            val half = sqrt(max(0.0, radiusSq[i].toDouble() - across * across))
            val crownBottom = oh * 0.4
            val zFar = (along + half) * s.slope + personHeightM
            val zNear = max(0.0, along - half) * s.slope + personHeightM
            return if (zFar >= crownBottom && zNear <= oh) 2 else 0
        }
        val start = vertOffsets[i]
        val end = vertOffsets[i + 1]
        var uncertain = false
        var est = false
        val east = s.east
        val north = s.north
        val slope = s.slope
        val isEst = estimated[i]
        for (k in start + 1 until end) {
            val ax = vx[k - 1].toDouble()
            val ay = vy[k - 1].toDouble()
            val ex = vx[k].toDouble() - ax
            val ey = vy[k].toDouble() - ay
            val det = east * ey - north * ex
            if (abs(det) < 1e-8) continue
            val ox = ax - x
            val oy = ay - y
            val invDet = 1.0 / det
            val t = (ox * ey - oy * ex) * invDet
            if (t < 0.0) continue
            val u = (ox * north - oy * east) * invDet
            if (u in 0.0..1.0) {
                if (oh <= 0.0) uncertain = true
                else if (t * slope + personHeightM <= oh) {
                    if (!isEst) return 1
                    est = true
                }
            }
        }
        return when {
            est -> 2
            uncertain -> -1
            else -> 0
        }
    }

    // Trace a ray towards the sun (or upwind in winter) using 2D DDA over the spatial grid.
    private fun cover(
        lon: Double,
        lat: Double,
        s: Sun,
        seen: IntArray?,
        stamp: Int,
        personHeightM: Double,
    ): Int {
        if (s.slope <= 0.05) return -1
        val x = (lon - 74.6) * 81600.0
        val y = (lat - 42.87) * 111100.0
        val invSlope = 1.0 / s.slope

        if (!useGrid || seen == null) {
            var uncertain = false
            var est = false
            for (i in 0 until shapeCount) {
                when (testShape(i, x, y, s, invSlope, personHeightM)) {
                    1 -> return 1
                    2 -> est = true
                    -1 -> uncertain = true
                }
            }
            return when {
                est -> 2
                uncertain -> -1
                else -> 0
            }
        }

        val effRayH = (maxRayHeight - personHeightM).coerceAtLeast(1.0)
        val rayMaxT = effRayH * invSlope + 2.0 * maxReach
        val dirX = s.east
        val dirY = s.north

        var tMin = 0.0
        var tMax = rayMaxT

        if (abs(dirX) < 1e-12) {
            if (x < gridMinX || x > gridMaxX) return 0
        } else {
            val invDx = 1.0 / dirX
            var tx1 = (gridMinX - x) * invDx
            var tx2 = (gridMaxX - x) * invDx
            if (tx1 > tx2) {
                val tmp = tx1
                tx1 = tx2
                tx2 = tmp
            }
            if (tx1 > tMin) tMin = tx1
            if (tx2 < tMax) tMax = tx2
            if (tMin > tMax) return 0
        }

        if (abs(dirY) < 1e-12) {
            if (y < gridMinY || y > gridMaxY) return 0
        } else {
            val invDy = 1.0 / dirY
            var ty1 = (gridMinY - y) * invDy
            var ty2 = (gridMaxY - y) * invDy
            if (ty1 > ty2) {
                val tmp = ty1
                ty1 = ty2
                ty2 = tmp
            }
            if (ty1 > tMin) tMin = ty1
            if (ty2 < tMax) tMax = ty2
            if (tMin > tMax) return 0
        }

        val startX = x + tMin * dirX
        val startY = y + tMin * dirY
        var cx = ((startX - gridMinX) * invCellSize).toInt().coerceIn(0, cols - 1)
        var cy = ((startY - gridMinY) * invCellSize).toInt().coerceIn(0, rows - 1)

        val stepX: Int
        val tDeltaX: Double
        var tMaxX: Double
        if (dirX > 1e-12) {
            stepX = 1
            tDeltaX = cellSize / dirX
            tMaxX = (gridMinX + (cx + 1) * cellSize - x) / dirX
        } else if (dirX < -1e-12) {
            stepX = -1
            tDeltaX = -cellSize / dirX
            tMaxX = (gridMinX + cx * cellSize - x) / dirX
        } else {
            stepX = 0
            tDeltaX = Double.POSITIVE_INFINITY
            tMaxX = Double.POSITIVE_INFINITY
        }

        val stepY: Int
        val tDeltaY: Double
        var tMaxY: Double
        if (dirY > 1e-12) {
            stepY = 1
            tDeltaY = cellSize / dirY
            tMaxY = (gridMinY + (cy + 1) * cellSize - y) / dirY
        } else if (dirY < -1e-12) {
            stepY = -1
            tDeltaY = -cellSize / dirY
            tMaxY = (gridMinY + cy * cellSize - y) / dirY
        } else {
            stepY = 0
            tDeltaY = Double.POSITIVE_INFINITY
            tMaxY = Double.POSITIVE_INFINITY
        }

        var uncertain = false
        var est = false
        val limitT = tMax + 1e-6

        while (true) {
            val cell = cy * cols + cx
            val startIdx = cellOffsets[cell]
            val endIdx = cellOffsets[cell + 1]
            for (k in startIdx until endIdx) {
                val idx = cellShapes[k]
                if (seen[idx] == stamp) continue
                seen[idx] = stamp
                when (testShape(idx, x, y, s, invSlope, personHeightM)) {
                    1 -> return 1
                    2 -> est = true
                    -1 -> uncertain = true
                }
            }
            if (tMaxX < tMaxY) {
                if (tMaxX > limitT) break
                cx += stepX
                if (cx < 0 || cx >= cols) break
                tMaxX += tDeltaX
            } else {
                if (tMaxY > limitT) break
                cy += stepY
                if (cy < 0 || cy >= rows) break
                tMaxY += tDeltaY
            }
        }

        return when {
            est -> 2
            uncertain -> -1
            else -> 0
        }
    }

    /** Zero-allocation point sample for on-demand edge evaluation in OfflineRouter. */
    internal fun sampleCover(
        lon: Double,
        lat: Double,
        s: Sun,
        personHeightM: Double = 0.0,
    ): Int {
        if (!useGrid) return cover(lon, lat, s, seen = null, stamp = 0, personHeightM = personHeightM)
        val state = seenPool.get()!!
        return cover(lon, lat, s, state.seen, state.nextStamp(), personHeightM)
    }

    internal fun scoreBruteForce(w: Walk, start: Long, personHeightM: Double = 0.0): Walk {
        val pts = w.points
        if (pts.size < 2) return w.copy(unknown = 1.0)
        val lengths = DoubleArray(pts.size - 1)
        var total = 0.0
        for (i in 0 until lengths.size) {
            val len = pts[i].distance(pts[i + 1])
            lengths[i] = len
            total += len
        }
        if (total <= 0.0) return w.copy(unknown = 1.0)
        var done = 0.0
        var shaded = 0.0
        var est = 0.0
        var unknown = 0.0
        for (i in lengths.indices) {
            val len = lengths[i]
            val a = pts[i]
            val b = pts[i + 1]
            val n = ceil(len / 8.0).toInt().coerceAtLeast(1)
            val weight = len / n
            val dLon = b.lon - a.lon
            val dLat = b.lat - a.lat
            for (j in 0 until n) {
                val f = (j + 0.5) / n
                val lon = a.lon + dLon * f
                val lat = a.lat + dLat * f
                val s = sunAt(lon, lat, start + ((done + len * f) / total * w.seconds).toLong())
                when (cover(lon, lat, s, seen = null, stamp = 0, personHeightM = personHeightM)) {
                    1 -> shaded += weight
                    2 -> est += weight
                    -1 -> unknown += weight
                }
            }
            done += len
        }
        return w.copy(
            shade = (shaded + est) / total,
            estimatedShade = est / total,
            unknown = unknown / total,
        )
    }

    fun score(
        w: Walk,
        start: Long,
        personHeightM: Double = 0.0,
        checkSidewalks: Boolean = false,
        fixedRay: Sun? = null,
        checkCancelled: () -> Unit = {},
    ): Walk {
        checkCancelled()
        val pts = w.points
        if (pts.size < 2) return w.copy(unknown = 1.0)
        val segCount = pts.size - 1
        val lengths = DoubleArray(segCount)
        var total = 0.0
        for (i in 0 until segCount) {
            val len = pts[i].distance(pts[i + 1])
            lengths[i] = len
            total += len
        }
        if (total <= 0.0) return w.copy(unknown = 1.0)
        val state = if (useGrid) seenPool.get() else null
        val seen = state?.seen
        val invTotal = 1.0 / total

        var done = 0.0
        var cShaded = 0.0
        var cEst = 0.0
        var cUnk = 0.0

        var lShaded = 0.0
        var lEst = 0.0
        var lUnk = 0.0

        var rShaded = 0.0
        var rEst = 0.0
        var rUnk = 0.0

        for (i in 0 until segCount) {
            val len = lengths[i]
            val a = pts[i]
            val b = pts[i + 1]
            val n = ceil(len / 8.0).toInt().coerceAtLeast(1)
            val weight = len / n
            val invN = 1.0 / n
            val dLon = b.lon - a.lon
            val dLat = b.lat - a.lat

            var leftOffLon = 0.0
            var leftOffLat = 0.0
            if (checkSidewalks && len > 0.5) {
                val dxM = dLon * 81600.0
                val dyM = dLat * 111100.0
                val invL = 1.0 / len
                val nxM = -dyM * invL * SIDEWALK_OFFSET_M
                val nyM = dxM * invL * SIDEWALK_OFFSET_M
                leftOffLon = nxM / 81600.0
                leftOffLat = nyM / 111100.0
            }

            for (j in 0 until n) {
                if ((j and 15) == 0) checkCancelled()
                val f = (j + 0.5) * invN
                val lon = a.lon + dLon * f
                val lat = a.lat + dLat * f
                val s =
                    fixedRay
                        ?: sunAt(
                            lon,
                            lat,
                            start + ((done + len * f) * invTotal * w.seconds).toLong(),
                        )

                when (cover(lon, lat, s, seen, state?.nextStamp() ?: 0, personHeightM)) {
                    1 -> cShaded += weight
                    2 -> cEst += weight
                    -1 -> cUnk += weight
                }

                if (checkSidewalks) {
                    when (
                        cover(
                            lon + leftOffLon,
                            lat + leftOffLat,
                            s,
                            seen,
                            state?.nextStamp() ?: 0,
                            personHeightM,
                        )
                    ) {
                        1 -> lShaded += weight
                        2 -> lEst += weight
                        -1 -> lUnk += weight
                    }
                    when (
                        cover(
                            lon - leftOffLon,
                            lat - leftOffLat,
                            s,
                            seen,
                            state?.nextStamp() ?: 0,
                            personHeightM,
                        )
                    ) {
                        1 -> rShaded += weight
                        2 -> rEst += weight
                        -1 -> rUnk += weight
                    }
                }
            }
            done += len
        }

        val cTotal = (cShaded + cEst) * invTotal
        if (!checkSidewalks) {
            return w.copy(
                shade = cTotal,
                estimatedShade = cEst * invTotal,
                unknown = cUnk * invTotal,
                preferredSide = 0,
                sideAdvantage = 0.0,
            )
        }

        val lTotal = (lShaded + lEst) * invTotal
        val rTotal = (rShaded + rEst) * invTotal

        return when {
            lTotal >= rTotal && lTotal >= cTotal -> {
                val adv = (lTotal - rTotal).coerceAtLeast(0.0)
                w.copy(
                    shade = lTotal,
                    estimatedShade = lEst * invTotal,
                    unknown = lUnk * invTotal,
                    preferredSide = if (adv >= 0.03) -1 else 0,
                    sideAdvantage = adv,
                )
            }
            rTotal > lTotal && rTotal >= cTotal -> {
                val adv = (rTotal - lTotal).coerceAtLeast(0.0)
                w.copy(
                    shade = rTotal,
                    estimatedShade = rEst * invTotal,
                    unknown = rUnk * invTotal,
                    preferredSide = if (adv >= 0.03) 1 else 0,
                    sideAdvantage = adv,
                )
            }
            else -> {
                w.copy(
                    shade = cTotal,
                    estimatedShade = cEst * invTotal,
                    unknown = cUnk * invTotal,
                    preferredSide = 0,
                    sideAdvantage = 0.0,
                )
            }
        }
    }

    /**
     * Projects live ground cast-shadow polygons for buildings visible in the map viewport.
     * Uses the uniform spatial grid for <2 ms extraction even across 120k+ Bishkek buildings.
     */
    fun projectVisibleShadows(
        minLon: Double,
        maxLon: Double,
        minLat: Double,
        maxLat: Double,
        epoch: Long,
        personHeightM: Double = 0.0,
        maxPolygons: Int = 420,
    ): List<List<Point>> {
        if (!useGrid || shapeCount == 0) return emptyList()
        val midLon = (minLon + maxLon) * 0.5
        val midLat = (minLat + maxLat) * 0.5
        val s = sunAt(midLon, midLat, epoch)
        if (s.slope <= 0.08) return emptyList()

        val invSlope = 1.0 / s.slope
        val qMinX = (minLon - 74.6) * 81600.0 - 45.0
        val qMaxX = (maxLon - 74.6) * 81600.0 + 45.0
        val qMinY = (minLat - 42.87) * 111100.0 - 45.0
        val qMaxY = (maxLat - 42.87) * 111100.0 + 45.0

        val cx0 = ((qMinX - gridMinX) * invCellSize).toInt().coerceIn(0, cols - 1)
        val cx1 = ((qMaxX - gridMinX) * invCellSize).toInt().coerceIn(0, cols - 1)
        val cy0 = ((qMinY - gridMinY) * invCellSize).toInt().coerceIn(0, rows - 1)
        val cy1 = ((qMaxY - gridMinY) * invCellSize).toInt().coerceIn(0, rows - 1)

        val state = seenPool.get()!!
        val seen = state.seen
        val stamp = state.nextStamp()

        val out = ArrayList<List<Point>>(minOf(maxPolygons, 128))
        val castDirX = -s.east
        val castDirY = -s.north

        loop@ for (cy in cy0..cy1) {
            val rowBase = cy * cols
            for (cx in cx0..cx1) {
                val cell = rowBase + cx
                val startIdx = cellOffsets[cell]
                val endIdx = cellOffsets[cell + 1]
                for (k in startIdx until endIdx) {
                    val idx = cellShapes[k]
                    if (seen[idx] == stamp) continue
                    seen[idx] = stamp
                    if (radius[idx] > 0f) continue // Skip point trees for crisp architectural building shadows
                    val oh = h[idx].toDouble()
                    val effH = oh - personHeightM
                    if (effH <= 1.2) continue
                    if (maxX[idx] < qMinX || minX[idx] > qMaxX || maxY[idx] < qMinY || minY[idx] > qMaxY) {
                        continue
                    }

                    val vStart = vertOffsets[idx]
                    val vEnd = vertOffsets[idx + 1]
                    val vCount = vEnd - vStart
                    if (vCount < 4 || vCount > 40) continue

                    val castLen = (effH * invSlope).coerceAtMost(75.0)
                    val dx = castDirX * castLen
                    val dy = castDirY * castLen

                    // Compute 2D convex hull of (footprint U shifted footprint) for a clean single shadow polygon
                    val nBase = vCount - 1 // omit closing duplicate
                    val ptsX = DoubleArray(nBase * 2)
                    val ptsY = DoubleArray(nBase * 2)
                    for (vi in 0 until nBase) {
                        val px = vx[vStart + vi].toDouble()
                        val py = vy[vStart + vi].toDouble()
                        ptsX[vi] = px
                        ptsY[vi] = py
                        ptsX[nBase + vi] = px + dx
                        ptsY[nBase + vi] = py + dy
                    }
                    val hull = convexHullToPoints(ptsX, ptsY)
                    if (hull.size >= 4) {
                        out.add(hull)
                        if (out.size >= maxPolygons) break@loop
                    }
                }
            }
        }
        return out
    }
}

private fun convexHullToPoints(xs: DoubleArray, ys: DoubleArray): List<Point> {
    val n = xs.size
    if (n < 3) return emptyList()
    val order = Array(n) { it }
    order.sortWith { a, b ->
        val cx = xs[a].compareTo(xs[b])
        if (cx != 0) cx else ys[a].compareTo(ys[b])
    }
    val hull = IntArray(n * 2)
    var k = 0
    fun cross(o: Int, a: Int, b: Int): Double =
        (xs[a] - xs[o]) * (ys[b] - ys[o]) - (ys[a] - ys[o]) * (xs[b] - xs[o])

    for (i in 0 until n) {
        val idx = order[i]
        while (k >= 2 && cross(hull[k - 2], hull[k - 1], idx) <= 0.0) k--
        hull[k++] = idx
    }
    val t = k + 1
    for (i in n - 2 downTo 0) {
        val idx = order[i]
        while (k >= t && cross(hull[k - 2], hull[k - 1], idx) <= 0.0) k--
        hull[k++] = idx
    }
    if (k < 4) return emptyList()
    val res = ArrayList<Point>(k)
    for (i in 0 until k) {
        val idx = hull[i]
        res.add(Point(74.6 + xs[idx] / 81600.0, 42.87 + ys[idx] / 111100.0))
    }
    return res
}

fun comfortable(walks: List<Walk>, extra: Int, minShadePercent: Int = 0): Walk? {
    val fast = walks.minByOrNull { it.seconds } ?: return null
    if (fast.unknown >= 0.999999) return null
    val eligible =
        walks.filter {
            it.unknown < 0.999999 &&
                it.seconds <= fast.seconds * (1 + extra / 100.0) &&
                it.shade > fast.shade + 0.001
        }
    if (eligible.isEmpty()) return null
    if (minShadePercent <= 0 || minShadePercent >= 90) {
        return eligible.maxWithOrNull(compareBy<Walk> { it.shade }.thenByDescending { it.seconds })
    }
    val target = minShadePercent / 100.0 - 0.005
    val meetingTarget = eligible.filter { it.shade >= target }
    return if (meetingTarget.isNotEmpty()) {
        meetingTarget.minWithOrNull(compareBy<Walk> { it.seconds }.thenByDescending { it.shade })
    } else {
        eligible.maxWithOrNull(compareBy<Walk> { it.shade }.thenByDescending { it.seconds })
    }
}

internal fun parseObstaclesStream(stream: InputStream): List<Obstacle> {
    JsonReader(InputStreamReader(stream.buffered(), Charsets.UTF_8)).use { reader ->
        val out = ArrayList<Obstacle>(256)
        reader.beginArray()
        while (reader.hasNext()) {
            val pts = ArrayList<List<Double>>(8)
            var h = 0.0
            var r = 0.0
            var est = false
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "points" -> {
                        if (reader.peek() == com.google.gson.stream.JsonToken.NULL) {
                            reader.nextNull()
                        } else {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                reader.beginArray()
                                val coords = ArrayList<Double>(2)
                                while (reader.hasNext()) coords.add(reader.nextDouble())
                                reader.endArray()
                                if (coords.size >= 2) pts.add(coords)
                            }
                            reader.endArray()
                        }
                    }
                    "height" -> h = reader.nextDouble()
                    "radius" -> r = reader.nextDouble()
                    "estimated" -> est = reader.nextBoolean()
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (pts.isNotEmpty()) out.add(Obstacle(pts, h, r, est))
        }
        reader.endArray()
        return out
    }
}

fun decode(encoded: String): List<Point> {
    if (encoded.isEmpty()) return emptyList()
    val len = encoded.length
    var index = 0
    var lat = 0
    var lon = 0
    val out = ArrayList<Point>((len / 4).coerceAtLeast(16))
    while (index < len) {
        var result = 0
        var shift = 0
        var b: Int
        do {
            if (index >= len) return out
            b = encoded[index++].code - 63
            result = result or ((b and 31) shl shift)
            shift += 5
        } while (b >= 32)
        lat += if ((result and 1) == 1) (result shr 1).inv() else (result shr 1)

        result = 0
        shift = 0
        do {
            if (index >= len) return out
            b = encoded[index++].code - 63
            result = result or ((b and 31) shl shift)
            shift += 5
        } while (b >= 32)
        lon += if ((result and 1) == 1) (result shr 1).inv() else (result shr 1)

        out.add(Point(lon / 1e6, lat / 1e6))
    }
    return out
}
