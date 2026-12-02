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
}
