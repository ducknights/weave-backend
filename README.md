<div align="center">

# 纹理 Weave · Backend

**校园社团交流平台的后端：Spring Cloud 微服务 + 事件驱动 + RAG 智能问答**

[![Java](https://img.shields.io/badge/Java-22-ED8B00?style=flat-square&logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.4-6DB33F?style=flat-square&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-2023.0.3-6DB33F?style=flat-square&logo=spring&logoColor=white)](https://spring.io/projects/spring-cloud)
[![MySQL](https://img.shields.io/badge/MySQL-8.0%2B-4479A1?style=flat-square&logo=mysql&logoColor=white)](https://www.mysql.com/)
[![Redis](https://img.shields.io/badge/Redis-8%2B-DC382D?style=flat-square&logo=redis&logoColor=white)](https://redis.io/)
[![RabbitMQ](https://img.shields.io/badge/RabbitMQ-3.x-FF6600?style=flat-square&logo=rabbitmq&logoColor=white)](https://www.rabbitmq.com/)
[![Elasticsearch](https://img.shields.io/badge/Elasticsearch-7.17%2B-005571?style=flat-square&logo=elasticsearch&logoColor=white)](https://www.elastic.co/)
[![License](https://img.shields.io/badge/License-Apache_2.0-D22128?style=flat-square&logo=apache&logoColor=white)](LICENSE)

[快速开始](#快速开始) · [API 概览](#api-概览) · [关键设计](#关键设计) · [设计文档](docs/) · [问题反馈](https://github.com/Ducknights/Graduation-Design/issues)

</div>

> 「纹理」是一个面向校园的社团交流平台：社团、活动、帖子、评论、私信、搜索与智能问答在同一个平台里连成一条完整链路。本仓库是它的后端，前端单独维护。

- **规模**：1 个 API 网关 + 11 个 Java 业务服务 + 1 个 Python RAG 服务 + 7 个自研 Starter
- **形态**：Spring Cloud Alibaba（Nacos / Gateway / Sentinel）微服务，MySQL 按服务拆库，MongoDB 存评论，Redis 做缓存与布隆过滤器，RabbitMQ 解耦异步链路
- **状态**：核心链路已跑通并通过完整构建（`mvn -DskipTests install`）；RAG 为可选模块，测试以单元测试为主

---

## 目录

[项目简介](#项目简介) · [功能特性](#功能特性) · [系统架构](#系统架构) · [技术栈](#技术栈) · [目录结构](#目录结构) · [快速开始](#快速开始) · [配置说明](#配置说明) · [API 概览](#api-概览) · [关键设计](#关键设计) · [开发指南](#开发指南) · [路线图](#路线图) · [贡献与反馈](#贡献与反馈) · [许可证](#许可证) · [致谢](#致谢)

---

## 项目简介

「纹理 Weave」以校园社团为切入点，解决三件事：

1. **社团信息散落在群聊里** —— 社团主页、成员、活动统一建模，活动按周聚合展示；
2. **内容与讨论缺少沉淀** —— 帖子、树形评论、点赞收藏、搜索与推荐构成可检索的内容池；
3. **问答依赖人工** —— 用 RAG 把学校的培养方案、学分规则、体测标准等文档变成可追问的知识库。

在工程上，它也是一份「微服务怎么做取舍」的实践记录：认证只做在网关、下游只信签名头；内容服务合并后同库同事务；账号服务的认证与资料合为单库单表；文件上传改成浏览器直传；缓存穿透用布隆过滤器兜底。相关决策与踩坑都写在 [docs/](docs/) 里，README 只保留结论。

**范围之外**：不含管理后台、前端代码、K8s 部署清单。

---

## 功能特性

| 领域 | 能力 | 主要服务 |
| :--- | :--- | :--- |
| 账号 | 邮箱验证码注册、密码登录、JWT 访问令牌 + 刷新令牌、找回密码、登出 | `user-service`、`captcha-service` |
| 用户 | 认证凭证与资料同表单行；资料查询与修改、头像直传、关注 / 拉黑 / 禁言、批量信息聚合 | `user-service`、`file-service` |
| 内容 | 帖子发布、编辑、删除、隐藏与恢复；热门、最新、按作者查询；点赞与收藏 | `post-service` |
| 投稿审核 | 草稿箱、提交审核、审核领取、通过即发布、驳回（Spring StateMachine 状态机） | `post-service` |
| 评论 | 树形评论、回复、热评排序、评论点赞、删除 | `comment-service` |
| 社团 | 社团创建与维护、成员信息维护与移除、活动 CRUD 与本周活动 | `club-service` |
| 搜索 | Elasticsearch + IK 中文分词，MQ 增量同步帖子，结果聚合帖子详情 | `search-service` |
| 推荐 | 热门榜（时间窗 + 权重）与 item-based 协同过滤，消费用户行为消息 | `recommend-service` |
| 消息 | 私信：Socket.IO 双向推送、会话列表、历史消息分页、已读回执、多实例推送；通知：点赞 / 收藏 / 评论 / 回复 / 关注 / 审核结果，聚合去重、未读数分组 | `message-service` |
| 文件 | 预签名直传、大文件分片、类型 / 大小 / 有效期策略、配额、读 URL 统一签名 | `file-service` |
| 智能问答 | gRPC 流式调用 Python 端 RAG，SSE 返回，向量检索 + LLM 生成 | `rag-service`、`rag-py-service` |
| 网关 | 路由、JWT 鉴权、白名单、Sentinel 限流熔断、布隆过滤器防穿透 | `gateway` |

---

## 系统架构

```mermaid
flowchart TB
    Client["浏览器 / 前端 SPA"]
    GW["gateway :80<br/>路由 · JWT 鉴权 · 白名单<br/>Sentinel 限流 · 布隆守护"]

    subgraph biz["业务服务（Nacos 注册发现 · OpenFeign 调用）"]
        USER["user-service :4100<br/>账号认证 + 用户资料"]
        POST["post-service :4700<br/>帖子 + 草稿审核"]
        FILE["file-service :4702"]
        CMT["comment-service :4400"]
        CLUB["club-service :4500"]
        SEARCH["search-service :4600"]
        REC["recommend-service :4800"]
        CHAT["message-service :4300<br/>私信 + 通知<br/>Socket.IO :4302"]
        RAG["rag-service :4900"]
        CAPTCHA["captcha-service<br/>无 HTTP 端口（MQ Worker）"]
    end

    RAGPY["rag-py-service<br/>gRPC :6666"]

    Client -->|"HTTP /api/**"| GW
    Client -.->|"WebSocket /socket.io/**"| GW
    GW --> USER & POST & FILE & CMT & CLUB & SEARCH & REC & RAG & CHAT
    USER -.->|"经 RabbitMQ 触发"| CAPTCHA
    RAG -->|gRPC 流式| RAGPY
```

**一次请求怎么走：**

1. **网关鉴权**：`JwtFilter` 解析 `Authorization: Bearer <token>`，把用户信息拆成 `X-User-Id`、`X-User-Roles`、`X-User-Authorities`，并用 `INTERNAL_SECRET` 算出 `X-Signature`，同时删除原始 `Authorization` 头；白名单内的请求（如 `GET /api/post/**`、登录注册）直接放行。
2. **下游验签**：各服务的 `security-spring-boot-starter` 用同一个密钥验签，验过才写入 `SecurityContext`，因此**外部伪造的 `X-User-*` 头无效**。
3. **异步解耦**：跨服务的数据一致性（搜索同步、行为收集、邮件发送、多实例消息推送）统一走 RabbitMQ，失败进入死信队列。

### 服务一览

| 服务 | 端口 | 职责 | 依赖 |
| :--- | :--- | :--- | :--- |
| `gateway` | 80 | 统一入口、鉴权、白名单、限流、布隆守护、可选托管前端静态文件 | Nacos、Redis |
| `user-service` | 4100 | 账号认证（登录、注册、Token、找回密码）+ 用户资料、关注 / 拉黑 / 禁言、头像直传确认 | MySQL `weave-user`（统一账号表）、Redis、RabbitMQ、MinIO |
| `post-service` | 4700 | 帖子读写（CQRS）、草稿与审核、点赞收藏、上传登记与清理 | MySQL `weave-post`、Redis、RabbitMQ、MinIO |
| `file-service` | 4702 | 对象 Key 策略、预签名 / 分片、配额、所有资源的读 URL 签名（无数据库） | Redis、MinIO |
| `comment-service` | 4400 | 树形评论、热评、评论点赞、评论布隆 | MongoDB `weave`、Redis、RabbitMQ |
| `club-service` | 4500 | 社团、成员、活动 | MySQL `weave-club`、Redis |
| `search-service` | 4600 | 全文搜索、ES 文档同步 | Elasticsearch、RabbitMQ |
| `recommend-service` | 4800 | 热门榜、协同过滤、行为消息消费 | MySQL `weave-recommend`、Redis、RabbitMQ |
| `message-service` | 4300 / 4302 | 私信域（`/api/im/**`）与通知域（`/api/notification/**`），共用一条 Socket.IO 长连接 | MySQL `weave-message`、Redis、RabbitMQ |
| `captcha-service` | — | 消费验证码 / 重置密码消息并发送邮件（非 Web 应用） | RabbitMQ、Redis、SMTP |
| `rag-service` | 4900 | 对外 SSE 接口、gRPC 客户端 | `rag-py-service`（经 Nacos 发现） |
| `rag-py-service` | gRPC 6666 | 文档分块、向量检索、LLM 生成、注册为 Nacos 服务 `rag-engine` | Chroma 本地向量库、LLM API |

### 异步链路

```mermaid
flowchart LR
    AUTH["user-service<br/>账号认证"] -->|captcha / reset.password| MQ[("topic_exchange")]
    POST["post-service"] -->|post.action| MQ
    POST -->|post.sync| MQ
    POST -->|post.cache| MQ
    POST -->|notification.create| NQ[("notification.exchange")]
    CMT["comment-service"] -->|post.action / notification.create| MQ
    USR["user-service"] -->|notification.create| NQ
    MSG["im-service / notification-service"] -->|push.exchange| FAN[("fanout 广播")]

    MQ -->|captcha_queue| CAPTCHA["captcha-service"]
    MQ -->|reset_password_queue| CAPTCHA
    MQ -->|post_action_queue_1| POSTC["post-service<br/>计数更新 + 评论通知"]
    MQ -->|post_action_queue_2| REC["recommend-service<br/>行为入库"]
    MQ -->|post_action_queue_3| USR2["user-service<br/>我的点赞 / 收藏"]
    MQ -->|post_sync_queue| SEARCH["search-service<br/>写入 ES"]
    MQ -->|post_cache_queue| POSTC2["post-service<br/>缓存重建"]
    NQ -->|notification_create_queue| NMSG["notification-service<br/>唯一落库点（手动 ACK + 死信）"]
    FAN -->|每实例一条匿名队列| WS["ws-service<br/>各实例推本地连接"]
```

> 带死信队列的链路：`post.action`、`post.sync`、`post.cache`、`notification.create`。消费失败重试耗尽的进入 `*_dlq`，便于事后补偿。
>
> 推送广播为什么要 fanout + 匿名队列：普通队列是**竞争消费**，同一条消息只会落到一个实例，用户连在别的实例上就收不到；fanout 让每个实例都收到一份，各自推给自己持有的连接。

---

## 技术栈

| 分类 | 技术 | 版本 / 说明 |
| :--- | :--- | :--- |
| 语言 | Java | 22（`infrastructure`、`services` 模块编译级别） |
| 基础框架 | Spring Boot | 3.3.4 |
| 微服务 | Spring Cloud / Spring Cloud Alibaba | 2023.0.3 / 2023.0.3.2 |
| 注册与配置 | Nacos | 服务发现，配置以本地 `application*.yml` + 环境变量为主 |
| 网关 | Spring Cloud Gateway | WebFlux 响应式网关，自定义全局过滤器 |
| 流量治理 | Alibaba Sentinel | 网关限流熔断，Dashboard 配置规则 |
| 认证 | Spring Security + JJWT | 0.12.6；网关签发内部签名头，下游验签 |
| 数据访问 | MyBatis-Plus | 3.5.15（分页插件、`@TableName` 映射） |
| 连接池 | Druid | 1.2.27 |
| 关系型库 | MySQL | Connector 9.1.0，按服务拆库 |
| 文档库 | MongoDB | 评论与评论点赞 |
| 缓存 | Redis + Redisson | Redisson 3.39.0；缓存注解、分布式锁、布隆过滤器 |
| 消息 | RabbitMQ | Spring AMQP，手动 ACK + 死信队列 |
| 搜索 | Elasticsearch + IK | Spring Data Elasticsearch，`ik_max_word` 分词 |
| 对象存储 | MinIO | 8.6.0 SDK，预签名直传与分片 |
| 状态机 | Spring StateMachine | 4.0.0，帖子与草稿两套状态机 |
| 实时通信 | Netty-SocketIO | 2.0.14 |
| RPC | gRPC + Protobuf | 1.65.1 / 3.25.3，Java 与 Python 互通 |
| 可观测 | Micrometer Tracing + Zipkin + Actuator | 采样率 1.0，可选部署 Zipkin |
| API 文档 | SpringDoc OpenAPI | 2.6.0，每个服务自带 Swagger UI |

---

## 目录结构

```text
weave-backend/
├── gateway/                                  # API 网关：路由、JWT 鉴权、白名单、Sentinel、布隆守护
│   └── src/main/resources/
│       ├── application.yml                   # 端口、Nacos、Sentinel、布隆规则
│       ├── application-route.yml             # 路由表（/api/** → lb://<service>）
│       └── application-whitelist.yml         # 免登录白名单（方法:路径）
│
├── infrastructure/                           # 自研 Spring Boot Starter
│   ├── common-spring-boot-starter/           # ApiResult / ApiStatus、DTO、Header 常量、JwtUtil、SignatureUtil、OpenAPI
│   ├── exception-spring-boot-starter/        # AbstractBusinessException + 全局异常处理
│   ├── security-spring-boot-starter/         # 内部请求头验签 → SecurityContext
│   ├── redis-spring-boot-starter/            # RedisUtil、缓存注解、分布式锁、布隆过滤器（预热 + 对账）
│   ├── rabbitmq-spring-boot-starter/         # 交换机 / 队列 / 死信声明、MQUtil
│   ├── mybatis-plus-spring-boot-starter/     # 分页插件自动配置
│   └── minio-spring-boot-starter/            # MinioUtil（put / get / stat / 预签名 / 分片）
│
├── services/                                 # 业务服务
│   ├── user-service/                         # 4100（认证 + 用户资料，原 auth-service 已并入）
│   ├── captcha-service/                      # 非 Web，MQ 消费者
│   ├── message-service/                      # 4300（HTTP）+ 4302（Socket.IO）：私信域 + 通知域
│   ├── comment-service/                      # 4400
│   ├── club-service/                         # 4500
│   ├── search-service/                       # 4600
│   ├── post-service/                         # 4700（帖子 + 草稿审核，原 draft-service 已合并）
│   ├── file-service/                         # 4702
│   ├── recommend-service/                    # 4800
│   ├── rag-service/                          # 4900（gRPC 客户端 + SSE）
│   └── rag-py-service/                       # Python：分块 / 向量化 / 检索 / 生成
│
├── docs/                                     # 设计记录、SQL、验收清单
│   ├── file-service.md                       # 文件控制面实施记录
│   ├── direct-upload-usage.md                # 直传接口使用说明
│   ├── direct-upload-evaluation.md           # 直传方案评估
│   ├── draft-post-merge-evaluation.md        # 草稿服务合并评估
│   ├── post-content-merge-plan.md            # draft/post 领域真合并方案（单聚合/单状态机，已落地）
│   ├── auth-user-merge-plan.md               # auth/user 合并为单服务 + 单账号表方案
│   ├── upload-tmp-promotion.md               # 上传链路：tmp/ 前缀 + 确认转正 + 桶生命周期
│   ├── manual-todo.md                        # 推荐服务手动验收清单
│   ├── notification-evaluation.md            # 通知功能可行性评估（含 11 个现有缺陷）
│   ├── message-service-refactor-plan.md      # chat → message 改名 + 私信/通知双域拆分方案
│   ├── message-service.md                    # 消息中心实施记录（契约 / MQ 拓扑 / 上线步骤）
│   └── sql/                                  # 内容服务单库 DDL、消息中心迁移脚本等
│
├── pom.xml                                   # 聚合 POM（Java 21 基线，子模块覆盖为 22）
└── README.md
```

---

## 快速开始

### 1. 环境要求

| 依赖 | 版本 | 必需 | 说明 |
| :--- | :--- | :---: | :--- |
| JDK | 22+ | ✅ | `infrastructure` / `services` 编译级别为 22 |
| Maven | 3.9+ | ✅ | 验证版本：3.9.9 |
| MySQL | 8.0+ | ✅ | 每个服务一个库 |
| Redis | 8+ | ✅ | 缓存、分布式锁、布隆过滤器 |
| RabbitMQ | 3.12+ | ✅ | 开启管理台便于排查 |
| Nacos | 2.x（建议 2.3+） | ✅ | 服务注册与发现 |
| MongoDB | 6+ | 评论必需 | 评论服务 |
| Elasticsearch | 7.17+ 或 8.x | 搜索必需 | **需安装与 ES 版本一致的 IK 分词器** |
| MinIO | 任意稳定版 | 文件/头像必需 | SDK 8.6.0 |
| Python | 3.10+ | RAG 必需 | 仅 `rag-py-service` |
| Zipkin | 最新稳定版 | 可选 | 不启动时建议关闭 tracing |
| Sentinel Dashboard | 1.8.x | 可选 | 网关限流规则可视化配置 |

### 2. 启动中间件

本地开发可以直接用 Docker 起一套（端口与默认配置一致）：

```bash
docker run -d --name weave-mysql  -p 3306:3306  -e MYSQL_ROOT_PASSWORD=root mysql:8.0
docker run -d --name weave-redis  -p 6379:6379  redis:7
docker run -d --name weave-rabbit -p 5672:5672 -p 15672:15672 rabbitmq:3-management
docker run -d --name weave-mongo  -p 27017:27017 mongo:7
docker run -d --name weave-minio  -p 9000:9000 -p 9001:9001 \
  -e MINIO_ROOT_USER=minioadmin -e MINIO_ROOT_PASSWORD=minioadmin \
  minio/minio server /data --console-address ":9001"
docker run -d --name weave-nacos  -p 8848:8848 -e MODE=standalone nacos/nacos-server:v2.3.2
```

Elasticsearch 建议单节点 + 关闭安全认证（仅本机开发）：

```bash
docker run -d --name weave-es -p 9200:9200 \
  -e discovery.type=single-node -e xpack.security.enabled=false \
  docker.elastic.co/elasticsearch/elasticsearch:8.13.4
# 然后安装与 8.13.4 匹配的 IK 分词器（medcl/elasticsearch-analysis-ik 的 release 包），重启 ES
```

启动后需要在 MinIO 控制台（<http://localhost:9001>）创建两个桶，并与对应服务的 `MINIO_BUCKET` 保持一致：`post`（帖子资源、文件服务签发）、`avatar`（头像）。

### 3. 初始化数据库

```sql
CREATE DATABASE IF NOT EXISTS `weave-user`      DEFAULT CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS `weave-post`      DEFAULT CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS `weave-club`      DEFAULT CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS `weave-message`   DEFAULT CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS `weave-recommend` DEFAULT CHARACTER SET utf8mb4;
```

> 库名带连字符，SQL 中必须用反引号包裹。

| 库 | 表 | 建表方式 |
| :--- | :--- | :--- |
| `weave-user` | `users`（统一账号）、RBAC 表、`user_relations`、`user_actions` | 开发库执行 [docs/sql/account-single-table.sql](docs/sql/account-single-table.sql) 重建账号/RBAC 表；其余表按 `user-service` 实体建。原 `weave-auth`、`user_info` 已退役 |
| `weave-post` | `post`、`post_resource` | 老基线按 `post-service` 实体建表；再执行 [docs/sql/post-content-merge.sql](docs/sql/post-content-merge.sql) 统一草稿态 |
| `weave-club` | `clubs`、`members`、`activities` | 按 `club-service` 实体建表 |
| `weave-message` | `im_conversation`、`im_conversation_member`、`im_message`、`notification` | 执行 [docs/sql/message-service.sql](docs/sql/message-service.sql)（含从 `weave-chat` 重命名的迁移） |
| `weave-recommend` | `user_action` | 见 [docs/manual-todo.md](docs/manual-todo.md) 第 2 节（含索引） |
| MongoDB `weave` | `comments`、`comment_likes` | Spring Data MongoDB 首次写入时自动创建 |

> 说明：仓库只为内容服务的草稿 / 直传表提供了 DDL，其余表以 MyBatis-Plus 实体为准（字段为下划线命名，`map-underscore-to-camel-case` 已开启）。重建库时按实体字段补齐即可。

### 4. 配置连接与密钥

配置分两层：**密钥**（所有服务必须一致）和**连接信息**（每个服务不同）。

**① 密钥：`JWT_SECRET` / `INTERNAL_SECRET`**

网关的 `application.yml` 用 `${JWT_SECRET}` / `${INTERNAL_SECRET}` 引用且没有默认值，因此必须提供，二选一：

```bash
# bash / zsh
export JWT_SECRET="至少 32 字节的随机字符串"
export INTERNAL_SECRET="另一个至少 32 字节的随机字符串"
```

```powershell
# PowerShell
$env:JWT_SECRET = "至少 32 字节的随机字符串"
$env:INTERNAL_SECRET = "另一个至少 32 字节的随机字符串"
```

或者在网关的 `application-dev.yml` 里直接写 `weave.jwt.secret` / `weave.internal.secret`（profile 配置优先级更高，占位符就不再解析），并额外补一个同值的 `jwt.secret`（原因见下方第 3 条约定）。

**② 连接信息：方式 A（推荐）或方式 B**

**方式 A：本地 `application-dev.yml`（已被 `.gitignore` 忽略）**

每个服务在 `src/main/resources/application-dev.yml` 写自己的连接信息，`spring.profiles.active` 默认就是 `dev`。以 `post-service` 为例：

```yaml
spring:
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
  datasource:
    url: "jdbc:mysql://localhost:3306/weave-post?serverTimezone=UTC&characterEncoding=utf8"
    username: root
    password: change-me
  data:
    redis:
      host: 127.0.0.1
      port: 6379
  rabbitmq:
    host: 127.0.0.1
    port: 5672
    username: admin
    password: admin

minio:
  endpoint: http://localhost:9000
  access-key: minioadmin
  secret-key: minioadmin
  bucket: post

weave:
  internal:
    secret: change-me-at-least-32-bytes-long-key
  jwt:
    secret: change-me-at-least-32-bytes-long-key

# JwtUtil 的自动装配条件是 jwt.secret（不是 weave.jwt.secret），
# 这两个 key 必须填同一个值，否则会出现「Bean 不存在」或「签发 / 验签密钥不一致」。
jwt:
  secret: change-me-at-least-32-bytes-long-key
```

**方式 B：环境变量（适合容器与 CI）**

| 变量 | 用途 | 使用方 |
| :--- | :--- | :--- |
| `NACOS_SERVER_ADDR` | Nacos 地址，如 `127.0.0.1:8848` | 全部服务 |
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | JDBC 连接 | `auth` `user` `post` `club` `chat` `recommend` |
| `REDIS_HOST` / `REDIS_PORT` | Redis | 全部 |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` / `RABBITMQ_USERNAME` / `RABBITMQ_PASSWORD` | 消息队列 | `auth` `user` `post` `club` `chat` `search` `recommend` `captcha` |
| `MONGODB_URI` / `MONGODB_DATABASE` | MongoDB 连接串与库名 | `comment` |
| `ES_URIS` | ES 地址，如 `http://localhost:9200` | `search` |
| `MINIO_ENDPOINT` / `MINIO_PUBLIC_ENDPOINT` | MinIO 内网地址 / 浏览器可达地址 | `user` `post` `file` |
| `MINIO_ACCESS_KEY` / `MINIO_SECRET_KEY` / `MINIO_BUCKET` | MinIO 凭据与桶 | `user` `post` `file` |
| `JWT_SECRET` | 访问 / 刷新令牌密钥 | `gateway` `auth` `chat`（`post` 的 yml 也引用了该占位符） |
| `INTERNAL_SECRET` | 网关与下游的 HMAC 签名密钥 | `gateway` `post` `comment` `file` |
| `MAIL_USERNAME` / `MAIL_PASSWORD` | SMTP 账号与**授权码** | `captcha` |
| `RESET_PASSWORD_URL` | 找回密码页面地址 | `captcha` |
| `SENTINEL_DASHBOARD` | Sentinel 控制台地址 | `gateway` |
| `BLOOM_GUARD_MODE` | `off` / `shadow` / `enforce` | `gateway` |
| `STATIC_LOCATIONS` | 前端构建产物目录（可选） | `gateway` |

**三条硬性约定：**

- `JWT_SECRET` 至少 32 字节（HS256 要求 256 位），且**所有签发 / 校验方必须一致**；
- `INTERNAL_SECRET` 必须**全服务一致**，任何一个服务不一致都会静默退化为「未登录」；
- 无论用哪种方式，`jwt.secret` 与 `weave.jwt.secret` 都要存在且同值 —— 前者决定 `JwtUtil` 是否被装配，后者是它真正读取的密钥。

> 上面两个密钥变量只对 `application.yml` 里显式写了 `${...}` 的服务生效（目前是 `gateway` / `post` / `comment` / `file`）。其余服务的 `weave.jwt.secret`、`weave.internal.secret` 请写进各自的 `application-dev.yml`，或改用松散绑定的 `WEAVE_JWT_SECRET`、`WEAVE_INTERNAL_SECRET`（会映射到同名 `weave.*` 属性）。

### 5. 构建

```bash
# 仓库根目录执行；必须先 install，否则服务会从本地 .m2 取到旧的 Starter
mvn -DskipTests install
```

构建通过后，各服务产物在 `services/<service>/target/<artifactId>-0.0.1-SNAPSHOT.jar`。

> 修改了 `infrastructure/**` 后务必重新执行本条命令 —— 用 `mvn spring-boot:run` 单独启动服务时，它读的是 `.m2` 里的 Starter jar，不是源码。

### 6. 启动

启动顺序：**Nacos → 其它中间件 → 业务服务（无强制顺序）→ 网关**。每个服务一个终端：

```bash
# 业务服务（示例）
mvn -pl services/user-service spring-boot:run
mvn -pl services/post-service spring-boot:run
mvn -pl services/file-service spring-boot:run
mvn -pl services/comment-service spring-boot:run
mvn -pl services/club-service spring-boot:run
mvn -pl services/search-service spring-boot:run
mvn -pl services/recommend-service spring-boot:run
mvn -pl services/message-service spring-boot:run
mvn -pl services/captcha-service spring-boot:run
mvn -pl services/rag-service spring-boot:run

# 网关（最后启动）
mvn -pl gateway spring-boot:run
```

也可以用打包产物：

```bash
java -jar services/user-service/target/user-service-0.0.1-SNAPSHOT.jar
```

> 网关默认监听 80 端口。Windows 下绑定 80 需要管理员权限，可临时改端口：
> `mvn -pl gateway spring-boot:run -Dspring-boot.run.arguments=--server.port=8080`

### 7. 验证

```bash
# 经网关访问（/api/post/health 在白名单内，无需 Token）
curl http://localhost/api/post/health
# 服务运行正常

# 网关健康检查
curl http://localhost/actuator/health
# {"status":"UP"}

# 注册 → 登录 → 带 Token 访问受保护接口
curl -X POST http://localhost/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email":"you@example.com","password":"your-password"}'
```

**Swagger UI**：每个 Web 服务自带，地址为 `http://localhost:<端口>/swagger-ui/index.html`（端口见上方[服务一览](#服务一览)）；`captcha-service` 是非 Web 应用，没有文档页。

### 8. RAG Python 端（可选）

智能问答依赖 `rag-py-service`，需要额外准备 Python 环境：

```bash
cd services/rag-py-service

python -m venv .venv
# Windows: .venv\Scripts\activate    macOS / Linux: source .venv/bin/activate
pip install -r requirements.txt

python scripts/download_model.py   # 下载 bge-small-zh-v1.5 到 models/（约 100 MB）
python scripts/ingest.py           # 用 data/vector_store/chunks.json 构建 Chroma 向量库
python -m src.server               # 启动 gRPC 服务（6666）并注册到 Nacos
```

- LLM 用 OpenAI 兼容协议，默认指向 DeepSeek；Key 写在 `services/rag-py-service/.venv/.env` 的 `OPENAI_API_KEY`（`config/llm_config.py` 固定读取该路径）。
- `data/documents/` 里是学校文档，分块结果 `chunks.json` 未入库，需先用 `pdf_loader` + `chunker.save_chunks` 生成；`models/`、向量库目录同样被 `.gitignore` 忽略。
- 服务名与端口在 `config/nacos_config.py`（`rag-engine` / `6666`），Java 端通过 `discovery:///rag-engine` 发现；只想单独调试可加 `--no-nacos`。

---

## 配置说明

### 业务开关

| 配置前缀 | 服务 | 作用 |
| :--- | :--- | :--- |
| `weave.bloom.*` | `post` `user` `comment` `gateway` | 布隆过滤器开关、预热、对账、网关拦截模式（`off` / `shadow` / `enforce`） |
| `weave.file.direct-upload.*` | `file`（签发侧）、`post`（验收侧） | 允许的类型与大小、分片参数、预签名有效期、清理策略 |
| `weave.file.avatar-upload.*` | `file`、`user` | 头像类型、大小、Key 前缀、有效期 |
| `weave.file.upload-quota.*` | `file` | 单用户每小时预签名配额 |
| `recommend.*` | `recommend` | 热门榜时间窗（7/30/90 天）、刷新间隔、相似度窗口与缓存 |
| `socketio.*` | `chat` | Socket.IO 监听地址与端口（默认 4302） |

### 默认值之外需要注意的几点

- **布隆过滤器上线先 `shadow`**：只记日志不拦截，观察误杀率后再切 `enforce`；存量预热完成前网关一律放行。
- **直传有效期固定在服务端**：客户端不能指定读 URL 过期时间，避免签名被长期复用。
- **Zipkin 未启动时**：把 `management.tracing.enabled` 设为 `false`，或接受启动阶段的导出重试日志。
- **`@Scheduled` 的 `fixedDelayString` 只接受毫秒数**（如 `600000`）——写 `10m` 会在启动时抛 `NumberFormatException`。

---

## API 概览

- **统一入口**：`http://localhost/api/**`（网关）
- **响应格式**：多数接口返回

```json
{
  "code": 200,
  "message": "请求成功",
  "data": {}
}
```

  `code` 是业务状态码（各服务用 `*ApiStatus` 枚举定义），HTTP 200 只代表请求到达；少数接口（如 `GET /api/recommend/post`）直接返回数据体。

- **鉴权**：
  - 访问令牌：`Authorization: Bearer <accessToken>`
  - 刷新令牌：登录后写入 `HttpOnly` Cookie（`Refresh-Token`，路径 `/refresh`），`GET /api/auth/refresh` 换取新令牌
  - 网关校验后丢弃 `Authorization`，改用内部签名头传用户身份

| 领域 | 方法与路径 | 说明 |
| :--- | :--- | :--- |
| 登录 | `POST /api/auth/login` | 返回访问令牌并下发刷新 Cookie |
| 注册 | `POST /api/auth/register/step1` / `step2` | 发送验证码 → 校验并注册 |
| 令牌 | `GET /api/auth/refresh` | 刷新访问令牌 |
| 用户 | `GET /api/user/{id}/info`、`PUT /api/user/info` | 资料查询与修改 |
| 社交 | `POST /api/user/{userId}/follow`、`/block`、`/mute` | 关注 / 拉黑 / 禁言 |
| 帖子 | `GET /api/post/{id}`、`POST /api/post`、`GET /api/post/hot` | 详情、发布、热门 |
| 互动 | `POST /api/post/{id}/like`、`/collect` | 点赞、收藏（删除同路径） |
| 草稿 | `POST /api/draft`、`PUT /api/draft/{id}/submit`、`/approve` | 存草稿、提交审核、审核通过即发布 |
| 评论 | `POST /api/comment`、`GET /api/comment/post/{postId}/hot` | 发表评论、热评列表 |
| 社团 | `GET /api/club/clubs`、`GET /api/activity/week` | 社团列表、本周活动 |
| 搜索 | `GET /api/search/post?keyword=xxx&page=1&size=10` | ES 全文搜索 |
| 推荐 | `GET /api/recommend/post?userId=1&limit=10` | 推荐帖子 ID 列表 |
| 私信 | `GET /api/im/conversations`、`GET /api/im/conversation/{id}/messages`、`WS /socket.io` | 会话列表、历史消息、实时收发 |
| 通知 | `GET /api/notification/list`、`GET /api/notification/unread-count`、`POST /api/notification/read`、`POST /api/notification/read-all` | 通知列表（游标分页）、未读分组、标记已读 |
| 文件 | `GET /api/file/url`、`POST /api/file/urls` | 签发读 URL（单个 / 批量） |
| 问答 | `POST /api/rag/ask/stream` | SSE 流式回答 |

> 服务间内部接口（`/internal/file/**`）只在集群内调用，不经过网关。

---

## 关键设计

1. **认证只做一次，下游只信签名头** —— 网关 `JwtFilter` 解析 Token 后签名，下游 `HeaderFilter` 验签，避免每个服务重复解析 JWT，也防止外部直接伪造用户头。全程不查 Redis：登录信息都放在 token 里，鉴权是无状态的。WebSocket 直连 4302、不经过网关，握手时用同一套规则自校验（签名 + 过期），同样不依赖 Redis。
2. **布隆过滤器挡「一定不存在」的 ID** —— 三层兜底：ID 形状校验（过滤 `/api/post/hot` 这类静态段）、预热就绪标记（`bloom:<resource>:ready`）、`off / shadow / enforce` 三档模式；实时写入跟随事务提交，另有定时对账补齐漏登记的 ID。实现见 [BloomService](infrastructure/redis-spring-boot-starter/src/main/java/com/weave/redis/bloom/BloomService.java) 与 [BloomSyncJob](infrastructure/redis-spring-boot-starter/src/main/java/com/weave/redis/bloom/BloomSyncJob.java)。
3. **账号域单服务、单账号表** —— 认证与资料合并到 `user-service`；`users` 一行同时保存登录凭证与公开资料，资料实体/查询不映射密码；注册在一次本地事务内写账号、设默认昵称并授默认角色，不再跨服务创建 `user_info`。对外仍保留 `/api/auth/**` 与 `/api/user/**` 两段契约。见 [单表合并方案](docs/auth-user-merge-plan.md)。
4. **内容服务真合并：一个 Post 聚合、一个状态机** —— `draft` 不再是一个实体/表/包，而是统一 `Post` 的 `DRAFT` 状态；草稿与已发布内容共用一张 `post` 表、一个 ID、一个状态机，审核通过只把同一行 `PENDING→PUBLIC`，不再插新帖子/复制资源。原 `draft-service` 并入 `post-service` 的进程/单库合并与去 saga 记录见 [评估记录](docs/draft-post-merge-evaluation.md)，领域真合并方案与实施状态见 [post-content-merge-plan.md](docs/post-content-merge-plan.md)。
5. **文件直传，服务端只发签名** —— 浏览器直传 MinIO：小文件单次 PUT、大文件分片；**签发下放到 `file-service`**（`/api/file/presign`、`/api/file/multipart/*`），对象先写 `tmp/` 前缀，业务确认时再幂等转正到正式前缀，未转正对象由桶生命周期兜底；**业务服务不持有任何上传配置**（不签发、不复核、不登记、不清理）；所有读 URL 也由 `file-service` 统一签名。[实施记录](docs/file-service.md) · [直传接口](docs/direct-upload-usage.md) · [tmp/ 转正方案](docs/upload-tmp-promotion.md)
6. **异步链路的默认选择是 MQ，不是同步调用** —— 发帖后同步搜索索引、收集行为给推荐、发送邮件、多实例消息推送，都走 RabbitMQ，关键队列配置死信兜底。
7. **消息中心一个服务、两个域** —— `message-service` 内部按 `im` / `notification` 分包，互不依赖，只共享 `push`（连接注册、在线态、推送）与 `common`；HTTP 路径也按域拆成 `/api/im/**` 与 `/api/notification/**`。私信只进 `im_message`，通知只进 `notification`，**两个入口就是两个独立红点**（聊天 = 会话未读之和，通知 = `notification` 未读），各点各清；只有底部合并成单个"消息"入口时才会相加。通知"先落库（单点消费 + 手动 ACK）再广播（fanout 匿名队列）"，未读数走 DB 为准 + 60 秒 Redis 缓存、写入即失效。[方案与取舍](docs/message-service-refactor-plan.md) · [通知可行性评估](docs/notification-evaluation.md)
8. **推荐分两层** —— 热门榜按权重（浏览 1 / 点赞 3 / 收藏 5）和时间窗（7 → 30 → 90 天，逐级回退）每 60 秒刷新；个性化部分用 item-based 协同过滤算余弦相似度，每天 02:00 重算。
9. **RAG 用 gRPC 流式串起 Java 与 Python** —— Python 端负责文档分块、`bge-small-zh-v1.5` 向量化、Chroma 检索与 LLM 生成，通过 Nacos 注册为 `rag-engine` 供 Java 端发现，最终以 SSE 吐给浏览器。
10. **可观测性内建** —— 服务统一引入 Micrometer Tracing + Zipkin 上报（多数服务采样率 1.0），并暴露 Actuator 端点。

---

## 开发指南

### 分层约定

每个业务服务保持同一套结构：`controller` → `service`（接口 + `impl`）→ `repository` / `mapper`；跨服务调用放 `feign`（配 `fallback`），异步消费放 `consumer`，定时任务放 `task` / 独立的 `*SyncJob`。

### 新增一个服务

1. 在 `services/` 下建模块，父 POM 为 `services`；
2. 至少引入 `common-spring-boot-starter`（统一响应）、`exception-spring-boot-starter`（异常）、`security-spring-boot-starter`（验签）与 Nacos Discovery；
3. 在 `gateway/src/main/resources/application-route.yml` 增加 `Path=/api/xxx/**` 路由；
4. 需要免登录就在 `application-whitelist.yml` 加 `方法:路径`（格式如 `GET:/api/xxx/**`）；
5. 跨服务密钥沿用 `INTERNAL_SECRET`，并在 `application-dev.yml` 中补齐连接信息。

### 测试

```bash
mvn test                                   # 全部模块
mvn -pl services/post-service test         # 单个模块
mvn -pl services/post-service test -Dtest=PostServiceTest
```

- 纯单元测试（Mockito）不需要中间件；
- 标注 `@SpringBootTest` 的用例（如 `user-service` 的 `RedisCacheTest`、`RedissionLockTest`）需要本地 MySQL / Redis 可用，否则请跳过。

### 常见坑

| 现象 | 原因与处理 |
| :--- | :--- |
| 启动报 `Could not resolve placeholder 'DB_URL'` | 未提供环境变量且没有 `application-dev.yml`，按上文补齐 |
| 网关 401 / 下游拿不到用户 / 启动缺少 JwtUtil | `JWT_SECRET` 或 `INTERNAL_SECRET` 在服务间不一致，或未按各服务 yml 的占位符注入；`user-service` 同时需要 `JWT_SECRET` 与 `INTERNAL_SECRET` |
| 改完 Starter 不生效 | 忘记 `mvn install`，服务仍在用 `.m2` 里的旧 jar |
| 定时任务不执行 | 启动类缺少 `@EnableScheduling`（`post` / `user` / `comment` / `recommend` 已加） |
| 搜索中文分词不生效 | ES 未安装 IK 插件，或插件版本与 ES 不一致 |
| `post-service` 连不上本机 Redis | 它的 `application.yml` 仍用 Boot 2 的 `spring.redis.*`；在 dev yml 里用 `spring.data.redis.*` 覆盖即可 |
| 布隆过滤器误杀真实数据 | 检查是否预热完成（`bloom:*:ready`）、是否在 `shadow` 模式，以及 ID 类型是否统一为字符串 |

---

## 路线图

- [x] 账号体系（邮箱验证码、JWT 双令牌、找回密码）
- [x] 认证与用户资料合并为 `user-service` 的单账号表模型
- [x] 用户资料、关注 / 拉黑 / 禁言、头像直传
- [x] 帖子发布 / 编辑 / 隐藏、点赞收藏
- [x] 草稿箱与审核发布状态机
- [x] 树形评论（MongoDB）
- [x] 社团、成员与活动
- [x] 全文搜索（ES + IK，MQ 增量同步）
- [x] 热门榜与协同过滤推荐
- [x] 实时私信（Socket.IO）
- [x] 文件预签名直传与分片上传
- [x] 网关鉴权、限流熔断、布隆防穿透
- [x] RAG 智能问答（gRPC + SSE）
- [x] 分布式链路追踪（Zipkin）
- [ ] 通知中心（站内信 / 系统通知）
- [ ] 管理后台
- [ ] Docker Compose 一键启动
- [ ] CI 流水线与测试覆盖率门禁
- [ ] 生产部署清单（K8s / 灰度）

---

## 贡献与反馈

欢迎提 Issue 与 PR：

1. Fork 本仓库并新建分支（`feature/xxx`、`fix/xxx`）；
2. 改动后至少保证 `mvn -DskipTests install` 通过，涉及逻辑的补上单元测试；
3. 提交前确认没有把 `application-dev.yml`、`.env`、密钥提交上去（`application-dev.yml` 已被根 `.gitignore` 忽略；`rag-py-service/.env` 由该目录自己的 `.gitignore` 覆盖）；
4. 提 PR 时说明动机、改动点与验证方式。

问题与建议请走 [Issues](https://github.com/Ducknights/Graduation-Design/issues)。

---

## 许可证

本项目采用 [Apache License 2.0](LICENSE) 开源，版权归 ducknights 所有（Copyright © 2026 ducknights）。

你可以按照许可证条款使用、复制、修改、合并、发布、分发、再许可及销售本项目的副本。分发时请保留 [LICENSE](LICENSE) 及原有的版权、专利、商标和归属声明，并注明修改过的文件。本项目按“原样”提供，不附带任何明示或默示的保证；完整条款以 [LICENSE](LICENSE) 为准。

---

## 致谢

- [Spring Boot](https://spring.io/projects/spring-boot) / [Spring Cloud](https://spring.io/projects/spring-cloud) / [Spring Cloud Alibaba](https://github.com/alibaba/spring-cloud-alibaba)
- [MyBatis-Plus](https://baomidou.com/) · [Redisson](https://redisson.pro/) · [Hutool](https://hutool.cn/) · [Druid](https://github.com/alibaba/druid)
- [Netty-SocketIO](https://github.com/mrniko/netty-socketio) · [SpringDoc OpenAPI](https://springdoc.org/) · [MinIO](https://min.io/) · [Elasticsearch IK](https://github.com/medcl/elasticsearch-analysis-ik)
- [Shields.io](https://shields.io) 提供徽章服务
- 以及所有在 [docs/](docs/) 里留下设计记录与踩坑经验的协作者
