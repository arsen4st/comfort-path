package kg.comfort.path

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito

class SportEngineTest {
    @Test
    fun gpsFilterRejectsBadAccuracyTeleportsAndJitter() {
        val baseTime = 1_700_000_000_000L
        val p0 = TrackPoint(74.6037, 42.8757, 760.0, baseTime, speedMps = 3.0f, accuracyM = 8f)
        assertTrue(SportEngine.isAcceptableFix(null, p0, ActivityType.RUN))

        // Bad accuracy (> 40m) rejected
        val noisy = p0.copy(lat = 42.8760, timeMs = baseTime + 2000L, accuracyM = 55f)
        assertFalse(SportEngine.isAcceptableFix(p0, noisy, ActivityType.RUN))

        // Teleport spike (500 m in 1 second) rejected
        val teleport = p0.copy(lat = 42.8805, timeMs = baseTime + 1000L, accuracyM = 6f)
        assertFalse(SportEngine.isAcceptableFix(p0, teleport, ActivityType.RUN))

        // Tiny stationary jitter (< 2.2 m with low speed) rejected
        val jitter = p0.copy(lat = 42.87571, timeMs = baseTime + 3000L, speedMps = 0.2f, accuracyM = 6f)
        assertFalse(SportEngine.isAcceptableFix(p0, jitter, ActivityType.RUN))

        // Normal 6 m running stride over 2 s accepted
        val valid = p0.copy(lat = 42.87576, timeMs = baseTime + 2000L, speedMps = 3.2f, accuracyM = 7f)
        assertTrue(SportEngine.isAcceptableFix(p0, valid, ActivityType.RUN))
    }

    @Test
    fun analyzeTrackComputesSplitsElevationAutoPauseAndCalories() {
        // Synthetic 2.3 km run heading north at ~3.0 m/s with a 20s stop (auto-pause) in the middle
        val startMs = 1_700_000_000_000L
        val pts = ArrayList<TrackPoint>()
        var t = startMs
        var lat = 42.8500
        var alt = 800.0
        for (i in 0..230) {
            if (i == 100) {
                // 20-second pause at a traffic light (zero movement)
                t += 20_000L
                pts.add(TrackPoint(74.6060, lat, alt, t, speedMps = 0.0f, accuracyM = 5f))
                continue
            }
            pts.add(TrackPoint(74.6060, lat, alt, t, speedMps = 3.0f, accuracyM = 5f))
            lat += 10.0 / 111100.0 // +10 m per step
            t += 3333L // ~3.0 m/s
            alt += if (i < 120) 0.25 else -0.10 // +30 m climb then gentle descent
        }

        val summary = SportEngine.analyzeTrack(pts, ActivityType.RUN)
        assertEquals(2300.0, summary.distanceM, 35.0)
        assertTrue("movingSec should exclude traffic-light pause", summary.movingSec < summary.elapsedSec - 15)
        assertTrue("elevation gain should be ~25-32m", summary.elevGainM in 20.0..38.0)
        assertTrue("calories should be positive", summary.calories > 150)
        assertEquals("expected 2 full km splits + 1 partial 300m split", 3, summary.splits.size)
        assertEquals(1, summary.splits[0].kmIndex)
        assertEquals(2, summary.splits[1].kmIndex)
    }

    @Test
    fun segmentMatcherDetectsErkindikRunSegment() {
        val erkindik = SportEngine.BISHKEK_SEGMENTS.first { it.id == "erkindik-alley" }
        val baseMs = 1_700_000_000_000L
        // Build a track passing cleanly through start -> mid -> end in 450 seconds
        val pts =
            listOf(
                TrackPoint(erkindik.start.lon, erkindik.start.lat - 0.0005, 810.0, baseMs),
                TrackPoint(erkindik.start.lon, erkindik.start.lat, 808.0, baseMs + 20_000L),
                TrackPoint(erkindik.mid.lon, erkindik.mid.lat, 795.0, baseMs + 240_000L),
                TrackPoint(erkindik.end.lon, erkindik.end.lat, 780.0, baseMs + 470_000L),
                TrackPoint(erkindik.end.lon, erkindik.end.lat + 0.0005, 778.0, baseMs + 490_000L),
            )
        val efforts = SportEngine.matchSegments(pts, ActivityType.RUN)
        assertEquals(1, efforts.size)
        assertEquals("erkindik-alley", efforts.single().segmentId)
        assertEquals(450, efforts.single().durationSec)
    }

    @Test
    fun personalRecordsFindsFastest1kmSubsegment() {
        val baseMs = 1_700_000_000_000L
        val pts = ArrayList<TrackPoint>()
        var t = baseMs
        var lat = 42.8500
        // First 1.2 km slow (6:00/km = 3.6 s per 10 m), next 1.2 km fast (4:00/km = 2.4 s per 10 m)
        for (i in 0..240) {
            pts.add(TrackPoint(74.6060, lat, 800.0, t, speedMps = if (i < 120) 2.78f else 4.17f))
            lat += 10.0 / 111100.0
            t += if (i < 120) 3600L else 2400L
        }
        val best1k = SportEngine.fastestEffortSec(pts, 1000.0)
        assertNotNull(best1k)
        assertTrue("Expected fastest 1 km around 240s, got $best1k", best1k!! in 235..248)

        val workout =
            Workout(
                id = 1,
                title = "Бег · 2.40 км",
                type = ActivityType.RUN.name,
                startedAt = baseMs / 1000L,
                movingSec = 720,
                elapsedSec = 720,
                distanceM = 2400.0,
                elevGainM = 0.0,
                elevLossM = 0.0,
                maxSpeedMps = 4.2,
                calories = 190,
                shadeRatio = 0.5,
                seasonMode = SeasonMode.SUMMER.name,
                trackJson = "[]",
                splitsJson = "[]",
                segmentsJson = "[]",
            )
        val prs = SportEngine.computePersonalRecords(listOf(workout to pts))
        val pr1k = prs.find { it.distanceM == 1000 && it.type == ActivityType.RUN }
        assertNotNull(pr1k)
        assertEquals(best1k, pr1k!!.bestSec)
    }

    @Test
    fun exportGpxProducesValidGpx11Xml() {
        val w =
            Workout(
                id = 7,
                title = "Утро & Бег",
                type = ActivityType.RUN.name,
                startedAt = 1_700_000_000L,
                movingSec = 600,
                elapsedSec = 610,
                distanceM = 2000.0,
                elevGainM = 12.0,
                elevLossM = 10.0,
                maxSpeedMps = 3.8,
                calories = 160,
                shadeRatio = 0.65,
                seasonMode = SeasonMode.SUMMER.name,
                trackJson = "[]",
                splitsJson = "[]",
                segmentsJson = "[]",
            )
        val pts =
            listOf(
                TrackPoint(74.6037, 42.8757, 765.5, 1_700_000_000_000L),
                TrackPoint(74.6084, 42.8776, 768.2, 1_700_000_060_000L),
            )
        val xml = SportEngine.exportGpx(w, pts)
        assertTrue(xml.contains("<gpx version=\"1.1\""))
        assertTrue(xml.contains("<name>Утро &amp; Бег</name>"))
        assertTrue(xml.contains("<type>running</type>"))
        assertTrue(xml.contains("lat=\"42.875700\" lon=\"74.603700\""))
        assertTrue(xml.contains("<ele>765.5</ele>"))
        assertTrue(xml.endsWith("</gpx>\n"))
    }

    @Test
    fun offlineLoopGeneratorBuildsRunAndCyclingLoopsAcrossBishkek() = runBlocking {
        val objectsFile = java.io.File("src/main/assets/objects.bin")
        val graphFile = java.io.File("src/main/assets/graph.bin")
        val router = graphFile.inputStream().use { OfflineRouter.fromBinary(it) }

        val context = Mockito.mock(android.content.Context::class.java)
        val assets = Mockito.mock(android.content.res.AssetManager::class.java)
        Mockito.`when`(context.assets).thenReturn(assets)
        Mockito.`when`(assets.open("objects.bin")).thenAnswer { objectsFile.inputStream() }
        Mockito.`when`(assets.open("addresses.tsv")).thenAnswer {
            java.io.File("src/main/assets/addresses.tsv").inputStream()
        }

        val storedWorkouts = MutableStateFlow(listOf<Workout>())
        val dao =
            object : Catalog {
                override fun places() = MutableStateFlow(emptyList<Place>())
                override fun purchases() = MutableStateFlow(emptyList<Purchase>())
                override fun saved() = MutableStateFlow(emptyList<Saved>())
                override fun workouts() = storedWorkouts
                override suspend fun put(items: List<Place>) {}
                override suspend fun put(item: Purchase) {}
                override suspend fun put(item: Saved) {}
                override suspend fun put(item: Workout) {
                    storedWorkouts.value = storedWorkouts.value + item.copy(id = storedWorkouts.value.size + 1)
                }
                override suspend fun deletePurchase(id: Int) {}
                override suspend fun deleteSaved(id: Int) {}
                override suspend fun deleteWorkout(id: Int) {
                    storedWorkouts.value = storedWorkouts.value.filterNot { it.id == id }
                }
            }
        val repo =
            Repository(
                dao = dao,
                ctx = context,
                router =
                    object : Router {
                        override suspend fun route(request: String): Answer =
                            throw java.io.IOException("offline")
                    },
                photon = Mockito.mock(Photon::class.java),
                offlineRouter = router,
            )

        val noon = java.time.Instant.parse("2026-06-21T07:00:00Z").epochSecond
        val start = Point(74.6037, 42.8757)

        val runLoops = repo.planLoop(start, targetKm = 5.0, epoch = noon, activityType = ActivityType.RUN)
        val rideLoops = repo.planLoop(start, targetKm = 10.0, epoch = noon, activityType = ActivityType.RIDE)

        assertTrue("Expected shaded running loops around Ala-Too", runLoops.isNotEmpty())
        assertTrue("Expected shaded cycling loops around Ala-Too", rideLoops.isNotEmpty())
        val bestRun = runLoops.first()
        assertTrue("Run loop distance should be realistic (2.5..9.5 km), got ${bestRun.km}", bestRun.km in 2.5..9.5)
        assertTrue(
            "Loop must start and finish near start point",
            bestRun.points.first().distance(bestRun.points.last()) < 25.0,
        )

        // Save recorded workout & verify shade scoring + persistence
        val track =
            bestRun.points.take(30).mapIndexed { i, pt ->
                TrackPoint(pt.lon, pt.lat, 765.0, noon * 1000L + i * 5000L, speedMps = 3.0f)
            }
        val saved = repo.saveRecordedWorkout("Тест-пробежка", ActivityType.RUN, noon, track)
        assertEquals(1, storedWorkouts.value.size)
        assertTrue("Saved workout should have evaluated shade >= 0", saved.shadeRatio >= 0.0)
        assertEquals(track.size, repo.parseTrack(saved).size)
    }
}
