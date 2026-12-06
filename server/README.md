# Comfort Path · Blink Realtime Server

Лёгкий сервер реального времени (FastAPI + WebSocket) для обмена геопозицией, активностью, зарядом батареи, режимом Ghost Mode и эмодзи-пингами между друзьями по коду комнаты.

## Быстрый запуск локально (или на VPS / Render / Railway)

```bash
pip install -r requirements.txt
uvicorn blink_server:app --host 0.0.0.0 --port 8088
```

Затем в приложении Comfort Path откройте вкладку **Друзья → Сервер реального времени**, введите URL сервера (например, `http://192.168.1.10:8088` или ваш домен `https://blink.example.com`) и общий код комнаты (например, `BISH-42`).
