# INLOE SCM · AI 招投标数字员工平台

基于 DeepSeek Harness（DSH）的招投标业务平台可行性验证（POC）。

核心链路：**上传招标文件 → Java 创建任务 → DSH 调度数字员工 → 调用文件解析工具 → 返回结构化招标分析结果**，配套九态任务状态机、T3 人工审批、SSE 实时事件推送、按组织的数据权限与问数（Data MCP）能力。

## 仓库结构

| 路径 | 说明 |
| --- | --- |
| [`INLOE-DSH-POC/`](INLOE-DSH-POC/) | POC 主工程（网关、Java API、DSH 插件、部署与测试），详细说明见 [工程 README](INLOE-DSH-POC/README.md) |
| [`INLOE_DSH技术架构与实施设计_V2.0.md`](INLOE_DSH技术架构与实施设计_V2.0.md) | 技术架构与实施方案 |
| [`INLOE_AI招投标数字员工平台_DSH技术架构与实施设计_V2.0.docx`](INLOE_AI招投标数字员工平台_DSH技术架构与实施设计_V2.0.docx) | 架构设计文档（Word 版） |
| [`INLOE_AI招投标数字员工平台_界面原型_V0.1.html`](INLOE_AI招投标数字员工平台_界面原型_V0.1.html) | 界面原型 |
| [`INLOE-DSH-POC/docs/`](INLOE-DSH-POC/docs/) | 验证报告、压测记录、决策文档、发布说明 |
| [`INLOE-DSH-POC/deploy/`](INLOE-DSH-POC/deploy/) | Docker Compose（含隔离测试栈）与 K8s 部署清单 |

## 快速开始

```bash
cd INLOE-DSH-POC

# 网关（Node ≥ 24.9；mock 模式无需模型凭据）
cd gateway && npm install && npm test && npm start   # 默认 8090

# Java API（JDK 17 + Maven 3.9+）
cd api && mvn package && java -jar target/inloe-api-0.1.0-SNAPSHOT.jar   # 默认 8080

# 一键起测试栈（MySQL/Redis/MinIO/API/Web/网关 mock）
docker compose -f deploy/docker-compose.test.yml up -d --build
```

环境变量、真实 DSH 运行时接入、内部 API、组织权限模型与已知限制，见 [INLOE-DSH-POC/README.md](INLOE-DSH-POC/README.md)。

## 文档

- [POC 验证报告](INLOE-DSH-POC/docs/POC-验证报告.md)
- [发布说明 v0.1.2](INLOE-DSH-POC/docs/RELEASE-NOTES-v0.1.2.md)
- [压测报告](INLOE-DSH-POC/docs/W2-压测报告.md)
- [M0 决策记录](INLOE-DSH-POC/docs/M0-决策记录.md)

## 许可

[MIT](LICENSE)
