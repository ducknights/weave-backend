# 内容模型真合并方案：draft 是 Post 的一个状态，不是第二个实体

> 基线：`weave-backend` 当前 `master`（`6d75dd6`）
> 范围：**只做 draft/post 的领域模型合并**（单聚合、单表、单状态机、单资源表）。
> **不包含**上一轮讨论的 `tmp/` 转正 / 生命周期改造；那件事在本方案落地后另开一轮。
> **实施状态（2026-12-20）：已落地。** P0–P5 全部完成：统一 `Post` 聚合/`post` 表/状态机/`post_resource`、删除 `com.weave.draft` 领域包、修复 `resourcesPath` 别名、本机 `weave-post` 已执行迁移（旧表改名为 `draft_legacy_20261220`、`draft_resource_legacy_20261220` 留存；迁移前整库备份在 `D:\Graduation Design\bak\weave-post_before_content_merge_20261220.sql`）。
>
> 实施结果与验证：
> - 迁移脚本：[docs/sql/post-content-merge.sql](sql/post-content-merge.sql)；在克隆库先用空草稿库跑通，再用 3 条草稿 + 归档草稿的构造数据验证过映射（草稿状态 1/2/4→4/5/6、资源元数据搬迁、已归档只合审核字段不重插、旧 public 全保留）。
> - 单元测试：`PostCommandServiceImplTest`、`PostQueryServiceImplTest`（含新增草稿查询用例）、`PostDraftLifecycleTest`、`PostStateMachineConfigTest`、`DraftDtoJsonTest`、`DraftUploadServiceImplTest`、`DraftChunkedUploadServiceImplTest` 全绿（mvn `-pl services/post-service -am test` 共 103 个用例，除下述环境项外通过）。
> - `PostServiceTest`：启动 Spring 上下文成功（需要本地 Redis）；其中 `view` 用例依赖 RedisJSON 模块，本机 Redis 5.0 无该模块仍报 `ERR unknown command JSON.GET`，与改造前基线相同，不是本次回归。
> - 真实本地 MySQL + Redis 冒烟（临时 `@SpringBootTest` + `@Transactional` 回滚，跑完删除）：DRAFT→PENDING→REJECTED→REVISE→PENDING→PUBLIC→HIDDEN→PUBLIC→DELETED 全程同一 `post_id`、`post` 行数不变（审核通过不新增行）、`review_remark` 可被清空；回滚后 `post` 仍 125 行、无测试残留。

---

> 以下是方案正文（决策依据与目标模型）；状态以本页顶部“实施状态”为准。

---

## 0. 一句话结论

现在 `draft` / `post` 只是**部署上合并、模型上没合并**：两套实体、两张表、两套状态枚举、两个状态机，
审核通过时把草稿置 `ARCHIVED`，再另外插一行 `post`（新 ID）、复制一份资源。

本方案把它们收成**一个 `Post` 聚合、一张 `post` 表、一个 ID、一个状态机**：
草稿态和发布态是同一行记录的不同状态，审核通过只做一次状态转换，不再插入新行、不再换 ID、不再复制资源。

---

## 1. 现状（为什么说没合并）

| 维度 | 现状 | 证据 |
| --- | --- | --- |
| 实体 | `Draft`、`Post` 两个实体、两张表 | [Draft.java](../services/post-service/src/main/java/com/weave/draft/model/entity/Draft.java)、[Post.java](../services/post-service/src/main/java/com/weave/post/model/entity/Post.java) |
| 状态枚举 | `DraftStatus`（DRAFT/PENDING/APPROVED/REJECTED/ARCHIVED）与 `PostStatus`（PUBLIC/HIDDEN/DELETED） | [DraftStatus.java](../services/post-service/src/main/java/com/weave/draft/model/enums/DraftStatus.java)、[PostStatus.java](../services/post-service/src/main/java/com/weave/post/model/enums/PostStatus.java) |
| 状态码 | 两套都从 1 开始：`1` 在 draft 是 DRAFT，在 post 是 PUBLIC | 同上 |
| 状态机 | 两个 `@EnableStateMachineFactory`，两个 `StateMachineService` | [DraftStateMachineConfig.java](../services/post-service/src/main/java/com/weave/draft/config/DraftStateMachineConfig.java)、[PostStateMachineConfig.java](../services/post-service/src/main/java/com/weave/post/config/PostStateMachineConfig.java) |
| 现状状态机也不完整 | draft 把 `APPROVED` 设成终态，但服务实际直接写成 `ARCHIVED`；`REJECTED→DRAFT` 也不经过状态机 | [DraftStateMachineConfig.java:26-29](../services/post-service/src/main/java/com/weave/draft/config/DraftStateMachineConfig.java#L26-L29)、[DraftServiceImpl.java:110-115,165-174](../services/post-service/src/main/java/com/weave/draft/service/impl/DraftServiceImpl.java#L110-L174) |
| 发布 | 审核通过时 `insert post` + 逐条 `insert post_resource` + 新生成 `postId`；草稿保留为 `ARCHIVED`，用 `published_post_id` 关联 | [DraftServiceImpl.java:162-181](../services/post-service/src/main/java/com/weave/draft/service/impl/DraftServiceImpl.java#L162-L181)、[PostCommandServiceImpl.java:58-88](../services/post-service/src/main/java/com/weave/post/service/impl/PostCommandServiceImpl.java#L58-L88) |
| 资源 | `draft_resource` 与 `post_resource` 两张表、两个 Mapper | [DraftResource.java](../services/post-service/src/main/java/com/weave/draft/model/entity/DraftResource.java)、[PostResource.java](../services/post-service/src/main/java/com/weave/post/model/entity/PostResource.java) |
| Java 包 | `com.weave.draft.*`（40 个主文件）与 `com.weave.post.*`（34 个主文件） | — |

`APPROVED` / `ARCHIVED` 不是业务状态，只是拆分留下的中间产物。真实生命周期是一条：

```mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> PENDING: SUBMIT
    REJECTED --> PENDING: SUBMIT
    PENDING --> REJECTED: REJECT
    REJECTED --> DRAFT: REVISE（编辑）
    PENDING --> PUBLIC: APPROVE（发布）
    PUBLIC --> HIDDEN: HIDE
    HIDDEN --> PUBLIC: RESTORE
    PUBLIC --> DELETED: DELETE
    HIDDEN --> DELETED: DELETE
    DELETED --> [*]
```

---

## 2. 目标与非目标

### 2.1 目标

1. **一个聚合**：`Post`（含草稿态）。删除 `Draft` 实体及 `DraftMapper`、`DraftResource`、`DraftResourceMapper`。
2. **一张内容表**：沿用 `post` 表（不改表名，减少外部引用改动），加审核字段，去掉 `draft`、`draft_resource`。
3. **一个 ID**：保存草稿时就生成 `post_id`，之后提交、驳回、再提交、通过、隐藏、恢复、删除全程同一个 ID。
   发布后 `draftId == postId`，外部引用（评论/点赞/收藏/推荐/搜索/通知/前端草稿 store）无需换主键。
4. **一个状态机**：`PostStatus` + `PostStateEvent`，所有状态变更都必须经过同一个 `PostStateMachineService`。
5. **一张资源表**：`post_resource` 吸收 `draft_resource` 的 `file_size`、`content_type`。
6. **Java 包也收口**：删除 `com.weave.draft` 包；保留的草稿接口/上传代码移到 `com.weave.post` 下（见 §3.5）。
7. **对外 API 路径与主要报文不变**：`/api/draft/**`、`/api/post/**` 继续可用，前端原则上零改动。

### 2.2 非目标

- 本轮**不实施**上传链路改造（file-service 公开签发、`tmp/` 转正、桶生命周期）——它是**第二阶段，必做，不是放弃**，顺序见 §9.1。本轮只保证现有上传代码随包迁移后照常工作；`draft_upload_record`、`DraftUploadService` 在模型合并期间保持现状，下一轮再收口到统一资源表上。
- 不改评论、推荐、搜索、通知等外部服务的协议与表；**不重新编号已有 `post_id`**。
- 不调整审核领取锁机制（仍用 Redisson，`draft:claim:{id}` 前缀可保留，成熟后再改名）。
- 不重写 `DraftApiStatus` / `PostApiStatus` 两套错误码（可后续清理，不影响本次结构）。
- 不做在线双写/平滑灰度——这是单机毕业设计项目，接受短暂停机维护窗口。

---

## 3. 目标模型

### 3.1 统一后的 `Post` 字段

| 字段 | 说明 | 变化 |
| --- | --- | --- |
| `post_id` | 内容 ID，创建草稿时分配 | 原 `post.post_id`；草稿的 `draft_id` 并入 |
| `user_id`、`club_id`、`title`、`content` | 正文 | `content` 需从 `VARCHAR(1000)` 放宽为 `TEXT`（draft 现在是 `TEXT`） |
| `status` | 统一状态，见 §3.2 | 原两张表各一套 |
| `review_remark`、`reviewer_id` | 审核信息 | 从 `draft` 并入 `post` |
| `published_time` | 首次通过审核、变成 PUBLIC 的时间 | **新增**。`created_time` 现在是草稿创建时间，不能再当“发帖时间”排序 |
| `view_count`、`like_count`、`collect_count`、`comment_count` | 互动计数，草稿态为 0 | 不变（DB 默认 0） |
| `created_time`、`updated_time` | 创建/更新时间 | 不变；`updated_time` 由 DB 自动更新 |

删除的列/表：`draft.published_post_id`、`draft`、`draft_resource`。

`post_resource` 目标结构：`id, post_id, resource_path VARCHAR(255), file_size, content_type`。
（现状 `post_resource.resource_path` 只有 `VARCHAR(100)`，比 `draft_resource` 的 255 窄，必须一起放宽。）

### 3.2 统一 `PostStatus`

**保留已有帖子状态码不动**，把草稿态排到 4/5/6：

| 常量 | code | desc（`@JsonValue`） | 说明 |
| --- | --- | --- | --- |
| `PUBLIC` | 1 | 公开 | 已发布可见，可互动 |
| `HIDDEN` | 2 | 隐藏 | 已发布但不可见 |
| `DELETED` | 3 | 删除 | 终态 |
| `DRAFT` | 4 | 草稿 | 可编辑 |
| `PENDING` | 5 | 审核中 | 不可编辑 |
| `REJECTED` | 6 | 审核驳回 | 可编辑，回到 DRAFT |

- 删除 `APPROVED`、`ARCHIVED`；没有“已归档”这种状态。
- 旧 `draft.status` 的 1/2/4 分别映射到 4/5/6；旧 3（APPROVED）理论上不会落库，预检若发现即中止人工核对；旧 5（ARCHIVED）不迁移为状态，它对应的就是已存在的 post 行。
- `DraftStatus`、`PostStatus` 合并为一个 `PostStatus`；`DraftStateEvent`、`PostStateEvent` 合并为一个 `PostStateEvent`，统一放在 `com.weave.post.model.enums`。
- `DraftVo.status` 序列化出来的 desc 对 DRAFT/PENDING/REJECTED 与现在完全一致（草稿/审核中/审核驳回），前端不受影响；
  `PostDetailVo` 本来就不返回 status。

### 3.3 单一状态机

一个 `@EnableStateMachineFactory`、一个泛型为 `<PostStatus, PostStateEvent>` 的 `StateMachineService`；
只把 `DELETED` 设为 `end`，**不要**把可继续流转的 `PUBLIC`/`APPROVED` 设为终态。

| 事件 | 允许的 From → To | 触发入口 | 附带动作 |
| --- | --- | --- | --- |
| `SUBMIT` | `DRAFT → PENDING`、`REJECTED → PENDING` | `PUT /api/draft/{id}/submit` | 清理/保留审核备注按现逻辑 |
| `REVISE` | `REJECTED → DRAFT` | `PUT /api/draft/{id}` 编辑被驳回稿 | 清 `review_remark`（保持现逻辑） |
| `REJECT` | `PENDING → REJECTED` | `PUT /api/draft/{id}/reject` | 写 `reviewer_id/review_remark`，释放领取锁，事务后通知 |
| `APPROVE` | `PENDING → PUBLIC` | `PUT /api/draft/{id}/approve` | 写审核信息 + `published_time=now`；释放锁；事务提交后发 ES 同步、通知、Bloom 登记、清帖子详情缓存 |
| `HIDE` | `PUBLIC → HIDDEN` | `PUT /api/post/{id}/hide` | 发 ES HIDE；清缓存 |
| `RESTORE` | `HIDDEN → PUBLIC` | `PUT /api/post/{id}/restore` | 发 ES RESTORE；清缓存（现状缺 `@RedisCacheEvict`，一并补） |
| `DELETE` | `PUBLIC → DELETED`、`HIDDEN → DELETED` | `DELETE /api/post/{id}` | 发 ES DELETE；清缓存 |

原则：

- **业务方法里禁止直接 `setStatus(...)` 落库**，一律 `sendEvent` 后用返回值更新；`approve()` 不再“先设 APPROVED 再改 ARCHIVED”，直接 PENDING→PUBLIC。
- `trySendEvent` 的“吞异常返回当前状态”语义只留给确需幂等的调用方，写接口一律使用 `sendEvent`，非法流转抛 `StateMachineException`（由现有全局异常处理映射）。
- 编辑已发布帖子（`PUT /api/post/{id}`）按当前产品行为**只改 title/content、不改状态、不重新送审**；即“内容更新”不是状态事件。若以后要“编辑后重新审核”，再加一个 `PUBLIC → PENDING` 的事件即可，不影响表结构。

### 3.4 默认业务规则（方案按此写；要改请先拍板）

| # | 规则 | 默认 |
| --- | --- | --- |
| D1 | 每个用户同时只能有一篇草稿 | 只统计 `status IN (DRAFT, PENDING, REJECTED)`，**不能用 `status != PUBLISHED`** 或 `!= ARCHIVED` 的老判断，否则用户发过帖就不能再存草稿 |
| D2 | `PUT /api/draft/{id}` | 仅 `DRAFT`、`REJECTED` 可编辑；`REJECTED` 编辑时经 `REVISE` 回 `DRAFT`；`PENDING/PUBLIC/HIDDEN/DELETED` 拒绝 |
| D3 | `DELETE /api/draft/{id}` | 仅从未发布的 `DRAFT/PENDING/REJECTED` 可物理删除（保持现行为）；`PUBLIC/HIDDEN/DELETED` 必须走 `/api/post/{id}` 的 `DELETE` 事件，**绝不能误删已发布帖子** |
| D4 | `PUT /api/post/{id}` | 仅 `PUBLIC/HIDDEN` 的作者可改 title/content；`DELETED` 不可改；草稿态不归此接口 |
| D5 | `GET /api/post/user/{userId}` | 只返回 `PUBLIC`（现状只按 userId 查，合并后会把草稿/驳回稿泄露出来，必须加过滤） |
| D6 | 已发布帖子直接编辑 | 保持现状：不重新送审、状态不变；`updated_time` 刷新，但 `published_time` 不变、“最新”列表不因编辑而置顶 |
| D7 | 状态码 | 按 §3.2 保留 `PUBLIC=1/HIDDEN=2/DELETED=3`，新草稿态用 4/5/6 |
| D8 | 草稿创建时间 vs 发帖时间 | 新增 `published_time`；`GET /api/post/new` 改按 `published_time DESC`；已有已发布帖子回填 `published_time = created_time` |

### 3.5 目标包结构

删除整个 `com.weave.draft` 领域包，保留的代码迁入 `com.weave.post`：

```
com.weave.post
├─ controller/
│   ├─ PostController            # /api/post/**（不变）
│   ├─ DraftController           # /api/draft/** 草稿/审核对外门面（保留类名/路径，改为调用统一服务）
│   ├─ DraftFileController       # 文件相关接口（本轮不动逻辑，只迁包；后续跟 tmp 方案再改名）
│   └─ ActionController
├─ service/
│   ├─ PostCommandService / Impl # 吸收 saveDraft/updateDraft/deleteDraft/submitForReview/approve/reject
│   ├─ PostQueryService / Impl   # 吸收 getDraftDetail/claimPendingDraft
│   ├─ PostStateMachineService   # 唯一状态机服务
│   ├─ DraftUploadService / ...  # 上传验收/登记，保留（不是 draft 聚合）
│   └─ ...
├─ model/entity/ Post, PostResource, DraftUploadRecord
├─ model/enums/  PostStatus, PostStateEvent, PostApiStatus, DraftApiStatus, ...
├─ mapper/ PostMapper, PostResourceMapper, DraftUploadRecordMapper
├─ task/ DraftUploadCleanupTask
└─ ...
```

可直接删除的类（不再有引用）：

`Draft`、`DraftResource`、`DraftMapper`、`DraftResourceMapper`、`DraftStatus`、`DraftStateEvent`、
`DraftStateMachineConfig`、`DraftStateMachineService`、`DraftService`、`DraftServiceImpl`、
`DraftPublishMessageDto`；`PostCommandService.publishFromDraft()` 方法及其实现一并删除。

`DraftController`、`DraftDto`、`DraftVo`、`ReviewDto`、`DraftApiStatus` 等**对外契约类先保留名字和路径**，
仅移动到 `com.weave.post.*`；前端无感。`DraftFileController`/`DraftUpload*` 等与上传相关的类保留，
它们只是名字里带 draft，不是第二个内容聚合，等下一轮上传改造时再统一改名。

---

## 4. 数据迁移

### 4.1 本地库基线（2026-12-20 实测 `127.0.0.1:3306`）

| 表 | 行数 | 备注 |
| --- | --- | --- |
| `weave-post.post` | 125 | 全部 `status=1`（PUBLIC） |
| `weave-post.post_resource` | 4 | `resource_path VARCHAR(100)` |
| `weave-post.draft` | 0 | — |
| `weave-post.draft_resource` | 0 | — |
| `weave-post.draft_upload_record` | 0 | 保留不动 |
| `weave-draft.draft`（旧库残留） | 0 | 不参与迁移 |

**本机数据迁移几乎是空操作**，迁移脚本主要是把结构和通用 SQL 写对，方便别的环境/演示时重跑。
真正工作量在代码与业务规则，不在搬数据。

### 4.2 DDL（迁移时执行，示意）

```sql
-- 内容表：放宽正文，补审核与发布时间
ALTER TABLE post
  MODIFY COLUMN content TEXT NULL,
  ADD COLUMN review_remark VARCHAR(500) NULL,
  ADD COLUMN reviewer_id BIGINT NULL,
  ADD COLUMN published_time DATETIME NULL,
  ADD KEY idx_post_status_published (status, published_time);

UPDATE post SET published_time = created_time WHERE published_time IS NULL;

-- 资源表：放宽路径长度，并吸收草稿资源的元数据
ALTER TABLE post_resource
  MODIFY COLUMN resource_path VARCHAR(255) NULL,
  ADD COLUMN file_size BIGINT NULL,
  ADD COLUMN content_type VARCHAR(100) NULL;
```

（可选的索引清理：现有 `post_user_id_index` 与 `post_user_id_status_index` 前缀重复，核实无查询依赖后可删前者；
`post_created_time_index` 在“最新”改为按 `published_time` 后可替换，不是必须。）

### 4.3 迁移步骤（通用版本）

> 全程停 post-service，避免旧代码继续写 draft 表。DDL 在 MySQL 会自动提交，**先备份后变更**。

**① 预检（必须全部通过）**

```sql
-- 两表 ID 撞号（理论上不会，撞了要人工处理）
SELECT COUNT(*) FROM draft d JOIN post p ON p.post_id = d.draft_id;
-- 异常草稿状态（仅允许 1 DRAFT / 2 PENDING / 4 REJECTED / 5 ARCHIVED；3 APPROVED 不应落库）
SELECT COUNT(*) FROM draft WHERE status NOT IN (1,2,4,5);
-- 非归档草稿却挂着 published_post_id
SELECT COUNT(*) FROM draft WHERE status IN (1,2,4) AND published_post_id IS NOT NULL;
-- 归档草稿却没有对应的 post 行（数据不一致，人工核对）
SELECT COUNT(*) FROM draft d WHERE d.status=5
  AND (d.published_post_id IS NULL OR NOT EXISTS (SELECT 1 FROM post p WHERE p.post_id=d.published_post_id));
```

**② 备份**：`mysqldump` 整个 `weave-post`（或 `CREATE TABLE ... LIKE + INSERT SELECT` 备份 post / post_resource / draft / draft_resource）。

**③ 执行 §4.2 DDL。**

**④ 归档草稿（status=5 ARCHIVED）：只把审核信息补回它对应的 post，不重新插入内容**

```sql
UPDATE post p
JOIN draft d ON d.status = 5 AND d.published_post_id = p.post_id
SET p.reviewer_id  = COALESCE(p.reviewer_id, d.reviewer_id),
    p.review_remark = COALESCE(p.review_remark, d.review_remark);
-- 内容以 post 当前快照为准（它可能已被 updatePost 编辑过）；post_resource 已是权威资源，不再复制 draft_resource。
-- 核对完成后这些归档草稿行直接随旧表一起归档。
```

**⑤ 未发布的草稿（DRAFT/PENDING/REJECTED）搬进 post，沿用 draft_id 作为 post_id**

```sql
INSERT INTO post
  (post_id, user_id, club_id, title, content, status,
   review_remark, reviewer_id, published_time,
   view_count, like_count, collect_count, comment_count,
   created_time, updated_time)
SELECT d.draft_id, d.user_id, d.club_id, d.title, d.content,
       CASE d.status WHEN 1 THEN 4 WHEN 2 THEN 5 WHEN 4 THEN 6 END,
       d.review_remark, d.reviewer_id, NULL,
       0, 0, 0, 0, d.created_time, d.updated_time
FROM draft d
WHERE d.status IN (1, 2, 4);

-- 未发布草稿的资源迁到统一资源表
INSERT INTO post_resource (post_id, resource_path, file_size, content_type)
SELECT r.draft_id, r.resource_path, r.file_size, r.content_type
FROM draft_resource r
JOIN draft d ON d.draft_id = r.draft_id
WHERE d.status IN (1, 2, 4);
```

**⑥ 核对后归档旧表（先改名不直接 DROP，留回滚依据）**

```sql
RENAME TABLE draft TO draft_legacy_20261220,
              draft_resource TO draft_resource_legacy_20261220;
-- draft_upload_record 保留原名原结构
```

**⑦ 数据核对**

- 迁移后 `post` 行数 = 原 `post` 行数 + 原 `draft` 中 status∈(1,2,4) 的行数；原 public 帖子逐行 `post_id` 不变。
- `post` 中 `status IN (DRAFT,PENDING,REJECTED)` 的行数 = 迁移草稿数；`post_resource` 行数 = 原行数 + 迁移的未发布草稿资源数。
- 抽查发布过的旧帖：`published_time` 非空、`post_id` 与原帖一致、详情/点赞/收藏仍可访问。
- 稳定运行后（如一周）再 DROP `*_legacy_*` 备份表。

### 4.4 回滚

- **首选整库备份恢复**：停服务 → 恢复迁移前 `weave-post` 备份 → 回滚应用版本 → 清 Redis 帖子相关缓存。
- 因为旧代码依赖 `draft` 表，一旦新代码写入过新草稿/审核操作，回滚会丢这部分数据；迁移当天先在副本库验证，正式库变更后尽早冒烟。
- 旧表改名只是留存，不是在线回滚方案（新代码已经新增/修改了 post 行）。

---

## 5. 代码改造清单

### 5.1 实体 / 枚举 / Mapper

- `Post` 增加 `reviewRemark`、`reviewerId`、`publishedTime`；`status` 类型换成统一 `PostStatus`；其余不变。
- `PostResource` 增加 `fileSize`、`contentType`。
- `PostStatus` 重写为六态（§3.2）；`PostStateEvent` 增加 `SUBMIT/REVISE/APPROVE/REJECT`，保留 `HIDE/RESTORE/DELETE`。
- 删除 `Draft*` 实体/Mapper/Enum/Config/Service（列表见 §3.5）；`PostMapper`、`PostResourceMapper` 保留，资源查询改为统一表。
- `DraftUploadRecord`、`DraftUploadRecordMapper`、`DraftUploadService`、`DraftChunkedUploadService`、`DraftUploadCleanupTask` 保留（仅可能迁包）。

### 5.2 命令服务（把 DraftServiceImpl 的六件事并进 PostCommandService）

| 方法 | 改造要点 |
| --- | --- |
| `saveDraft(userId, DraftDto)` | 插 `post`：`status=DRAFT`、计数 0、`postId` 由 MyBatis-Plus `ASSIGN_ID` 生成；草稿上限查询改成 `status IN (DRAFT,PENDING,REJECTED)`；资源仍走 `draftUploadService.validateResources` + `markReferenced`；写 `post_resource`（带元数据） |
| `updateDraft(id,userId,DraftDto)` | `requireOwned` + 只允许 DRAFT/REJECTED（§3.4 D2）；REJECTED 经 `REVISE` 事件转 DRAFT 并清驳回备注；覆盖式替换 `post_resource`；旧资源仍 `markUnreferenced`；**不再操作 `DraftMapper`** |
| `deleteDraft(id,userId)` | 只允许未发布状态（D2/D3）；把资源 `markUnreferenced`，删 `post_resource` 行与 `post` 行（物理删）；不能再像现在那样删到已发布内容 |
| `submitForReview(id,userId)` | `sendEvent(SUBMIT)`，更新 status；其余不变 |
| `approve(id, reviewerId, remark)` | `sendEvent(APPROVE)`（PENDING→**PUBLIC**）；同一次 update 写审核信息 + `published_time=now`；删掉 `publishFromDraft` 的 insert/copy；释放领取锁；`AfterCommit` 发 ES PUBLISH、通知、Bloom 登记；**清该 id 帖子详情缓存**；通知 payload 里 `draftId`/`postId` 都用同一个 id（保持字段让旧消费者可读） |
| `reject(id, reviewerId, remark)` | `sendEvent(REJECT)`，其余不变 |

查询侧（并入 `PostQueryService` 或原处保留但同包）：

- `getDraftDetail(userId)`：从 `post` 按 `user_id=? AND status=DRAFT` 查，转 `DraftVo`（`draftId=id`，`publishedPostId` 在非发布态可为 null）。
- `claimPendingDraft(reviewerId)`：从 `post` 按 `status=PENDING` 按 `updated_time` 升序（保持现排序）逐条抢 Redisson 锁，返回 `DraftVo`。锁前缀暂不改。
- `DraftVo` 保留 `draftId` 字段名（值即统一 id）；`publishedPostId` 在发布后可返回同一个 id，保持旧响应结构可读。
- `DraftController` 路径、方法签名、校验注解、`@PreAuthorize` 全部保持不变，只换注入的实现。

### 5.3 查询 / 缓存 / 周边任务（最容易漏的地方）

- **所有读路径必须按状态收口**：
  - `PostRepositoryImpl.selectPublishedPostByIds` 已过滤 `PUBLIC`（保持）；它是详情/批量/热门的统一入口。
  - `PostQueryServiceImpl.getNewPosts` 已过滤 `PUBLIC`，排序由 `created_time` 改为 `published_time`。
  - `getHiddenPostsByUserId` 仍查 `HIDDEN`。
  - **`getPostsByUser` 现在只按 userId**，必须加 `status = PUBLIC`（§3.4 D5）；否则草稿/驳回稿泄露。
  - `PostCommandServiceImpl.validatePost` 仍要求 `PUBLIC` 才能点赞/收藏/互动。
- **Redis 帖子详情缓存**（`PostRepositoryImpl` 的 `POST_DETAIL` JSON 缓存）：
  - 上线时清掉 `post:hash:*` 等帖子详情缓存，避免旧 `Post` JSON（旧枚举/旧字段）反序列化问题；或升缓存版本/等 TTL（不建议干等）。
  - 关键的“空对象缓存”问题：详情查询不到时会缓存 `Post.buildEmpty(id)`。合并后草稿的 id 在审核期间已被知道，若有人提前 `GET /api/post/{id}`，会缓存空占位；**APPROVE 必须清该 id 的详情缓存**，否则通过后短时间仍 404。`HIDE`、`RESTORE`、`DELETE`、`updatePost` 同样都在状态/内容变化后清缓存（`restorePost` 现状没有 `@RedisCacheEvict`，补上）。
- **ES 同步 / 通知 / Bloom**：
  - 发布仍只在 APPROVE 时发一次 `PostOperation.PUBLISH`（数据是同一行），改/隐/恢复/删沿用现有 MQ 操作；建议统一用 `AfterCommit`（至少保证回滚不发 ES/通知）。
  - `PostBloomSyncJob.fetchPage/fetchSince` 会扫到草稿/待审行。Bloom 只用于“不存在拦截”，加入草稿 ID 只是多一些 false positive，不泄露数据；建议顺手在两个查询里加 `status IN (PUBLIC,HIDDEN,DELETED)`（或接受现状，不是正确性问题）。
- **计数**：评论/点赞/浏览等仍按 postId 更新；非 PUBLIC 的 id 不会有合法互动。`PostMapper` 四条 `UPDATE ... WHERE post_id=?` 可不改；如需防御，可加 `AND status=1`。
- **搜索/推荐**：只接收已发布 postId，同一 ID 贯穿，协议不变；旧帖 ID 不变，索引无需重建。

### 5.4 API 兼容性

- `POST /api/draft` 返回的 `draftId` 就是新 `post_id`；之后 `/api/draft/{id}` 与 `/api/post/{id}` 用同一个数字，路径都不改。
- 审核通过后 `draftId == postId`，前端 release store 里的 `draftId` 可直接当帖子 ID 用；无需迁移。
- `DraftVo`、`DraftDto`、`ReviewDto` 字段名全部保留：`resPath` 字段的现存命名不一致问题另修（前端目前发 `resourcesPath`、后端是 `resPath`，见 §7 基线），不在这里偷偷改名。
- 旧已发布帖保持原 `post_id`，评论/点赞/收藏/推荐/搜索/通知/外链全部不变。
- 响应报文唯一的可见变化：草稿接口 `status` 不再出现 `"APPROVED"` / `"ARCHIVED"`（本来也没有正常的可观察路径）；`PUBLIC` 在 `/api/post/**` 中原本就不返回 status，无影响。

### 5.5 包迁移

- 先做实体/服务合并（上节），编译通过后再做 `com.weave.draft → com.weave.post` 的包移动；
  建议用 IDE Move + 全量 replace imports，启动类 `scanBasePackages`/`@EnableFeignClients(basePackages=...)` 去掉 `com.weave.draft`。
- 只迁需要保留的类；已删除的旧领域类不迁。用全局 grep 确认没有残留 `com.weave.draft` 引用、没有第二个 `@EnableStateMachineFactory`。

---

## 6. 分阶段实施

| 阶段 | 内容 | 完成标准 | 人天 |
| --- | --- | --- | --- |
| P0 基线与决策 | 确认 §3.4 的 D1–D8；修复已有 `resourcesPath/resPath` 字段错位；补一条当前可用的“上传→保存草稿→审核通过”端到端基线测试；备份库 | 现有行为有测试可对照；库备份可恢复 | 0.5–1 |
| P1 结构 + 状态机 | DDL 迁移脚本；`Post`/`PostResource` 扩展；统一 `PostStatus`/`PostStateEvent`；新单状态机与跃迁单测；旧 draft 状态机先留到 P2 | 迁移脚本在副本库通过；状态机允许/拒绝矩阵单测绿 | 1–1.5 |
| P2 聚合合并 | DraftServiceImpl 六方法并入 PostCommandService；查询并入 PostQueryService；删 `publishFromDraft` 与 `Draft*` 领域类；DraftController 只换委托 | 单进程启动；草稿 CRUD/提交/审核/发布/隐藏/恢复/删除全链路通过，且全程同一 ID | 1.5–2.5 |
| P3 查询与周边 | 补状态过滤（getPostsByUser 等）；`published_time` 排序；缓存清理/空对象；Bloom 过滤；ES/通知 AfterCommit；前端冒烟 | §7 验收清单通过；草稿不泄漏；旧帖列表/详情正常 | 1–1.5 |
| P4 包收口 + 清理 | 把保留的 draft 代码迁入 `com.weave.post`；删旧类/旧 Mapper/旧枚举；配置 import 清理；文档更新 | grep 无 `com.weave.draft`；`mvn test` 全绿 | 0.5–1 |
| P5 回归 | 迁移脚本演练 + 现有单测/新增单测 + 端到端回归 + 清理缓存 | 见 §7 | 0.5–1.5 |
| **合计** | | | **5–8.5 人天** |

> 前置提醒：基线的 `resourcesPath` / `resPath` 字段错位会导致资源列表静默丢失（前端 [draft.ts:16-22](../../weave-frontend/src/api/draft.ts#L16-L22) / [ReleaseEdit.vue:249-255](../../weave-frontend/src/views/post/create/ReleaseEdit.vue#L249-L255) 发 `resourcesPath`，后端 [DraftDto.java:21](../services/post-service/src/main/java/com/weave/draft/model/dto/DraftDto.java#L21) 是 `resPath`）。
> 不先修这个，草稿→资源的回归根本对不上；P0 必须先处理（加 `@JsonAlias("resourcesPath")` 或统一字段名二选一，推荐后端加 alias 兼容前端，再逐步统一）。

---

## 7. 测试与验收清单

### 7.1 状态机与业务规则

- [ ] 合法：DRAFT→PENDING、REJECTED→PENDING、PENDING→REJECTED、PENDING→PUBLIC、PUBLIC↔HIDDEN、PUBLIC/HIDDEN→DELETED 全部成功，落库状态正确。
- [ ] 非法：DRAFT→PUBLIC（跳审核）、REJECTED→PUBLIC、DRAFT→HIDE、DELETED→RESTORE/DELETE/PUBLIC、PENDING→HIDE 全部被拒并抛 `StateMachineException`。
- [ ] `approve`：`post` 总行数不变（不是新增一行），所有字段（草稿 ID、资源）保持同一行；`published_time` 非空；`status=PUBLIC`；`reviewer_id/review_remark` 写入；`draftId == postId`。
- [ ] `updateDraft`：`PENDING/PUBLIC/HIDDEN/DELETED` 拒绝；`REJECTED` 编辑后变 `DRAFT` 且驳回备注清空。
- [ ] `deleteDraft`：DRAFT/PENDING/REJECTED 可删（行 + 资源引用清理）；PUBLIC/HIDDEN 不可经此删。
- [ ] 单用户草稿上限：已有 1 篇 DRAFT/PENDING/REJECTED 时再存被拒；已有任意多篇 PUBLIC/HIDDEN/DELETED 时仍可存新草稿。
- [ ] `updatePost` 对 PUBLIC/HIDDEN 的作者可改标题/正文（状态不变、published_time 不变）；对 DELETED 或非作者被拒。

### 7.2 读路径与缓存

- [ ] new/hot/recommend/detail/batch 都不返回 DRAFT/PENDING/REJECTED；`GET /api/post/user/{id}` 只返回 PUBLIC。
- [ ] `getHiddenPosts` 仅本人 HIDDEN；匿名不能读详情（公共接口行为保持）。
- [ ] 提前 `GET /api/post/{草稿id}` 得到 404 后，APPROVE 再查能立即看到（空占位缓存已清）；HIDE/RESTORE/DELETE 后详情与列表即时符合预期。
- [ ] 旧帖（125 条）的 ID、内容、详情、列表、点赞/收藏、搜索文档仍正常；最新列表按 `published_time` 排序。
- [ ] 现有 `draft_upload_record`/上传流程仍可保存草稿并 `REFERENCED`；`draft_resource` 删除后引用它的代码为 0。

### 7.3 端到端

- [ ] 新用户：上传→保存草稿（拿到 id）→ `GET /api/draft` 取回资源和状态 DRAFT→编辑→提交→驳回→编辑（回 DRAFT）→再提交→管理员领取→通过→用同一个 id 查 `/api/post/{id}` 能看到；`post` 表只有这一行。
- [ ] 通过后前端直接用该 id 收藏/评论/隐藏/恢复/删除；通知里的帖子链接可打开。
- [ ] 管理员领取并发：两审核员只一个拿到；通过/驳回后领取锁释放且能再次被领取。
- [ ] 现有单测改造后全绿：PostCommandServiceImplTest、PostQueryServiceImplTest、PostServiceTest、DraftUpload* 24 用例；新增状态机合法/非法矩阵、草稿上限、approve 同 ID 单测。
- [ ] 迁移脚本：在带数据的副本库演练；重复执行有预检保护；回滚（备份恢复）可用。

---

## 8. 风险与对策

| # | 风险 | 影响 | 对策 |
| --- | --- | --- | --- |
| 1 | 所有 Post 查询都默认“表内全是已发布”，合并后泄露出草稿 | 高（未发布内容外泄） | 逐个查询显式状态范围；`getPostsByUser` 等补 `PUBLIC`；集成测试覆盖匿名/他人/本人读接口 |
| 2 | 复用 ID 后，“草稿 id 先被当帖子查过并缓存空对象”，通过后仍 404 | 中 | APPROVE/HIDE/RESTORE/DELETE/更新 全部清详情缓存；用缓存空对象测试用例覆盖 |
| 3 | 老判断 `status != ARCHIVED` 继续用于“只能有一个草稿” | 阻断用户发新草稿 | 改为明确集合 `DRAFT/PENDING/REJECTED`，写单测 |
| 4 | 两套状态码撞号 / 旧缓存反序列化失败 | 数据错乱或接口 500 | 按 §3.2 映射并迁移；上线清 Redis 帖子相关缓存；旧库备份 |
| 5 | DELETED 已发布帖子被 `/api/draft/{id}` 删除接口误操作 | 丢帖子 | 两套接口明确状态边界（§3.4 D3），服务层强制校验 |
| 6 | 用 `created_time` 当发帖时间，草稿久拖后批准导致排序错 | 列表顺序异常 | 新增 `published_time` 回填 + 改排序（§3.4 D8） |
| 7 | 旧帖 `post_id` 被重编号 → 评论/点赞/搜索外链失效 | 严重 | 旧帖保留原 `post_id`；只把未发布 `draft_id` 用作新内容 ID；迁移前后逐项核对 |
| 8 | ES/通知在事务回滚时已发 | 数据噪声 | 统一 `AfterCommit` 发送；发布只发一次 PUBLISH |
| 9 | 一次改动 74 个文件 + 包迁移，diff 大、易漏 | 返工 | 先 P1–P2 逻辑合并并测通，再单独 P4 做包移动；旧类删除用编译/ grep 兜底 |
| 10 | 未发布的旧草稿/审核中数据（其他环境）迁移映射错 | 数据丢失 | 通用迁移 SQL + 预检 + 副本库演练；本机 draft 为 0 行，风险仅在理论 |

---

## 9. 工作量汇总

**中等难度，5–8.5 人天（含回归）**。没有跨系统一致性的技术难点（全程本地 DB 事务），
难点在改动面广：状态机、命令/查询、缓存、迁移与业务规则要一起对齐。

对上一轮 `tmp/` 方案的关系：**两轮分开，先本方案，后上传改造**。
1. 先做本方案（统一聚合/表/状态机/资源表）；
2. 回归稳定后，再做 `file-service 公开签发 + tmp/ + confirm 转正`（届时资源表已是统一的 `post_resource`，确认/转正直接写它，不用改两遍）。
两项都做合计约 11–17 人天量级（上一轮上传估算 6–9 人天 + 本轮 5–8.5 人天，资源表与回归有一定复用），不建议同一个提交/同一轮发布里混做。

### 9.1 为什么先合并 draft/post，而不是先改上传链路

**结论：先本方案，再上传。** 理由按重要性排序：

1. **上传的 confirm/转正最终落在合并后的模型上。** 现在 `saveDraft` 的资源引用写 `draft_resource`（主键 `draft_id`）；合并后写的是统一的 `post_resource`（主键 `post_id`，草稿和已发布共用）。如果先做 tmp/转正，`DraftUploadService`/`DraftServiceImpl` 里那套 `validateResources → promote → 写 draft_resource → markReferenced` 要针对旧双表模型写一遍并测一遍；紧接着合并模型又得重写、重测一遍。**等于同一段核心逻辑做两次。**
2. **上传方案的最终 Key 设计依赖合并后的状态模型。** 上一轮讨论里的 `draft/{bizId}/...` 在合并后没有意义：那时已经没有一个独立的 draft 实体，`draftId == postId`，而且发布后内容还在同一行。先做上传会把临时前缀/目标路径设计在一个即将消失的模型上。合并后再做，Key 只需按 `res/{userId}/...` + 统一内容 ID 设计。
3. **两者风险性质不同，分开才能定位回归。** 本方案全程本地 DB 事务，风险是“查询漏过滤/状态规则”；上传方案是“DB + 对象存储”的一致性（copy/转正/补偿/生命周期），风险在跨系统失败窗口。混在一个发布里，一旦回归很难判断是模型合并还是上传转正引入的。
4. **现在做合并的搬迁成本最低。** 本地 `draft` / `draft_resource` 都是 0 行；先做上传会往旧 `draft_resource` 写入新数据，再合并还得给这些数据做迁移与验证。先合并则旧草稿数据迁移是空操作，合并后新上传直接写统一表。
5. **两轮的改动面几乎不重叠（除资源引用那一处）。** 合并要动：实体/状态机/命令服务/查询过滤/缓存；上传要动：file-service 公开签发、MinIO copy、业务 confirm、前端上传 API。`draft_upload_record` 只按 `object_name/user_id` 登记、不引用 `draft_id`，**模型合并可以原样保留它**，等上传改造时再决定删表；不会白做。

**唯一要提前做的上传相关修补**：P0 里修掉 `resourcesPath`/`resPath` 字段错位并补一条当前上传→保存草稿的端到端基线测试——这是两种顺序都绕不开的现存 bug，不涉及架构方向。若上传侧出现“立刻在流血”的问题（比如头像未确认对象无限堆积），先做局部止血（补清理任务/修字段），**不要把完整的 tmp 转正提前**。

---

## 10. 待确认（不影响结构，确认后按 D1–D8 执行）

1. 已发布帖子的编辑是否保持“直接改、不重新送审”？（默认：保持现状）
2. 草稿/审核中是否允许用户直接删除？（默认：DRAFT/PENDING/REJECTED 都可物理删，已发布走帖子删除事件）
3. `GET /api/post/user/{userId}` 是否只返回 PUBLIC？（默认：是，hidden 走 `/api/post/hidden` 本人接口）
4. 是否同意把“最新”排序切换到 `published_time` 并新增列？（默认：是）
