# 文件控制面独立为 file-service · 实施记录

> 对应决策：**方案 A（薄服务）**＋四个前置决策 D1–D4（其中 **D3 已在后续改造中反转**：读路径也收归 file-service）
> 配套变更：`draft-service` 并入 `post-service`（单库 `weave-post`、删掉 draft↔post 的 MQ saga），服务总数不变
> 状态：代码与建库已完成，`mvn -DskipTests install` 全绿；`@SpringBootTest` 类与 Redis 相关的用例需本地中间件（见 §7）
>
> **后续变更（2026-12-20）**：draft/post 已完成**领域模型真合并**——草稿不再是独立实体/表/`com.weave.draft` 包，而是统一 `Post` 的 `DRAFT` 状态；`draft_resource` 已并入 `post_resource`。本文中仍出现 `com.weave.draft.*`、`draft`/`draft_resource` 表、保留包名的描述属于当时的实施记录，现状以 [post-content-merge-plan.md](post-content-merge-plan.md) 与 [post-content-merge.sql](sql/post-content-merge.sql) 为准；上传链路本轮未改。
>
> **再一次变更（2026-12-20，上传链路改造）**：签发（presign / 分片）已从"业务服务代理"改为**前端直连 file-service** 的公开接口（`/api/file/presign`、`/api/file/multipart/*`），`/api/draft/file/**` 与 `/api/user/avatar/presign` 已删除；签发对象一律落在 `tmp/` 前缀，业务确认时调用 `/internal/file/promote` 幂等转正。本文第 3 节里"内部签发接口（/internal/file/presign、/multipart/*）"的描述已过时，现状见 [upload-tmp-promotion.md](upload-tmp-promotion.md)。

---

## 1. 落地后的形态

```
                     ┌────────────────────────────┐
浏览器 ──/api/draft/file/**─▶│ post-service（内容服务 4700）│
        （路径保持不变）      │  草稿 CRUD / 审核 / 发布      │
                             │  直传登记表 + 孤儿清理        │
                             │  保存草稿时本地 stat 校验      │
                             └──────────┬─────────────────┘
                                        │ Feign /internal/file/**
                                        ▼
浏览器 ──/api/file/url(s)──▶┌────────────────────────────┐
        （读 URL 签名）      │ file-service（4702）        │
                             │  对象 Key 策略 / presign    │
                             │  分片会话 / 类型·大小/有效期 │
                             │  读 URL 签名 + Redis 缓存    │
                             │  presign 配额（Redis）      │
                             │  无数据库、不碰文件字节       │
                             └──────────┬─────────────────┘
                                        │ 预签名（本地计算）
浏览器 ──────PUT 直传──────────────▶ MinIO
```

- **读路径已收归**：`GET /api/file/url`、`POST /api/file/urls` 统一由 file-service 签发，
  原 `GET /api/post/file/url`、`GET /api/post/file/url/batch`、`GET /api/user/avatar`、
  `POST /api/user/avatar/batch` 已删除；`file-spring-boot-starter` 整个模块一并删除。
- **写路径两级校验**：签发侧（file-service）决定"允许传什么"；验收侧（内容服务/用户服务）在保存/确认时用 `statObject` 复核（D2）。
- **上传路径前端零改动**：`/api/draft/file/**`、`/api/user/avatar/{presign,confirm}` 路径与报文都没变；
  **读 URL 路径变了**，前端统一改调 `/api/file/url(s)`。

服务数量：`draft-service` 消失、`file-service` 出现，总数不变；网关新增 `Path=/api/file/**` → `lb://file-service`。

### 1.1 读路径收归的代价（务必知道）

| 项 | 收归前（D3） | 收归后 |
| --- | --- | --- |
| file-service 挂掉 | 只有"申请上传 URL"失败 | **全站图片/视频取不到 URL（含已发布内容）** |
| 签名位置 | post/user 各自本地签名 | 只有 file-service |
| 模块数 | 多一个 `file-spring-boot-starter` | 少一个模块 |
| URL 稳定性 | Redis 缓存按 objectName | Redis 缓存按对象 Key；有效期改为服务端固定 3600s |

结论：这是一次**用读路径可用性换一致性**的取舍。要接住这个风险，file-service 必须按读路径标准部署
（≥2 副本、读 URL 走 Redis、网关单独配超时/降级），不能像纯上传控制面那样"挂了也不影响主流程"。

---

## 2. D1–D4 的最终实现

| 决策 | 内容 | 代码位置 |
| --- | --- | --- |
| **D1** 登记表留在内容服务 | `draft_upload_record` 与 `draft` 同库，`markReferenced` 仍在 `saveDraft` 的本地事务里 | `draft/mapper/DraftUploadRecordMapper.java`、`draft/service/impl/DraftUploadServiceImpl.java` |
| **D2** 保存校验本地化 | `validateResources` 用本地 `MinioUtil.statObject` + `DraftUploadPolicy`（验收白名单），事务里没有跨服务调用 | `draft/service/impl/DraftUploadServiceImpl.java#validateResources`、`draft/service/DraftUploadPolicy.java` |
| ~~**D3** 读路径保持本地~~ **已反转** | 读 URL 签名改由 file-service 统一提供（`/api/file/url(s)`），post/user 的 `FileUrlService` 已删除 | `file-service/controller/FileUrlController.java`、`file-service/service/FileUrlService.java`、`file-service/service/FileUrlCacheService.java` |
| **D4** 头像一起接 | 头像 presign 走 file-service（`UploadPurpose.AVATAR`），confirm 仍在 user-service 本地校验+写库+删旧头像 | `user/service/impl/AvatarUploadServiceImpl.java`、`upload/policy/AvatarUploadPolicy.java` |

### 2.1 为什么校验不回落成 RPC

`validateResources` 在 `saveDraft` 的 `@Transactional` 内。改成"每次保存都问 file-service"会把一次批量校验变成 N 次跨服务调用并挂在事务里；保留本地 `statObject` 至少和合并前的远程调用次数一致（每文件一次），并且事务边界干净。
代价是**上限配置有两份**（签发侧 + 验收侧），用 `/internal/file/policies` 可以随时对比生效值。

### 2.2 为什么分片会话在 file-service、登记表却在内容服务

分片会话（create/parts/complete/abort）是存储侧的对象生命周期，属于签发侧；而"这个对象有没有被草稿引用"是内容服务的数据面。两者分开后：file-service 完全无状态可水平扩容，内容服务保留唯一的引用真相。

---

## 3. 内部接口契约

前缀 `/internal/file`，只接受服务间 Feign 调用（`/health` 仅手工探活）。身份来自 gateway 写入、公共 `FeignRequestInterceptor` 透传的五个签名请求头，由 `HeaderFilter` 验签；不再使用 `X-Internal-Secret`。返回裸 DTO，不套 `ApiResult`（与仓库其它内部 Feign 接口一致）。

| 方法 | 路径 | 入参 | 出参 |
| --- | --- | --- | --- |
| POST | `/presign` | `FilePresignRequest(userId, contentTypes[], purpose)` | `FilePresignItem[]` |
| POST | `/multipart/init` | `MultipartInitRequest(userId, contentType, size, purpose)` | `MultipartInitResult(objectName, uploadId, partSize, partCount, expiresIn)` |
| POST | `/multipart/parts` | `MultipartPartsRequest(userId, objectName, uploadId, partNumbers[])` | `MultipartPartItem[]` |
| POST | `/multipart/complete` | `MultipartCompleteRequest(userId, objectName, uploadId, parts[])` | `String objectName` |
| POST | `/multipart/abort` | `MultipartAbortRequest(userId, objectName, uploadId)` | 空 |
| GET | `/policies` | — | 各用途的生效策略快照（排障用） |
| GET | `/health` | — | `file-service ok` |

DTO 放在 `common-spring-boot-starter` 的 `com.weave.model.model.dto.file`（record），两个调用方共用同一份契约定义。

### 3.1 对外读接口（前端经网关）

| 方法 | 路径 | 入参 | 出参 |
| --- | --- | --- | --- |
| GET | `/api/file/url` | `key`（对象 Key） | `ApiResult<String>` |
| POST | `/api/file/urls` | `FileUrlBatchRequest(keys[])` | `ApiResult<Map<String,String>>` |

- 需要登录（不在网关白名单）；**不做按 Key 的归属校验**——读路径就是看别人的头像/帖子图片，
  按 Key 里的 userId 校验 owner 会挡掉正常浏览，UUID 段本身充当能力令牌。
- **有效期是服务端固定策略**：`FileUrlCacheService.URL_EXPIRY_SECONDS = 3600`，接口上没有 `expiry` 参数。
  预签名 URL 是短期能力凭证，让调用方决定时长等于把"能外传多久"的控制权交出去；老前端若继续传 `expiry`，
  会被静默忽略（不是 400）。
- 缓存：`@RedisCacheable(CacheKey.FILE_URL, key = "#key", expire = 300, isRandom = false)`，
  **key 只有对象 Key**。TTL 300s < URL 有效期 3600s，保证缓存里的 URL 一定还在有效期内。
  （早期版本把 `expiry` 拼进 key 且允许客户端传值，等于让客户端用 `60/61/62…` 制造任意多条缓存条目，已改掉。）
- 批量里单个 Key 失败不拖垮整批（该 Key 值为 `null`）；空 Key 过滤；非法 Key（绝对路径 / `..` / 带协议）直接 400。

错误映射（调用方侧）：

| file-service | 内容服务 | 用户服务 |
| --- | --- | --- |
| 400 | 按接口语义映射（presign→`INVALID_FILE_TYPE`，init→`MULTIPART_NOT_REQUIRED`，complete→`MULTIPART_SESSION_INVALID`） | `AVATAR_FORMAT_ERROR` |
| 401 | `UNAUTHORIZED` | `UNAUTHORIZED` |
| 403 | `FILE_ACCESS_DENIED` | `NOT_OWNER` |
| 429 | `TOO_MANY_FILES` | `FILE_UPLOAD_FAILED` |
| 503 | `UPLOAD_DISABLED` | `AVATAR_UPLOAD_DISABLED` |
| 熔断/超时/其它 | `UPLOAD_SERVICE_UNAVAILABLE` | `AVATAR_UPLOAD_UNAVAILABLE` |

熔断兜底一律抛 503，**不做"降级为放行"**——签发不了 URL 时返回空结果只会让前端拿到空 URL 更难排查。

> `fallbackFactory` 只有在调用方开启 `spring.cloud.openfeign.circuitbreaker.enabled=true` 时才生效；
> 内容服务原本就开着，用户服务本次一并打开（否则熔断打开时抛的是 `FeignException`，
> 虽然也会被 `catch` 映射成同一个 503，但会少一层熔断保护）。

---

## 4. 与合并配套的改动

| 项 | 改动 |
| --- | --- |
| 包结构 | `services/draft-service/src/main/java/com/weave/draft/**` 整体平移到 `services/post-service/`（保留包名，避免全量改 import） |
| 启动类 | `PostMainApplication` 补 `scanBasePackages={"com.weave.post","com.weave.draft"}`、`@EnableFeignClients(basePackages=...)`、`@EnableScheduling` |
| 状态机 | `@EnableStateMachineFactory(name="draftStateMachineFactory")` / `("postStateMachineFactory")`，否则 Bean 名冲突启动失败 |
| 异常处理 | 删除 `com.weave.draft.exception.GlobalExceptionHandler`（与 post 的重复，`StateMachineException` 由后者统一处理） |
| 发布链路 | `approve()` 内联 `publishFromDraft()`：状态机校验 → 插入 post/post_resource → 回写 `published_post_id` 并置 `ARCHIVED`，同一次本地事务；删除 2 个消费者、2 条队列 + 2 条 DLQ、`MQUtil` 的 2 个方法、`DraftPublishResultDto` |
| 数据库 | `docs/sql/content-single-db.sql` 在 `weave-post` 建 `draft`/`draft_resource`/`draft_upload_record`，列名修正为 `title`/`updated_time`；本地已执行 |
| 网关 | `post-service` 路由扩为 `Path=/api/post/**,/api/posts/**,/api/draft/**`；删除 `draft-service` 路由 |
| 配置 | `weave.file.direct-upload` 拆成签发侧（file-service）与验收侧（内容服务）两份；头像的签发配置移到 file-service |

---

## 5. 顺带修掉的问题

- **webp/gif 曾被签发侧拒绝**：旧 `EXTENSIONS` 只有 jpg/png/mp4，`validateType` 却允许 webp/gif，结果"类型校验通过但推导不出扩展名"。现在扩展名映射覆盖全部白名单类型。
- **`enabled=false` 回滚开关此前不存在**：文档写了「关闭后返回 503」但代码没有实现；现在 `weave.file.direct-upload.enabled` / `avatar-upload.enabled` 真正生效。
- **`TOO_MANY_FILES` 错误码**：presign 配额超限返回 429。
- **post 的 4 个既有失败单测**：`sendToES` 断言把 `PostSyncMessageDto` 当成操作字符串比较，一直失败；改为断言消息体里的 `operation`。

---

## 6. 回滚路径

1. **只关直传（写路径）**：file-service 配 `weave.file.direct-upload.enabled=false` / `avatar-upload.enabled=false` → presign/分片返回 503；读 URL 不受影响。
2. **不部署 file-service**：写路径把两个调用方的 `UploadFeignClient` 换成本地实现（`UploadSignService` 的接口与实现是分层的，本地实现可直接复用 `upload/policy/*` 与 `MinioUtil`）；读路径要恢复 post/user 各自的 `FileUrlService`（本次删除的代码可从 `git show d202b49:services/post-service/src/main/java/com/weave/post/service/FileUrlService.java` 取回），并把前端改回 `/api/post/file/url` + `/api/user/avatar`。
3. **整体回退合并**：`git revert` 合并提交，重新在 `weave-draft` 建表；`weave-post` 里多出的三张表不影响旧服务。

---

## 7. 验收清单

静态与单测（已执行）：

- [x] `mvn -DskipTests install` 全模块编译通过。
- [x] `file-service`：`UploadPolicyTest` 7/7（Key 形状、webp 扩展名、类型/大小分档、有效期钳制、头像无月份段）。
- [x] `file-service`：`FileUrlCacheAspectTest` 3/3（切面真的被代理 → 未命中只签名一次并写缓存、缓存 key 不含 expiry、命中不再调 MinIO）。
- [x] `file-service`：`FileUrlControllerTest` 2/2（客户端传 `expiry` 被忽略，GET/POST 都到不了服务层）。
- [x] `post-service`：`DraftUploadServiceImplTest` 13/13、`DraftChunkedUploadServiceImplTest` 11/11、`PostCommandServiceImplTest` 30/30、`PostQueryServiceImplTest` 22/22。
- [x] `user-service`：`AvatarUploadServiceImplTest` 10/10。
- [x] `weave-post` 已建三张草稿表，列名与实体一致（`title`/`updated_time`/`status tinyint`）。
- [x] 全仓 `mvn -Dmaven.test.skip=true install` 通过；`file-spring-boot-starter` 已从 3 个 pom 与模块列表移除。

需要中间件（本地未启动 Redis/Nacos/RabbitMQ/MinIO，未执行）：

- [ ] 内容服务单进程启动，Nacos 只注册 `post-service`；`file-service` 注册成功。
- [ ] `GET /api/draft/file/presign` → 内容服务 → file-service 签发成功，返回 `res/{userId}/{yyyyMM}/{uuid}.{ext}`。
- [ ] 保存草稿时 `draft_upload_record` 由 PENDING 变 REFERENCED；换资源后旧记录回 PENDING。
- [ ] 审核通过后同一次事务内 `draft.status=ARCHIVED`、`published_post_id` 非空、`post` 新增一行；kill 进程不出现"APPROVED 但无帖子"。
- [ ] 停掉 file-service 后 presign 返回 503 `UPLOAD_SERVICE_UNAVAILABLE`。
- [ ] **读路径依赖验证**：停掉 file-service 后 `GET /api/file/url` 不可用（预期行为，这是 D3 反转的代价），
      确认网关有超时/降级提示，且前端有占位图兜底。
- [ ] `GET /api/file/url?key=...` 返回可访问 URL；带上 `&expiry=999999` 仍是 1 小时有效期（客户端无法延长）。
- [ ] `POST /api/file/urls` 一次拿回整页 Key；重复 Key 去重；空数组返回 `{}`。
- [ ] 同一 Key 连续调用两次返回**同一个 URL**（验证缓存命中）。
- [ ] 原 `/api/post/file/url`、`/api/user/avatar`、`/api/user/avatar/batch` 返回 404。
- [ ] 非法 Key（`/etc/passwd`、`a/../b`、`http://x/y`）返回 400。
- [ ] `POST /api/draft/file/multipart/init` 传 2MB 视频返回 `MULTIPART_NOT_REQUIRED`。
- [ ] 头像 presign 走 file-service，confirm 后旧头像被删除。
- [ ] `GET /internal/file/policies` 与内容服务配置对比一致。
- [ ] RabbitMQ 管理台不再出现 `draft_publish_queue` / `draft_publish_result_queue` 及其 DLQ。
