# 上传链路改造：`tmp/` 前缀 + 确认转正 + 桶生命周期

> 基线：`weave-backend` 分支 `feat/post-content-merge`（内容模型真合并之后）
> 目标：把签发从"业务服务代理"变成"前端直连 file-service"，并让未确认对象天然可回收
> 状态：已落地；接口、DDL、部署脚本、回归结果见下文

---

## 1. 改造前后的链路

**改造前**（签发在业务服务，签发即登记）：

```
前端 → /api/draft/file/**（内容服务）→ Feign /internal/file/presign → file-service 签名
                                    └─ 写 draft_upload_record(PENDING)
前端 → PUT res/{userId}/{yyyyMM}/{uuid}（直接写正式前缀，旧布局）
保存草稿 → stat 校验 → markReferenced
```

问题：
- 签发是一次跨服务代理，内容服务要维护一份与 file-service 重复的限流/参数转发；
- 签发就写库，用户不上传也会留下 PENDING 记录；
- **头像 presign 后不 confirm 没有任何清理**（user-service 没有登记表）；
- 直传直接写正式前缀，"上传了但没保存"的对象只能靠业务登记表逐条清理。

**改造后**（签发在 file-service，确认才转正）：

```
① 前端 → POST /api/file/presign（file-service，JWT）→ 返回 tmp/{userId}/{uuid}.{ext}
② 前端 → PUT tmp/... → 对象存储（字节不过网关、不过业务服务）
③ 前端 → 保存草稿 / 头像 confirm（业务服务）
         └─ 调 file-service /internal/file/promote：copy tmp/{userId}/... → {userId}/...
         └─ stat 复核 → 本地事务写 post_resource / users.avatar（账号单表合并后）
④ tmp/ 下未转正对象 → 桶生命周期（默认 1 天）自动删除
```

- **签发阶段不写任何表**：file-service 保持无状态；
- **转正是确定性的**：正式 Key = 临时 Key 去掉 `tmp/`，所以重复确认幂等；
- **先 copy 后删 tmp**：copy 失败时 tmp 保持原样，重试仍可成功；
- **批内并行**：一次保存的多个对象在 file-service 内并发复制（并发数可配置，默认 8，顺序与请求一致）；
  单个对象不走线程池，直接在调用线程完成，省掉编排开销；
- **业务服务零上传配置**：不签发、不复核、不登记、不清理，只做一次转正调用。

---

## 2. 对象 Key 规则

| 阶段 | Key |
| --- | --- |
| 临时（签发） | `tmp/{userId}/{uuid}.{ext}` |
| 正式（转正后） | `{userId}/{uuid}.{ext}` |

- **Key 里不出现业务前缀**（没有 `res/`、`avatar/`，也没有月份段）：对象存储不需要人可读的分层，
  用户维度用第一段 `userId` 分段已经足够。用途只影响允许的类型/大小，以及由哪个业务服务确认。
- 映射规则是"去掉 `tmp/`"，因此临时 Key 里已经包含了未来正式 Key 的全部信息，
  **不需要额外查表或再次签发**；临时 Key 归属校验是 `tmp/{userId}/`，已转正的正式 Key 在
  `{userId}/` 命名空间下幂等通过。
- 之所以不用 `draft/{bizId}/...`：`draftId` 在保存那一刻才生成，重试/回滚后 ID 会变，
  确定性映射就不成立了；而且 `draft/{bizId}` 里没有 `userId`，归属校验只能回查库。

---

## 3. 接口契约

### 3.1 公开签发（前端经网关，需登录）

| 方法 | 路径 | 入参 | 出参 |
| --- | --- | --- | --- |
| POST | `/api/file/presign` | `{files:[{contentType,size}]}`（草稿） | `ApiResult<[{objectName,uploadUrl,method,headers,expiresIn}]>` |
| POST | `/api/file/avatar/presign` | `{files:[{contentType,size}]}`（头像，一次一个） | 同上 |
| POST | `/api/file/multipart/init` | `{contentType,size}` | `ApiResult<{objectName,uploadId,partSize,partCount,expiresIn}>` |
| POST | `/api/file/multipart/parts` | `{objectName,uploadId,partNumbers}` | `ApiResult<[{partNumber,uploadUrl,method,headers,expiresIn}]>` |
| POST | `/api/file/multipart/complete` | `{objectName,uploadId,parts:[{partNumber,etag}]}` | `ApiResult<string>`（临时 Key） |
| POST | `/api/file/multipart/abort` | `{objectName,uploadId}` | `ApiResult<void>` |

- 用途由**入口**区分，不在请求体里传枚举；头像不支持分片，调用 init 会被拒。
- 旧的 `/api/draft/file/**`、`POST /api/user/avatar/presign` **已删除**。
- 读 URL 接口不变：`GET /api/file/url`、`POST /api/file/urls`。

### 3.2 内部转正（服务间）

`POST /internal/file/promote`，请求体是待确认的 Key 数组，返回裸 DTO：

```json
// 请求
["tmp/1001/abc.jpg", "1001/existing.jpg"]
// 响应（逐项结果，单项失败不影响其它项）
[ { "tmpObjectName": "tmp/1001/abc.jpg",
    "finalObjectName": "1001/abc.jpg", "code": 200 },
  { "tmpObjectName": "1001/existing.jpg",
    "finalObjectName": "1001/existing.jpg", "code": 200 } ]
```

请求体不再传 `userId`，也不再使用 `X-Internal-Secret`。业务服务调用 file-service 时，
common-starter 的公共 `FeignRequestInterceptor` 只从当前入站请求复制 gateway `JwtFilter`
写入的五个签名身份头：`X-User-Id`、`X-User-Roles`、`X-User-Authorities`、`X-Signature`、
`X-Sign-Timestamp`。file-service 的 `HeaderFilter` 验签后得到当前登录用户，`/internal/file/promote`
要求已认证；未登录或签名无效的请求会被拒绝，不能借用或伪造他人的 Key。

失败码语义（`code`）：

| code | 含义 | 调用方映射 |
| --- | --- | --- |
| 400 | Key 不合法（空白、路径穿越） | `FILE_PATH_INVALID` / `AVATAR_FORMAT_ERROR` |
| 403 | 不是当前用户命名空间下的 Key | `FILE_ACCESS_DENIED` / `NOT_OWNER` |
| 404 | 临时对象不存在（没传成功或已被生命周期清理） | `FILE_NOT_FOUND` / `AVATAR_NOT_UPLOADED` |
| 500/其它 | 存储异常 | `UPLOAD_SERVICE_UNAVAILABLE` |

### 3.3 业务确认

| 服务 | 接口 | 行为 |
| --- | --- | --- |
| 内容服务 | `POST /api/draft`、`PUT /api/draft/{id}` | 先在事务外 `resolve` 转正为正式 Key，再本地事务写 `post_resource` |
| 用户服务 | `POST /api/user/avatar/confirm` | 转正 → 写 `users.avatar`（不碰对象存储、不删旧头像） |

- 草稿接口的请求体仍是 `{title, content, clubId, resourcesPath|resPath}`；`resourcesPath`/`resPath`
  里可以混着 `tmp/` Key 与正式 Key（重复保存、旧数据），服务端逐项处理。
- 保存成功后，库里的 `post_resource.resource_path` 一定是**正式 Key**；
  前端持有的临时 Key 不需要替换——再次保存时映射出的正式 Key 相同，转正幂等。

---

## 4. 数据库变更

**没有变更。** 业务服务不再登记"已转正对象"，`file_object_record` 与旧的 `draft_upload_record` 都已删除；
`post_resource` 也只存 `resource_path`，不再存 `file_size` / `content_type`。

原因：校验在签发侧（file-service）完成，业务服务不维护第二份真相，也就不需要配套的配置、登记表和清理任务。

---
## 5. 部署：桶、CORS、生命周期

执行 [deploy/minio-init.sh](../deploy/minio-init.sh)（幂等）：

```bash
MINIO_ENDPOINT=http://127.0.0.1:9000 \
MINIO_ACCESS_KEY=... MINIO_SECRET_KEY=... MINIO_BUCKET=weave \
CORS_ORIGIN=http://localhost:5173 \
./minio-init.sh
```

它做三件事：建桶、配 CORS（`PUT/GET/HEAD` + 暴露 `ETag`）、加生命周期
`tmp/` 前缀 N 天过期（默认 1 天）。

**必须知道的限制**：
1. MinIO 的 ILM 到期参数是**天级**，写不出"N 小时"；到期后由扫描任务异步删除，不是精确 TTL。
2. **未完成的分片上传**不是普通对象，`tmp/` 过期规则清不到，需要另行配置
   （MinIO 支持 `mc admin config set ...` 的 `scanner` 与 lifecycle 的 `AbortIncompleteMultipartUpload`；
   当前演示环境未启用，前端已经会在失败/取消时主动 `abort`）。
3. 换对象存储（OSS/COS/S3）时，Key 规则与转正逻辑不变，但生命周期与 CORS 要重新配。

---

## 6. 与"零孤儿"的距离（取舍说明）

| 失败点 | 结果 | 兜底 |
| --- | --- | --- |
| PUT 成功但用户没保存 | 对象停在 `tmp/` | 桶生命周期 |
| 转正 copy 成功、随后 DB 回滚/进程崩溃 | 正式 Key 下多一个对象 | **没有**：接受这个极小窗口 |
| 转正失败（tmp 不存在） | 保存接口报 404，不写引用 | 用户重传 |
| 改稿换资源 / 删草稿 / 换头像 | 旧正式对象失去引用 | **没有**：同上（业务服务不再删对象） |

这是这一版明确的取舍：**不引入登记表，就不做正式前缀的孤儿回收**。
理由是没有存量数据、单机演示场景下对象存储冗余可以容忍；换来的是业务服务零上传配置、零定时任务。
如果以后要求严格清理，再加一张轻量记录表即可，不需要改接口。

---
## 7. 配置项

**只有 file-service 有上传配置**（签发侧唯一真相）：

```yaml
weave:
  file:
    direct-upload:
      enabled: true
      presign-expiry: 10m
      max-image-size: 10MB
      max-video-size: 200MB
      max-files-per-batch: 9
      multipart-threshold: 16MB
      part-size: 5MB
      max-parts-per-batch: 9
      max-parts: 1000
      allowed-image-types: image/jpeg,image/png
      allowed-video-types: video/mp4
    avatar-upload:
      enabled: true
      presign-expiry: 5m
      max-size: 2MB
      allowed-types: image/jpeg,image/png,image/webp,image/gif
```

`post-service` 与 `user-service` **没有任何 `weave.file.*` 配置**：

- 它们不签发，所以不需要有效期/分片参数；
- 它们不复核，所以不需要大小/类型白名单；
- 它们不登记也不清理，所以不需要 retention / cron；
- 也没有 `enabled` 开关——前端直传没有后端代理备案，关掉它只会让功能整体消失，开关没有意义。

---
## 8. 回归清单

- [x] `mvn -pl services/file-service -am test` 全绿（含转正幂等、归属、部分失败用例）。
- [x] `mvn -pl services/post-service -am test` 全绿（含 tmp→正式、混合 Key、归属校验用例）。
- [x] `mvn -pl services/user-service -am test` 全绿（含转正、失败映射、归属校验用例）。
- [x] `mvn -DskipTests install` 全模块通过。
- [ ] 手工：`POST /api/file/presign` → 直传 → 保存草稿 → 库内 `post_resource` 为 `{userId}/{uuid}.{ext}`，MinIO 下没有对应 `tmp/` 对象。
- [ ] 手工：直传后不保存，等（或手工触发）生命周期，确认 `tmp/` 对象被清。
- [ ] 手工：重复保存同一批临时 Key 两次，不报错、不产生第二个对象（转正幂等）。
- [ ] 手工：伪造他人 `tmp/` Key 保存，返回 403 `FILE_ACCESS_DENIED`。
- [ ] 手工：`POST /api/file/avatar/presign` → 直传 → confirm → `users.avatar` 为 `{userId}/{uuid}.{ext}`。
- [ ] 部署：`minio-init.sh` 在全新桶上可重复执行。
