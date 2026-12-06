package kg.comfort.path

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito

class RepositoryTest {
    val items = MutableStateFlow(listOf<Saved>())
    val places = MutableStateFlow(listOf<Place>())
    val purchases = MutableStateFlow(listOf<Purchase>())
    val workouts = MutableStateFlow(listOf<Workout>())
    val fake =
        object : Catalog {
            override fun saved() = items

            override fun purchases() = purchases

            override fun places() = places

            override fun workouts() = workouts

            override suspend fun put(items: List<Place>) {
                places.value = items
            }

            override suspend fun put(item: Purchase) {
                purchases.value = purchases.value.filterNot { it.id == item.id } + item
            }

            override suspend fun put(item: Saved) {
                items.value += item
            }

            override suspend fun put(item: Workout) {
                val withId = if (item.id == 0) item.copy(id = (workouts.value.maxOfOrNull { it.id } ?: 0) + 1) else item
                workouts.value = workouts.value.filterNot { it.id == withId.id } + withId
            }

            override suspend fun deletePurchase(id: Int) {
                purchases.value = purchases.value.filterNot { it.id == id }
            }

            override suspend fun deleteSaved(id: Int) {
                items.value = items.value.filterNot { it.id == id }
            }

            override suspend fun deleteWorkout(id: Int) {
                workouts.value = workouts.value.filterNot { it.id == id }
            }
        }
    val repo =
        Repository(
            fake,
            Mockito.mock(android.content.Context::class.java),
            object : Router {
                override suspend fun route(request: String): Answer =
                    throw java.io.IOException("offline")
            },
            Mockito.mock(Photon::class.java),
        )
    val a = Point(74.60, 42.87)
    val sample = Walk(listOf(a, Point(74.601, 42.87)), 60.0, .08, .25)

    @Test
    fun offlineCatalog() = runBlocking {
        repo.seed()
        assertTrue(places.value.any { it.title == "Дубовый парк" })
    }

    @Test
    fun seedIsRepeatable() = runBlocking {
        repo.seed()
        val initial = places.value
        repo.seed()
        assertEquals(initial, places.value)
    }

    @Test
    fun savesDeparture() = runBlocking {
        repo.save("A → B", sample, 1234)
        assertEquals(1234L, items.value.single().epoch)
    }

    @Test
    fun restoresGeometryAndShade() = runBlocking {
        repo.save("A → B", sample, 3456)
        assertEquals(sample, repo.restore(items.value.first()))
    }

    @Test
    fun outsideCoverageRejected() = runBlocking {
        assertTrue(
            runCatching { repo.routes(a, Point(0.0, 0.0), 1) }.exceptionOrNull()
                is IllegalArgumentException
        )
    }

    @Test
    fun networkFailureVisible() = runBlocking {
        assertTrue(runCatching { repo.routes(a, a, 1) }.exceptionOrNull() is java.io.IOException)
    }

    @Test
    fun departureChangesReuseCandidateRequest() = runBlocking {
        var calls = 0
        val fixture =
            javaClass.getResourceAsStream("/walking-candidates.json")!!.bufferedReader().use {
                it.readText()
            }
        val answer = com.google.gson.Gson().fromJson(fixture, Answer::class.java)
        val context = Mockito.mock(android.content.Context::class.java)
        val assets = Mockito.mock(android.content.res.AssetManager::class.java)
        Mockito.`when`(context.assets).thenReturn(assets)
        Mockito.`when`(assets.open("objects.json")).thenReturn("[]".byteInputStream())
        val repository =
            Repository(
                fake,
                context,
                object : Router {
                    override suspend fun route(request: String): Answer {
                        calls++
                        return answer
                    }
                },
                Mockito.mock(Photon::class.java),
            )
        val b = Point(74.602, 42.87)
        val noon = java.time.Instant.parse("2026-12-01T07:00:00Z").epochSecond
        val day = repository.routes(a, b, noon)
        val night = repository.routes(a, b, noon + 12 * 3600)
        assertEquals(3, day.size)
        assertEquals(day.map { it.points }, night.map { it.points })
        assertTrue(day.all { it.unknown < 0.01 })
        assertTrue(night.all { it.unknown > 0.99 })
        assertEquals(1, calls)
    }

    @Test
    fun emptyShapeDoesNotBecomeAValidWalk() = runBlocking {
        val repository =
            Repository(
                fake,
                Mockito.mock(android.content.Context::class.java),
                object : Router {
                    override suspend fun route(request: String) =
                        Answer(Trip(Summary(60.0, 0.1), emptyList()), null)
                },
                Mockito.mock(Photon::class.java),
            )
        assertTrue(
            runCatching { repository.routes(a, a, 1) }.exceptionOrNull() is IllegalArgumentException
        )
    }

    @Test
    fun searchLocalFindsLandmarksAndMultiTokenAddressesWithoutNetwork() = runBlocking {
        val context = Mockito.mock(android.content.Context::class.java)
        val assets = Mockito.mock(android.content.res.AssetManager::class.java)
        Mockito.`when`(context.assets).thenReturn(assets)
        Mockito.`when`(assets.open("addresses.tsv")).thenAnswer {
            java.io.File("src/main/assets/addresses.tsv").inputStream()
        }
        var photonCalls = 0
        val repository =
            Repository(
                fake,
                context,
                object : Router {
                    override suspend fun route(request: String): Answer =
                        throw java.io.IOException("unused")
                },
                object : Photon {
                    override suspend fun search(query: String, bounds: String, limit: Int): Hits {
                        photonCalls++
                        return Hits(emptyList())
                    }
                },
            )

        val alaToo = repository.search("Ала-Тоо")
        assertTrue(alaToo.any { it.label == "Площадь Ала-Тоо" })

        val oakPark = repository.search("Дубовый")
        assertTrue(oakPark.any { it.label == "Дубовый парк" })

        val multiToken = repository.search("96 чуй")
        assertTrue(
            multiToken.any {
                it.label.contains("Чуй", true) && it.label.contains("96")
            }
        )

        val punctuated = repository.search("Чуй, 96")
        assertTrue(
            "expected punctuated query to match locally",
            punctuated.any { it.label.contains("Чуй", true) && it.label.contains("96") },
        )

        val yoFolded = repository.search("Коенкозов 119")
        assertTrue(
            "expected ё→е / ө→о folding to match locally",
            yoFolded.any { it.label.contains("Коёнкөзов", true) && it.label.contains("119") },
        )

        val chui = repository.search("проспект Чуй")
        assertTrue("expected in-coverage address ranked first", chui.first().point.inside())
        assertEquals(0, photonCalls)
    }

    @Test
    fun searchRemoteDeserializesRealPhotonExtentArraysAndRanksInCoverageFirst() = runBlocking {
        val photonJson =
            """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "type": "Feature",
                  "properties": {
                    "osm_type": "W",
                    "osm_id": 52038333,
                    "name": "ЦУМ 2",
                    "street": "улица Шопоков",
                    "housenumber": "157",
                    "extent": [74.6140974, 42.8772377, 74.6149843, 42.8764717]
                  },
                  "geometry": { "type": "Point", "coordinates": [74.7545409, 42.8768547] }
                },
                {
                  "type": "Feature",
                  "properties": {
                    "osm_type": "N",
                    "osm_id": 638341542,
                    "name": "ЦУМ",
                    "street": "Абдрахманова"
                  },
                  "geometry": { "type": "Point", "coordinates": [74.6118095, 42.8761727] }
                }
              ]
            }
            """.trimIndent()
        val parsed = com.google.gson.Gson().fromJson(photonJson, Hits::class.java)
        val context = Mockito.mock(android.content.Context::class.java)
        val assets = Mockito.mock(android.content.res.AssetManager::class.java)
        Mockito.`when`(context.assets).thenReturn(assets)
        Mockito.`when`(assets.open("addresses.json")).thenAnswer { "[]".byteInputStream() }
        val repository =
            Repository(
                fake,
                context,
                object : Router {
                    override suspend fun route(request: String): Answer =
                        throw java.io.IOException("unused")
                },
                object : Photon {
                    override suspend fun search(query: String, bounds: String, limit: Int): Hits =
                        parsed
                },
            )

        val hits = repository.searchRemote("ЦУМ")
        assertEquals(2, hits.size)
        assertTrue("in-coverage hit must rank first", hits.first().point.inside())
        assertEquals("ЦУМ Абдрахманова", hits.first().label)
    }

    @Test
    fun savedFlowSkipsCorruptedRowsInsteadOfCrashing() = runBlocking {
        fake.put(Saved(id = 1, title = "Broken", epoch = 100L, json = "{not-valid-json"))
        fake.put(Saved(id = 2, title = "NullWalk", epoch = 101L, json = "null"))
        fake.put(Saved(id = 3, title = "А → Б", epoch = 102L, json = com.google.gson.Gson().toJson(sample)))

        val rows = repo.saved.first()
        assertEquals(1, rows.size)
        assertEquals(3, rows.single().first.id)
        assertEquals(sample, rows.single().second)
    }

    @Test
    fun searchRemoteCachesAndSkipsMalformedFeatures() = runBlocking {
        val context = Mockito.mock(android.content.Context::class.java)
        val assets = Mockito.mock(android.content.res.AssetManager::class.java)
        Mockito.`when`(context.assets).thenReturn(assets)
        Mockito.`when`(assets.open("addresses.json")).thenAnswer { "[]".byteInputStream() }
        var photonCalls = 0
        val repository =
            Repository(
                fake,
                context,
                object : Router {
                    override suspend fun route(request: String): Answer =
                        throw java.io.IOException("unused")
                },
                object : Photon {
                    override suspend fun search(query: String, bounds: String, limit: Int): Hits {
                        photonCalls++
                        return Hits(
                            listOf(
                                Feature(Geometry(listOf(74.6)), mapOf("name" to "BrokenCoords")),
                                Feature(Geometry(listOf(74.6, 42.87)), emptyMap()),
                                Feature(
                                    Geometry(listOf(74.605, 42.876)),
                                    mapOf("name" to "ЦУМ", "street" to "Чуй"),
                                ),
                            )
                        )
                    }
                },
            )

        val first = repository.searchRemote("ЦУМ")
        val second = repository.searchRemote("  цум ")
        assertEquals(1, first.size)
        assertEquals("ЦУМ Чуй", first.single().label)
        assertEquals(first, second)
        assertEquals(1, photonCalls)
    }

    @Test
    fun deletePurchaseAndSavedRemoveEntries() = runBlocking {
        repo.purchase(Purchase(id = 7, title = "Вода", done = false))
        assertEquals(1, purchases.value.size)
        repo.deletePurchase(7)
        assertTrue(purchases.value.isEmpty())

        fake.put(Saved(id = 42, title = "А → Б", epoch = 1000L, json = com.google.gson.Gson().toJson(sample)))
        assertEquals(1, items.value.size)
        repo.deleteSaved(42)
        assertTrue(items.value.isEmpty())
    }

    @Test
    fun searchRemoteDeduplicatesIdenticalHitsForLazyColumnKeys() = runBlocking {
        val context = Mockito.mock(android.content.Context::class.java)
        val assets = Mockito.mock(android.content.res.AssetManager::class.java)
        Mockito.`when`(context.assets).thenReturn(assets)
        Mockito.`when`(assets.open("addresses.json")).thenAnswer { "[]".byteInputStream() }
        val repository =
            Repository(
                fake,
                context,
                object : Router {
                    override suspend fun route(request: String): Answer =
                        throw java.io.IOException("unused")
                },
                object : Photon {
                    override suspend fun search(query: String, bounds: String, limit: Int): Hits =
                        Hits(
                            listOf(
                                Feature(
                                    Geometry(listOf(null, 42.8768)),
                                    mapOf("name" to "NullLon", "street" to "Шопоков"),
                                ),
                                Feature(
                                    Geometry(listOf(74.7545, 42.8768)),
                                    mapOf("name" to "ЦУМ 2", "street" to "Шопоков"),
                                ),
                                Feature(
                                    Geometry(listOf(null, 42.8768)),
                                    mapOf("name" to "NullLon", "street" to "Шопоков"),
                                ),
                                Feature(
                                    Geometry(listOf(74.7545, 42.8768)),
                                    mapOf("name" to "ЦУМ 2", "street" to "Шопоков"),
                                ),
                                Feature(
                                    Geometry(listOf(74.6118095, 42.8761727)),
                                    mapOf("name" to "ЦУМ", "street" to "Абдрахманова"),
                                ),
                                Feature(
                                    Geometry(listOf(74.6118095, 42.8761727)),
                                    mapOf("name" to "ЦУМ", "street" to "Абдрахманова"),
                                ),
                                Feature(
                                    Geometry(listOf(74.6120, 42.8762)),
                                    mapOf("name" to "ЦУМ", "street" to "Абдрахманова"),
                                ),
                            )
                        )
                },
            )

        val hits = repository.searchRemote("ЦУМ")
        assertEquals(3, hits.size)
        val keys = hits.map { "${it.label}:${it.point.lon}:${it.point.lat}" }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(hits[0].point.inside())
        assertTrue(hits[1].point.inside())
        assertFalse(hits[2].point.inside())
    }

    @Test
    fun offlineDepartureChangeRescoresOpenedSavedRouteLocally() = runBlocking {
        val context = Mockito.mock(android.content.Context::class.java)
        val assets = Mockito.mock(android.content.res.AssetManager::class.java)
        Mockito.`when`(context.assets).thenReturn(assets)
        Mockito.`when`(assets.open("objects.bin")).thenAnswer {
            java.io.File("src/main/assets/objects.bin").inputStream()
        }
        Mockito.`when`(assets.open("addresses.json")).thenAnswer { "[]".byteInputStream() }
        var routeCalls = 0
        val repository =
            Repository(
                fake,
                context,
                object : Router {
                    override suspend fun route(request: String): Answer {
                        routeCalls++
                        throw java.io.IOException("offline")
                    }
                },
                Mockito.mock(Photon::class.java),
            )
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val model = CityModel(repository, scope)
            val savedWalk =
                Walk(
                    listOf(Point(74.6037, 42.8757), Point(74.6084, 42.8776)),
                    420.0,
                    0.55,
                    shade = 0.0,
                    unknown = 1.0,
                )
            val night = java.time.Instant.parse("2026-06-21T18:00:00Z").epochSecond
            val noon = java.time.Instant.parse("2026-06-21T07:00:00Z").epochSecond
            val saved =
                Saved(
                    id = 1,
                    title = "Ала-Тоо → Дубовый парк",
                    epoch = night,
                    json = com.google.gson.Gson().toJson(savedWalk),
                )

            kotlinx.coroutines.withContext(dispatcher) {
                model.openSaved(saved, savedWalk)
                assertEquals(1, model.walks.size)
                assertTrue(model.selectionSaved)
                model.departAt(noon)
            }
            var waited = 0
            while (kotlinx.coroutines.withContext(dispatcher) { model.busy } && waited < 5000) {
                kotlinx.coroutines.delay(10)
                waited += 10
            }
            kotlinx.coroutines.withContext(dispatcher) {
                assertFalse("rescore should complete", model.busy)
                assertFalse("local rescore must not fail route", model.routeFailed)
                assertEquals(1, model.walks.size)
                assertEquals(savedWalk.points, model.walks.single().points)
                assertTrue("daytime rescore should reduce unknown", model.walks.single().unknown < 0.5)
                assertTrue(
                    "expected local recalculation notice, got: ${model.message}",
                    model.message.contains("локально", ignoreCase = true),
                )
                assertFalse(model.selectionSaved)
                assertTrue(routeCalls >= 1)

                // Subsequent offline change back to night must also keep the route and update shade
                model.departAt(night)
            }
            waited = 0
            while (kotlinx.coroutines.withContext(dispatcher) { model.busy } && waited < 5000) {
                kotlinx.coroutines.delay(10)
                waited += 10
            }
            kotlinx.coroutines.withContext(dispatcher) {
                assertFalse(model.routeFailed)
                assertEquals(1, model.walks.size)
                assertTrue(model.walks.single().unknown > 0.99)

                // selectDestination preserves startField and triggers search close event
                val beforeField = model.startField
                val beforeCloseId = model.closeSearchEventId
                model.selectDestination(Hit("Дубовый парк", Point(74.6084, 42.8776)))
                assertEquals(beforeField, model.startField)
                assertEquals("Дубовый парк", model.b.label)
                assertEquals(beforeCloseId + 1, model.closeSearchEventId)
                assertTrue(model.walks.isEmpty())

                // Fresh offline calculate with no existing route still reports failure
                model.calculate()
            }
            waited = 0
            while (kotlinx.coroutines.withContext(dispatcher) { model.busy } && waited < 5000) {
                kotlinx.coroutines.delay(10)
                waited += 10
            }
            kotlinx.coroutines.withContext(dispatcher) {
                assertTrue(model.routeFailed)
                assertTrue(model.walks.isEmpty())
            }
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun cityModelCalculateOfflineRapidDepartureAndSwapCancellation() = runBlocking {
        val fixture =
            javaClass.getResourceAsStream("/walking-candidates.json")!!.bufferedReader().use {
                it.readText()
            }
        val answer = com.google.gson.Gson().fromJson(fixture, Answer::class.java)
        val context = Mockito.mock(android.content.Context::class.java)
        val assets = Mockito.mock(android.content.res.AssetManager::class.java)
        Mockito.`when`(context.assets).thenReturn(assets)
        Mockito.`when`(assets.open("objects.bin")).thenAnswer {
            java.io.File("src/main/assets/objects.bin").inputStream()
        }
        Mockito.`when`(assets.open("addresses.json")).thenAnswer { "[]".byteInputStream() }

        var gate: CompletableDeferred<Unit>? = null
        var failNetwork = false
        val repository =
            Repository(
                fake,
                context,
                object : Router {
                    override suspend fun route(request: String): Answer {
                        gate?.await()
                        if (failNetwork) throw java.io.IOException("offline")
                        return answer
                    }
                },
                Mockito.mock(Photon::class.java),
            )

        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val model = CityModel(repository, scope)
            val noon = java.time.Instant.parse("2026-06-21T07:00:00Z").epochSecond
            val afternoon = java.time.Instant.parse("2026-06-21T10:30:00Z").epochSecond
            val night = java.time.Instant.parse("2026-06-21T18:00:00Z").epochSecond

            // 1. Online calculate succeeds in JVM unit test (Trace.beginSection guarded for SDK_INT == 0)
            withContext(dispatcher) {
                model.departAt(noon)
                model.calculate()
            }
            var waited = 0
            while (withContext(dispatcher) { model.busy } && waited < 5000) {
                delay(10)
                waited += 10
            }
            withContext(dispatcher) {
                assertFalse(model.busy)
                assertFalse(model.routeFailed)
                assertEquals(3, model.walks.size)
            }

            // 2. selectDestination preserves both startField == true and false, and closes search/picking
            withContext(dispatcher) {
                model.openSearch(true)
                assertTrue(model.searching)
                model.selectDestination(Hit("Дубовый парк", Point(74.6084, 42.8776)))
                assertTrue(model.startField)
                assertFalse(model.searching)
                assertFalse(model.picking)
                assertEquals("Дубовый парк", model.b.label)

                model.openSearch(false)
                model.startPicking()
                assertTrue(model.picking)
                model.selectDestination(Hit("Парк Панфилова", Point(74.5990, 42.8796)))
                assertFalse(model.startField)
                assertFalse(model.searching)
                assertFalse(model.picking)
                assertEquals("Парк Панфилова", model.b.label)
            }

            // 3. Rapid double departAt offline cancels the first and locally rescores the second
            val savedWalk =
                Walk(
                    listOf(Point(74.6037, 42.8757), Point(74.6084, 42.8776)),
                    420.0,
                    0.55,
                    shade = 0.0,
                    unknown = 1.0,
                )
            val saved =
                Saved(
                    id = 9,
                    title = "Ала-Тоо → Дубовый парк",
                    epoch = night,
                    json = com.google.gson.Gson().toJson(savedWalk),
                )
            failNetwork = true
            val firstGate = CompletableDeferred<Unit>()
            gate = firstGate
            withContext(dispatcher) {
                model.openSaved(saved, savedWalk)
                model.departAt(afternoon) // blocked on firstGate
                gate = null
                model.departAt(noon) // cancels afternoon, immediately fails network and rescores locally
            }
            firstGate.complete(Unit)
            waited = 0
            while (withContext(dispatcher) { model.busy } && waited < 5000) {
                delay(10)
                waited += 10
            }
            withContext(dispatcher) {
                assertFalse(model.busy)
                assertFalse(model.routeFailed)
                assertEquals(noon, model.epoch)
                assertEquals(1, model.walks.size)
                assertTrue(model.walks.single().unknown < 0.5)
                assertTrue(model.message.contains("локально", ignoreCase = true))
            }

            // 4. swapEndpoints during an in-flight offline departAt cancels rescore cleanly
            val swapGate = CompletableDeferred<Unit>()
            gate = swapGate
            withContext(dispatcher) {
                model.departAt(night)
                assertTrue(model.busy)
                val beforeA = model.a
                val beforeB = model.b
                model.swapEndpoints()
                assertEquals(beforeB, model.a)
                assertEquals(beforeA, model.b)
                assertFalse(model.busy)
                assertTrue(model.walks.isEmpty())
            }
            swapGate.complete(Unit)
            delay(50)
            withContext(dispatcher) {
                assertFalse(model.busy)
                assertFalse(model.routeFailed)
                assertTrue(model.walks.isEmpty())
            }
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun offlineRouterPlansFastAndShadedRoutesAcrossFullBishkekWithinBudget() = runBlocking {
        val objectsFile = java.io.File("src/main/assets/objects.bin")
        val graphFile = java.io.File("src/main/assets/graph.bin")
        assertTrue(objectsFile.exists())
        assertTrue(graphFile.exists())

        val loadStart = System.nanoTime()
        val shadow = objectsFile.inputStream().use { Shadow.fromBinary(it) }
        val router = graphFile.inputStream().use { OfflineRouter.fromBinary(it) }
        val loadMs = (System.nanoTime() - loadStart) / 1e6

        val context = Mockito.mock(android.content.Context::class.java)
        val assets = Mockito.mock(android.content.res.AssetManager::class.java)
        Mockito.`when`(context.assets).thenReturn(assets)
        Mockito.`when`(assets.open("objects.bin")).thenAnswer { objectsFile.inputStream() }
        Mockito.`when`(assets.open("addresses.tsv")).thenAnswer {
            java.io.File("src/main/assets/addresses.tsv").inputStream()
        }

        var networkCalls = 0
        val repository =
            Repository(
                fake,
                context,
                object : Router {
                    override suspend fun route(request: String): Answer {
                        networkCalls++
                        throw java.io.IOException("must not hit network when offline graph succeeds")
                    }
                },
                Mockito.mock(Photon::class.java),
                offlineRouter = router,
            )

        val winterNoon = java.time.Instant.parse("2026-12-01T07:00:00Z").epochSecond

        // 1. Center route (Ala-Too -> Panfilov Park)
        val t1 = System.nanoTime()
        val centerWalks =
            repository.routes(Point(74.6037, 42.8757), Point(74.5990, 42.8796), winterNoon)
        val centerMs = (System.nanoTime() - t1) / 1e6

        // 2. Cross-city Bishkek route (Osh Bazaar -> South Microdistricts ~4.5 km)
        val t2 = System.nanoTime()
        val cityWalks =
            repository.routes(Point(74.5700, 42.8745), Point(74.6180, 42.8330), winterNoon)
        val cityMs = (System.nanoTime() - t2) / 1e6

        println(
            "FULL BISHKEK OFFLINE BENCH: load=${"%.1f".format(loadMs)}ms " +
                "center=${"%.1f".format(centerMs)}ms (${centerWalks.size} cands, shades=${centerWalks.map { "%.0f%%".format(it.shade * 100) }}) " +
                "crossCity=${"%.1f".format(cityMs)}ms (${cityWalks.size} cands, km=${"%.2f".format(cityWalks.first().km)}, shades=${cityWalks.map { "%.0f%%".format(it.shade * 100) }})"
        )

        assertEquals(0, networkCalls)
        assertTrue("center route must exist", centerWalks.isNotEmpty())
        assertTrue("cross-city Bishkek route must exist", cityWalks.isNotEmpty())
        assertTrue("cross-city route distance reasonable", cityWalks.first().km in 3.0..9.0)
        assertTrue("offline center routing must be fast (<1500ms JVM cold)", centerMs < 1500.0)
        assertTrue("offline cross-city routing must be fast (<3000ms JVM cold)", cityMs < 3000.0)
    }

    @Test
    fun winterOfflineRoutingWorksAtNightAndFindsWindShelteredPaths() = runBlocking {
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

        var networkCalls = 0
        val repository =
            Repository(
                fake,
                context,
                object : Router {
                    override suspend fun route(request: String): Answer {
                        networkCalls++
                        throw java.io.IOException("must not hit network")
                    }
                },
                Mockito.mock(Photon::class.java),
                offlineRouter = router,
            )

        val winterNight = java.time.Instant.parse("2026-12-20T18:00:00Z").epochSecond
        val walks =
            repository.routes(
                a = Point(74.6037, 42.8757),
                b = Point(74.5990, 42.8796),
                epoch = winterNight,
                personHeightM = 1.90,
                seasonMode = SeasonMode.WINTER,
                windFromDeg = 315.0,
                windSpeedMs = 8.0,
            )

        assertEquals(0, networkCalls)
        assertTrue("winter routes must exist at night", walks.isNotEmpty())
        assertTrue("winter wind shelter must be evaluated at night (unknown < 0.05)", walks.all { it.unknown < 0.05 })
        assertTrue("enriched Bishkek buildings should provide real wind shelter", walks.maxOf { it.shade } > 0.25)
    }

    @Test
    fun weatherApiParsesBishkekWeatherAndCachesForTenMinutes() = runBlocking {
        var wCalls = 0
        var aqCalls = 0
        val repository =
            Repository(
                fake,
                Mockito.mock(android.content.Context::class.java),
                object : Router {
                    override suspend fun route(request: String): Answer =
                        throw java.io.IOException("unused")
                },
                Mockito.mock(Photon::class.java),
                weatherApi =
                    object : OpenMeteoWeather {
                        override suspend fun current(
                            lat: Double,
                            lon: Double,
                            fields: String,
                            windUnit: String,
                        ): WeatherResponse {
                            wCalls++
                            return WeatherResponse(
                                WeatherCurrent(
                                    temperature_2m = -4.5,
                                    apparent_temperature = -9.0,
                                    wind_speed_10m = 6.2,
                                    wind_direction_10m = 290.0,
                                    cloud_cover = 80.0,
                                    snowfall = 1.2,
                                    rain = 0.0,
                                )
                            )
                        }
                    },
                airQualityApi =
                    object : OpenMeteoAirQuality {
                        override suspend fun current(
                            lat: Double,
                            lon: Double,
                            fields: String,
                        ): AirQualityResponse {
                            aqCalls++
                            return AirQualityResponse(
                                AirQualityCurrent(pm2_5 = 64.5, european_aqi = 72.0, uv_index = 1.5)
                            )
                        }
                    },
            )

        val first = repository.weather()
        val second = repository.weather()
        assertNotNull(first)
        assertEquals(first, second)
        assertEquals(1, wCalls)
        assertEquals(1, aqCalls)
        assertEquals(-4.5, first!!.tempC, 1e-6)
        assertEquals(6.2, first.windSpeedMs, 1e-6)
        assertEquals(290.0, first.windFromDeg, 1e-6)
        assertEquals(64.5, first.pm25!!, 1e-6)
        assertEquals(72, first.europeanAqi)
    }
}
