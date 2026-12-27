#!/usr/bin/env python3
"""Standalone third-party channel simulator for GridTicket.

It is a separate process with its own HTTP endpoint, signs requests to GridTicket's
OpenAPI, keeps local order state in SQLite, and receives/verifies GridTicket callbacks.
Run:
    python channel-simulator/server.py
"""

from __future__ import annotations

import argparse
import contextlib
import hashlib
import hmac
import json
import os
import sqlite3
import time
import uuid
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import parse_qs, quote, urlparse
from urllib.request import Request, urlopen

SCRIPT_DIR = Path(__file__).resolve().parent
CONFIG: dict[str, object] = {}
CALLBACK_WINDOW_MILLIS = 5 * 60 * 1000


def now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds")


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sign(secret: str, method: str, path: str, body: bytes, timestamp: str, nonce: str) -> str:
    payload = f"{method}\n{path}\n{sha256_hex(body)}\n{timestamp}\n{nonce}"
    return hmac.new(secret.encode("utf-8"), payload.encode("utf-8"), hashlib.sha256).hexdigest()


@contextlib.contextmanager
def db():
    conn = sqlite3.connect(str(CONFIG["db"]), timeout=5)
    conn.row_factory = sqlite3.Row
    try:
        yield conn
        conn.commit()
    except Exception:
        conn.rollback()
        raise
    finally:
        conn.close()


def init_db() -> None:
    Path(CONFIG["db"]).parent.mkdir(parents=True, exist_ok=True)
    with db() as conn:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS orders (
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              order_no TEXT NOT NULL UNIQUE,
              request_id TEXT NOT NULL,
              screening_id INTEGER NOT NULL,
              user_id INTEGER NOT NULL,
              seats_json TEXT NOT NULL,
              status TEXT NOT NULL,
              amount REAL,
              refund_no TEXT,
              refund_amount REAL,
              fee REAL,
              create_time TEXT NOT NULL,
              update_time TEXT NOT NULL
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS callbacks (
              event_id TEXT PRIMARY KEY,
              event_type TEXT,
              order_no TEXT,
              payload TEXT NOT NULL,
              received_at TEXT NOT NULL
            )
            """
        )


def gridticket_call(method: str, path: str, body=None) -> tuple[int, dict]:
    raw = (
        b""
        if body is None
        else json.dumps(body, ensure_ascii=False).encode("utf-8")
    )
    timestamp = str(int(time.time() * 1000))
    nonce = uuid.uuid4().hex
    headers = {
        "X-App-Key": str(CONFIG["app_key"]),
        "X-Timestamp": timestamp,
        "X-Nonce": nonce,
        "X-Sign": sign(
            str(CONFIG["app_secret"]), method, path, raw, timestamp, nonce
        ),
    }
    if body is not None:
        headers["Content-Type"] = "application/json"
    request = Request(
        str(CONFIG["base"]).rstrip("/") + path,
        data=raw if body is not None else None,
        method=method,
        headers=headers,
    )
    try:
        with urlopen(request, timeout=15) as response:
            data = response.read().decode("utf-8", "replace")
            return response.status, json.loads(data or "{}")
    except HTTPError as error:
        data = error.read().decode("utf-8", "replace")
        try:
            return error.code, json.loads(data or "{}")
        except Exception:
            return error.code, {"raw": data}


def order_row(row) -> dict:
    return {
        "orderNo": row["order_no"],
        "requestId": row["request_id"],
        "screeningId": row["screening_id"],
        "userId": row["user_id"],
        "seats": json.loads(row["seats_json"]),
        "status": row["status"],
        "amount": row["amount"],
        "refundNo": row["refund_no"],
        "refundAmount": row["refund_amount"],
        "fee": row["fee"],
        "createTime": row["create_time"],
        "updateTime": row["update_time"],
    }


def find_order(order_no: str) -> dict | None:
    with db() as conn:
        row = conn.execute(
            "SELECT * FROM orders WHERE order_no = ?", (order_no,)
        ).fetchone()
        return order_row(row) if row else None


class Handler(BaseHTTPRequestHandler):
    server_version = "GridTicketChannelSimulator/1.0"

    def log_message(self, fmt: str, *args) -> None:
        print(f"[{now_iso()}] {self.address_string()} {fmt % args}", flush=True)

    def _read_body(self) -> bytes:
        length = int(self.headers.get("Content-Length") or "0")
        return self.rfile.read(length) if length > 0 else b""

    def _json(self, status: int, payload: object) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path
        query = parse_qs(parsed.query)

        if path == "/sim/health":
            self._json(
                200,
                {
                    "status": "ok",
                    "channelCode": CONFIG["channel_code"],
                    "appKey": CONFIG["app_key"],
                    "notifyUrl": f"{str(CONFIG['public_base']).rstrip('/')}/channel/notify",
                    "gridticket": CONFIG["base"],
                },
            )
            return
        if path == "/sim/config":
            self._json(
                200,
                {
                    "channelCode": CONFIG["channel_code"],
                    "appKey": CONFIG["app_key"],
                    "notifyUrl": f"{str(CONFIG['public_base']).rstrip('/')}/channel/notify",
                    "gridticket": CONFIG["base"],
                },
            )
            return
        if path == "/sim/orders":
            with db() as conn:
                rows = conn.execute(
                    "SELECT * FROM orders ORDER BY id DESC LIMIT 100"
                ).fetchall()
            self._json(200, {"orders": [order_row(r) for r in rows]})
            return
        if path.startswith("/sim/orders/"):
            order_no = path[len("/sim/orders/") :]
            order = find_order(order_no)
            if order is None:
                self._json(404, {"error": "order_not_found"})
            else:
                self._json(200, order)
            return
        if path == "/sim/callbacks":
            with db() as conn:
                rows = conn.execute(
                    "SELECT event_id, event_type, order_no, payload, received_at "
                    "FROM callbacks ORDER BY received_at DESC LIMIT 100"
                ).fetchall()
            events = []
            for row in rows:
                item = {
                    "eventId": row["event_id"],
                    "eventType": row["event_type"],
                    "orderNo": row["order_no"],
                    "receivedAt": row["received_at"],
                }
                try:
                    item["payload"] = json.loads(row["payload"])
                except Exception:
                    item["payload"] = row["payload"]
                events.append(item)
            self._json(200, {"callbacks": events})
            return
        if path == "/sim/seats":
            values = query.get("screeningId") or []
            if not values:
                self._json(400, {"error": "screeningId_required"})
                return
            status, response = gridticket_call(
                "GET", f"/openapi/v1/screening/{values[0]}/seats"
            )
            self._json(status, response)
            return
        self._json(200, {"service": "GridTicket channel simulator", "endpoints": [
            "GET /sim/health",
            "GET /sim/config",
            "GET /sim/seats?screeningId=...",
            "POST /sim/orders",
            "GET /sim/orders",
            "GET /sim/orders/{orderNo}",
            "POST /sim/orders/{orderNo}/pay",
            "POST /sim/orders/{orderNo}/refund",
            "GET /sim/callbacks",
            "POST /channel/notify  (GridTicket callback receiver)",
        ]})

    def do_POST(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path
        raw = self._read_body()

        if path == "/channel/notify":
            self._handle_callback(raw)
            return

        try:
            body = json.loads(raw.decode("utf-8")) if raw else {}
        except Exception:
            self._json(400, {"error": "invalid_json"})
            return

        if path == "/sim/orders":
            self._create_order(body)
            return
        if path.startswith("/sim/orders/") and path.endswith("/pay"):
            order_no = path[len("/sim/orders/") : -len("/pay")]
            self._pay_order(order_no)
            return
        if path.startswith("/sim/orders/") and path.endswith("/refund"):
            order_no = path[len("/sim/orders/") : -len("/refund")]
            self._refund_order(order_no, body)
            return
        self._json(404, {"error": "not_found"})

    def _create_order(self, body: dict) -> None:
        screening_id = body.get("screeningId")
        seats = body.get("seats")
        if not screening_id or not seats:
            self._json(400, {"error": "screeningId_and_seats_required"})
            return
        user_id = int(body.get("userId") or 2)
        request_id = str(body.get("requestId") or uuid.uuid4().hex)
        payload = {
            "screeningId": int(screening_id),
            "seats": seats,
            "requestId": request_id,
            "userId": user_id,
        }
        status, response = gridticket_call("POST", "/openapi/v1/order", payload)
        if status != 200 or response.get("code") != 0:
            self._json(status, response)
            return
        data = response["data"]
        order_no = data["orderNo"]
        timestamp = now_iso()
        with db() as conn:
            existing = conn.execute(
                "SELECT id FROM orders WHERE order_no = ?", (order_no,)
            ).fetchone()
            if existing:
                conn.execute(
                    "UPDATE orders SET status=?, amount=?, update_time=? WHERE order_no=?",
                    (data["status"], data.get("amount"), timestamp, order_no),
                )
            else:
                conn.execute(
                    """
                    INSERT INTO orders(order_no, request_id, screening_id, user_id, seats_json,
                                       status, amount, create_time, update_time)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        order_no,
                        request_id,
                        int(screening_id),
                        user_id,
                        json.dumps(seats, ensure_ascii=False),
                        data["status"],
                        data.get("amount"),
                        timestamp,
                        timestamp,
                    ),
                )
        self._json(
            201,
            {
                "orderNo": order_no,
                "status": data["status"],
                "amount": data.get("amount"),
                "requestId": request_id,
                "gridticket": response,
            },
        )

    def _pay_order(self, order_no: str) -> None:
        if find_order(order_no) is None:
            self._json(404, {"error": "order_not_found"})
            return
        path = f"/openapi/v1/order/{quote(order_no)}/notify"
        status, response = gridticket_call("POST", path)
        if status == 200 and response.get("code") == 0:
            with db() as conn:
                conn.execute(
                    "UPDATE orders SET status=?, update_time=? WHERE order_no=?",
                    (response["data"]["status"], now_iso(), order_no),
                )
        self._json(status, response)

    def _refund_order(self, order_no: str, body: dict) -> None:
        if find_order(order_no) is None:
            self._json(404, {"error": "order_not_found"})
            return
        request_id = str(body.get("requestId") or uuid.uuid4().hex)
        payload = {
            "requestId": request_id,
            "reason": str(body.get("reason") or "channel simulator refund"),
        }
        path = f"/openapi/v1/order/{quote(order_no)}/refund"
        status, response = gridticket_call("POST", path, payload)
        if status == 200 and response.get("code") == 0:
            data = response["data"]
            with db() as conn:
                conn.execute(
                    """
                    UPDATE orders
                    SET status=?, refund_no=?, refund_amount=?, fee=?, update_time=?
                    WHERE order_no=?
                    """,
                    (
                        data["status"],
                        data["refundNo"],
                        data.get("refundAmount"),
                        data.get("fee"),
                        now_iso(),
                        order_no,
                    ),
                )
            self._json(
                200,
                {
                    "orderNo": order_no,
                    "requestId": request_id,
                    "refund": data,
                    "status": data["status"],
                },
            )
            return
        self._json(status, response)

    def _handle_callback(self, raw: bytes) -> None:
        app_key = self.headers.get("X-App-Key")
        event_id = self.headers.get("X-Event-Id")
        timestamp = self.headers.get("X-Timestamp")
        nonce = self.headers.get("X-Nonce")
        signature = self.headers.get("X-Sign")
        if not all([app_key, event_id, timestamp, nonce, signature]):
            self._json(403, {"error": "missing_signature_headers"})
            return
        if app_key != str(CONFIG["app_key"]):
            self._json(403, {"error": "unknown_app_key"})
            return
        try:
            ts = int(timestamp)
            if abs(int(time.time() * 1000) - ts) > CALLBACK_WINDOW_MILLIS:
                self._json(403, {"error": "timestamp_expired"})
                return
            expected = sign(
                str(CONFIG["app_secret"]),
                "POST",
                "/channel/notify",
                raw,
                timestamp,
                nonce,
            )
            if not hmac.compare_digest(expected, signature.lower()):
                self._json(403, {"error": "bad_signature"})
                return
            event = json.loads(raw.decode("utf-8"))
            if event.get("eventId") != event_id:
                self._json(400, {"error": "event_id_mismatch"})
                return
        except Exception:
            self._json(403, {"error": "invalid_callback"})
            return

        with db() as conn:
            existing = conn.execute(
                "SELECT event_id FROM callbacks WHERE event_id = ?", (event_id,)
            ).fetchone()
            if existing:
                self._json(200, {"received": True, "duplicate": True})
                return
            conn.execute(
                """
                INSERT INTO callbacks(event_id, event_type, order_no, payload, received_at)
                VALUES (?, ?, ?, ?, ?)
                """,
                (
                    event_id,
                    event.get("eventType"),
                    event.get("orderNo"),
                    raw.decode("utf-8"),
                    now_iso(),
                ),
            )
        self._json(200, {"received": True, "duplicate": False})


def main() -> None:
    parser = argparse.ArgumentParser(description="GridTicket channel simulator")
    parser.add_argument("--port", type=int, default=int(os.getenv("SIM_PORT", "8090")))
    parser.add_argument("--host", default=os.getenv("SIM_HOST", "0.0.0.0"))
    parser.add_argument(
        "--gridticket",
        default=os.getenv("GRIDTICKET_BASE", "http://localhost:8080"),
    )
    parser.add_argument("--app-key", default=os.getenv("CHANNEL_APP_KEY", "sim-app-key"))
    parser.add_argument(
        "--app-secret",
        default=os.getenv("CHANNEL_APP_SECRET", "sim-app-secret-change-me"),
    )
    parser.add_argument(
        "--channel-code", default=os.getenv("CHANNEL_CODE", "OTA_SIM")
    )
    parser.add_argument(
        "--public-base", default=os.getenv("SIM_PUBLIC_BASE", "http://localhost:8090")
    )
    parser.add_argument(
        "--db", default=os.getenv("SIM_DB_PATH", str(SCRIPT_DIR / "data" / "simulator.db"))
    )
    args = parser.parse_args()
    CONFIG.update(
        {
            "port": args.port,
            "base": args.gridticket.rstrip("/"),
            "app_key": args.app_key,
            "app_secret": args.app_secret,
            "channel_code": args.channel_code,
            "public_base": args.public_base.rstrip("/"),
            "db": args.db,
        }
    )
    init_db()
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    print(
        f"Channel simulator listening on http://{args.host}:{args.port} "
        f"(channel={args.channel_code}, gridticket={CONFIG['base']})",
        flush=True,
    )
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("Stopping channel simulator...", flush=True)
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
