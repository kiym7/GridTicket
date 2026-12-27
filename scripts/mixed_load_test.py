"""Mixed read/write load test for GridTicket.

Run:
    python scripts/mixed_load_test.py --screening 175 --threads 50 --duration 10

The script logs in a pool of users, then drives a mix of:
  - 55% seat map reads
  - 15% movie screening reads
  - 20% order creation (followed by cancel / pay + refund on successful orders)
and prints a JSON summary with RPS, latency percentiles, status counts and server metric deltas.
"""

from __future__ import annotations

import argparse
import http.client
import json
import math
import random
import threading
import time
import uuid
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import urlparse

BASE = "http://localhost:8080"


class HttpClient:
    """Per-thread persistent HTTP connection (keep-alive) to avoid measuring TCP setup cost."""

    def __init__(self, base: str):
        parsed = urlparse(base)
        self.host = parsed.hostname or "localhost"
        self.port = parsed.port or (443 if parsed.scheme == "https" else 80)
        self.base_path = parsed.path.rstrip("/")
        self.conn = None

    def _connect(self):
        self.conn = http.client.HTTPConnection(self.host, self.port, timeout=10)

    def close(self):
        if self.conn is not None:
            try:
                self.conn.close()
            except Exception:
                pass
            self.conn = None

    def call(self, method: str, path: str, body=None, token: str | None = None):
        data = None if body is None else json.dumps(body).encode("utf-8")
        headers = {"Connection": "keep-alive"}
        if body is not None:
            headers["Content-Type"] = "application/json"
        if token:
            headers["Authorization"] = "Bearer " + token
        started = time.perf_counter()
        for attempt in range(2):
            try:
                if self.conn is None:
                    self._connect()
                self.conn.request(method, self.base_path + path, body=data, headers=headers)
                response = self.conn.getresponse()
                raw = response.read().decode("utf-8", "replace")
                status = response.status
                if response.will_close:
                    self.close()
                elapsed = (time.perf_counter() - started) * 1000
                try:
                    payload = json.loads(raw or "{}")
                except Exception:
                    payload = {"raw": raw}
                return status, payload, elapsed
            except Exception as error:
                self.close()
                if attempt == 1:
                    elapsed = (time.perf_counter() - started) * 1000
                    return 0, {"error": str(error)}, elapsed


_local = threading.local()


def client() -> HttpClient:
    conn = getattr(_local, "client", None)
    if conn is None:
        conn = HttpClient(BASE)
        _local.client = conn
    return conn


def call(method: str, path: str, body=None, token: str | None = None):
    return client().call(method, path, body, token)


def percentile(values: list[float], ratio: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    index = min(len(ordered) - 1, max(0, math.ceil(ratio * len(ordered)) - 1))
    return round(ordered[index], 2)


def server_process():
    try:
        import psutil
    except Exception:
        return None
    for proc in psutil.process_iter(["pid", "name", "cmdline"]):
        try:
            name = (proc.info.get("name") or "").lower()
            cmdline = " ".join(proc.info.get("cmdline") or []).lower()
            if "java" in name and "gridticket" in cmdline:
                return proc
        except Exception:
            continue
    return None


def cpu_seconds(proc) -> tuple[float, float] | None:
    if proc is None:
        return None
    times = proc.cpu_times()
    return times.user + times.system, float(getattr(times, "children_user", 0.0) + getattr(times, "children_system", 0.0))


def stats_snapshot() -> dict:
    status, payload, _ = call("GET", "/internal/stats")
    if status == 200 and payload.get("code") == 0:
        return payload.get("data", {})
    return {}


def parse_adjacent_pairs(seat_map: dict) -> list[list[dict]]:
    rows = int(seat_map["rows"])
    cols = int(seat_map["cols"])
    raw = bytearray.fromhex(seat_map.get("occupiedHex") or "")
    occupied = {
        i
        for i in range(rows * cols)
        if i >> 3 < len(raw) and (raw[i >> 3] & (0x80 >> (i & 7))) != 0
    }
    pairs = []
    for row in range(rows):
        for col in range(cols - 1):
            first = row * cols + col
            second = first + 1
            if first not in occupied and second not in occupied:
                pairs.append(
                    [
                        {"row": row + 1, "col": col + 1},
                        {"row": row + 1, "col": col + 2},
                    ]
                )
    return pairs


def main() -> None:
    global BASE
    parser = argparse.ArgumentParser(description="GridTicket mixed load test")
    parser.add_argument("--url", default="http://localhost:8080")
    parser.add_argument("--screening", type=int, required=True)
    parser.add_argument("--threads", type=int, default=50)
    parser.add_argument("--duration", type=float, default=10.0)
    parser.add_argument("--users", type=int, default=30)
    parser.add_argument("--output", default="target/mixed-load-result.json")
    args = parser.parse_args()
    BASE = args.url.rstrip("/")

    status, health, _ = call("GET", "/actuator/health")
    if status != 200:
        raise SystemExit(f"GridTicket is not healthy: {status} {health}")

    users = []
    for index in range(args.users):
        phone = f"139{index:08d}"
        status, payload, _ = call(
            "POST", "/api/login", {"phone": phone, "code": "1234"}
        )
        if status != 200 or payload.get("code") != 0:
            raise SystemExit(f"login failed for {phone}: {status} {payload}")
        users.append({"token": payload["data"]["token"], "userId": payload["data"]["userId"]})

    status, seat_payload, _ = call(
        "GET", f"/api/screenings/{args.screening}/seats"
    )
    if status != 200 or seat_payload.get("code") != 0:
        raise SystemExit(f"seat query failed: {status} {seat_payload}")
    pairs = parse_adjacent_pairs(seat_payload["data"])
    if not pairs:
        raise SystemExit("no adjacent free seat pairs in this screening")

    before = stats_snapshot()
    target_proc = server_process()
    cpu_before = cpu_seconds(target_proc)
    barrier = threading.Barrier(args.threads)
    start_at = time.monotonic()
    deadline = start_at + args.duration

    def worker(worker_id: int):
        rng = random.Random(20261227 + worker_id)
        records: list[tuple[str, float, int, int]] = []
        barrier.wait()
        while time.monotonic() < deadline:
            draw = rng.random()
            if draw < 0.55:
                status, payload, elapsed = call(
                    "GET", f"/api/screenings/{args.screening}/seats"
                )
                records.append(("seat_map", elapsed, status, payload.get("code", 0)))
            elif draw < 0.70:
                status, payload, elapsed = call("GET", "/api/movies/1/screenings")
                records.append(("screening_list", elapsed, status, payload.get("code", 0)))
            else:
                user = rng.choice(users)
                seats = rng.choice(pairs)
                status, payload, elapsed = call(
                    "POST",
                    "/api/order",
                    {
                        "screeningId": args.screening,
                        "seats": seats,
                        "requestId": uuid.uuid4().hex,
                    },
                    user["token"],
                )
                records.append(("order", elapsed, status, payload.get("code", 0)))
                if status == 200 and payload.get("code") == 0:
                    order_no = payload["data"]["orderNo"]
                    follow = rng.random()
                    if follow < 0.75:
                        s2, b2, e2 = call(
                            "POST", f"/api/order/{order_no}/cancel", None, user["token"]
                        )
                        records.append(("cancel", e2, s2, b2.get("code", 0)))
                    elif follow < 0.95:
                        s2, b2, e2 = call(
                            "POST", f"/api/order/{order_no}/pay", None, user["token"]
                        )
                        records.append(("pay", e2, s2, b2.get("code", 0)))
                        if s2 == 200 and b2.get("code") == 0:
                            s3, b3, e3 = call(
                                "POST",
                                f"/api/order/{order_no}/refund",
                                {},
                                user["token"],
                            )
                            records.append(("refund", e3, s3, b3.get("code", 0)))
        return records

    with ThreadPoolExecutor(max_workers=args.threads) as pool:
        all_records = [
            record
            for chunk in pool.map(worker, range(args.threads))
            for record in chunk
        ]
    elapsed_seconds = max(0.001, time.monotonic() - start_at)
    after = stats_snapshot()
    cpu_after = cpu_seconds(target_proc)
    rss_mb = None
    if target_proc is not None:
        try:
            rss_mb = round(target_proc.memory_info().rss / 1024 / 1024, 1)
        except Exception:
            rss_mb = None
    delta = {
        key: after.get(key, 0) - before.get(key, 0)
        for key in sorted(set(before) | set(after))
        if after.get(key, 0) != before.get(key, 0) or key in before
    }

    by_kind: dict[str, list[tuple[float, int, int]]] = defaultdict(list)
    for kind, elapsed, status, code in all_records:
        by_kind[kind].append((elapsed, status, code))

    summary: dict[str, object] = {
        "config": {
            "url": BASE,
            "screening": args.screening,
            "threads": args.threads,
            "durationSeconds": args.duration,
            "users": args.users,
            "freeAdjacentPairs": len(pairs),
            "client": "http.client keep-alive",
        },
        "totals": {
            "requests": len(all_records),
            "elapsedSeconds": round(elapsed_seconds, 3),
            "rps": round(len(all_records) / elapsed_seconds, 2),
            "httpErrors5xx": sum(
                1 for _, _, status, _ in all_records if status >= 500 or status == 0
            ),
        },
        "statusCounts": {
            str(status): count
            for status, count in sorted(Counter(r[2] for r in all_records).items())
        },
        "kinds": {},
        "serverStatsDelta": delta,
    }
    all_latencies = [elapsed for _, elapsed, _, _ in all_records]
    if cpu_before is not None and cpu_after is not None:
        cpu_delta = (cpu_after[0] - cpu_before[0])
        summary["server"] = {
            "cpuSeconds": round(cpu_delta, 3),
            "cpuPercentOneCore": round(cpu_delta / elapsed_seconds * 100, 1),
            "rssMbAfter": rss_mb,
        }
    summary["latencyMs"] = {
        "all": {
            "p50": percentile(all_latencies, 0.50),
            "p95": percentile(all_latencies, 0.95),
            "p99": percentile(all_latencies, 0.99),
            "max": round(max(all_latencies), 2) if all_latencies else 0,
        }
    }
    for kind, rows in sorted(by_kind.items()):
        latencies = [row[0] for row in rows]
        summary["kinds"][kind] = {
            "requests": len(rows),
            "statusCounts": {
                str(status): count
                for status, count in sorted(Counter(row[1] for row in rows).items())
            },
            "p50": percentile(latencies, 0.50),
            "p95": percentile(latencies, 0.95),
            "p99": percentile(latencies, 0.99),
        }

    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2))

    status, health, _ = call("GET", "/actuator/health")
    if status != 200:
        raise SystemExit(f"service unhealthy after load test: {status} {health}")
    if summary["totals"]["httpErrors5xx"]:
        raise SystemExit("load test saw 5xx/network errors")


if __name__ == "__main__":
    main()
