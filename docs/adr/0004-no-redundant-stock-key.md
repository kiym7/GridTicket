# ADR 0004：不维护冗余"剩余座位"key，按需 BITCOUNT

## 决策

只保留 `seat:map:{screeningId}` 一个真相源；需要余量时 `BITCOUNT seat:map:{screeningId}`。
不做 `screening:stock:{id}` 之类的冗余计数。

## 理由

- 冗余计数必须与位图保持同步（每次占座/释放都要两侧更新），任何一侧失败都会产生静默不一致；
  而这正是对账要消灭的问题，不该自己制造。
- 位图最多 3000 bit，`BITCOUNT` 是 O(N) ≈ 常数时间（极端 375 字节，微秒级）。

## 何时需要改

- 单场 > 3000 座且 QPS 高到 BITCOUNT 成为瓶颈时，才引入计数 key，并同时加对账。
