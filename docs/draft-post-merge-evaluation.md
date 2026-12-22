# draft-service 与 post-service 合并 · 难度 / 可行性 / 推荐度评估

> **实施状态（后续更新）**：本评估推荐的 **B 方案（合并 + 单库 + 去 saga）已落地**，并与「上传控制面独立为 file-service」一起完成。
> 实施记录见 [file-service.md](file-service.md)，建库脚本见 [sql/content-single-db.sql](sql/content-single-db.sql)；本文保留为当时的评估结论。
> **口径修正（2026-12-20）**：这一轮只完成了**进程 / 单库 / 去 saga**；草稿与帖子仍是两个实体、两张表、两套状态机，不叫“领域合并完成”。真正的单 `Post` 聚合 / 单表 / 单 ID / 单状态机已在 [post-content-merge-plan.md](post-content-merge-plan.md) 落地（旧表迁移见 [sql/post-content-merge.sql](sql/post-content-merge.sql)）。

> 评估对象：`services/draft-service`（草稿-审核-发布链路）与 `services/post-service`（已发布帖子读写与互动）
> 评估方式：静态代码走查 + 配置/依赖对比 + 网关路由核对 + 前端契约核对 + **本地 MySQL 实际库结构探查**；未做运行时启动验证
> 一句话结论：**技术上很可行（低难度），但"该不该合"取决于动机——现在合并的真正价值不是省端口，而是顺手把一条本来就不该跨服务的 2 段 MQ 事务合并成一次本地事务，并修掉 draft-service 当前连库就报错的 schema 漂移。**

---

## 0. 结论速览

| 问题 | 结论 |
| --- | --- |
| 难度 | **低–中**。两个服务各约 1.7k 行主代码，依赖重合度极高，**零 Feign 互调、零共享表、零共享 Redis Key**，唯一耦合是 2 条 MQ 消息 |
| 可行性 | **高**。前端契约（`/api/post/**`、`/api/draft/**`）本来就是分离的，合并后可零前端改动；帖子表现有 125 行、草稿表 0 行，数据迁移几乎无成本 |
| 推荐度 | **6.5 / 10 —— 有条件推荐**。建议做，但必须按「合并 + 单库 + 去掉 MQ saga」的完整形态做；如果只是把两个 jar 塞进一个进程、保住双库和两条队列，那是**负收益** |
| 工作量 | **4–6 人天**（含回归；砍掉迁库步骤可压到 3–4.5）；其中"合并本身的增量"约 **2.5–4 人天**，因为修 draft 的库（P0）在两种方案里都要做 |
| 最大前置 | draft-service 当前**大概率跑不通**：`weave-draft` 库里只有 `draft` 一张表，且列名是 `tittle`、`update_time`，与实体 `title`/`updatedTime` 不一致；`draft_resource`、`draft_upload_record` 两张表**不存在** |
| 最大风险 | 两个 `@EnableStateMachineFactory` 的默认 bean 名都是 `stateMachineFactory`，不显式命名会启动失败；`@EnableScheduling` 漏加会让清理任务**静默不执行** |
| 排序建议 | 先修 draft 的库，再合并；不要为了"少起一个服务"而合并 |

---

## 1. 现状盘点

### 1.1 职责边界（比想象中干净）

| 维度 | draft-service | post-service |
| --- | --- | --- |
| 一句话职责 | **投稿**：草稿 CRUD → 提交审核 → 管理员领取/通过/驳回 → 通知发布 | **已发布内容**：读写分离（CQRS）、详情/热门/最新/推荐、点赞/收藏/浏览、ES 同步、行为消息 |
| 状态机 | `DRAFT → PENDING → APPROVED / REJECTED → ARCHIVED`（5 态） | `PUBLIC → HIDDEN / DELETED`（3 态） |
| 存储 | MySQL `weave-draft` | MySQL `weave-post` + Redis（帖子 hash、点赞/收藏集合、浏览 ZSet） |
| 对外 | 11 个端点（草稿 9 + 文件 2） | 18 个端点（帖子 12 + 互动 4 + 文件 2） |
| 端口 | 4701 | 4700 |
| 主代码 | 33 个 Java 文件 / ~1.74k 行 | 35 个 Java 文件 / ~1.73k 行 |
| 测试 | 1 个类 / 127 行（纯 Mockito） | 3 个类 / 956 行（`PostServiceTest` 为 `@SpringBootTest`） |

两个服务**各占一半**，体量对等，谁吞谁都没问题。

### 1.2 相互耦合面（只有 2 条消息）

全仓库检索确认：**没有任何 Feign 客户端指向 draft-service**；post-service 的 3 个 Feign 客户端分别指向 user / club / recommend（[PostQueryServiceImpl.java:42-44](../services/post-service/src/main/java/com/weave/post/service/impl/PostQueryServiceImpl.java#L42-L44)）。

跨服务交互只有一条"审核通过 → 发布"的 2-段式 saga：

```
draft.approve()
  ├─ 状态机 PENDING→APPROVED，落库
  └─ MQ: draft.publish            → draft_publish_queue        (+DLQ)
                                    ↓
                          post.publishFromDraft()
                            ├─ insert post + post_resource
                            ├─ MQ: post → ES 同步（保留，跨服务）
                            └─ MQ: draft.publish.result → draft_publish_result_queue (+DLQ)
                                    ↓
                          draft.handlePublishResult(): 回写 publishedPostId，状态 → ARCHIVED
```

相关代码：[DraftServiceImpl.approve()](../services/draft-service/src/main/java/com/weave/draft/service/impl/DraftServiceImpl.java#L147-L158)、[sendPublishMessage()](../services/draft-service/src/main/java/com/weave/draft/service/impl/DraftServiceImpl.java#L322-L333)、[DraftPublishMessageConsumer.java](../services/post-service/src/main/java/com/weave/post/consumer/DraftPublishMessageConsumer.java)、[publishFromDraft()](../services/post-service/src/main/java/com/weave/post/service/impl/PostCommandServiceImpl.java#L50-L84)、[DraftPublishResultConsumer.java](../services/draft-service/src/main/java/com/weave/draft/consumer/DraftPublishResultConsumer.java)。

**这是整份评估的核心**：这条 saga 保护的是一个**本来可以一次 DB 事务完成**的动作（同一篇内容从"审核通过"变成"已发布"）。为了它付的代价是：2 个交换机绑定 + 2 条队列 + 2 条 DLQ + 2 个消费者 + 1 个 DTO 的回执协议 + 最终一致性窗口。

### 1.3 依赖差异（合并 pom 的增量只有 1 个）

| 依赖 | draft | post | 说明 |
| --- | --- | --- | --- |
| nacos / openfeign / loadbalancer / resilience4j / web / mysql / druid / mybatis-plus | ✅ | ✅ | 完全一致 |
| exception / common / mybatis-plus / security / rabbitmq starter | ✅ | ✅ | 完全一致 |
| redis-spring-boot-starter | ✅ | ✅ | 一致（但见下方配置差异） |
| file-spring-boot-starter | ✅ | ✅ | `minio-spring-boot-starter` 由它传递依赖，**不需要单独声明** |
| minio-spring-boot-starter | ✅ 显式声明 | ❌ | 冗余声明，合并后可直接删 |
| **thumbnailator** | ✅ | ❌ | **唯一真实增量**（[ImageCompressUtil.java](../services/draft-service/src/main/java/com/weave/draft/util/ImageCompressUtil.java) 用它做质量压缩） |
| spring-statemachine-core | ✅ | ✅ | 一致，但会撞 bean 名，见 §3.2 |

### 1.4 配置差异（合并 yml 的 5 处冲突）

| 配置项 | draft | post | 合并处理 |
| --- | --- | --- | --- |
| `server.port` | 4701 | 4700 | 取 4700（网关路由与文档改动更小） |
| `spring.datasource.url` | `weave-draft` | `weave-post` | **决策点**：单库 or 双数据源，见 §4 |
| `spring.data.redis` | **未配置**（走默认 localhost:6379） | ✅ 已配 | 用 post 的；顺手修掉 draft 的隐性默认值 |
| `weave.file.direct-upload.*` | ✅ 完整 9 项 | ❌ | 迁入合并后的 yml |
| `weave.jwt.secret` | ❌ 无 | ✅ 有 | 取 post 的（draft 未配但实际未被使用） |
| `spring.application.name` | draft-service | post-service | 影响 Nacos/Zipkin/指标名，需同步文档 |

### 1.5 数据库实况（本地 `127.0.0.1:3306` 实测）

| 库 | 表 | 行数 | 备注 |
| --- | --- | --- | --- |
| `weave-draft` | `draft` | **0** | 列名为 `tittle`（拼写）、`update_time`（非 `updated_time`） |
| `weave-draft` | `draft_resource` | **不存在** | DDL 在 [docs/sql/direct-upload.sql:9-11](sql/direct-upload.sql#L9-L11)，未执行 |
| `weave-draft` | `draft_upload_record` | **不存在** | 同上，未执行 |
| `weave-post` | `post` | **125** | 与实体完全一致 |
| `weave-post` | `post_resource` | **4** | 与实体一致 |

全库外键：**0 条**（`weave-draft`、`weave-post` 均无 FK）。→ 合并库没有任何约束需要拆除或重建。

> **重要发现**：`Draft` 实体字段是 `title` / `updatedTime`（[Draft.java:27](../services/draft-service/src/main/java/com/weave/draft/model/entity/Draft.java#L27)、[:34](../services/draft-service/src/main/java/com/weave/draft/model/entity/Draft.java#L34)），MyBatis-Plus 会生成 `title` / `updated_time` 的列名；而库里是 `tittle` / `update_time`。且实体没有 `@TableField` 覆盖。**这意味着当前 `saveDraft` / `getDraftDetail` 一旦真正执行就会抛 SQL 异常**。`draft_resource`、`draft_upload_record` 缺表则让"带资源的草稿保存"和"每日 03:00 清理任务"必然失败（[DraftUploadCleanupTask.java](../services/draft-service/src/main/java/com/weave/draft/task/DraftUploadCleanupTask.java)）。

**这改变了决策基线**：用户面对的不是"能跑的两服务 vs 合并"，而是"跑不通的两服务 vs 合并"。修 schema 的工作量在两种方案里都要付。

### 1.6 前端契约（合并不需要改前端）

前端 API 层已按路径分文件（`src/api/draft.ts`、`src/api/post.ts`），所有调用都是 `/api/draft/**` 与 `/api/post/**` 前缀，**没有一处感知服务实例名**。

只要合并后保留两个路径前缀（网关一条路由同时匹配 `/api/post/**,/api/posts/**,/api/draft/**`），前端**零改动**。这是本方案最划算的一点。

### 1.7 历史包袱

`PostApiStatus` 里还留着 `SAVE_DRAFT_SUCCESS` / `SUBMIT_SUCCESS` / `APPROVE_SUCCESS` / `REJECT_SUCCESS` 四个草稿时代的死枚举（[PostApiStatus.java:20-23](../services/post-service/src/main/java/com/weave/post/model/enums/PostApiStatus.java#L20-L23)）。这是拆分时没清干净的残留——合并不但不用还这笔债，还能顺手清掉。

---

## 2. 合并的收益与代价

### 2.1 收益（按真实价值排序）

| # | 收益 | 强度 |
| --- | --- | --- |
| 1 | **发布动作变成一次本地事务**：`APPROVED` 与 `post` 落库原子提交，消除"审核通过了但帖子没生成""草稿永远停在 APPROVED"这类不一致 | ★★★★ |
| 2 | **删掉一段自造 saga**：2 队列 + 2 DLQ + 2 消费者 + 1 回执 DTO 协议全部消失，可靠性问题从"最终一致"降级为"单库事务" | ★★★★ |
| 3 | **单库**：`draft_resource → post_resource` 的"发布时转移引用"可以一条 SQL 完成，也不再需要 [direct-upload-evaluation.md §4.6](direct-upload-evaluation.md) 里说的"跨库对账成本高、收益低" | ★★★ |
| 4 | 少一个进程 / 端口 / Nacos 实例 / Zipkin 服务名 / banner / 独立 yml，本地演示内存与启动时间下降 | ★★ |
| 5 | 修掉 draft 的两处配置缺陷（无 Redis 配置、无 `weave.jwt.secret`）与 schema 漂移 | ★★ |
| 6 | 业务语义更内聚：审稿与发布本来就是同一 Bounded Context（"内容"），拆开后反而是"一个聚合被切成两半" | ★★ |

### 2.2 代价

| # | 代价 | 强度 |
| --- | --- | --- |
| 1 | **故障域合并**：上传/压缩（Thumbnailator 会把整图解码进堆）与热门帖子读链路进同一个 JVM，一次 OOM 会同时打挂浏览和投稿 | ★★★ |
| 2 | **论文/答辩叙事**：服务数 12 → 11，几乎不改变架构故事；但会少掉"跨服务 MQ 事务 + 回执补偿"这个可讲的点（注意：`post.action → user/recommend`、`post → ES`、`comment → post` 三条 MQ 仍在，叙事不至于塌） | ★★ |
| 3 | 部署单元变大：`post-service` 从"读多写少的查询服务"变成"含文件上传的内容服务"，容量与滚动升级粒度变粗 | ★★ |
| 4 | 改名成本：Nacos 服务名、网关路由 id、README 端口表、部署脚本、Zipkin 面板 | ★ |

对毕业设计而言，代价 1 与代价 2 是唯一值得犹豫的两条；代价 3、4 是一次性成本。

---

## 3. 难度分解

### 3.1 分项难度

| # | 工作项 | 难度 | 说明 |
| --- | --- | --- | --- |
| 1 | 包结构合并（`com.weave.draft` + `com.weave.post` 进同一启动类） | 低 | 两个 `@Mapper` 接口扫描不冲突（都用 `@Mapper` 而非 `@MapperScan`） |
| 2 | 状态机配置共存 | **中** | 见 §3.2，不处理必然启动失败 |
| 3 | 定时任务启用 | **中（陷阱）** | 见 §3.3，漏了不报错 |
| 4 | pom 合并 | 低 | 只加 `thumbnailator`，删冗余 `minio` 声明 |
| 5 | yml 合并 | 低 | 5 处冲突，见 §1.4 |
| 6 | 数据库归一 | 低–中 | 数据几乎为空，见 §4 |
| 7 | saga → 本地事务 | 中 | 改动集中在 `approve()` / `publishFromDraft()` 两处，但要想清楚回执语义 |
| 8 | 网关路由收敛 | 低 | 2 条路由合 1 条；`BloomFilter` 的 bypass 列表可去掉 `draft` |
| 9 | 回归测试 | 中 | 上传、直传、审核领取并发、发布、ES 同步、点赞收藏缓存 |
| 10 | 文档/部署同步 | 低 | README 端口表、模块说明、目录树 |

### 3.2 具体坑 ①：两个状态机工厂撞 bean 名

两个配置类都标了 `@EnableStateMachineFactory`（无参）：

- [DraftStateMachineConfig.java:19](../services/draft-service/src/main/java/com/weave/draft/config/DraftStateMachineConfig.java#L19)
- [PostStateMachineConfig.java:20](../services/post-service/src/main/java/com/weave/post/config/PostStateMachineConfig.java#L20)

核对 `spring-statemachine-core:4.0.0` 的实现：`@EnableStateMachineFactory` 的 `name()` 默认值是 `{"stateMachineFactory"}`，`AbstractImportingAnnotationConfiguration` 会**直接以该值注册 Bean 定义**。

- 两个注解 → 都想注册名为 `stateMachineFactory` 的 Bean → Spring Boot 3.3 默认 `spring.main.allow-bean-definition-overriding=false` → **`BeanDefinitionOverrideException`，启动直接失败**。
- 即使放开覆盖，也只剩一个状态机，另一个服务的 `StateMachineFactory<...,...>` 注入会拿到错误类型。

**修复（必须做，2 行）**：

```java
@EnableStateMachineFactory(name = "draftStateMachineFactory")   // DraftStateMachineConfig
@EnableStateMachineFactory(name = "postStateMachineFactory")    // PostStateMachineConfig
```

两个 `StateMachineService` 的注入点本来就是泛型精确的（`StateMachineFactory<DraftStatus, DraftStateEvent>` / `StateMachineFactory<PostStatus, PostStateEvent>`，见 [DraftStateMachineService.java:27](../services/draft-service/src/main/java/com/weave/draft/service/DraftStateMachineService.java#L27)、[PostStateMachineService.java:29](../services/post-service/src/main/java/com/weave/post/service/PostStateMachineService.java#L29)），所以命名后泛型解析可以正常工作——**这是可行性的关键支撑**：不需要改写状态机，只需命名。

### 3.3 具体坑 ②：`@EnableScheduling` 漏加 = 清理任务静默消失

draft 的启动类有 `@EnableScheduling`（[DraftMainApplication.java:12](../services/draft-service/src/main/java/com/weave/draft/DraftMainApplication.java#L12)），post 的**没有**（[PostMainApplication.java](../services/post-service/src/main/java/com/weave/post/PostMainApplication.java)）。

合并若以 post 为主，`DraftUploadCleanupTask` 上的 `@Scheduled` 不会报错、不会告警，**只是永远不执行**——孤儿直传文件会无上限堆积，属于典型的"上线三个月后才发现"的问题。

### 3.4 具体坑 ③：`CacheAspect` / 缓存注解的跨域影响

post 用 `@RedisCacheEvict` / `@RedisCacheable`（[FileUrlService.java:23](../services/post-service/src/main/java/com/weave/post/service/FileUrlService.java#L23)、[PostCommandServiceImpl.java:90](../services/post-service/src/main/java/com/weave/post/service/impl/PostCommandServiceImpl.java#L90)），draft 完全不用缓存注解。合并后切面会同时代理两类 Bean——behavior 一致，风险很低，但要注意 draft 的 `DraftServiceImpl` 上有类级 `@Transactional`，而 `@RedisCacheEvict` 也是 AOP，**代理顺序**在多切面下需要跑一次冒烟确认。

### 3.5 具体坑 ④：MQ 自产自消（如果偷懒不改 saga）

如果合并后保留两条队列，会出现 `post-service` 自己发、自己收的循环。功能上能跑，但：

- 审核通过后接口返回 200 时，帖子**还没生成**（要等 MQ 往返），前端刷新可能看不到；
- 同进程内多一层序列化 + 线程调度，纯属白付成本；
- 队列名、DLQ 名仍暗示"跨服务"，误导后来人。

所以 §4 的推荐方案里，**去 saga 是必选项，不是可选项**。

---

## 4. 三种落地方案对比

| 维度 | **A. 只换进程（保留双库 + 双队列）** | **B. 合并 + 单库 + 去 saga（推荐）** | **B'. 合并 + 单数据源跨 schema 限定** | **C. 不合并，只修 draft bug** |
| --- | --- | --- | --- | --- |
| 代码改动 | 小（≤1 人天） | 中 | 小 | 极小 |
| 数据源配置 | **需双 DataSource + 双 SqlSessionFactory + 双事务管理器**（MyBatis-Plus 下最烦的一块） | 单数据源 | 单数据源，`@TableName("`weave-draft`.draft")` 反引号限定 | 不变 |
| 发布原子性 | ❌ 仍是 2 段 MQ | ✅ 单库事务 | ✅（同实例跨 schema 同一连接，事务成立） | ❌ |
| 复杂度净变化 | **上升**（一个进程里塞双库 + 队列自环） | 显著下降 | 略降 | 不变 |
| 数据迁移 | 无 | 2 张表搬迁（0 行）+ 建 2 张表 | 无 | 建 2 张表 |
| 故障域 | 合并（坏处）+ 复杂度（更坏） | 合并（坏处） | 合并 | 保持隔离 |
| 适用场景 | ❌ 不推荐 | **毕业设计正式方案** | 想 30 分钟先跑通、之后再迁库 | 只想止血 |

**为什么 A 最差**：你付出了"合并故障域"的全部代价，却没拿到"合并"的任何一项核心收益（原子事务、删 saga），反而多背一套多数据源配置。**合并不改 DB 和 MQ，等于纯亏。**

**B' 的价值**：MySQL 允许 `db.table` 跨库写法，且同一连接内跨 schema 事务是原子的。若不想立刻迁表，先 `@TableName("`weave-draft`.draft")` 拿到原子性，是成本最低的过渡。缺点是表名里带反引号和连字符、数据库名成为代码常量，长期不可接受。

**推荐 B**：`weave-draft` 里只有 `draft` 表且**0 行**，`draft_resource` / `draft_upload_record` 还没建。迁表成本实际为**零**——这不是"迁移"，是"直接在建表时改个库名"。

---

## 5. 推荐方案的分步落地（B）

| 阶段 | 内容 | 人天 |
| --- | --- | --- |
| P0 基线修复 | 在 `weave-draft` 建 `draft_resource`、`draft_upload_record`；把 `tittle → title`、`update_time → updated_time` 改名（或给实体加 `@TableField`）；先单独起 draft 验证 CRUD + 直传可用 | 0.5–1 |
| P1 模块合并 | `com.weave.draft.**` 平移到 `post-service`（保留子包名以免全量改 import）；pom 加 `thumbnailator` 删冗余 `minio`；启动类补 `@EnableScheduling`；两个 `@EnableStateMachineFactory` 显式命名；yml 取并集 | 1–1.5 |
| P2 单库化 | 在 `weave-post` 建 `draft` / `draft_resource` / `draft_upload_record`（修正列名）；删掉 draft 的 datasource 配置；确认无跨库引用 | 0.5 |
| P3 去 saga | `approve()` 内联 `publishFromDraft()` 逻辑（同一 `@Transactional`）；删 2 个 `@RabbitListener`、2 个 DTO、`MQUtil` 的 2 个方法、`RabbitMQConfig` 里 8 个 Bean（4 队列 + 4 绑定，注意该文件在共享 starter 里，改动会下发到所有服务）；**保留** `post → ES` 同步消息 | 0.5–1 |
| P4 网关与文档 | 合并两条路由为 `Path=/api/post/**,/api/posts/**,/api/draft/**`；`BloomFilter` bypass 去掉 `draft`；README 端口表/目录树/模块表；`services/pom.xml` 移除 `draft-service` 模块 | 0.5 |
| P5 回归 | 见 §7 验收清单 | 1–1.5 |
| **合计** | | **4–6** |

若砍掉 P2（先用 B' 过渡），可压缩到 **3–4.5 人天**。

> 与 §0 的 4–6 人天一致。注意：**P0 在方案 C 里也要做**，所以"合并的增量成本"其实是 P1–P4，约 **2.5–4 人天**。

---

## 6. 风险清单

| # | 风险 | 影响 | 对策 |
| --- | --- | --- | --- |
| 1 | 两个 `@EnableStateMachineFactory` 撞 `stateMachineFactory` bean 名 | 启动即失败，且报错信息指向 Bean 覆盖，不易联想到状态机 | 显式 `name=`；单测里加一个 `@SpringBootTest` 上下文加载用例，让这类问题在 CI 暴露 |
| 2 | `@EnableScheduling` 漏加 | 清理任务静默不跑，孤儿文件堆积 | 启动日志断言定时任务注册；或给任务加首次执行的 INFO 日志 |
| 3 | 上传/压缩与读链路同进程 | 一张 200MB 视频或批量压缩导致 OOM，热门列表一起挂 | 保留 multipart 上限、`max-video-size: 200MB` 只对直传生效；必要时给上传线程池限并发 |
| 4 | 合并把"双库"改"单库"时漏改列名 | 草稿保存仍报 SQL 异常，误判为合并引入的回归 | P0 先修、先验证，再做 P1 |
| 5 | saga 改本地事务后，ES 同步失败导致"库里有、搜不到" | 搜索缺结果 | ES 同步本来就走 MQ（跨服务，必须保留）；接受最终一致，或加补偿任务 |
| 6 | 审核领取的分布式锁逻辑受影响 | `draft:claim:*` 用 Redisson，draft 原本无 Redis 配置 | 合并后统一用 post 的 `spring.data.redis`；`CacheKeyUtil.buildLockKey` 前后缀不与 post 冲突（已核对 `draft:claim:cache` / `draft:claim:global` 独立） |
| 7 | 前端/网关路径回归 | 404 | 合并后保留两个前缀；用 `api/draft.ts`、`api/post.ts` 里的全部路径做一遍冒烟 |
| 8 | 论文叙事丢失"跨服务事务"素材 | 答辩少一个点 | 保留 `post → ES`、`comment → post`、`post.action → user/recommend` 三条 MQ；论文里可把"从 saga 演进到本地事务"本身写成一次架构决策（更有说服力） |

---

## 7. 验收标准

- [ ] 合并后的单个进程能在 4700 端口启动，Nacos 只注册一个内容服务实例。
- [ ] `/api/draft`（POST/PUT/DELETE）、`/api/draft/{id}/submit`、`/api/draft/{id}/approve`、`/api/draft/{id}/reject`、`/api/draft/review/claim`、`/api/draft/file/presign` 全部可用。
- [ ] 审核通过后，同一事务内 `draft.status = ARCHIVED` 且 `draft.published_post_id` 非空、`post` 表新增一行；**kill 进程后再起，不出现"APPROVED 但没有帖子"的孤儿记录**。
- [ ] `draft_resource` / `draft_upload_record` 正常写入；`weave.file.direct-upload` 清理任务在 03:00 执行且有日志。
- [ ] 两个状态机各自独立生效：非法状态跃迁仍抛 `StateMachineException`（例如 PUBLIC 直接 RESTORE、DRAFT 直接 APPROVE）。
- [ ] 帖子侧 18 个端点（hot/new/detail/batch/hidden/hide/restore/like/unlike/collect/uncollect/recommend/url/url-batch 等）行为与合并前一致。
- [ ] 点赞/收藏缓存（`post:hash:*`、`user:liked:posts`、`user:collected:posts`）刷新正常，`@RedisCacheEvict` 仍生效。
- [ ] ES 同步消息仍发出，`search-service` 能收到新帖。
- [ ] 前端 `api/draft.ts` + `api/post.ts` 全部路径 200，无 404。
- [ ] `mvn -pl services/post-service test` 全绿（含原 post 的 3 个测试类 + draft 的 1 个）。
- [ ] RabbitMQ 管理台不再出现 `draft_publish_queue` / `draft_publish_result_queue` 及其 DLQ（或确认已清空并删除）。

---

## 8. 推荐程度与最终建议

### 8.1 打分

| 维度 | 评分 | 理由 |
| --- | --- | --- |
| 技术可行性 | **9 / 10** | 无 Feign、无共享表、无共享缓存键，唯一硬障碍（状态机 bean 名）有明确两行修复 |
| 实现难度（越高越好做） | **8 / 10** | 4–6 人天，且主体是机械搬运；真正的思考量在 P3 的事务边界 |
| 收益 | **7 / 10** | 原子发布 + 删 saga + 单库是实的；省端口/省进程是虚的 |
| 风险 | **7 / 10**（越高越好） | 故障域合并是唯一实质风险；其余均为一次性成本 |
| **综合推荐度** | **6.5 / 10** | **有条件推荐：按 B 做值得，按 A 做不如不做** |

### 8.2 建议

**做，但按这个顺序：**

1. **先修 draft（P0）**。它现在是坏的：库里 `tittle` / `update_time` 与实体不匹配，`draft_resource`、`draft_upload_record` 两张表根本不存在。不修，合并只是把坏掉的代码搬个位置。
2. **合并按 B 做**：单库 + 去 saga。**如果只打算做 A（保留双库双队列），请直接放弃合并**——那是负收益，因为你会同时得到"多数据源复杂度"和"故障域合并"两个坏处，却拿不到任何好处。
3. **如果你想省事**：先用 B'（单数据源 + 反引号跨 schema 限定表名）在半天内拿到原子性，再排期迁表。但别让 B' 变成永久状态。
4. **如果你更想保住答辩里的"分布式事务"素材**：那就**不合并**，改做 P0 + 把 draft 的 Redis 配置补齐 + 给 saga 加补偿对账任务。这是一条自洽的路线，代价是长期维护两个服务、两套库、两条队列。

### 8.3 一句话

> **合并的难度不是问题（低），可行性也没问题（高）；真正的判断点是——你愿不愿意把"一条本不该存在的跨服务 saga"换成"一次数据库事务"。愿意，就按 B 做（推荐度 6.5/10）；不愿意，就别动，把精力放在修 draft 的 schema 上，那才是现在真正在流血的地方。**

---

## 评估局限

- 本文基于仓库当前代码/配置的**静态走查** + 本地 MySQL 的**结构探查**；未实际启动服务，因此"启动会因状态机 bean 名冲突失败"是基于 `spring-statemachine-core:4.0.0` 字节码的推断（`name()` 默认 `stateMachineFactory` + Boot 3.3 默认禁止 Bean 覆盖），P1 阶段必须实测确认。
- 行数为**实测** `COUNT(*)`（`weave-draft.draft` = 0，`weave-post.post` = 125，`weave-post.post_resource` = 4），非采样估算。
- 未评估线上流量与容量：当前 125 篇帖子的数据量下，"故障域合并"的代价只是理论上存在。
