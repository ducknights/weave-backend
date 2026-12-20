# 通知域拆分方案（notification-service + 独立库）

> 目标：把通知域从 im-service（原 message-service；模块名、Nacos 名、Java 包 `com.weave.im` 均已更名）
> 里拆成独立服务，并**把 `notification` 表迁到独立库** `weave-notification`。
> 前提：`im` 与 `notification` 在代码上早已互不依赖（原 `DomainBoundaryTest` 强制过），**没有跨域事务、没有跨域调用**。

---

## 1. 结论

| 服务 | 职责 | 数据库 | 端口 |
| --- | --- | --- | --- |
| `im-service` | 私信域（会话/消息/已读） | `weave-message`（仅 `im_*`） | 4300 |
| `notification-service` | 通知域（落库/聚合/已读/推送事件生产） | `weave-notification`（仅 `notification`） | 4320 |
| `ws-service` | 长连接与推送投递 | 无 | 4310 / socket 4302 |

三者之间的唯一纽带是 MQ：私信与通知都把推送事件发到 `push.exchange`，ws-service 消费后推本地连接。

---

## 2. 代码边界

### 2.1 迁到 notification-service（22 个文件）

| 来源 | 说明 |
| --- | --- |
| `notification/**`（17） | consumer / controller / converter / mapper / model / service 整体搬迁 |
| `config/RabbitListenerConfig` | 手动 ACK 工厂，只有通知落库需要 |
| `exception/BusinessException` | 各服务一份（项目里本来就是每个服务自己定义） |
| `feign/UserFeignClient` + fallback | 私信也要用，因此两个服务各留一份；命名与包位置对齐全仓约定（auth / comment / post / user 服务都是 `<service>.feign.UserFeignClient`） |
| `test/.../NotificationRendererTest` | 跟着渲染器走 |

包名整体重写：`com.weave.message.notification.*` → `com.weave.notification.*`。

### 2.2 下沉到基础设施 starter

`PushGateway`（推送生产入口，无状态）从 im-service 移到 **`rabbitmq-spring-boot-starter`**：

```
com.weave.rabbitmq.push.PushGateway   ← 由 RabbitMQAutoConfiguration @Import 注册
```

理由：私信与通知都要用；它只封装 `MQUtil.push` + `AfterCommit`，是纯 MQ 关注点。
（注意：这不等于"把 ws 服务端做成 starter"——那个是有状态、抢端口的组件。）

### 2.3 留在 im-service

`im/**`（会话、消息、已读）+ 自己的 `UserFeignClient` / `BusinessException`。

> 原 `common/feign`、`common/exception` 是 message-service 时代的历史结构；全仓其它服务用的是
> `<service>.feign` / `<service>.exception`，本次一并对齐，`common` 包已不存在。

`DomainBoundaryTest` 退役：物理上的服务/库分离已经取代了源码扫描约束。

---

## 3. 数据库拆分

### 3.1 做法

同一 MySQL 实例时用 `RENAME TABLE`（原子、只改元数据、不复制数据）：

```sql
CREATE DATABASE IF NOT EXISTS `weave-notification`
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

RENAME TABLE `weave-message`.`notification` TO `weave-notification`.`notification`;
```

完整脚本（含预检查、验证、回滚、跨实例的 dump/import 方案）见
[`docs/sql/notification-db-split.sql`](sql/notification-db-split.sql)。

### 3.2 表结构不变

`uk_dedup(user_id, type, biz_type, biz_id)`、`idx_user_read`、`idx_user_type`、`idx_create` 全部保留——
拆库只搬位置，不动语义。幂等/聚合/游标分页的行为与拆分前完全一致。

### 3.3 数据源隔离后得到什么

- 连接池、慢查询、备份窗口、DDL 变更互不影响；
- notification 的 `COUNT(*) ... GROUP BY type` 不再和私信的会话查询抢同一组连接；
- 后续可以独立迁到另一台 MySQL 实例（脚本已给跨实例方案）。

**没得到的**：Redis 仍然共用一个实例；两个库若在同一台机器，磁盘 IO 仍然共享。拆库解决的是连接池与运维边界，不是物理隔离。

---

## 4. 配置与路由

| 项 | 变化 |
| --- | --- |
| `services/pom.xml` | 新增 `notification-service` 模块 |
| `notification-service/application.yml` | `spring.application.name=notification-service`、`server.port=4320`、datasource 指向 `weave-notification` |
| `im-service/application.yml` | 指向 `weave-message`；`spring.application.name` 随模块更名为 `im-service` |
| `gateway/application-route.yml` | 路由 `notification-service` → `lb://notification-service`，**路径 `/api/notification/**` 不变**；私信路由改为 `lb://im-service` |
| 前端 | **零改动** |

MQ 拓扑不变：`notification.exchange` / `notification_create_queue` / `notification_push_queue` 及各自的死信，消费者跟着搬到新服务。

---

## 5. 迁移步骤

1. 执行 `notification-db-split.sql`（先停 notification 消费者，低峰期做）。
2. 停 im-service → 启动 notification-service（4320）→ 启动 im-service。
3. 网关生效后验证 §7。
4. 确认 `weave-message` 里只剩 `im_*` 三张表。
5. **删除 broker 上的孤儿队列**：`post_action_queue_4` 与 `post_action_queue_4_dlq` 已不再声明，
   但 broker 上仍会保留（没人消费会持续堆积）。上线前在控制台确认深度后删除。
   点赞通知现在由 post-service 直接发 `notification.create`，与评论/关注走同一条通道。

---

## 6. 回滚

| 层 | 做法 |
| --- | --- |
| 数据库 | `RENAME TABLE` 反向执行，并把 datasource 指回 `weave-message` |
| 代码 | revert 一个 commit（无数据迁移脚本，无破坏性变更） |
| 网关 | 通知路由 `uri` 改回 `lb://im-service`（拆库前形态） |

---

## 7. 验收清单

- [ ] `GET /api/notification/list` 正常返回（游标分页）
- [ ] `GET /api/notification/unread-count` 数字与库内 `COUNT(*)` 一致
- [ ] `POST /api/notification/read`、`/read-all` 生效，`notification:unread` 能推送
- [ ] 点赞 → 对方收到 `notification:push`（post-service 点赞时直接发 `notification.create`）
- [ ] 回复/关注/审核 → `notification_create_queue` 落库成功
- [ ] 聚合与幂等：同帖多次赞 = 一行 + `actor_count` 递增
- [ ] 死信：制造一条非法消息，确认进 `notification_create_queue_dlq`
- [ ] 私信域不受影响：`POST /api/im/message`、`/api/im/read` 正常
- [ ] 只重启 notification-service，ws 连接与私信不受影响

---

## 8. 实施记录

### 8.1 变更

| 类型 | 内容 |
| --- | --- |
| 新增模块 | `services/notification-service`（pom / NotificationMainApplication / application.yml + dev） |
| 新增 SQL | `docs/sql/notification-db-split.sql` |
| 迁入 | 22 个文件（包名 `com.weave.notification.*`） |
| 下沉 | `PushGateway` → `com.weave.rabbitmq.push`（RabbitMQAutoConfiguration 注册） |
| 删除 | im-service 的 `notification/**`、`config/RabbitListenerConfig`、`push/**`、`DomainBoundaryTest` |
| 路由 | 网关 `notification-service` → `lb://notification-service` |

### 8.2 验证

| 项 | 结果 |
| --- | --- |
| `mvn clean compile`（全 24 模块） | ✅ BUILD SUCCESS |
| `NotificationRendererTest`（6，已迁到 notification-service） | ✅ passed |
| `SocketAuthenticatorTest`（7，ws-service） | ✅ passed |
| 全仓 grep `com.weave.message.notification` / `com.weave.message.push` | ✅ 无残留 |
| 运行时联调（需 MySQL/Redis/RabbitMQ/Nacos） | ⬜ 待按 §7 验收 |

### 8.3 本次未覆盖

1. **Redis 仍共用实例**；若要彻底隔离，需拆 Redis（DB 编号已经可区分，但不是物理隔离）。
2. 通知表若后续要按 `create_time` 定期清理，建议在 notification-service 里加一个独立定时任务（现在没有）。
3. `UserFeignClient` + fallback 在两个服务各一份（共 4 个文件），是全仓约定：每个服务声明自己用到的客户端，
   共享的只有 DTO（`UserBriefDto` 在 common starter）。若将来客户端增多，再考虑抽 `user-client-starter`。
