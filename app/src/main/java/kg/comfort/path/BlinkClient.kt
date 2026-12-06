package kg.comfort.path

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

enum class BlinkConnectionState(val label: String) {
    DISCONNECTED("Офлайн"),
    CONNECTING("Подключение…"),
    CONNECTED("В сети"),
    ERROR("Ошибка связи"),
}

data class BlinkProfile(
    val userId: String,
    val name: String = "Я",
    val roomCode: String = "BISH-42",
    val serverUrl: String = "",
    val ghostMode: GhostMode = GhostMode.PRECISE,
    val demoEnabled: Boolean = true,
)

class BlinkRealtimeClient(
    private val client: OkHttpClient,
    private val gson: Gson = Gson(),
) {
    private val _connectionState = MutableStateFlow(BlinkConnectionState.DISCONNECTED)
    val connectionState: StateFlow<BlinkConnectionState> = _connectionState.asStateFlow()

    private val _remotePeers = MutableStateFlow<List<FriendPin>>(emptyList())
    val remotePeers: StateFlow<List<FriendPin>> = _remotePeers.asStateFlow()

    private val _latestPing = MutableStateFlow<BlinkPing?>(null)
    val latestPing: StateFlow<BlinkPing?> = _latestPing.asStateFlow()

    private var socket: WebSocket? = null
    private var activeUserId: String = ""

    fun connect(serverUrl: String, roomCode: String, userId: String) {
        disconnect()
        val trimmed = serverUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            _connectionState.value = BlinkConnectionState.DISCONNECTED
            return
        }
        val wsBase =
            when {
                trimmed.startsWith("https://", ignoreCase = true) ->
                    "wss://" + trimmed.substring(8)
                trimmed.startsWith("http://", ignoreCase = true) ->
                    "ws://" + trimmed.substring(7)
                trimmed.startsWith("ws://", ignoreCase = true) ||
                    trimmed.startsWith("wss://", ignoreCase = true) -> trimmed
                else -> "wss://$trimmed"
            }
        val cleanRoom =
            roomCode.uppercase().filter { it.isLetterOrDigit() || it == '-' }.ifEmpty { "BISH-42" }
        val cleanUid = userId.filter { it.isLetterOrDigit() || it == '-' }.ifEmpty { "user" }
        activeUserId = cleanUid
        _connectionState.value = BlinkConnectionState.CONNECTING

        val req = Request.Builder().url("$wsBase/v1/ws/$cleanRoom/$cleanUid").build()
        socket =
            client.newWebSocket(
                req,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        _connectionState.value = BlinkConnectionState.CONNECTED
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleIncomingFrame(text)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                        _connectionState.value = BlinkConnectionState.DISCONNECTED
                    }

                    override fun onFailure(
                        webSocket: WebSocket,
                        t: Throwable,
                        response: Response?,
                    ) {
                        _connectionState.value = BlinkConnectionState.ERROR
                    }
                },
            )
    }

    fun sendPresence(
        name: String,
        point: Point,
        speedMps: Double,
        batteryPct: Int,
        ghostMode: GhostMode,
        frozenAnchor: Point?,
        statusText: String = "",
    ): Boolean {
        val ws = socket ?: return false
        val effectivePoint = BlinkEngine.applyGhostMode(point, ghostMode, frozenAnchor)
        val payload =
            if (effectivePoint == null) {
                mapOf("type" to "presence", "ghost_mode" to GhostMode.INVISIBLE.name)
            } else {
                mapOf(
                    "type" to "presence",
                    "name" to name.ifBlank { "Друг" },
                    "color_hex" to "#D94E28",
                    "lon" to effectivePoint.lon,
                    "lat" to effectivePoint.lat,
                    "speed_mps" to speedMps,
                    "activity" to BlinkEngine.inferActivity(speedMps).name,
                    "battery_pct" to batteryPct.coerceIn(0, 100),
                    "ghost_mode" to ghostMode.name,
                    "status_text" to statusText,
                )
            }
        return ws.send(gson.toJson(payload))
    }

    fun sendPing(fromName: String, emoji: String, text: String = ""): Boolean {
        val ws = socket ?: return false
        val payload =
            mapOf(
                "type" to "ping",
                "from_name" to fromName.ifBlank { "Друг" },
                "emoji" to emoji,
                "text" to text,
            )
        return ws.send(gson.toJson(payload))
    }

    fun disconnect() {
        runCatching { socket?.close(1000, "bye") }
        socket = null
        _connectionState.value = BlinkConnectionState.DISCONNECTED
        _remotePeers.value = emptyList()
    }

    internal fun handleIncomingFrame(raw: String) {
        runCatching {
            val obj = JsonParser.parseString(raw).asJsonObject
            when (obj.get("type")?.asString) {
                "peers" -> {
                    val arr = obj.getAsJsonArray("peers") ?: return
                    val out = ArrayList<FriendPin>(arr.size())
                    for (el in arr) {
                        val p = el.asJsonObject
                        val uid = p.get("user_id")?.asString ?: continue
                        if (uid == activeUserId) continue
                        val name = p.get("name")?.asString ?: "Друг"
                        val lon = p.get("lon")?.asDouble ?: continue
                        val lat = p.get("lat")?.asDouble ?: continue
                        val speed = p.get("speed_mps")?.asDouble ?: 0.0
                        val actStr = p.get("activity")?.asString ?: ""
                        val act =
                            FriendActivity.entries.find { it.name == actStr }
                                ?: BlinkEngine.inferActivity(speed)
                        val modeStr = p.get("ghost_mode")?.asString ?: ""
                        val mode =
                            GhostMode.entries.find { it.name == modeStr } ?: GhostMode.PRECISE
                        if (mode == GhostMode.INVISIBLE) continue
                        out.add(
                            FriendPin(
                                id = uid,
                                name = name,
                                initials = BlinkEngine.makeInitials(name),
                                colorHex = p.get("color_hex")?.asString ?: "#D94E28",
                                lon = lon,
                                lat = lat,
                                speedMps = speed,
                                activity = act,
                                batteryPct = (p.get("battery_pct")?.asInt ?: 100).coerceIn(0, 100),
                                ghostMode = mode,
                                statusText = p.get("status_text")?.asString.orEmpty(),
                                updatedAtEpoch = p.get("updated_at")?.asLong ?: 0L,
                                isDemo = false,
                            )
                        )
                    }
                    _remotePeers.value = out
                }
                "ping" -> {
                    val fromId = obj.get("from_id")?.asString ?: return
                    if (fromId == activeUserId) return
                    _latestPing.value =
                        BlinkPing(
                            fromId = fromId,
                            fromName = obj.get("from_name")?.asString ?: "Друг",
                            emoji = obj.get("emoji")?.asString ?: "👋",
                            text = obj.get("text")?.asString.orEmpty(),
                            epoch = obj.get("epoch")?.asLong ?: (System.currentTimeMillis() / 1000L),
                        )
                }
            }
        }
    }

    companion object {
        fun readBatteryPercent(context: Context): Int =
            runCatching {
                val bm = context.getSystemService(BatteryManager::class.java)
                bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.coerceIn(1, 100) ?: 100
            }.getOrDefault(100)

        @SuppressLint("MissingPermission")
        fun readLastKnownLocation(context: Context): Pair<Point, Double>? {
            val hasLoc =
                context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED ||
                    context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
                        PackageManager.PERMISSION_GRANTED
            if (!hasLoc) return null
            val lm = context.getSystemService(LocationManager::class.java) ?: return null
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            var best: Location? = null
            for (p in providers) {
                val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
                if (best == null || loc.time > best.time) best = loc
            }
            val found = best ?: return null
            return Point(found.longitude, found.latitude) to (if (found.hasSpeed()) found.speed.toDouble() else 0.0)
        }
    }
}
