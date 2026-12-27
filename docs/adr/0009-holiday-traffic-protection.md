# ADR 0009：节假日高并发保护

## 决策

在保留现有座位位图 + Lua、MySQL 条件更新与 Outbox 的前提下，增加四层保护：

1. **读路径缓存**：场次元数据（Caffeine 60s + Redis 物理 TTL 30 分钟 ±10% 抖动 + 空值哨兵 120s）；影片列表 60s；影片/影院场次列表 30s；座位图直接读 Redis 位图。
2. **渠道滑动窗口配额**：按 `channel_app.quota_per_sec` 使用 Redis ZSet 滑动窗口，Lua 原子执行清理、计数、插入；返回剩余额度和重试时间。
3. **下单写路径限流**：全局默认 300/s、单场次默认 80/s、单用户默认 10/s 的 Redis ZSet 滑动窗口。
4. **下单并发舱壁**：全局默认 40、单场次默认 20 的 Redis 计数器，带 30s TTL；请求结束在 finally 释放，进程崩溃由 TTL 自动回收。

超过任一限制立即返回 HTTP 429 / `RATE_LIMITED`（“当前购票人数较多，请稍后重试”），不进入 Redis 占座和 MySQL 事务；指标记录 `trafficRejected` / `quotaRejected`。

## 关键取舍

- **为什么关闭而不是排队**：当前是单体演示项目，没有 MQ/网关；快速失败能明确保护下游且行为可预测。后续可把 429 之前加一层等待室或 MQ 削峰，但不应让请求无限堆积在 Tomcat 线程里。
- **为什么用 ZSet 滑动窗口**：相比固定窗口解决临界突刺；窗口内每次请求一个唯一 member，Lua 用 Redis `TIME` 清理过期成员并计数，避免客户端时钟偏差。代价是每次请求多几条 ZSet 操作，只用于写路径和渠道入口，不用于座位图读接口。
- **为什么用 TTL 舱壁**：没有引入分布式信号量组件；计数器 + 短 TTL 在单机/多实例下都能防止并发写入压垮 MySQL，进程异常后最多 30 秒自动恢复。
- **为什么限流不替代核心一致性**：限流只降低过载概率；最终正确性仍由位图 Lua、MySQL CAS、唯一约束和 Outbox/对账保证。

## 配置

```yaml
gridticket:
  traffic:
    order-global-qps: 300
    order-screening-qps: 80
    order-user-qps: 10
    order-global-inflight: 40
    order-screening-inflight: 20
    inflight-ttl-ms: 30000
```

上线前应按目标机器的连接池、Redis 延迟和压测结果调整这些值。
