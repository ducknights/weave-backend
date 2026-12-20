# message-service 实施记录：私信 / 通知双域

> **⚠️ 后续演进（本文描述的是 v1 形态，现状已变）**
> 1. **长连接层已拆出**为独立服务 `ws-service`（推送消费、连接注册表、在线态），见 [ws-service-split-plan.md](ws-service-split-plan.md)；
> 2. **通知域已拆出**为独立服务 `notification-service`，并迁到独立库 `weave-notification`，见 [notification-im-split.md](notification-im-split.md)；
> 3. 模块、Nacos 名与 Java 包均已更名：**`im-service` / `com.weave.im`**，`common/feign`、`common/exception` 已按全仓约定改为 `feign`、`exception`；
> 4. **点赞通知改走 `notification.create`**：`PostActionNotificationConsumer` 与 `post_action_queue_4` 已下线，五类通知统一从一条队列进入；
> 5. 本文中关于 `push` 包、`RabbitListenerConfig`、通知表与 `weave-message` 同库的描述均已过时；
>    但**私信域的业务语义、接口契约、MQ 拓扑仍然有效**，可作为 im 部分的设计记录阅读。

> 前置文档：[通知可行性评估](notification-evaluation.md) · [改名与拆分方案](message-service-refactor-plan.md)
> 对应分支：`feature/message-service`
> 一句话：`chat-service` 改名为 `message-service`（消息中心），内部拆成 **私信 `im`** 与 **通知 `notification`** 两个互不依赖的域，推送能力下沉到共享层 `push`；私信走 `/api/im/**`，通知走 `/api/notification/**`，**不保留 `/api/chat/**` 兼容路由**。

---

## 1. 改了什么

| 维度 | 改动 |
| :--- | :--- |
| 服务 | `services/chat-service` → `services/message-service`，Nacos 名 `message-service` |
| 包 | `com.weave.chat` → `com.weave.message`，下分 `im` / `notification` / `push` / `common` / `config` |
| 端口 | 不变：HTTP 4300、Socket.IO 4302 |
| 库 | `weave-chat` → `weave-message`（`RENAME TABLE`，不复制数据） |
| 表 | 私信三表加前缀：`im_conversation` / `im_conversation_member` / `im_message`；新增 `notification` |
| HTTP | 私信 `/api/chat/**` → `/api/im/**`；通知 `/api/notification/**` |
| Socket | 私信沿用 `message:*`；通知新增 `notification:*`；**同一条长连接** |
| MQ | 删 `chat.push` 单队列，改 fanout 广播；新增通知落库队列 + 推送 fanout |

**没有改**：端口、私信的业务语义、Socket 握手鉴权方式、`CursorPageDto` 分页契约、`ApiResult` 响应体。

---

## 2. 目录与边界

```
com/weave/message/
├── MessageMainApplication
├── config/            SocketIOConfig、TaskConfig、PushQueueConfig、RabbitListenerConfig
├── common/            exception、feign、feign/fallback
├── push/              共享推送层：ConnectionRegistry、OnlineStateService、ConnectionHandler、PushService、PushEvent、PushConsumer
├── im/                私信域：controller、service、mapper、entity、handler
└── notification/      通知域：controller、service、mapper、entity、converter、consumer、handler
```

边界由测试 `DomainBoundaryTest` 兜住（源码扫描，零额外依赖）：

- `im` 不得 import `com.weave.message.notification`
- `notification` 不得 import `com.weave.message.im`
- `push` 不得 import 任何业务域

`config` 允许同时引用两个域（那是"组装"，不是"依赖"）。

---

## 3. 对外契约

### 3.0 长连接握手鉴权（无状态）

Gateway 的 `JwtFilter` 早已改成"解析 JWT 签名 + 过期时间"的无状态校验，不再查 Redis 的 `user:authorities`。Socket 握手现在用同一套规则（[SocketAuthenticator](../services/message-service/src/main/java/com/weave/message/common/security/SocketAuthenticator.java)）：

- 校验内容：**签名 + `exp`**（`parseSignedClaims` 过期直接抛异常），不访问 Redis；
- token 两种传法，浏览器与原生客户端都能用：
  - 查询参数：`/socket.io/?token=<jwt>`
  - 请求头：`Authorization: Bearer <jwt>`
- 失败返回 `FAILED_AUTHORIZATION`，握手阶段就被拒，不建立连接、不登记在线态。

> **残留风险（有意为之）**：JWT 是短时效凭证，但连接不会因为 token 到期而自动断开——握手时有效即可。要强制"到期即断"需要额外的定时清扫（遍历连接、比对 `exp` 后 `disconnect`），代价是前端必须在重连前先刷新 token，否则会进入"用过期 token 反复重连"的循环。当前选择不做，靠 token 短时效控制窗口。

### 3.1 私信域

| 方法 | 路径 | 说明 |
| :--- | :--- | :--- |
| `GET` | `/api/im/conversations` | 会话列表（按最后消息时间倒序） |
| `GET` | `/api/im/conversation/{id}/messages?cursorId=&limit=` | 历史消息，游标分页（`cursorId` 可省略表示从最新开始） |
| `GET` | `/api/im/health` | 健康检查 |

Socket 事件（事件名不变，前端私信部分只需换 HTTP 路径）：

| 方向 | 事件 | 载荷 |
| :--- | :--- | :--- |
| C → S | `message:send` | `{ toId, content }`，服务端 ACK |
| S → C | `message:push` | `{ toId, message }`，`message` 含 `id`、`conversationId`、`fromUserId`、`content`、`createTime` |
| C → S | `message:read` | `{ conversationId, messageId }` |

### 3.2 通知域

| 方法 | 路径 | 说明 |
| :--- | :--- | :--- |
| `GET` | `/api/notification/list?type=&cursorId=&limit=` | 通知列表，游标分页（`id` 倒序），`limit` 上限 50 |
| `GET` | `/api/notification/unread-count` | `{ total, byType: { LIKE: 3, COMMENT: 1 } }` |
| `POST` | `/api/notification/read` | `{ ids: [1,2] }` 或 `{ type: "LIKE" }` |
| `POST` | `/api/notification/read-all` | 全部已读 |
| `GET` | `/api/notification/health` | 健康检查 |

Socket 事件：

| 方向 | 事件 | 载荷 |
| :--- | :--- | :--- |
| S → C | `notification:push` | 单条 `NotificationVo` |
| S → C | `notification:unread` | `{ total, byType }`（已读后也会广播，用于多端红点同步） |
| C → S | `notification:read` | `{ ids }` 或 `{ type }` |

**红点口径（两个独立入口 → 两个独立红点，不相加）**：

| 入口 | 红点 | 取数 |
| :--- | :--- | :--- |
| 聊天 | 会话未读之和 | `GET /api/im/conversations` 各项 `unreadMessageCount` 相加 |
| 通知 | `notification` 未读数 | `GET /api/notification/unread-count` 的 `total`（子 tab 可用 `byType`） |

两套未读存在不同表、走不同接口，点开各自清空，互不影响。只有当产品形态是"底部单个消息入口"时，才把两者相加成一个红点。

---

## 4. 通知怎么产生、怎么落库

```
点赞/收藏 ─ post.action ─┐
评论 ────── post.action ─┼─► post_action_queue_4 ─┐
回复 ────── notification.create ─────────────────┐│
关注 ────── notification.create ─────────────────┤│
审核结果 ── notification.create ─────────────────┤│
                                                 ▼▼
                              notification_create_queue（单点消费、手动 ACK）
                                             │  NotificationService.create()
                                             ▼
                                    notification 表（uk_dedup 幂等 + 聚合）
                                             │
                                             ▼
                            push.exchange（fanout，私信 / 通知共用一条管道）
                                             │
                     ┌───────────────────────┼───────────────────────┐
                     ▼                       ▼                       ▼
               instance-1 匿名队列      instance-2 匿名队列      instance-N 匿名队列
                     │                       │                       │
                     ▼                       ▼                       ▼
              PushConsumer（只有一个，按 event 分流）→ PushService.push(userId, event, payload)
```

关键点：

- **落库单点**：`notification_create_queue` 是一条持久队列，多实例竞争消费 → 一条消息只落库一次，不会重复。

> **v2 变更（长连接拆分）**：`PushConsumer` / `PushService` / `ConnectionRegistry` / 在线态已拆到独立服务 **ws-service**，
> message-service 只保留 `PushGateway`（生产侧：把事件发到 `push.exchange`）。
> 上面图中的最后两行现在运行在 ws-service 里，接口细节见 [ws-service-split-plan.md](ws-service-split-plan.md)。

- **推送广播**：fanout + 每实例一条 `AnonymousQueue` → 每个实例都收到一份，各自推自己持有的连接（旧 `chat_push_queue` 是竞争消费，用户连在别的实例上就丢推送）。
- **手动 ACK 只给落库消费者**：`RabbitListenerConfig` 里单独定义了 `notificationContainerFactory`（`AcknowledgeMode.MANUAL`），失败 `basicNack` 进死信；推送消费者保持 AUTO，推失败只记日志。
- **先提交再发 MQ**：`AfterCommit.run(...)`（`com.weave.model.util.AfterCommit`）包住所有"写库 + 发消息"的地方，避免事务回滚后已经发出通知。

### 聚合与幂等

唯一键 `uk_dedup(user_id, type, biz_type, biz_id)`，命中时 `actor_count + 1`、刷新触发者、重新置为未读：

| 场景 | biz_type | biz_id | 效果 |
| :--- | :--- | :--- | :--- |
| 点赞 | `POST` | 帖子ID | 一个帖子只有一行，"张三 等 12 人赞了你的帖子" |
| 收藏 | `POST` | 帖子ID | 同上 |
| 评论 | `POST` | 帖子ID | 一个帖子的多条评论聚合成一行 |
| 回复 | `POST` | 帖子ID | 具体回复的评论ID在 `payload.commentId` |
| 关注 | `USER` | 关注者ID | 反复关注/取关不刷屏 |
| 审核 | `DRAFT` | 草稿ID | 每次审核结果覆盖文案 |

> 评论/回复的 `bizId` 用帖子ID而不是评论ID：评论ID是 MongoDB 的 ObjectId（字符串），而 `biz_id` 是 `BIGINT`。代价是"同一帖子的多条回复聚合成一条"，收益是不用为两种 ID 类型做字段分裂。

### 未读数

**不用 INCR/DECR**。聚合写入让"这条算不算新未读"难以判定，计数器一旦漂移只能人修。改为：

- 数据库为唯一事实来源（`COUNT(*) WHERE user_id=? AND is_read=0 GROUP BY type`，走 `idx_user_read`）
- Redis 缓存 60 秒，键 `notification:unread:{userId}`
- 任何写操作（新增/已读/全部已读）直接 `DELETE` 缓存

最坏情况只是多一次 COUNT，不存在对不上的可能。

---

## 5. MQ 拓扑变化

| 项 | 旧 | 新 |
| :--- | :--- | :--- |
| 私信推送 | `topic_exchange` + `chat.push` → `chat_push_queue`（竞争消费） | 统一走 `push.exchange`（fanout）+ 每实例匿名队列 |
| 通知落库 | — | `notification.exchange` + `notification.create` → `notification_create_queue`（+ `notification_create_queue_dlq`） |
| 通知推送 | — | 同一条 `push.exchange`，靠 `event = notification:push / notification:unread` 区分 |
| 帖子行为 | 3 条队列 | 4 条队列（新增 `post_action_queue_4` + 死信，只给通知用） |
| `MQUtil` | `pushChatMessage` | `push(PushTaskDto)` / `sendNotification` |

> **迁移必做**：`chat_push_queue` 曾在 broker 上被声明过，改完后它仍会留在那里（没人消费）。上线前确认队列深度为 0，然后在 RabbitMQ 控制台删除，否则以后排障会被这个孤儿队列误导。

---

## 6. 上线步骤

1. **建库 + 迁表**：执行 [docs/sql/message-service.sql](sql/message-service.sql)。它做三件事：建 `weave-message`、原子 `RENAME TABLE` 把私信三表搬过来并加 `im_` 前缀、建 `notification`。旧库 `weave-chat` 先别删，观察 7 天。
2. **停旧实例**：下线所有 `chat-service`，确认 Nacos 里没有残留实例（否则网关 `lb://message-service` 之外还有旧路由会误导排查）。
3. **删孤儿队列**：确认 `chat_push_queue` 深度为 0 后删除。
4. **启动**：`mvn -pl services/message-service spring-boot:run`；确认 Nacos 出现 `message-service`，日志里有 `notificationContainerFactory` 相关的监听容器启动。
5. **检查交换机/队列**：应看到 `push.exchange`、`notification.exchange`、`notification_create_queue`(+`_dlq`)、`post_action_queue_4`(+`_dlq`)，以及一条 `spring.gen-*` 匿名队列（Spring 的 `AnonymousQueue` 默认前缀，实例下线即被 broker 删除）。
6. **回归**：私信收发→推送→未读→列表→已读；点赞他人的帖子→对方收到通知→红点+1→点开已读→红点归零。

---

## 7. 前端迁移清单

- [ ] `GET /api/chat/conversations` → `GET /api/im/conversations`
- [ ] `GET /api/chat/conversation/{id}/messages` → `GET /api/im/conversation/{id}/messages`
- [ ] 新增通知中心页面，对接 `/api/notification/*`
- [ ] 长连接不变（还是 `/socket.io?token=`），私信 `message:*` 的载荷结构也不变（`mvn` 侧只换了投递方式），但新增监听 `notification:push` 与 `notification:unread`
- [ ] 聊天入口红点：`/api/im/conversations` 里各会话 `unreadMessageCount` 求和
- [ ] 通知入口红点：`/api/notification/unread-count` 的 `total`。两者**独立**，不相加、不互相清零；只有"合并成单个消息入口"时才求和
- [ ] 点开通知列表后调用 `POST /api/notification/read`（或直接 `read-all`），并处理 `notification:unread` 的回推

---

## 8. 测试

```bash
# 纯单测，不需要中间件（10 个用例）
mvn -pl services/message-service test -Dtest=NotificationRendererTest,DomainBoundaryTest

# 全量编译
mvn -DskipTests install
```

- `NotificationRendererTest`：文案渲染与聚合（单人 / 多人 / 生产者给定文案 / 缺昵称兜底 / 空值安全）
- `SocketAuthenticatorTest`：握手鉴权（查询参数 / Authorization 头 / 无 token / 乱码 / 过期 / 换密钥签发 / 缺 userId）
- `DomainBoundaryTest`：两域互不依赖
- `ImServerTest`：`@SpringBootTest` 冒烟，需要本地 MySQL / Redis / RabbitMQ / Nacos

---

## 9. 已知取舍 / 本次没做

| 项 | 现状 | 后续 |
| :--- | :--- | :--- |
| 通知保留期 | 无限增长 | 定时任务按 `create_time` 保留 90 天，`DELETE ... LIMIT 1000` 分批删 |
| 离线推送 | 不做，用户下次拉列表 | 需要时接 APNs / FCM |
| 通知偏好设置 | 不做，全部通知都会落库 | 加 `notification_setting` 表 + 落库前过滤 |
| 社团通知 | `CLUB` 类型已预留，暂无生产者 | 社团动态/活动开始时接入 |
| `@提及` | `MENTION` 类型已预留，需要评论内容解析 @ | 接入时在 comment-service 解析并发送 |
| 会话列表缓存 | `@RedisCacheable` 标在私有方法上，实际不生效（Spring 代理不拦自调用） | 抽到独立 Bean 或改用显式缓存 |
| 连接不随 token 过期断开 | 握手时有效即可，之后一直在线 | 定时清扫比对 `exp` 后 `disconnect`；需前端配合"重连前先刷新 token" |
| 多实例部署 | 只有单实例；`socketio.port` 写死 4302、网关 ws 路由硬编码 `http://localhost:4302`，起第二个实例会端口冲突且收不到握手 | 端口改成 `${SOCKETIO_PORT:4302}`、网关 ws 路由改 `lb://message-service`、客户端强制 `transports: ['websocket']`（否则 polling 需要粘性会话） |
