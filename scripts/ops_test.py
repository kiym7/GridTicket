"""Ops tests: DB-driven order expiry, refund ledger, and three-way reconciliation.

Uses demo data. For isolated runs, override GRIDTICKET_TEST_URL, GRIDTICKET_TEST_MYSQL
and GRIDTICKET_TEST_REDIS to point at a separate app and its containers.

Run:  python scripts/ops_test.py
"""

import hashlib
import hmac
import json
import os
import subprocess
import time
import urllib.error
import urllib.request
import uuid

BASE = os.getenv("GRIDTICKET_TEST_URL", "http://localhost:8080").rstrip("/")
APP_KEY = "demo-app-key"
APP_SECRET = "demo-app-secret-please-change"
SCREENING = int(os.getenv("GRIDTICKET_TEST_SCREENING", "1"))
results = []


def call(method, path, body=None, headers=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode() or "{}")
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
        try:
            return e.code, json.loads(raw or "{}")
        except Exception:
            return e.code, {"raw": raw}


def ok(name, cond, extra=""):
    print(("PASS " if cond else "FAIL ") + name + (" " + str(extra) if extra else ""))
    results.append(bool(cond))
    return cond


def redis(*args):
    return subprocess.check_output(
        [
            "docker",
            "exec",
            os.getenv("GRIDTICKET_TEST_REDIS", "gridticket-redis"),
            "redis-cli",
            *map(str, args),
        ],
        text=True,
    ).strip()


def mysql(sql):
    return subprocess.check_output(
        [
            "docker",
            "exec",
            os.getenv("GRIDTICKET_TEST_MYSQL", "gridticket-mysql"),
            "mysql",
            "-uroot",
            "-proot123456",
            "--default-character-set=utf8mb4",
            "-N",
            "gridticket",
            "-e",
            sql,
        ],
        text=True,
    ).strip()


def signed(path, body):
    ts = str(int(time.time() * 1000))
    nonce = uuid.uuid4().hex
    raw = b"" if body is None else json.dumps(body).encode()
    payload = (
        "POST\n"
        + path
        + "\n"
        + hashlib.sha256(raw).hexdigest()
        + "\n"
        + ts
        + "\n"
        + nonce
    )
    sign = hmac.new(APP_SECRET.encode(), payload.encode(), hashlib.sha256).hexdigest()
    return {"X-App-Key": APP_KEY, "X-Timestamp": ts, "X-Nonce": nonce, "X-Sign": sign}


def login(phone):
    s, b = call("POST", "/api/login", {"phone": phone, "code": "1234"})
    assert s == 200, (s, b)
    return b["data"]["token"]


def occupied_offsets(hexs):
    raw = bytearray.fromhex(hexs or "")
    return {i for i in range(len(raw) * 8) if (raw[i >> 3] >> (7 - (i & 7))) & 1}


def seat_map(tok):
    s, b = call(
        "GET",
        "/api/screenings/%d/seats" % SCREENING,
        None,
        {"Authorization": "Bearer " + tok},
    )
    assert s == 200, (s, b)
    return b["data"]


def to_rc(offset, cols):
    return {"row": offset // cols + 1, "col": offset % cols + 1}


tok = login("13800000001")
meta = seat_map(tok)
cols = meta["cols"]
taken = occupied_offsets(meta["occupiedHex"])
free = [i for i in range(meta["rows"] * cols) if i not in taken][:3]
seat_a, seat_b, seat_c = free
print("free offsets picked:", free)

# ---------- 1) order auto-expire ----------
s, b = call(
    "POST",
    "/api/order",
    {
        "screeningId": SCREENING,
        "seats": [to_rc(seat_a, cols)],
        "requestId": uuid.uuid4().hex,
    },
    {"Authorization": "Bearer " + tok},
)
assert s == 200, b
order_no = b["data"]["orderNo"]
print("created order", order_no)

# Move the authoritative deadline into the past; the DB poller handles the rest.
mysql(
    "update ticket_order set expire_at=NOW()-INTERVAL 1 SECOND where order_no='%s'"
    % order_no
)
time.sleep(3)
s, b = call("GET", "/api/order/" + order_no, None, {"Authorization": "Bearer " + tok})
ok(
    "expired order becomes EXPIRED",
    s == 200 and b["data"]["status"] == "EXPIRED",
    b.get("data", {}).get("status"),
)
after = occupied_offsets(seat_map(tok)["occupiedHex"])
ok("expire released the seat", seat_a not in after, sorted(after)[:10])

# ---------- 1b) refund ledger and finance summary ----------
s, b = call(
    "POST",
    "/api/order",
    {
        "screeningId": SCREENING,
        "seats": [to_rc(seat_a, cols)],
        "requestId": uuid.uuid4().hex,
    },
    {"Authorization": "Bearer " + tok},
)
assert s == 200, (s, b)
refund_order_no = b["data"]["orderNo"]
s, b = call(
    "POST", "/api/order/%s/pay" % refund_order_no, None, {"Authorization": "Bearer " + tok}
)
assert s == 200 and b["data"]["status"] == "PAID", (s, b)
s, b = call(
    "POST", "/api/order/%s/refund" % refund_order_no, {}, {"Authorization": "Bearer " + tok}
)
ok(
    "paid order refunded",
    s == 200 and b.get("data", {}).get("status") == "REFUNDED",
    b.get("data"),
)
refund_row_count = mysql(
    "select count(*) from refund_order where order_no='%s'" % refund_order_no
)
ok("refund ledger row written", refund_row_count == "1", refund_row_count)
after = occupied_offsets(seat_map(tok)["occupiedHex"])
ok("refund released the seat", seat_a not in after, sorted(after)[:10])
s, b = call("GET", "/internal/finance/summary")
ok(
    "finance summary includes refund",
    s == 200
    and b.get("data", {}).get("refundCount", 0) >= 1
    and "feeAmount" in b.get("data", {}),
    b.get("data"),
)

# ---------- 2) reconcile: ORPHAN_SEAT (bitmap set, no order row) ----------
body = {
    "screeningId": SCREENING,
    "userId": 1,
    "seats": [to_rc(seat_b, cols)],
    "requestId": "ops-" + uuid.uuid4().hex,
}
s, b = call("POST", "/openapi/v1/order", body, signed("/openapi/v1/order", body))
assert s == 200, (s, b)
orphan_order = b["data"]["orderNo"]
mysql(
    "delete from seat_occupy_log where order_no='%s'; delete from ticket_order where order_no='%s';"
    % (orphan_order, orphan_order)
)
print("deleted order row (bitmap still set):", orphan_order)

s, b = call("POST", "/internal/reconcile/run")
ok(
    "reconcile found ORPHAN_SEAT",
    s == 200 and b["data"].get("ORPHAN_SEAT", 0) >= 1,
    b.get("data"),
)
after = occupied_offsets(seat_map(tok)["occupiedHex"])
ok("reconcile kept unverified reservation", seat_b in after, sorted(after)[:10])

# ---------- 3) reconcile: LOST_SEAT (PAID order, bit cleared) ----------
body = {
    "screeningId": SCREENING,
    "userId": 2,
    "seats": [to_rc(seat_c, cols)],
    "requestId": "ops-" + uuid.uuid4().hex,
}
s, b = call("POST", "/openapi/v1/order", body, signed("/openapi/v1/order", body))
assert s == 200, (s, b)
paid_order = b["data"]["orderNo"]
path = "/openapi/v1/order/%s/notify" % paid_order
s, b = call("POST", path, None, signed(path, None))
assert s == 200 and b["data"]["status"] == "PAID", b
redis("BITFIELD", "seat:map:%d" % SCREENING, "SET", "u1", seat_c, 0)
print("cleared bitmap bit of paid order:", paid_order, "offset", seat_c)

s, b = call("POST", "/internal/reconcile/run")
ok(
    "reconcile found LOST_SEAT",
    s == 200 and b["data"].get("LOST_SEAT", 0) >= 1,
    b.get("data"),
)
after = occupied_offsets(seat_map(tok)["occupiedHex"])
ok("reconcile re-marked the paid seat", seat_c in after, sorted(after)[:10])

# ---------- 4) stats ----------
s, b = call("GET", "/internal/stats")
ok(
    "stats endpoint returns counters",
    s == 200 and "occupyOk" in b.get("data", {}),
    b.get("data"),
)

print("RESULT %d / %d" % (sum(results), len(results)))
raise SystemExit(0 if all(results) else 1)
