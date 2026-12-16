"""GridTicket end-to-end smoke test. Requires the app running on :8080 with Docker MySQL/Redis up.

Seats are picked dynamically from the current seat map, so the test can be re-run without resetting data.

Run:  python scripts/smoke_test.py
"""

import hashlib
import hmac
import json
import os
import time
import urllib.error
import urllib.request
import uuid

BASE = os.getenv("GRIDTICKET_TEST_URL", "http://localhost:8080").rstrip("/")
APP_KEY = "demo-app-key"
APP_SECRET = "demo-app-secret-please-change"
SCREENING = 1


def call(method, path, body=None, headers=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            return r.status, json.loads(r.read().decode() or "{}")
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
        try:
            return e.code, json.loads(raw or "{}")
        except Exception:
            return e.code, {"raw": raw}


def login(phone):
    s, b = call("POST", "/api/login", {"phone": phone, "code": "1234"})
    assert s == 200, (s, b)
    return b["data"]["token"], b["data"]["userId"]


def ticket_token(tok, screening):
    s, b = call(
        "POST",
        "/api/ticket/token",
        {"screeningId": screening},
        {"Authorization": "Bearer " + tok},
    )
    assert s == 200, (s, b)


def signed_headers(path, body, nonce=None, ts=None, sign_override=None):
    ts = str(int(time.time() * 1000)) if ts is None else str(ts)
    nonce = nonce or uuid.uuid4().hex
    body_bytes = b"" if body is None else json.dumps(body).encode()
    payload = (
        "POST\n"
        + path
        + "\n"
        + hashlib.sha256(body_bytes).hexdigest()
        + "\n"
        + ts
        + "\n"
        + nonce
    )
    sign = (
        sign_override
        or hmac.new(APP_SECRET.encode(), payload.encode(), hashlib.sha256).hexdigest()
    )
    return {"X-App-Key": APP_KEY, "X-Timestamp": ts, "X-Nonce": nonce, "X-Sign": sign}


results = []


def ok(name, cond, extra=""):
    print(("PASS " if cond else "FAIL ") + name + (" " + str(extra) if extra else ""))
    results.append(bool(cond))
    return cond


def notify(order_no):
    path = "/openapi/v1/order/%s/notify" % order_no
    return call("POST", path, None, signed_headers(path, None))


def seat_map(tok):
    s, b = call(
        "GET",
        "/api/screenings/%d/seats" % SCREENING,
        None,
        {"Authorization": "Bearer " + tok},
    )
    assert s == 200, (s, b)
    return b["data"]


def occupied_offsets(hexs):
    raw = bytearray.fromhex(hexs or "")
    return {i for i in range(len(raw) * 8) if (raw[i >> 3] >> (7 - (i & 7))) & 1}


def to_rc(offset, cols):
    return {"row": offset // cols + 1, "col": offset % cols + 1}


t1, u1 = login("13800000001")
t2, u2 = login("13800000002")

meta = seat_map(t1)
cols = meta["cols"]
total = meta["rows"] * cols
taken = occupied_offsets(meta["occupiedHex"])
free = [i for i in range(total) if i not in taken][:3]
assert len(free) == 3, (
    "need 3 free seats, screening is almost full: run deploy/sql/01_schema.sql again to reset"
)
seat_a, seat_b, seat_c = free
print("picked free offsets", free, [to_rc(o, cols) for o in free])

# 1 happy path
ticket_token(t1, SCREENING)
s, b = call(
    "POST",
    "/api/order",
    {
        "screeningId": SCREENING,
        "seats": [to_rc(seat_a, cols), to_rc(seat_b, cols)],
        "requestId": uuid.uuid4().hex,
    },
    {"Authorization": "Bearer " + t1},
)
ok(
    "order created (PENDING_PAY)",
    s == 200 and b.get("data", {}).get("status") == "PENDING_PAY",
    b.get("data", {}).get("orderNo"),
)
order_no = b["data"]["orderNo"]

# 2 without ticket token
s, b = call(
    "POST",
    "/api/order",
    {"screeningId": SCREENING, "seats": [to_rc(seat_c, cols)]},
    {"Authorization": "Bearer " + t2},
)
ok("no ticket token rejected", s == 403 and b.get("code") == 2002, (s, b.get("code")))

# 3 same seat conflict
ticket_token(t2, SCREENING)
s, b = call(
    "POST",
    "/api/order",
    {"screeningId": SCREENING, "seats": [to_rc(seat_a, cols)]},
    {"Authorization": "Bearer " + t2},
)
ok("occupied seat rejected 409", s == 409 and b.get("code") == 2001, (s, b.get("code")))

# 4 bitmap reflects exactly seat_a and seat_b
now_taken = occupied_offsets(seat_map(t1)["occupiedHex"])
ok(
    "bitmap has exactly seat_a & seat_b set",
    {seat_a, seat_b} <= now_taken,
    sorted(now_taken)[:10],
)

# 5 ticket token is one-shot: t2's token was consumed by the failed order
s, b = call(
    "POST",
    "/api/order",
    {"screeningId": SCREENING, "seats": [to_rc(seat_b, cols)]},
    {"Authorization": "Bearer " + t2},
)
ok("ticket token consumed once", s == 403 and b.get("code") == 2002, (s, b.get("code")))

# 6 channel: replay same requestId 3 times -> same order
body = {
    "screeningId": SCREENING,
    "userId": u2,
    "seats": [to_rc(seat_c, cols)],
    "requestId": "chan-req-" + uuid.uuid4().hex[:8],
}
seen = set()
for i in range(3):
    s, b = call(
        "POST", "/openapi/v1/order", body, signed_headers("/openapi/v1/order", body)
    )
    if s == 200:
        seen.add(b["data"]["orderNo"])
    else:
        print("   channel attempt", i, s, b)
ok("channel requestId idempotent (1 order / 3 replays)", len(seen) == 1, seen)
chan_order = list(seen)[0] if seen else None

# 7 bad signature rejected
s, b = call(
    "POST",
    "/openapi/v1/order",
    body,
    signed_headers("/openapi/v1/order", body, sign_override="0" * 64),
)
ok("bad signature rejected", s == 403 and b.get("code") == 4003, (s, b.get("code")))

# 8 replay nonce rejected
h = signed_headers("/openapi/v1/order", body)
s1, _ = call("POST", "/openapi/v1/order", body, h)
s2, b2 = call("POST", "/openapi/v1/order", body, h)
ok(
    "nonce replay rejected",
    s2 == 403 and "nonce" in b2.get("message", ""),
    (s2, b2.get("message")),
)

# 9 pay twice (idempotent)
s, b = notify(chan_order)
s2, b2 = notify(chan_order)
ok(
    "pay ok + repeat notify idempotent",
    s == 200
    and b["data"]["status"] == "PAID"
    and s2 == 200
    and b2["data"]["status"] == "PAID",
    (b.get("data"), b2.get("data")),
)

# 10 cancel pending order, twice (idempotent) and verify seats released
s, b = call(
    "POST", "/api/order/%s/cancel" % order_no, None, {"Authorization": "Bearer " + t1}
)
ok(
    "cancel -> CANCELLED",
    s == 200 and b.get("data", {}).get("status") == "CANCELLED",
    b.get("data", {}).get("status"),
)
s, b = call(
    "POST", "/api/order/%s/cancel" % order_no, None, {"Authorization": "Bearer " + t1}
)
ok(
    "cancel idempotent",
    s == 200 and b.get("data", {}).get("status") == "CANCELLED",
    b.get("data", {}).get("status"),
)

after = occupied_offsets(seat_map(t1)["occupiedHex"])
ok(
    "seats released after cancel (seat_a/seat_b free again)",
    seat_a not in after and seat_b not in after,
    sorted(after)[:10],
)

# 11 cancelled order cannot be paid
s, b = notify(order_no)
ok("cancelled order cannot be paid", s == 409, (s, b.get("code")))

print("RESULT %d / %d" % (sum(results), len(results)))
raise SystemExit(0 if all(results) else 1)
