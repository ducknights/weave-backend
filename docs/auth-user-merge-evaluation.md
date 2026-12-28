# auth-service 与 user-service 合并 · 难度 / 可行性 / 推荐度评估

> **实施状态（2026-12-28）**：评估已采纳，主体实施完成，编译及可离线执行的单元测试通过。最终方案改为**单服务 + 单库 + 单账号表**，不保留存量数据；本文的“保留两表、数据迁移、双库对账、旧 token 兼容”等生产式步骤是当时针对旧前提的历史讨论，不再作为实施方案。以 [auth-user-merge-plan.md](auth-user-merge-plan.md) 与 [account-single-table.sql](sql/account-single-table.sql) 为准。

> 评估对象：`services/auth-service`（认证：登录/注册/令牌/找回密码）与 `services/user-service`（用户资料/关系/互动）
> 评估方式：静态代码走查 + pom/配置依赖对比 + 网关路由与白名单核对 + **本地 MySQL 实际库结构、索引与跨库一致性实测**；未做运行时启动验证
> 前置认识：**`draft-service` → `post-service` 那次合并只做到了「两个包塞进一个进程」，没有做成「一个模块」，已判定为不完善的形态并计划返工。因此本评估把"完整合并"作为基准形态，不再推荐复用那次的半合并写法。**
> 一句话结论：**该合，而且这次要做成完整合并（单 Maven 模块 + 单根包 + 单库）。合并的全部正确性收益来自"合库"——把注册链路的跨库两段写变回一次本地事务；而"合包"的收益是让 `scanBasePackages` / `@MapperScan` 这类补偿性 hack 从根上不需要。只把两个 jar 塞进一个进程、保留两个库和两个根包，等于把网络调用换成本地双写，收益接近零。**

---

## 0. 结论速览

| 问题 | 结论 |
| --- | --- |
| 难度 | **低–中**。两个服务合计 70 个 Java 文件 / ~3.6k 行；**依赖是单向的**，auth → user 仅 2 个 Feign 方法，user 完全不反向依赖 auth；两库表名无冲突、字符集/排序规则完全一致、**全库没有任何外键** |
| 可行性 | **高**。前端契约 `/api/auth/**`、`/api/user/**` 本来就是两条路由，合并后前端零改动；实测 100 个用户两库 ID/邮箱 100% 对齐、零孤儿行，迁库几乎零风险 |
| 推荐度 | **8 / 10 —— 推荐做「完整合并」**（方案 B：单模块 + 单根包 + 单库）。**不要重复 draft→post 的半合并**（方案 A：两个根包 + `scanBasePackages`），那是负收益 |
| 工作量 | **4–6 人天**（含回归与约 20% 缓冲）：迁库 0.5 + 包折叠与代码合并 2–2.5 + 配置/部署/文档 0.5 + 回归 1–1.5 |
| 最大前置 | 无阻塞项。不像 draft→post 合并那样有"库都跑不通"的 P0 前置；本合并可以直接开工 |
| 最大决策风险 | **假原子性陷阱**：`@Transactional` 只能管一个数据源。合了进程但不合库，注册依然是两段写，只是把 Feign 调用换成了第二个 `DataSource` 的本地调用——问题一个没少，可观测性反而更差 |
| 最大实施坑 | 若保留两个根包（半合并），必须用 `scanBasePackages` + `@MapperScan` 补偿，且 **Mapper 有静默不注册的风险**（全仓库没有任何 `@MapperScan`，Mapper 靠 MyBatis 默认扫描器，根包 = 启动类所在包）。**完整合并到单根包 `com.weave.user` 时这两个坑自动消失** —— 这正是"合包"的实证价值 |
| 排序建议 | 先合并库（建表 + 迁数据 + 双跑校验），再合并代码；**不要反过来**，否则会出现"代码已合并、注册却还在跨库写"的中间态 |

---

## 1. 现状盘点

### 1.1 职责边界（比"认证/用户"这个名字更偏科）

| 维度 | auth-service | user-service |
| --- | --- | --- |
| 一句话职责 | **身份（Identity）**：凭证校验、JWT 签发/轮换、验证码注册、找回密码、登出 | **档案（Profile）**：昵称/头像/签名、关注/拉黑/禁言、点赞收藏浏览、头像直传确认 |
| 存储 | MySQL `weave-auth`（users / roles / permissions / user_roles / role_permissions） | MySQL `weave-user`（user_info / user_relations / user_actions / user_activity / user_club）+ Redis + MinIO |
| 对外端点 | **7 个**（login、register/step1-2、reset/step1-2、logout、refresh） | **约 22 个**（user_info 8 + relation 11 + action 3） |
| 端口 | 4000 | 4100 |
| 主代码 | 21 个 Java 文件 / ~1.1k 行 | 49 个 Java 文件 / ~2.5k 行 |
| 测试 | 1 个类 / 307 行（纯 Mockito，`@ExtendWith(MockitoExtension.class)`） | 8 个类（4 个 `@SpringBootTest`，4 个纯 JUnit/Mockito） |
| 特有依赖 | `spring-security-crypto`（BCrypt）、无 Spring Security 全套 | `security-spring-boot-starter`（`SecurityUtils`）、`minio-spring-boot-starter`、`thumbnailator`、AOP |

两边体量是 **1 : 2.3**，user-service 明显更大，**由 user-service 吞并 auth-service** 是自然方向。

值得注意的一点：auth-service 的 `user_roles` 表带 `club_id` 列、并有 `uniq_user_role_section(user_id, role_id, club_id)` 唯一键——**社团域的概念已经渗进认证库**了（索引实测见 1.3）。而全仓库检索确认 **club-service 并没有读写这两张表**（`user_roles`/`roles` 只出现在 [AuthMapper.java](../services/auth-service/src/main/java/com/weave/auth/mapper/AuthMapper.java)）。这是一处已经存在、但和本次合并无关的设计异味。

### 1.2 耦合面：单向、只有 2 个 Feign 方法

全仓库检索 `@FeignClient(name = "user-service")` 命中 4 处：

- `auth-service`、`comment-service`、`message-service`、`post-service` 各自持有一个指向 **user-service** 的客户端；
- **没有任何 Feign 客户端指向 auth-service**。

也就是说：auth-service 是纯叶子调用方，user-service 是纯被调用方。

auth → user 的调用一共两个方法（[UserFeignClient.java](../services/auth-service/src/main/java/com/weave/auth/feign/UserFeignClient.java)）：

| 时机 | 方法 | 失败后果 |
| --- | --- | --- |
| **注册** | `createUser(AuthUserDto)` → `POST /api/user/info` | 抛 `REGISTER_FAILED`，**但 auth 侧本地事务此时会回滚，user 侧可能已提交** |
| **登录** | `getUserBriefById(Long)` → `GET /api/user/{id}/info` | 熔断降级返回 `new UserDto(id, "未知用户", null, null)`（[UserFeignClientFallbackFactory.java:27-30](../services/auth-service/src/main/java/com/weave/auth/feign/fallback/UserFeignClientFallbackFactory.java#L27-L30)）—— **登录会成功，但昵称显示"未知用户"** |

仅这两个方法的耦合面，意味着合并**不需要动任何业务语义**，只需要把两次远程调用换成一次本地调用/本地查询。

### 1.3 库表实况（实测，非推测）

```
weave-auth  1.1k 行数据     weave-user  1.5k 行数据
├─ users            100 行   ├─ user_info       100 行
├─ roles              8 行   ├─ user_actions   1454 行
├─ permissions       19 行   ├─ user_relations    0 行
├─ user_roles       101 行   ├─ user_activity     0 行
└─ role_permissions  32 行   └─ user_club         0 行
```

关键事实：

1. **两库表名零冲突**——合并到同一个 schema 不需要重命名任何表。
2. **字符集/排序规则完全一致**（全部 `InnoDB` + `utf8mb4_0900_ai_ci`），直接 `CREATE TABLE ... LIKE` + 导数据不会踩排序规则坑。
3. **全库没有任何外键约束**（实测 `table_constraints` 只有 PRIMARY KEY / UNIQUE），迁库不受约束顺序影响。
4. `users.email` 与 `user_info.email` **各自都有独立唯一索引**（`users_pk` / `user_info_pk`）——同一个邮箱的唯一性被强制了两遍，而且是**跨两个库强制的**。
5. `users.password` 实测 **100/100 条均为 BCrypt `$2a$` 格式、长度恰好 60 字符**，与 `varchar(60)` 完全吻合 → 迁库时密码是不透明字符串，**不需要任何 rehash 或重新加密**。

### 1.4 跨库一致性实测：目前是"假的干净"

实测三条口径（`weave-auth` ↔ `weave-user`）：

| 校验 | 结果 |
| --- | --- |
| `users` 行数 / `user_info` 行数 | 100 / 100 |
| `users.id = user_info.id` 命中的行数 | **100（全命中）** |
| 再叠加 `users.email = user_info.email` | **100（全命中）** |
| `user_info` 中在 `users` 里找不到的行（孤儿） | **0** |
| `users` 中在 `user_info` 里找不到的行（孤儿） | **0** |
| ID 分布 | 1–100 连续无空洞 |

> 数据当前是干净的，**但这恰恰是评估里最容易下错结论的地方**：这份干净是"手工建号 + 从没出过故障"的产物，不是系统保证的。下面 2.1 说明为什么。

---

## 2. 合并的真正收益

### 2.1 P0：注册从「跨库两段写」变回「本地事务」

现状注册链路（[AuthService.java:179-211](../services/auth-service/src/main/java/com/weave/auth/service/AuthService.java#L179-L211)）：

```
verifyCode()                                    ← AuthService 类级 @Transactional
  ├─ 校验 Redis 验证码
  ├─ redisUtil.delete(captcha)                  ← 先删验证码（Redis 不参与回滚）
  └─ register()                                 ← private 方法，同一事务内
       ├─ authMapper.insert(users)              ← 库 1：weave-auth
       ├─ authMapper.insertUserRole(id)         ← 库 1
       └─ userFeignClient.createUser(...)       ← 库 2：weave-user（跨网络，不在事务内）
            └─ userInfoMapper.insert(user_info) ← 用 auth 分配的 id 显式写入（id 拷贝）
```

这里有三层问题，按严重度排列：

**(1) 事务边界断裂 —— 两条写入各自提交，无补偿、无 saga、无对账。**

`register()` 里的 `catch (Exception e)` 会把所有异常压成 `REGISTER_FAILED`，**且不打日志**（[AuthService.java:208-210](../services/auth-service/src/main/java/com/weave/auth/service/AuthService.java#L208-L210)），现场信息直接丢失。

**(2) 存在一个真实的"注册永久失败"窗口。**

考虑最常见的一种分布式故障——**Feign 超时但服务端实际成功**（或 user-service 已提交、auth 侧 commit 阶段失败/连接断开）：

```
users 行    → 回滚（不存在）
user_info 行 → 已提交（存在），且 email 唯一索引已占用
```

此时用户**重试注册**：

```
insert users            → 成功（本地无残留）
insert user_roles       → 成功
Feign createUser        → user-service 执行 userInfoMapper.insert()
                          → 撞 PRIMARY KEY / user_info_pk(email) 唯一索引
                          → 抛异常 → fallback 抛 REGISTER_FAILED
                          → auth 侧回滚
```

用户此后**每次注册都失败，且错误码永远是 `REGISTER_FAILED`**。这不是理论推演：`createUser` 用的是裸 `insert`（[UserInfoServiceImpl.java:153](../services/user-service/src/main/java/com/weave/user/service/impl/UserInfoServiceImpl.java#L153)），没有 upsert、没有幂等键、没有补偿消费者。

**(3) 主键是"人工同步"的，不是数据库生成的。**

`user_info.id` 直接复用 `users.id`（`AuthUserDto(id, email)`），靠"auth 先插、再把自增值传给 user"来维持一致。这条不变量**没有任何机制守护**——只要有一次 ID 传递错位，全站 `user_info` 主键就会与 `users` 错位，而 `user_info` 正是 comment / message / post 三个服务取用户档案时实际读的那张表。

**合并 + 单库后**：以上三条**同时消失**，`register()` 退化为一个普通的两行 `INSERT`，一个本地事务搞定；主键交给 MySQL 自增，不再有 id 拷贝；`user_info` 的插入失败会连带 `users` 一起回滚，用户重试即可成功。

> 这一条的价值远超"少起一个进程"。它是本次合并在**正确性**层面唯一的、也是最强的理由。

### 2.2 P1：登录少一次网络往返，并去掉"未知用户"降级

现状每次登录：查本地 `users` → 校验 BCrypt → 签两个 JWT → **再走一次 Feign 取昵称头像**（[AuthService.java:73-74](../services/auth-service/src/main/java/com/weave/auth/service/AuthService.java#L73-L74)）。

- 多一跳 `lb://user-service`，登录 RT 多一次 RPC + 序列化；
- user-service 抖动时登录**仍然成功**，但返回 `"未知用户"` / `avatar=null`，前端拿到一个半残的登录态；
- 这是"认证服务依赖档案服务"的典型倒挂——认证本应是最独立的能力。

合并后：`SELECT id,name,avatar FROM user_info WHERE id=?`（或复用已有的 `@RedisCacheable` 缓存）一次本地查询即可，`"未知用户"` 这条降级分支直接删除。

### 2.3 P1：邮箱唯一性从"两库各一份"收敛为一份

现状 `users.email` 与 `user_info.email` 各有一个唯一索引，且注册时**同一字符串写两遍**。

这正是 2.1(2) 的放大器：`users` 侧重试能过、`user_info` 侧过不去，两边的唯一性判断各说各话。合并后：

- 若采用方案 C（合成一张 `user` 表），邮箱唯一性只剩一处，且 `sendCode` 的"邮箱是否已注册"检查（[AuthService.java:155](../services/auth-service/src/main/java/com/weave/auth/service/AuthService.java#L155)）与真实唯一约束终于指向同一张表；
- 即便只做方案 B（保留两张表、同库），也可以用同库事务保证两条写入同生共死。

### 2.4 P2：状态码枚举已经漂移——这是"边界本来就是人为画的"最硬的证据

`AuthApiStatus`（19 项）与 `UserApiStatus`（97 项）**有 6 个语义完全相同的枚举项，且其中 4 个的 HTTP 码/文案已经不一致**：

| 枚举项 | `AuthApiStatus`（auth 实际在用） | `UserApiStatus`（user-service 里**全是死代码**） | 是否冲突 |
| --- | --- | --- | --- |
| `LOGIN_SUCCESS` | `200 登录成功` | `200 登录成功` | 一致 |
| `SYSTEM_ERROR` | `500 系统错误` | `500 系统错误` | 一致 |
| `LOGIN_FAILED` | `401 用户名或密码错误` | `500 登录失败` | **HTTP 码 + 文案都不同** |
| `REGISTER_SUCCESS` | `200 注册成功` | `201 注册成功` | **HTTP 码不同** |
| `REGISTER_FAILED` | `409 注册失败` | `500 注册失败` | **HTTP 码不同** |
| `LOGOUT_SUCCESS` | `200 登出成功` | `200 退出登录成功` | 文案不同 |

且实测：`UserApiStatus` 里这 5 个认证语义的码（`LOGIN_FAILED`/`REGISTER_FAILED`/`REGISTER_SUCCESS`/`LOGIN_SUCCESS`/`LOGOUT_SUCCESS`）**在 user-service 里一次都没被引用**，全仓库只有 `SYSTEM_ERROR` 被用了 2 次。

这说明两件事：

1. **user-service 的 `UserApiStatus` 里塞进了一份"抄过来的认证状态码"，然后慢慢烂掉了**——文档说的一样、码值却各说各话。同一个词由两处定义，迟早会漂移，这个漂移**已经发生**。
2. 合并时**不能无脑合并两个枚举**：必须保留 auth 侧语义正确的 `401` / `409`，把 user 侧那 5 个死码直接删掉。这是一次低成本、高价值的清理（风险为零——它们不被任何代码引用）。

> 合并后建议：一个 `AccountApiStatus implements ApiStatus`，认证段沿用 auth 的码值，档案/关系/互动段沿用 user 的，删掉重复项。

### 2.5 P2：代码与常量的重复收敛（附带的清理收益）

| 重复项 | auth-service | user-service | 合并后 |
| --- | --- | --- | --- |
| 业务异常 | `com.weave.auth.exception.BusinessException(AuthApiStatus)` | `com.weave.user.exception.BusinessException(UserApiStatus)` | **可合并为一个**：`AbstractBusinessException` 的构造参数类型是 `ApiStatus` 接口（[AbstractBusinessException.java:14](../infrastructure/exception-spring-boot-starter/src/main/java/com/weave/exception/AbstractBusinessException.java#L14)），把入参从具体枚举放宽到 `ApiStatus` 就能一份异常类服务两个枚举 |
| 状态码枚举 | `AuthApiStatus`（19） | `UserApiStatus`（97，含 5 个死码） | 收敛为 `AccountApiStatus`，见 2.4 |
| 缓存 TTL | `CaCheTTL`（**类名拼错**，包名 `constans` 也拼错） | `CacheSpec` | 收敛为一处 |
| Spring 上下文 | 独立启动类 `AuthMainApplication` | `UserMainApplication` | 只留一个 |
| 基础设施 starter | 5 个 | 6 个（多 security/minio/aop） | 取并集 |

顺带能修掉 `CaCheTTL` 的拼写（`constans` → `constants`、`CaCheTTL` → `CacheTtl`）。

---

## 3. 代价与风险

### 3.1 最大陷阱：不合并库 = 假原子性

这是本次评估**最需要强调的一条**。

`@Transactional` 绑定的是一个 `DataSource`。如果合了进程但保留两个库：

```java
@Transactional  // ← 只对 primary datasource 生效
void register() {
    localUsersMapper.insert(users);      // 库 1，参与事务
    userInfoMapper.insert(user_info);    // 库 2（第二个 DataSource），不参与事务
}
```

结果：**跨库写入依然不是原子的，只是从"网络调用"降级为"本地第二数据源调用"**。相比现状，你还额外损失了：

- 现状下 Feign 失败会被熔断器统计、能在 SkyWalking/Zipkin 上看到独立 span（本项目已接 tracing）；
- 合并后第二数据源失败只是一条普通异常，链路追踪里看不出跨库边界；
- 还要额外维护多数据源配置、`@DS` 注解或 `AbstractRoutingDataSource`、两套 `DataSource` 池——**复杂度上升，正确性没变好**。

**结论：要么合并库，要么别合并模块。中间态不值得做。**

若因为"两库数据量差异大/想分阶段"而必须保留双库，那正确的做法不是合并模块，而是给注册链路补一个**本地消息表 / 可靠事件**：auth 只写 `users` + 发 `user.create` 消息，user-service 消费建档案并保证幂等。这才是保留双库时的正解——但那是另一套工作量（约 2–3 人天），而且复杂度比合并库更高。

### 3.2 安全边界与故障域合并

| 维度 | 现状 | 合并后 | 评价 |
| --- | --- | --- | --- |
| 攻击面 | 认证进程只暴露 7 个端点；档案进程暴露 22 个端点 + MinIO 直传 | 一个进程暴露 29 个端点，包含密码校验与 JWT 签发 | **真实的负面变化** |
| 公开端点 | `/api/auth/**` 大部分在白名单；`GET /api/user/**` **整体在白名单**（[application-whitelist.yml:10](../gateway/src/main/resources/application-whitelist.yml#L10)） | 公开的档案读接口与密码/令牌逻辑同进程 | 网关白名单不变，但进程内 blast radius 变大 |
| 凭证隔离 | 数据库账号可分别授权：auth 库只给 auth 用 | 一个账号拿到 `password` 列 | **需要收敛 DB 账号权限**（本项目 dev 环境统一 root，本条只影响生产形态） |
| 故障域 | 档案服务 OOM 不影响登录 → 但注册受影响（因 Feign 调用） | 一起挂 | 现状本就不是真隔离（2.1 已证），所以**合并并未显著恶化**，只是把"部分不可用"变成"全部不可用" |

对毕业设计场景，这一条是可接受的；若写进论文，建议明确写"本系统按业务域而非安全域拆分，认证与账号档案同属账号域"——这是业界（用户中心 / account-service）的常见做法，站得住。

### 3.3 独立伸缩与发布

- 现状可按流量特征分别伸缩：登录是 **CPU 密集**（BCrypt 故意慢，`strength` 默认 10，单次约 50–100ms CPU），档案读是 **IO/缓存密集**（大量命中 Redis）。
- 合并后只能整服务伸缩。本项目是单机毕设演示，**可忽略**；但 `docker-compose` 里两个服务各给了 `-Xmx384m`，合并后要按 1 + 1 重算堆（见 5.3）。

### 3.4 技术性坑（都在可控范围）

1. **⚠️ 组件扫描范围 —— 半合并的必然代价，完整合并后自动消失。**

   两个服务的启动类各自位于自己的根包（`com.weave.auth` / `com.weave.user`），`@SpringBootApplication` 的默认扫描根就是该包。

   - **走半合并（方案 A，两包并存）**：搬完包后 `com.weave.auth` 下的 Controller / Service **一个都不会被注册**——启动不报错，但 `/api/auth/**` 全部 404，或者依赖注入时才发现 `AuthService` 不存在。更隐蔽的是 Mapper：**全仓库没有任何 `@MapperScan`**，Mapper 靠 MyBatis 的默认自动扫描器，而该扫描器的根包同样取自启动类所在包，所以 `AuthMapper` 会**静默失效**。这时只能靠补偿性注解硬撑：
     ```java
     @SpringBootApplication(scanBasePackages = {"com.weave.user", "com.weave.auth"})
     @MapperScan({"com.weave.user.mapper", "com.weave.auth.mapper"})
     ```
     ——这与 `post-service` 现在 `scanBasePackages = {"com.weave.post", "com.weave.draft"}` 是同一个补丁，也正是你判定"不完善"的那个形态。

     > ⚠️ 顺带一个对你 draft+post 返工有用的发现：`post-service` **只写了 `scanBasePackages`，没有写 `@MapperScan`**。而 MyBatis-Plus 的默认 Mapper 扫描器取的是 `AutoConfigurationPackages`（由 `@AutoConfigurationPackage` 注册，**根包始终是启动类所在包 `com.weave.post`**），并不跟随 `scanBasePackages`。也就是说 `com.weave.draft.mapper` 下的三个 Mapper **未必真的被注册**。这条建议你在返工前先实测一次——要么它确实有问题，要么我对该版本行为的判断需要修正，两种情况都值得先弄清楚（见附录 B.7）。

   - **走完整合并（方案 B，单根包）**：把 auth 的类折叠进 `com.weave.user.auth.*`，**所有类都在 `com.weave.user` 之下，默认扫描自然覆盖，`scanBasePackages` 和 `@MapperScan` 一个都不需要写**。启动类保持原样即可。

   > 这是"合包"相对于"合进程"的唯一硬收益：**不需要任何补偿性注解**。功能上两者等价，但后者把"以后每次加类都要想想扫描到了吗"这个隐性负担彻底消除了。

2. **`AuthMapper.xml` 的 namespace 必须跟着改**：user-service 没有覆盖 `mapper-locations`（默认 `classpath*:/mapper/**/*.xml`，位置不用动），但 XML 头部的 `namespace="com.weave.auth.mapper.AuthMapper"` 必须改成新的 mapper 全限定名，**漏改会在启动时报 `Invalid bound statement (not found)`**。

3. **同名类冲突（完整合并时必须处理）**：
   - `CustomUserDetails` 在 auth 里是普通 DTO（[auth/model/dto/CustomUserDetails.java](../services/auth-service/src/main/java/com/weave/auth/model/dto/CustomUserDetails.java)），在 `security-spring-boot-starter` 里是另一个同名类（`com.weave.security.model.CustomUserDetails`）。折叠到 `com.weave.user.auth.model.dto` 后不冲突，但阅读时极易混淆，**建议改名为 `LoginUserDetails`**。
   - `BusinessException` / `UserApiStatus` 的合并见 2.4、2.5。
   - 其余类名（`UserFeignClient*`、`CacheSpec`、`CacheKey`）要么只属于一方，要么在共享模块里，无冲突。

4. **`@EnableAsync` 是死注解**：auth 启动类标了 `@EnableAsync`，但全仓库检索**没有任何 `@Async`**。合并时直接丢掉，不用迁到 `UserMainApplication`。

5. **引入 Spring Security 到认证服务**：合并后 auth 端点会跑在 `MicroserviceSecurityConfig` 下。已核对：该配置是 `anyRequest().permitAll()` + `HeaderFilter` 只做"有签名 header 就填充 SecurityContext"（[MicroserviceSecurityConfig.java:41-43](../infrastructure/security-spring-boot-starter/src/main/java/com/weave/security/auto/MicroserviceSecurityConfig.java#L41-L43)），**无签名请求不会被拒绝**。所以登录/注册白名单端点不会 401。风险低，但**必须实测一遍登录**。

6. **`HeaderFilter` 会打日志**：`log.info("获取到用户信息 {}", userDetails)`（[HeaderFilter.java:53](../infrastructure/security-spring-boot-starter/src/main/java/com/weave/security/filter/HeaderFilter.java#L53)）会在每次带 token 的请求上打一行。登录接口本身不带 X-User-Id，无影响。

7. **测试面**：auth 的 307 行 Mockito 测试改动量小（改 import + 删 Feign mock + 改 mock 为本地 mapper）；user-service 的 4 个 `@SpringBootTest` 需要真实 Redis/MySQL/MinIO，合并后在同一个 Maven 模块跑，**CI 时间会叠加但不阻断**。

8. **`user_roles.club_id` 语义**：合并到 `weave-user` 库后，auth 的 5 张 RBAC 表会与 `user_club` 表同库。**不要顺手把它们合并**——`club_id` 的归属是社团域问题，和本合并无关。

---

## 4. 三个方案对比

> 你已明确 `draft-service` → `post-service` 的合并不完善、后续会真正合成一个模块。**方案 A 就是那个形态**，这里保留它是为了说清"为什么它不够"，而不是作为选项。

### 方案 A：半合并 —— 一个进程、两个根包、两个库

| 项 | 内容 |
| --- | --- |
| 做法 | 一个 Maven 模块，但 `com.weave.auth.*` 与 `com.weave.user.*` **两个根包并存**；靠 `scanBasePackages` + `@MapperScan` 补偿扫描；两个 `DataSource`（或 `@DS("auth")`）；Feign 调用改成本地 mapper |
| 工作量 | 2–2.5 人天 |
| 正确性 | **无改善**——注册仍跨库、仍非原子、仍需 id 拷贝 |
| 包结构 | 两个根包并存，语义上仍是"两个服务共用一个进程"；每新增一个类都要想"扫描到了吗" |
| 评价 | ❌ **负收益**（= draft→post 现状）。只省了一个进程和 128MB 堆，换来多数据源复杂度 + 安全边界合并 + 可观测性变差 + 两个补偿性注解 |

### 方案 B：完整合并 —— 单模块 + 单根包 + 单库（**推荐**）

| 项 | 内容 |
| --- | --- |
| 做法 | 合并到 `services/user-service`；auth 的类**折叠进 `com.weave.user.*` 子包**（不再有 `com.weave.auth` 根包）；`weave-auth` 的 5 张表整体迁入 `weave-user` 一个 schema；auth 侧 Feign 客户端与 fallback 删除，`register()` 变本地两行 insert，`login()` 变本地查询 |
| 工作量 | **4–6 人天** |
| 正确性 | 注册原子、主键自增、登录无跨服务依赖、邮箱唯一性收敛 |
| 包结构 | **单根包，`scanBasePackages` / `@MapperScan` 一个都不用写**；子包即领域（见 5.2） |
| 前端 | **零改动**（`/api/auth/**`、`/api/user/**` 路径与响应体都不变） |
| 评价 | ✅ 推荐。收益一半在正确性（合库），一半在可维护性（合包） |

### 方案 C：方案 B + 把 `users` 与 `user_info` 合成一张 `user` 表

| 项 | 内容 |
| --- | --- |
| 做法 | 单表 `user(id, email, password, name, avatar, gender, birthday, address, motto, create_time, update_time)`；删掉 `user_info` 与重复的 email |
| 工作量 | B 的基础上 **+1–1.5 人天** |
| 收益 | 邮箱唯一性彻底一处；`users`/`user_info` 的 id 对齐不变量消失（连自增同步都不需要）；少一次 join |
| 风险 | 要改 `UserInfoMapper` 的两条 `@Select`、`UserInfo` 实体（加 password 字段，**小心别让 password 出现在任何 VO/缓存里**）、`selectUserInfoById` 的子查询别名；`@RedisCacheable` 的 DTO 映射要复核 |
| 评价 | 🟡 **可选进阶**。设计上更干净，但 `password` 进档案表后，"档案 DTO 泄露密码"的风险需要靠字段白名单防住。若你对 draft→post 的返工也包含"表合并"，那这里一并做掉更一致 |

### 对比总表

| 维度 | 现状 | A（半合并） | B（完整合并） | C（B + 单表） |
| --- | --- | --- | --- | --- |
| 注册原子性 | ❌ 跨库两段写 | ❌ 仍跨库 | ✅ 本地事务 | ✅ 本地事务 |
| 登录跨服务依赖 | ❌ 1 次 Feign | ✅ 无 | ✅ 无 | ✅ 无 |
| 邮箱唯一性来源 | ❌ 两库各一份 | ❌ 两库各一份 | 🟡 同库两份 | ✅ 单表一份 |
| 主键 id 拷贝 | ❌ 手工同步 | ❌ 保留 | ✅ 可去掉 | ✅ 概念消失 |
| 根包数量 | 2（两个服务） | ❌ 2（一个进程） | ✅ **1** | ✅ 1 |
| 补偿性注解 | 不需要 | ❌ `scanBasePackages` + `@MapperScan` | ✅ 不需要 | ✅ 不需要 |
| 数据库数 | 2 | 2 | **1** | 1 |
| 多数据源复杂度 | 无 | ❌ 新增 | ✅ 无 | ✅ 无 |
| 工作量 | — | 2–2.5 人天 | 4–6 人天 | 5–7.5 人天 |
| 推荐 | — | ❌（= draft→post 现状） | ✅ **推荐** | 🟡 可选 |

---

## 5. 方案 B 的实施步骤

### 5.0 前置校验（0.5h）

```bash
# 确认两库当前无漂移（本次实测已通过，实施当天再跑一次）
# 期望：id_matched = email_also_matched = auth_users = 100，两个 orphan = 0
```

若实施当天出现孤儿行，**先补数据再合并**——带着漂移迁库会把问题固化。

### 5.1 迁库（0.5 天）

```sql
-- 库名带连字符，必须加反引号
-- 1) 在 weave-user 里按原结构建 auth 的 5 张表（保持表名、索引、唯一键完全不变）
CREATE TABLE `weave-user`.users            LIKE `weave-auth`.users;
CREATE TABLE `weave-user`.roles            LIKE `weave-auth`.roles;
CREATE TABLE `weave-user`.permissions      LIKE `weave-auth`.permissions;
CREATE TABLE `weave-user`.user_roles       LIKE `weave-auth`.user_roles;
CREATE TABLE `weave-user`.role_permissions LIKE `weave-auth`.role_permissions;

-- 2) 灌数据（顺序无关，无外键）
INSERT INTO `weave-user`.users            SELECT * FROM `weave-auth`.users;
INSERT INTO `weave-user`.roles            SELECT * FROM `weave-auth`.roles;
INSERT INTO `weave-user`.permissions      SELECT * FROM `weave-auth`.permissions;
INSERT INTO `weave-user`.user_roles       SELECT * FROM `weave-auth`.user_roles;
INSERT INTO `weave-user`.role_permissions SELECT * FROM `weave-auth`.role_permissions;
```

> ⚠️ **别写成 `weave_user`**：库名是 `weave-user`（连字符），漏反引号会去找一个不存在的 `weave_user` 库。
> 若希望合并库叫 `weave-account`（语义更准，表示"账号域"），则 `.env` 的 `USER_DB_NAME`、`docker-compose` 的 `DB_URL`、两份 `application-dev.yml` 共 4 处要同步改，成本很低——**二选一，别混用**。

**验收**：两库对应表 `COUNT(*)` 一致、`MD5(GROUP_CONCAT(...))` 或在应用层抽样比对一致。**此阶段不删旧库**，保留到整体回归通过。

> 按仓库既有约定，把上述脚本落成 `docs/sql/account-single-db.sql`（对齐 `docs/sql/content-single-db.sql` 的做法），并在 README 的建库章节引用。

### 5.2 代码合并（2–2.5 天）

**目标包结构**（单根包 = 不需要任何扫描补偿注解）：

```
services/user-service/src/main/java/com/weave/user/
├── UserMainApplication.java          # 保持原样！单根包，默认扫描自动覆盖全部
├── auth/                             # ← 原 com.weave.auth.* 整体折叠进来
│   ├── controller/AuthController.java
│   ├── service/AuthService.java
│   ├── mapper/AuthMapper.java        # @Mapper 保留，自动扫描即可
│   └── model/{dto,enums,constants}/…
├── controller/  service/  mapper/  model/  …   # user 侧现有结构暂不动
└── common/                           # 新增：合并后的共享物
    ├── exception/AccountBusinessException.java
    └── model/enums/AccountApiStatus.java
```

> 为什么不把 user 侧也重排成 `profile/ relation/ action/`？——**那是另一次纯机械重构，不要和语义合并混在同一个提交里**。合并的正确性风险已经够多了（合库、断 Feign、改事务、迁密钥），再叠一层全量包移动会让回归时"到底哪一步引入的"无从定位。想要对称分包，合并验收通过后单独做一次（约 0.5–1 天，IDE 全局 rename + 一轮回归）。

按"先编译通过、再行为正确"的顺序：

1. **包折叠**：把 `com.weave.auth.*` 整体移动到 `com.weave.user.auth.*`（IDE Refactor → Move，import 自动跟随）。
   - 搬入 `resources/mapper/AuthMapper.xml`；`banner.txt` / `application*.yml` 不搬。
   - ⚠️ **XML 头部的 `namespace="com.weave.auth.mapper.AuthMapper"` 必须同步改成 `com.weave.user.auth.mapper.AuthMapper`**，漏改报 `Invalid bound statement (not found)`（见 3.4.2）。
2. **pom 取并集**：给 user-service 加 `spring-security-crypto`（BCrypt），其余 starter 已有。
3. **启动类：什么都不用改**。`UserMainApplication` 保持 `@SpringBootApplication` + `@EnableFeignClients` + `@EnableScheduling` 原样——因为所有类都在 `com.weave.user` 之下，默认扫描直接覆盖。**这正是完整合并相对半合并省下的两个 hack**。
   - 删除 `AuthMainApplication`；`@EnableAsync` 是死注解，一并丢弃。
   - `@EnableFeignClients` 默认扫启动类所在包，auth 的 Feign 客户端本来就要删，无需放宽 basePackages。
   - **验收**：`mvn -pl services/user-service spring-boot:run`，日志里能看到 `AuthController` 的 RequestMapping 注册；启动不报 `Invalid bound statement` / `NoSuchBeanDefinition`。
4. **统一异常与状态码**（见 2.4 / 2.5，零行为风险）：
   - 一份 `AccountBusinessException`，构造入参放宽为 `ApiStatus` 接口（`AbstractBusinessException` 本来就收 `ApiStatus`），替换两处 `BusinessException` 的引用；
   - 合并成 `AccountApiStatus`：认证段沿用 auth 的 `401/409` 等正确码值，档案/关系段沿用 user 的，**删掉 user 侧那 5 个从未被引用的认证死码**。
5. **断开 Feign**：
   - 删 `com.weave.user.auth.feign.UserFeignClient` + `UserFeignClientFallbackFactory`；
   - `login()` 改为本地查询 `user_info` 的 `id/name/avatar`（可直接复用 `UserInfoService#getUserBriefDtoById`，它带 `@RedisCacheable`）；
   - `register()` 去掉 `userFeignClient.createUser(...)`，改为本地 `userInfoMapper.insert(...)`，**与外层 `users` 插入同处一个事务**。此时可去掉显式 id 传递，让 `user_info` 自增（注意：两表 id 若仍需一致，保持原来的显式 id 写法；若要彻底解耦，见方案 C）。
6. **数据源与密钥**：`application-dev.yml` 的 `url` 改为 `weave-user`（若采纳新库名则改 `.env` 与 compose）。
   ⚠️ **`user-service` 目前没有 `weave.jwt.secret` 配置**（它只靠 `weave.internal.secret` 验签网关 header，从不自己签发 JWT）。合并后 `AuthService` 需要 `JwtUtil`，**必须把 `weave.jwt.secret: TianYongChengWeaveBackendSecretKey2026` 补进 user-service 配置**——漏了会在启动或首次登录时炸。已核对：gateway / auth / club / message / post 五处该密钥字面值完全一致，无需同步调整。
7. **配置项合并**：Redis / RabbitMQ / `management.tracing` 两边的值本来就基本一致，取一份即可，重点只核对 DRUID 连接池参数与 `mybatis-plus` 段（auth 用的是 `configuration.map-underscore-to-camel-case`，user 用的是 `configuration-properties.map-underscore-to-camel-case`，**写法不同但效果相同**，统一成 user 的写法即可）。

### 5.3 部署与路由（0.5 天）

1. **网关路由**：把 `application-route.yml` 的两条路由合成一条（或两条指向同一 `lb://user-service`，零风险）：
   ```yaml
   - id: user-service
     uri: lb://user-service
     predicates:
       - Path=/api/auth/**,/api/user/**,/api/users/**
   ```
2. **白名单**：`application-whitelist.yml` **完全不动**（路径未变）。
3. **docker-compose**：删 `auth-service` 服务块，把 `user-service` 的 `DB_URL` 指向合并库；`.env.example` 删除 `AUTH_DB_NAME`（或加注释说明已废弃）；日志目录 `./data/logs/auth-service` 可保留或合并。
4. **堆内存**：原 `auth-service` 与 `user-service` 各 `-Xmx384m`，合并后建议 `-Xmx512m`（BCrypt + MyBatis + MinIO 客户端同进程）。
5. **README / 文档**：更新架构图（删 `AUTH["auth-service :4000"]` 节点）、服务表（11 → 10 行、删 4000 端口）、建库章节（数据库数 2 → 1）、启动命令示例。

### 5.4 回归清单（1–1.5 天）

| 用例 | 期望 |
| --- | --- |
| 发送验证码 | 正常入队；1 分钟内二次请求返回"已发送" |
| 注册（全链路） | users + user_info + user_roles 三处**同一事务**写入；`user_info.id = users.id` |
| **注册中途失败** | 让 `user_info` 插入失败（如临时把 email 唯一键冲突），确认 `users` 行**一并回滚**，重试可成功 —— **本次合并的核心验收点** |
| 登录 | 返回昵称/头像**不是"未知用户"**；拿到的 token 能被网关 `JwtFilter` 验签通过 |
| 令牌刷新 / 轮换 | `/api/auth/refresh` 正常，快到期时才下发新 refresh cookie |
| 登出 | `USER_ONLINE` 缓存被清除，refresh cookie 置空 |
| 找回密码 | 邮件发出；重置令牌可用；重置后旧密码失效 |
| 档案读写 | `GET /api/user/{id}/info`、`/detail`、`PUT /api/user/info` 正常 |
| 头像直传 | presign → PUT → confirm 全链路正常 |
| 关系/互动 | 关注、拉黑、点赞、收藏、批量取用户信息正常 |
| **存量 token** | 用**合并前**签发的 access/refresh token 调接口，确认 `jwt.secret` 已正确迁移 |
| 3 个下游 Feign | comment/message/post 调用 `user-service` 正常（服务名未变，应零改动） |

---

## 6. 决策建议

**建议做，按方案 B（完整合并）做，且必须先合库再合代码。**

按收益排序，这次合并真正买到的东西是：

1. ✅ **注册链路恢复原子性**，并消灭"注册永久失败"窗口（2.1）—— 正确性上唯一硬理由；
2. ✅ 登录不再依赖档案服务，去掉"未知用户"降级（2.2）；
3. ✅ 两库 → 一库，`@Transactional` 终于名副其实；
4. ✅ 单根包，**不需要 `scanBasePackages` / `@MapperScan` 任何补偿**——可维护性上的硬理由；
5. 🟡 少一个进程 / 一份配置 / 一个 4000 端口（**最不重要的一条**）。

如果你最后决定**不做**，也完全成立，但请顺手补两处正确性缺陷：

- 注册链路加**本地消息表 + 幂等消费**（或至少给 `createUser` 加 `INSERT ... ON DUPLICATE KEY UPDATE` 兜底幂等），消除 2.1(2) 的卡死窗口；
- `register()` 的 `catch` 里补日志，别再吞异常。

### 6.1 与 draft→post 返工的关系：先定范式，再做两次

你计划把 `com.weave.draft` + `com.weave.post` 真正合成一个模块。这两次返工应共用同一套"合并范式"，否则第三次合并又会长出新的变体。建议范式只有四条：

| # | 范式 | 反面（draft→post 现状） |
| --- | --- | --- |
| 1 | **单根包**：合并后所有类都在宿主服务的根包之下 | `com.weave.draft` 与 `com.weave.post` 两个根包并存 |
| 2 | **不写补偿性扫描注解**：`scanBasePackages` / `@MapperScan` 一旦出现，就说明包结构没合干净 | `scanBasePackages = {"com.weave.post", "com.weave.draft"}` |
| 3 | **单库单事务**：合并必须连带合库，否则 `@Transactional` 是假的 | 靠 MQ 两段式 saga（post 那次是为绕开双库，合并后本可删） |
| 4 | **一份异常 + 一份状态码枚举**：语义相同的枚举项不许在两个地方各定义一次 | 本评估 2.4 实测到的 `401 vs 500` 漂移 |

**顺序建议**：auth+user 先做（边界最干净：单向依赖、零共享表、零共享 Redis key、库表零冲突，是这套范式的**最低风险试点**），跑通后再拿 draft+post 返工，风险会小很多。

反过来说，如果先动 draft+post（那边还牵着状态机、MQ、ES 同步、上传控制面），一旦出问题，你很难判断是"合并范式"的问题还是"内容域"的问题。

### 6.2 关于答辩口径

拆成 auth / user 两个服务在毕设里是加分项（能讲"按业务域拆分、服务自治"），合并后少一个服务会被问"为什么认证和用户是一个服务"。建议的说法：

> 认证与账号档案同属**账号域（Account Domain）**，共享同一份"用户是谁"的真相；拆分会让注册跨越两个数据库边界，引入无法用本地事务保证的一致性问题，且认证服务反向依赖档案服务。因此按"域内高内聚、域间低耦合"原则合并为账号服务，对外契约保持 `/api/auth/**` 与 `/api/user/**` 分离。

这个口径和 `draft-service` + `post-service` 合并为内容服务是同一个逻辑：**按业务域拆，不按技术层拆**。区别只在于——这次要把"合"做彻底：单模块、单根包、单库。

---

## 附录 A：顺手可修的小问题（多数就在本次会被改动的文件里）

| # | 位置 | 问题 |
| --- | --- | --- |
| 1 | [CaCheTTL.java:23](../services/auth-service/src/main/java/com/weave/auth/model/constans/CaCheTTL.java#L23) | 注释写"重置密码令牌过期时间：30 分钟"，实际值是 `1000*60*5` = **5 分钟**。要么改注释，要么改值（对齐注释） |
| 2 | [CaCheTTL.java](../services/auth-service/src/main/java/com/weave/auth/model/constans/CaCheTTL.java) | 类名 `CaCheTTL` 与包名 `constans` 均拼错 |
| 3 | [AuthService.java:208-210](../services/auth-service/src/main/java/com/weave/auth/service/AuthService.java#L208-L210) | `catch (Exception e)` 吞掉原始异常且不记日志，注册失败无法排查 |
| 4 | [AuthService.java:190-191](../services/auth-service/src/main/java/com/weave/auth/service/AuthService.java#L190-L191) | Redis 验证码先删除再注册；注册失败后验证码已被消耗，用户必须重新获取 |
| 5 | [AuthService.java:155-157](../services/auth-service/src/main/java/com/weave/auth/service/AuthService.java#L155-L157) | "邮箱已注册"是 `SELECT` 判断，非唯一约束兜底；并发下仍可能撞唯一键并返回 `REGISTER_FAILED` |
| 6 | [UserFeignClientFallbackFactory.java:27-30](../services/auth-service/src/main/java/com/weave/auth/feign/fallback/UserFeignClientFallbackFactory.java#L27-L30) | 登录降级返回 `"未知用户"` 而非失败，把下游故障伪装成正常登录态（合并不做的话这条也该改） |
| 7 | [AuthService.java:41](../services/auth-service/src/main/java/com/weave/auth/service/AuthService.java#L41) | `PasswordEncoder` 用 `new` 直接实例化而非注入，合并后建议提为 `@Bean` |
| 8 | [AuthApiStatus.java](../services/auth-service/src/main/java/com/weave/auth/model/enums/AuthApiStatus.java) / [UserApiStatus.java](../services/user-service/src/main/java/com/weave/user/model/eunms/UserApiStatus.java) | 6 个语义相同的枚举项被定义两次，其中 `LOGIN_FAILED`（401 vs 500）、`REGISTER_FAILED`（409 vs 500）、`REGISTER_SUCCESS`（200 vs 201）、`LOGOUT_SUCCESS`（文案）**已经漂移**；且 user 侧那 5 个认证码**从未被引用**（死码），删掉零风险 |
| 9 | `services/user-service/.../model/eunms/` 与 `services/auth-service/.../model/constans/` | 两个包名都拼错（`eunms` → `enums`、`constans` → `constants`），合并时正好一起改掉 |

## 附录 B：未验证事项

本评估为静态走查 + 数据库实测，以下**未做运行时验证**，实施前建议补：

1. 两个服务当前能否**独立启动成功**（尤其 auth-service 的 `users` 表结构是否与 `UserAuthDto` 完全匹配）；
2. **`user-service` 补 `weave.jwt.secret`**（当前缺失，见 5.2.6）——这是合并后最容易漏、漏了就启动失败的一项；
3. `HeaderFilter` 生效后对 `/api/auth/login` 的实测影响（理论无影响，见 3.4.6）；
4. 合并模块内 4 个 `@SpringBootTest` 与 auth 的 Mockito 测试能否共存跑通；
5. 前端对 `login` 响应体 `UserDto`（含 `roles` 字段）的字段级依赖（本次已核对后端结构，未核对前端消费）；
6. 合并后网关白名单是否仍完全匹配（本次核对为"不需要改"，但白名单是显式枚举，改路由后建议实测一遍 401/200）；
7. **`post-service` 当前是否真的能启动**——它在没有 `@MapperScan` 的情况下把 `com.weave.draft.mapper` 放在 `scanBasePackages` 里，而 MyBatis 的默认扫描器根包取自 `@AutoConfigurationPackage`（启动类所在包）。这层隐式依赖值得实测确认，也正好为你的 draft+post 返工先验一次假设。
