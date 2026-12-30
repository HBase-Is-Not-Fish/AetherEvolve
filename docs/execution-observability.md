# 统一执行观测地基（O0）

本页说明由 `0.0.5.1` 引入、后续版本继续保留的最小执行观测切片。它只建立统一事实契约、关联 ID、追加式事件存储和只读查询接缝；不是完整运营台，也不重写既有 Token 账本、计价、DAG 状态或分析页。`0.0.8.0` 新增只读“执行观测”页消费这些事件/健康与既有运行记录（见[执行观测](observability.md)）；Chat Lite（0.0.5.2）继续通过 O0 模型事件记录调用，不改变本页契约。

## 1. 能回答什么

- 一个 DAG 任务下某次 Attempt 从开始、工具调用到结果的事件链；
- 一次模型调用的 `callId`、`taskId`、`sessionId` 与模型调用开始/终态；
- 哪些关联字段缺失（`unlinked`）、哪些操作缺少终态（`unknown/terminal_missing`）；
- 执行事件写入是否失败（失败不会改写工具/模型结果，但会留下缺口）。

0.0.8.0 的“执行观测”页提供基于持久化 ReAct messages 的上下文查看与逐轮实际 usage，但它不是 Prompt Manifest、逐轮完整 prompt 快照或逐消息 token 采集；Prompt Manifest、Worker/租约、完整 DAG 运营台、集群与审计导出仍属于设计文档中的 O1–O5。

## 2. 事件信封 v1

每次事实使用 `schemaVersion=1` 的信封。已落库的事件可按 `eventId` 幂等重放。

| 字段 | 说明 |
|---|---|
| `schemaVersion` | 事件信封版本，本版为 `1` |
| `eventId` | 全局唯一事件 ID；本版核心事件使用确定性 ID，重复发布幂等 |
| `localSeq` | SQLite `AUTOINCREMENT`，只表示本机落库顺序，不是跨节点全序 |
| `type` | 事件类型，见下表 |
| `occurredAt` / `recordedAt` | 事实发生时刻与落库时刻（ISO-8601 UTC；同时返回毫秒值） |
| `source` / `actor` | 产生事实的核心组件与调用者/执行者（没有事实时为 `null`） |
| `sessionId` / `taskId` / `planId` / `planRevision` | 会话/任务/计划版本关联，缺失为 `null` |
| `nodeId` / `attemptId` / `callId` / `toolCallId` | DAG 节点、Attempt、模型调用、工具调用关联，缺失为 `null` |
| `correlationId` / `causationId` | 同一因果链与直接触发事件；无法确定时为 `null` |
| `status` | 操作的原始状态（`running`/`succeeded`/`failed`/`timedOut`/`canceled`/`unknown`） |
| `payload` / `payloadRef` / `payloadSha256` / `payloadBytes` | 小型元数据及其摘要/引用；正文不复制进事件 |

**未关联不是假值**：缺失字段保持 `null`；查询 API 为每个关联字段返回 `linkage=linked|unlinked`，并列出 `unlinkedFields[]`。缺失 `sessionId`、`planId` 等不会被编造成某个测试会话/计划 ID。

## 3. 事件类型与最小链路

| 类型 | 来源 | 说明 |
|---|---|---|
| `dag.attempt.started` | `core.dag` | DAG 节点 Attempt 开始 |
| `dag.attempt.completed` | `core.dag` | Attempt 终态；payload 带 `attemptStatus`/`nodeStatus`/可选 `toolStatus`、`errorCode` |
| `tool.call.started` | `core.tool` | 工具调用开始，带 `toolCallId` 与执行上下文 |
| `tool.call.completed` | `core.tool` | 工具终态；payload 带工具名、状态、耗时、输出字节数/截断等元数据，不含参数或输出 |
| `model.call.started` | `core.model` | 已解析到 provider 的模型调用开始 |
| `model.call.completed` | `core.model` | 模型终态；带 `callId`、归属、provider/model 与 `tokenLedgerRecorded`，不含 prompt/响应正文 |

主链是 **DAG 节点 → Attempt → 工具调用 → 结果**。`attempt.completed` 的 `causationId` 指向工具终态事件（拿不到时退回 Attempt 开始事件）；工具开始事件指向 Attempt 开始事件。  
模型调用有独立的开始/终态事件，用来覆盖 `callId` 与 `sessionId`；成本/Token 数量仍以原有 `token_usage` 与 `/api/v1/observability/tokens` 为准，不在事件里重复记账。

## 4. 存储与迁移

- 事件表 `execution_events` 追加到 `<workRoot>/.aether/state.sqlite`，schema 迁移版本 `3`；DAG v1 与 Token v2 表保持不变。
- 追加写使用 `INSERT OR IGNORE`，`event_id` 唯一；索引覆盖 task、session、type、correlation、toolCallId、callId。
- 旧 0.0.5.0 工作根可直接打开：增量建表和索引，不需要重建；旧 Token/DAG API 继续读取原表。
- 本版**不自动回填** 0.0.5.0 之前已有但未走事件链的记录；后续可以用幂等适配器补齐，适配器必须使用稳定事件 ID，不能重复计数。

## 5. 只读 API

所有接口都在现有 Bearer 鉴权之后，只有 `GET`。

### `GET /api/v1/execution/events`

过滤参数：`taskId`、`sessionId`、`callId`、`toolCallId`、`type`。分页：`limit`（1..200，默认 50）与 `cursor`；排序参数 `order=asc|desc`（默认 `asc`）。`asc` 按本机 `localSeq` 升序，`cursor` 是上一页最后一条；`desc` 最新优先，`cursor` 是早于该条的上界；非法 `order` 返回 400 `EXECUTION_ORDER_INVALID`。响应返回 `order`、`hasMore`、`nextCursor`、`count`、`unlinkedEvents`、`unknownEvents`、`contract`。

每条事件包含信封字段、`linkage` 与 `unlinkedFields[]`。

### `GET /api/v1/execution/timeline`

过滤参数：`taskId`、`sessionId`。每次从事件按需重建操作组，不存第二份权威投影：

- `kind`：`dag_attempt`、`tool_call`、`model_call` 或 `unlinked`；
- `status`、`reason`、`unknown`、`started`、`terminal`、`startMissing`；
- 关联的 task/session/plan/planRevision/node/attempt、`callIds`/`toolCallIds`、`eventIds` 与原始事件。

**未知规则**：有 `dag.attempt.started` / `tool.call.started` / `model.call.started` 但对应终态未出现 → `status=unknown`、`reason=terminal_missing`，不会显示成功或 0。只有终态、没有开始事件时如实显示终态并标 `startMissing=true`。

### `GET /api/v1/execution/health`

返回事件契约、事件总数、最新本地序号、schema 版本、事件写入失败次数与最近失败元数据，以及当前已知缺口。失败日志不可读时明确返回 `ingest.available=false`，不会伪装成“0 次失败”。

## 6. 幂等、写入失败与脱敏

- **幂等**：本版核心事件 ID 由命名空间 + 稳定业务 ID + 阶段确定（例如 `aevt:tool-call:<toolCallId>:started`）；同一 ID 重放 `INSERT OR IGNORE`，不增行、不重计。
- **写入失败**：事件发布是 best-effort；异常捕获后写 WARN `execution.event.write_failed`，追加到 `<workRoot>/.aether/execution/ingest-failures.jsonl`，并由 `/execution/health` 暴露。它不会改写工具/模型/DAG 的真实结果或失败状态。
- **脱敏**：事件只存元数据、状态、ID、摘要、引用与小型 payload；不默认复制完整提示词、模型响应、工具 arguments/output、命令 stdout/stderr、附件正文、`apiKey` 或 `Authorization`。大内容仍由既有调用记录/工具日志持有，由引用定位。
- **SK 明文策略**：按发起人当前调试策略，模型源 `apiKey` 在配置/保存/`GET /api/v1/models` 返回中仍为明文，不隐藏、不加密、不做 KMS；企业版才做隐藏与加密。该策略不改变上述“事件不复制 SK”的观测边界。

## 7. 已知缺口

1. 0.0.5.0 之前的 `token_usage`/模型 JSON/工具 JSON/DAG 历史没有自动回填到 `execution_events`。
2. DAG 任务目前没有 `sessionId` 事实，因此 DAG 链路的 `sessionId` 显示 `unlinked`；模型调用带 `X-Aether-Session-Id` 时显示真实关联。
3. provider 解析前的模型失败不产生 `model.call.*` 事件，仍只在原有模型调用 JSON 中。
4. 0.0.8.0 有基于持久化消息的上下文浏览与逐轮实际 usage；仍无 Prompt Manifest/逐轮完整 prompt 快照/逐消息 token 采集、Worker/租约/epoch、完整 DAG 运营台、集群、验收证据投影或审计导出；这些是 O1–O5。
5. 事件表只追加，暂无保留/清理策略；读取 API 只读，无写入/删除/重建维护入口；0.0.8.0 新增的运营观测页只消费既有读取接口（ReAct 控制按钮走既有 ReAct API），不改变 O0 写入/契约。
6. 跨节点顺序、容量与实时 SSE 更新不属于 O0；当前只提供本机 `localSeq`、稳定事件 ID 与分页读接口。

## 8. 验证

- JUnit：`ExecutionEventStoreTest`（schema v3/重开/幂等/失败日志）、`ExecutionObservabilityIntegrationTest`（真实 DAG 工具链、模型 `callId`/`sessionId`、未关联、`unknown/terminal_missing`、游标分页）。
- 真实进程重启：`python -X utf8 tests/v0.0.8.0/execution-restart-smoke.py`（使用实际打包 jar；启动真实 DAG 链路、停止并重新启动同一 workRoot 后核对事件/时间线）。
- 回归：`mvn -B -o test`；HTTP/DAG/update/Windows/Ubuntu 真实 Chrome 脚本；现有 Token 账本/分析页不回归。

契约与实现见 `src/main/java/com/zhiyong/HuJing/AetherEvolve/execution/`。
