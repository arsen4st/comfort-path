package kg.comfort.path

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun FriendsScreen(
    model: CityModel,
    bottomDockInset: Dp,
    onOpenMap: () -> Unit,
) {
    val tokens = LocalComfortTokens.current
    val ctx = LocalContext.current
    val profile = model.blinkProfile
    val connState by
        (model.repo.blinkClient?.connectionState?.collectAsStateWithLifecycle()
            ?: remember { mutableStateOf(BlinkConnectionState.DISCONNECTED) })
    val incomingPing by
        (model.repo.blinkClient?.latestPing?.collectAsStateWithLifecycle()
            ?: remember { mutableStateOf(null) })

    var showServerConfig by rememberSaveable { mutableStateOf(false) }
    var nameInput by remember(profile.name) { mutableStateOf(profile.name) }
    var roomInput by remember(profile.roomCode) { mutableStateOf(profile.roomCode) }
    var serverInput by remember(profile.serverUrl) { mutableStateOf(profile.serverUrl) }

    val friends = model.visibleFriends
    val mePoint = model.a.point

    Box(Modifier.fillMaxSize()) {
        AtmosphericBackdrop(Modifier.fillMaxSize())
        LazyColumn(
            modifier = Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 14.dp, bottom = bottomDockInset + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "friends-header") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Друзья · Blink",
                            style = MaterialTheme.typography.headlineMedium,
                            color = tokens.textPrimary,
                        )
                        Box(
                            modifier =
                                Modifier.clip(RoundedCornerShape(8.dp))
                                    .background(
                                        when (connState) {
                                            BlinkConnectionState.CONNECTED ->
                                                tokens.shadeAccent.copy(alpha = 0.22f)
                                            BlinkConnectionState.ERROR ->
                                                tokens.danger.copy(alpha = 0.22f)
                                            else -> tokens.paperRaised
                                        }
                                    )
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text =
                                    if (connState == BlinkConnectionState.CONNECTED) {
                                        "Комната ${profile.roomCode}"
                                    } else {
                                        connState.label
                                    },
                                style = MaterialTheme.typography.labelSmall,
                                color =
                                    if (connState == BlinkConnectionState.CONNECTED) {
                                        tokens.shadeAccent
                                    } else {
                                        tokens.textSecondary
                                    },
                            )
                        }
                    }
                    Text(
                        text = "Живые пины, Ghost Mode, встреча посередине в тени и пинги",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                    )
                }
            }

            if (incomingPing != null || model.blinkNotice.isNotBlank()) {
                item(key = "friends-notice") {
                    val text =
                        model.blinkNotice.ifBlank {
                            incomingPing?.let { "${it.emoji} ${it.fromName}: ${it.text.ifBlank { "пинг!" }}" }
                                .orEmpty()
                        }
                    EditorialPaperCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 12.dp,
                        raised = false,
                        accentBorder = tokens.ctaFill,
                        selected = true,
                    ) {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.textPrimary,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            // Ghost Mode & Map Visibility Card
            item(key = "ghost-mode-card") {
                EditorialPaperCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 16.dp,
                    raised = false,
                    cropMarks = true,
                    halftoneIntensity = 0.20f,
                    halftoneInk = tokens.shadeAccent,
                ) {
                    Column(
                        Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            GhostModeHalftoneBadge(mode = profile.ghostMode)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "Ghost Mode · ${profile.ghostMode.label}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = tokens.textPrimary,
                                )
                                Text(
                                    text = profile.ghostMode.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textSecondary,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            GhostMode.entries.forEach { mode ->
                                LiquidGlassChip(
                                    label = mode.label,
                                    selected = profile.ghostMode == mode,
                                    onClick = { model.selectGhostMode(mode, ctx) },
                                )
                            }
                        }

                        Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.hairline))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Показывать друзей на карте",
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.textPrimary,
                            )
                            Switch(
                                checked = model.showFriendsOnMap,
                                onCheckedChange = model::selectShowFriendsOnMap,
                                colors =
                                    SwitchDefaults.colors(
                                        checkedThumbColor = tokens.ctaInk,
                                        checkedTrackColor = tokens.ctaFill,
                                    ),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "Демо-круг (Бишкек)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.textPrimary,
                                )
                                Text(
                                    text = "3 друга в центре для проверки маршрутов и встречи",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textMuted,
                                )
                            }
                            Switch(
                                checked = profile.demoEnabled,
                                onCheckedChange = model::selectBlinkDemoEnabled,
                                colors =
                                    SwitchDefaults.colors(
                                        checkedThumbColor = tokens.ctaInk,
                                        checkedTrackColor = tokens.shadeAccent,
                                    ),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TextButton(onClick = { showServerConfig = !showServerConfig }) {
                                Text(
                                    text =
                                        if (showServerConfig) "Скрыть сервер"
                                        else "Сервер и комната (${profile.roomCode})",
                                    color = tokens.shadeAccent,
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(
                                onClick = {
                                    val share =
                                        Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(
                                                Intent.EXTRA_TEXT,
                                                "Подключайся к моей комнате в Comfort Path: код ${profile.roomCode}",
                                            )
                                        }
                                    runCatching {
                                        ctx.startActivity(
                                            Intent.createChooser(share, "Пригласить друга")
                                        )
                                    }
                                }
                            ) {
                                Text("Пригласить", color = tokens.ctaFill)
                            }
                        }

                        if (showServerConfig) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = nameInput,
                                    onValueChange = { nameInput = it },
                                    label = { Text("Ваше имя") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = roomInput,
                                    onValueChange = { roomInput = it.uppercase() },
                                    label = { Text("Код комнаты (например BISH-42)") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = serverInput,
                                    onValueChange = { serverInput = it },
                                    label = { Text("URL сервера (https://... или http://IP:8088)") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(Modifier.weight(1f)) {
                                        LiquidPrimaryButton(
                                            text =
                                                if (connState == BlinkConnectionState.CONNECTED) {
                                                    "Обновить геопозицию"
                                                } else {
                                                    "Подключиться"
                                                },
                                            onClick = {
                                                model.connectBlinkServer(
                                                    ctx = ctx,
                                                    name = nameInput,
                                                    roomCode = roomInput,
                                                    serverUrl = serverInput,
                                                )
                                            },
                                        )
                                    }
                                    if (connState == BlinkConnectionState.CONNECTED ||
                                        connState == BlinkConnectionState.CONNECTING
                                    ) {
                                        OutlinedButton(
                                            onClick = model::disconnectBlinkServer,
                                            modifier = Modifier.height(48.dp),
                                            shape = RoundedCornerShape(14.dp),
                                        ) {
                                            Text("Выйти", color = tokens.danger)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (friends.isEmpty()) {
                item(key = "friends-empty") {
                    EditorialPaperCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 14.dp,
                        raised = false,
                    ) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Пока никого нет в комнате",
                                style = MaterialTheme.typography.titleMedium,
                                color = tokens.textPrimary,
                            )
                            Text(
                                text =
                                    "Включите «Демо-круг (Бишкек)» выше или укажите URL своего сервера (server/blink_server.py) и отправьте код комнаты друзьям.",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.textSecondary,
                            )
                        }
                    }
                }
            } else {
                items(friends, key = { it.id }) { friend ->
                    FriendCard(
                        friend = friend,
                        distanceM = mePoint.distance(friend.toPoint()),
                        seasonMode = model.seasonMode,
                        onRouteToFriend = {
                            model.routeToFriend(friend)
                            onOpenMap()
                        },
                        onMeetInMiddle = {
                            model.routeToMeetFriend(friend)
                            onOpenMap()
                        },
                        onPing = { emoji -> model.sendBlinkPing(friend, emoji) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FriendCard(
    friend: FriendPin,
    distanceM: Double,
    seasonMode: SeasonMode,
    onRouteToFriend: () -> Unit,
    onMeetInMiddle: () -> Unit,
    onPing: (String) -> Unit,
) {
    val tokens = LocalComfortTokens.current
    val avatarColor =
        remember(friend.colorHex) {
            runCatching { Color(android.graphics.Color.parseColor(friend.colorHex)) }
                .getOrDefault(Color(0xFFD94E28))
        }
    EditorialPaperCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 14.dp,
        raised = false,
        halftoneIntensity = 0.22f,
        halftoneInk = avatarColor,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier.size(42.dp).clip(CircleShape).background(avatarColor),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = friend.initials,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFAF7F0),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = friend.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (friend.ghostMode == GhostMode.BLURRED || friend.ghostMode == GhostMode.FROZEN) {
                            Text(
                                text = "· ${friend.ghostMode.label}",
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.textMuted,
                            )
                        }
                    }
                    Text(
                        text =
                            "${BlinkEngine.formatSpeedOrActivity(friend)} · ${
                                BlinkEngine.formatDistance(distanceM)
                            } · Заряд ${friend.batteryPct}%",
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = tokens.textSecondary,
                    )
                    if (friend.statusText.isNotBlank()) {
                        Text(
                            text = friend.statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ActionPill(
                    label = if (seasonMode == SeasonMode.WINTER) "К другу (от ветра)" else "В тени к другу",
                    accent = tokens.shadeAccent,
                    onClick = onRouteToFriend,
                )
                ActionPill(
                    label = "Посередине",
                    accent = tokens.ctaFill,
                    onClick = onMeetInMiddle,
                )
                ActionPill(
                    label = "👋",
                    accent = tokens.textPrimary,
                    onClick = { onPing("👋") },
                )
                ActionPill(
                    label = "☕",
                    accent = tokens.textPrimary,
                    onClick = { onPing("☕") },
                )
            }
        }
    }
}

@Composable
private fun ActionPill(
    label: String,
    accent: Color,
    onClick: () -> Unit,
) {
    val tokens = LocalComfortTokens.current
    Box(
        modifier =
            Modifier.clip(RoundedCornerShape(10.dp))
                .background(tokens.paperRaised)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = accent,
            maxLines = 1,
        )
    }
}
