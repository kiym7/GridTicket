# GridTicket 第三方渠道模拟器

这是一个**独立进程**的渠道模拟器，用来验证 GridTicket 的第三方渠道接入链路：

```text
渠道模拟器 (:8090)                         GridTicket (:8080)
  │  HMAC 签名 POST /openapi/v1/order       │
  │────────────────────────────────────────▶│ 验签 + 滑动窗口配额 + 幂等下单
  │  POST /openapi/v1/order/{no}/notify      │
  │────────────────────────────────────────▶│ 支付通知
  │  POST /openapi/v1/order/{no}/refund      │
  │────────────────────────────────────────▶│ 退票
  │                                          │ 写入 channel_notify_task
  │◀─────────────────────────────────────────│ POST /channel/notify（HMAC 签名）
  │  校验签名 + eventId 幂等落 SQLite        │
```

它与 `scripts/smoke_test.py` 的区别：这是一个有自己 HTTP 端口、自己 SQLite 订单/回调表、自己回调接收地址的独立服务，不是本地 mock 接口。

## 启动

1. 初始化渠道配置（本地已有库执行一次）：

```bash
docker exec -i gridticket-mysql mysql -uroot -proot123456 --default-character-set=utf8mb4 \
  < deploy/sql/07_channel_simulator.sql
```

该脚本会插入渠道：

- `channel_code`: `OTA_SIM`
- `app_key`: `sim-app-key`
- `app_secret`: `sim-app-secret-change-me`
- `notify_url`: `http://localhost:8090/channel/notify`

2. 启动 GridTicket（`http://localhost:8080`）。

3. 另开终端启动模拟器：

```bash
python channel-simulator/server.py
```

默认监听 `http://localhost:8090`，本地订单/回调数据保存在 `channel-simulator/data/simulator.db`（已加入 `.gitignore`）。

## 一键演示

选一个未来场次（例如 `164`）：

```bash
python channel-simulator/demo.py --screening 164
```

演示脚本会通过模拟器完成：

1. 查询座位；
2. 选两个相邻空座下单；
3. 模拟支付通知；
4. 发起退票；
5. 等待 GridTicket 回调 `/channel/notify`；
6. 验证模拟器收到回调并落库。

然后可以打开 GridTicket 运维面板，看到 `OTA_SIM` 渠道的退款流水、`ORDER_REFUNDED` 回调任务，以及模拟器在线状态、模拟器已接收回调和模拟器本地订单：

- http://localhost:8080/ops.html

## 模拟器接口

| 方法 | 路径 | 作用 |
| --- | --- | --- |
| GET | `/sim/health` | 健康检查 |
| GET | `/sim/config` | 查看渠道编码、appKey、notifyUrl |
| GET | `/sim/seats?screeningId=164` | 代渠道调用 GridTicket 座位接口（带签名） |
| POST | `/sim/orders` | 渠道下单，Body：`{screeningId, seats:[{row,col}], userId}` |
| GET | `/sim/orders` | 查看模拟器本地订单 |
| POST | `/sim/orders/{orderNo}/pay` | 渠道通知支付成功 |
| POST | `/sim/orders/{orderNo}/refund` | 渠道发起退票，Body：`{requestId?, reason?}` |
| GET | `/sim/callbacks` | 查看已接收并验签的 GridTicket 回调 |
| POST | `/channel/notify` | GridTicket 回调接收端，校验 HMAC + eventId 幂等 |

示例：

```bash
# 查看座位
curl "http://localhost:8090/sim/seats?screeningId=164"

# 下单
curl -X POST http://localhost:8090/sim/orders \
  -H "Content-Type: application/json" \
  -d '{"screeningId":164,"userId":2,"seats":[{"row":1,"col":1},{"row":1,"col":2}]}'

# 支付通知
curl -X POST http://localhost:8090/sim/orders/GTxxxx/pay

# 退票
curl -X POST http://localhost:8090/sim/orders/GTxxxx/refund \
  -H "Content-Type: application/json" \
  -d '{"requestId":"refund-demo-1","reason":"demo"}'

# 查看回调
curl http://localhost:8090/sim/callbacks
```

## 说明

- `OTA_SIM` 只是演示渠道，密钥写在 SQL 里；生产要改成环境变量/密钥管理，并更换真实 `notify_url`。
- 模拟器是一个独立进程，GridTicket 的回调任务会真实通过 HTTP 访问 `http://localhost:8090/channel/notify`；如果模拟器没启动，回调任务会按租约重试，最终进入 `DEAD`，可在运维面板看到。
- 渠道下单使用 `/openapi/v1` 的 HMAC、timestamp、nonce、`requestId` 幂等链路；回调使用 `X-Event-Id` 幂等，重复投递会返回 200 且不重复落库。
