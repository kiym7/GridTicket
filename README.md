# GridTicket

多渠道影院票务系统，面向自营用户端与第三方渠道提供统一票务接入能力，处理场次查询、多座选购、模拟支付、取消、超时关单、退票以及渠道回调。后端基于 Java 21 与 Spring Boot 3，使用 Redis 位图完成多座原子占座，以 MySQL 订单状态机、释放任务表和回调出箱表保证高并发及异常场景下的数据一致性。

## 界面预览

| 电影首页 | 场次与附近影院 |
| :---: | :---: |
| [<img src="docs/screenshots/previews/home.png" width="480" alt="精选影片与海报墙">](docs/screenshots/home.png) | [<img src="docs/screenshots/previews/showtimes-and-cinemas.png" width="480" alt="场次时间、票价及影院距离">](docs/screenshots/showtimes-and-cinemas.png) |
| **账号登录** | **选座下单** |
| [<img src="docs/screenshots/previews/account-login.png" width="480" alt="演示账号登录弹窗">](docs/screenshots/account-login.png) | [<img src="docs/screenshots/previews/seat-selection.png" width="480" alt="影厅座位图、已选座位及合计金额">](docs/screenshots/seat-selection.png) |
| **我的订单** | **票务运维面板** |
| [<img src="docs/screenshots/previews/orders.png" width="480" alt="已支付、已退款和已取消的票根式订单">](docs/screenshots/orders.png) | [<img src="docs/screenshots/previews/ops-dashboard.png" width="480" alt="业务计数器、对账与退款回调入口">](docs/screenshots/ops-dashboard.png) |
| **最近差异弹窗** | **最近退款弹窗** |
| [<img src="docs/screenshots/previews/ops-reconcile-diff.png" width="480" alt="最近差异弹窗">](docs/screenshots/ops-reconcile-diff.png) | [<img src="docs/screenshots/previews/ops-refunds.png" width="480" alt="最近退款弹窗">](docs/screenshots/ops-refunds.png) |

## 快速开始

准备 JDK 21、Maven 3.6.3 或更高版本，以及支持 Docker Compose 的 Docker 环境。在项目根目录执行以下命令。

### 1. 启动 MySQL 和 Redis

```bash
docker compose -f deploy/docker-compose.yml up -d
docker compose -f deploy/docker-compose.yml ps
```

两个容器都显示 `healthy` 后即可启动应用。首次启动时，MySQL 会自动导入演示片单、影院、场次、释放任务表和退款/回调表。默认端口为 MySQL `3306`、Redis `6379`、应用 `8080`。

已有本地演示库升级时，先备份数据库，再按需执行 `deploy/sql/` 下新增的迁移脚本（`04`–`08`）。如果演示场次日期已经过期，可执行 `deploy/sql/05_refresh_demo_screenings.sql`，为所有暂无未来场次的影片补齐未来两场。

### 2. 启动应用

```bash
mvn spring-boot:run
```

也可以在 IntelliJ IDEA 中打开 `pom.xml`，选择 JDK 21 并运行 `GridTicketApplication`。

### 3. 体验购票、退票与运维

在浏览器中打开 `http://localhost:8080/`，选择影片和场次，点击「选座购票」。使用演示手机号 `13800000001` 登录，验证码为 `1234`。登录后可直接选座下单，在「我的订单」中完成模拟支付、取消或申请退票。

票务运维面板可查看业务计数器、对账差异、退款流水、渠道回调任务、独立渠道模拟器状态与回调记录和当日账务汇总，也可手动执行对账。本项目按本地演示环境配置，`/internal/**` 运维接口开放访问；生产环境需要启用运维鉴权。

如需停止服务，在运行 Maven 的终端按 `Ctrl+C` 停止后端，再执行 `docker compose -f deploy/docker-compose.yml stop`。MySQL 和 Redis 的本地数据保存在 `deploy/data/`。

### 4. 体验独立第三方渠道

项目提供独立的渠道模拟器 `channel-simulator/`，它作为单独进程通过 HMAC 签名调用 `/openapi/v1`，并接收 GridTicket 发出的退款回调：

```bash
# 本地已有库执行一次，注册 OTA_SIM 渠道和回调地址
docker exec -i gridticket-mysql mysql -uroot -proot123456 --default-character-set=utf8mb4 \
  < deploy/sql/07_channel_simulator.sql

# 另开终端启动渠道模拟器（默认 8090）
python channel-simulator/server.py

# 通过模拟器跑完下单、支付通知、退票、接收回调
python channel-simulator/demo.py --screening 164
```

详见 `channel-simulator/README.md`。运维面板的“退款与渠道回调”区域会展示模拟器在线状态、已接收回调、模拟器本地订单，以及 GridTicket 侧的退款流水和回调任务。

### 5. 本地混合压测

压测脚本覆盖座位图查询、场次查询、下单、取消、支付和退票的混合流量，并输出 RPS、P95/P99 和服务端计数差值：

```bash
python scripts/mixed_load_test.py --screening 216 --threads 50 --duration 10 --users 30
```

本次实测结果与性能摘要见 `docs/performance.md`。

## 技术栈

| 模块 | 技术 |
| --- | --- |
| 后端 | Java 21、Spring Boot 3.2、MyBatis-Plus |
| 存储 | MySQL 8.0、Redis 7.2、Spring Data Redis、Caffeine |
| 前端 | HTML、CSS、原生 JavaScript，静态资源由 Spring Boot 提供 |
| 构建与部署 | Maven、Docker Compose |

## 项目结构

```text
GridTicket/
├── deploy/                      # Docker Compose 配置与数据库初始化/迁移脚本
├── channel-simulator/           # 独立第三方渠道模拟器（签名请求 + 回调接收 + SQLite）
├── docs/                        # 架构说明、ADR 与界面截图
├── scripts/                     # 购票、并发、运维验证脚本及旧库座位归属回填工具
├── src/main/java/com/gridticket/ # 控制器、订单/退票服务、Redis 操作和后台任务
├── src/main/resources/          # 应用配置、Lua 脚本和前端静态资源
├── src/test/java/               # 位图、退票规则与订单/退款一致性测试
└── pom.xml                      # Maven 依赖与构建配置
```

## 主要接口

| 用途 | HTTP 接口 |
| --- | --- |
| 影片与场次 | `GET /api/movies`、`GET /api/movies/{movieId}/screenings` |
| 附近影院 | `GET /api/cinema/nearby?x=116.32&y=39.98&radius=20`（页面选择位置区域和搜索半径，按距离显示附近影院；接口内部接收经度、纬度和公里半径） |
| 场次座图 | `GET /api/screenings/{id}/seats` |
| 登录、下单 | `POST /api/login`、`POST /api/order`（`requestId` 必填） |
| 订单与支付 | `GET /api/orders`、`GET /api/order/{orderNo}`、`POST /api/order/{orderNo}/pay`、`POST /api/order/{orderNo}/cancel` |
| 用户退票 | `POST /api/order/{orderNo}/refund` |
| 渠道购票 | `GET /openapi/v1/screening/{id}/seats`、`POST /openapi/v1/order`、`POST /openapi/v1/order/{orderNo}/notify`、`POST /openapi/v1/order/{orderNo}/refund` |

用户接口通过 `Authorization: Bearer <token>` 识别登录用户。渠道请求携带 `X-App-Key`、`X-Timestamp`、`X-Nonce` 和 `X-Sign`，并使用 `requestId` 幂等下单/退票。

## 选座规则

- 单笔订单最多 6 个座位。
- 同一订单的座位必须在同一排且连续，不能隔位选座；后端下单接口强制校验，前端点击选座时即时提示。
- 座位被占用导致已选座位失效时，若剩余选择不再连续，会清空本次选择并要求重新选择。

## 退票规则

- 仅支持整单退票，不支持部分座位退；仅已支付且未开场的订单可退。
- 开场前 24 小时以上免手续费；2 小时至 24 小时收 10%；2 小时内收 20%；开场后不可退。
- 手续费和退款金额以 MySQL `NOW(6)` 与场次开场时间计算，并写入退款流水快照。
- 退款成功后，座位通过释放任务异步回收；渠道订单会生成 `ORDER_REFUNDED` 回调任务，按退避策略重试，失败进入死信。

## 核心设计

| 场景 | 实现方式 |
| --- | --- |
| 影院与场次查询 | 附近影院使用 MySQL 经纬度范围查询后计算 Haversine 距离。影片、场次列表和场次元数据使用 Caffeine 本地缓存 + Redis 物理 TTL 缓存，同 JVM 并发回源按场次合并；选座页直接读取该场次占用位图。 |
| 多座选购 | 每笔订单最多选 6 座，且必须同排连续、不能隔位。Lua 先检查所有目标座位，全部可用时才统一置位，并把每个座位的所属订单号写入 Redis Hash。 |
| 入口与幂等 | 渠道请求使用 HMAC-SHA256 签名、时间戳和 nonce 防重放，渠道配额使用 Redis ZSet 滑动窗口限流；App 与渠道下单都要求 `requestId`，由数据库唯一约束保证幂等。 |
| 节假日高并发保护 | 下单前经过全局 / 场次 / 用户三级滑动窗口 QPS 限制和全局 / 场次并发舱壁（Redis 计数器 + TTL），超过容量快速返回 429 而不是压垮 Redis/MySQL；读路径由 Caffeine + Redis 缓存削峰。 |
| 支付与超时关单 | 待支付订单默认保留 15 分钟。后台按 `(status, expire_at)` 索引扫描到期订单，MySQL 条件更新决定支付、取消或过期能否生效。 |
| 取消、退票与故障恢复 | 取消、过期或退票时，订单状态与释放任务在同一个 MySQL 事务中提交。后台可重试未完成的任务，释放前核对座位归属，防止旧订单清除后来买家的座位。 |
| 退票与渠道回调 | 整单退票在一个事务中完成：`PAID -> REFUNDED`、写入 `refund_order`、写入释放任务和渠道回调任务。回调任务由后台投递，带租约、退避重试、死信状态和签名，渠道按 `X-Event-Id` 幂等。 |
| 三方对账 | 定期核对 Redis 位图、MySQL 订单和占座流水。对已支付订单缺失的占座，校验归属后补位；对暂时找不到有效订单的占座，保留现场并记录差异。 |
| 渠道接入 | 渠道使用 HMAC-SHA256 签名、时间戳和 nonce 提交请求。下单与退票必须传入 `requestId`，数据库通过渠道编码与请求 ID 的组合唯一索引约束重复请求；支付通知和退票接口校验订单所属渠道。 |
