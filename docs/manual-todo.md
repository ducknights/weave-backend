# recommend-service 手动 TODO / 验收清单

> 这份文档只列**需要你手动执行**的部分：起环境、造数据、点接口、看管理台。
> 除了第 7、8 节里两个**临时验证性**的改动（cron、yml 参数，测完要改回），其余都不需要你改代码。
> 全程约 **30–40 分钟**，可以分两次做。
>
> 图例：`- [ ]` 待做 ｜ `- [x]` 已完成 ｜ 命令默认在仓库根目录 `D:\Graduation Design\weave-backend` 下执行（PowerShell）。

## 总览

| # | 事项 | 预计 | 必须 |
|---|---|---|---|
| 0 | 重新安装基础设施 jar（改了 CacheKey） | 2 min | ✅ |
| 1 | 起 MySQL / Redis / RabbitMQ / Nacos | 5 min | ✅ |
| 2 | 初始化 `weave-recommend` 库（仅换机器/重建库时） | 5 min | 视情况 |
| 3 | 起 recommend / post / user / club / gateway | 5 min | ✅ |
| 4 | 热门链路冒烟（含 Redis 键、分页、降级） | 5 min | ✅ |
| 5 | 造数据并验证行为写入（重复浏览、取消点赞） | 10 min | ✅ |
| 6 | 消息可靠性（DLQ、脏消息） | 5 min | 建议 |
| 7 | 推荐链路（相似度计算 + 推荐接口） | 10 min | ✅ |
| 8 | 配置项生效验证 | 5 min | 可选 |
| 9 | 提交前检查 | 5 min | ✅ |

> ⏱ 只有 10 分钟？按 **0 → 1 → 3 → 4** 走一遍，就能确认缓存、刷新和 Redis 降级是好的；造数据和推荐放到下一次。

---

## 0. 开始前：重新安装基础设施 jar

这次改了 `infrastructure/redis-spring-boot-starter` 里的 `CacheKey`，如果各服务用 `mvn spring-boot:run` 单独启动，它们会从本地 `.m2` 取旧 jar。

- [ ] 在仓库根目录执行一次（只跑推荐相关就够）：

```powershell
mvn -pl services/recommend-service,services/post-service -am install -DskipTests
```

> 以后只要改了 `infrastructure/**`，都要重新跑这条（或根目录 `mvn install -DskipTests`），否则服务用的是旧 jar。

- [ ] 确认 Java / Maven 版本：`mvn -v`（需要 JDK 17+，当前机器是 22）

---

## 1. 启动基础设施

| 组件 | 端口 | 用途 | 检查 |
|---|---|---|---|
| MySQL | 3306 | `weave-recommend` 等库 | 本机已在跑 |
| Redis | 6379 | 热门榜单缓存、相似度、点赞集合 | ☐ |
| RabbitMQ | 5672 / 15672 | 行为消息、死信队列 | ☐ |
| Nacos | 8848 | 服务注册与 Feign 发现 | ☐ |

- [ ] 启动 Redis / RabbitMQ / Nacos（用你平时的方式；没有现成环境可以用 Docker）：

```powershell
docker run -d --name redis   -p 6379:6379  redis:7
docker run -d --name rabbit  -p 5672:5672 -p 15672:15672 rabbitmq:3-management
# Nacos 用你已有的安装包或 docker，确认 8848 可访问
```

- [ ] 逐个确认端口：

```powershell
foreach ($p in 3306,6379,5672,8848) { "$p=" + (Test-NetConnection -ComputerName 127.0.0.1 -Port $p -InformationLevel Quiet -WarningAction SilentlyContinue) }
```

- [ ] RabbitMQ 管理台可打开：<http://localhost:15672>（账号密码见各服务 `application-dev.yml`，默认 `admin/admin`）

---

## 2. 初始化数据库（仅换机器 / 重建库时做）

本机已经加过索引了，**不要重复执行** `ALTER`（会报 `Duplicate key name`）。

- [ ] 建库：

```sql
CREATE DATABASE IF NOT EXISTS `weave-recommend` DEFAULT CHARSET utf8mb4;
```

- [ ] 建表（新库直接执行；已有表只执行最后的 `ALTER`）：

```sql
CREATE TABLE IF NOT EXISTS `user_action` (
  `id` bigint NOT NULL,
  `user_id` bigint DEFAULT NULL,
  `post_id` bigint DEFAULT NULL,
  `type` int DEFAULT NULL COMMENT '1=点赞 2=收藏 3=浏览',
  `created_time` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `user_action_user_id_post_id_type_uindex` (`user_id`,`post_id`,`type`),
  KEY `idx_created_post_type` (`created_time`,`post_id`,`type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

- [ ] 已有表的补索引：

```sql
ALTER TABLE `user_action` ADD INDEX `idx_created_post_type` (`created_time`,`post_id`,`type`);
```

- [ ] 验证索引生效：

```sql
SHOW INDEX FROM user_action;
EXPLAIN SELECT post_id, SUM(CASE type WHEN 1 THEN 3 WHEN 2 THEN 5 WHEN 3 THEN 1 END) AS w
FROM user_action
WHERE type IN (1,2,3) AND created_time >= NOW() - INTERVAL 7 DAY
GROUP BY post_id ORDER BY w DESC, post_id DESC LIMIT 500;
```

期望：`type=range`、`key=idx_created_post_type`、`Extra` 里有 `Using index`。

---

## 3. 启动服务

启动顺序：**Nacos → recommend / user / club / post → gateway**。

> 下面每条命令都会 `cd` 到对应服务目录，**每起一个服务请新开一个终端**，后面的验证命令都在仓库根目录执行。

- [ ] `recommend-service`（4800）

```powershell
cd services/recommend-service; mvn spring-boot:run
```

- [ ] `post-service`（4700）
- [ ] `user-service`（4100，已包含登录/注册认证；取消点赞也由它维护 Redis 集合，建议一起起）
- [ ] `club-service`（4500，热门列表拼社团名用，缺了会降级）
- [ ] `gateway`（80，需要管理员权限；80 被占用就把 `gateway/src/main/resources/application.yml` 里的 `server.port` 改成 8080）

- [ ] Nacos 控制台 <http://localhost:8848/nacos> → 服务列表里能看到 `recommend-service`、`post-service`

- [ ] 看 recommend-service 启动日志，60 秒内应出现：

```
热门榜单刷新完成，共 N 条
```

如果看到 `近 7 天无行为数据，热门榜单回退到...`，说明数据偏旧，属于正常兜底；
如果看到 `行为数据为空，跳过本次热门榜单刷新`，说明 `user_action` 表是空的，先做第 5 步造数据。

---

## 4. 热门链路冒烟（不需要登录）

- [ ] 直接调推荐服务拿 ID（绕过网关，最快）：

```powershell
curl.exe -s "http://localhost:4800/api/recommend/post?limit=10"
```

期望：返回 `[2070..., 2070..., ...]` 这样的 ID 数组，不是 `[]`。

- [ ] 走网关拿完整帖子信息：

```powershell
curl.exe -s "http://localhost:80/api/post/hot?pageNum=1&pageSize=10"
```

期望：`code=200`，`data` 里 10 条，每条 `createdTime` 不为空（不是空白卡片）。

- [ ] 检查缓存键：

```powershell
# 本机有 redis-cli 时
redis-cli get hot:post:list
redis-cli ttl  hot:post:list
# 或者 Redis 在 Docker 里
docker exec -it redis redis-cli get hot:post:list
docker exec -it redis redis-cli ttl  hot:post:list
```

期望：JSON 数组；TTL 在 60~120 秒之间。

- [ ] 分页边界：

```powershell
curl.exe -s "http://localhost:80/api/post/hot?pageNum=3&pageSize=10"
curl.exe -s "http://localhost:80/api/post/hot?pageNum=99&pageSize=10"
```

期望：第三页正常返回；第 99 页返回 `[]`（不再报错、也不会发大 limit 请求）。

- [ ] 降级验证：停掉 Redis → 再调一次 `/api/post/hot` → 仍然返回数据，日志出现 `读取热门榜单缓存失败，回源数据库`；然后把 Redis 起回来。

---

## 5. 造数据 + 验证行为写入

> 点赞/取消点赞的幂等判断依赖 Redis 里的 `user:liked:posts` 集合，由 **user-service** 维护，所以第 3 步要把它一起起起来。刷新过 Redis 的话，先打开任意帖子详情页触发一次缓存加载。

- [ ] 准备帖子 ID / 账号（用你平时测试的账号）：

```sql
SELECT post_id FROM `weave-post`.`post` WHERE status = 1 LIMIT 5;
SELECT id, email FROM `weave-user`.`users` LIMIT 5;
```

- [ ] 登录拿 token（PowerShell 用 `Invoke-RestMethod`，避免 curl 的引号转义坑）：

```powershell
$postId = 2070642550537314305        # 换成上面查到的真实帖子 ID
$login  = Invoke-RestMethod -Method Post -Uri "http://localhost:80/api/auth/login" `
            -ContentType "application/json" `
            -Body (@{ email = "you@example.com"; password = "你的密码" } | ConvertTo-Json)
$token  = $login.data.token.access_token
$uid    = $login.data.user.id
```

- [ ] 浏览、点赞、收藏各一次：

```powershell
# 浏览必须带 token，否则网关不会传用户身份，也就不会产生 VIEW 行为
Invoke-RestMethod "http://localhost:80/api/post/$postId" -Headers @{ Authorization = "Bearer $token" }
Invoke-RestMethod -Method Post "http://localhost:80/api/post/$postId/like"    -Headers @{ Authorization = "Bearer $token" }
Invoke-RestMethod -Method Post "http://localhost:80/api/post/$postId/collect" -Headers @{ Authorization = "Bearer $token" }
```

- [ ] SQL 验证（下面的 SQL 都在 `weave-recommend` 库执行；`<uid>`/`<pid>` 换成上面 `$uid`/`$postId` 的值，SQL 里不能用 PowerShell 变量）：

```sql
USE weave-recommend;
SELECT post_id, type, created_time FROM user_action WHERE user_id = <uid> ORDER BY type;
```

期望：同一 `post_id` 下 `type` 为 1/2/3 各一行。

- [ ] **重复浏览**：再请求 2~3 次详情页，然后查：

```sql
USE weave-recommend;
SELECT COUNT(*) FROM user_action WHERE user_id=<uid> AND post_id=<pid>;
SELECT type, created_time FROM user_action WHERE user_id=<uid> AND post_id=<pid> ORDER BY type;
```

期望：总行数仍是 3，`type=3` 那行的 `created_time` 被刷新；服务日志里**没有** `DuplicateKeyException` / `处理用户行为消息失败`。

- [ ] **取消点赞**（点赞后等 1 秒，让 user-service 先消费消息、把帖子加进 Redis 集合）：

```powershell
Start-Sleep -Seconds 1
Invoke-RestMethod -Method Delete "http://localhost:80/api/post/$postId/like" -Headers @{ Authorization = "Bearer $token" }
```

期望：`type=1` 行被删除，`type=3`（浏览）行还在。

- [ ] **再次点赞**：`POST .../like` → `type=1` 行重新出现（不会再报唯一键冲突）。

- [ ] RabbitMQ 管理台 → Queues → `post_action_queue_2` → `Unacked` 应为 0。

---

## 6. 消息可靠性（建议做）

- [ ] **失败进死信队列**：把 recommend-service 的 `application-dev.yml` 数据源密码改错 → 只重启 recommend-service（其他服务不动，否则点不了赞）→ 点赞一次 → 管理台 `post_action_queue_2_dlq` 多 1 条 → 改回密码并重启。

- [ ] **脏消息被丢弃**：管理台 → Exchanges → `topic_exchange` → Publish message：
  - routing key：`post.action`
  - properties：`content_type=application/json`
  - payload：

  ```json
  {"userId":1,"postId":1,"action":"not-exist"}
  ```

  期望：日志 `未知的操作类型: not-exist`，消息被 ack（Ready/Unacked 不堆积），不进 DLQ。

- [ ] **重放 DLQ**：管理台把 `post_action_queue_2_dlq` 的消息 Move 回 `post_action_queue_2`，确认数据补上。

---

## 7. 推荐链路（CF）

相似度矩阵默认每天 **凌晨 2:00** 计算一次，所以刚起服务时 `similar:post:*` 是空的，推荐会全部走热门兜底。想现在验证，二选一：

**方式 A（推荐，改 cron 临时触发）**

- [ ] 把 [SimilarityComputeTask.java:16](services/recommend-service/src/main/java/com/weave/recommend/task/SimilarityComputeTask.java#L16) 的 cron 临时改成每 5 分钟：

```java
@Scheduled(cron = "0 */5 * * * ?")
```

- [ ] 重启 recommend-service，等 5 分钟，日志出现：

```
帖子相似度计算完成（加权）！共计算 N 篇帖子的相似帖子
```

- [ ] 测完把 cron 改回 `0 0 2 * * ?` 并重启。

**方式 B（跑集成测试）**

- [ ] 基础设施全部就绪后：

```powershell
mvn -pl services/recommend-service test "-Dtest=SimilarityComputeTaskTest"
```

（这是 `@SpringBootTest`，依赖真实 Redis/Nacos/RabbitMQ；没有环境会直接失败。建议先停掉 recommend-service，避免两个消费者抢同一条消息）

**验证**

- [ ] 缓存键：`redis-cli keys "similar:post:*"` → 数量应接近有行为的帖子数

- [ ] 推荐接口（直连，`userId` 用第 5 步产生过行为的用户）：

```powershell
curl.exe -s "http://localhost:4800/api/recommend/post?userId=$uid&limit=10"
```

期望：10 个 ID，且不包含该用户已经交互过的帖子。

- [ ] 走网关拿帖子详情（需要 token）：

```powershell
Invoke-RestMethod -Method Post "http://localhost:80/api/post/recommend?limit=10" -Headers @{ Authorization = "Bearer $token" }
```

期望：10 条。**如果看到空白卡片（`title`/`createdTime` 为 null），属于已知未修项**（`getRecommendPosts` 还没做已删帖过滤），记下来即可。

- [ ] 冷启动：换一个从没交互过的用户 ID 调直连接口 → 应返回热门榜单那批 ID。

---

## 8. 配置项生效（可选，2 分钟）

- [ ] 把 [application.yml:49](services/recommend-service/src/main/resources/application.yml#L49) 里 `recommend.hot.max-limit` 改成 `50`，重启，调 `limit=100`，返回条数应 ≤50；测完改回 `200`。

- [ ] 或者把 `window-days` 改成 `[1, 7, 30]`，重启，日志里窗口兜底行为会变化。

> yml 改动需要重启才生效（没接 Nacos 配置中心 / `@RefreshScope`）。

---

## 9. 提交前检查

- [ ] 单测全绿：

```powershell
mvn -pl services/recommend-service test "-Dtest=RecommendServiceImplTest,ActionServiceImplTest,UserActionMessageConsumerTest,RecommendPropertiesTest"
```

期望：`Tests run: 19, Failures: 0, Errors: 0`。

- [ ] `git status` 确认没有把 `target/`、日志、临时文件带进去
- [ ] 如果你们有统一的建库脚本，把 `idx_created_post_type` 这条索引补进去
- [ ] `RecommendConstants.java` 已删除（配置迁到 yml），确认提交里没有残留

---

## 10. 已知未做项（不是这次的手动任务，供排期）

| 项 | 说明 | 影响 |
|---|---|---|
| `getRecommendPosts` 未过滤已删帖 | 热门已修，推荐还没修 | 推荐列表可能出现空白卡片 |
| `SimilarityComputeTaskTest` 是集成测试 | 无基础设施时 `mvn test` 会红 | CI/换机器跑测试会失败 |
| 无指标 | 缓存命中率、刷新耗时、DLQ 堆积都没有 | 出问题只能翻日志 |
| 方案 B 未做 | 时间衰减、归一化、新帖位 | 热门“当下性”一般，且没有效果对比数据 |

---

## 11. 排错表

| 现象 | 可能原因 | 处理 |
|---|---|---|
| 启动即失败，`RedisConnectionException` | Redis 没起 / 端口不对 | 先起 Redis，再起服务 |
| Nacos 里看不到服务 | Nacos 没起 / `server-addr` 不对 | 检查 8848 与 `application-dev.yml` |
| `/hot` 返回 `[]` | `user_action` 为空，或缓存刷新还没跑 | 查表行数；等 60s；看刷新日志 |
| `hot:post:list` 不存在 | 推荐服务没起来 / 刷新任务异常 | 看启动日志与 `定时任务：热门榜单刷新失败` |
| 取消点赞后 `type=1` 还在 | user-service 没起（Redis 集合没维护）或消息没消费 | 起 user-service；看 `post_action_queue_2` 堆积 |
| 点赞后 `user_action` 没新增 | recommend-service 没起 / 队列没绑定 | 看 `post_action_queue_2` 的消费者数 |
| 推荐全是热门结果 | 相似度矩阵为空 | 按第 7 步触发计算 |
| 网关 80 端口起不来 | Windows 需要管理员 / 端口占用 | 用管理员终端，或改 `server.port` 为 8080 |
| 控制台中文乱码 | PowerShell 编码 | 不影响运行，可用 `chcp 65001` |
| `mvn test` 整模块失败 | `SimilarityComputeTaskTest` 需要真实环境 | 只跑第 9 步指定的 4 个测试类 |

---

## 12. 一句话验收标准

做完上面 ✅ 后，满足这三条就算这个服务可交付：

1. `/api/post/hot` 能稳定返回非空、无空白卡片、翻页不重复；
2. 点赞/取消/重复浏览后，`user_action` 数据正确、消息不堆积、失败进 DLQ；
3. 有行为历史时 `/api/recommend/post` 返回个性化结果，冷启动回退热门。
