# INLOE × DSH POC v0.1.2

首个 POC 里程碑版本，验证「Java 业务主系统 + Node 薄网关 + DSH 数字员工运行时」的可行性。定位为可行性验证，不作为生产产品。

- 标签：`v0.1.2`
- 提交：`c7c52fc`（POC：INLOE × DSH 可行性验证）
- 运行时：DSH `@deepseek-ai/dsh` 0.2.2-rc.5，`--profile sdk`，stdio JSON-RPC

## 核心能力

- **九态任务状态机**：`CREATED → AUTHORIZED → QUEUED → RUNNING → (WAITING_APPROVAL → RUNNING) → COMPLETED`，另有 `FAILED / CANCELLED / TIMEOUT` 终态；终态不可迁出，迟到结果与审批帧统一丢弃。
- **真实模型闭环**：DSH 运行时接入 DeepSeek API，完成建会话、提示、工具调用、结果回收全链路；mock 运行时无需凭据即可跑通。
- **文件沙箱**：按 `sess_<taskId>` 下发 scope 白名单，只允许存储根下直接子文件；拒绝绝对路径、`..`、子目录与符号链接，读限 2MB、写限 1MB，结果原子写。
- **Session 恢复**：同一 sessionId 跨进程复用已实测，新进程 `session/resume` 后可复述前序对话。
- **任务级超时**：支持 `context.deadlineAt`（未来时间、默认上限 24h）或全局 `INLOE_TASK_TIMEOUT_MS`（默认 300s）；到期后 `QUEUED/RUNNING/WAITING_APPROVAL` 转 `TIMEOUT`，在途审批自动拒绝，仅中止对应会话等待，不影响同进程其他任务。
- **配额**：租户未终结任务数超限（默认 8）返回 429 `GW_QUOTA_EXCEEDED`；单任务工具调用超限（默认 16）报 `GW_TOOL_QUOTA_EXCEEDED`，网关与插件树双处计数。
- **审批与审计**：人工审批节点、审批结果落库、任务/审批/取消审计记录，事件经 SSE 推送。
- **Java 落库**：业务侧任务、事件与审计持久化，MySQL/Redis 旁路存储。
- **OpenAPI 契约**：`docs/openapi.json`（OpenAPI 3.0.3）覆盖网关内部 API 与 Java `/api/tasks` 对外 API，含错误码、九态枚举、九种事件、SSE 帧格式与示例；测试内含契约漂移检查（路由覆盖、枚举同步、`$ref` 可解析、示例符合 schema）。

## 验证结果

- `npm test`：35 项全绿（契约、沙箱、超时/配额、OpenAPI 漂移）。
- 端到端：mock 运行时、本机真实模型、容器化真实模型均跑通。
- 超时场景：容器内 3s 截止任务正确进入 `TIMEOUT`，网关进程存活，后续任务正常 `COMPLETED`。
- Java 侧：`mvn -DskipTests package` 构建通过。

## 已知限制

- DSH 0.2.2-rc.5 无 `session/cancel`：超时只中止本地等待并丢弃结果，模型轮次可能继续执行至自然结束（继续计费）。
- 上传归属校验尚未实现，POC 阶段按可信调用方处理。

## 运行方式

```bash
cd INLOE-DSH-POC/gateway
npm test          # 无需模型凭据
npm start         # 默认 mock 运行时
# 真实 DSH：INLOE_RUNTIME=dsh DSH_BIN=... DSH_HOME=... DSH_PROVIDER=... DSH_MODEL=... npm start
```

完整说明见 `INLOE-DSH-POC/README.md`，验证明细见 `INLOE-DSH-POC/docs/POC-验证报告.md`。
