# ADR 0002：订单超时用 MySQL 到期扫描 + 状态 CAS

## 决策

待支付订单的截止时间以 `ticket_order.expire_at` 为唯一真相源。`OrderExpireJob` 每秒按 `(status, expire_at)` 索引扫描：

```sql
SELECT order_no FROM ticket_order
WHERE status = 'PENDING_PAY' AND expire_at <= NOW(6)
ORDER BY expire_at
LIMIT 100;
```

逐单调用 `OrderService.expireOrder`，由下面的条件更新决定是否真正过期：

```sql
UPDATE ticket_order
SET status = 'EXPIRED', update_time = NOW(6)
WHERE order_no = ? AND status = 'PENDING_PAY' AND expire_at <= NOW(6);
```

CAS 成功的事务内登记 `seat_release_task` 释放任务；事务提交后再投递 Redis 释放，失败按退避策略重试。释放任务默认最多尝试 8 次，超过阈值写入 `dead_at` 进入死信，停止自动重试并交给对账/人工处理；`GET /internal/release-tasks` 可查看 pending / done / dead 状态。

## 备选比较

| 方案 | 精度 | 可靠性 | 可观测 | 复杂度 |
| --- | --- | --- | --- | --- |
| MySQL 到期扫描 + CAS | 约 1s | 高（状态以 DB 时钟为准，重启不丢） | 可直接查索引与积压 | 低 |
| Redis ZSet 延时队列 | 1s | 中（需要处理 ZSet 与 DB 状态双写） | 需额外查 Redis | 中 |
| Redisson 延迟队列 | ms | 中（依赖客户端连接） | 差 | 中 |
| key 过期事件 | 不可控 | 低（无投递保证） | 差 | 低 |

## 理由与代价

- 订单是否过期是业务状态，不是缓存状态；把截止时间放在订单表，支付、取消、退款和过期都通过同一张表的条件更新竞争，天然互斥。
- 多实例同时扫描到同一订单是安全的：只有一个实例的 CAS 能成功，其他实例执行 0 行更新后直接返回。
- 代价是关单释放最坏有约 1 秒的轮询延迟；订单量继续增长时可按 `screening_id`/时间分片或引入独立的到期任务表，但不改变“MySQL 状态为准”的原则。
- 支付必须同时满足 `status='PENDING_PAY' AND expire_at > NOW(6)`；到达截止时间后即使扫描任务尚未执行，也不能再支付成功。
