package kg.comfort.path

import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito

class RepositoryTest {
    val items = MutableStateFlow(listOf<Saved>())
    val places = MutableStateFlow(listOf<Place>())
    val fake =
        object : Catalog {
            override fun saved() = items

            override fun purchases() = flowOf(emptyList<Purchase>())

            override fun places() = places

            override suspend fun put(items: List<Place>) {
                places.value = items
            }

            override suspend fun put(item: Purchase) {}

            override suspend fun put(item: Saved) {
                items.value += item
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
}
