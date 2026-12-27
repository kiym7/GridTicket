# GridTicket 架构说明

## 定位与边界

GridTicket 是影院票务中台：自营用户端和第三方渠道共用同一套场次、座位、订单、退票与对账能力。影院业务是领域边界，MySQL 是订单/退款/任务状态的事实来源，Redis 保存实时座位视图与短期缓存。

```text
用户端 / 渠道
      │
      ├─ 公开查询：影片、场次、附近影院、座位图
      ├─ 自营订单：登录 token → 下单 / 支付 / 取消 / 退票
      └─ 渠道接口：HMAC 验签 → 配额 → 下单 / 支付通知 / 退票
                              │
                    ┌─────────┴─────────┐
                    │  应用服务与状态机   │
                    │  Order / Refund   │
                    └────┬─────────┬────┘
                         │         │
                 MySQL 事务边界     Redis 实时座位
                 - ticket_order    - seat:map:{screeningId}
                 - refund_order    - seat:owners:{screeningId}
                 - seat_release_task
                 - channel_notify_task
                         │
              后台任务：到期扫描 / 释放重试 / 回调投递 / 对账
```

## 订单与退款状态机

```text
PENDING_PAY ──支付──▶ PAID ──退票──▶ REFUNDED
     │                  │
     ├──取消──▶ CANCELLED
     └──到期──▶ EXPIRED
```

- `payBeforeDeadline`：`PENDING_PAY` 且 `expire_at > NOW(6)` 才能变成 `PAID`。
- `expireIfDue`：`PENDING_PAY` 且 `expire_at <= NOW(6)` 才能变成 `EXPIRED`。
- `cancel`：仅 `PENDING_PAY` 可变成 `CANCELLED`。
- `refund`：仅 `PAID`、未开场且归属校验通过才能变成 `REFUNDED`。
- 所有状态迁移都在 MySQL 条件更新或行锁中完成；支付、取消、过期、退票互斥，不依赖 Redis 锁。

## Redis 与 MySQL 的职责

| 数据 | 位置 | 说明 |
| --- | --- | --- |
| 座位占用位图 | Redis `seat:map:{screeningId}` | 实时视图，Lua 多座原子检查与置位 |
| 座位归属 | Redis `seat:owners:{screeningId}` | offset → orderNo；释放前核对，防止旧订单误清后来买家 |
| 场次元数据缓存 | Caffeine + Redis `screening:meta:{id}` | 物理 TTL + 抖动；空值哨兵 120s；JVM 内单飞回源 |
| 订单状态与截止时间 | MySQL `ticket_order` | 唯一事实来源；`(status, expire_at)` 索引供到期扫描 |
| 退款流水 | MySQL `refund_order` | 费率、手续费、退款金额快照；订单号唯一 |
| 座位释放任务 | MySQL `seat_release_task` | 与订单状态同事务写入；提交后立即投递，失败退避重试 |
| 渠道回调任务 | MySQL `channel_notify_task` | 与退款同事务写入；租约、退避、死信；at-least-once |
| 渠道配额 | Redis `rate:channel:{appKey}` | ZSet 滑动窗口，按 `quota_per_sec` 限制开放接口 |
| 下单限流 | Redis `rate:order:global` / `rate:order:screening:{id}` / `rate:order:user:{id}` | ZSet 滑动窗口，限制全局、场次、用户 QPS |
| 下单并发舱壁 | Redis `inflight:order:global` / `inflight:order:screening:{id}` | 计数器 + 30s TTL；请求结束释放，进程崩溃后自动过期 |
| 列表缓存 | Caffeine | 影片列表 60s，影片/影院场次列表 30s |

## 关键数据流

### 下单

1. 校验登录/渠道签名、渠道配额和 `requestId`（必填）。
2. `requestId` 已存在且归属一致时直接返回原订单；归属不一致返回 `IDEMPOTENCY_CONFLICT`。
3. 读取场次元数据（Caffeine → Redis → DB 单飞回源），校验座位坐标且必须同排连续、不能隔位。
4. 下单写路径进入 `TrafficGuard`：全局 / 场次 / 用户滑动窗口 QPS + 全局 / 场次并发舱壁；超限快速返回 429。
5. 调 Lua 原子检查并占用全部座位，写归属 Hash。
6. MySQL 事务写入订单与 `seat_occupy_log`；若 DB 失败，补偿释放 Redis 座位并记录日志；请求结束在 finally 中释放舱壁计数。

### 超时关单

1. `OrderExpireJob` 每秒扫描 `PENDING_PAY` 且 `expire_at <= NOW(6)` 的订单。
2. `expireIfDue` CAS 成功者在同一事务写 `seat_release_task`。
3. 事务提交后立即投递释放；失败由 `retryDue` 按退避重试。
4. 释放 Lua 仅清理归属当前订单的座位；重放不会清除后来买家的座位。

### 退票

1. 同一事务内锁定订单行，校验归属、状态和开场时间；用 MySQL `NOW(6)` 计算手续费档位。
2. `PAID -> REFUNDED` CAS，写 `refund_order`。
3. 写 `seat_release_task(reason=REFUND)`；渠道订单另写 `channel_notify_task`。
4. 提交后释放任务立即投递；回调任务由 `ChannelNotifyJob` 按租约投递并重试。

### 渠道回调

- 2xx → `DONE`；I/O、408、429、5xx → 退避后 `PENDING`；其他 4xx → `DEAD`；超过最大尝试次数 → `DEAD`。
- 请求签名与入站协议一致，使用 `X-App-Key`、`X-Event-Id`、`X-Timestamp`、`X-Nonce`、`X-Sign`。
- `event_id` 固定为 `{refundNo}:ORDER_REFUNDED`，重复投递由渠道按 `X-Event-Id` 幂等。

## 节假日高并发保护

目标不是让所有请求都成功，而是让系统在突发流量下**可控地拒绝超额请求**，保护 Redis 和 MySQL 不被打满。

1. **读路径削峰**
   - 场次元数据：Caffeine 本地缓存（60s）+ Redis 物理 TTL（30 分钟 ±10% 抖动）+ 空值哨兵 120s；同 JVM 并发回源按 screeningId 单飞。
   - 影片列表缓存 60s；影片/影院场次列表缓存 30s。
   - 座位图读取 Redis 位图（最多 375 字节/千座厅），不查 MySQL。
2. **渠道入口配额**
   - 渠道请求验签后进入 Redis ZSet 滑动窗口，按 `channel_app.quota_per_sec` 限制，返回 `X-RateLimit-Remaining` 与 `Retry-After`。
3. **下单写路径保护（`TrafficGuard`）**
   - 滑动窗口 QPS：全局默认 300/s、单场次默认 80/s、单用户默认 10/s；
   - 并发舱壁：全局默认 40、单场次默认 20，Redis 计数器 + 30s TTL，请求结束 finally 释放，进程崩溃自动过期；
   - 任一条件不满足立即抛 `RATE_LIMITED`（HTTP 429），不进入 Redis 占座和 MySQL 事务。
4. **核心交易兜底**
   - 位图 + Lua 原子占座；MySQL 条件更新决定支付/取消/过期/退票唯一赢家；释放与回调走 Outbox 重试和对账。
   - 配置项集中在 `gridticket.traffic.*`，可按节假日容量压测后调整。
   - 连接资源显式对齐：Tomcat 最大工作线程 120、Hikari 最大连接 20、Lettuce 最大连接 32；舱壁小于 Tomcat 线程、与 DB 连接池保持可控排队，避免 200 个请求同时等 10 个连接。

这套保护把“过载”变成可观测的 429 指标（`trafficRejected` / `quotaRejected`），而不是连接池耗尽、Redis 超时连锁雪崩。

## 失败场景与恢复

| 场景 | 表现 | 恢复方式 |
| --- | --- | --- |
| 下单写 Redis 成功、写 MySQL 失败 | 座位暂时被占 | 事务异常分支补偿释放并记录流水；补偿失败由对账发现 |
| 取消/过期/退款提交后进程崩溃 | 订单状态已变，Redis 座位仍被占 | `seat_release_task` 保留，应用重启后重试释放 |
| Redis 释放成功、任务确认失败 | 任务仍为未完成 | 重试时释放 Lua 幂等，不会误清后来买家的座位 |
| 释放任务连续失败超过阈值 | `dead_at` 被写入，任务进入死信 | 停止自动重试，通过 `/internal/release-tasks` 和对账排查人工处理 |
| 渠道回调超时/5xx | 任务保持待重试 | 租约到期后重新领取，指数退避，最终进入死信 |
| 回调重复投递 | 渠道可能收到重复事件 | 稳定 `X-Event-Id`，渠道侧幂等 |
| 对账在退款提交与释放之间运行 | 可能记录 `ORPHAN_SEAT` | 释放完成后下次扫描自动标为 `RESOLVED`；不自动清理未知归属座位 |
| 场次元数据短暂过期缓存 | 读到旧数据 | 物理 TTL 上限 30 分钟（±10% 抖动）；空值缓存 120 秒，不阻塞回源 |
| 节假日突发流量超过容量 | 下单接口快速返回 429 | 滑动窗口 + 并发舱壁保护下游；客户端稍后重试，指标可观测；不产生半截占座 |
| 进程在持有舱壁计数时崩溃 | 该场次/全局 inflight 计数暂时偏高 | 计数器带 30s TTL 自动清理，不会永久堵死 |

## 本地验证记录

以下为本地 Docker MySQL/Redis + 应用启动后的实际执行结果（2026-12-27，测试时选用未来场次避免演示数据过期）：

- `GRIDTICKET_RUN_ORDER_IT=true mvn test`：27 个测试通过，其中 `OrderConsistencyTest` 17 个集成测试覆盖连座校验、开场校验、并发退款、释放重试/死信与对账。
- `python scripts/smoke_test.py`：21/21 通过，覆盖无 ticket token 下单、requestId 幂等、连座下单、座位冲突、渠道退款、mock 回调接收、App 退票与退款幂等、账务汇总。
- `python scripts/ops_test.py`：11/11 通过，覆盖 DB 到期扫描、退款流水、财务汇总和三类对账场景。
- `python scripts/concurrency_test.py 120`：120 线程抢同一座位，1 个成功、9 个 409、110 个 429，验证滑动窗口/舱壁下无重复占座且服务保持可用。
- 浏览器验证：先选 1 排 1 座再点 1 排 3 座会被前端连座规则拦截并提示；再点 1 排 2 座可组成连续选择。
- 混合压测：`scripts/mixed_load_test.py`（50 线程、30 用户、10 秒，keep-alive）：16206 请求、约 1618 req/s、P95 71ms、P99 109ms、0 个 5xx、3807 个 429、369 个 409，413 条释放任务全部完成且 0 死信；把单场次 QPS 从 80 提高到 200 后出现 23 个 Hikari 连接超时 5xx，因此保留 80/s 阈值；详见 `docs/performance.md`。
- 可观测性：`/internal/stats` 同时返回内存计数和 DB 实时任务计数（`dbReleasePending/Done/Dead`、`dbNotifyPending/Done/Dead`），重启后仍能反映真实积压/死信。
- 应用未启动期间产生的渠道回调任务在本地日志中经历了失败重试（`ResourceAccessException`），应用恢复后任务变为 `DONE` 并出现在 mock 渠道接收列表，验证了重试链路。

## 关键设计取舍

1. 为什么座位互斥不用分布式锁：位图 + Lua 是数据级原子；锁粒度与故障面更差。
2. 为什么关单用 MySQL 扫描而不是 ZSet/MQ：订单状态以 MySQL 为准，条件更新天然支持多实例与重启恢复；代价是秒级延迟。
3. 为什么整单退且手续费在请求时快照：保持一条订单一条退款流水/释放任务的不变量；历史账务不受规则调整影响。
4. 为什么退款状态、退款流水、释放任务、回调任务放同一事务：避免半完成状态；跨系统副作用通过 Outbox 异步投递。
5. 回调与释放如何保证幂等和可恢复：事件 ID 唯一 + 渠道幂等；释放核对座位归属；任务租约、退避与死信。
6. 节假日高并发怎么保证不崩：读缓存削峰、渠道滑动窗口、下单三级 QPS + 两级并发舱壁，超限快速 429；核心交易用原子 Lua、MySQL CAS 和 Outbox 兜底。
7. 为什么连座规则放在应用层而不是 Lua：Lua 只负责座位原子占用；业务规则（同排连续、最多 6 座）由服务端统一校验，前端只做即时提示，渠道接口同样受限。
