package kg.comfort.path

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

interface OfflineRouteEngine {
    fun plan(
        a: Point,
        b: Point,
        epoch: Long,
        shadow: Shadow,
        checkCancelled: () -> Unit = {},
        personHeightM: Double = DEFAULT_PERSON_HEIGHT_M,
        seasonMode: SeasonMode = SeasonMode.SUMMER,
        windFromDeg: Double = 315.0,
        windSpeedMs: Double = 4.0,
        quietMode: Boolean = false,
    ): List<Walk>

    fun planLoop(
        start: Point,
        targetKm: Double,
        epoch: Long,
        shadow: Shadow,
        activityType: ActivityType = ActivityType.RUN,
        checkCancelled: () -> Unit = {},
        personHeightM: Double = DEFAULT_PERSON_HEIGHT_M,
        seasonMode: SeasonMode = SeasonMode.SUMMER,
        windFromDeg: Double = 315.0,
        windSpeedMs: Double = 4.0,
    ): List<Walk> = emptyList()
}

/**
 * Fast offline pedestrian router on a compressed OSM CSR graph (`graph.bin` CPG1/CPG2).
 * Runs A* (fast route) plus comfort-aware A* across a ladder of exposure penalties using a lazy
 * per-edge cache backed by [Shadow.sampleCover] (sun shade in summer, upwind wind-shelter + winter
 * stairs/arterial avoidance in winter).
 */
class OfflineRouter
private constructor(
    private val nodeCount: Int,
    private val edgeCount: Int,
    private val nodeLon: FloatArray,
    private val nodeLat: FloatArray,
    private val edgeOffsets: IntArray,
    private val edgeTo: IntArray,
    private val edgeLen: FloatArray,
    private val edgeSec: FloatArray,
    private val edgeFlags: ByteArray,
    private val edgeGeomStart: IntArray,
    private val geomLon: FloatArray,
    private val geomLat: FloatArray,
) : OfflineRouteEngine {
    companion object {
        private const val MAGIC_0 = 'C'.code.toByte()
        private const val MAGIC_1 = 'P'.code.toByte()
        private const val MAGIC_2 = 'G'.code.toByte()
        private const val MAGIC_3_V1 = '1'.code.toByte()
        private const val MAGIC_3_V2 = '2'.code.toByte()

        internal const val EDGE_FLAG_STEPS = 1
        internal const val EDGE_FLAG_ARTERIAL = 2
        internal const val EDGE_FLAG_FOOTWAY = 4

        private const val SIDEWALK_OFFSET_M = 5.5
        private const val MAX_SPEED_MPS = 1.38
        private const val WALK_CONNECTOR_MPS = 1.30
        private const val MAX_SNAP_DISTANCE_M = 600.0
        private const val NODE_GRID_CELL_M = 160.0
        private val SHADE_ALPHAS = doubleArrayOf(0.4, 1.0, 2.2, 4.5, 9.0)

        fun fromBinary(stream: InputStream): OfflineRouter {
            DataInputStream(BufferedInputStream(stream, 65536)).use { dis ->
                val header = ByteArray(16)
                dis.readFully(header)
                val version =
                    when {
                        header[0] == MAGIC_0 &&
                            header[1] == MAGIC_1 &&
                            header[2] == MAGIC_2 &&
                            header[3] == MAGIC_3_V2 -> 2
                        header[0] == MAGIC_0 &&
                            header[1] == MAGIC_1 &&
                            header[2] == MAGIC_2 &&
                            header[3] == MAGIC_3_V1 -> 1
                        else -> throw IllegalArgumentException("Invalid graph.bin magic")
                    }
                val hb = ByteBuffer.wrap(header, 4, 12).order(ByteOrder.LITTLE_ENDIAN)
                val n = hb.int
                val e = hb.int
                val g = hb.int
                require(n > 0 && e >= 0 && g >= 0) { "Corrupted graph.bin header" }

                fun readIntArray(size: Int): IntArray {
                    val raw = ByteArray(size * 4)
                    dis.readFully(raw)
                    val out = IntArray(size)
                    ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(out)
                    return out
                }

                fun readFloatArray(size: Int): FloatArray {
                    val raw = ByteArray(size * 4)
                    dis.readFully(raw)
                    val out = FloatArray(size)
                    ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
                    return out
                }

                val nodeLon = readFloatArray(n)
                val nodeLat = readFloatArray(n)
                val edgeOffsets = readIntArray(n + 1)
                val edgeTo = readIntArray(e)
                val edgeLen = readFloatArray(e)
                val edgeSec = readFloatArray(e)
                val edgeGeomStart = readIntArray(e + 1)
                val geomLon = readFloatArray(g)
                val geomLat = readFloatArray(g)
                val edgeFlags = ByteArray(e)
                if (version >= 2) {
                    dis.readFully(edgeFlags)
                }

                return OfflineRouter(
                    nodeCount = n,
                    edgeCount = e,
                    nodeLon = nodeLon,
                    nodeLat = nodeLat,
                    edgeOffsets = edgeOffsets,
                    edgeTo = edgeTo,
                    edgeLen = edgeLen,
                    edgeSec = edgeSec,
                    edgeFlags = edgeFlags,
                    edgeGeomStart = edgeGeomStart,
                    geomLon = geomLon,
                    geomLat = geomLat,
                )
            }
        }
    }

    val nodes: Int
        get() = nodeCount

    val edges: Int
        get() = edgeCount

    // Spatial grid for O(1) nearest-node snap
    private val gridMinX: Double
    private val gridMinY: Double
    private val invCell: Double
    private val cols: Int
    private val rows: Int
    private val cellOffsets: IntArray
    private val cellNodes: IntArray

    init {
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (i in 0 until nodeCount) {
            val x = (nodeLon[i] - 74.6) * 81600.0
            val y = (nodeLat[i] - 42.87) * 111100.0
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        gridMinX = minX - 1.0
        gridMinY = minY - 1.0
        invCell = 1.0 / NODE_GRID_CELL_M
        cols = ceil((maxX - gridMinX + 1.0) * invCell).toInt().coerceAtLeast(1)
        rows = ceil((maxY - gridMinY + 1.0) * invCell).toInt().coerceAtLeast(1)
        val total = cols * rows
        val counts = IntArray(total)
        for (i in 0 until nodeCount) {
            val cx = (((nodeLon[i] - 74.6) * 81600.0 - gridMinX) * invCell).toInt().coerceIn(0, cols - 1)
            val cy = (((nodeLat[i] - 42.87) * 111100.0 - gridMinY) * invCell).toInt().coerceIn(0, rows - 1)
            counts[cy * cols + cx]++
        }
        val offsets = IntArray(total + 1)
        var sum = 0
        for (c in 0 until total) {
            offsets[c] = sum
            sum += counts[c]
        }
        offsets[total] = sum
        val indices = IntArray(sum)
        val cursor = offsets.copyOf(total)
        for (i in 0 until nodeCount) {
            val cx = (((nodeLon[i] - 74.6) * 81600.0 - gridMinX) * invCell).toInt().coerceIn(0, cols - 1)
            val cy = (((nodeLat[i] - 42.87) * 111100.0 - gridMinY) * invCell).toInt().coerceIn(0, rows - 1)
            val cell = cy * cols + cx
            indices[cursor[cell]++] = i
        }
        cellOffsets = offsets
        cellNodes = indices
    }

    private class SearchWorkspace(n: Int, e: Int) {
        val gScore = DoubleArray(n)
        val realSec = DoubleArray(n)
        val parentNode = IntArray(n)
        val parentEdge = IntArray(n)
        val openStamp = IntArray(n)
        val closedStamp = IntArray(n)
        var runStamp = 0

        var heapNode = IntArray(2048)
        var heapF = DoubleArray(2048)
        var heapSize = 0

        val edgeExposure = FloatArray(e)
        val edgeExposureStamp = IntArray(e)
        var exposureStamp = 0
        var lastShadowRef: Shadow? = null
        var lastCacheKey = Long.MIN_VALUE

        fun beginRun(): Int {
            heapSize = 0
            var next = runStamp + 1
            if (next == Int.MAX_VALUE) {
                openStamp.fill(0)
                closedStamp.fill(0)
                next = 1
            }
            runStamp = next
            return next
        }

        fun prepareExposureCache(shadow: Shadow, cacheKey: Long) {
            if (lastShadowRef === shadow && lastCacheKey == cacheKey && exposureStamp > 0) return
            lastShadowRef = shadow
            lastCacheKey = cacheKey
            var next = exposureStamp + 1
            if (next == Int.MAX_VALUE) {
                edgeExposureStamp.fill(0)
                next = 1
            }
            exposureStamp = next
        }

        fun push(node: Int, f: Double) {
            var idx = heapSize
            if (idx == heapNode.size) {
                val nextCap = heapNode.size * 2
                heapNode = heapNode.copyOf(nextCap)
                heapF = heapF.copyOf(nextCap)
            }
            heapSize = idx + 1
            while (idx > 0) {
                val parent = (idx - 1) ushr 1
                if (heapF[parent] <= f) break
                heapNode[idx] = heapNode[parent]
                heapF[idx] = heapF[parent]
                idx = parent
            }
            heapNode[idx] = node
            heapF[idx] = f
        }

        fun pop(): Int {
            val top = heapNode[0]
            val last = --heapSize
            if (last > 0) {
                val moveNode = heapNode[last]
                val moveF = heapF[last]
                var idx = 0
                val half = last ushr 1
                while (idx < half) {
                    var child = (idx shl 1) + 1
                    val right = child + 1
                    if (right < last && heapF[right] < heapF[child]) child = right
                    if (moveF <= heapF[child]) break
                    heapNode[idx] = heapNode[child]
                    heapF[idx] = heapF[child]
                    idx = child
                }
                heapNode[idx] = moveNode
                heapF[idx] = moveF
            }
            return top
        }
    }

    private val workspaces =
        object : ThreadLocal<SearchWorkspace>() {
            override fun initialValue(): SearchWorkspace = SearchWorkspace(nodeCount, edgeCount)
        }

    private fun nearestNode(lon: Double, lat: Double): Int {
        val x = (lon - 74.6) * 81600.0
        val y = (lat - 42.87) * 111100.0
        val cx0 = ((x - gridMinX) * invCell).toInt().coerceIn(0, cols - 1)
        val cy0 = ((y - gridMinY) * invCell).toInt().coerceIn(0, rows - 1)

        var bestNode = -1
        var bestDistSq = MAX_SNAP_DISTANCE_M * MAX_SNAP_DISTANCE_M
        val maxRing = ceil(MAX_SNAP_DISTANCE_M * invCell).toInt() + 1

        for (r in 0..maxRing) {
            if (bestNode >= 0 && r > 0) {
                val minPossible = (r - 1) * NODE_GRID_CELL_M
                if (minPossible * minPossible > bestDistSq) break
            }
            val minCx = (cx0 - r).coerceAtLeast(0)
            val maxCx = (cx0 + r).coerceAtMost(cols - 1)
            val minCy = (cy0 - r).coerceAtLeast(0)
            val maxCy = (cy0 + r).coerceAtMost(rows - 1)

            for (cy in minCy..maxCy) {
                val rowBase = cy * cols
                for (cx in minCx..maxCx) {
                    if (r > 0 && cx > minCx && cx < maxCx && cy > minCy && cy < maxCy) continue
                    val cell = rowBase + cx
                    val start = cellOffsets[cell]
                    val end = cellOffsets[cell + 1]
                    for (k in start until end) {
                        val nid = cellNodes[k]
                        val dx = (nodeLon[nid] - lon) * 81600.0
                        val dy = (nodeLat[nid] - lat) * 111100.0
                        val dSq = dx * dx + dy * dy
                        if (dSq < bestDistSq) {
                            bestDistSq = dSq
                            bestNode = nid
                        }
                    }
                }
            }
        }
        return bestNode
    }

    private fun sampleExposureCode(code: Int): Double =
        when (code) {
            1 -> 0.0
            2 -> 0.12
            -1 -> 0.50
            else -> 1.0
        }

    private fun sampleBestSidewalk(
        lon: Double,
        lat: Double,
        offLon: Double,
        offLat: Double,
        checkSidewalks: Boolean,
        ray: Sun,
        shadow: Shadow,
        personHeightM: Double,
    ): Double {
        if (!checkSidewalks) {
            return sampleExposureCode(shadow.sampleCover(lon, lat, ray, personHeightM))
        }
        val left = sampleExposureCode(shadow.sampleCover(lon + offLon, lat + offLat, ray, personHeightM))
        val right = sampleExposureCode(shadow.sampleCover(lon - offLon, lat - offLat, ray, personHeightM))
        return min(left, right)
    }

    private fun edgeExposureFraction(
        edgeIdx: Int,
        fromNode: Int,
        ray: Sun,
        shadow: Shadow,
        personHeightM: Double,
        seasonMode: SeasonMode,
        windFactor: Double,
        cycling: Boolean,
        quietMode: Boolean,
        ws: SearchWorkspace,
    ): Double {
        if (ws.edgeExposureStamp[edgeIdx] == ws.exposureStamp) {
            return ws.edgeExposure[edgeIdx].toDouble()
        }
        val toNode = edgeTo[edgeIdx]
        val flags = edgeFlags[edgeIdx].toInt() and 0xFF
        val checkSidewalks = (flags and EDGE_FLAG_FOOTWAY) == 0

        val uLon = nodeLon[fromNode].toDouble()
        val uLat = nodeLat[fromNode].toDouble()
        val vLon = nodeLon[toNode].toDouble()
        val vLat = nodeLat[toNode].toDouble()

        var offLon = 0.0
        var offLat = 0.0
        if (checkSidewalks) {
            val dxM = (vLon - uLon) * 81600.0
            val dyM = (vLat - uLat) * 111100.0
            val dist = hypot(dxM, dyM)
            if (dist > 0.5) {
                val invD = SIDEWALK_OFFSET_M / dist
                offLon = (-dyM * invD) / 81600.0
                offLat = (dxM * invD) / 111100.0
            }
        }

        val gStart = edgeGeomStart[edgeIdx]
        val gEnd = edgeGeomStart[edgeIdx + 1]
        val midCount = gEnd - gStart

        val baseExposure: Double
        if (midCount == 0) {
            if (edgeLen[edgeIdx] <= 42f) {
                baseExposure =
                    sampleBestSidewalk(
                        (uLon + vLon) * 0.5,
                        (uLat + vLat) * 0.5,
                        offLon,
                        offLat,
                        checkSidewalks,
                        ray,
                        shadow,
                        personHeightM,
                    )
            } else {
                val s1 =
                    sampleBestSidewalk(
                        uLon + (vLon - uLon) * 0.33,
                        uLat + (vLat - uLat) * 0.33,
                        offLon,
                        offLat,
                        checkSidewalks,
                        ray,
                        shadow,
                        personHeightM,
                    )
                val s2 =
                    sampleBestSidewalk(
                        uLon + (vLon - uLon) * 0.67,
                        uLat + (vLat - uLat) * 0.67,
                        offLon,
                        offLat,
                        checkSidewalks,
                        ray,
                        shadow,
                        personHeightM,
                    )
                baseExposure = (s1 + s2) * 0.5
            }
        } else {
            val midIdx = gStart + (midCount ushr 1)
            if (edgeLen[edgeIdx] <= 44f) {
                baseExposure =
                    sampleBestSidewalk(
                        geomLon[midIdx].toDouble(),
                        geomLat[midIdx].toDouble(),
                        offLon,
                        offLat,
                        checkSidewalks,
                        ray,
                        shadow,
                        personHeightM,
                    )
            } else {
                val q1 = gStart + (midCount / 3)
                val q2 = gStart + ((midCount * 2) / 3).coerceAtMost(midCount - 1)
                val s1 =
                    sampleBestSidewalk(
                        geomLon[q1].toDouble(),
                        geomLat[q1].toDouble(),
                        offLon,
                        offLat,
                        checkSidewalks,
                        ray,
                        shadow,
                        personHeightM,
                    )
                val s2 =
                    sampleBestSidewalk(
                        geomLon[q2].toDouble(),
                        geomLat[q2].toDouble(),
                        offLon,
                        offLat,
                        checkSidewalks,
                        ray,
                        shadow,
                        personHeightM,
                    )
                baseExposure = (s1 + s2) * 0.5
            }
        }

        val baseWithSeason =
            if (seasonMode == SeasonMode.WINTER) {
                var winterCost = baseExposure * windFactor
                if ((flags and EDGE_FLAG_STEPS) != 0) winterCost += if (cycling) 4.5 else 0.45
                if ((flags and EDGE_FLAG_ARTERIAL) != 0) winterCost += 0.22 * windFactor
                winterCost
            } else {
                if (cycling && (flags and EDGE_FLAG_STEPS) != 0) baseExposure + 4.5
                else baseExposure
            }

        val exposure =
            if (quietMode) {
                var q = baseWithSeason
                if ((flags and EDGE_FLAG_ARTERIAL) != 0) q += 0.55
                if ((flags and EDGE_FLAG_FOOTWAY) != 0) q = (q - 0.14).coerceAtLeast(0.0)
                q
            } else {
                baseWithSeason
            }

        ws.edgeExposure[edgeIdx] = exposure.toFloat()
        ws.edgeExposureStamp[edgeIdx] = ws.exposureStamp
        return exposure
    }

    private class RawPath(
        val edges: IntArray,
        val seconds: Double,
        val meters: Double,
    )

    private fun runAStar(
        start: Int,
        goal: Int,
        alpha: Double,
        ray: Sun,
        shadow: Shadow,
        personHeightM: Double,
        seasonMode: SeasonMode,
        windFactor: Double,
        cycling: Boolean,
        quietMode: Boolean,
        maxRealSec: Double,
        ws: SearchWorkspace,
        checkCancelled: () -> Unit,
    ): RawPath? {
        val stamp = ws.beginRun()
        val goalLon = nodeLon[goal].toDouble()
        val goalLat = nodeLat[goal].toDouble()
        val invMaxSpeed = 1.0 / MAX_SPEED_MPS

        fun heuristic(nid: Int): Double {
            val dx = (nodeLon[nid] - goalLon) * 81600.0
            val dy = (nodeLat[nid] - goalLat) * 111100.0
            return hypot(dx, dy) * invMaxSpeed
        }

        ws.openStamp[start] = stamp
        ws.gScore[start] = 0.0
        ws.realSec[start] = 0.0
        ws.parentNode[start] = -1
        ws.parentEdge[start] = -1
        ws.push(start, heuristic(start))

        var expansions = 0
        while (ws.heapSize > 0) {
            if ((++expansions and 255) == 0) checkCancelled()
            val u = ws.pop()
            if (ws.closedStamp[u] == stamp) continue
            ws.closedStamp[u] = stamp

            if (u == goal) {
                var count = 0
                var cur = goal
                while (cur != start) {
                    count++
                    cur = ws.parentNode[cur]
                }
                val pathEdges = IntArray(count)
                var totalSec = 0.0
                var totalM = 0.0
                cur = goal
                for (i in count - 1 downTo 0) {
                    val eIdx = ws.parentEdge[cur]
                    pathEdges[i] = eIdx
                    totalSec += edgeSec[eIdx].toDouble()
                    totalM += edgeLen[eIdx].toDouble()
                    cur = ws.parentNode[cur]
                }
                return RawPath(pathEdges, totalSec, totalM)
            }

            val curG = ws.gScore[u]
            val curReal = ws.realSec[u]
            val eStart = edgeOffsets[u]
            val eEnd = edgeOffsets[u + 1]

            for (e in eStart until eEnd) {
                val v = edgeTo[e]
                if (ws.closedStamp[v] == stamp) continue
                val sec = edgeSec[e].toDouble()
                val nextReal = curReal + sec
                val hVal = heuristic(v)
                if (maxRealSec > 0.0 && nextReal + hVal > maxRealSec) continue

                val stepCost =
                    if (alpha == 0.0) {
                        if (cycling && ((edgeFlags[e].toInt() and EDGE_FLAG_STEPS) != 0)) sec * 5.0
                        else sec
                    } else {
                        sec *
                            (1.0 +
                                alpha *
                                    edgeExposureFraction(
                                        e,
                                        u,
                                        ray,
                                        shadow,
                                        personHeightM,
                                        seasonMode,
                                        windFactor,
                                        cycling,
                                        quietMode,
                                        ws,
                                    ))
                    }
                val candG = curG + stepCost
                if (ws.openStamp[v] != stamp || candG < ws.gScore[v]) {
                    ws.openStamp[v] = stamp
                    ws.gScore[v] = candG
                    ws.realSec[v] = nextReal
                    ws.parentNode[v] = u
                    ws.parentEdge[v] = e
                    ws.push(v, candG + hVal)
                }
            }
        }
        return null
    }

    private fun materializeWalk(
        a: Point,
        b: Point,
        startNode: Int,
        goalNode: Int,
        raw: RawPath,
    ): Walk {
        val pts = ArrayList<Point>(raw.edges.size * 2 + 4)
        var extraM = 0.0

        val startPt = Point(nodeLon[startNode].toDouble(), nodeLat[startNode].toDouble())
        val snapStartM = a.distance(startPt)
        if (snapStartM > 3.0) {
            pts.add(a)
            extraM += snapStartM
        }
        pts.add(startPt)

        for (e in raw.edges) {
            val gStart = edgeGeomStart[e]
            val gEnd = edgeGeomStart[e + 1]
            for (g in gStart until gEnd) {
                pts.add(Point(geomLon[g].toDouble(), geomLat[g].toDouble()))
            }
            val to = edgeTo[e]
            pts.add(Point(nodeLon[to].toDouble(), nodeLat[to].toDouble()))
        }

        val goalPt = Point(nodeLon[goalNode].toDouble(), nodeLat[goalNode].toDouble())
        val snapEndM = goalPt.distance(b)
        if (snapEndM > 3.0) {
            pts.add(b)
            extraM += snapEndM
        }

        val totalM = raw.meters + extraM
        val totalSec = (raw.seconds + extraM / WALK_CONNECTOR_MPS).coerceAtLeast(1.0)
        return Walk(points = pts, seconds = totalSec, km = totalM / 1000.0)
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
    ): List<Walk> {
        checkCancelled()
        val directM = a.distance(b)
        if (directM < 15.0) {
            return listOf(Walk(listOf(a, b), (directM / WALK_CONNECTOR_MPS).coerceAtLeast(1.0), directM / 1000.0))
        }

        val startNode = nearestNode(a.lon, a.lat)
        val goalNode = nearestNode(b.lon, b.lat)
        if (startNode < 0 || goalNode < 0) return emptyList()
        if (startNode == goalNode) {
            return listOf(Walk(listOf(a, b), (directM / WALK_CONNECTOR_MPS).coerceAtLeast(1.0), directM / 1000.0))
        }

        val ws = workspaces.get()!!
        val midLon = (a.lon + b.lon) * 0.5
        val midLat = (a.lat + b.lat) * 0.5
        val ray =
            if (seasonMode == SeasonMode.WINTER) windRay(windFromDeg)
            else sunAt(midLon, midLat, epoch)
        val windFactor = (windSpeedMs / 5.0).coerceIn(0.65, 1.75)

        val fastRaw =
            runAStar(
                startNode,
                goalNode,
                0.0,
                ray,
                shadow,
                personHeightM,
                seasonMode,
                windFactor,
                false,
                false,
                0.0,
                ws,
                checkCancelled,
            ) ?: return emptyList()

        val uniquePaths = ArrayList<RawPath>(6)
        val seenHashes = HashSet<Int>(8)

        fun addIfUnique(path: RawPath) {
            val hash = path.edges.contentHashCode()
            if (seenHashes.add(hash)) {
                uniquePaths.add(path)
            } else {
                val dup = uniquePaths.any { it.edges.contentEquals(path.edges) }
                if (!dup) uniquePaths.add(path)
            }
        }

        addIfUnique(fastRaw)

        val shouldExploreComfort =
            quietMode || seasonMode == SeasonMode.WINTER || ray.slope > 0.05
        if (shouldExploreComfort) {
            val heightBucket = (personHeightM * 20.0).roundToLong() and 0xFFL
            val timeOrWindBucket =
                if (seasonMode == SeasonMode.WINTER) {
                    val degB = ((((windFromDeg % 360.0) + 360.0) % 360.0) / 10.0).roundToLong() and 0x3FL
                    val spdB = (windFactor * 10.0).roundToLong() and 0x3FL
                    (degB shl 6) or spdB
                } else {
                    (epoch / 300L) and 0xFFFFFFFFFFFFL
                }
            val cacheKey =
                ((if (quietMode) 1L else 0L) shl 63) or
                    (seasonMode.ordinal.toLong() shl 60) or
                    (heightBucket shl 52) or
                    timeOrWindBucket
            ws.prepareExposureCache(shadow, cacheKey)
            val maxRealSec = fastRaw.seconds * 1.55 + 20.0
            for (alpha in SHADE_ALPHAS) {
                checkCancelled()
                val cand =
                    runAStar(
                        startNode,
                        goalNode,
                        alpha,
                        ray,
                        shadow,
                        personHeightM,
                        seasonMode,
                        windFactor,
                        false,
                        quietMode,
                        maxRealSec,
                        ws,
                        checkCancelled,
                    )
                if (cand != null) {
                    addIfUnique(cand)
                }
            }
        }

        return uniquePaths
            .map { materializeWalk(a, b, startNode, goalNode, it) }
            .sortedBy { it.seconds }
    }

    /**
     * Offline Strava-style shaded/wind-sheltered circular loop generator for running & cycling.
     * Samples 6 compass sectors around `start`, stitches `start -> wp1 -> wp2 -> start` using
     * shade/wind-aware A* (avoiding stairs in cycling mode), and ranks loops by closeness to
     * `targetKm` and comfort.
     */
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
    ): List<Walk> {
        checkCancelled()
        val startNode = nearestNode(start.lon, start.lat)
        if (startNode < 0) return emptyList()

        val ws = workspaces.get()!!
        val cycling = activityType == ActivityType.RIDE
        val ray =
            if (seasonMode == SeasonMode.WINTER) windRay(windFromDeg)
            else sunAt(start.lon, start.lat, epoch)
        val windFactor = (windSpeedMs / 5.0).coerceIn(0.65, 1.75)
        val comfortAlpha = if (seasonMode == SeasonMode.WINTER || ray.slope > 0.05) 2.4 else 0.0

        val heightBucket = (personHeightM * 20.0).roundToLong() and 0xFFL
        val timeOrWindBucket =
            if (seasonMode == SeasonMode.WINTER) {
                val degB = ((((windFromDeg % 360.0) + 360.0) % 360.0) / 10.0).roundToLong() and 0x3FL
                val spdB = (windFactor * 10.0).roundToLong() and 0x3FL
                (degB shl 6) or spdB
            } else {
                (epoch / 300L) and 0xFFFFFFFFFFFFL
            }
        val cacheKey =
            ((if (cycling) 1L else 0L) shl 62) or
                (seasonMode.ordinal.toLong() shl 60) or
                (heightBucket shl 52) or
                timeOrWindBucket
        ws.prepareExposureCache(shadow, cacheKey)

        val clampedKm = targetKm.coerceIn(1.5, 25.0)
        // Triangle perimeter ~ 3.35 * R in Manhattan/grid street network
        val radiusM = (clampedKm * 1000.0 / 3.45).coerceIn(380.0, 5200.0)
        val speedMps = if (cycling) 5.0 else 2.78 // ~18 km/h cycling, ~6:00/km running

        val candidates = ArrayList<Walk>(6)
        val bearings = doubleArrayOf(0.0, 60.0, 120.0, 180.0, 240.0, 300.0)

        fun offsetPoint(bearingDeg: Double, distM: Double): Point {
            val rad = Math.toRadians(bearingDeg)
            val dLon = (sin(rad) * distM) / 81600.0
            val dLat = (cos(rad) * distM) / 111100.0
            return Point(
                (start.lon + dLon).coerceIn(COVERAGE_MIN_LON + 0.002, COVERAGE_MAX_LON - 0.002),
                (start.lat + dLat).coerceIn(COVERAGE_MIN_LAT + 0.002, COVERAGE_MAX_LAT - 0.002),
            )
        }

        for (bearing in bearings) {
            checkCancelled()
            val wp1 = offsetPoint(bearing - 28.0, radiusM)
            val wp2 = offsetPoint(bearing + 28.0, radiusM)
            val n1 = nearestNode(wp1.lon, wp1.lat)
            val n2 = nearestNode(wp2.lon, wp2.lat)
            if (n1 < 0 || n2 < 0 || n1 == startNode || n2 == startNode || n1 == n2) continue

            val leg1 =
                runAStar(
                    startNode, n1, comfortAlpha, ray, shadow, personHeightM, seasonMode, windFactor,
                    cycling, false, 0.0, ws, checkCancelled,
                ) ?: continue
            val leg2 =
                runAStar(
                    n1, n2, comfortAlpha, ray, shadow, personHeightM, seasonMode, windFactor,
                    cycling, false, 0.0, ws, checkCancelled,
                ) ?: continue
            val leg3 =
                runAStar(
                    n2, startNode, comfortAlpha, ray, shadow, personHeightM, seasonMode, windFactor,
                    cycling, false, 0.0, ws, checkCancelled,
                ) ?: continue

            val totalM = leg1.meters + leg2.meters + leg3.meters
            if (totalM < clampedKm * 450.0) continue

            val allEdges = IntArray(leg1.edges.size + leg2.edges.size + leg3.edges.size)
            System.arraycopy(leg1.edges, 0, allEdges, 0, leg1.edges.size)
            System.arraycopy(leg2.edges, 0, allEdges, leg1.edges.size, leg2.edges.size)
            System.arraycopy(leg3.edges, 0, allEdges, leg1.edges.size + leg2.edges.size, leg3.edges.size)

            val raw = RawPath(allEdges, totalM / speedMps, totalM)
            val walk = materializeWalk(start, start, startNode, startNode, raw)
            candidates.add(walk)
        }

        return candidates.sortedBy { abs(it.km - clampedKm) / clampedKm }
    }
}
