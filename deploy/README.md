# weave 部署编排

单机（1.117.228.103）上的全套 Docker 编排。**唯一入口是 `docker-compose.yml`**，
不含 mysql（用外部腾讯云 CynosDB）。

## 文件说明

| 文件 | 作用 | 是否进 git |
| :--- | :--- | :--- |
| `docker-compose.yml` | 中间件与业务服务编排，含健康检查与依赖顺序 | ✅ |
| `.env.example` | 环境变量模板，密码全是 `change-me` 占位 | ✅ |
| `.env` | 真实密码，从模板复制后填写 | ❌ 已 gitignore |
| `data/` | 所有持久化数据 | ❌ 已 gitignore |
| `static/` | 前端 dist（网关托管） | ❌ 已 gitignore |

## 首次部署

```bash
# 1. 放到服务器上（建议 /opt/weave，不要放 /home/ubuntu 这种会被手动清掉的目录）
sudo mkdir -p /opt/weave && sudo chown ubuntu:ubuntu /opt/weave

# 2. 上传 docker-compose.yml 和 .env.example
scp -i weave.pem docker-compose.yml .env.example ubuntu@1.117.228.103:/opt/weave/

# 3. 生成 .env 并逐项替换 change-me
cd /opt/weave && cp .env.example .env && vim .env && chmod 600 .env

# 4. 校验（不启动任何东西）
docker compose config --quiet

# 5. 起中间件，确认健康后再起业务
docker compose up -d redis nacos rabbitmq minio
docker compose ps
docker compose up -d gateway user-service file-service
```

## 从旧环境迁移（保数据）

旧环境的 redis 数据**只存在于容器可写层**（`/data/dump.rdb`，含
`{bloom:user|post|comment}:config`），直接重建容器就没了。必须按下面顺序：

```bash
# ① 先落盘并导出 redis 快照（旧容器还在，名字叫 redis）
docker exec redis redis-cli BGSAVE
sleep 3
docker cp redis:/data/dump.rdb /tmp/dump.rdb

# ② 停旧容器：用 stop，绝对不要 docker compose down -v / docker rm -v
docker stop redis nacos rabbitmq minio registry

# ③ 把快照放进新卷，再起新容器
mkdir -p /opt/weave/data/redis
cp /tmp/dump.rdb /opt/weave/data/redis/dump.rdb
cd /opt/weave && docker compose up -d redis

# ④ 校验：应能看到 3 个布隆配置键
docker exec redis redis-cli -a "$(grep -E '^REDIS_PASSWORD=' .env | cut -d= -f2)" DBSIZE
docker exec redis redis-cli -a "..." --scan
```

> nacos：当前配置中心 `totalCount=0`，无数据可迁，直接重建即可。
> rabbitmq/minio：旧容器 3 个月前已 Exited；minio 的原 bind 源
> `/home/ubuntu/weave/infrastructure/minio_data` 已被删除，数据无法恢复。

## 常用命令

```bash
docker compose ps                      # 状态与健康
docker compose logs -f user-service    # 跟日志
docker compose up -d --build gateway   # 只重建网关
docker compose restart file-service    # 只重启一个
docker compose down                    # 停全部（不动 data/）
docker compose config                  # 展开成完整参数（排查"到底传了什么环境变量"）
```

看 Nacos 控制台 / MinIO 控制台（端口只绑了回环，需要隧道）：

```bash
ssh -i weave.pem -L 8848:127.0.0.1:8848 -L 9001:127.0.0.1:9001 -L 15672:127.0.0.1:15672 ubuntu@1.117.228.103
# 然后本地开 localhost:8848/nacos、localhost:9001、localhost:15672
```

## 端口暴露（对比旧环境）

| 服务 | 旧环境 | 现在 | 说明 |
| :--- | :--- | :--- | :--- |
| gateway | 公网 80 | 公网 80 | 唯一的对外业务入口 |
| minio 9000 | 公网 | 公网 | 预签名直传要求浏览器可达 |
| redis 6379 | **公网、无密码** | 回环 + `requirepass` | 旧环境等于裸奔 |
| nacos 8848/9848 | **公网、无鉴权** | 回环 | 看控制台走 SSH 隧道 |
| rabbitmq 5672/15672 | 公网 | 回环 | 并换了默认口令 |
| registry 5000 | 公网 | 回环 | 可选组件 |
| user/file | 公网 4100/4702 | 回环 | 由网关统一对外；原 auth 的 4000 已退役 |

## 已知待办

1. **`.dockerignore`**：`Dockerfile` 里是 `COPY . .`，而 `application-dev.yml`
   虽然被 `.gitignore` 排除，本地却存在，会被打进 jar —— 等于把
   `root/ALIEZ2436946` 和一个 Windows 路径（`file:/D:/Graduation Design/...`）
   一起发布出去。建议加 `.dockerignore` 排除 `**/application-dev.yml`，
   同时靠 `SPRING_PROFILES_ACTIVE=prod` 兜底。
2. **MinIO 桶策略/CORS**：直传要求桶存在、CORS 允许前端域名，
   首次启动后需要 `mc mb` + `mc anonymous` 配置，见 `docs/direct-upload-usage.md`。
3. **TLS**：`MINIO_PUBLIC_ENDPOINT` 目前是 `http://<公网IP>:9000`，
   生产应换独立子域 + HTTPS，否则预签名 URL 在 https 页面里会被浏览器拦。
4. **Zipkin 9411 / Sentinel 4010**：配置里引用了但没部署，链路追踪会静默降级。
5. **内存**：机器 1.9G，当前 4 个 Java 服务（堆上限合计 ~1.4G）+ Nacos 512m
   已接近上限，再加服务前先扩内存。
6. **MySQL 不在编排里**，走外部 CynosDB；认证与资料共用 `USER_DB_NAME`（默认 `weave-user`），不再配置 `AUTH_DB_NAME`。

## 回滚

```bash
docker compose down          # 只停容器，data/ 保留
docker compose up -d         # 回到当前编排
```

若要回到"手工 docker run"：`docker compose config` 的输出就是完整的
参数清单（镜像、环境变量、端口、挂载），照着抄成 `docker run` 即可。
