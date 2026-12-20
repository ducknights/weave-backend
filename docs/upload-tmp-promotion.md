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
前端 → PUT res/{userId}/{yyyyMM}/{uuid}（直接写正式前缀）
保存草稿 → stat 校验 → markReferenced
```

问题：
- 签发是一次跨服务代理，内容服务要维护一份与 file-service 重复的限流/参数转发；
- 签发就写库，用户不上传也会留下 PENDING 记录；
- **头像 presign 后不 confirm 没有任何清理**（user-service 没有登记表）；
- 直传直接写正式前缀，"上传了但没保存"的对象只能靠业务登记表逐条清理。

**改造后**（签发在 file-service，确认才转正）：

```
① 前端 → POST /api/file/presign（file-service，JWT）→ 返回 tmp/res/{userId}/{yyyyMM}/{uuid}
② 前端 → PUT tmp/... → 对象存储（字节不过网关、不过业务服务）
③ 前端 → 保存草稿 / 头像 confirm（业务服务）
         └─ 调 file-service /internal/file/promote：copy tmp/... → res/...
         └─ stat 复核 → 本地事务写 post_resource / user_info.avatar
④ tmp/ 下未转正对象 → 桶生命周期（默认 1 天）自动删除
```

- **签发阶段不写任何表**：file-service 保持无状态；
- **转正是确定性的**：正式 Key = 临时 Key 去掉 `tmp/`，所以重复确认幂等；
- **先 copy 后删 tmp**：copy 失败时 tmp 保持原样，重试仍可成功；
- **转正后才写引用记录**：只兜"转正成功但业务落库失败"这一小类正式前缀孤儿。

---

## 2. 对象 Key 规则

| 用途 | 临时 Key（签发） | 正式 Key（转正后） |
| --- | --- | --- |
| 草稿资源 | `tmp/res/{userId}/{yyyyMM}/{uuid}.{ext}` | `res/{userId}/{yyyyMM}/{uuid}.{ext}` |
| 头像 | `tmp/avatar/{userId}/{uuid}.{ext}` | `avatar/{userId}/{uuid}.{ext}` |

- 用途由 Key 的**第二段**（`res/` / `avatar/`）决定，file-service 不信任客户端声明的 purpose
  去匹配分片对象；归属校验统一是 `tmp/{prefix}{userId}/`。
- 映射规则是"去掉 `tmp/`"，因此临时 Key 里已经包含了未来正式 Key 的全部信息，
  **不需要额外查表或再次签发**。
- 之所以不用 `draft/{bizId}/...`：`draftId` 在保存那一刻才生成，重试/回滚后 ID 会变，
  确定性映射就不成立了；而且 `draft/{bizId}` 里没有 `userId`，归属校验只能回查库。

---

## 3. 接口契约

### 3.1 公开签发（前端经网关，需登录）

| 方法 | 路径 | 入参 | 出参 |
| --- | --- | --- | --- |
| POST | `/api/file/presign` | `{purpose, files:[{contentType,size}]}` | `ApiResult<[{objectName,uploadUrl,method,headers,expiresIn}]>` |
| POST | `/api/file/multipart/init` | `{contentType,size}` | `ApiResult<{objectName,uploadId,partSize,partCount,expiresIn}>` |
| POST | `/api/file/multipart/parts` | `{objectName,uploadId,partNumbers}` | `ApiResult<[{partNumber,uploadUrl,method,headers,expiresIn}]>` |
| POST | `/api/file/multipart/complete` | `{objectName,uploadId,parts:[{partNumber,etag}]}` | `ApiResult<string>`（临时 Key） |
| POST | `/api/file/multipart/abort` | `{objectName,uploadId}` | `ApiResult<void>` |

- `purpose`：`DRAFT`（默认）/ `AVATAR`；头像不支持分片，调用 init 会被拒。
- 旧的 `/api/draft/file/**`、`POST /api/user/avatar/presign` **已删除**。
- 读 URL 接口不变：`GET /api/file/url`、`POST /api/file/urls`。

### 3.2 内部转正（服务间）

`POST /internal/file/promote`，需 `X-Internal-Secret`，返回裸 DTO：

```json
// 请求
{ "userId": 1001, "purpose": "DRAFT",
  "objectNames": ["tmp/res/1001/202612/abc.jpg"] }
// 响应（逐项结果，单项失败不影响其它项）
[ { "tmpObjectName": "tmp/res/1001/202612/abc.jpg",
    "objectName": "res/1001/202612/abc.jpg", "code": 200, "error": null } ]
```

失败码语义（`code`）：

| code | 含义 | 调用方映射 |
| --- | --- | --- |
| 400 | Key 不合法 / 用途不匹配 | `FILE_PATH_INVALID` / `AVATAR_FORMAT_ERROR` |
| 403 | 不是本用户的 tmp/ Key | `FILE_ACCESS_DENIED` / `NOT_OWNER` |
| 404 | 临时对象不存在（没传成功或已被生命周期清理） | `FILE_NOT_FOUND` / `AVATAR_NOT_UPLOADED` |
| 500/其它 | 存储异常 | `UPLOAD_SERVICE_UNAVAILABLE` |

### 3.3 业务确认

| 服务 | 接口 | 行为 |
| --- | --- | --- |
| 内容服务 | `POST /api/draft`、`PUT /api/draft/{id}` | 先 `resolve`（转正 + 校验 + 登记 PENDING），再本地事务写 `post_resource` 并 `markReferenced` |
| 用户服务 | `POST /api/user/avatar/confirm` | 转正 → stat 复核 → 写 `user_info.avatar` → 删旧头像 |

- 草稿接口的请求体仍是 `{title, content, clubId, resourcesPath|resPath}`；`resourcesPath`/`resPath`
  里可以混着 `tmp/` Key 与正式 Key（重复保存、旧数据），服务端逐项处理。
- 保存成功后，库里的 `post_resource.resource_path` 一定是**正式 Key**；
  前端持有的临时 Key 不需要替换——再次保存时映射出的正式 Key 相同，转正幂等。

---

## 4. 数据库变更

执行 [docs/sql/upload-tmp-promotion.sql](sql/upload-tmp-promotion.sql)：

- 新建 `file_object_record`（`user_id, purpose, object_key UNIQUE, file_size, content_type, status, created_time`）；
- `draft_upload_record` 改名为 `draft_upload_record_legacy_20261220` 留存（可手工 DROP）；
- 旧数据可按注释里的 `INSERT ... SELECT` 迁移。

`file_object_record` 的语义：
- `PENDING`：已转正、尚未被业务引用 → 保留期后删除对象；
- `REFERENCED`：已被 `post_resource` / 业务引用 → 不清；
- 改稿/删草稿时移除的资源会退回 `PENDING`。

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
| 转正 copy 成功、随后 DB 回滚/进程崩溃 | 正式前缀多一个对象 | `file_object_record` 的 PENDING + 清理任务 |
| 转正失败（tmp 不存在） | 保存接口报 404，不写引用 | 用户重传 |
| 改稿换资源 / 删草稿 | 旧正式对象失去引用 | `markUnreferenced` → PENDING → 清理任务 |
| 头像转正后写库失败 | 正式前缀孤儿 | **无记录兜底**（user-service 与内容服务不同库）；概率极低，下次 confirm 会再转正同一 Key 并覆盖 |

也就是说：`tmp/` 生命周期解决了"最大一类"垃圾（上传后放弃），
但**正式前缀的孤儿没有被完全消灭**，只是把窗口缩小到"转正成功 + 落库失败"。
这是一个明确的取舍：不引入跨库登记表，就需要接受这个极小窗口；
如果毕设答辩要求更严格，可以给 user-service 也加一张轻量记录表。

---

## 7. 配置项

### file-service（签发侧，唯一真相）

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
      key-prefix: res/
      allowed-image-types: image/jpeg,image/png
      allowed-video-types: video/mp4
```

### 内容服务（验收侧，必须 ≤ 签发侧）

```yaml
weave:
  file:
    direct-upload:
      key-prefix: res/
      max-image-size: 10MB
      max-video-size: 200MB
      allowed-image-types: image/jpeg,image/png
      allowed-video-types: video/mp4
      retention: 7d
      cleanup-cron: "0 0 4 * * ?"
```

### 用户服务（头像验收侧）

```yaml
weave:
  file:
    avatar-upload:
      enabled: true
      max-size: 2MB
      key-prefix: avatar/
      allowed-types: image/jpeg,image/png,image/webp,image/gif
```

`presign-expiry` 只保留在 file-service；用户服务不再持有签发参数。

---

## 8. 回归清单

- [x] `mvn -pl services/file-service -am test` 全绿（含转正幂等、归属、部分失败用例）。
- [x] `mvn -pl services/post-service -am test` 全绿（含 tmp→正式、混合 Key、清理用例）。
- [x] `mvn -pl services/user-service -am test` 全绿（含转正、失败映射、旧头像删除用例）。
- [x] `mvn -DskipTests install` 全模块通过。
- [ ] 手工：`POST /api/file/presign` → 直传 → 保存草稿 → 库内 `post_resource` 为 `res/...`，MinIO 下没有对应 `tmp/` 对象。
- [ ] 手工：直传后不保存，等（或手工触发）生命周期，确认 `tmp/` 对象被清。
- [ ] 手工：重复保存同一批临时 Key 两次，不报错、不产生第二个对象。
- [ ] 手工：伪造他人 `tmp/` Key 保存，返回 403 `FILE_ACCESS_DENIED`。
- [ ] 手工：头像直传 → confirm → `user_info.avatar` 为 `avatar/...`，旧头像对象消失。
- [ ] 部署：`minio-init.sh` 在全新桶上可重复执行。
