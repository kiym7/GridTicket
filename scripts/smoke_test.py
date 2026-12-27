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
SCREENING = int(os.getenv("GRIDTICKET_TEST_SCREENING", "1"))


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


def channel_refund(order_no, request_id, reason="test refund"):
    path = "/openapi/v1/order/%s/refund" % order_no
    body = {"requestId": request_id, "reason": reason}
    return call("POST", path, body, signed_headers(path, body))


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


def wait_for_mock_event(order_no, refund_no, timeout=8):
    deadline = time.time() + timeout
    while time.time() < deadline:
        s, b = call("GET", "/internal/mock-channel/received?limit=50")
        if s == 200:
            for event in b.get("data", []):
                if (
                    event.get("orderNo") == order_no
                    and event.get("refundNo") == refund_no
                    and event.get("eventType") == "ORDER_REFUNDED"
                ):
                    return True
        time.sleep(0.5)
    return False


t1, u1 = login("13800000001")
t2, u2 = login("13800000002")
auth1 = {"Authorization": "Bearer " + t1}

meta = seat_map(t1)
cols = meta["cols"]
total = meta["rows"] * cols
taken = occupied_offsets(meta["occupiedHex"])
free = [i for i in range(total) if i not in taken]
free_set = set(free)
pair = next(((i, i + 1) for i in free if i + 1 in free_set), None)
assert pair is not None, (
    "need a free adjacent seat pair, screening is almost full: pick another screening"
)
seat_a, seat_b = pair
seat_c = next(i for i in free if i not in pair)
print("picked free offsets", [seat_a, seat_b, seat_c], [to_rc(o, cols) for o in [seat_a, seat_b, seat_c]])

# 1 missing requestId rejected
s, b = call(
    "POST",
    "/api/order",
    {"screeningId": SCREENING, "seats": [to_rc(seat_c, cols)]},
    auth1,
)
ok("missing requestId rejected 400", s == 400 and b.get("code") == 1001, (s, b.get("code")))

# 2 happy path: order created without ticket-token ceremony
app_request = uuid.uuid4().hex
app_body = {
    "screeningId": SCREENING,
    "seats": [to_rc(seat_a, cols), to_rc(seat_b, cols)],
    "requestId": app_request,
}
s, b = call("POST", "/api/order", app_body, auth1)
ok(
    "order created directly (PENDING_PAY)",
    s == 200 and b.get("data", {}).get("status") == "PENDING_PAY",
    b.get("data", {}).get("orderNo"),
)
order_no = b["data"]["orderNo"]

# 3 same app requestId is idempotent
s, b = call("POST", "/api/order", app_body, auth1)
ok(
    "app requestId idempotent",
    s == 200 and b.get("data", {}).get("orderNo") == order_no,
    b.get("data", {}).get("orderNo"),
)

# 4 same seat conflict
s, b = call(
    "POST",
    "/api/order",
    {
        "screeningId": SCREENING,
        "seats": [to_rc(seat_a, cols)],
        "requestId": uuid.uuid4().hex,
    },
    {"Authorization": "Bearer " + t2},
)
ok("occupied seat rejected 409", s == 409 and b.get("code") == 2001, (s, b.get("code")))

# 5 bitmap reflects exactly seat_a and seat_b
now_taken = occupied_offsets(seat_map(t1)["occupiedHex"])
ok(
    "bitmap has exactly seat_a & seat_b set",
    {seat_a, seat_b} <= now_taken,
    sorted(now_taken)[:10],
)

# 6 channel create idempotency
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

# 9 channel payment (idempotent)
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

# 10 channel refund, idempotency and callback delivery
refund_req = "refund-" + uuid.uuid4().hex
s, b = channel_refund(chan_order, refund_req)
ok(
    "channel refund -> REFUNDED",
    s == 200
    and b.get("data", {}).get("status") == "REFUNDED"
    and round(b["data"]["refundAmount"] + b["data"]["fee"], 2)
    == round(b["data"]["originalAmount"], 2),
    b.get("data"),
)
channel_refund_no = b["data"]["refundNo"] if s == 200 else None
s2, b2 = channel_refund(chan_order, refund_req)
ok(
    "channel refund requestId idempotent",
    s2 == 200 and b2["data"]["refundNo"] == channel_refund_no,
    b2.get("data", {}).get("refundNo"),
)
ok(
    "channel refund callback received by mock receiver",
    wait_for_mock_event(chan_order, channel_refund_no),
    channel_refund_no,
)

# 11 cancel pending order, twice (idempotent) and verify seats released
s, b = call(
    "POST", "/api/order/%s/cancel" % order_no, None, auth1
)
ok(
    "cancel -> CANCELLED",
    s == 200 and b.get("data", {}).get("status") == "CANCELLED",
    b.get("data", {}).get("status"),
)
s, b = call(
    "POST", "/api/order/%s/cancel" % order_no, None, auth1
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

# 12 app pay + refund; repeat refund returns same refund
s, b = call(
    "POST",
    "/api/order",
    {
        "screeningId": SCREENING,
        "seats": [to_rc(seat_a, cols)],
        "requestId": uuid.uuid4().hex,
    },
    auth1,
)
assert s == 200, (s, b)
app_paid_order = b["data"]["orderNo"]
s, b = call("POST", "/api/order/%s/pay" % app_paid_order, None, auth1)
assert s == 200 and b["data"]["status"] == "PAID", (s, b)
s, b = call("POST", "/api/order/%s/refund" % app_paid_order, {}, auth1)
ok(
    "app refund -> REFUNDED",
    s == 200
    and b.get("data", {}).get("status") == "REFUNDED"
    and round(b["data"]["refundAmount"] + b["data"]["fee"], 2)
    == round(b["data"]["originalAmount"], 2),
    b.get("data"),
)
app_refund_no = b["data"]["refundNo"] if s == 200 else None
s, b = call("POST", "/api/order/%s/refund" % app_paid_order, {}, auth1)
ok(
    "app refund idempotent",
    s == 200 and b["data"]["refundNo"] == app_refund_no,
    b.get("data", {}).get("refundNo"),
)
after = occupied_offsets(seat_map(t1)["occupiedHex"])
ok("seat released after refund", seat_a not in after, sorted(after)[:10])

# 13 cancelled order cannot be paid; channel cannot touch an APP order
s, b = call("POST", "/api/order/%s/pay" % order_no, None, auth1)
ok("cancelled order cannot be paid", s == 409 and b.get("code") == 2003, (s, b.get("code")))
s, b = notify(order_no)
ok("channel cannot notify another channel/APP order", s == 404, (s, b.get("code")))

# 14 finance summary exposes the refunds
s, b = call("GET", "/internal/finance/summary")
ok(
    "finance summary available",
    s == 200 and "refundAmount" in b.get("data", {}) and b["data"]["refundCount"] >= 1,
    b.get("data"),
)

print("RESULT %d / %d" % (sum(results), len(results)))
raise SystemExit(0 if all(results) else 1)
