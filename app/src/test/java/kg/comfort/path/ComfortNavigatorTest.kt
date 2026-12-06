package kg.comfort.path

import org.junit.Assert.*
import org.junit.Test

class ComfortNavigatorTest {
    @Test
    fun comfortPoisTsvLoadsAndFindsAmenitiesAlongCentralWalk() {
        val file = java.io.File("src/main/assets/comfort_pois.tsv")
        assertTrue("comfort_pois.tsv must exist", file.exists())
        val pois =
            file.readLines(Charsets.UTF_8).mapNotNull { line ->
                val p = line.split('\t')
                if (p.size < 4) null
                else ComfortPoiKind.fromCode(p[0])?.let { kind ->
                    ComfortPoi(kind, p[1], p[2].toDouble(), p[3].toDouble())
                }
            }
        assertTrue("Expected >500 real Bishkek comfort POIs", pois.size > 500)

        val walk =
            Walk(
                points =
                    listOf(
                        Point(74.6037, 42.8757), // Ala-Too
                        Point(74.6061, 42.8768), // Erkindik
                        Point(74.6084, 42.8776), // Oak Park
                    ),
                seconds = 480.0,
                km = 0.65,
                shade = 0.62,
                preferredSide = -1,
                sideAdvantage = 0.14,
            )
        val found = ComfortNavigator.poisAlongWalk(walk, pois, corridorM = 80.0)
        assertTrue("Central walk near Oak Park should pass benches/cafes/water", found.isNotEmpty())
        assertTrue(ComfortNavigator.formatPoiSummary(found).isNotBlank())
    }

    @Test
    fun extractTurnCuesAndVoiceBriefIncludeSidewalkAndTurns() {
        // L-shaped walk: East 120m then North 120m -> left turn
        val walk =
            Walk(
                points =
                    listOf(
                        Point(74.6000, 42.8750),
                        Point(74.6015, 42.8750),
                        Point(74.6015, 42.8762),
                    ),
                seconds = 240.0,
                km = 0.25,
                shade = 0.72,
                preferredSide = -1,
                sideAdvantage = 0.18,
            )
        val cues = ComfortNavigator.extractTurnCues(walk, SeasonMode.SUMMER)
        assertTrue(cues.any { it.instruction.contains("левой теневой", ignoreCase = true) })
        assertTrue(cues.any { it.instruction.contains("налево", ignoreCase = true) })

        val brief =
            ComfortNavigator.buildVoiceBrief(
                walk,
                SeasonMode.SUMMER,
                mapOf(ComfortPoiKind.WATER to 2),
            )
        assertTrue(brief.contains("72 процентов"))
        assertTrue(brief.contains("питьевая вода"))
    }

    @Test
    fun quietModePlansValidRouteOnRealBishkekGraph() {
        val objectsFile = java.io.File("src/main/assets/objects.bin")
        val graphFile = java.io.File("src/main/assets/graph.bin")
        val shadow = objectsFile.inputStream().use { Shadow.fromBinary(it) }
        val router = graphFile.inputStream().use { OfflineRouter.fromBinary(it) }
        val noon = java.time.Instant.parse("2026-06-21T07:00:00Z").epochSecond

        val quietWalks =
            router.plan(
                a = Point(74.6037, 42.8757),
                b = Point(74.5990, 42.8796),
                epoch = noon,
                shadow = shadow,
                quietMode = true,
            )
        assertTrue("Quiet mode must return valid routes", quietWalks.isNotEmpty())
        assertTrue("Quiet mode should explore alternate quiet paths", quietWalks.size >= 2)
    }
}
