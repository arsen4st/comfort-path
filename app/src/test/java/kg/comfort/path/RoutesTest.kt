package kg.comfort.path

import org.junit.Assert.*
import org.junit.Test

class RoutesTest {
    val a = Walk(listOf(Point(74.60, 42.87), Point(74.601, 42.87)), 600.0, 1.0, 0.2)

    @Test
    fun honoursLimit() {
        assertNull(comfortable(listOf(a, a.copy(seconds = 751.0, shade = .6)), 25))
    }

    @Test
    fun includesBoundary() {
        val b = a.copy(seconds = 750.0, shade = .6)
        assertEquals(b, comfortable(listOf(b, a), 25))
    }

    @Test
    fun requiresImprovement() {
        assertNull(comfortable(listOf(a, a.copy(seconds = 601.0)), 50))
    }

    @Test
    fun equalShadePrefersShorterRoute() {
        val slow = a.copy(seconds = 750.0, shade = .6)
        val better = slow.copy(seconds = 700.0)
        assertEquals(better, comfortable(listOf(a, slow, better), 25))
    }

    @Test
    fun unknownFastPathCannotEstablishShadeImprovement() {
        val other = a.copy(seconds = 650.0, shade = .6)
        assertNull(comfortable(listOf(a.copy(unknown = 1.0), other), 25))
    }

    @Test
    fun cancelledShadeStopsBeforeFinishingRoute() {
        var checks = 0
        val long = a.copy(points = listOf(Point(74.594, 42.87), Point(74.612, 42.87)))
        val error =
            runCatching {
                    Shadow(emptyList()).score(long, 1) {
                        if (++checks == 4) throw kotlinx.coroutines.CancellationException()
                    }
                }
                .exceptionOrNull()
        assertTrue(error is kotlinx.coroutines.CancellationException)
        assertEquals(4, checks)
    }

    @Test
    fun nightIsUnknown() {
        assertEquals(
            1.0,
            Shadow(emptyList())
                .score(a, java.time.Instant.parse("2026-12-01T18:00:00Z").epochSecond)
                .unknown,
            0.001,
        )
    }

    @Test
    fun shadeFromSouth() {
        val o =
            Obstacle(
                listOf(
                    listOf(74.599, 42.8699),
                    listOf(74.602, 42.8699),
                    listOf(74.602, 42.86995),
                    listOf(74.599, 42.86995),
                    listOf(74.599, 42.8699),
                ),
                30.0,
                0.0,
                false,
            )
        assertTrue(
            Shadow(listOf(o))
                .score(a, java.time.Instant.parse("2026-12-01T06:59:00Z").epochSecond)
                .shade > .9
        )
    }

    @Test
    fun sunMatchesJavaTimeAcrossLeapAndNonLeapYears() {
        val p = Point(74.6037, 42.8757)
        val dates =
            listOf(
                "1900-02-28T12:00:00Z",
                "1900-03-01T12:00:00Z",
                "1969-12-31T23:59:59Z",
                "1970-01-01T00:00:00Z",
                "2000-02-29T12:00:00Z",
                "2000-03-01T06:30:15Z",
                "2024-01-01T00:00:00Z",
                "2024-02-28T15:45:00Z",
                "2024-02-29T07:12:33Z",
                "2024-03-01T07:12:33Z",
                "2024-12-31T23:59:59Z",
                "2025-01-01T00:00:00Z",
                "2025-03-01T06:00:00Z",
                "2025-12-31T18:00:00Z",
                "2026-06-21T07:00:00Z",
                "2026-12-21T07:00:00Z",
                "2100-02-28T12:00:00Z",
                "2100-03-01T12:00:00Z",
            )
        for (iso in dates) {
            val epoch = java.time.Instant.parse(iso).epochSecond
            val actual = sun(p, epoch)
            val utc = java.time.Instant.ofEpochSecond(epoch).atZone(java.time.ZoneOffset.UTC)
            val hour = utc.hour + utc.minute / 60.0 + utc.second / 3600.0
            val g = 2 * kotlin.math.PI / 365 * (utc.dayOfYear - 1 + (hour - 12) / 24)
            val dec =
                0.006918 - 0.399912 * kotlin.math.cos(g) + 0.070257 * kotlin.math.sin(g) -
                    0.006758 * kotlin.math.cos(2 * g) + 0.000907 * kotlin.math.sin(2 * g) -
                    0.002697 * kotlin.math.cos(3 * g) + 0.00148 * kotlin.math.sin(3 * g)
            val eq =
                229.18 *
                    (0.000075 + 0.001868 * kotlin.math.cos(g) -
                        0.032077 * kotlin.math.sin(g) -
                        0.014615 * kotlin.math.cos(2 * g) -
                        0.040849 * kotlin.math.sin(2 * g))
            val angle = Math.toRadians(hour * 15 + p.lon + eq / 4 - 180)
            val lat = Math.toRadians(p.lat)
            val east = -kotlin.math.cos(dec) * kotlin.math.sin(angle)
            val north =
                kotlin.math.sin(dec) * kotlin.math.cos(lat) -
                    kotlin.math.cos(dec) * kotlin.math.cos(angle) * kotlin.math.sin(lat)
            val up =
                kotlin.math.sin(dec) * kotlin.math.sin(lat) +
                    kotlin.math.cos(dec) * kotlin.math.cos(angle) * kotlin.math.cos(lat)
            val horiz = kotlin.math.hypot(east, north).coerceAtLeast(1e-9)
            assertEquals("east mismatch at $iso", east / horiz, actual.east, 1e-12)
            assertEquals("north mismatch at $iso", north / horiz, actual.north, 1e-12)
            assertEquals("slope mismatch at $iso", up / horiz, actual.slope, 1e-12)
        }
    }

    @Test
    fun binaryObstacleIndexAndSpatialGridMatchBruteForceOnRealBishkekData() {
        val objectsFile = java.io.File("src/main/assets/objects.bin")
        assertTrue("objects.bin missing at ${objectsFile.absolutePath}", objectsFile.exists())
        val engine = objectsFile.inputStream().use { Shadow.fromBinary(it) }
        assertTrue("expected full Bishkek building/tree dataset (>50k)", engine.count > 50_000)

        val routes =
            listOf(
                Walk(
                    listOf(
                        Point(74.6037, 42.8757),
                        Point(74.6037, 42.8780),
                        Point(74.5990, 42.8796),
                    ),
                    900.0,
                    1.1,
                ),
                Walk(
                    listOf(
                        Point(74.5800, 42.8420),
                        Point(74.5950, 42.8520),
                    ),
                    1200.0,
                    1.6,
                ),
            )
        val times =
            listOf(
                "2026-06-21T07:00:00Z", // 13:00 Bishkek solar noon
                "2026-12-01T07:00:00Z", // Winter noon
                "2026-12-01T18:00:00Z", // Night
            )
        for (iso in times) {
            val epoch = java.time.Instant.parse(iso).epochSecond
            for (walk in routes) {
                val fast = engine.score(walk, epoch)
                val brute = engine.scoreBruteForce(walk, epoch)
                assertEquals("shade mismatch at $iso", brute.shade, fast.shade, 1e-9)
                assertEquals(
                    "estimatedShade mismatch at $iso",
                    brute.estimatedShade,
                    fast.estimatedShade,
                    1e-9,
                )
                assertEquals("unknown mismatch at $iso", brute.unknown, fast.unknown, 1e-9)
            }
        }
    }

    @Test
    fun comfortableRespectsMinShadeTarget() {
        val fast = Walk(a.points, 600.0, 0.8, shade = 0.15)
        val midShade = Walk(a.points, 650.0, 0.86, shade = 0.45)
        val highShade = Walk(a.points, 720.0, 0.95, shade = 0.72)
        val walks = listOf(fast, midShade, highShade)

        // Default (0 = any): picks shadiest within +25% (750s)
        assertEquals(highShade, comfortable(walks, 25, 0))
        // Target 40%: picks fastest route achieving >= 40% (midShade, 650s)
        assertEquals(midShade, comfortable(walks, 25, 40))
        // Target 70%: picks highShade (72%)
        assertEquals(highShade, comfortable(walks, 25, 70))
        // Target 85% (unreachable): falls back to shadiest available (highShade)
        assertEquals(highShade, comfortable(walks, 25, 85))
        // Target 90 (Max): picks shadiest available
        assertEquals(highShade, comfortable(walks, 25, 90))
    }

    @Test
    fun decodeHandlesEmptyAndTruncatedPolylinesSafely() {
        assertTrue(decode("").isEmpty())
        val truncated = decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@".dropLast(2))
        assertTrue(truncated.isNotEmpty())
        assertTrue(decode("~").isEmpty())
    }

    @Test
    fun emptyAndNullObstaclePointsIgnoredSafely() {
        val engine = Shadow(listOf(Obstacle(emptyList(), 20.0, 0.0, false)))
        val res = engine.score(a, java.time.Instant.parse("2026-06-21T07:00:00Z").epochSecond)
        assertEquals(0.0, res.shade, 1e-9)

        val json = """[{"points":null,"height":20,"radius":0,"estimated":false},{"points":[[74.6]],"height":10,"radius":0,"estimated":false}]"""
        assertTrue(parseObstaclesStream(json.byteInputStream()).isEmpty())
        val streamed = Shadow.fromStream(json.byteInputStream())
        assertEquals(0.0, streamed.score(a, java.time.Instant.parse("2026-06-21T07:00:00Z").epochSecond).shade, 1e-9)
    }

    @Test
    fun concurrentScoringIsThreadSafe() {
        val objectsFile = java.io.File("src/main/assets/objects.bin")
        val engine = objectsFile.inputStream().use { Shadow.fromBinary(it) }
        val walk =
            Walk(
                listOf(Point(74.6037, 42.8757), Point(74.6084, 42.8776), Point(74.5990, 42.8796)),
                950.0,
                1.2,
            )
        val noon = java.time.Instant.parse("2026-06-21T07:00:00Z").epochSecond
        val expected = engine.score(walk, noon)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures =
                (0 until 16).map {
                    pool.submit<Walk> { engine.score(walk, noon) }
                }
            for (f in futures) {
                assertEquals(expected, f.get())
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
