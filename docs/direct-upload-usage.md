# 草稿资源直传 · 使用说明

> 对应决策：不做「临时前缀 + 确认复制」，改为 **直传最终 Key**，保存草稿时校验归属/大小/类型；未引用的上传记录由定时任务清理。
>
> 两条直传链路：**小文件单次 PUT**（`/presign`）与 **大文件分片直传**（`/multipart/*`，默认 >16MB 走这条）；头像同样改为直传（`/api/user/avatar/presign` + `/confirm`）。
>
> 模块边界：`minio-spring-boot-starter` 只做 MinIO 原子操作（含分片 create/complete/abort）；**`file-service`（独立服务）是全站文件的唯一控制面**——对象 Key 布局、允许类型、大小上限、分片参数、presign 配额，以及**所有资源的读 URL 签名**（`/api/file/url`、`/api/file/urls`）都在那里；内容服务（`post-service`，已合并原 draft-service）保留直传登记表、保存草稿时的 stat 校验与孤儿清理；头像的 confirm 校验在 user-service。原 `file-spring-boot-starter` 已删除。上传接口路径不变：`/api/draft/file/**` 仍打到内容服务，由它内部调用 file-service 签发；**读 URL 接口变了**：原 `/api/post/file/url`、`/api/user/avatar` 收归为 `/api/file/url(s)`。
>
> **后续变更（2026-12-20）**：draft/post 已完成领域真合并，`draft` / `draft_resource` 已并入 `post` / `post_resource`（见 [post-content-merge-plan.md](post-content-merge-plan.md) 与 [post-content-merge.sql](sql/post-content-merge.sql)）。本文中出现的 `draft_resource` 表名、`com.weave.draft.*` 路径、草稿独立实体等描述属于当时的状态；上传链路与接口路径本轮未改。
>
> **再一次变更（2026-12-20，上传链路改造）**：签发已从内容服务下放到 `file-service`——`/api/draft/file/**` 与 `POST /api/user/avatar/presign` 已删除，改为前端直连 `POST /api/file/presign`、`POST /api/file/multipart/*`；对象先落 `tmp/` 前缀，保存草稿/头像 confirm 时由业务服务调用 `/internal/file/promote` 幂等转正；`draft_upload_record` 由 `file_object_record` 取代。**最新链路、接口与部署要求以 [upload-tmp-promotion.md](upload-tmp-promotion.md) 为准**，本文保留为第一版直传的实施记录。

## 1. 改动概览

| 层 | 改动 |
| --- | --- |
| `minio-spring-boot-starter` | 只保留 `MinioClient` / `MinioAsyncClient` / `MinioUtil`（put/get/stat/预签名/分片）；`MinioConfig` 新增 `public-endpoint`、`region`；预签名使用公网地址，内部操作使用内网地址 |
| `file-spring-boot-starter` | 新增通用文件门面 `FileService`（上传字节/流、下载、删除、预签名 URL）；不含压缩/类型策略，不依赖 Redis/Web |
| `file-service`（新） | 文件控制面：写路径 `/internal/file/presign`、`/internal/file/multipart/{init,parts,complete,abort}`、`/internal/file/policies`；读路径 `/api/file/url`、`/api/file/urls`（经网关，需登录）；对象 Key 与类型/大小/分片参数策略、presign 配额、读 URL 缓存；**无数据库、不碰文件字节** |
| `post-service`（内容服务） | 原 draft-service 已并入：草稿 CRUD、提交审核、审核通过即发布（同库同事务）；`/api/draft/file/presign` 与分片四接口对外契约不变，内部转发给 file-service 签发；保留 `draft_upload_record` 登记表与每日清理任务；**原 `/api/post/file/url` 已删除** |
| `user-service` | 新增头像直传 `POST /api/user/avatar/presign`、`/api/user/avatar/confirm`；头像规格校验在 `AvatarUploadServiceImpl`；**原 `/api/user/avatar`、`/api/user/avatar/batch` 两个读 URL 接口已删除** |
| 前端 | 新增直传 API（单次 + 分片）、上传工具（进度/取消/重试/ETag）、图片压缩工具；头像改走直传；**旧 multipart 接口已删除，压缩完全前置到浏览器** |

## 2. 数据库变更

草稿相关三张表已随 `draft-service` 合并进内容服务的库：在 **`weave-post`** 执行
[`docs/sql/content-single-db.sql`](sql/content-single-db.sql)（`draft` / `draft_resource` / `draft_upload_record`）。

历史库 `weave-draft` 的 `draft` 表列名是 `tittle` / `update_time`（拼写错误，实体一直对不上），
合并脚本按 `title` / `updated_time` 重建，旧表可以不再使用。

## 3. 配置

同一个 `weave.file.direct-upload` 前缀由两个服务分别绑定：
**file-service 绑签发侧字段**（类型白名单、大小上限、分片参数、有效期），
**内容服务绑验收侧字段**（key-prefix、大小上限、允许类型、retention、cleanup-cron）。
两边都改了才是完整的一次改配置：签发上限与验收上限必须一致，且验收上限不能大于签发上限。

`file-service` 的 `application.yml`：

```yaml
minio:
  endpoint: ${MINIO_ENDPOINT}
  public-endpoint: ${MINIO_PUBLIC_ENDPOINT:http://localhost:9000}
  region: ${MINIO_REGION:us-east-1}
  ...

weave:
  file:
    direct-upload:          # 签发侧（唯一真相）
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
    avatar-upload:
      enabled: true
      presign-expiry: 5m
      max-size: 2MB
      key-prefix: avatar/
      allowed-types: image/jpeg,image/png,image/webp,image/gif
    upload-quota:
      enabled: true
      max-presign-per-hour: 300
```

内容服务（`post-service`）只保留验收侧字段：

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

`user-service` 的 `application.yml` 增加头像验收配置（签发配置在 file-service）：

```yaml
weave:
  file:
    avatar-upload:
      enabled: true
      max-size: 2MB
      # 头像对象 Key：avatar/{userId}/{uuid}.{ext}
      key-prefix: avatar/
      allowed-types: image/jpeg,image/png,image/webp,image/gif
```

- `public-endpoint` 是**浏览器**访问 MinIO 的地址，只有 file-service 需要配（它负责签发）。本地 MinIO 在 Docker 中映射到主机 `9000` 端口时，填 `http://localhost:9000` 即可。
- `region` 默认 `us-east-1`。显式配置后预签名不再请求 `GetBucketLocation`；如果 MinIO 容器设置了 `MINIO_REGION`，这里要保持一致。
- 上传大视频时，如果网络较慢，可把 `presign-expiry` 调到 `30m`（上限 7 天）。分片 URL 是按批现签的，调大意味着"一批分片可以传更久"。
- 用手机/局域网调试时，把 `public-endpoint` 改成主机的局域网 IP（如 `http://192.168.1.10:9000`），不要用 `localhost`。
- 生产环境建议独立子域 + HTTPS（如 `https://files.example.com`），并通过环境变量 `MINIO_PUBLIC_ENDPOINT` 注入。
- `/internal/file/**` 需要 `weave.internal.secret`：内容服务/用户服务的 Feign 客户端会自动带上 `X-Internal-Secret` 头；未配置密钥时 file-service 放行并打印警告（仅限本地开发）。
- **想放开 webp/gif/webm/mov 只需改配置**：签发侧的扩展名映射已覆盖 `webp`/`gif`/`webm`/`mov`（旧实现只映射 jpg/png/mp4，导致这几种"类型校验通过却推不出扩展名"被拒）。把两个服务配置里的 `allowed-image-types` / `allowed-video-types` 一起放宽即可，无需改代码。

## 4. MinIO CORS

前端页面与 MinIO 不同源（例如页面在 `http://localhost:5173` 或 `http://localhost`，MinIO 在 `http://localhost:9000`），上传会触发 CORS 预检。

先确认桶存在（内容服务与 file-service 默认使用 `post` 桶）：

```bash
mc alias set local http://localhost:9000 minioadmin minioadmin
mc mb --ignore-existing local/post
```

如果 MinIO 启动时设置了 `MINIO_API_CORS_ALLOW_ORIGIN=*`（默认值），通常无需额外配置；否则用 `mc` 给桶配置：

`cors.json`：

```json
{
  "CORSRules": [
    {
      "AllowedOrigins": ["http://localhost:5173", "http://localhost"],
      "AllowedMethods": ["GET", "PUT", "POST", "HEAD"],
      "AllowedHeaders": ["*"],
      "ExposeHeaders": ["ETag"],
      "MaxAgeSeconds": 3000
    }
  ]
}
```

```bash
mc alias set local http://localhost:9000 minioadmin minioadmin
mc cors set local/post ./cors.json
mc cors info local/post
```

> 注意 1：上传请求会带 `Content-Type: image/jpeg` 等非简单头，预检必须允许 `content-type`。
>
> 注意 2（分片上传必须）：`ExposeHeaders: ["ETag"]` 不能省。浏览器只能读取被 CORS 暴露的响应头，分片上传要靠 `ETag` 才能提交分片清单；缺了它 `getResponseHeader('ETag')` 返回 `null`，前端会直接报「未获取到分片 ETag」。

## 5. 接口

### 5.1 申请上传 URL

```http
POST /api/draft/file/presign
Authorization: Bearer <access_token>
Content-Type: application/json

{
  "files": [
    { "contentType": "image/jpeg", "size": 1834200 },
    { "contentType": "video/mp4", "size": 48231000 }
  ]
}
```

响应 `data`：

```json
[
  {
    "objectName": "res/1001/202609/6f1c2d9e8a7b4c3d9e0f1a2b3c4d5e6f.jpg",
    "uploadUrl": "http://localhost:9000/post/res/1001/202609/6f1c....jpg?X-Amz-Algorithm=...",
    "method": "PUT",
    "headers": { "Content-Type": "image/jpeg" },
    "expiresIn": 600
  }
]
```

### 5.2 浏览器直传

```ts
await fetch(item.uploadUrl, {
  method: 'PUT',
  headers: item.headers, // 必须与签名时一致，尤其是 Content-Type
  body: file
})
```

- 不要给上传请求加 `Authorization`（MinIO 不认识网关 JWT）。
- `Content-Type` 已参与签名，值不一致会返回 403。
- 建议用 XHR 以获得上传进度和取消能力（见 `src/utils/upload.ts`）。

### 5.3 保存草稿

沿用现有 `POST /api/draft` / `PUT /api/draft/{id}`，把 `objectName` 放进 `resourcesPath`：

```json
{
  "title": "标题",
  "content": "正文",
  "resourcesPath": ["res/1001/202609/6f1c....jpg"]
}
```

保存时服务端会：

1. 校验路径以 `res/{当前userId}/` 开头；
2. `statObject` 确认对象存在；
3. 校验 MIME 类型与大小；
4. 写入 `draft_resource`（含 `file_size`、`content_type`）；
5. 把 `draft_upload_record` 标记为 `REFERENCED`。

校验失败会回滚保存，并返回对应错误码（`FILE_NOT_FOUND` / `FILE_ACCESS_DENIED` / `INVALID_FILE_TYPE` / `FILE_TOO_LARGE`）。

### 5.4 分片直传（>16MB 的大文件 / 视频）

单次 PUT 受 `presign-expiry` 限制，大文件传不完；超过 `multipart-threshold` 的文件走四步分片。

**① 初始化**

```http
POST /api/draft/file/multipart/init
Authorization: Bearer <access_token>

{ "contentType": "video/mp4", "size": 60817408 }
```

```json
{
  "objectName": "res/1001/202609/6f1c2d9e8a7b4c3d9e0f1a2b3c4d5e6f.mp4",
  "uploadId": "2~kQ8x...",
  "partSize": 5242880,
  "partCount": 12,
  "expiresIn": 600
}
```

- `partSize` 由服务端确定（`max(5MB, 配置值)`，分片数超过 `max-parts` 时自动抬大），前端必须按它切片。
- 小于阈值的文件会被拒（`MULTIPART_NOT_REQUIRED`），此时走 §5.1 的单次 PUT。

**② 分批申请分片 URL**

```http
POST /api/draft/file/multipart/parts
Authorization: Bearer <access_token>

{ "objectName": "res/1001/202609/6f1c....mp4", "uploadId": "2~kQ8x...", "partNumbers": [1,2,3] }
```

```json
[
  { "partNumber": 1, "uploadUrl": "http://localhost:9000/post/res/...mp4?partNumber=1&uploadId=...&X-Amz-Signature=...",
    "method": "PUT", "headers": {}, "expiresIn": 600 }
]
```

- `partNumber` 从 1 开始，`uploadId` + `partNumber` 一起参与签名，所以每个分片的 URL 不同。
- 单次最多申请 `max-parts-per-batch`（默认 9）个，注意 `uploadId` 里的特殊字符要原样放进请求体，不要自己拼接 URL。
- 分片不绑定 `Content-Type`（不参与签名），浏览器发什么类型都行。

**③ 逐片直传并收集 ETag**

```ts
const res = await fetch(signed.uploadUrl, { method: 'PUT', body: chunk })
const etag = res.headers.get('ETag') // 依赖桶 CORS 的 ExposeHeaders: ["ETag"]
```

**④ 提交分片清单**

```http
POST /api/draft/file/multipart/complete
Authorization: Bearer <access_token>

{
  "objectName": "res/1001/202609/6f1c....mp4",
  "uploadId": "2~kQ8x...",
  "parts": [ { "partNumber": 1, "etag": "\"e1\"" }, { "partNumber": 2, "etag": "\"e2\"" } ]
}
```

- 返回 `data` 即最终 `objectName`，放进 `DraftDto.resourcesPath`。
- 服务端会 `statObject` 复核大小与类型，不合规即删除对象并返回错误。
- `uploadId` 过期或分片缺失会被映射为 `MULTIPART_SESSION_INVALID`。

**⑤ 放弃上传（可选）**

```http
POST /api/draft/file/multipart/abort
{ "objectName": "...", "uploadId": "2~kQ8x..." }
```

取消或失败时调用，释放 MinIO 侧已上传的分片，同时删除登记记录。

### 5.5 头像直传

```http
POST /api/user/avatar/presign
Authorization: Bearer <access_token>

{ "contentType": "image/jpeg", "size": 38212 }
```

```json
{
  "objectName": "avatar/1001/8f2c...e1.jpg",
  "uploadUrl": "http://localhost:9000/avatar/avatar/1001/8f2c...e1.jpg?X-Amz-...",
  "method": "PUT",
  "headers": { "Content-Type": "image/jpeg" },
  "expiresIn": 300
}
```

浏览器 PUT 到 `uploadUrl`（同样要带 `Content-Type`），成功后：

```http
POST /api/user/avatar/confirm
{ "objectName": "avatar/1001/8f2c...e1.jpg" }
```

- `confirm` 校验归属（必须 `avatar/{当前userId}/`）、存在性（404 `AVATAR_NOT_UPLOADED`）、大小（`max-size`）与类型白名单，通过后写入统一账号表 `users.avatar` 并返回最终路径。
- 换头像时会删除**同一用户前缀下**的旧头像；历史头像（根路径 UUID）与默认头像不动。
- 头像不走分片：体积小，单次 PUT 足够。
- 读取改走统一的文件服务：`GET /api/file/url?key=avatar/1001/8f2c...e1.jpg`（单个，`data` 为 URL 字符串）与 `POST /api/file/urls`（批量，`{ "keys": [...] }`，返回 `key -> url`）。原 `GET /api/user/avatar?path=` 与 `POST /api/user/avatar/batch` 已删除。

### 5.6 读取资源（统一的读 URL 接口）

所有资源（帖子图片/视频、头像、历史根路径 UUID 对象）的读 URL 都由 **file-service** 签发，
前端不再区分 `/api/post/file/url` 与 `/api/user/avatar`。

**单个**

```http
GET /api/file/url?key=res/1001/202609/6f1c....jpg
Authorization: Bearer <access_token>
```

```json
{ "code": 200, "msg": "成功", "data": "http://localhost:9000/post/res/1001/202609/6f1c....jpg?X-Amz-Algorithm=..." }
```

**批量（列表页用这个，一页只调一次）**

```http
POST /api/file/urls
Authorization: Bearer <access_token>
Content-Type: application/json

{ "keys": ["res/1001/.../a.jpg", "avatar/1001/b.jpg"] }
```

```json
{ "code": 200, "msg": "成功", "data": { "res/1001/.../a.jpg": "http://...", "avatar/1001/b.jpg": "http://..." } }
```

- **有效期由服务端固定 3600 秒**，接口没有 `expiry` 参数；老前端继续传会被忽略（不会 400）。
- 单个 Key 签名失败不会影响整批：该 Key 的值为 `null`，前端按占位图处理。
- 同一 Key 在缓存 TTL（300s）内返回**同一个 URL**，浏览器缓存才有效；缓存 key 只有对象 Key。
- 接口需要登录，但**不做按 Key 的归属校验**：读路径本身就是看别人的头像和帖子图片，
  按 Key 里的 userId 校验 owner 会把正常浏览挡掉；Key 中的 UUID 段充当能力令牌。
- 网关路由：`Path=/api/file/**` → `lb://file-service`。

## 6. 前端封装

- `src/api/draft.ts`：`presignDraftFiles`、`uploadDraftFile`（自动选单次/分片）、`uploadDraftMedia`、分片四接口
- `src/api/user.ts`：`presignAvatar`、`confirmAvatar`、`uploadAvatarDirect`
- `src/utils/upload.ts`：XHR 直传（进度、取消、分片并发、失败重试、ETag 收集）
- `src/utils/image.ts`：Canvas 压缩（最长边 1600、q0.8、去 EXIF；GIF/SVG 跳过）

编辑器接入示例：

```ts
import { uploadDraftMedia } from '@/api/draft'

const objectNames = await uploadDraftMedia(files, (index, percent) => {
  console.log(`第 ${index + 1} 个文件：${percent}%`)
})
// objectNames 放入 DraftDto.resourcesPath
```

单个文件（自动判断是否分片）：

```ts
import { uploadDraftFile } from '@/api/draft'

const objectName = await uploadDraftFile(file, (percent) => {
  console.log(`上传中：${percent}%`)
}, abortController.signal)
```

头像：

```ts
import { uploadAvatarDirect } from '@/api/user'

const path = await uploadAvatarDirect(file, (percent) => {
  console.log(`头像上传中：${percent}%`)
})
// path 即 users.avatar（auth/user 单表合并后）
```

注意事项：

- 分片阈值 `MULTIPART_THRESHOLD`（16MB）、批大小（9）在前端是常量，必须与后端 `multipart-threshold`、`max-parts-per-batch` 保持一致，改配置时要同步改 `src/api/draft.ts`。
- 分片上传按「批」串行申请 URL、批内并发 3 个，避免一次性签发上百个 URL 又等到过期才用。
- 取消或失败会自动 `abort` 会话；`AbortController.abort()` 会中断正在进行的 XHR。
- 分片请求不要带 `Authorization`（MinIO 不认识网关 JWT）。

## 7. 孤儿文件清理

- 申请 URL 时写入 `draft_upload_record`，状态 `PENDING`。
- 保存草稿后标记为 `REFERENCED`。
- 更新草稿时被移除的资源、删除未发布草稿时，记录退回 `PENDING`。
- 每天 03:00 执行清理：`PENDING` 且 `created_time` 超过 `retention`（默认 7 天）的记录，删除 MinIO 对象与记录。
- 审核中/已审核/已发布的资源不会因草稿删除而被清理，避免影响帖子。
- 清理任务开关与时间由 `weave.file.direct-upload.cleanup-cron` 控制；`enabled=false` 时任务直接跳过。

## 8. 验证清单

- [ ] `POST /api/draft/file/presign` 未登录返回 401。
- [ ] 返回的 `uploadUrl` 可以直接 `PUT` 成功（浏览器 Network 200/204）。
- [ ] 上传后的对象 `Content-Type` 正确，`GET` 预签名可读。
- [ ] 保存草稿后 `draft_resource.file_size/content_type` 有值。
- [ ] 传别人的 `res/{otherUserId}/...` 保存时返回 403。
- [ ] 未上传完成就保存返回 404。
- [ ] 超过大小/类型限制在 presign 阶段被拒。
- [ ] 已删除的旧接口返回 404：`POST /api/draft/file`、`POST /api/user/avatar/upload`。
- [ ] 旧对象（根路径 UUID）仍可读。
- [ ] 20MB 以上视频走 `/multipart/*`：`partCount` 与实际切片数一致，complete 成功。
- [ ] 分片 PUT 的响应头里能看到 `ETag`（否则检查桶 CORS 的 `ExposeHeaders`）。
- [ ] 取消上传后调用 abort，MinIO 侧无残留分片（`mc ls --incomplete local/post`）。
- [ ] 小于阈值的文件调用 `/multipart/init` 返回 `MULTIPART_NOT_REQUIRED`。
- [ ] 用别人的 `objectName` 调 `/multipart/parts|complete|abort` 返回 403。
- [ ] 头像直传后 `users.avatar` 更新，页面头像立即变化；旧头像对象被删除。
- [ ] 头像超过 `max-size` 在 confirm 阶段被拒且对象被删除。

CORS 预检可以用下面的命令快速确认（把 URL 换成 presign 返回的 `uploadUrl`）：

```bash
curl -i -X OPTIONS "<uploadUrl>" \
  -H "Origin: http://localhost:5173" \
  -H "Access-Control-Request-Method: PUT" \
  -H "Access-Control-Request-Headers: content-type"
```

响应应包含 `Access-Control-Allow-Origin` 与允许 `content-type` 的 `Access-Control-Allow-Headers`。

## 9. 回滚

- 对象仍可通过 `GET /api/file/url?key=...` 读取，无需数据迁移；已存在的旧对象（根路径 UUID）继续可读。
- 若要关闭直传：在 **file-service** 配 `weave.file.direct-upload.enabled=false`（草稿）或 `weave.file.avatar-upload.enabled=false`（头像），presign 与分片接口返回 503；内容服务/用户服务会把它翻译成 `UPLOAD_DISABLED` / `AVATAR_UPLOAD_DISABLED`。
- ⚠️ **读路径已收归 file-service，不能再靠"本地签名"兜底**：file-service 不可用时全站图片/视频都取不到 URL（连已发布内容也受影响）。回滚到本地签名需要恢复 post/user 各自实现，见 [file-service.md](file-service.md) §7。
- ⚠️ **服务端中转上传（`POST /api/draft/file`、`POST /api/user/avatar/upload`）及其压缩逻辑
  （`DraftMultipartUploadService`、`ImageCompressUtil`、`AvatarCompressUtil`）已删除**。
  工作区不是 git 仓库，无法用版本控制回退；如需恢复，只能按本文档 §5 的接口约定重写，
  或从备份恢复对应文件。
