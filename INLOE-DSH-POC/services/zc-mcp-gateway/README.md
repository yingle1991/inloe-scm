# zc-mcp-gateway（招采数据 MCP 网关）

招采数仓 `jd_data` 的唯一受控出口：只读、脱敏、可审计的 Streamable HTTP MCP 服务与管理控制台。本目录是自独立网关项目迁入 `INLOE-DSH-POC` monorepo 的 Phase 1 版本，已剪除迁往 INLOE Java 侧的招投标域（`bid`）与无关的音频/OpenScribe 模块。

## 能力范围

- **5 个招采 MCP 工具**：`supplier_search`、`supplier_profile`、`deal_query`、`quote_query`、`procurement_summary`（参数白名单 + 固定 SQL 模板 + 绑定参数）。
- **认证与令牌**：`token mint/list/revoke`，令牌文件仅存 sha256；支持组织/租户/公司范围绑定与请求头范围收敛。
- **应用用户与登录**：`user add/passwd/list/enable/disable`、`/auth/v1/login|verify|logout`，与 Inloe 角色权限映射联动。
- **权限与脱敏**：`policy.json` 配置角色工具授权、额度、金额脱敏级别、`procurement_scope` 数据范围。
- **审计与配额**：JSONL 全链路审计（含被拦截调用）、每日查询/行数额度、`cli audit` 查询。
- **管理控制台**：`admin-ui`（React + Vite）构建产物由管理口 `/admin/` 提供，覆盖概览、审计、账号、令牌、角色、扩展包、受管设置、记忆。
- **兼容扩展接口**：`/memory/v1/*`、`/managed/v1/get`、`/packages/v1/*`。

## 目录结构

```text
services/zc-mcp-gateway/
├── zc_gateway/        # 核心服务（CLI / HTTP / Engine / Tools / Auth / Admin）
├── config/            # 脱敏模板 policy.example.json、tokens.example.json
├── admin-ui/          # 管理端源码与 dist 静态构建产物
├── tests/             # 组织范围 / 令牌 / 引擎 / 请求头范围测试
├── deploy/            # systemd 与 nginx 模板
├── docs/              # 接入方案与 DBA 工单
└── README.md
```

## 快速开始

### 1. 准备配置（运行态文件不入库）

```bash
cd services/zc-mcp-gateway
cp config/policy.example.json config/policy.json
# 按环境调整 policy.json 中的角色/配额/公司范围；
python -m zc_gateway.cli adminpass set
python -m zc_gateway.cli user add --username demo --role analyst
python -m zc_gateway.cli token mint --role ai_agent --name local-dev
```

数据库连接通过环境变量注入（优先级高于本地开发兜底）：

| 环境变量 | 说明 |
| --- | --- |
| `ZC_DB_HOST` / `ZC_DB_PORT` / `ZC_DB_USER` / `ZC_DB_PASSWORD` / `ZC_DB_NAME` | Doris 只读连接 |
| `ZC_POLICY_FILE` | 策略文件路径（默认 `config/policy.json`） |
| `ZC_TOKENS_FILE` / `ZC_USERS_FILE` / `ZC_ADMIN_FILE` | 令牌 / 用户 / 管理员密码文件 |
| `ZC_MEMORIES_FILE` / `ZC_MANAGED_FILE` / `ZC_PACKAGES_FILE` / `ZC_PACKAGES_DIR` | 记忆 / 受管设置 / 扩展包路径 |
| `ZC_LOG_DIR` | 审计与管理操作日志目录 |

### 2. 启动服务

```bash
# 数据口 8710 + 管理口 8711（默认仅本机）
python -m zc_gateway.cli serve --host 127.0.0.1 --port 8710 --admin-port 8711

# 仅数据口
python -m zc_gateway.cli serve --host 127.0.0.1 --port 8710 --admin-port 0
```

- MCP 端点：`POST /mcp`（`Authorization: Bearer <token>`），`GET /health` 健康检查。
- 管理控制台：`http://127.0.0.1:8711/admin/`。
- 远程部署参考 `deploy/zc-gateway.service` 与 `deploy/nginx-zc-gateway.conf.example`。

### 3. 管理端构建

```bash
cd admin-ui
pnpm install
pnpm build   # tsc --noEmit && vite build，产物输出到 admin-ui/dist
```

### 4. 测试与审计

```bash
PYTHONPATH=. python -m unittest discover -s tests -p 'test_*.py' -v
python -m zc_gateway.cli list
python -m zc_gateway.cli audit --days 1 --tail 20
```

## 安全约定

- 运行态敏感文件（`config/policy.json`、`tokens.json`、`users.json`、`admin.json`、`logs/`、`data/`、`.venv/`、`admin-ui/node_modules/`）已在 `.gitignore` 中排除，禁止入库。
- 审计日志可能包含查询参数与 SQL，仅用于内网运维审计，不随仓库分发。
- 管理口默认只监听 `127.0.0.1`；对外暴露必须增加网络层访问控制（SSH 隧道 / VPN / 反代白名单）。
- 网关不提供自由 SQL 入口，所有工具查询均由固定 SQL 模板与绑定参数生成。
