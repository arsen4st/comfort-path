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
    ): List<Walk>
}

/**
 * Fast offline pedestrian router on a compressed OSM CSR graph (`graph.bin`).
 * Runs A* (fast route) plus shade-aware A* across a ladder of sun penalties using a lazy
 * per-edge shade cache backed by [Shadow.sampleCover].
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
    private val edgeGeomStart: IntArray,
    private val geomLon: FloatArray,
    private val geomLat: FloatArray,
) : OfflineRouteEngine {
    companion object {
        private const val MAGIC_0 = 'C'.code.toByte()
        private const val MAGIC_1 = 'P'.code.toByte()
        private const val MAGIC_2 = 'G'.code.toByte()
        private const val MAGIC_3 = '1'.code.toByte()
        private const val MAX_SPEED_MPS = 1.38
        private const val WALK_CONNECTOR_MPS = 1.30
        private const val MAX_SNAP_DISTANCE_M = 600.0
        private const val NODE_GRID_CELL_M = 160.0
        private val SHADE_ALPHAS = doubleArrayOf(0.4, 1.0, 2.2, 4.5, 9.0)

        fun fromBinary(stream: InputStream): OfflineRouter {
            DataInputStream(BufferedInputStream(stream, 65536)).use { dis ->
                val header = ByteArray(16)
                dis.readFully(header)
                require(
                    header[0] == MAGIC_0 &&
                        header[1] == MAGIC_1 &&
                        header[2] == MAGIC_2 &&
                        header[3] == MAGIC_3
                ) { "Invalid graph.bin magic" }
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

                return OfflineRouter(
                    nodeCount = n,
                    edgeCount = e,
                    nodeLon = nodeLon,
                    nodeLat = nodeLat,
                    edgeOffsets = edgeOffsets,
                    edgeTo = edgeTo,
                    edgeLen = edgeLen,
                    edgeSec = edgeSec,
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

        val edgeSun = FloatArray(e)
        val edgeSunStamp = IntArray(e)
        var sunStamp = 0
        var lastShadowRef: Shadow? = null
        var lastEpochBucket = Long.MIN_VALUE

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

        fun prepareSunCache(shadow: Shadow, epochBucket: Long) {
            if (lastShadowRef === shadow && lastEpochBucket == epochBucket && sunStamp > 0) return
            lastShadowRef = shadow
            lastEpochBucket = epochBucket
            var next = sunStamp + 1
            if (next == Int.MAX_VALUE) {
                edgeSunStamp.fill(0)
                next = 1
            }
            sunStamp = next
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

    private fun sampleSunCode(code: Int): Double =
        when (code) {
            1 -> 0.0
            2 -> 0.12
            -1 -> 0.50
            else -> 1.0
        }

    private fun edgeSunFraction(
        edgeIdx: Int,
        fromNode: Int,
        sun: Sun,
        shadow: Shadow,
        ws: SearchWorkspace,
    ): Double {
        if (ws.edgeSunStamp[edgeIdx] == ws.sunStamp) {
            return ws.edgeSun[edgeIdx].toDouble()
        }
        val toNode = edgeTo[edgeIdx]
        val gStart = edgeGeomStart[edgeIdx]
        val gEnd = edgeGeomStart[edgeIdx + 1]
        val midCount = gEnd - gStart

        val sunFrac: Double
        if (midCount == 0) {
            val uLon = nodeLon[fromNode].toDouble()
            val uLat = nodeLat[fromNode].toDouble()
            val vLon = nodeLon[toNode].toDouble()
            val vLat = nodeLat[toNode].toDouble()
            if (edgeLen[edgeIdx] <= 38f) {
                sunFrac =
                    sampleSunCode(shadow.sampleCover((uLon + vLon) * 0.5, (uLat + vLat) * 0.5, sun))
            } else {
                val s1 = sampleSunCode(shadow.sampleCover(uLon + (vLon - uLon) * 0.25, uLat + (vLat - uLat) * 0.25, sun))
                val s2 = sampleSunCode(shadow.sampleCover((uLon + vLon) * 0.5, (uLat + vLat) * 0.5, sun))
                val s3 = sampleSunCode(shadow.sampleCover(uLon + (vLon - uLon) * 0.75, uLat + (vLat - uLat) * 0.75, sun))
                sunFrac = (s1 + s2 + s3) / 3.0
            }
        } else {
            val midIdx = gStart + (midCount ushr 1)
            if (edgeLen[edgeIdx] <= 42f) {
                sunFrac =
                    sampleSunCode(
                        shadow.sampleCover(geomLon[midIdx].toDouble(), geomLat[midIdx].toDouble(), sun)
                    )
            } else {
                val q1 = gStart + (midCount / 4)
                val q3 = gStart + ((midCount * 3) / 4).coerceAtMost(midCount - 1)
                val s1 = sampleSunCode(shadow.sampleCover(geomLon[q1].toDouble(), geomLat[q1].toDouble(), sun))
                val s2 = sampleSunCode(shadow.sampleCover(geomLon[midIdx].toDouble(), geomLat[midIdx].toDouble(), sun))
                val s3 = sampleSunCode(shadow.sampleCover(geomLon[q3].toDouble(), geomLat[q3].toDouble(), sun))
                sunFrac = (s1 + s2 + s3) / 3.0
            }
        }

        ws.edgeSun[edgeIdx] = sunFrac.toFloat()
        ws.edgeSunStamp[edgeIdx] = ws.sunStamp
        return sunFrac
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
        sun: Sun,
        shadow: Shadow,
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
                        sec
                    } else {
                        sec * (1.0 + alpha * edgeSunFraction(e, u, sun, shadow, ws))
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
        val sun = sunAt(midLon, midLat, epoch)

        val fastRaw = runAStar(startNode, goalNode, 0.0, sun, shadow, 0.0, ws, checkCancelled)
            ?: return emptyList()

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

        if (sun.slope > 0.05) {
            ws.prepareSunCache(shadow, epoch / 300L)
            val maxRealSec = fastRaw.seconds * 1.55 + 20.0
            for (alpha in SHADE_ALPHAS) {
                checkCancelled()
                val cand =
                    runAStar(startNode, goalNode, alpha, sun, shadow, maxRealSec, ws, checkCancelled)
                if (cand != null) {
                    addIfUnique(cand)
                }
            }
        }

        return uniquePaths
            .map { materializeWalk(a, b, startNode, goalNode, it) }
            .sortedBy { it.seconds }
    }
}
