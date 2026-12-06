package kg.comfort.path

import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class BlinkEngineTest {
    @Test
    fun ghostModeTransformsCoordinatesAccurately() {
        val exact = Point(74.6037, 42.8757)
        val anchor = Point(74.5990, 42.8796)

        assertEquals(exact, BlinkEngine.applyGhostMode(exact, GhostMode.PRECISE, anchor))

        val blurred = BlinkEngine.applyGhostMode(exact, GhostMode.BLURRED, anchor)
        assertNotNull(blurred)
        assertNotEquals("Blurred point should not leak exact coordinates", exact, blurred)
        assertTrue("Blurred point should stay within ~500m of user", exact.distance(blurred!!) < 500.0)
        // Deterministic cell snapping for nearby points in same cell
        val blurredAgain = BlinkEngine.applyGhostMode(exact, GhostMode.BLURRED, anchor)
        assertEquals(blurred, blurredAgain)

        assertEquals(anchor, BlinkEngine.applyGhostMode(exact, GhostMode.FROZEN, anchor))
        assertNull(BlinkEngine.applyGhostMode(exact, GhostMode.INVISIBLE, anchor))
    }

    @Test
    fun inferActivityMapsSpeedBands() {
        assertEquals(FriendActivity.STILL, BlinkEngine.inferActivity(0.1))
        assertEquals(FriendActivity.WALK, BlinkEngine.inferActivity(1.4))
        assertEquals(FriendActivity.RUN, BlinkEngine.inferActivity(3.2))
        assertEquals(FriendActivity.RIDE, BlinkEngine.inferActivity(6.5))
        assertEquals(FriendActivity.DRIVE, BlinkEngine.inferActivity(15.0))
    }

    @Test
    fun findShadedMidpointReturnsFairMeetingSpotOnRealBishkekData() {
        val objectsFile = java.io.File("src/main/assets/objects.bin")
        val shadow = objectsFile.inputStream().use { Shadow.fromBinary(it) }
        val me = Point(74.5990, 42.8796) // Panfilov Park
        val friend = Point(74.6084, 42.8776) // Oak Park
        val noon = java.time.Instant.parse("2026-06-21T07:00:00Z").epochSecond

        val spot = BlinkEngine.findShadedMidpoint(me, friend, shadow, noon, personHeightM = 1.90)
        assertTrue("Meet spot must be inside Bishkek coverage", spot.point.inside())
        assertTrue("Meet spot should be reasonably close to both friends", spot.distanceFromMeM < 900.0)
        assertTrue("Meet spot should be reasonably close to friend", spot.distanceFromFriendM < 900.0)
        assertTrue("Shade score must be in 0..1", spot.shadeScore in 0.0..1.0)
    }

    @Test
    fun realtimeClientParsesPeersAndPingsAndFiltersInvisible() {
        val client = BlinkRealtimeClient(OkHttpClient())
        val peersFrame =
            """
            {
              "type": "peers",
              "room": "BISH-42",
              "peers": [
                {
                  "user_id": "u-friend-1",
                  "name": "Айбек Токтогулов",
                  "color_hex": "#27533B",
                  "lon": 74.6084,
                  "lat": 42.8776,
                  "speed_mps": 3.4,
                  "activity": "RUN",
                  "battery_pct": 82,
                  "ghost_mode": "PRECISE",
                  "status_text": "Бегу в парк",
                  "updated_at": 1700000100
                },
                {
                  "user_id": "u-hidden",
                  "name": "Скрытый",
                  "lon": 74.60,
                  "lat": 42.87,
                  "ghost_mode": "INVISIBLE"
                }
              ]
            }
            """.trimIndent()
        client.handleIncomingFrame(peersFrame)
        val peers = client.remotePeers.value
        assertEquals(1, peers.size)
        val f = peers.single()
        assertEquals("Айбек Токтогулов", f.name)
        assertEquals("АТ", f.initials)
        assertEquals(FriendActivity.RUN, f.activity)
        assertEquals(82, f.batteryPct)

        val pingFrame =
            """{"type":"ping","from_id":"u-friend-1","from_name":"Айбек","emoji":"☕","text":"Кофе?","epoch":1700000200}"""
        client.handleIncomingFrame(pingFrame)
        val ping = client.latestPing.value
        assertNotNull(ping)
        assertEquals("☕", ping!!.emoji)
        assertEquals("Кофе?", ping.text)
    }
}
