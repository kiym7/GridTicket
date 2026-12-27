# ADR 0007：渠道回调使用事务 Outbox、租约与死信

## 决策

退票事务提交前，在同一个数据库中写入 `channel_notify_task`（eventType=`ORDER_REFUNDED`）。后台 `ChannelNotifyJob` 每秒投递到期任务：

- 条件更新把 `PENDING` 或租约到期的 `SENDING` 任务领为 `SENDING`，`next_attempt_at` 推后 60 秒作为租约，`attempts` 加一；
- 使用 `RestClient` POST JSON 到渠道 `notify_url`，超时 2 秒；请求头包含 `X-App-Key`、`X-Event-Id`、`X-Timestamp`、`X-Nonce`、`X-Sign`；
- 签名复用入站渠道协议：`POST\n{path}\n{sha256(body)}\n{timestamp}\n{nonce}`，用渠道 `app_secret` 做 HMAC-SHA256；
- 2xx 标记 `DONE`；I/O 异常、408、429、5xx 退避重试；其他 4xx 直接 `DEAD`；
- 退避为 `2^attempts` 秒、封顶 300 秒；默认最多 8 次后进入 `DEAD`，运维页可查看错误。

## 理由

- 回调是跨系统副作用，不能与本地事务原子提交；把“要发什么”先写进本地 Outbox，再由后台投递，避免事务提交后进程崩溃丢失事件。
- 投递语义为 at-least-once：重试可能重复发送，因此事件携带稳定 `event_id`，渠道按 `X-Event-Id` 幂等；`(order_no, event_type)` 唯一约束保证同一订单同一事件只入队一次。
- `SENDING` 租约让进程崩溃后的任务在租约到期后自动重新领取，不需要额外的分布式锁或外部 MQ。
- 死信状态保留现场，不无限重试打爆下游；本地 mock 接收端用于演示和端到端验证签名与投递链路。
