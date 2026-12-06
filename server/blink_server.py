"""Lightweight realtime friends location server (Blink / Zenly style) for Comfort Path."""
from __future__ import annotations

import json
import math
import time
from collections import defaultdict
from typing import Any

from fastapi import FastAPI, WebSocket, WebSocketDisconnect
from pydantic import BaseModel, Field

app = FastAPI(title="Comfort Path Blink Server", version="1.0.0")

# In-memory rooms: room_code -> user_id -> presence dict
ROOMS: dict[str, dict[str, dict[str, Any]]] = defaultdict(dict)
# Active WebSocket connections: room_code -> user_id -> WebSocket
SOCKETS: dict[str, dict[str, WebSocket]] = defaultdict(dict)

PEER_TTL_SEC = 1800  # expire stale presence after 30 minutes
BLUR_CELL_LON = 0.0074
BLUR_CELL_LAT = 0.0054


class PresencePayload(BaseModel):
    user_id: str = Field(min_length=2, max_length=64)
    name: str = Field(min_length=1, max_length=40)
    color_hex: str = "#D94E28"
    lon: float
    lat: float
    speed_mps: float = 0.0
    activity: str = "STILL"
    battery_pct: int = Field(default=100, ge=0, le=100)
    ghost_mode: str = "PRECISE"  # PRECISE | BLURRED | FROZEN | INVISIBLE
    status_text: str = ""


class PingPayload(BaseModel):
    from_id: str
    from_name: str
    emoji: str = "👋"
    text: str = ""


def _sanitize_room(code: str) -> str:
    clean = "".join(ch for ch in code.upper() if ch.isalnum() or ch == "-")[:16]
    return clean or "BISHKEK"


def _apply_privacy(peer: dict[str, Any]) -> dict[str, Any] | None:
    mode = peer.get("ghost_mode", "PRECISE")
    if mode == "INVISIBLE":
        return None
    out = dict(peer)
    if mode == "BLURRED":
        out["lon"] = (math.floor(out["lon"] / BLUR_CELL_LON) + 0.5) * BLUR_CELL_LON
        out["lat"] = (math.floor(out["lat"] / BLUR_CELL_LAT) + 0.5) * BLUR_CELL_LAT
    return out


def _visible_peers(room: str) -> list[dict[str, Any]]:
    now = int(time.time())
    bucket = ROOMS[room]
    stale = [uid for uid, p in bucket.items() if now - p.get("updated_at", 0) > PEER_TTL_SEC]
    for uid in stale:
        bucket.pop(uid, None)
    visible: list[dict[str, Any]] = []
    for peer in bucket.values():
        sanitized = _apply_privacy(peer)
        if sanitized is not None:
            visible.append(sanitized)
    return visible


async def _broadcast(room: str, payload: dict[str, Any]) -> None:
    raw = json.dumps(payload, ensure_ascii=False)
    dead: list[str] = []
    for uid, ws in list(SOCKETS[room].items()):
        try:
            await ws.send_text(raw)
        except Exception:
            dead.append(uid)
    for uid in dead:
        SOCKETS[room].pop(uid, None)


@app.get("/health")
async def health() -> dict[str, Any]:
    return {"status": "ok", "rooms": len(ROOMS)}


@app.get("/v1/rooms/{code}/peers")
async def get_peers(code: str) -> dict[str, Any]:
    room = _sanitize_room(code)
    return {"room": room, "peers": _visible_peers(room)}


@app.post("/v1/rooms/{code}/presence")
async def post_presence(code: str, body: PresencePayload) -> dict[str, Any]:
    room = _sanitize_room(code)
    record = body.model_dump()
    record["updated_at"] = int(time.time())
    if record["ghost_mode"] == "INVISIBLE":
        ROOMS[room].pop(body.user_id, None)
    else:
        ROOMS[room][body.user_id] = record
    peers = _visible_peers(room)
    await _broadcast(room, {"type": "peers", "room": room, "peers": peers})
    return {"room": room, "peers": peers}


@app.post("/v1/rooms/{code}/ping")
async def send_ping(code: str, body: PingPayload) -> dict[str, Any]:
    room = _sanitize_room(code)
    event = {
        "type": "ping",
        "from_id": body.from_id,
        "from_name": body.from_name,
        "emoji": body.emoji,
        "text": body.text,
        "epoch": int(time.time()),
    }
    await _broadcast(room, event)
    return {"ok": True}


@app.websocket("/v1/ws/{code}/{user_id}")
async def room_ws(websocket: WebSocket, code: str, user_id: str) -> None:
    room = _sanitize_room(code)
    await websocket.accept()
    SOCKETS[room][user_id] = websocket
    await websocket.send_text(
        json.dumps({"type": "peers", "room": room, "peers": _visible_peers(room)}, ensure_ascii=False)
    )
    try:
        while True:
            raw = await websocket.receive_text()
            msg = json.loads(raw)
            kind = msg.get("type")
            if kind == "presence":
                mode = str(msg.get("ghost_mode", "PRECISE"))
                if mode == "INVISIBLE":
                    ROOMS[room].pop(user_id, None)
                else:
                    ROOMS[room][user_id] = {
                        "user_id": user_id,
                        "name": str(msg.get("name", "Друг"))[:40],
                        "color_hex": str(msg.get("color_hex", "#D94E28"))[:12],
                        "lon": float(msg.get("lon", 74.6037)),
                        "lat": float(msg.get("lat", 42.8757)),
                        "speed_mps": float(msg.get("speed_mps", 0.0)),
                        "activity": str(msg.get("activity", "STILL")),
                        "battery_pct": int(msg.get("battery_pct", 100)),
                        "ghost_mode": mode,
                        "status_text": str(msg.get("status_text", ""))[:80],
                        "updated_at": int(time.time()),
                    }
                await _broadcast(room, {"type": "peers", "room": room, "peers": _visible_peers(room)})
            elif kind == "ping":
                await _broadcast(
                    room,
                    {
                        "type": "ping",
                        "from_id": user_id,
                        "from_name": str(msg.get("from_name", "Друг"))[:40],
                        "emoji": str(msg.get("emoji", "👋"))[:8],
                        "text": str(msg.get("text", ""))[:80],
                        "epoch": int(time.time()),
                    },
                )
    except WebSocketDisconnect:
        pass
    finally:
        SOCKETS[room].pop(user_id, None)
