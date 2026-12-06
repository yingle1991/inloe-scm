# 本地 Docker 测试环境 · 访问清单

- 搭建日期：2026-12-06
- Compose 项目：`inloe-test`
- 文件：[deploy/docker-compose.test.yml](deploy/docker-compose.test.yml)
- 与 dev 实例（18081/18091）完全隔离：独立端口、独立数据卷、独立 MySQL 库

## 一、访问地址

| 用途 | 地址 | 容器 | 备注 |
| --- | --- | --- | --- |
| Web 管理端 | http://127.0.0.1:8082 | inloe-test-web-1 | nginx，反代 /api、/logout、/workbench |
| Java API | http://127.0.0.1:8081 | inloe-test-api-1 | 已构建 jar，经网关执行任务 |
| Gateway（mock） | http://127.0.0.1:8092 | inloe-test-gateway-1 | 健康检查 `/healthz` |
| Gateway（DSH） | http://127.0.0.1:8093 | inloe-test-gateway-dsh-1 | 仅 `--profile dsh` 时启动 |
| MySQL | 127.0.0.1:3307 | inloe-test-mysql-1 | 库 `inloe`，root 口令默认 `inloe_poc` |
| Redis | 127.0.0.1:6380 | inloe-test-redis-1 | 网关事件广播 |
| MinIO（S3） | http://127.0.0.1:9102 | inloe-test-minio-1 | 桶 `inloe-staging`，API 内网地址 `http://minio:9000` |
| MinIO 控制台 | http://127.0.0.1:9103 | inloe-test-minio-1 | 账号默认 `inloe_minio` / `inloe_minio_dev`（本地测试用） |

## 二、登录账号

| 角色 | 账号 | 用途 |
| --- | --- | --- |
| 管理员（ADMIN） | `g4_admin` | 清单管理、发布/审核、覆盖率看板 |
| 提交人（SUBMITTER） | `g4_sub` | 提交任务、查看结果 |
| 审批人（APPROVER） | `g4_appr` | 审批 T3 结果入库 |

- 口令与当前 dev 环境试点账号一致，不在仓库中记录。
- 本机可通过运行中的 API 进程环境变量读取，例如 `INLOE_ADMIN_PASSWORD`、`INLOE_SUBMITTER_PASSWORD`、`INLOE_APPROVER_PASSWORD`。
- API 重建后启动日志若出现 `pilot account ... password env is not set` 可忽略：账号已存在于测试库，bootstrap 只负责首次创建。

## 三、常用命令

```bash
cd INLOE-DSH-POC/deploy

# 启动（含构建；api 需先有 api/target/inloe-api-0.1.0-SNAPSHOT.jar）
docker compose -f docker-compose.test.yml up -d --build

# 启动真实模型网关（另起 8093；需 INLOE_SECRET_KEY，可选 DEEPSEEK_API_KEY）
docker compose -f docker-compose.test.yml --profile dsh up -d gateway-dsh

# 查看状态 / 日志
docker compose -f docker-compose.test.yml ps
docker compose -f docker-compose.test.yml logs -f gateway

# 停止（保留数据）
docker compose -f docker-compose.test.yml down

# 停止并清空测试数据（会重建库并重新灌 schema + 迁移）
docker compose -f docker-compose.test.yml down -v
```

- 前端改动后需在 `inloe-web` 执行 `npm run build`，Web 容器挂载的是 `dist/`，刷新即可生效。
- API 默认连 mock 网关；要用真实模型，需把 API 的 `INLOE_GATEWAY_URL` 指到 `http://gateway-dsh:8090` 后重启 api 容器。

## 四、数据与验证状态

- 已导入：企业标注清单（2 个 profile / 2 个版本 / 116 条条目）、模型服务商配置（1 条）。
- 未导入：任何任务记录、标书原文或分析结果。
- 已验证：
  - 6 个容器 healthy，`/healthz`、`/api/auth/csrf`、Web 首页均 200；
  - 经 8082 登录成功，清单列表返回已导入清单；
  - 容器内 mock 任务端到端 COMPLETED，T3 自动放行并留痕（APPROVAL_REQUIRED / APPROVAL_RESOLVED）；
  - 对象存储直传：`/api/files/presign` 返回的 URL 主机为外部地址 `127.0.0.1:9102`，PUT 200，`/complete` 校验后 `READY`（11B，SHA-256 一致），MinIO 内可见对象；冒烟对象与记录已清理。
- 数据库初始化同时应用了 `db/schema.sql` 与 `db/migrations/` 下全部 9 个迁移（顺序 02–10）。
- 桶策略：版本控制开启；当前版本 90 天过期、非当前版本 30 天过期并清理过期删除标记；桶保持私有（仅预签名访问）。

## 五、已知注意

- 全新库初始化依赖修复后的 `db/schema.sql`（此前注释吞语句会报 1064）。
- mock 运行时在 `approvalRequired=false` 时同样会记录自动审批事件（与 DSH 行为一致）。
- 测试库中的 smoke 任务仅用于验证，重置环境时随 `down -v` 清除。
- 重建 api 容器时必须继续注入原 `INLOE_SECRET_KEY`，否则已保存的模型服务商 Key 无法解密（页面会提示重新保存）。
- 容器内对象存储 endpoint 是 `http://minio:9000`，预签名 URL 通过 `INLOE_OBJECT_STORAGE_PUBLIC_ENDPOINT=http://127.0.0.1:9102` 换成浏览器可达地址；改端口时两处要同步。
- 机器重启后 Docker Desktop 需先启动，再 `docker compose up -d`；MySQL 起来后若网关先报 `PUBLIC_KEY_RETRIEVAL_NOT_ALLOWED`，等 MySQL healthy 后重启网关即可。
