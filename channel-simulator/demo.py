#!/usr/bin/env python3
"""End-to-end demo through the standalone channel simulator.

Start GridTicket (:8080) and channel-simulator/server.py (:8090), then run:
    python channel-simulator/demo.py --screening 164
"""

from __future__ import annotations

import argparse
import json
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen


def call(base: str, method: str, path: str, body=None):
    data = None if body is None else json.dumps(body).encode("utf-8")
    request = Request(base + path, data=data, method=method)
    if body is not None:
        request.add_header("Content-Type", "application/json")
    try:
        with urlopen(request, timeout=15) as response:
            return response.status, json.loads(response.read().decode("utf-8") or "{}")
    except HTTPError as error:
        raw = error.read().decode("utf-8", "replace")
        try:
            return error.code, json.loads(raw or "{}")
        except Exception:
            return error.code, {"raw": raw}


def pick_adjacent_pair(seat_map: dict) -> list[dict]:
    cols = int(seat_map["cols"])
    rows = int(seat_map["rows"])
    raw = bytearray.fromhex(seat_map.get("occupiedHex") or "")
    occupied = {
        i
        for i in range(rows * cols)
        if i >> 3 < len(raw) and (raw[i >> 3] & (0x80 >> (i & 7))) != 0
    }
    free = {i for i in range(rows * cols) if i not in occupied}
    first = next((i for i in sorted(free) if i + 1 in free), None)
    if first is None:
        raise SystemExit("no adjacent free seat pair in this screening")
    return [
        {"row": first // cols + 1, "col": first % cols + 1},
        {"row": (first + 1) // cols + 1, "col": (first + 1) % cols + 1},
    ]


def parse_seats(value: str) -> list[dict]:
    seats = []
    for part in value.split(","):
        row, col = part.split(":")
        seats.append({"row": int(row), "col": int(col)})
    return seats


def main() -> None:
    parser = argparse.ArgumentParser(description="Channel simulator end-to-end demo")
    parser.add_argument("--sim", default="http://localhost:8090")
    parser.add_argument("--screening", type=int, required=True)
    parser.add_argument("--seats", help="optional row:col,row:col")
    parser.add_argument("--user-id", type=int, default=2)
    args = parser.parse_args()
    sim = args.sim.rstrip("/")

    status, health = call(sim, "GET", "/sim/health")
    if status != 200:
        raise SystemExit(f"simulator not healthy: {status} {health}")
    print("1. simulator:", health)

    status, seat_response = call(
        sim, "GET", f"/sim/seats?screeningId={args.screening}"
    )
    if status != 200 or seat_response.get("code") != 0:
        raise SystemExit(f"seat query failed: {status} {seat_response}")
    seats = (
        parse_seats(args.seats)
        if args.seats
        else pick_adjacent_pair(seat_response["data"])
    )
    print("2. picked seats:", seats)

    status, created = call(
        sim,
        "POST",
        "/sim/orders",
        {
            "screeningId": args.screening,
            "seats": seats,
            "userId": args.user_id,
        },
    )
    if status not in (200, 201):
        raise SystemExit(f"create failed: {status} {created}")
    order_no = created["orderNo"]
    print("3. channel order created:", order_no, created.get("status"))

    status, paid = call(sim, "POST", f"/sim/orders/{order_no}/pay")
    if status != 200:
        raise SystemExit(f"pay failed: {status} {paid}")
    print("4. payment notified:", paid.get("data", {}).get("status"))

    status, refunded = call(
        sim,
        "POST",
        f"/sim/orders/{order_no}/refund",
        {"requestId": "demo-refund-" + order_no, "reason": "channel simulator demo"},
    )
    if status != 200:
        raise SystemExit(f"refund failed: {status} {refunded}")
    refund = refunded["refund"]
    print(
        "5. refund requested:",
        refund["refundNo"],
        "refundAmount=",
        refund["refundAmount"],
        "fee=",
        refund["fee"],
    )

    deadline = time.time() + 10
    callback = None
    while time.time() < deadline:
        status, callbacks = call(sim, "GET", "/sim/callbacks")
        if status == 200:
            callback = next(
                (
                    event
                    for event in callbacks.get("callbacks", [])
                    if event.get("orderNo") == order_no
                    and event.get("eventType") == "ORDER_REFUNDED"
                ),
                None,
            )
            if callback:
                break
        time.sleep(0.4)
    if callback is None:
        raise SystemExit("callback was not received within 10s")
    print("6. callback received and verified:", callback["eventId"])

    status, final_order = call(sim, "GET", f"/sim/orders/{order_no}")
    print("7. simulator local order:", final_order)
    print("DEMO PASSED")


if __name__ == "__main__":
    main()
