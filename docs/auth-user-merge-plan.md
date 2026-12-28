# auth / user 单表合并开发文档

> 状态：主体实施完成（2026-12-28）——代码、DDL、配置与部署已落地，编译及可离线执行的单元测试通过；需 MySQL/Redis/RabbitMQ/Nacos 的端到端回归见 §8。
> 范围：`services/auth-service` 完整并入 `services/user-service`
> 数据前提：项目处于开发阶段，旧账号、资料与令牌均不作为需要保留的数据；直接从新模型重建开发库，不编写存量迁移脚本。

## 1. 目标与决策

把认证与用户资料合成**一个账号域**，而不是只把两个 Spring Boot 进程塞进同一个 JVM。

| 决策项 | 采用方案 |
| --- | --- |
| 部署 | 只保留 `user-service`，服务名不变、端口仍为 `4100` |
| 构建 | 删除独立 `auth-service` Maven 模块，认证代码作为宿主模块内的 `auth` 子包 |
| 数据源 | 只使用 `weave-user` 一个库、一个数据源、一个本地事务 |
| 账号模型 | 认证凭证与公开资料合成一张 `users` 表；旧 `user_info` 退役 |
| 角色模型 | `roles`、`permissions`、`user_roles`、`role_permissions` 保留为 RBAC 关联表，不塞进账号行 |
| 对外接口 | `/api/auth/**`、`/api/user/**` 路径及既有响应约定不变 |
| 网关 | `/api/auth/**` 与 `/api/user/**` 都路由到 `lb://user-service`，白名单规则不变 |
| 非目标 | 不重命名为 `account-service`，不改前端调用路径，不重写 JWT / 验证码 / 找回密码业务流程 |

选择单表不是为了少一张表，而是让“一个用户”只有一条主记录：

- 邮箱只保留一个唯一约束；
- 不再存在 `users.id == user_info.id` 的应用层同步不变量；
- 登录查一次账号行就能拿到 `id / name / avatar / password / roles / authorities`；
- 注册不再创建第二张业务主表，也不会出现半边账号或孤儿档案。

## 2. 目标数据模型

建表脚本见 [account-single-table.sql](sql/account-single-table.sql)。该脚本是**开发环境破坏性重建脚本**，会删除旧的 `users`、`user_info` 和四张 RBAC 表，不用于需要保留数据的库。

### 2.1 统一账号表 `users`

| 列 | 用途 | 约束 |
| --- | --- | --- |
| `id` | 全站使用的用户 ID | `BIGINT AUTO_INCREMENT PRIMARY KEY` |
| `email` | 登录名、验证码注册键 | `NOT NULL`，唯一索引 `uk_users_email` |
| `password` | BCrypt 密文 | `NOT NULL`，只由认证查询读取 |
| `name` | 公开昵称，注册时设为 `用户{id}` | `NOT NULL DEFAULT ''`，资料 DTO 可读写 |
| `avatar` | 头像对象 Key | 可空 |
| `gender` | 性别枚举存储值 `0/1/2` | `TINYINT`，可空 |
| `birthday` / `address` / `motto` | 公开资料 | 可空 |
| `create_time` / `update_time` | 审计时间 | 数据库默认值维护 |

### 2.2 两条映射路径

- 认证路径：`UserAuthDto` 映射 `users`，只声明 `id/email/password`；`AuthMapper` 的自定义登录查询另外读取公开的 `name/avatar` 与 RBAC 名称。
- 资料路径：`UserInfo` 映射同一张 `users`，**实体中没有 `password` 字段**。`UserInfoMapper` 的详情/摘要查询只选择公开列；更新同样不会触碰密码。
- 返回边界：认证响应只返回 `UserDto`（`id/name/avatar/roles`），资料响应只返回 `UserInfoVo` / `UserBriefDto` / `UpdateUserInfoDto`，都不含密码。

### 2.3 RBAC 与默认角色

- `user_roles` 仍是账号与角色的关联表，注册事务会插入 `role_id = 2` 的默认角色。
- 新开发库至少需要种子角色 `(2, 'USER', '普通用户')`；其余角色、权限由实际开发库既有种子维护，本脚本不虚构业务权限。
- `roles` / `permissions` 是参考数据，不是需要合并进账号行的属性。

## 3. 代码归属

```text
services/user-service/src/main/java/com/weave/user/
├── UserMainApplication.java          # 唯一启动类
├── controller/                       # AuthController 与 Action/Relation/UserInfo 并列
├── service/                          # AuthService 与资料、关系、互动服务接口并列
├── mapper/                           # AuthMapper 与 Action/Relation/UserInfo Mapper 并列
├── model/
│   ├── dto/                          # 登录、注册、重置密码 DTO 与资料 DTO 同包
│   ├── eunms/                        # AuthApiStatus 与 UserApiStatus 等枚举同包
│   └── constant/                     # AuthTokenTtl（原认证侧 TTL 常量）与 CacheSpec 同包
└── exception/                        # AuthExceptionHandler、共用 BusinessException 同包
```

要点：

1. **不再保留 `com.weave.user.auth.*` 包树**。认证按技术职责直接进入宿主既有分层包，和资料/关系类并列；后续调整代码时不再按原服务来源分目录。
2. 所有类都在启动类根包 `com.weave.user` 下，默认组件扫描与 Mapper 扫描都能覆盖，不需要 `scanBasePackages` 或 `@MapperScan`。
3. `AuthMapper.xml` 移到宿主 `resources/mapper/`，`namespace="com.weave.user.mapper.AuthMapper"`，`resultMap` 类型为 `com.weave.user.model.dto.CustomUserDetails`。
4. 原认证 TTL 常量类 `CaCheTTL` 迁到现有 `model.constant` 包并改名为 `AuthTokenTtl`；认证状态枚举进入现有 `model.eunms`，与 `UserApiStatus` 放在同一包。
5. `pom.xml` 给宿主补 `spring-boot-starter-validation`（认证 DTO 校验需要实现）和 `spring-security-crypto`（BCrypt）。
6. `AuthMainApplication`、独立 `Dockerfile`、`application.yml`、banner 均删除；没有 `@Async`，不迁移 `@EnableAsync`。
7. 认证 Feign 客户端、fallback、仅用于建档的 `AuthUserDto`、`UserInfoService#createUser` 和 `POST /api/user/info` 入口一并删除，避免留下绕过密码的账号创建后门。

## 4. 关键业务流

### 4.1 注册：本地单事务

调用链：`AuthController.verify -> AuthService.verifyCode -> AuthService.register`。`AuthService` 的类级 `@Transactional` 覆盖以下数据库工作：

```text
校验并消费 Redis 验证码（不参与数据库回滚）
  └─ INSERT users(email, password=BCrypt, name 使用 DDL 临时默认)
       ├─ UPDATE users SET name = '用户' + id WHERE id = 新账号 id
       ├─ INSERT user_roles(user_id, role_id=2)
       └─ bloomService.markCreated(USER, id)
            └─ 当前事务 afterCommit：登记布隆，并清理 user:info 空值缓存
```

- 任何数据库写入失败都抛出运行时业务异常，整个本地事务回滚；原异常必须带 `email` 记录日志，不再静默吞掉。
- 登录查询认证行时直接取 `name/avatar`，不再二次调用资料服务，也不再有 `"未知用户"` 降级。
- `resetPassword` 只更新 `password` 列；资料更新只更新公开字段，两者共享行但写入字段不重叠。

### 4.2 明确不随合并消除的边界

- Redis 验证码在进入数据库写入前已删除，数据库回滚不会恢复它；注册失败后用户需要重新获取验证码。这是既有流程，本次不改。
- 验证码邮件、重置密码邮件仍经 RabbitMQ，不由数据库事务保证。
- 注册后的布隆登记原本在远程 `createUser` 中完成；合并后必须由认证注册事务显式调用，且仍依赖 `BloomService` 的事务提交后登记语义。
- 原放在 `UserInfoService#createUser` 上的缓存失效随方法一起移除；注册改为提交后 best-effort 删除 `user:info:{id}`，避免并发请求留下的空值缓存遮住新账号，清理失败不影响已提交的注册。
- 登录时读取昵称/头像改为同一条本地账号查询；JWT 载荷、Cookie 路径与令牌轮换规则不变。

## 5. 接口兼容

认证七个端点继续由原 `AuthController` 提供，只是宿主进程变化：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/auth/login` | HTTP 200，响应仍为 `token + user(id/name/avatar/roles)` |
| POST | `/api/auth/register/step1` | 发送验证码 |
| POST | `/api/auth/register/step2` | 注册成功 HTTP 201，响应体业务码保持原 `AuthApiStatus.REGISTER_SUCCESS` 的 200 |
| POST | `/api/auth/reset/step1` | 发送重置邮件 |
| POST | `/api/auth/reset/step2` | 重置密码 |
| POST | `/api/auth/logout` | 清在线键、清 refresh Cookie |
| GET | `/api/auth/refresh` | 刷新访问令牌，满足阈值才轮换 refresh |

资料/关系/互动接口保持原路径。唯一删除的是原先仅供 auth 内部 Feign 使用的 `POST /api/user/info`；它不属于对外资料契约，前端不调用。

## 6. 配置与部署

### 6.1 配置

宿主 `application.yml` 显式声明：

```yaml
weave:
  jwt:
    secret: ${JWT_SECRET}
  internal:
    secret: ${INTERNAL_SECRET}
```

- 两个变量已由 [docker-compose.yml](../deploy/docker-compose.yml) 的 `java-env` 注入，不再依赖未入库的 `application-dev.yml` 中硬编码密钥。
- 不新增或提交任何默认密钥；部署时沿用现有网关同一组值。JWT 密钥若换值，旧令牌会失效；开发阶段允许重新登录，但实施时仍不主动轮换。
- 宿主启用的虚拟线程、配置属性名与认证功能一起接受回归；原有 `mybatis-plus` 驼峰配置继续有效。

### 6.2 编排

- [docker-compose.yml](../deploy/docker-compose.yml)：删除 `auth-service` 块及日志示例，扩为合并服务的堆上限 `-Xmx512m`。
- [.env.example](../deploy/.env.example)：删除 `AUTH_DB_NAME`，保留 `USER_DB_NAME=weave-user`。
- [application-route.yml](../gateway/src/main/resources/application-route.yml)：只保留 user 路由并同时匹配 `/api/auth/**,/api/user/**,/api/users/**`；[application-whitelist.yml](../gateway/src/main/resources/application-whitelist.yml) 不改路径。
- [services/pom.xml](../services/pom.xml)：移除 `auth-service` 模块；删除旧模块目录。
- 更新根 README、部署说明和仍指导单独启动 auth 的文档；旧评估文档顶部标注已被本文替代，保留历史理由但不作为实施方案。

## 7. 开发环境重置

不需要数据迁移或兼容双写。实施后的本地开发步骤：

1. 停旧 `auth-service`、`user-service`，旧 Nacos 实例随进程退出；确认没有旧 auth 实例继续写 `weave-auth`。
2. 在**一次性开发库**执行 [account-single-table.sql](sql/account-single-table.sql)（或删库后按该脚本重建账号/RBAC 表）。旧 `weave-auth` 库退役。
3. 清空开发 Redis 中 `user:*` 资料缓存、验证码与 `bloom:user*`；旧账号令牌/缓存均不可沿用。
4. `SPRING_PROFILES_ACTIVE`、`JWT_SECRET`、`INTERNAL_SECRET` 与数据源按部署说明提供，启动 `user-service`，确认 Nacos 只注册一个 `user-service` 实例且无 `auth-service`。
5. 回滚按开发版本切换代码并重建对应空库即可；没有生产数据恢复承诺，因为本变更前提即无可保留存量数据。

## 8. 验证与验收

### 8.1 本次已验证

验证使用临时目录里的 JDK 22.0.2 + Maven 3.9.9（工具不进入仓库）。结果：

- `mvn -B -ntp -pl services/user-service -am -DskipTests compile`：成功，合并后的 54 个主 Java 文件通过编译。
- `mvn -B -ntp -pl services/user-service -am -DskipTests package`：成功，生成 `user-service-0.0.1-SNAPSHOT.jar`；jar 内含按既有分层包归档的认证类（`controller/AuthController`、`service/AuthService`、`mapper/AuthMapper` 等）与 `mapper/AuthMapper.xml`，不含 `com/weave/user/auth/**` 或顶层 `com/weave/auth/**`。
- `mvn -B -ntp -DskipTests compile`：全 reactor 23 个模块编译成功，说明删除共享 `AuthUserDto` 未影响其他服务。
- `mvn -B -ntp -pl services/user-service -am '-Dtest=AuthServiceTest,AvatarUploadServiceImplTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`：**28/28 通过**。其中 `AuthServiceTest` 20 个：登录直接使用认证查询返回的 name/avatar；注册验证单表写入顺序、默认昵称、默认角色、布隆登记、提交后清缓存，以及默认昵称或角色写入失败时返回 `REGISTER_FAILED` 且不登记布隆/不继续清缓存。
- `mvn -B -ntp -pl gateway -am test`：网关 **14/14** 测试通过。
- YAML 与 mapper XML 可正常解析；路由表仅有 `user-service -> lb://user-service` 匹配 `/api/auth/**,/api/user/**,/api/users/**`，compose 中已无 `auth-service`；`/api/user/info` POST、旧 auth Feign/fallback、`user_info` 映射和顶层 `com.weave.auth` 源码引用均无残留（历史设计文档与破坏性 SQL 的“删除旧表”说明除外）。
- 静态核对：`users.email` 唯一；`UserInfo` 映射 `users` 且没有 `password` 字段，详情/摘要 SQL 只查公开列；`users` 同时含认证列与全部资料列。

### 8.2 需要可用 MySQL/Redis 环境的功能回归

当前环境没有可用的 MySQL、Redis、RabbitMQ、Nacos，因此尚未启动 Spring 应用、执行 DDL 或发真实 HTTP 请求。以下为提交后必须由具备依赖的开发环境执行的验收项。

| 用例 | 期望 |
| --- | --- |
| 正常注册 | `users` 只新增一行，BCrypt 密码、默认昵称、默认角色均存在；`user_info` 不存在 |
| 注册在账号插入后失败 | 制造角色或昵称更新失败；整个事务回滚，`users` 无该邮箱；验证码已消费，重新取码后可成功 |
| 并发重复邮箱 | 数据库唯一键兜底，只有一行账号；不存在孤儿档案或重复角色 |
| 登录 | 返回昵称/头像与统一账号行一致；角色和权限来自 RBAC；不调用 Feign |
| 刷新、登出、找回密码 | 既有行为保持，重置密码不覆盖姓名、头像等资料 |
| 资料更新/头像确认 | 只改公开资料列，`password` 不变；登录可见新昵称头像；资料 DTO 不含密码 |
| 关系、互动、布隆 | 用户查询/关注/点赞等使用同一 `users.id`；新用户提交后可查到且布隆不误杀 |
| 网关兼容 | 七个 auth 路径均可到合并服务；登录注册白名单仍免鉴权；受保护接口仍验签 |

## 9. 实施顺序与完成标准

1. 落盘开发文档、统一表 DDL。
2. 移动认证源码/测试/XML 到 `user-service`，改包名与命名空间，合并依赖。
3. 统一账号实体映射，删除 `user_info` 映射和建档接口。
4. 注册改单表本地事务，登录直接读账号行，清理 auth Feign 与重复异常类。
5. 修改配置、网关、编排、README 和文档。
6. 运行可行的构建/单测并复核 diff、残留引用与未验证事项。

完成标准：旧 `auth-service` 模块与部署项不再存在；认证和资料在同一服务同一数据源内工作；注册只有账号主表写入且与其他数据库步骤同一事务；外部 auth/user 接口契约保持；所有未执行的外部依赖验证在交付说明里明确列出。
