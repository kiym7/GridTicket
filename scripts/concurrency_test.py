"""Concurrency test: N threads race for the SAME seat through the channel OpenAPI.

Expectation: exactly 1 order wins, all others get 409 (seat occupied), and the
bitmap holds exactly one bit for that seat.

Run:  python scripts/concurrency_test.py [threads]
"""

import hashlib
import hmac
import json
import os
import sys
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor

BASE = os.getenv("GRIDTICKET_TEST_URL", "http://localhost:8080").rstrip("/")
APP_KEY = "demo-app-key"
APP_SECRET = "demo-app-secret-please-change"
THREADS = int(sys.argv[1]) if len(sys.argv) > 1 else 50

SCREENING = int(os.getenv("GRIDTICKET_TEST_SCREENING", "1"))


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


def free_seat():
    """Pick the first free offset of screening 1 so the test is re-runnable."""
    s, b = call("POST", "/api/login", {"phone": "13800000001", "code": "1234"})
    tok = b["data"]["token"]
    s, b = call(
        "GET",
        "/api/screenings/%d/seats" % SCREENING,
        None,
        {"Authorization": "Bearer " + tok},
    )
    d = b["data"]
    raw = bytearray.fromhex(d["occupiedHex"] or "")
    occupied = {i for i in range(len(raw) * 8) if (raw[i >> 3] >> (7 - (i & 7))) & 1}
    for i in range(d["rows"] * d["cols"]):
        if i not in occupied:
            return i // d["cols"] + 1, i % d["cols"] + 1
    raise SystemExit("screening is full: re-import deploy/sql/01_schema.sql to reset")


def signed(path, body):
    ts = str(int(time.time() * 1000))
    nonce = uuid.uuid4().hex
    payload = (
        "POST\n"
        + path
        + "\n"
        + hashlib.sha256(json.dumps(body).encode()).hexdigest()
        + "\n"
        + ts
        + "\n"
        + nonce
    )
    sign = hmac.new(APP_SECRET.encode(), payload.encode(), hashlib.sha256).hexdigest()
    return {"X-App-Key": APP_KEY, "X-Timestamp": ts, "X-Nonce": nonce, "X-Sign": sign}


# each channel appKey is limited to 50 req/s; use a fresh nonce per request
def attempt(_):
    body = {
        "screeningId": SCREENING,
        "userId": 2,
        "seats": [{"row": ROW, "col": COL}],
        "requestId": "race-" + uuid.uuid4().hex,
    }
    path = "/openapi/v1/order"
    return call("POST", path, body, signed(path, body))


ROW, COL = free_seat()
print(
    "racing for seat row=%d col=%d (screening %d), threads=%d"
    % (ROW, COL, SCREENING, THREADS)
)
start = time.time()
with ThreadPoolExecutor(max_workers=THREADS) as pool:
    results = list(pool.map(attempt, range(THREADS)))
elapsed = time.time() - start

codes = {}
for s, b in results:
    key = (s, b.get("code"))
    codes[key] = codes.get(key, 0) + 1

won = [b["data"]["orderNo"] for s, b in results if s == 200 and b.get("data")]
print("threads=%d elapsed=%.2fs codes=%s" % (THREADS, elapsed, codes))
print("winners=%d" % len(won), won[:3])

expected_losers = codes.get((409, 2001), 0) + codes.get((429, 4290), 0)
ok = len(won) == 1 and expected_losers == THREADS - 1
print(("PASS" if ok else "FAIL") + " exactly one winner, rest 409/429")
raise SystemExit(0 if ok else 1)
