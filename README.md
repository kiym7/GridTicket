# GridTicket

自研影院选座购票系统，作为用户端与第三方渠道的统一票务接入层，用于处理场次查询、多座下单、模拟支付、取消及超时关单等业务。基于 Java 21 与 Spring Boot 3 搭建核心服务，结合 Redis 位图、ZSet 与 MySQL 事务实现高并发座位管控与状态流转。实现原子占座、超时关单、故障恢复与定时对账等功能，确保高并发及异常场景下票务数据的一致性和稳定性。

## 界面预览

| 电影首页 | 场次与附近影院 |
| :---: | :---: |
| [![精选影片与海报墙](docs/screenshots/previews/home.png)](docs/screenshots/home.png) | [![场次时间、票价及影院距离](docs/screenshots/previews/showtimes-and-cinemas.png)](docs/screenshots/showtimes-and-cinemas.png) |
| **账号登录** | **选座下单** |
| [![演示账号登录弹窗](docs/screenshots/previews/account-login.png)](docs/screenshots/account-login.png) | [![影厅座位图、已选座位及合计金额](docs/screenshots/previews/seat-selection.png)](docs/screenshots/seat-selection.png) |
| **我的订单** | **运维面板** |
| [![已支付和已取消的票根式订单](docs/screenshots/previews/orders.png)](docs/screenshots/orders.png) | [![Redis 业务计数器、对账及令牌桶演示](docs/screenshots/previews/redis-dashboard.png)](docs/screenshots/redis-dashboard.png) |

## 快速开始

准备 JDK 21、Maven 3.6.3 或更高版本，以及支持 Docker Compose 的 Docker 环境。在项目根目录执行以下命令。

### 1. 启动 MySQL 和 Redis

```bash
docker compose -f deploy/docker-compose.yml up -d
docker compose -f deploy/docker-compose.yml ps
```

两个容器都显示 `healthy` 后即可启动应用。首次启动时，MySQL 会自动导入演示片单、影院和场次。默认端口为 MySQL `3306`、Redis `6379`、应用 `8080`。

### 2. 启动应用

```bash
mvn spring-boot:run
```

也可以在 IntelliJ IDEA 中打开 `pom.xml`，选择 JDK 21 并运行 `GridTicketApplication`。

### 3. 体验购票

在浏览器中打开 `http://localhost:8080/`，选择影片和场次，点击「选座购票」。使用演示手机号 `13800000001` 登录，验证码为 `1234`。领取本场购票资格后即可选座下单，在「我的订单」中完成模拟支付或取消。

Redis 运维面板可查看占座冲突、限流计数和对账差异，也可手动执行对账。本项目按本地演示环境配置，`/internal/**` 运维接口开放访问。

如需停止服务，在运行 Maven 的终端按 `Ctrl+C` 停止后端，再执行 `docker compose -f deploy/docker-compose.yml stop`。MySQL 和 Redis 的本地数据保存在 `deploy/data/`。

## 技术栈

| 模块 | 技术 |
| --- | --- |
| 后端 | Java 21、Spring Boot 3.2、MyBatis-Plus |
| 存储 | MySQL 8.0、Redis 7.2、Spring Data Redis、Redisson |
| 前端 | HTML、CSS、原生 JavaScript，静态资源由 Spring Boot 提供 |
| 构建与部署 | Maven、Docker Compose |

## 项目结构

```text
GridTicket/
├── deploy/                      # Docker Compose 配置与数据库初始化脚本
├── docs/                        # 架构决策与界面截图
├── scripts/                     # 购票、并发、运维脚本及旧库座位归属回填工具
├── src/main/java/com/gridticket/ # 控制器、订单服务、Redis 操作和后台任务
├── src/main/resources/          # 应用配置、Lua 脚本和前端静态资源
├── src/test/java/               # 位图与订单一致性测试
└── pom.xml                      # Maven 依赖与构建配置
```

## 主要接口

| 用途 | HTTP 接口 |
| --- | --- |
| 影片与场次 | `GET /api/movies`、`GET /api/movies/{movieId}/screenings` |
| 附近影院 | `GET /api/cinema/nearby?x=116.32&y=39.98&radius=20`（经度、纬度、半径，单位为公里） |
| 场次座图 | `GET /api/screenings/{id}/seats` |
| 登录、领资格、下单 | `POST /api/login`、`POST /api/ticket/token`、`POST /api/order` |
| 我的订单 | `GET /api/orders`、`POST /api/order/{orderNo}/pay`、`POST /api/order/{orderNo}/cancel` |
| 渠道购票 | `GET /openapi/v1/screening/{id}/seats`、`POST /openapi/v1/order`、`POST /openapi/v1/order/{orderNo}/notify` |

用户购票接口通过 `Authorization: Bearer <token>` 识别登录用户。渠道请求携带 `X-App-Key`、`X-Timestamp`、`X-Nonce` 和 `X-Sign`。

## 核心设计

| 场景 | 实现方式 |
| --- | --- |
| 影院与场次查询 | Redis GEO 按距离查询附近影院。场次信息使用逻辑过期缓存，热点数据由后台线程重建。选座页直接读取该场次的占用位图。 |
| 多座选购 | 每笔订单最多选 6 座。Lua 先检查所有目标座位，全部可用时才统一置位，并把每个座位的所属订单号写入 Redis Hash。 |
| 入口流量控制 | 为用户和第三方渠道分别设置 Redis 令牌桶限流，并通过渠道签名、时间戳和随机数校验请求，结合请求编号唯一约束防止重放和重复下单。 |
| 支付与超时关单 | 待支付订单默认保留 15 分钟。Redis ZSet 按截止时间唤起关单任务，MySQL 按订单状态和截止时间决定支付或关单能否生效。 |
| 取消与故障恢复 | 取消或到期时，订单状态和释放任务在同一个 MySQL 事务中提交。后台可重试未完成的任务，释放前核对归属，防止旧订单清除后来买家的座位。 |
| 三方对账 | 定期核对 Redis 位图、MySQL 订单和占座流水。对已支付订单缺失的占座，校验归属后补位。对暂时找不到有效订单的占座，保留现场并记录差异。 |
| 渠道接入 | 渠道使用 HMAC-SHA256 签名、时间戳和 nonce 提交请求。下单时可传入 `requestId`，数据库通过渠道编码与请求 ID 的组合唯一索引约束重复订单。 |

