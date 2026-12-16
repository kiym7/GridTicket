"""With all GridTicket instances stopped, initialise owners for existing active orders."""

import os
import subprocess


def run(*args):
    return subprocess.check_output(args, text=True, encoding="utf-8").strip()


def main():
    mysql = os.getenv("GRIDTICKET_TEST_MYSQL", "gridticket-mysql")
    redis = os.getenv("GRIDTICKET_TEST_REDIS", "gridticket-redis")
    rows = run(
        "docker",
        "exec",
        mysql,
        "mysql",
        "-uroot",
        "-proot123456",
        "-NB",
        "gridticket",
        "-e",
        "SELECT screening_id,order_no,seat_offsets FROM ticket_order WHERE status IN ('PENDING_PAY','PAID')",
    )
    owners = {}
    for row in rows.splitlines():
        screening, order, offsets = row.split("\t")
        for offset in offsets.split(","):
            seat = (screening, str(int(offset)))
            if seat in owners and owners[seat] != order:
                raise SystemExit(
                    f"Multiple active orders for seat {seat}. Inspect before starting the app."
                )
            owners[seat] = order

    script = """
      local owner = redis.call('HGET', KEYS[2], ARGV[1])
      if owner and owner ~= ARGV[2] then return -1 end
      if redis.call('GETBIT', KEYS[1], ARGV[1]) == 0 then return -2 end
      return redis.call('HSETNX', KEYS[2], ARGV[1], ARGV[2])
    """
    for (screening, offset), order in owners.items():
        result = run(
            "docker",
            "exec",
            redis,
            "redis-cli",
            "--raw",
            "EVAL",
            script,
            "2",
            f"seat:map:{screening}",
            f"seat:owners:{screening}",
            offset,
            order,
        )
        if result not in ("0", "1"):
            raise SystemExit(
                f"Check bitmap/owner for screening {screening}, offset {offset}, order {order}: {result}"
            )
    print(f"Verified owners for {len(owners)} occupied seats.")


if __name__ == "__main__":
    main()
